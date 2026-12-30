package io.github.dezer04.sb3utage;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The admins' messages on this phone: the two lists as the server gave them last, and which of them were read. The list for
 * everybody is asked for without saying who asks; the one for a member goes with the code the Library has (ModLibrary.earlyKey).
 * Used in the launcher's process only. Whatever goes wrong, the lists read before stay until their messages are over.
 */
final class AppMessages {
    private static final String TAG = "Basara", SITE = "https://basaraserver.ai.id/mods/index.json";
    /** Opening the app again and again asks the server once in this time. */
    private static final long AGAIN_MS = 15 * 60 * 1000;
    private static final int TIMEOUT_MS = 10000;
    /** One question to the server at a time; the other is for what is kept, and never held for long (the screen waits for it). */
    private static final Object ASKING = new Object(), KEPT = new Object();

    private AppMessages() {}

    static SharedPreferences prefs(Context context) { return context.getSharedPreferences("messages", Context.MODE_PRIVATE); }

    private static File file(Context context, boolean own) {
        final File dir = new File(context.getFilesDir(), "messages");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, own ? "own.json" : "all.json");
    }

    // --- what is there -----------------------------------------------------------------------------------

    /** The messages for this phone now, the newest first. */
    static List<MessageList.Message> list(Context context) {
        final List<MessageList.Message> out = new ArrayList<>();
        // The server's clock, as the last answer had it: with a wrong date on the phone nothing would be shown, or for ever.
        final long now = System.currentTimeMillis() + prefs(context).getLong("clock", 0);
        final boolean english = Tr.resolve(new AppSettings(context).language()) == Tr.ENGLISH;
        for (boolean own : new boolean[] {true, false}) {
            final File file = file(context, own);
            if (!file.isFile() || file.length() > MessageList.LIMIT) continue;
            try {
                final String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                for (MessageList.Message m : MessageList.parse(json, own, BuildConfig.VERSION_NAME, english, now)) {
                    boolean twice = false;
                    for (MessageList.Message have : out) twice |= have.id.equals(m.id);
                    if (!twice) out.add(m);
                }
            } catch (IOException | JSONException | RuntimeException e) {
                Log.w(TAG, "messages: " + file.getName() + " can't be read: " + e.getMessage());
            }
        }
        out.sort((a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    static boolean isRead(Context context, String id) { return ids(context, "read").contains(id); }

    static void read(Context context, String id) { add(context, "read", id); }

    static int unread(Context context, List<MessageList.Message> list) {
        final Set<String> read = ids(context, "read");
        int n = 0;
        for (MessageList.Message m : list) if (!read.contains(m.id)) ++n;
        return n;
    }

    /** The ids kept under `what`: "read", or "told" (the player knows of it: a notification, or the bell in the app). */
    static Set<String> ids(Context context, String what) {
        return new HashSet<>(prefs(context).getStringSet(what, java.util.Collections.emptySet()));
    }

    static void add(Context context, String what, String... more) {
        synchronized (KEPT) {
            final Set<String> ids = ids(context, what);
            if (ids.addAll(java.util.Arrays.asList(more))) prefs(context).edit().putStringSet(what, ids).apply();
        }
    }

    // --- the server --------------------------------------------------------------------------------------

    /** Asks the server (network; off the UI thread), unless it was asked just now. Whether anything may have changed. */
    static boolean fetch(Context context) {
        synchronized (ASKING) {
            final long since = System.currentTimeMillis() - prefs(context).getLong("asked", 0);
            if (since >= 0 && since < AGAIN_MS) return false;
            // A test build's library, or the site: a fixed address, so no list from elsewhere can name another.
            final String test = ModLibrary.indexUrl(null), index = test != null ? test : SITE;
            boolean changed = false, reached = false;
            try {
                changed = get(context, false, ModLibrary.resolve(index, "messages.json"), null);
                reached = true;
            } catch (IOException | JSONException | RuntimeException e) {
                Log.i(TAG, "messages: " + e.getMessage());  // offline, or a server without them: nothing to say
            }
            final String key = ModLibrary.earlyKey(context);
            if (key == null || ModLibrary.isMembershipCode(key)) {
                changed |= file(context, true).delete();
            } else if (reached) {
                try {
                    changed |= get(context, true, ModLibrary.resolve(index, "/kreator/early/app/pesan.json"), key);
                } catch (IOException | JSONException | RuntimeException e) {
                    Log.i(TAG, "own messages: " + e.getMessage());
                }
            }
            if (reached) prefs(context).edit().putLong("asked", System.currentTimeMillis()).apply();
            if (changed) forget(context);
            return changed;
        }
    }

    /** One list: kept when it is one. False: it is as it was. Thrown: no answer, or not a list; the one before stays. */
    private static boolean get(Context context, boolean own, String url, String key) throws IOException, JSONException {
        if (url == null) throw new IOException("no address");
        final SharedPreferences prefs = prefs(context);
        final File file = file(context, own);
        final HttpURLConnection c = Updater.open(url);
        try {
            c.setInstanceFollowRedirects(false);  // the code goes to the library itself, nowhere else
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("User-Agent", "SB3Utage/" + BuildConfig.VERSION_NAME + " (Android)");
            c.setRequestProperty("Accept", "application/json");
            if (key != null) {
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setRequestProperty("X-Device", ModLibrary.device(context));
            } else if (url.equals(prefs.getString("from", null)) && prefs.contains("etag") && good(file, own)) {
                c.setRequestProperty("If-None-Match", prefs.getString("etag", ""));
            }
            final int code = c.getResponseCode();
            final long date = c.getHeaderFieldDate("Date", 0);
            if (date > 0) prefs.edit().putLong("clock", date - System.currentTimeMillis()).apply();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) return false;
            // The code is no longer good (ended, or used on another phone): nothing of that account stays here.
            if (own && (code == HttpURLConnection.HTTP_FORBIDDEN || code == HttpURLConnection.HTTP_CONFLICT)) return file.delete();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("the server answered " + code);
            final String json = readAll(c.getInputStream());
            MessageList.parse(json, own, BuildConfig.VERSION_NAME, false, 0);  // thrown when it is something else (a Wi-Fi's login page)
            final boolean same = file.isFile() && json.equals(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (!same) {
                final File fresh = new File(file.getPath() + ".new");
                Files.write(fresh.toPath(), json.getBytes(StandardCharsets.UTF_8));
                Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            if (!own) {
                final String tag = c.getHeaderField("ETag");
                if (tag != null) prefs.edit().putString("from", url).putString("etag", tag).apply();
                else prefs.edit().remove("from").remove("etag").apply();
            }
            return !same;
        } finally {
            c.disconnect();
        }
    }

    /** The copy here can be read: a damaged one is fetched again, not only asked after. */
    private static boolean good(File file, boolean own) {
        try {
            MessageList.parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8), own, BuildConfig.VERSION_NAME, false, 0);
            return true;
        } catch (IOException | JSONException | RuntimeException e) {
            return false;
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream stream = in) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buffer = new byte[8192];
            for (int n; (n = stream.read(buffer)) > 0; ) {
                if (out.size() + n > MessageList.LIMIT) throw new IOException("too long");
                out.write(buffer, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    /** What was read is only remembered for messages that are still listed (a condition or a language doesn't matter here). */
    private static void forget(Context context) {
        final StringBuilder listed = new StringBuilder();
        for (boolean own : new boolean[] {false, true}) {
            try {
                listed.append(new String(Files.readAllBytes(file(context, own).toPath()), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // none
            }
        }
        synchronized (KEPT) {
            final SharedPreferences.Editor edit = prefs(context).edit();
            for (String what : new String[] {"read", "told"}) {
                final Set<String> ids = ids(context, what);
                ids.removeIf(id -> !java.util.regex.Pattern.compile("\"id\"\\s*:\\s*\"" + id + "\"").matcher(listed).find());
                edit.putStringSet(what, ids);
            }
            edit.apply();
        }
    }
}
