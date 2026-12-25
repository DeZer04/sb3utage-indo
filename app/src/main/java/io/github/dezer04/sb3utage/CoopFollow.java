package io.github.dezer04.sb3utage;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Player 2 with player 1's translation patch and mods, for one co-op session. Both phones must play the same ones, and
 * every installed patch and mod keeps its own folder, so this phone changes to player 1's, starts the game again (once,
 * for both) and goes back to the room; after the session (or when it never came to one) the next start brings this
 * phone's own patch and mods back. The patch is changed in the settings and put back; the mods never are: while a session's
 * list is noted here, the game plays that one (Mods.playing), and the Mods page keeps the player's own ticks and order.
 *
 * What is going on is kept in a small file, not in the settings: the game and the first page are two processes, and
 * a change made in one must be seen in the other. Its state:
 * <ul>
 * <li>install: the patch isn't here yet; the Patch page installs it, then it is "join";</li>
 * <li>join: the game starts with player 1's patch and mods and its co-op window goes back to the room;</li>
 * <li>lobby: it did;</li>
 * <li>session: the game starts into the session;</li>
 * <li>used: it is in the session. The next start is this phone's own again.</li>
 * </ul>
 */
final class CoopFollow {
    static final String INSTALL = "install", JOIN = "join", LOBBY = "lobby", SESSION = "session", USED = "used";
    /** What following player 1 needs: it can't be done, a restart, installing the patch first, or mods (Offer.lacks). */
    static final int NO = 0, READY = 1, MISSING = 2, MODS = 3;

    private static final String FILE = "coop_follow.json";
    /** A start or an installation that never came: the room is long gone. */
    private static final long START_MS = 15 * 60_000L, INSTALL_MS = 60 * 60_000L;
    private static boolean started;  // this process has started the game

    String own = "";          // this phone's patch before ("" the Japanese game)
    String id = "", version = "";  // player 1's
    List<CoopMods.Mod> mods;  // player 1's, the top one first (none: an empty list); null: this phone's own
    String state = "";
    String code = "", address = "";  // the room to go back to: its code, or on the same Wi-Fi its phone's address
    private long time;

    private CoopFollow() {}

    /** Player 1's patch as the room says it ("<id> <version>", or "none"), split; null when it can't be followed. */
    private static String[] parts(String theirs) {
        if ("none".equals(theirs)) return new String[] {"", ""};
        final int space = theirs.lastIndexOf(' ');
        if (space <= 0 || space == theirs.length() - 1) return null;  // a package copied by hand has no version
        final String id = theirs.substring(0, space), version = theirs.substring(space + 1);
        return id.matches("[a-z0-9_-]{1,32}") && !id.equals(GamePatch.MANUAL) && !"?".equals(version)
                ? new String[] {id, version} : null;
    }

    /** What this phone can do about a room that plays something else (the window's "mismatch"). */
    static final class Offer {
        int needs = NO;
        String patch;                                               // player 1's, "" when it is the same
        List<CoopMods.Mod> mods;                                    // player 1's, null when this phone plays the same
        List<CoopMods.Need> lacks = new ArrayList<>();              // MODS: what is not here, or not the same
    }

    /**
     * field, theirs: the difference (runtime NetplayCompat::Difference); modNames: player 1's mods by name when they differ
     * too; modSet: exactly (CoopMods.text), "" from an app that doesn't say. playing, installed: this phone's.
     */
    static Offer offer(String field, String theirs, String modNames, String modSet, List<CoopMods.Mod> playing,
                       Map<String, CoopMods.Mod> installed) {
        final Offer o = new Offer();
        final boolean patch = "patch".equals(field);
        o.patch = patch ? theirs : "";
        if (!patch && !"mods".equals(field)) return o;
        final List<CoopMods.Mod> set = CoopMods.parse(modSet);
        if (set == null) {
            if (patch && modNames.isEmpty()) o.needs = possible(theirs);  // the same mods as far as is known
            return o;
        }
        if (!set.equals(playing)) o.mods = set;
        final int byPatch = patch ? possible(theirs) : READY;
        if (byPatch == NO || !patch && o.mods == null) return o;
        if (o.mods != null) o.lacks = CoopMods.needs(o.mods, installed);
        o.needs = o.lacks.isEmpty() ? byPatch : MODS;
        return o;
    }

    static int possible(String theirs) {
        final String[] parts = parts(theirs);
        if (parts == null) return NO;
        if (parts[0].isEmpty()) return READY;
        final GamePatch.Info info = GamePatch.installed(parts[0]);
        if (info == null) return MISSING;
        if (parts[1].equals(info.version)) return READY;
        return Updater.isNewer(info.version, parts[1]) ? NO : MISSING;  // an older one can't be had: player 1 updates
    }

