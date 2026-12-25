package io.github.dezer04.sb3utage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Where the launcher's patches come from: the online list (patches.json beside the releases) and .patch
 * files on the phone (SB3Utage/Patch, Download). One Choice per patch id, in the list's order: Full
 * Patch Indo, Full Indo + Sin-Nohara Textures and Deskripsi Only always, any other found after them.
 */
final class PatchCatalog {
    /**
     * The online list: {"patches":[{"id","name","version","description","url","size","sha256"}], "patches2":[...]}.
     * patches2 holds the format 2 patches (with textures): apps before 1.0.4 read only "patches", so they
     * don't offer a download they can't install.
     */
    static final String CATALOG_URL = "https://raw.githubusercontent.com/DeZer04/sb3utage-indo/main/patches.json";

    /** One patch in the launcher's list: what is installed, what can be downloaded, what is on the phone. */
    static final class Choice {
        final String id;
        String name, description;
        GamePatch.Info installed;
        GamePatch.Info local;      // a .patch on the phone
        Online online;             // the online list's entry

        Choice(String id, String name, String description) {
            this.id = id;
            this.name = name;
            this.description = description;
        }

        /** The newest version there is to install (on the phone or online), or null. */
        String newest() {
            final String l = local != null ? local.version : null, o = online != null ? online.version : null;
            if (l == null) return o;
            if (o == null) return l;
            return Updater.isNewer(o, l) ? o : l;
        }

        /** Something newer than what is installed (or anything, when nothing is). */
        boolean installable() {
            final String newest = newest();
            return newest != null && (installed == null || Updater.isNewer(newest, installed.version));
        }
    }

    static final class Online {
        String version, url, sha256;
        long size;
        String from;  // an update: the version it goes over
        /** Small updates to this version (tools/u_patch_update.py), each from one older version. */
        final List<Online> updates = new ArrayList<>();
    }

    /**
     * A mod in the online list: "mods": [{"id", "name", "version", "author", "description", "url", "size", "sha256",
     * "app_min", "preview"}]. Apps before 1.0.8.1 don't read the key.
     */
    static final class OnlineMod {
        String id, name, version, author = "", description = "", url, sha256, appMin = "", preview;
        String claimUrl;  // a paid mod of the mod library: where its purchase code gets the download (ModLibrary.claim)
        String appOnlyIndex;  // a mod only the app may fetch: the list that gives its link (ModLibrary.appLink)
        final Map<String, String> headers = new java.util.HashMap<>();  // sent with the download, to its own address only
        long size;
    }

    private PatchCatalog() {}

    /** The online list's mods (fetchOnline's text): none when it has none or can't be read. */
    static List<OnlineMod> mods(String json) {
        final List<OnlineMod> mods = new ArrayList<>();
        if (json == null) return mods;
        try {
            final JSONArray list = new JSONObject(json).optJSONArray("mods");
            for (int i = 0; list != null && i < list.length(); ++i) {
                final JSONObject o = list.optJSONObject(i);
                if (o == null || !o.has("url") || !o.has("version")) continue;
                final OnlineMod m = new OnlineMod();
                m.id = o.optString("id", "");
                if (!m.id.matches(ModPackage.ID)) continue;
                m.name = o.optString("name", m.id);
                m.version = o.getString("version");
                m.author = o.optString("author", "");
                m.description = o.optString("description", "");
                m.url = o.getString("url");
                m.size = o.optLong("size");
                m.sha256 = o.optString("sha256", null);
                m.appMin = o.optString("app_min", "");
                m.preview = o.optString("preview", null);
                mods.add(m);
            }
        } catch (org.json.JSONException ignored) {
            // a list this version can't read: the mods on the phone still show
        }
        return mods;
    }

