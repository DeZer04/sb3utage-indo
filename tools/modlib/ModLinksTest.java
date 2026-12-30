package io.github.dezer04.sb3utage;

/** A mod's addresses on the site, and which link is for the browser (ModLinks). tools/modlib/modlib_test.sh */
final class ModLinksTest {
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    /** As ModLinkActivity takes the link apart (android.net.Uri and java.net.URI agree on these parts). */
    private static String comments(String link) {
        final java.net.URI u = java.net.URI.create(link);
        return ModLinks.comments(u.getScheme(), u.getHost(), u.getPath(), u.getFragment());
    }

    public static void main(String[] args) {
        final String site = "https://basaraserver.ai.id";
        is("azai fuma-sayap_2 azai", ModLinks.id("/m/azai") + " " + ModLinks.id("/m/Fuma-Sayap_2/") + " " + ModLinks.id("/m/AZAI"), "the mod in a share link");
        for (String no : new String[] {null, "", "/m/", "/m/a/b", "/library/", "/m/a b", "/x/m/azai", "/m/" + "a".repeat(41)}) is(null, ModLinks.id(no), "no mod in " + no);
        is(site + "/library/?mod=azai#komentar", comments(site + "/m/azai#komentar"), "a link to the comments goes to the browser");
        is(site + "/library/?mod=azai#komentar", comments(site + "/m/Azai/?utm=x#komentar"), "with anything around it");
        is(site + "/library/?mod=azai#komentar-123", comments(site + "/m/azai#komentar-123"), "and to one of them");
        is(null, comments(site + "/m/azai"), "a plain share link stays in the app");
        for (String other : new String[] {"#", "#versi", "#komentarx", "#komentar%0a", "#komentar-1/../x"}) is(null, comments(site + "/m/azai" + other), "so does " + other);
        for (String strange : new String[] {"https://evil.example/m/azai#komentar", "http://basaraserver.ai.id/m/azai#komentar", "https://basaraserver.ai.id.evil.example/m/azai#komentar",
                "https://basaraserver.ai.id@evil.example/m/azai#komentar", site + "/x/azai#komentar"}) is(null, comments(strange), "never from " + strange);
        for (String mine : new String[] {ModLinks.page("azai", ""), ModLinks.page("azai", ModLinks.COMMENTS)}) {
            is("null false", ModLinks.id(java.net.URI.create(site + mine).getPath()) + " " + mine.startsWith("/m/"), "what the app opens doesn't come back to it: " + mine);
        }
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
