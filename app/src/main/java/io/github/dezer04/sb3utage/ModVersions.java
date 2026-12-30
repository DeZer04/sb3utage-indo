package io.github.dezer04.sb3utage;

import java.util.List;

/** Which version of a library mod this app gets, when the newest asks for a newer app. Pure Java (tools/modlib/ModVersionsTest.java). */
final class ModVersions {
    private ModVersions() {}

    /** One version as the library's list has it. */
    static class One {
        String version = "", appMin = "", sha256 = "", url;  // url null: the list gives no address, so it can't be fetched
        long size;
        int format;  // the package's format_version, 0: the list doesn't say
    }

    /** Whether an app `app` that reads packages up to `reads` can't play a version that asks for this much. */
    static boolean tooNew(String app, int reads, String appMin, int format) {
        return format > reads || !appMin.isEmpty() && ModPackage.compareVersions(app, appMin) < 0;
    }

    /**
     * The newest of `all` that `app` can play and fetch, or null. `newestFormat`: the newest version's package format; where a
     * version doesn't say its own, and the newest is of a format this app can't read, it isn't guessed at.
     */
    static <T extends One> T playable(String app, int reads, int newestFormat, List<T> all) {
        T best = null;
        for (T v : all) {
            final int format = v.format > 0 ? v.format : newestFormat;
            if (v.version.isEmpty() || v.url == null || v.size <= 0 || !v.sha256.matches("[0-9a-f]{64}")
                    || tooNew(app, reads, v.appMin, format)) continue;
            if (best == null || ModPackage.compareVersions(v.version, best.version) > 0) best = v;
        }
        return best;
    }
}
