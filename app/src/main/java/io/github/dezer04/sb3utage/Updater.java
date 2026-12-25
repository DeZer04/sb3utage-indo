package io.github.dezer04.sb3utage;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Updates from the project's GitHub releases: finds the latest release, streams its Android APK
 * into a PackageInstaller session while checking it against the SHA-256 GitHub lists for the file,
 * and commits it. Android installs it over this app only when it is signed with the same key; the
 * first update asks the player to allow installs from this app and to confirm (UpdateReceiver).
 */
final class Updater {
    /** Newest first. Not releases/latest: GitHub leaves pre-releases out of it, and releases go out as those first. */
    private static final String RELEASES =
            "https://api.github.com/repos/DeZer04/sb3utage-indo/releases?per_page=20";
    /** Every version out there looks for this ending (and so does the site's download button): a release
     *  APK named otherwise is never offered. tools/u-apk.ps1 writes sb3utage-<version>-android-arm64.apk. */
    private static final String APK_SUFFIX = "-android-arm64.apk";
    private static final int TIMEOUT_MS = 15000;

    /** The latest release's Android download. */
    static final class Release {
        String version;   // "0.2.1", from the tag "v0.2.1"
        String apkUrl;
        long size;
        String sha256;    // lowercase hex, or null when GitHub lists none
        /** Older versions must update: `<!-- basara-min-version: 1.1 -->` in the release text. */
        String minVersion;
        /** What changed, from the release texts up to this version: [version, changes(body)], newest first. */
        final java.util.List<String[]> notes = new java.util.ArrayList<>();
        /**
         * GPUs that must take this version, `<!-- basara-required-gpu: PowerVR, Mali-G52 -->` in the
         * release text: parts of the GPU name (GL_RENDERER), any case. A fix for one GPU family.
         */
        final java.util.List<String> requiredGpus = new java.util.ArrayList<>();
        /** This phone's GPU name (AppSettings.gpuName), set by the caller of latest(). */
        String gpu = "";

        /** Must `installed` update before it can play? Older than the minimum, or a GPU this version is required on. */
        boolean required(String installed) {
            return installed != null && ((minVersion != null && isNewer(minVersion, installed))
                    || (requiredGpu() != null && isNewer(version, installed)));
        }

        /** The requiredGpus part this phone's GPU name contains, or null. */
        String requiredGpu() {
            final String name = gpu == null ? "" : gpu.toLowerCase(java.util.Locale.ROOT);
            if (name.isEmpty()) return null;
            for (final String part : requiredGpus) {
                if (name.contains(part.toLowerCase(java.util.Locale.ROOT))) return part;
            }
            return null;
        }

        /** The notes of the versions after `installed`, newest first, at most three. */
        java.util.List<String[]> notesSince(String installed) {
            final java.util.List<String[]> since = new java.util.ArrayList<>();
            for (final String[] note : notes) {
                if (since.size() < 3 && (installed == null || isNewer(note[0], installed))) since.add(note);
            }
            return since;
        }

        Bundle toBundle() {
            final Bundle bundle = new Bundle();
            bundle.putString("version", version);
            bundle.putString("apkUrl", apkUrl);
            bundle.putLong("size", size);
            bundle.putString("sha256", sha256);
            bundle.putString("minVersion", minVersion);
            return bundle;
        }

        static Release from(Bundle bundle) {
            if (bundle == null || bundle.getString("apkUrl") == null) {
                return null;
            }
            final Release release = new Release();
            release.version = bundle.getString("version");
            release.apkUrl = bundle.getString("apkUrl");
            release.size = bundle.getLong("size", -1);
            release.sha256 = bundle.getString("sha256");
            release.minVersion = bundle.getString("minVersion");
            return release;
        }
    }

    interface Progress { void update(long done, long total); }

    private Updater() {}