    /** Starts doing what `offer` says, to go back to the room `code` or to the phone at `address`. */
    static CoopFollow begin(Context context, AppSettings settings, Offer offer, String code, String address) {
        if (offer.needs != READY && offer.needs != MISSING) return null;
        final CoopFollow before = active(context);
        final CoopFollow f = new CoopFollow();
        // From one room to another: still back to the player's own patch, not to the last room's.
        f.own = before != null ? before.own : settings.activePatch();
        f.id = settings.activePatch();
        if (!offer.patch.isEmpty()) {
            final String[] parts = parts(offer.patch);
            if (parts == null) return null;
            f.id = parts[0];
            f.version = parts[1];
        }
        f.mods = offer.mods != null ? offer.mods : before != null ? before.mods : null;
        f.code = code;
        f.address = address;
        f.state = offer.needs == READY ? JOIN : INSTALL;
        if (!f.write(context)) return null;  // not noted: nothing would bring the own ones back
        if (JOIN.equals(f.state)) settings.setActivePatch(f.id);
        return f;
    }

    /** The one that changed something: not one that still waits for its patch to be installed. */
    private static CoopFollow active(Context context) {
        final CoopFollow f = read(context);
        return f != null && !INSTALL.equals(f.state) ? f : null;
    }

    /** Player 1's mods while the game plays those, the top one first; null: this phone's own. */
    static List<CoopMods.Mod> mods(Context context) {
        final CoopFollow f = active(context);
        return f != null ? f.mods : null;
    }

    /** The player's own patch while another one is on for a session, for its mods' layer; null: the one in the settings. */
    static String ownPatch(Context context) {
        final CoopFollow f = active(context);
        return f != null ? f.own : null;
    }

    /** Whether the game plays something else than this phone's own patch and mods. */
    boolean changes() { return !own.equals(id) || mods != null; }

    static CoopFollow read(Context context) {
        final File file = new File(context.getFilesDir(), FILE);
        if (!file.isFile()) return null;
        try {
            // Whole: AppFiles.readText stops at 4 KB, and a long mod list is more.
            final JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            final CoopFollow f = new CoopFollow();
            f.own = o.getString("own");
            f.id = o.getString("id");
            f.version = o.getString("version");
            f.state = o.getString("state");
            f.mods = CoopMods.parse(o.optString("mods"));
            f.code = o.optString("code");
            f.address = o.optString("address");
            f.time = o.optLong("time");
            return f;
        } catch (JSONException | IOException e) {
            forget(context);
            return null;
        }
    }

    private boolean write(Context context) {
        time = System.currentTimeMillis();
        try {
            final JSONObject o = new JSONObject().put("own", own).put("id", id).put("version", version).put("state", state)
                    .put("code", code).put("address", address).put("time", time);
            if (mods != null) o.put("mods", CoopMods.text(mods));
            // Whole or not at all: a process that ends in the middle leaves the last one.
            final File file = new File(context.getFilesDir(), FILE), temp = new File(context.getFilesDir(), FILE + ".tmp");
            Files.write(temp.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (JSONException | IOException e) {
            android.util.Log.w("Basara", "co-op: player 1's patch and mods not noted", e);
            return false;
        }
    }

    void state(Context context, String now) {
        state = now;
        write(context);
    }

    /** The player chose a patch: that one stays. */
    static void forget(Context context) {
        //noinspection ResultOfMethodCallIgnored
        new File(context.getFilesDir(), FILE).delete();
    }

    private boolean old() {
        final long since = System.currentTimeMillis() - time;
        return since < 0 || since > (INSTALL.equals(state) ? INSTALL_MS : START_MS);
    }

    /**
     * Before every start of the game, ahead of the mods (their files depend on the patch): the player's own patch
     * and mods again, unless this start goes to the room (toRoom: its co-op window opens) or into the session. So a player
     * who closed the app on the way there and taps Play has their own again.
     */
    static void beforeStart(Context context, boolean toRoom) {
        final CoopFollow f = read(context);
        if (f == null || (JOIN.equals(f.state) && toRoom || SESSION.equals(f.state)) && !f.old()) return;
        if (INSTALL.equals(f.state)) forget(context);  // never installed from there: nothing was changed
        else f.restore(context);
    }

    /** In the game's process, once, before anything reads the patch. */
    static void gameStarts(Context context, boolean toRoom) {
        if (started) return;
        started = true;
        beforeStart(context, toRoom);
        final CoopFollow f = read(context);
        if (f != null && SESSION.equals(f.state)) f.state(context, USED);
    }

    /** The player's own patch and mods from the next start; player 1's patch stays when the own one is gone. */
    void restore(Context context) {
        if (own.isEmpty() || GamePatch.installed(own) != null) new AppSettings(context).setActivePatch(own);
        forget(context);  // last: ended in between, the next start does it again
        android.util.Log.i("Basara", "co-op: back to the player's own patch '" + own + "'" + (mods != null ? " and mods" : ""));
    }

    /** The Patch page was opened for player 1's patch and that was not long ago. */
    static CoopFollow installing(Context context) {
        final CoopFollow f = read(context);
        return f != null && INSTALL.equals(f.state) && !f.old() ? f : null;
    }

    static String patchName(String id) {
        if (id.isEmpty()) return Tr.t("None (Japanese)");
        final GamePatch.Info info = GamePatch.installed(id);
        return info != null ? info.name : id;
    }
}
