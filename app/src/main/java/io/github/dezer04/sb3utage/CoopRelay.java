package io.github.dezer04.sb3utage;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Where co-op over the internet finds its room-code relay (runtime net_relay.cpp, server tools/netplay-relay).
 * In order:
 * <ol>
 * <li>env.txt BASARA_NETPLAY_RELAY=host:port (a tester repointing an installed build);</li>
 * <li>the build's -PbasaraNetplayRelay (test builds; BuildConfig.NETPLAY_RELAY);</li>
 * <li>the online catalog's "netplay": {"relays": [...]} (patches.json), the first enabled relay of protocol 1
 * this app is new enough for (appMin), kept from the last time the catalog was read.</li>
 * </ol>
 * Both players must use the same relay; with one relay in the catalog they do.
 */
final class CoopRelay {
    private static final String PREFS = "coop";

    private CoopRelay() {}

    /** The relay as "host:port", or "" when there is none (the Internet part of the co-op window stays hidden). */
    static String address(Context context) {
        final String env = DevTools.env("BASARA_NETPLAY_RELAY");
        if (env != null && !env.isEmpty()) return env;
        if (!BuildConfig.NETPLAY_RELAY.isEmpty()) return BuildConfig.NETPLAY_RELAY;
        return prefs(context).getString("relay", "");
    }

    /** True when the catalog's relays all want a newer app than this one (co-op over the internet: "update the app"). */
    static boolean needsUpdate(Context context) {
        return address(context).isEmpty() && prefs(context).getBoolean("update", false);
    }

    /** Reads the catalog again (off the UI thread) and calls `done` on the UI thread when the relay is known. */
    static void refresh(android.app.Activity activity, Runnable done) {
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            try {
                final String json = PatchCatalog.fetchOnline();
                if (json != null) store(app, json);
            } catch (Exception e) {
                android.util.Log.i("Basara", "co-op relay: catalog not read (" + e + ")");
            }
            activity.runOnUiThread(done);
        }, "coop-relay").start();
    }

    /** The catalog's relay for this app: the first enabled one of protocol 1 that takes this version code. */
    static void store(Context context, String catalog) throws org.json.JSONException {
        final JSONObject netplay = new JSONObject(catalog).optJSONObject("netplay");
        final JSONArray relays = netplay != null ? netplay.optJSONArray("relays") : null;
        String chosen = "";
        boolean tooOld = false;
        for (int i = 0; relays != null && i < relays.length() && chosen.isEmpty(); ++i) {
            final Object entry = relays.opt(i);
            if (entry instanceof String) {
                chosen = ((String) entry).trim();
                continue;
            }
            if (!(entry instanceof JSONObject)) continue;
            final JSONObject r = (JSONObject) entry;
            if (!r.optBoolean("enabled", true) || r.optInt("protocol", 1) != 1) continue;
            final String host = r.optString("host").trim();
            if (host.isEmpty()) continue;
            if (r.optInt("appMin", 0) > BuildConfig.VERSION_CODE) {
                tooOld = true;
                continue;
            }
            chosen = host + ":" + r.optInt("port", 52131);
        }
        prefs(context).edit().putString("relay", chosen).putBoolean("update", chosen.isEmpty() && tooOld).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
