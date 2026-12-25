package io.github.dezer04.sb3utage;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * Co-op, Beta: two phones on one Wi-Fi or one phone's hotspot (or, with a relay, anywhere on the internet with a
 * room code: CoopRelay) play Utage's own 2-player co-op together. The native side (runtime coop_lan.cpp, the lobby
 * and the session) does the network; this window drives it, and CoopView shows it page by page, up to the restart
 * into the session. In the session, Overlay shows who this is, the connection, waits, a lost player and an
 * out-of-sync game, and ends a session that can't go on. The host's save is played; the host keeps the co-op
 * progress, player 2's save is untouched.
 */
final class CoopWindow implements CoopView.Actions {
    private final GameActivity activity;
    private final Sheet sheet;
    private final CoopView view;
    private final CoopStatus status;   // this phone's setup and the network
    private final CoopRooms rooms = new CoopRooms();  // the public rooms, asked for while their page shows
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::poll;
    private JSONObject lobby = new JSONObject();
    private boolean open = true;
    private boolean restarting = false;
    private String relay;              // Internet: the relay ("host:port"), "" without one (CoopRelay)
    private Runnable again;            // what "Try Again" does: the last thing asked for
    private String askedCode = "", askedAddress = "";  // the room last asked to join: where to go back to with its patch

