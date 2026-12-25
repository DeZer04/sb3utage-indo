package io.github.dezer04.sb3utage;

import android.os.SystemClock;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The public rooms on the co-op server, for the Join a Room page: asked every few seconds while that page shows
 * (tools/netplay-relay LIST / ROOMS). The server sends the rooms of this app's version that still have a place, the
 * ones set up like this phone first. A server from before the list doesn't answer: codes still work there.
 */
final class CoopRooms {
    /** What is known: being asked, no answer, a server without a list, or the rooms. */
    static final int ASKING = 0, NO_ANSWER = 1, NOT_OFFERED = 2, KNOWN = 3;

    static final class Room {
        String code = "", host = "", patch = "", mods = "";
        boolean same;    // set up like this phone: the relay lets it in
        int players, max, ageSeconds;
    }

    /** One answer; never changed once made. */
    static final class Snapshot {
        int state = ASKING;
        int total;    // public rooms with a place, for this app's version
        int others;   // ... for other versions
        final List<Room> rooms = new ArrayList<>();
    }

    private static final int MAGIC = 0x52334253, LIST = 11, ROOMS = 12, SIZE = 1200;
    private static final long EVERY_MS = 4000;

    private volatile Thread asking;  // the thread that asks; another or null: it ends
    private volatile Snapshot last = new Snapshot();

    Snapshot snapshot() { return last; }

    /** Asks until stop(). `appCode` and `compat` (hexadecimal) are nativeCoopSetup's; `serverMs` the server's round trip as known. */
    void start(String relay, int appCode, String compat, java.util.function.IntSupplier serverMs) {
        final int colon = relay.lastIndexOf(':');
        if (asking != null || colon <= 0) return;
        final int port;
        final long mine;
        try {
            port = Integer.parseInt(relay.substring(colon + 1));
            mine = Long.parseUnsignedLong(compat, 16);
        } catch (NumberFormatException e) {
            return;
        }
        final String host = relay.substring(0, colon);
        final Thread thread = new Thread(() -> {
            int misses = 0;
            while (asking == Thread.currentThread()) {
                final Snapshot got = ask(host, port, appCode, mine);
                if (got != null) misses = 0;
                else ++misses;
                Snapshot now = got;
                if (misses >= 3) {
                    // One lost packet is no news; a server that answers everything else has no list.
                    now = new Snapshot();
                    now.state = serverMs.getAsInt() > 0 ? NOT_OFFERED : NO_ANSWER;
                }
                synchronized (this) {
                    if (asking != Thread.currentThread()) return;
                    if (now != null) last = now;
                }
                SystemClock.sleep(got == null && misses < 3 ? 500 : EVERY_MS);
            }
        }, "coop-rooms");
        asking = thread;
        thread.start();
    }

    synchronized void stop() {
        if (asking == null) return;
        asking = null;
        last = new Snapshot();  // the next visit starts with "Looking for rooms", not with an old list
    }

    /** One question; null without an answer. */
    private static Snapshot ask(String host, int port, int appCode, long compat) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(1500);
            final long nonce = SystemClock.elapsedRealtimeNanos();
            // As long as the longest answer: the server never sends more than it was sent.
            final ByteBuffer ask = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN);
            ask.putInt(MAGIC).put((byte) 1).put((byte) LIST).putShort((short) 0);
            ask.putLong(nonce).putInt(appCode).putLong(compat).putShort((short) 0);
            socket.send(new DatagramPacket(ask.array(), SIZE, InetAddress.getByName(host), port));
            final DatagramPacket answer = new DatagramPacket(new byte[1500], 1500);
            socket.receive(answer);
            return parse(answer.getData(), answer.getLength(), nonce, compat);
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /** The server's answer to `nonce`; null when it isn't one. */
    static Snapshot parse(byte[] data, int length, long nonce, long compat) {
        final ByteBuffer in = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        if (length < 21 || in.getInt() != MAGIC || in.get() != 1 || in.get() != ROOMS) return null;
        in.getShort();
        if (in.getLong() != nonce) return null;
        final Snapshot s = new Snapshot();
        s.state = KNOWN;
        s.total = in.getShort() & 0xFFFF;
        s.others = in.getShort() & 0xFFFF;
        final int count = in.get() & 0xFF;
        try {
            for (int i = 0; i < count; ++i) {
                final Room r = new Room();
                final byte[] code = new byte[CoopView.CODE_LENGTH];
                in.get(code);
                r.code = new String(code, StandardCharsets.US_ASCII);
                r.same = in.getLong() == compat;
                r.players = in.get() & 0xFF;
                r.max = in.get() & 0xFF;
                r.ageSeconds = in.getShort() & 0xFFFF;
                r.host = text(in);
                r.patch = text(in);
                r.mods = text(in);
                if (r.host.isEmpty()) r.host = "Player";
                if (CoopView.codeIn(r.code).equals(r.code)) s.rooms.add(r);
            }
        } catch (java.nio.BufferUnderflowException e) {
            return null;  // cut on the way
        }
        return s;
    }

    private static String text(ByteBuffer in) {
        final byte[] bytes = new byte[in.get() & 0xFF];
        in.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
