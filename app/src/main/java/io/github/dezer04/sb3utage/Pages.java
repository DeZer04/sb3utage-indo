package io.github.dezer04.sb3utage;

/** A long list in pages (the Mod Library). Pages count from 0 here; people see them from 1. Pure Java (tools/modlib/PagesTest.java). */
final class Pages {
    private Pages() {}

    static final int SIZE = 20;

    /** How many pages `items` make: 1 at least. */
    static int count(int items) { return Math.max(1, (items + SIZE - 1) / SIZE); }

    /** `page` as far as it exists: the list may have become shorter. */
    static int within(int page, int items) { return Math.max(0, Math.min(page, count(items) - 1)); }

    static int first(int page) { return page * SIZE; }

    static int end(int page, int items) { return Math.min(items, (page + 1) * SIZE); }

    /** The pages to choose from, five places at most so that they fit an upright phone: -1 stands for those left out. */
    static int[] choice(int page, int pages) {
        if (pages <= 5) {
            final int[] all = new int[pages];
            for (int i = 0; i < pages; ++i) all[i] = i;
            return all;
        }
        final int last = pages - 1;
        return page <= 2 ? new int[] {0, 1, 2, -1, last} : page >= last - 2 ? new int[] {0, -1, last - 2, last - 1, last}
                : new int[] {0, -1, page, -1, last};
    }
}
