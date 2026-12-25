package io.github.dezer04.sb3utage;

/**
 * The roster characters' touch buttons (mods), what TouchControlsView sends the game for them. Plain Java, no Android
 * classes, so the timing can be checked off the phone.
 *
 * <ul>
 * <li>Ganti 固有奥義: guard (Classic L) held, then 固有奥義 (ZR): the switch to the next learned 固有奥義 without firing it
 * (the roster class's OugiCycle reads 固有奥義's new press while guard is held).</li>
 * <li>固有技・改: guard (L) held, then 通常技 (Y) (KaiCheck: □'s new press while guard is held, from neutral, moving or
 * guarding).</li>
 * <li>Page back / next on the character select: ZL / ZR, the select's page keys (their rising edge, once a frame).</li>
 * </ul>
 *
 * <p>A combo's second button goes down SECOND_MS after guard, as the Skill 4 button's X (the game reads it while guard is
 * already held). A tap plays out in full even when the finger lifts at once: a combo's second button stays down at
 * least HOLD_MS, a page key PAGE_HOLD_MS, so the game, which reads the buttons once a frame, sees each press.
 */
final class RosterButtons {
    /** The buttons' own bits in TouchControlsView (never sent to the game as they are). */
    static final int OUGI_SWITCH = 0x100000, KAI = 0x200000, PAGE_BACK = 0x400000, PAGE_NEXT = 0x800000;
    static final int COMBOS = OUGI_SWITCH | KAI, PAGES = PAGE_BACK | PAGE_NEXT, ALL = COMBOS | PAGES;
    /** The game's bits (VirtualRemote::TouchButton, as TouchControlsView's). */
    static final int Y = 0x0200, L = 0x0400, ZL = 0x1000, ZR = 0x2000;
    static final long SECOND_MS = 50, HOLD_MS = 100, PAGE_HOLD_MS = 80;

    private static final int[] BITS = {OUGI_SWITCH, KAI, PAGE_BACK, PAGE_NEXT};
    private static final long NONE = Long.MIN_VALUE;
    private final long[] down = {NONE, NONE, NONE, NONE};  // when each was last pressed (uptime ms), NONE: not playing

    private static long minimum(int bit) { return (bit & COMBOS) != 0 ? SECOND_MS + HOLD_MS : PAGE_HOLD_MS; }

    /**
     * The buttons in `pressed` went down at `now`: each starts its sequence. Returns the times (ms after now) at which
     * the game must be told the buttons again, as they change without a touch.
     */
    long[] press(int pressed, long now) {
        int n = 0;
        final long[] at = new long[2 * BITS.length];
        for (int i = 0; i < BITS.length; ++i) {
            if ((pressed & BITS[i]) == 0) continue;
            down[i] = now;
            if ((BITS[i] & COMBOS) != 0) {
                at[n++] = SECOND_MS;
                at[n++] = SECOND_MS + HOLD_MS;
            } else {
                at[n++] = PAGE_HOLD_MS;
            }
        }
        return java.util.Arrays.copyOf(at, n);
    }

    /** The game's buttons at `now` for the roster buttons held (`held`) or still playing out a tap. */
    int out(int held, long now) {
        int out = 0;
        for (int i = 0; i < BITS.length; ++i) {
            final int bit = BITS[i];
            final long since = down[i];
            if ((held & bit) == 0 && (since == NONE || now >= since + minimum(bit))) continue;
            final boolean second = since != NONE && now >= since + SECOND_MS;
            switch (bit) {
                case OUGI_SWITCH: out |= L | (second ? ZR : 0); break;
                case KAI: out |= L | (second ? Y : 0); break;
                case PAGE_BACK: out |= ZL; break;
                default: out |= ZR; break;
            }
        }
        return out;
    }

    /** Ends every tap still playing out (the controls let go of everything); true when one was. */
    boolean stop(long now) {
        boolean playing = false;
        for (int i = 0; i < BITS.length; ++i) {
            if (down[i] != NONE && now < down[i] + minimum(BITS[i])) playing = true;
            down[i] = NONE;
        }
        return playing;
    }
}
