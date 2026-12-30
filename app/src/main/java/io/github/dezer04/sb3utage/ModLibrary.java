package io.github.dezer04.sb3utage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The mod library (server/modlib/FORMAT.md): an index.json of mods on a web server, each a content-addressed
 * .sb3umod with its SHA-256 and preview. Where it is, in this order: the debug.basara.mod_library property, the
 * build's -PbasaraModLibrary (BuildConfig.MOD_LIBRARY), the online list's "mods_library" (patches.json). Without
 * any, the library shows the online list's own "mods". A download goes through Mods.download (size and SHA-256
 * checked, then Mods.install), like the online list's mods.
 */
final class ModLibrary {
    static final int FORMAT_VERSION = 1;
    private static final long INDEX_LIMIT = 8L << 20, PREVIEW_LIMIT = 1L << 20;

    /** One mod of the library, its latest version on top and every version under `versions`. */
    static final class Entry {
        String id, name, version, author = "", description = "", url, sha256, appMin = "", preview, license = "";
        String updated = "", added = "";
        long size;
        boolean basesAny = true, hasTextures;
        /** From the library's moderator, not from the package. */
        boolean official, dlc;
        /** Only the app may fetch it (FORMAT.md, access `app`), with a short-lived link from the list at appOnlyIndex (loadEarly). */
        boolean appOnly;
        String appOnlyIndex;
        /** The same for a mod that is open to everybody ("app_url" in the place of "url"): no code, the app says that it is one. */
        boolean fromApp;
        /** Early access: only a member's list has it (loadEarly). */
        boolean early;
        /** Early access: when it opens to everybody by itself (ms, the server's clock); 0: not said. */
        long opens;
        /** A character of the project's that is still to come (`soon`, "announced"): nobody gets a file of it yet, members neither. */
        boolean announced;
        /** What the server says about when, one line for the player; "" for nothing. */
        String note = "";
        /** How many players like it, how often it was downloaded, the points both make, and whether they make it popular (loadLikes). */
        int likes, downloads, points;
        boolean popular;
        /** The package's format_version, and the names of the extra playable characters it brings (format 2). */
        int format = 1;
        final List<String> newCharacters = new ArrayList<>();
        /** How many times the original's size its biggest 3D model is, when that may slow a phone down; else 0. */
        double heavy;
        boolean creatorVerified;  // its creator is a Verified Creator on the server (creator_verified)
        /** A paid mod (FORMAT.md, "Paid mods"): its price, the page that sells the code, where the code is traded. */
        long price;
        String currency = "", buyUrl, claimUrl;
        /** The creator's own donation page (https), or null. It has nothing to do with the price. */
        String donateUrl;
        final List<String> tested = new ArrayList<>(), texturesBase = new ArrayList<>(), requires = new ArrayList<>(),
                conflicts = new ArrayList<>(), tags = new ArrayList<>(), characters = new ArrayList<>(),
                touches = new ArrayList<>();
        final List<Version> versions = new ArrayList<>();
        /** The newest version, when it asks for a newer app and this entry stands for an older one that plays here (older); else null. */
        Version newest;

        /** What Mods.download takes: the same fields as the online list's mods. */
        PatchCatalog.OnlineMod online() {
            final PatchCatalog.OnlineMod m = new PatchCatalog.OnlineMod();
            m.id = id;
            m.name = name;
            m.version = version;
            m.author = author;
            m.description = description;
            m.url = url;
            m.size = size;
            m.sha256 = sha256;
            m.appMin = appMin;
            m.preview = preview;
            m.claimUrl = claimUrl;
            m.appOnlyIndex = appOnlyIndex;
            if (fromApp) m.headers.put("X-App-Only", "1");
            return m;
        }

        /** Text the search looks in. */
        String haystack() {
            return (name + " " + id + " " + author + " " + description + " " + String.join(" ", tags) + " "
                    + (official ? "official resmi " : "") + (dlc ? "dlc " : "") + (early ? "early access " : "")
                    + String.join(" ", characters)).toLowerCase(Locale.ROOT);
        }
    }

    static final class Version extends ModVersions.One {
        String date = "", notes = "";
        boolean fromApp;  // as Entry.fromApp
    }

