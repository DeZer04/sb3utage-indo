package io.github.dezer04.sb3utage;

/** The Library's pages (Pages). tools/modlib/modlib_test.sh */
final class PagesTest {
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static String choice(int page, int pages) {
        final StringBuilder s = new StringBuilder();
        for (int p : Pages.choice(page - 1, pages)) s.append(s.length() > 0 ? " " : "").append(p < 0 ? "…" : p == page - 1 ? "[" + (p + 1) + "]" : "" + (p + 1));
        return s.toString();
    }

    public static void main(String[] args) {
        is("1 1 1 2 6 7", Pages.count(0) + " " + Pages.count(1) + " " + Pages.count(20) + " " + Pages.count(21) + " " + Pages.count(118) + " " + Pages.count(125), "how many pages");
        is("0-20 100-118", Pages.first(0) + "-" + Pages.end(0, 118) + " " + Pages.first(5) + "-" + Pages.end(5, 118), "the first and the last of 118");
        is("5 0 0 2", Pages.within(9, 118) + " " + Pages.within(3, 7) + " " + Pages.within(-1, 118) + " " + Pages.within(2, 118), "a page that is gone becomes the last one");
        is("[1]", choice(1, 1), "one page");
        is("1 2 3 [4] 5", choice(4, 5), "five: all");
        is("[1] 2 3 … 7", choice(1, 7), "at the beginning");
        is("1 2 [3] … 7", choice(3, 7), "the third");
        is("1 … [4] … 7", choice(4, 7), "in the middle");
        is("1 … [5] 6 7", choice(5, 7), "near the end");
        is("1 … 5 6 [7]", choice(7, 7), "at the end");
        boolean right = true;
        for (int pages = 1; pages < 40; ++pages) for (int page = 0; page < pages; ++page) {
            final int[] c = Pages.choice(page, pages);
            int here = 0, before = -1;
            boolean rising = true;
            for (int p : c) {
                if (p == page) ++here;
                if (p >= 0 && p <= before) rising = false;
                if (p >= 0) before = p;
                if (p >= pages) right = false;
            }
            right &= here == 1 && rising && c.length <= 5 && c[0] == 0 && c[c.length - 1] == pages - 1;
        }
        is(true, right, "up to 39 pages: five places at most, the first, the last and the present one always there");
        int seen = 0;
        for (int p = 0; p < Pages.count(118); ++p) seen += Pages.end(p, 118) - Pages.first(p);
        is(118, seen, "every mod is on exactly one page");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