    /** The list as known without the network: installed patches and .patch files on the phone. */
    static List<Choice> local() {
        final Map<String, Choice> choices = new LinkedHashMap<>();
        choices.put(GamePatch.FULL, new Choice(GamePatch.FULL, "Full Patch Indo",
                Tr.t("The whole game in Indonesian: menus, story, items and descriptions.")));
        choices.put(GamePatch.FULL_SN, new Choice(GamePatch.FULL_SN, Tr.t("Full Indo + Sin-Nohara Textures"),
                Tr.t("Full Patch Indo with Sin-Nohara's texture mod: their menus and titles where they made them, "
                        + "Full Patch Indo everywhere else.")));
        choices.put(GamePatch.DESC, new Choice(GamePatch.DESC, Tr.t("Descriptions Only"),
                Tr.t("Only the descriptions are in Indonesian; the rest of the game stays Japanese.")));
        for (File file : patchFiles()) {
            try {
                final GamePatch.Info info = GamePatch.read(file);
                if (info.updateFrom != null) continue;  // an update is not a patch of its own (download() gets it)
                final Choice choice = choice(choices, info.id, info.name, info.description);
                if (choice.local == null || Updater.isNewer(info.version, choice.local.version)) choice.local = info;
            } catch (IOException ignored) {
                // not a patch, or not whole yet (still downloading)
            }
        }
        for (GamePatch.Info info : GamePatch.installedAll()) {
            final String about = info.id.equals(GamePatch.MANUAL)
                    ? Tr.t("Copied by hand into SB3Utage/Riivolution.") : info.description;
            choice(choices, info.id, info.name, about).installed = info;
        }
        return new ArrayList<>(choices.values());
    }

    private static Choice choice(Map<String, Choice> choices, String id, String name, String description) {
        Choice choice = choices.get(id);
        if (choice == null) {
            choice = new Choice(id, name, description);
            choices.put(id, choice);
        }
        return choice;
    }

