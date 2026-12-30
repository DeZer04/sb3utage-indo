package io.github.dezer04.sb3utage;

/** The co-op window's decisions that need no phone, so that they can be tested. Pure Java (tools/coop/CoopRulesTest.java). */
final class CoopRules {
    private CoopRules() {}

    // --- Smoothness ------------------------------------------------------------------------------------

    /** Kept in the co-op preferences ("delay"): one of these, or a number of frames from Advanced. */
    static final int AUTO = 0, FAST = -1, STEADY = -2;
    static final int MOST_FRAMES = 8;

    static int smoothness(int kept) { return kept >= STEADY && kept <= MOST_FRAMES && kept != 1 ? kept : AUTO; }

    /**
     * The button delay in frames to host with, 0 for Auto. It is where a session starts: while playing, the runtime raises it
     * as far as the connection needs and never goes under it (nor under 6 over the internet; netplay_session.cpp).
     */
    static int frames(int smoothness, boolean internet) {
        return smoothness == FAST ? 2 : smoothness == STEADY ? internet ? 8 : 5 : Math.max(0, smoothness);
    }

    // --- battles for two -------------------------------------------------------------------------------

    /** The game runs a battle for two players at this, not at the 60 of a battle alone. */
    static final int BATTLE_FPS = 30;

    /** What the FPS Limit leaves of it, with an engine that heeds it there (CoopSettings.TWO_PLAYER_60). */
    static int battleFps(int limit) { return Math.min(BATTLE_FPS, limit); }

    // --- what to do as soon as the game has loaded ---------------------------------------------------------

    /** A wish: host on this Wi-Fi, over the internet for friends or for all; look on this Wi-Fi; the page to join over the internet. */
    static final String HOST = "host", PRIVATE = "private", PUBLIC = "public", BROWSE = "browse", JOIN = "join";
    /** Joining one room: by its code, or on this Wi-Fi the one of a player with this name as soon as it is there. */
    static final String CODE = "code:", SEEK = "seek:";
    /** So long a code is offered once more: the server gives each room its own, and it ends with the room. */
    static final long CODE_LASTS_MS = 15 * 60_000L;

    /** `raw` when it is a wish, else "". */
    static String wish(String raw) {
        if (raw == null) return "";
        if (raw.startsWith(CODE)) return raw.substring(CODE.length()).matches("[A-HJKMNP-Z2-9]{6}") ? raw : "";
        if (raw.startsWith(SEEK)) return raw.length() > SEEK.length() && raw.length() <= 80 ? raw : "";
        return raw.equals(HOST) || raw.equals(PRIVATE) || raw.equals(PUBLIC) || raw.equals(BROWSE) || raw.equals(JOIN) ? raw : "";
    }

    static boolean internet(String wish) { return wish.equals(PRIVATE) || wish.equals(PUBLIC) || wish.equals(JOIN) || wish.startsWith(CODE); }

    /** The last room once more, `age` ms later; "" for nothing. A code that is old becomes the page to type a new one. */
    static String again(String last, long age) {
        final String wish = wish(last);
        return wish.startsWith(CODE) && (age < 0 || age > CODE_LASTS_MS) ? JOIN : wish.equals(BROWSE) ? "" : wish;
    }

    // --- what will make it stutter on this phone ---------------------------------------------------------

    /** This phone as Android and its settings say it is; what isn't known stays as it is here and is not spoken of. */
    static final class Phone {
        int wifiMhz;       // 0: not on Wi-Fi, or not told
        int wifiDbm;       // the signal, 0 not told
        int heat = -1;     // PowerManager's thermal status (0 none, 1 light, 2 moderate, 3 severe ...), -1 not told
        boolean saver;     // battery saver on
        boolean gxThread = true;  // the game will start with GX Thread
        int fps = BATTLE_FPS, goodFps = 60;  // what battles for two run at here, and what is recommended for this phone
    }

    enum Trouble { SAVER, HOT, GX_THREAD, FPS, WEAK_WIFI, WIFI_24 }

    /** What to say, the worst first. How many pictures there are is player 1's choice for both: only the host is told. */
    static java.util.List<Trouble> trouble(Phone p, boolean host) {
        final java.util.List<Trouble> out = new java.util.ArrayList<>();
        if (p.saver) out.add(Trouble.SAVER);
        if (p.heat >= 2) out.add(Trouble.HOT);
        if (!p.gxThread) out.add(Trouble.GX_THREAD);
        if (host && p.fps > p.goodFps) out.add(Trouble.FPS);
        // Under -75 dBm a phone starts to lose packets; -127 and 0 are "not told".
        if (p.wifiMhz > 0 && p.wifiDbm < -75 && p.wifiDbm > -127) out.add(Trouble.WEAK_WIFI);
        if (p.wifiMhz >= 2400 && p.wifiMhz < 2500) out.add(Trouble.WIFI_24);
        return out;
    }
}