    /** The list as read, with where it came from. */
    static final class Listing {
        final List<Entry> mods = new ArrayList<>();
        String source;          // the index URL, or null: the online list's mods
        String title = "";
        long fetched;           // when the shown copy was fetched (ms), 0: never
        boolean stale;          // the server couldn't be reached: a saved copy shows
        String error;           // why it couldn't be read (with or without a saved copy)
        boolean liked;          // the server said how many likes the mods have
        String earlyError;      // why the early access mods aren't in it, although a code is saved
        /** What isn't open yet (FORMAT.md, `soon`): early access mods with a day, for who isn't a member, and characters that are announced. Name, words and picture, no file or version. */
        final List<Entry> soon = new ArrayList<>();
        private long clock;     // the server's time at elapsedRealtime() 0, from the answer; 0: it didn't answer

        /** The server's time (ms), whatever the phone's clock says; 0 when it is not known. */
        long now() { return clock == 0 ? 0 : clock + SystemClock.elapsedRealtime(); }
    }

    private ModLibrary() {}

    // --- where -----------------------------------------------------------------------------------------

    /** The index URL (…/index.json), or null when the library is not set anywhere. */
    static String indexUrl(String catalogJson) {
        String url = Updater.debugProperty("debug.basara.mod_library", "");
        if (url.isEmpty()) url = BuildConfig.MOD_LIBRARY;
        if (url.isEmpty() && catalogJson != null) {
            try {
                url = new JSONObject(catalogJson).optString("mods_library", "");
            } catch (JSONException ignored) {
                url = "";
            }
        }
        url = url.trim();
        if (url.isEmpty() || !(url.startsWith("https://") || url.startsWith("http://"))) return null;
        return url.endsWith(".json") ? url : url + (url.endsWith("/") ? "" : "/") + "index.json";
    }

    // --- reading ----------------------------------------------------------------------------------------

