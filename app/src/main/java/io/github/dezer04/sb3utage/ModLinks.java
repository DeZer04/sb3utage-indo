package io.github.dezer04.sb3utage;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The addresses of a mod on the library's site (server/modlib/FORMAT.md, "Share links"). /m/its-id is for sending: Android opens it in
 * this app (the manifest's ModLinkActivity). /library/?mod=its-id is the same page and stays in the browser, so whatever the app
 * opens itself, for a like or for the comments, goes there: /m/ would come straight back. Pure Java (tools/modlib/ModLinksTest.java).
 */
final class ModLinks {
    private ModLinks() {}

    private static final String HOST = "basaraserver.ai.id";
    static final String COMMENTS = "#komentar";
    private static final Pattern SHARED = Pattern.compile("/m/([A-Za-z0-9_-]{1,40})/?");

    /** The mod id in a share link's path, or null. */
    static String id(String path) {
        if (path == null) return null;
        final Matcher m = SHARED.matcher(path);
        return m.matches() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }

    /** The mod's page for a browser, below the library's own site; `part`: COMMENTS or "". */
    static String page(String id, String part) { return "/library/?mod=" + id + part; }

    /**
     * A share link that asks for the comments, which the app doesn't have: where the browser finds them, else null. Only the
     * site's own address: other apps can start ModLinkActivity with any.
     */
    static String comments(String scheme, String host, String path, String fragment) {
        final String id = id(path);
        return id != null && "https".equalsIgnoreCase(scheme) && HOST.equalsIgnoreCase(host) && fragment != null
                && fragment.matches("komentar([-=]?[0-9]{1,12})?") ? "https://" + HOST + page(id, "#" + fragment) : null;
    }
}