    /**
     * The newest release, pre-releases included (apkUrl null when it has no Android download), or null
     * when nothing is released yet. Network: call off the UI thread.
     */
    static Release latest() throws IOException {
        final HttpURLConnection connection = open(releaseUrl());
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            final int code;
            try {
                code = connection.getResponseCode();
            } catch (IOException e) {
                // Shown in "Couldn't check for updates"; the cause (DNS, TLS, a timeout) goes into launcher.log.
                throw new IOException(Tr.t("couldn't reach GitHub. Check the internet connection and try again."), e);
            }
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return null;  // nothing released yet
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub answered " + code);
            }
            // The list of releases, or one release object (a test server: debug.basara.update_url).
            final String text = readAll(connection.getInputStream()).trim();
            final JSONArray list = text.startsWith("[") ? new JSONArray(text) : new JSONArray().put(new JSONObject(text));
            Release best = null;
            final java.util.List<String[]> notes = new java.util.ArrayList<>();
            for (int r = 0; r < list.length(); ++r) {
                final JSONObject json = list.getJSONObject(r);
                if (json.optBoolean("draft", false)) continue;
                final Release release = parse(json);
                if (best == null || isNewer(release.version, best.version)) best = release;
                final String changes = changes(json.optString("body", ""));
                if (!changes.isEmpty()) notes.add(new String[] {release.version, changes});
            }
            if (best != null) {
                notes.sort((a, b) -> isNewer(a[0], b[0]) ? -1 : isNewer(b[0], a[0]) ? 1 : 0);
                for (final String[] note : notes) {
                    if (!isNewer(note[0], best.version)) best.notes.add(note);
                }
            }
            return best;
        } catch (JSONException e) {
            throw new IOException("unreadable answer from GitHub: " + e.getMessage());
        } finally {
            connection.disconnect();
        }
    }

    /** One GitHub release: its version from the tag ("v1.0.1"), the APK asset (apkUrl null without one). */
    private static Release parse(JSONObject json) throws JSONException {
        final Release release = new Release();
        release.version = json.getString("tag_name").replaceFirst("^[vV]", "");
        final java.util.regex.Matcher min = java.util.regex.Pattern
                .compile("<!--\\s*basara-min-version:\\s*([0-9.]+)\\s*-->").matcher(json.optString("body", ""));
        if (min.find()) release.minVersion = min.group(1);
        final java.util.regex.Matcher gpus = java.util.regex.Pattern
                .compile("<!--\\s*basara-required-gpu:\\s*([^>]*?)\\s*-->").matcher(json.optString("body", ""));
        if (gpus.find()) {
            for (final String part : gpus.group(1).split(",")) {
                if (!part.trim().isEmpty()) release.requiredGpus.add(part.trim());
            }
        }
        final JSONArray assets = json.getJSONArray("assets");
        for (int i = 0; i < assets.length(); ++i) {
            final JSONObject asset = assets.getJSONObject(i);
            if (asset.getString("name").endsWith(APK_SUFFIX)) {
                release.apkUrl = asset.getString("browser_download_url");
                release.size = asset.optLong("size", -1);
                final String digest = asset.optString("digest", "");
                release.sha256 = digest.startsWith("sha256:") ? digest.substring(7).toLowerCase() : null;
                break;
            }
        }
        return release;
    }

    /**
     * A release text's changes for the update sheet: its sections from the first "###" heading up to
     * "Detail file" (the download line before them, the checksums and links after them left out),
     * without the Markdown marks. One line each: "# " and a heading, "• " and an item, or text.
     */
    static String changes(String body) {
        final StringBuilder out = new StringBuilder();
        boolean started = false;
        for (String line : body.replace("\r", "").split("\n")) {
            line = line.trim();
            if (line.startsWith("###")) {
                final String heading = plain(line.replaceFirst("^#+\\s*", ""));
                if (heading.toLowerCase(java.util.Locale.ROOT).startsWith("detail")) break;
                started = true;
                out.append("# ").append(heading).append('\n');
            } else if (started && !line.isEmpty()) {
                final String text = plain(line.startsWith("- ") ? line.substring(2) : line);
                if (!text.isEmpty()) out.append(line.startsWith("- ") ? "• " : "").append(text).append('\n');
            }
        }
        return out.toString().trim();
    }

    private static String plain(String markdown) {
        return markdown.replaceAll("<!--.*?-->", "").replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                .replace("**", "").replace("`", "").trim();
    }

    /** How the app names its version ("1.0.0"). */
    static String displayVersion(Context context) {
        return installedVersion(context);
    }

    static String installedVersion(Context context) {
        try {
            final PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    /** True when `remote` ("0.2.1") is a later version than `local`. */
    static boolean isNewer(String remote, String local) {
        final String[] a = remote.split("\\."), b = local.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); ++i) {
            final int x = i < a.length ? number(a[i]) : 0, y = i < b.length ? number(b[i]) : 0;
            if (x != y) {
                return x > y;
            }
        }
        // Same numbers: the release "1.2.1-hotfix" is newer than a staging build "1.2.1-hotfix-staging1", and
        // "1.0.7" than the test builds "1.0.7-devNN" before it (they read as 1.0.7: testers were never offered it);
        // the same for a candidate, "1.0.9-rc7".
        return (local.contains("staging") && !remote.contains("staging"))
                || (local.contains("-dev") && !remote.contains("-dev"))
                || (local.contains("-rc") && !remote.contains("-rc"));
    }

    /** May the app hand APKs to the installer? If not, the player turns it on in system settings. */
    static boolean canInstall(Context context) {
        return context.getPackageManager().canRequestPackageInstalls();
    }

    /**
     * Downloads `release` straight into an install session and commits it. Returns when the
     * system has it; UpdateReceiver hears the result (or asks the player to confirm). Off the UI
     * thread.
     */
    static void downloadAndInstall(Context context, Release release, Progress progress) throws IOException {
        final PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        final PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        if (release.size > 0) {
            params.setSize(release.size);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            // Once this app installed the game, Android 12+ lets later updates skip the confirmation.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        final int sessionId = installer.createSession(params);
        final PackageInstaller.Session session = installer.openSession(sessionId);
        boolean committed = false;
        try {
            final MessageDigest sha256;
            try {
                sha256 = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("SHA-256 unavailable");
            }
            final HttpURLConnection connection = open(release.apkUrl);
            try {
                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    throw new IOException("the download answered " + connection.getResponseCode());
                }
                final long total = release.size > 0 ? release.size : connection.getContentLengthLong();
                try (InputStream in = connection.getInputStream();
                     OutputStream out = session.openWrite("base.apk", 0, total > 0 ? total : -1)) {
                    final byte[] buffer = new byte[1 << 16];
                    long done = 0;
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        out.write(buffer, 0, n);
                        sha256.update(buffer, 0, n);
                        done += n;
                        progress.update(done, total);
                    }
                    session.fsync(out);
                }
            } finally {
                connection.disconnect();
            }
            if (release.sha256 != null && !release.sha256.equals(hex(sha256.digest()))) {
                throw new IOException(Tr.t("the download doesn't match the release's checksum"));
            }
            final Intent result = new Intent(context, UpdateReceiver.class);
            final PendingIntent sender = PendingIntent.getBroadcast(context, sessionId, result,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(sender.getIntentSender());
            committed = true;
        } finally {
            if (!committed) {
                session.abandon();
            }
            session.close();
        }
    }

    /**
     * Testing: `adb shell setprop debug.basara.update_url http://localhost:PORT/latest.json` (with
     * `adb reverse`) reads a stand-in release from a local server. The installer still accepts only
     * an APK signed with this app's key.
     */
    private static String releaseUrl() {
        return debugProperty("debug.basara.update_url", RELEASES);
    }

    /** A `debug.basara.*` system property, or `fallback` when it isn't set. */
    static String debugProperty(String name, String fallback) {
        try {
            final String value = (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, name);
            if (value != null && !value.isEmpty()) {
                return value;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // No override.
        }
        return fallback;
    }

    static HttpURLConnection open(String url) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setInstanceFollowRedirects(true);  // GitHub's downloads redirect to its file host
        connection.setRequestProperty("User-Agent", "Basara-Android-Updater");
        return connection;
    }

    static String readAll(InputStream in) throws IOException {
        try (InputStream stream = in) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buffer = new byte[8192];
            for (int n; (n = stream.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    private static int number(String part) {
        int value = 0;
        for (int i = 0; i < part.length() && Character.isDigit(part.charAt(i)); ++i) {
            value = value * 10 + (part.charAt(i) - '0');
        }
        return value;
    }

    private static String hex(byte[] bytes) {
        final StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            text.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return text.toString();
    }
}