    /**
     * The library (network; off the UI thread). A saved copy answers when the server can't be reached or says it
     * is unchanged (ETag). Never thrown: a listing with `error` and no mods when there is nothing to show.
     */
    static Listing load(Context context, String catalogJson) {
        String at = indexUrl(catalogJson);
        // The online list can't be read (offline), and it says where the library is: the library read last.
        if (at == null && catalogJson == null) at = lastUrl(context);
        final String url = at;
        final Listing out = new Listing();
        if (url == null) {
            // No library anywhere: the online list's own mods, as a library.
            out.source = null;
            for (PatchCatalog.OnlineMod m : PatchCatalog.mods(catalogJson)) out.mods.add(fromOnline(m));
            out.fetched = System.currentTimeMillis();
            return out;
        }
        out.source = url;
        final File dir = cacheDir(context);
        final File saved = new File(dir, "index.json"), meta = new File(dir, "index.meta");
        String etag = null, savedUrl = null;
        long savedAt = 0;
        try {
            final String[] m = readText(meta, 4096).split("\n");
            savedUrl = m[0];
            etag = m.length > 1 && !m[1].isEmpty() ? m[1] : null;
            savedAt = m.length > 2 ? Long.parseLong(m[2]) : 0;
        } catch (IOException | RuntimeException ignored) {
            // nothing saved
        }
        final boolean haveSaved = url.equals(savedUrl) && saved.isFile();
        String text = null;
        try {
            final HttpURLConnection c = Updater.open(url);
            try {
                c.setRequestProperty("User-Agent", "SB3Utage/" + BuildConfig.VERSION_NAME + " (Android)");
                c.setRequestProperty("Accept", "application/json");
                if (haveSaved && etag != null) c.setRequestProperty("If-None-Match", etag);
                final int code = c.getResponseCode();
                final long date = c.getHeaderFieldDate("Date", 0);
                if (date > 0) out.clock = date - SystemClock.elapsedRealtime();
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED && haveSaved) {
                    text = readText(saved, INDEX_LIMIT);
                    savedAt = System.currentTimeMillis();
                    writeText(meta, url + "\n" + etag + "\n" + savedAt);
                } else if (code == HttpURLConnection.HTTP_OK) {
                    text = new String(readAll(c.getInputStream(), INDEX_LIMIT), StandardCharsets.UTF_8);
                    parse(text, url, new Listing());  // thrown when it isn't a library: not saved then
                    writeText(saved, text);
                    savedAt = System.currentTimeMillis();
                    final String tag = c.getHeaderField("ETag");
                    writeText(meta, url + "\n" + (tag != null ? tag : "") + "\n" + savedAt);
                } else {
                    throw new IOException(Tr.t("The mod library answered ") + code);
                }
            } finally {
                c.disconnect();
            }
        } catch (IOException | JSONException | RuntimeException e) {
            out.error = e.getMessage() != null ? e.getMessage() : e.toString();
            if (haveSaved) {
                try {
                    text = readText(saved, INDEX_LIMIT);
                    out.stale = true;
                } catch (IOException ignored) {
                    text = null;
                }
            }
        }
        if (text == null) return out;
        try {
            parse(text, url, out);
            loadEarly(context, url, out);
            for (Entry e : out.mods) out.soon.removeIf(x -> x.id.equals(e.id));  // a member has it already
            loadLikes(url, out);
            out.fetched = savedAt;
        } catch (JSONException | IOException e) {
            out.mods.clear();
            out.error = e.getMessage();
        }
        return out;
    }

    /** A mod's name in the library as it was read last (no network), or its id. */
    static String savedName(Context context, String id) {
        try {
            final JSONObject index = new JSONObject(readText(new File(cacheDir(context), "index.json"), INDEX_LIMIT));
            for (String list : new String[] {"mods", "soon"}) {
                final JSONArray mods = index.optJSONArray(list);
                for (int i = 0; mods != null && i < mods.length(); ++i) {
                    final JSONObject m = mods.optJSONObject(i);
                    if (m != null && id.equals(m.optString("id")) && !m.optString("name").trim().isEmpty()) return m.optString("name").trim();
                }
            }
        } catch (IOException | JSONException | RuntimeException ignored) {
            // no library read yet
        }
        return id;
    }

    /** A member's early access mods (FORMAT.md, "Membership"), on top of the public ones. Never saved: they may end. */
    private static void loadEarly(Context context, String base, Listing out) {
        final String key = earlyKey(context);
        final String url = resolve(base, "/kreator/early/index.json");
        if (key == null || out.stale || !sameOrigin(base, url)) return;
        if (isMembershipCode(key)) {  // saved before the window told the two apart
            out.earlyError = membershipCodeHint();
            return;
        }
        try {
            for (Entry e : earlyIndex(url, key, device(context)).mods) {
                e.early = true;
                if (e.appOnly) e.appOnlyIndex = url;
                out.mods.removeIf(x -> x.id.equals(e.id));
                out.mods.add(e);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            out.earlyError = e.getMessage() != null ? e.getMessage() : e.toString();
        }
    }

    private static Listing earlyIndex(String url, String key, String device) throws IOException, JSONException {
        final HttpURLConnection c = Updater.open(url);
        try {
            c.setInstanceFollowRedirects(false);  // the code goes to the library itself, nowhere else
            c.setRequestProperty("User-Agent", "SB3Utage/" + BuildConfig.VERSION_NAME + " (Android)");
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("X-Device", device);  // a code is for one phone: the first that uses it
            c.setRequestProperty("X-App-Only", "1");  // this app sends both with a download too (appLink)
            final int status = c.getResponseCode();
            if (status == HttpURLConnection.HTTP_CONFLICT) {
                throw new IOException(Tr.t("This early access code is used on another phone. Make a new one on the Membership page."));
            }
            if (status == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new IOException(Tr.t("The early access code is wrong, or the membership has ended."));
            }
            if (status != HttpURLConnection.HTTP_OK) throw new IOException(Tr.t("The mod library answered ") + status);
            final Listing got = new Listing();
            parse(new String(readAll(c.getInputStream(), INDEX_LIMIT), StandardCharsets.UTF_8), url, got);
            return got;
        } finally {
            c.disconnect();
        }
    }

    /**
     * A mod that only the app may fetch: its link is good for minutes, so it is asked for right before the download, and the
     * member's code goes with it (network; off the UI thread).
     */
    static void appLink(Context context, PatchCatalog.OnlineMod m) throws IOException {
        final String key = earlyKey(context);
        if (key == null) throw new IOException(Tr.t("The early access code is wrong, or the membership has ended."));
        try {
            for (Entry e : earlyIndex(m.appOnlyIndex, key, device(context)).mods) {
                if (!e.id.equals(m.id) || !sameOrigin(m.appOnlyIndex, e.url)) continue;
                if (!e.version.equals(m.version)) break;
                m.url = e.url;
                m.size = e.size;
                m.sha256 = e.sha256;
                m.headers.put("Authorization", "Bearer " + key);
                m.headers.put("X-Device", device(context));
                return;
            }
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        }
        throw new IOException(Tr.t("The mod library has another version now. Refresh the list and try again."));
    }

    /** The likes, given on the library's site, and the downloads (FORMAT.md). Without them the list is as it was. */
    private static void loadLikes(String base, Listing out) {
        final String url = resolve(base, "/kreator/suka");
        if (out.stale || !sameOrigin(base, url)) return;
        try {
            final HttpURLConnection c = Updater.open(url);
            try {
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                c.setRequestProperty("User-Agent", "SB3Utage/" + BuildConfig.VERSION_NAME + " (Android)");
                c.setRequestProperty("Accept", "application/json");
                if (c.getResponseCode() != HttpURLConnection.HTTP_OK) return;
                final JSONObject got = new JSONObject(new String(readAll(c.getInputStream(), INDEX_LIMIT), StandardCharsets.UTF_8));
                final JSONObject mods = got.getJSONObject("mods");
                final List<String> popular = new ArrayList<>();
                strings(got.optJSONArray("popular"), popular);
                for (Entry e : out.mods) {
                    final JSONObject n = e.early ? null : mods.optJSONObject(e.id);
                    if (n == null) continue;
                    e.likes = n.optInt("total");
                    e.downloads = n.optInt("downloads");
                    e.points = n.optInt("points");
                    e.popular = popular.contains(e.id);
                }
                out.liked = true;
            } finally {
                c.disconnect();
            }
        } catch (IOException | JSONException | RuntimeException ignored) {
            // another server's library, or the portal is being restarted
        }
    }

    /** The library read last, when its copy is still there (HTTPS only: not a test build's on the LAN), or null. */
    private static String lastUrl(Context context) {
        try {
            final File dir = cacheDir(context);
            final String url = readText(new File(dir, "index.meta"), 4096).split("\n")[0];
            return url.startsWith("https://") && new File(dir, "index.json").isFile() ? url : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** index.json's mods into `out`; URLs made absolute against `base`. Thrown when it isn't a library this reads. */
    static void parse(String json, String base, Listing out) throws JSONException, IOException {
        final JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            throw new IOException(Tr.t("Not a mod library."));  // a web page: a Wi-Fi sign-in, the host's own error
        }
        if (!"sb3umod-library".equals(root.optString("format"))) throw new IOException(Tr.t("Not a mod library."));
        if (root.optInt("format_version", 0) > FORMAT_VERSION) {
            throw new IOException(Tr.t("The mod library needs a newer SB3Utage."));
        }
        out.title = root.optString("title", "");
        final JSONArray mods = root.optJSONArray("mods");
        for (int i = 0; mods != null && i < mods.length(); ++i) {
            final JSONObject o = mods.optJSONObject(i);
            if (o == null) continue;
            final Entry e = new Entry();
            e.id = o.optString("id", "");
            e.version = o.optString("version", "");
            e.sha256 = o.optString("sha256", "").toLowerCase(Locale.ROOT);
            String url = resolve(base, o.optString("url", ""));
            e.appOnly = o.optBoolean("app_only", false);
            if (url == null && e.appOnly) {
                url = resolve(base, o.optString("app_url", ""));
                e.fromApp = sameOrigin(base, url);
                if (!e.fromApp) url = null;
            }
            // Library mods are always pinned by their SHA-256: one without it is not offered.
            if (!e.id.matches(ModPackage.ID) || e.version.isEmpty() || !e.sha256.matches("[0-9a-f]{64}")) continue;
            final JSONObject paid = o.optJSONObject("paid");
            if (paid != null) {
                e.price = paid.optLong("price");
                e.currency = paid.optString("currency", "");
                final String buy = paid.optString("buy_url", "");
                e.buyUrl = buy.startsWith("https://") ? buy : null;
                e.claimUrl = resolve(base, paid.optString("claim", ""));
                // The code goes to the library itself, nowhere else.
                if (e.price <= 0 || !sameOrigin(base, e.claimUrl)) continue;
            } else if (url == null) {
                continue;
            }
            final List<String> badges = new ArrayList<>();
            strings(o.optJSONArray("badges"), badges);
            e.official = badges.contains("official");
            e.dlc = badges.contains("dlc");
            final JSONArray heavy = o.optJSONArray("heavy");
            for (int h = 0; heavy != null && h < heavy.length(); ++h) {
                final JSONObject model = heavy.optJSONObject(h);
                if (model != null) e.heavy = Math.max(e.heavy, model.optDouble("times", 0));
            }
            if (!"S3HJ08".equals(o.optString("game", "S3HJ08"))) continue;
            e.url = url;
            e.name = o.optString("name", e.id);
            if (e.name.trim().isEmpty()) e.name = e.id;
            e.author = o.optString("author", "");
            e.creatorVerified = o.optBoolean("creator_verified", false);
            final String donate = o.isNull("donate_url") ? "" : o.optString("donate_url", "");
            e.donateUrl = donate.matches("https://[A-Za-z0-9.-]+(/[!-~]*)?") && donate.length() <= 200 ? donate : null;
            e.description = o.optString("description", "");
            e.license = o.optString("license", "");
            e.size = o.optLong("size");
            e.appMin = o.optString("app_min", "");
            e.format = o.optInt("package_format", 1);
            final JSONArray fresh = o.optJSONArray("new_characters");
            for (int k = 0; fresh != null && k < fresh.length(); ++k) {
                final JSONObject c = fresh.optJSONObject(k);
                if (c != null && !c.optString("name", "").isEmpty()) e.newCharacters.add(c.optString("name"));
            }
            final String preview = o.isNull("preview") ? "" : o.optString("preview", "");
            e.preview = preview.isEmpty() ? null : resolve(base, preview);
            final JSONObject bases = o.optJSONObject("bases");
            if (bases != null) {
                e.basesAny = bases.optBoolean("any", true);
                strings(bases.optJSONArray("tested"), e.tested);
            }
            final Object tb = o.opt("textures_base");
            if (tb instanceof String && !((String) tb).isEmpty()) e.texturesBase.add((String) tb);
            else strings(o.optJSONArray("textures_base"), e.texturesBase);
            strings(o.optJSONArray("requires"), e.requires);
            strings(o.optJSONArray("conflicts"), e.conflicts);
            strings(o.optJSONArray("tags"), e.tags);
            strings(o.optJSONArray("characters"), e.characters);
            strings(o.optJSONArray("touches"), e.touches);
            e.hasTextures = o.optBoolean("has_textures", e.tags.contains("textures"));
            e.opens = time(o.optString("opens", ""));
            e.updated = o.optString("updated", "");
            e.added = o.optString("added", "");
            final JSONArray versions = o.optJSONArray("versions");
            for (int v = 0; versions != null && v < versions.length(); ++v) {
                final JSONObject vo = versions.optJSONObject(v);
                if (vo == null) continue;
                final Version ver = new Version();
                ver.version = vo.optString("version", "");
                ver.date = vo.optString("date", "");
                ver.notes = vo.optString("notes", "");
                ver.appMin = vo.optString("app_min", "");
                ver.size = vo.optLong("size");
                ver.sha256 = vo.optString("sha256", "").toLowerCase(Locale.ROOT);
                ver.format = vo.optInt("package_format", 0);
                ver.url = resolve(base, vo.isNull("url") ? "" : vo.optString("url", ""));
                if (ver.url == null) {
                    ver.url = resolve(base, vo.optString("app_url", ""));
                    ver.fromApp = sameOrigin(base, ver.url);
                    if (!ver.fromApp) ver.url = null;
                }
                if (!ver.version.isEmpty()) e.versions.add(ver);
            }
            if (e.price == 0 && tooNew(e)) older(e);
            out.mods.add(e);
        }
        final JSONArray soon = root.optJSONArray("soon");
        for (int i = 0; soon != null && i < soon.length(); ++i) {
            final JSONObject o = soon.optJSONObject(i);
            if (o == null) continue;
            final Entry e = new Entry();
            e.id = o.optString("id", "");
            e.opens = time(o.optString("opens", ""));
            if (!e.id.matches(ModPackage.ID)) continue;
            e.announced = o.optBoolean("announced") || e.opens == 0;
            e.early = !e.announced;
            e.note = o.optString("note", "").trim();
            e.creatorVerified = o.optBoolean("creator_verified");
            e.name = o.optString("name", e.id);
            if (e.name.trim().isEmpty()) e.name = e.id;
            e.version = "";
            e.author = o.optString("author", "");
            e.description = o.optString("description", "");
            final List<String> badges = new ArrayList<>();
            strings(o.optJSONArray("badges"), badges);
            e.official = badges.contains("official");
            e.dlc = badges.contains("dlc");
            final String preview = o.isNull("preview") ? "" : o.optString("preview", "");
            e.preview = preview.isEmpty() ? null : resolve(base, preview);
            out.soon.add(e);
        }
    }

    /** "2027-01-08T12:00:00Z" in ms; 0 when it isn't a time. */
    static long time(String utc) {
        try {
            return utc.isEmpty() ? 0 : Math.max(0, java.time.Instant.parse(utc).toEpochMilli());
        } catch (java.time.DateTimeException e) {
            return 0;
        }
    }

    /** When an early access mod opens to everybody, for the player. `now`: Listing.now(); `day`: `opens` in the phone's own words. */
    static String opensLine(long opens, long now, String day) {
        if (now <= 0) return String.format(Tr.t("Open to everybody from %s"), day);
        if (opens <= now) return Tr.t("Open to everybody now. Refresh the list.");
        final long hours = (opens - now + 3_599_999) / 3_600_000;
        if (hours >= 36) return String.format(Locale.ROOT, Tr.t("Opens to everybody in %1$d days (%2$s)"), Math.round(hours / 24.0), day);
        if (hours > 2) return String.format(Locale.ROOT, Tr.t("Opens to everybody in %1$d hours (%2$s)"), hours, day);
        return String.format(Tr.t("Opens to everybody in less than 2 hours (%s)"), day);
    }

    private static Entry fromOnline(PatchCatalog.OnlineMod m) {
        final Entry e = new Entry();
        e.id = m.id;
        e.name = m.name;
        e.version = m.version;
        e.author = m.author;
        e.description = m.description;
        e.url = m.url;
        e.size = m.size;
        e.sha256 = m.sha256;
        e.appMin = m.appMin;
        e.preview = m.preview;
        return e;
    }

    private static void strings(JSONArray a, List<String> out) {
        for (int i = 0; a != null && i < a.length(); ++i) {
            final String s = a.optString(i, "");
            if (!s.isEmpty()) out.add(s);
        }
    }

    /** `ref` against `base` (RFC 3986); null when it isn't http(s). */
    static String resolve(String base, String ref) {
        if (base == null || ref == null || ref.isEmpty()) return null;
        try {
            final String url = URI.create(base).resolve(ref).toString();
            return url.startsWith("https://") || url.startsWith("http://") ? url : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The mod's page on the library's site, for a chat; null when it has none. Not for opening it from here: siteUrl (ModLinks). */
    static String shareUrl(String source, Entry e) {
        return source == null || e.early ? null : resolve(source, "/m/" + e.id);
    }

    /** The same page for this phone's browser; `part`: ModLinks.COMMENTS or "". */
    static String siteUrl(String source, Entry e, String part) {
        return source == null || e.early ? null : resolve(source, ModLinks.page(e.id, part));
    }

    private static boolean sameOrigin(String a, String b) {
        if (a == null || b == null) return false;
        try {
            final URI x = URI.create(a), y = URI.create(b);
            return x.getScheme().equals(y.getScheme()) && x.getHost() != null && x.getHost().equalsIgnoreCase(y.getHost())
                    && x.getPort() == y.getPort();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // --- paid mods --------------------------------------------------------------------------------------

    private static android.content.SharedPreferences purchases(Context context) {
        return context.getSharedPreferences("modlib_codes", Context.MODE_PRIVATE);
    }

    /** The purchase code the player gave for a mod, or null. */
    static String code(Context context, String id) {
        return purchases(context).getString("code_" + id, null);
    }

    static void setCode(Context context, String id, String code) {
        purchases(context).edit().putString("code_" + id, code).apply();
    }

    /** The member's code for early access mods (SB3-XXXXX-XXXXX-XXXXX), or null. */
    static String earlyKey(Context context) {
        return purchases(context).getString("early_key", null);
    }

    /** A membership code (SBM-XXXXX-XXXXX-XXXXX), whole or in part: the website takes it, and makes the app's code after that. */
    static boolean isMembershipCode(String code) {
        return code.replaceAll("[^0-9A-Za-z]", "").toUpperCase(java.util.Locale.ROOT).startsWith("SBM");
    }

    static String membershipCodeHint() {
        return Tr.t("This is a membership code. Enter it on the Membership page of the website, then make an app code "
                + "(it starts with SB3-) there.");
    }

    /** `key` null: no early access any more. False: it can't be a code, or it is the website's (isMembershipCode). */
    static boolean setEarlyKey(Context context, String key) {
        if (key != null && (isMembershipCode(key) || !key.matches("[0-9A-Za-z -]{15,40}"))) return false;
        if (key == null) purchases(context).edit().remove("early_key").apply();
        else purchases(context).edit().putString("early_key", key.replace(" ", "")).apply();
        return true;
    }

    /** The member's code, the purchase codes and this install's number: what no log may carry (ReportScrub). */
    static java.util.List<String> secrets(Context context) {
        final java.util.List<String> all = new java.util.ArrayList<>();
        for (Object value : purchases(context).getAll().values()) if (value instanceof String) all.add((String) value);
        return all;
    }

    /** A random number of this install, so the library can count the devices a code is used on. Says nothing else. */
    static synchronized String device(Context context) {
        String id = purchases(context).getString("device", null);
        if (id == null) {
            id = java.util.UUID.randomUUID().toString();
            purchases(context).edit().putString("device", id).commit();
        }
        return id;
    }

    /** Trades the saved code for the mod's download address, good for a while (network; off the UI thread). */
    static String claim(Context context, PatchCatalog.OnlineMod m) throws IOException {
        final String code = code(context, m.id);
        if (code == null) throw new IOException(Tr.t("This mod needs a purchase code."));
        final HttpURLConnection c = Updater.open(m.claimUrl);
        try {
            final byte[] body = new JSONObject().put("id", m.id).put("code", code).put("device", device(context))
                    .toString().getBytes(StandardCharsets.UTF_8);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            final int status = c.getResponseCode();
            final InputStream in = status == HttpURLConnection.HTTP_OK ? c.getInputStream() : c.getErrorStream();
            final String text = in != null ? new String(readAll(in, 1 << 16), StandardCharsets.UTF_8) : "";
            JSONObject answer;
            try {
                answer = new JSONObject(text);
            } catch (JSONException e) {
                answer = new JSONObject();  // the web server's own page: the purchase service is down
            }
            if (status == HttpURLConnection.HTTP_OK) {
                if (!m.version.equals(answer.optString("version"))) {
                    throw new IOException(Tr.t("The mod library has another version now. Refresh the list and try again."));
                }
                final String url = resolve(m.claimUrl, answer.optString("url", ""));
                if (sameOrigin(m.claimUrl, url)) return url;
            }
            switch (answer.optString("error")) {
                case "code":
                    purchases(context).edit().remove("code_" + m.id).apply();
                    throw new IOException(Tr.t("This code isn't valid for this mod. Check it and enter it again."));
                case "devices":
                    throw new IOException(Tr.t("This code is already used on as many phones as it allows. Ask the seller to free it."));
                case "rate":
                    throw new IOException(Tr.t("Too many wrong codes. Try again in 10 minutes."));
                case "mod":
                    throw new IOException(Tr.t("This mod isn't sold any more. Refresh the list."));
                default:
                    throw new IOException(Tr.t("The mod library answered ") + status);
            }
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            c.disconnect();
        }
    }

    /** "Rp25.000", "USD 5". */
    static String price(Entry e) {
        return "IDR".equals(e.currency) ? "Rp" + String.format(Locale.GERMANY, "%,d", e.price) : e.currency + " " + e.price;
    }

    // --- what fits ------------------------------------------------------------------------------------

    /**
     * Why `e` won't play on this app and base ("jp", "<patch>@<version>"), or null when it fits: the rules of
     * ModLayer.precheck and TexturePacks.modBaseWarning, judged before the download.
     */
    static String misfit(Entry e, String baseTag) {
        if (e.format > ModPackage.FORMAT_VERSION) return Tr.t("This mod needs a newer SB3Utage.");
        if (!e.appMin.isEmpty() && ModPackage.compareVersions(BuildConfig.VERSION_NAME, e.appMin) < 0) {
            return String.format(Tr.t("Needs SB3Utage %s or newer."), e.appMin);
        }
        final String baseId = baseTag.contains("@") ? baseTag.substring(0, baseTag.indexOf('@')) : baseTag;
        if (!e.basesAny && !e.tested.contains(baseTag) && !e.tested.contains(baseId)) {
            return String.format(Tr.t("Made only for: %s."), String.join(", ", e.tested));
        }
        if (e.hasTextures && !e.texturesBase.isEmpty()) {
            final String now = TextureBase.family(baseTag);
            for (String t : e.texturesBase) if (TextureBase.family(t).equals(now)) return null;
            final String made = TextureBase.JP.equals(TextureBase.family(e.texturesBase.get(0)))
                    ? Tr.t("the Japanese game") : e.texturesBase.get(0);
            final String plays = TextureBase.JP.equals(now) ? Tr.t("the Japanese game") : baseTag;
            return String.format(Tr.t("Its textures were made for %s; the game plays %s."), made, plays);
        }
        return null;
    }

    /** Whether the app can't play it at all (too old): then it is not offered for download. */
    static boolean tooNew(Entry e) {
        return ModVersions.tooNew(BuildConfig.VERSION_NAME, ModPackage.FORMAT_VERSION, e.appMin, e.format);
    }

    /**
     * The newest version asks for a newer app: `e` becomes the newest one that plays here, for installing and updating, and
     * keeps the other in `newest`. Without one that the list gives an address for, it stays as it is. What the list says only
     * of the newest (bases, requires, characters) is taken to hold; the package itself is judged as any other when it is there.
     */
    private static void older(Entry e) {
        final Version v = ModVersions.playable(BuildConfig.VERSION_NAME, ModPackage.FORMAT_VERSION, e.format, e.versions);
        if (v == null || ModPackage.compareVersions(v.version, e.version) >= 0) return;
        final Version newest = new Version();
        newest.version = e.version;
        newest.appMin = e.appMin;
        newest.format = e.format;
        e.newest = newest;
        e.version = v.version;
        e.url = v.url;
        e.size = v.size;
        e.sha256 = v.sha256;
        e.appMin = v.appMin;
        e.fromApp = v.fromApp;
        if (v.format > 0) e.format = v.format;
    }

    /** "Version 1.0.3 needs SB3Utage 1.1.0.", or null when `e` is the newest. */
    static String newestLine(Entry e) {
        if (e.newest == null) return null;
        return ModPackage.compareVersions(BuildConfig.VERSION_NAME, e.newest.appMin.isEmpty() ? "0" : e.newest.appMin) < 0
                ? String.format(Tr.t("Version %s needs SB3Utage %s."), e.newest.version, e.newest.appMin)
                : String.format(Tr.t("Version %s needs a newer SB3Utage."), e.newest.version);
    }

    /** Installed mods (by id) with a newer version in `listing` that this app can play. */
    static List<Entry> newer(Listing listing, java.util.Map<String, Mods.Installed> installed) {
        final List<Entry> out = new ArrayList<>();
        if (listing == null) return out;
        for (Entry e : listing.mods) {
            final Mods.Installed have = installed.get(e.id);
            if (have != null && ModPackage.compareVersions(e.version, have.version()) > 0 && !tooNew(e)) out.add(e);
        }
        return out;
    }

    // --- previews ----------------------------------------------------------------------------------------

    private static final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(12 << 20) {
        @Override
        protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    /** A preview decoded at most `maxWidth` wide, from memory, the cache folder or the network (off the UI thread). */
    static Bitmap preview(Context context, String url, int maxWidth) {
        if (url == null) return null;
        final String key = url + "#" + maxWidth;
        final Bitmap known = thumbs.get(key);
        if (known != null) return known;
        final File file = new File(cacheDir(context), "previews/" + cacheName(url));
        try {
            if (!file.isFile()) download(url, file, PREVIEW_LIMIT);
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            // Damaged, or larger than the library takes (FORMAT.md: 4096 px a side): too much to decode and draw.
            if (bounds.outWidth <= 0 || bounds.outWidth > 4096 || bounds.outHeight > 4096) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return null;
            }
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2;
            final BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            final Bitmap b = BitmapFactory.decodeFile(file.getPath(), options);
            if (b != null) thumbs.put(key, b);
            return b;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** Library previews are content-addressed: their own name. Others (the online list's): a hash of the URL. */
    private static String cacheName(String url) {
        final String last = url.substring(url.lastIndexOf('/') + 1);
        if (last.matches("[a-z0-9_.-]{1,120}-[0-9a-f]{8}\\.jpg")) return last;
        return ModLayer.hex(ModLayer.sha1(url.getBytes(StandardCharsets.UTF_8))) + ".jpg";
    }

    private static void download(String url, File file, long limit) throws IOException {
        final File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
        final HttpURLConnection c = Updater.open(url);
        try {
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + c.getResponseCode());
            final byte[] data = readAll(c.getInputStream(), limit);
            // Its own temporary file: a row and the details sheet may fetch the same picture at once.
            final File part = File.createTempFile("get", ".part", parent);
            try (OutputStream out = new FileOutputStream(part)) {
                out.write(data);
            }
            if (!part.renameTo(file)) throw new IOException("cannot write " + file);
        } finally {
            c.disconnect();
        }
    }

    /** Keeps the cache folder's previews to the newest `keep` files. */
    static void trimPreviews(Context context, int keep) {
        final File[] files = new File(cacheDir(context), "previews").listFiles();
        if (files == null || files.length <= keep) return;
        final List<File> list = new ArrayList<>();
        Collections.addAll(list, files);
        list.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = keep; i < list.size(); ++i) {
            //noinspection ResultOfMethodCallIgnored
            list.get(i).delete();
        }
    }

    // --- files -------------------------------------------------------------------------------------------

    private static File cacheDir(Context context) {
        final File dir = new File(context.getCacheDir(), "modlib");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static byte[] readAll(InputStream in, long limit) throws IOException {
        try (InputStream stream = in) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buffer = new byte[1 << 14];
            long total = 0;
            for (int n; (n = stream.read(buffer)) > 0; ) {
                total += n;
                if (total > limit) throw new IOException(Tr.t("The mod library sent too much."));
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String readText(File file, long limit) throws IOException {
        if (file.length() > limit) throw new IOException("too large: " + file);
        return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void writeText(File file, String text) throws IOException {
        final File part = new File(file.getPath() + ".part");
        try (OutputStream out = new FileOutputStream(part)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!part.renameTo(file)) throw new IOException("cannot write " + file);
    }
}