    private CoopWindow(GameActivity activity, Runnable closed) {
        this.activity = activity;
        status = new CoopStatus(activity);
        final android.util.DisplayMetrics screen = activity.getResources().getDisplayMetrics();
        view = new CoopView(activity, this, screen.widthPixels * 0.9f / screen.density >= 480);
        view.internet = prefs().getBoolean("internet", false);  // where the last room was
        relay = CoopRelay.address(activity);
        applyCrossPlay();
        CoopRelay.refresh(activity, () -> {
            relay = CoopRelay.address(activity);
            changed();
        });
        sheet = new Sheet(activity, Tr.t("Co-op") + "  ·  Beta", null)
                .view(view.content())
                .footer(view.footer())
                // A tap beside the window or Back must not close a room by accident: Back goes one page back.
                .cancelable(false)
                .onGamepad((dialog, key, event) -> {
                    if (key != KeyEvent.KEYCODE_BACK) return false;
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                        if (view.back(lobby)) changed();
                        else close();
                    }
                    return true;
                }, null)
                .onDismiss(() -> {
                    open = false;
                    status.stop();
                    rooms.stop();
                    handler.removeCallbacksAndMessages(null);
                    if (!restarting) GameActivity.nativeCoopStop();
                    if (restarting || !offerOwnPatch(closed)) {
                        if (closed != null) closed.run();
                    }
                });
    }

    /** Opens the window over the paused game; `closed` runs when it goes (resume the game). */
    static void show(GameActivity activity, Runnable closed) {
        final CoopWindow window = new CoopWindow(activity, closed);
        window.poll();
        window.sheet.show();
        window.backToRoom();
    }

    /** The game was started again with player 1's patch and mods: back to their room. */
    private void backToRoom() {
        final CoopFollow follow = CoopFollow.read(activity);
        following = follow == null || !follow.changes() ? ""
                : follow.mods == null ? Tr.t("Player 1's patch is on for this session; your own is back afterwards.")
                : Tr.t("Player 1's mods are on for this session; your own are back afterwards.");
        if (follow == null || !CoopFollow.JOIN.equals(follow.state)) return;
        follow.state(activity, CoopFollow.LOBBY);
        view.internet = !follow.code.isEmpty();
        if (view.internet) joinCode(follow.code);
        else if (!follow.address.isEmpty()) joinAddress(follow.address);
        changed();
    }

    /** Closed without a session, with player 1's patch or mods still on: the own ones back now, or with the next start. */
    private boolean offerOwnPatch(Runnable closed) {
        final CoopFollow follow = CoopFollow.read(activity);
        if (follow == null || !CoopFollow.LOBBY.equals(follow.state) || !follow.changes()
                || activity.isFinishing() || activity.isDestroyed()) return false;
        final boolean[] restart = new boolean[1];
        new Sheet(activity, follow.mods == null ? Tr.t("Back to your own patch?") : Tr.t("Back to your own mods?"),
                (follow.mods == null ? Tr.t("The game runs with player 1's patch now. Your own ({patch}) is "
                + "back when the game starts again.") : Tr.t("The game runs with player 1's mods now. Your own patch and mods are "
                + "back when the game starts again.")).replace("{patch}", CoopFollow.patchName(follow.own)))
                .action(Tr.t("Restart Now"), null, true, false, () -> {
                    restart[0] = true;
                    activity.restartForSession();  // the next start puts the own ones back (CoopFollow.beforeStart)
                })
                .action(Tr.t("Later"), null, false, false, null)
                .onDismiss(() -> {
                    if (!restart[0] && closed != null) closed.run();
                })
                .show();
        return true;
    }

    /** Whether the game has loaded its files: before that a room matches nobody's (NetplayCompat). */
    static boolean gameLoaded() {
        try {
            return new JSONObject(GameActivity.nativeCoopSetup()).optBoolean("ready");
        } catch (Exception | UnsatisfiedLinkError e) {
            return true;
        }
    }

    // --- polling the native side ------------------------------------------------------------------

    private void poll() {
        if (!open) return;
        handler.removeCallbacks(poll);
        handler.postDelayed(poll, 300);
        if (restarting) return;
        try {
            lobby = new JSONObject(GameActivity.nativeCoopStatus());
            // In a room over the internet the lobby measures the server itself.
            if (lobby.optBoolean("relay")) status.stop();
            else status.start(relay);
            // The public rooms, while the page that lists them shows.
            final CoopView.Info phone = status.info(lobby, relay);
            if (view.typingCode && !relay.isEmpty() && phone.ready && "off".equals(lobby.optString("phase", "off"))) {
                rooms.start(relay, status.appCode(), status.compat(), status::serverMs);
            } else {
                rooms.stop();
            }
            view.rooms(rooms.snapshot());
            if ("restarting".equals(lobby.optString("phase")) && GameActivity.nativeCoopTakeRestart()) {
                restarting = true;
                final CoopFollow follow = CoopFollow.read(activity);
                if (follow != null) follow.state(activity, CoopFollow.SESSION);  // player 1's patch and mods for this start too
                handler.postDelayed(activity::restartForSession, 600);
            }
            phone.crossPlay = crossPlay();
            phone.nick = nick();
            phone.following = following;
            view.update(lobby, phone);
        } catch (Exception | UnsatisfiedLinkError e) {
            android.util.Log.w("Basara", "co-op status", e);
        }
    }

    // --- what the player tapped --------------------------------------------------------------------

    @Override
    public void changed() {
        poll();
    }

    @Override
    public void host(boolean isPublic) {
        again = () -> host(isPublic);
        remember();
        if (view.internet) {
            useInternet();
            GameActivity.nativeCoopHostRelay(relay, view.delay, isPublic);
        } else {
            useWifi();
            GameActivity.nativeCoopHost(view.delay);
        }
    }

    @Override
    public void setPublic(boolean isPublic) {
        GameActivity.nativeCoopSetPublic(isPublic);
    }

    @Override
    public void remove(String name) {
        new Sheet(activity, Tr.t("Remove {name}?").replace("{name}", name), Tr.t("They leave the room and can't come back to it."))
                .action(Tr.t("Remove Player"), null, true, true, () -> {
                    GameActivity.nativeCoopKick(1);
                    changed();
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    @Override
    public void rename() {
        final android.widget.EditText field = new android.widget.EditText(activity);
        field.setSingleLine(true);
        field.setText(nick());
        field.setTextColor(Ui.TEXT);
        field.setTextSize(16);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(NICK_LENGTH)});
        final int pad = Ui.dp(activity, 12);
        field.setPadding(pad, pad, pad, pad);
        field.setBackground(Ui.box(activity, Ui.BG, Ui.BORDER_STRONG, 10));
        new Sheet(activity, Tr.t("Your name in the room"), Tr.t("The other player sees it, and in a public room everyone who "
                + "looks at the list. Don't use your real name."))
                .view(field)
                .action(Tr.t("Save"), null, true, false, () -> {
                    prefs().edit().putString("nick", field.getText().toString().trim()).apply();
                    changed();
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .pinActions()
                .show();
    }

    @Override
    public boolean canFollow(String patch) {
        return CoopFollow.possible(patch) != CoopFollow.NO;
    }

    private String offered = "", following = "";
    private CoopFollow.Offer offer;

    /** Looked up once for each refusal: it reads the installed mods, and the page asks with every look at the lobby. */
    @Override
    public CoopFollow.Offer offer(JSONObject mismatch) {
        final String key = mismatch.toString();
        if (offer == null || !key.equals(offered)) {
            offer = CoopFollow.offer(mismatch.optString("field"), mismatch.optString("theirs"), mismatch.optString("mods"),
                    mismatch.optString("modSet"), Mods.played(activity, new AppSettings(activity)), Mods.onPhone());
            offered = key;
        }
        return offer;
    }

    @Override
    public String modName(String id) {
        final Mods.Installed mod = Mods.named(id);
        return mod != null ? mod.name() : ModLibrary.savedName(activity, id);
    }

    @Override
    public void library(String id) {
        GameActivity.nativeCoopStop();
        activity.toLibrary(id);
    }

    @Override
    public void follow(CoopFollow.Offer offer) {
        final CoopFollow follow = CoopFollow.begin(activity, new AppSettings(activity), offer, askedCode, askedAddress);
        if (follow == null) return;
        if (CoopFollow.INSTALL.equals(follow.state)) {
            activity.toLauncher(LauncherActivity.ACTION_PATCHES, null);  // it ends this game and asks for the patch
            return;
        }
        restarting = true;
        GameActivity.nativeCoopStop();
        activity.restartForRoom();
    }

    @Override
    public void browse() {
        again = this::browse;
        remember();
        useWifi();
        GameActivity.nativeCoopBrowse();
    }

    @Override
    public void joinCode(String code) {
        if (relay.isEmpty()) return;
        again = () -> joinCode(code);
        askedCode = code;
        askedAddress = "";
        remember();
        view.typingCode = false;
        useInternet();
        GameActivity.nativeCoopJoinRelay(relay, code);
        changed();  // also from the keyboard's own Go
    }

    @Override
    public void joinRoom(String id) {
        askedCode = askedAddress = "";
        final org.json.JSONArray found = lobby.optJSONArray("rooms");
        for (int i = 0; found != null && i < found.length(); ++i) {
            final JSONObject room = found.optJSONObject(i);
            if (room != null && id.equals(room.optString("id"))) askedAddress = room.optString("address");
        }
        try {
            GameActivity.nativeCoopJoin(Long.parseUnsignedLong(id));
        } catch (NumberFormatException ignored) {
        }
    }

    @Override
    public void joinAddress(String address) {
        again = () -> joinAddress(address);
        askedCode = "";
        askedAddress = address;
        useWifi();
        GameActivity.nativeCoopJoinAddress(address);
        changed();
    }

    @Override
    public void start() {
        GameActivity.nativeCoopStart();
    }

    @Override
    public void leave() {
        GameActivity.nativeCoopStop();
    }

    @Override
    public void retry() {
        GameActivity.nativeCoopStop();
        if (again != null) again.run();
    }

    @Override
    public void copy(String code) {
        final android.content.ClipboardManager clipboard = activity.getSystemService(android.content.ClipboardManager.class);
        if (clipboard != null) clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SB3Utage co-op", code));
        android.widget.Toast.makeText(activity, Tr.t("Code copied"), android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override
    public void share(String code) {
        final android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_TEXT, Tr.t("Let's play SB3Utage co-op! Open Co-op > Internet > "
                        + "Join a Room and type this code: {code}").replace("{code}", code));
        try {
            activity.startActivity(android.content.Intent.createChooser(send, Tr.t("Share")));
        } catch (RuntimeException e) {
            copy(code);
        }
    }

    @Override
    public String clipboard() {
        try {
            final android.content.ClipboardManager clipboard = activity.getSystemService(android.content.ClipboardManager.class);
            final android.content.ClipData clip = clipboard != null ? clipboard.getPrimaryClip() : null;
            final CharSequence text = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(activity) : null;
            return text != null ? text.toString() : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    @Override
    public void crossPlay(boolean on) {
        prefs().edit().putBoolean("crossplay", on).apply();
        applyCrossPlay();
        status.setupChanged();  // what the server compares depends on it
    }

    @Override
    public void help() {
        help(activity);
    }

    @Override
    public void close() {
        sheet.dismiss();
    }

    private void remember() {
        prefs().edit().putBoolean("internet", view.internet).apply();
    }

    private android.content.SharedPreferences prefs() {
        return activity.getSharedPreferences("coop", android.content.Context.MODE_PRIVATE);
    }

    private static final int NICK_LENGTH = 16;

    /** This player's name in internet rooms: their choice, else the phone's model (its own name may hold a real one). */
    private String nick() {
        final String chosen = prefs().getString("nick", "").trim();
        final String name = chosen.isEmpty() ? android.os.Build.MODEL : chosen;
        return name == null || name.isEmpty() ? "Player" : name.length() > NICK_LENGTH ? name.substring(0, NICK_LENGTH) : name;
    }

    /** For rooms on the co-op server: the phone's default network, and the name strangers may see. */
    private void useInternet() {
        try {
            GameActivity.nativeCoopSetNetwork(0);
            GameActivity.nativeSetDeviceName(nick());
        } catch (UnsatisfiedLinkError ignored) {
        }
        applyCrossPlay();
    }

    /** The Wi-Fi for co-op's sockets when it isn't the phone's default network (GameActivity.coopNetwork). */
    private void useWifi() {
        try {
            GameActivity.nativeCoopSetNetwork(GameActivity.coopNetwork(activity));
            GameActivity.nativeSetDeviceName(activity.deviceName());
        } catch (UnsatisfiedLinkError ignored) {
        }
        applyCrossPlay();
    }

    /** Experimental: PC + Android, kept in the co-op preferences, for the room about to open or be joined. */
    private void applyCrossPlay() {
        try {
            GameActivity.nativeCoopSetCrossPlay(crossPlay());
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    private boolean crossPlay() {
        return prefs().getBoolean("crossplay", false);
    }

    /** How to play co-op: what both phones need, how to connect, how player 2 joins in Conquest. */
    static void help(android.app.Activity activity) {
        final Sheet sheet = new Sheet(activity, Tr.t("How to Play Co-op"), null)
                .step("1", Tr.t("Make both phones the same"),
                        Tr.t("The same app version and game file. Player 2's phone can change to player 1's patch and mods for the "
                                + "session, when it has them installed; its own are back afterwards."))
                .step("2", Tr.t("Choose how you connect"),
                        Tr.t("In one place: the same Wi-Fi, or one phone's hotspot. Apart: Internet, with a room code or in a "
                                + "public room; mobile data works too."))
                .step("3", Tr.t("Player 1 hosts, player 2 joins"),
                        Tr.t("Player 1 taps Host a Room. Player 2 taps Join a Room, then picks the room or types the code."))
                .step("4", Tr.t("Player 1 taps Start"),
                        Tr.t("Both phones restart into co-op with player 1's save. Player 2's own save is not changed."))
                .step("5", Tr.t("Player 2 enters the battle"),
                        Tr.t("In Conquest (天下統一), at the officer select, player 2 presses + (Plus/Start). Then both pick an officer."))
                .note(Tr.t("To stop, open the menu and tap Leave Co-op. The progress is kept in player 1's save."))
                .action(Tr.t("OK"), null, true, false, null)
                .pinActions();
        sheet.show();
    }

    // --- in the session ----------------------------------------------------------------------------

    /**
     * A small line at the top of the game in a co-op session: P1 or P2 and the round trip, or what is
     * wrong. When the other player leaves or the connection is lost, a window says so and the game goes
     * back to this phone's own after a countdown (the session cannot go on with one player).
     */
    static final class Overlay {
        private final GameActivity activity;
        private final TextView view;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private Sheet ended;
        private boolean leaving;
        private int shownFor;  // half seconds of play so far: the details go away after ten seconds

        Overlay(GameActivity activity) {
            this.activity = activity;
            view = new TextView(activity);
            view.setTextSize(12);
            view.setTextColor(Ui.TEXT);
            view.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 3), Ui.dp(activity, 10), Ui.dp(activity, 3));
            view.setBackground(Ui.box(activity, 0xB0121318, 0, 10));
            view.setVisibility(View.GONE);
            final android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            params.topMargin = Ui.dp(activity, 6);
            activity.addContentView(view, params);
            handler.postDelayed(this::tick, 1000);
        }

        private void tick() {
            handler.postDelayed(this::tick, 500);
            JSONObject session = null;
            try {
                if (activity.nativeIsReady() && GameActivity.nativeSessionActive()) {
                    session = new JSONObject(GameActivity.nativeCoopStatus()).optJSONObject("session");
                }
            } catch (Exception | UnsatisfiedLinkError e) {
                session = null;
            }
            if (session == null) {
                view.setVisibility(View.GONE);
                return;
            }
            final int slot = session.optInt("slot") + 1;
            final int left = session.optInt("left", -1), lost = session.optInt("lost", -1);
            final JSONObject replay = session.optJSONObject("replay");
            String text;
            int color = 0xB0121318;
            if (replay != null) {
                // The cross-device check (env.txt BASARA_REPLAY=1): developer text, English on purpose.
                text = replay.optBoolean("done")
                        ? "Replay finished. Send the log: menu > Help & Logs > Send Log (then remove BASARA_REPLAY from env.txt)."
                        : "Replay " + replay.optInt("frame") + " / " + replay.optInt("total") + ": let it run, don't press anything";
                color = replay.optBoolean("done") ? 0xD0206040 : 0xD0284070;
            } else if (left >= 0 || lost >= 0) {
                text = left >= 0 ? Tr.t("Co-op: the other player left.") : Tr.t("Co-op: the connection was lost.");
                color = 0xD0802020;
                endedWindow(left >= 0, session.optLong("endedMs"));
            } else if (session.optInt("desync") != 0) {
                text = Tr.t("Co-op: out of sync. Leave co-op and send the logs from both phones (menu > Saves & System > "
                        + "Share Log).");
                color = 0xD0805010;
            } else if (session.optInt("waiting", -1) >= 0 && session.optInt("away", -1) == session.optInt("waiting", -1)) {
                text = "P" + slot + "  ·  " + String.format(java.util.Locale.ROOT,
                        Tr.t("Player %d has left the app for a moment"), session.optInt("away") + 1);
                color = 0xD0284070;
            } else if (session.optInt("waiting", -1) >= 0 && session.optLong("waitedMs") > 700) {
                text = "P" + slot + "  ·  " + Tr.t("Waiting for the other player…");
                color = 0xD0284070;
            } else {
                // Who this is and how good the connection is. The first seconds, and whenever the connection is what
                // makes the game slow, also what it is made of: the server's round trip, the input delay in frames.
                final int ping = session.optInt("ping"), relayPing = session.optInt("relayPing");
                final String kind = CoopStatus.connection(activity);
                final int quality = kind.isEmpty() ? Ui.WARNING : CoopView.quality(ping);
                text = "P" + slot + "  ·  " + (kind.isEmpty() ? Tr.t("No connection") : CoopView.pingLine(ping));
                if (quality != Ui.SUCCESS || shownFor++ < 20) {
                    text += (kind.isEmpty() ? "" : "  ·  " + kind)
                            + (session.optBoolean("relay") && relayPing > 0 ? "  ·  " + Tr.t("server ") + relayPing + " ms" : "")
                            + "  ·  " + Tr.t("delay ") + session.optInt("delay");
                }
                if (quality == Ui.WARNING) color = 0xD0802020;
                else if (quality == Ui.PENDING) color = 0xD0805010;
            }
            view.setText(text);
            view.setBackground(Ui.box(activity, color, 0, 10));
            view.setVisibility(View.VISIBLE);
        }

        /** The other player left or is gone: say so, then back to this phone's own game. */
        private void endedWindow(boolean left, long endedMs) {
            if (leaving) return;
            final long remaining = Math.max(0, 10 - endedMs / 1000);
            if (remaining == 0) {
                leaving = true;
                if (ended != null) ended.dismiss();
                activity.leaveSession();
                return;
            }
            if (ended != null) return;
            ended = new Sheet(activity, Tr.t("Co-op ended"), (left ? Tr.t("The other player left.")
                    : Tr.t("The connection to the other player was lost.")) + " "
                    + Tr.t("The game goes back to your own in a few seconds."))
                    .action(Tr.t("Back to My Game"), null, true, false, () -> {
                        leaving = true;
                        activity.leaveSession();
                    })
                    .cancelable(false);
            ended.show();
        }
    }
}