    /** The .patch files in SB3Utage/Patch and Download (not their subfolders). */
    static List<File> patchFiles() {
        final List<File> files = new ArrayList<>();
        for (File dir : new File[] {AppFiles.homeSub("Patch"), FileBrowser.downloads()}) {
            final File[] found = dir != null ? dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".patch")) : null;
            if (found != null) for (File file : found) if (file.isFile()) files.add(file);
        }
        return files;
    }

    /**
     * The online list's text (network; off the UI thread), or null when there is none yet (404). Thrown
     * when it can't be reached.
     */
    static String fetchOnline() throws IOException {
        final HttpURLConnection connection = Updater.open(Updater.debugProperty("debug.basara.patch_catalog", CATALOG_URL));
        try {
            final int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (code != HttpURLConnection.HTTP_OK) throw new IOException(Tr.t("The patch list answered ") + code);
            return Updater.readAll(connection.getInputStream());
        } finally {
            connection.disconnect();
        }
    }

    /** Adds the online list's entries (fetchOnline's text) to `choices`; a list that can't be read adds nothing. */
    static void merge(List<Choice> choices, String json) {
        if (json == null) return;
        try {
            final JSONObject list = new JSONObject(json);
            merge(choices, list.getJSONArray("patches"));
            final JSONArray more = list.optJSONArray("patches2");
            if (more != null) merge(choices, more);
        } catch (org.json.JSONException ignored) {
            // a list this version can't read: the patches on the phone still show
        }
    }

    private static void merge(List<Choice> choices, JSONArray patches) {
        try {
            for (int i = 0; i < patches.length(); ++i) {
                final JSONObject p = patches.getJSONObject(i);
                final String id = p.getString("id");
                if (!id.matches("[a-z0-9_-]{1,32}") || id.equals(GamePatch.MANUAL)) continue;
                Choice choice = null;
                for (Choice c : choices) if (c.id.equals(id)) choice = c;
                if (choice == null) {
                    choice = new Choice(id, p.optString("name", id), p.optString("description", ""));
                    choices.add(choice);
                }
                if (p.has("name")) choice.name = p.getString("name");
                if (p.has("description")) choice.description = p.getString("description");
                final Online online = new Online();
                online.version = p.getString("version");
                online.url = p.getString("url");
                online.size = p.optLong("size");
                online.sha256 = p.optString("sha256", null);
                // "updates": [{"from", "url", "size", "sha256"}]: apps before 1.0.6.2 ignore it and take the whole patch.
                final JSONArray updates = p.optJSONArray("updates");
                for (int u = 0; updates != null && u < updates.length(); ++u) {
                    final JSONObject up = updates.optJSONObject(u);
                    if (up == null || !up.has("from") || !up.has("url")) continue;
                    final Online update = new Online();
                    update.version = online.version;
                    update.from = up.getString("from");
                    update.url = up.getString("url");
                    update.size = up.optLong("size");
                    update.sha256 = up.optString("sha256", null);
                    online.updates.add(update);
                }
                choice.online = online;
            }
        } catch (org.json.JSONException ignored) {
            // a list this version can't read: the patches on the phone still show
        }
    }

    /**
     * Downloads `choice`'s online patch to SB3Utage/Patch (going on from a stopped download), checks
     * it and returns it read. Off the UI thread; returns null when `cancel` was set.
     */
    static GamePatch.Info download(Choice choice, Updater.Progress progress, AtomicBoolean cancel) throws IOException {
        final Online online = source(choice);
        final File dir = AppFiles.homeSub("Patch");
        if (dir == null) throw new IOException(Tr.t("Allow file access first."));
        final String version = online.version + (online.from != null ? "-from-" + online.from : "");
        final File file = new File(dir, "sb3utage-" + choice.id + "-" + version.replaceAll("[^0-9A-Za-z._-]", "_") + ".patch");
        final File part = new File(dir, file.getName() + ".part");
        if (online.size > 0 && dir.getUsableSpace() < online.size - part.length() + (32L << 20)) {
            throw new IOException(String.format(Locale.ROOT, Tr.t("Not enough space: the download needs %.0f MB, %.0f MB is free."),
                    online.size / 1e6, dir.getUsableSpace() / 1e6));
        }
        long have = part.isFile() ? part.length() : 0;
        if (online.size > 0 && have > online.size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            have = 0;
        }
        final HttpURLConnection connection = Updater.open(online.url);
        try {
            if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
            final int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_OK) {
                have = 0;  // the server sends it from the start
            } else if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException(Tr.t("The download answered ") + code);
            }
            final long total = online.size > 0 ? online.size : have + connection.getContentLengthLong();
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(part, have > 0)) {
                final byte[] buffer = new byte[1 << 16];
                long done = have;
                for (int n; (n = in.read(buffer)) > 0; ) {
                    if (cancel.get()) return null;
                    out.write(buffer, 0, n);
                    done += n;
                    progress.update(done, total);
                }
            }
        } finally {
            connection.disconnect();
        }
        if (online.size > 0 && part.length() != online.size) throw new IOException(Tr.t("The download stopped. Try again."));
        if (online.sha256 != null && !online.sha256.isEmpty() && !online.sha256.equalsIgnoreCase(sha256(part))) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException(Tr.t("The download is damaged. Try again."));
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        if (!part.renameTo(file)) throw new IOException(Tr.t("Couldn't write ") + file);
        return GamePatch.read(file);
    }

    /**
     * What a download of `choice` fetches: the small update when the online list has one from the version on
     * the phone (installed, or the one an update that stopped half way was going over), else the whole
     * patch. Null: nothing online.
     */
    static Online source(Choice choice) {
        final Online online = choice.online;
        if (online == null) return null;
        final String base = GamePatch.updateBase(choice.id);
        if (base != null) {
            for (Online update : online.updates) if (update.from.equals(base)) return update;
        }
        return online;
    }

    /**
     * Whether the .patch on the phone can stand in for the online list's file: anything but the same version
     * can (an older one is downloaded over anyway, a newer one is a test build), the same version only when it
     * is that file (size and SHA-256). A copy downloaded some other way, a browser or a download manager into
     * Download, can come out damaged in the middle with both ends whole: it reads as a patch, then stops with
     * "The patch is damaged" while installing, every time. Off the UI thread: it reads the whole file.
     */
    static boolean matchesOnline(Choice choice) throws IOException {
        final Online online = choice.online;
        if (online == null || choice.local == null || online.sha256 == null || online.sha256.isEmpty()
                || !online.version.equals(choice.local.version)) {
            return true;
        }
        final File file = choice.local.file;
        if (online.size > 0 && file.length() != online.size) return false;
        return online.sha256.equalsIgnoreCase(sha256(file));
    }

    private static String sha256(File file) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable");
        }
        try (InputStream in = new java.io.FileInputStream(file)) {
            final byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        final StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    /** A downloaded .patch (in SB3Utage/Patch) once it is installed: the installed copy is what counts. */
    static boolean isDownload(File file) {
        final File dir = AppFiles.homeSub("Patch");
        return dir != null && dir.equals(file.getParentFile()) && file.getName().startsWith("sb3utage-");
    }
}
