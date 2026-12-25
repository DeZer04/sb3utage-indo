package io.github.dezer04.sb3utage;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * This phone as the co-op window shows it (CoopView.Info): what it plays (app, patch, mods, game files), which must
 * be the same on both phones, its connection, and the co-op server, asked every few seconds.
 */
final class CoopStatus {
    private final Context context;
    private final AppSettings settings;
    private final CoopView.Info info = new CoopView.Info();
    private JSONObject setup;  // kept once the game has loaded its files: it can't change before a restart
    private String extra;      // XML files put into the patch's folder by hand ("" none)

    private volatile Thread probing;  // the thread that asks; another or null: it ends
    private volatile int serverMs = -1;  // the last answer's round trip; -1 none yet, -2 no answer

    CoopStatus(Context context) {
        this.context = context;
        settings = new AppSettings(context);
        info.app = BuildConfig.VERSION_NAME;
        info.versionCode = BuildConfig.VERSION_CODE;
    }

    /** The state now; `lobby` is the co-op status, `relay` the server's address ("" without one). */
    CoopView.Info info(JSONObject lobby, String relay) {
        if (setup == null || !setup.optBoolean("ready")) {
            try {
                setup = new JSONObject(GameActivity.nativeCoopSetup());
            } catch (Exception | UnsatisfiedLinkError e) {
                setup = new JSONObject();
            }
        }
        if (extra == null) extra = extraXml();
        info.extra = extra;
        info.patch = setup.optString("patch", "?");
        info.mods = setup.optString("mods", "none");
        final String code = setup.optString("files");
        info.ready = setup.optBoolean("ready") && code.length() == 16;
        info.files = info.ready ? code.substring(0, 8).toUpperCase(Locale.ROOT) : "";
        info.connection = connection(context);
        info.relayKnown = !relay.isEmpty();
        info.relayTooNew = CoopRelay.needsUpdate(context);
        // In a room over the internet the lobby measures the server itself.
        info.serverMs = lobby.optBoolean("relay") && lobby.optInt("relayPing") > 0 ? lobby.optInt("relayPing") : serverMs;
        return info;
    }

    /** Wi-Fi, mobile data... as the phone's default network is now; "" without one. */
    static String connection(Context context) {
        try {
            final ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            final NetworkCapabilities caps = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null) return "";
            final String kind = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? Tr.t("mobile data")
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "Ethernet" : Tr.t("other");
            return (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? kind + " + VPN" : kind)
                    + (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? "" : " (" + Tr.t("no internet") + ")");
        } catch (RuntimeException e) {
            return "?";
        }
    }

    /** XML files next to the patch's own: they change the game's files without showing among the mods. */
    private String extraXml() {
        final String id = settings.activePatch();
        if (id.isEmpty() || GamePatch.installed(id) == null) return "";
        final File root = GamePatch.root(id);
        final File[] xmls = root == null ? null : new File(root, "riivolution").listFiles(
                (dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".xml") && !name.equalsIgnoreCase("S3HJ08.xml"));
        final StringBuilder names = new StringBuilder();
        for (int i = 0; xmls != null && i < xmls.length; ++i) names.append(i == 0 ? "" : ", ").append(xmls[i].getName());
        return names.toString();
    }

    /** Asks the game again what this phone is set up like. */
    void setupChanged() { setup = null; }

    /** What the server compares, for its list of rooms (nativeCoopSetup). */
    int appCode() { return setup.optInt("appCode"); }
    String compat() { return setup.optString("compat"); }

    // --- the co-op server ------------------------------------------------------------------------

    int serverMs() { return serverMs; }

    /** Asks the server every few seconds until stop(). */
    void start(String relay) {
        final int colon = relay.lastIndexOf(':');
        if (probing != null || colon <= 0) return;
        final int port;
        try {
            port = Integer.parseInt(relay.substring(colon + 1));
        } catch (NumberFormatException e) {
            return;
        }
        final String host = relay.substring(0, colon);
        final Thread thread = new Thread(() -> {
            int misses = 0;
            while (probing == Thread.currentThread()) {
                final int ms = probe(host, port);
                if (ms >= 0) {
                    misses = 0;
                    serverMs = ms;
                } else if (++misses >= 2) {
                    serverMs = -2;  // one lost packet is not an outage
                }
                SystemClock.sleep(3000);
            }
        }, "coop-server-check");
        probing = thread;
        thread.start();
    }

    void stop() { probing = null; }

    /**
     * The round trip to the relay without making a room: a JOIN whose name is too long is answered BAD_REQUEST with
     * our nonce, before it counts as a try at a code (tools/netplay-relay). -1 without an answer.
     */
    private static int probe(String host, int port) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(1500);
            final long nonce = SystemClock.elapsedRealtimeNanos();
            final ByteBuffer ask = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN);
            ask.putInt(0x52334253).put((byte) 1).put((byte) 3).putShort((short) 0).putLong(nonce);
            ask.put(new byte[6]).putInt(0).putLong(0).put((byte) 0xFF);
            final InetAddress address = InetAddress.getByName(host);
            final long sent = SystemClock.elapsedRealtime();
            socket.send(new DatagramPacket(ask.array(), 96, address, port));
            final DatagramPacket answer = new DatagramPacket(new byte[256], 256);
            socket.receive(answer);
            final ByteBuffer got = ByteBuffer.wrap(answer.getData(), 0, answer.getLength()).order(ByteOrder.LITTLE_ENDIAN);
            if (got.remaining() < 16 || got.getInt(0) != 0x52334253 || got.getLong(8) != nonce) return -1;
            return (int) Math.max(1, SystemClock.elapsedRealtime() - sent);
        } catch (java.io.IOException | RuntimeException e) {
            return -1;
        }
    }
}
