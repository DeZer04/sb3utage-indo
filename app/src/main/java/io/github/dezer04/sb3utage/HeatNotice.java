package io.github.dezer04.sb3utage;

/**
 * When the game says that the heat guard (runtime/src/heat_guard.cpp) has begun to lower the picture: once each time it begins,
 * and not again for a while, as a phone near the limit goes in and out. Pure Java (tools/heat_notice/HeatNoticeTest.java).
 */
final class HeatNotice {
    static final long AGAIN_MS = 10 * 60_000L;

    /** The guard's own limits (runtime/include/heat_guard.h, StageFpsCap; display_settings.cpp leaves under 1x alone). */
    private static final int CAP_2 = 45, CAP_3 = 30, LINES_1X = 480;

    /**
     * Whether `stage` lowers both the resolution and the FPS of this player, as the message says: the first stage leaves the
     * FPS, a limit at or under the stage's own stays, and so does a 3D resolution under 1x (`lines`). With the two low
     * presets nothing is lowered at any stage.
     */
    static boolean lowersBoth(int stage, int fpsLimit, float lines) {
        return stage >= 2 && fpsLimit > (stage >= 3 ? CAP_3 : CAP_2) && lines >= LINES_1X - 0.5f;
    }

    private int before;       // the stage at the last look
    private boolean waiting;  // it began, and nothing was said yet
    private boolean said;
    private long saidAt;

    /**
     * Every few seconds: true when the message is to be shown now. `stage` is the guard's, 0 while it does nothing that the
     * message says (lowersBoth) and in a room; `free` when nothing covers the game: a menu that is open only puts it off, unless the phone has cooled by then.
     */
    boolean look(int stage, boolean free, long now) {
        if (stage <= 0) waiting = false;
        else if (before <= 0) waiting = !said || now - saidAt >= AGAIN_MS;
        before = stage;
        if (!waiting || !free) return false;
        waiting = false;
        said = true;
        saidAt = now;
        return true;
    }
}
