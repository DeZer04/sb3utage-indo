package io.github.dezer04.sb3utage;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the co-op window shows, one page at a time: where the other player is (the same Wi-Fi or the internet) and
 * host or join; the room with its two players; the room code; the rooms found; why it didn't work and what to do.
 * It only draws the state it is given and tells its Actions what was tapped; CoopWindow does the rest. No activity
 * and no native call in here, so every page can be drawn on a PC (rc109/uiprev).
 */
final class CoopView {
    /** What the player asked for. */
    interface Actions {
        /** A room: on this Wi-Fi, or (Internet) on the co-op server, public (in its list) or only for the code. */
        void host(boolean isPublic);
        void setPublic(boolean isPublic);
        /** Player 1: player 2 (named) out of the room. */
        void remove(String name);
        /** This player's name in internet rooms. */
        void rename();
        /** Whether this phone can change to player 1's patch, as a room in the list says it. */
        boolean canFollow(String patch);
        /** What following player 1's patch and mods needs (the failure's "mismatch"), and doing it. */
        CoopFollow.Offer offer(JSONObject mismatch);
        void follow(CoopFollow.Offer offer);
        /** A mod's name for players, by its id; the id when it is not known here. */
        String modName(String id);
        /** The Library, at the mod `id` ("" its list): the game ends there. */
        void library(String id);
        void browse();
        /** The last room once more (Info.again). */
        void again();
        void joinCode(String code);
        void joinRoom(String id);
        void joinAddress(String address);
        void start();
        /** Out of the room, the search or the failure, to the first page. */
        void leave();
        /** The same again after a failure. */
        void retry();
        void copy(String code);
        void share(String code);
        /** The clipboard's text, "" without one. */
        String clipboard();
        /** Co-op Settings: what player 1 decides for both, the name, playing with a PC (CoopSettings). */
        void settings();
        void help();
        void close();
        /** What a line of the check offers (CoopCheck). */
        void fix(CoopRules.Trouble what);
        /** Something was tapped: draw the page again now, not with the next look at the lobby. */
        void changed();
    }

    /** This phone, as the other one must be too, and its network. */
    static final class Info {
        String app = "", patch = "none", extra = "", mods = "none", files = "";
        int versionCode;
        boolean ready;             // the game has loaded its files
        String connection = "";    // "Wi-Fi", "mobile data"...; "" none
        boolean relayKnown;        // co-op over the internet is offered
        boolean relayTooNew;       // ... but only to a newer app
        int serverMs = -1;         // the relay's round trip; -1 being asked, -2 no answer
        boolean crossPlay;
        String nick = "";          // this player's name in internet rooms
        CoopRules.Phone phone = new CoopRules.Phone();  // what could make co-op stutter here
        String again = "";         // the button to the last room ("Join Budi Again"), "" none
        String seeking = "";       // on this Wi-Fi: this player's room is joined as soon as it shows up
        String following = "";     // player 1's patch and mods are on for this session: the sentence about it

        int modCount() {
            return mods.isEmpty() || "none".equals(mods) ? 0 : mods.split(",").length;
        }
    }

    static final int GOOD_MS = 80, FAIR_MS = 150;
    static final int CODE_LENGTH = 6;
    /** The relay's letters: no 0/O and no 1/I/L (tools/netplay-relay codeAlphabet). */
    private static final Pattern CODE = Pattern.compile("(?<![A-Za-z0-9])[A-HJKMNP-Z2-9]{6}(?![A-Za-z0-9])");

    private final Context context;
    private final Actions actions;
    private final boolean wide;             // two columns
    private final LinearLayout content, footer;
    private final EditText address, code;
    private String shape = "";              // what is shown now: rebuilt only when it changes
    private TextView pingText, serverText;  // numbers that change in place, so no tap is lost to a rebuild
    private TextView joinButton, codeNote;
    private LinearLayout roomList;          // the public rooms, kept up to date without touching the code being typed
    private String roomsShown = "";

    boolean internet;        // the tab
    boolean typingCode;      // the page to join over the internet: a code, or a room from the list
    private boolean opening;  // the page to open a room over the internet: private or public
    private boolean details, byAddress;
    private Info info = new Info();
    private CoopRooms.Snapshot rooms = new CoopRooms.Snapshot();

    CoopView(Context context, Actions actions, boolean wide) {
        this.context = context;
        this.actions = actions;
        this.wide = wide;
        content = column();
        footer = new LinearLayout(context);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        address = field("192.168.43.1", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 16);
        code = field("K7QX2M", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 30);
        code.setLetterSpacing(0.25f);
        code.setGravity(Gravity.CENTER);
        code.setTypeface(Typeface.DEFAULT_BOLD);
        code.setFilters(new InputFilter[] {new InputFilter.AllCaps(), new InputFilter.LengthFilter(CODE_LENGTH)});
        code.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        code.setOnEditorActionListener((v, action, event) -> {
            joinTyped();
            return true;
        });
        address.setOnEditorActionListener((v, action, event) -> {
            joinAddress();
            return true;
        });
        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { codeState(); }
        });
    }

    View content() { return content; }

    /** The page's buttons, kept in view under it. */
    View footer() { return footer; }

    /** The previews: everything that folds, open. */
    void openAll() { details = byAddress = true; }

    /** The public rooms as last heard, for the page that lists them. */
    void rooms(CoopRooms.Snapshot now) { rooms = now; }

    /** The previews: the page to open a room over the internet. */
    void openingPage() { opening = true; }

    /** Back: one page back. False on the first page (the window closes). */
    boolean back(JSONObject lobby) {
        if ((typingCode || opening) && "off".equals(lobby.optString("phase", "off"))) {
            typingCode = opening = false;
            return true;
        }
        if ("off".equals(lobby.optString("phase", "off"))) return false;
        actions.leave();
        return true;
    }

    /** Shows the state now: `lobby` is the runtime's co-op status, `now` this phone. */
    void update(JSONObject lobby, Info now) {
        info = now;
        final String phase = lobby.optString("phase", "off");
        switch (phase) {
            case "hosting": hosting(lobby); break;
            case "browsing":
                if (lobby.optBoolean("relay")) joining(lobby);
                else browsing(lobby);
                break;
            case "joining": joining(lobby); break;
            case "inroom": inRoom(lobby); break;
            case "starting": starting(lobby.optInt("slot") == 0); break;
            case "restarting": restarting(); break;
            case "failed": failed(lobby); break;
            default:
                if (typingCode) typing();
                else if (opening) opening();
                else first();
        }
        if (serverText != null) {
            serverText.setText(serverLine());
            serverText.setTextColor(info.serverMs == -2 ? Ui.WARNING : info.serverMs > 0 ? quality(info.serverMs) : Ui.MUTED);
        }
        if (roomList != null) showRooms();
        final JSONObject other = member(lobby, lobby.optInt("slot") == 0 ? 1 : 0);
        if (pingText != null && other != null) {
            final int ping = other.optInt("ping");
            pingText.setText(ping > 0 ? pingLine(ping) : Tr.t("Connected"));
            pingText.setTextColor(ping > 0 ? quality(ping) : Ui.SUCCESS);
        }
    }

    // --- pages -----------------------------------------------------------------------------------

    /** Where is the other player, and who hosts. */
    private void first() {
        final boolean online = info.relayKnown;
        page("first:" + internet + ":" + online + ":" + info.relayTooNew + ":" + details + ":" + (info.serverMs == -2) + ":" + info.connection + info.nick + info.again + setupShape(), () -> {
            final LinearLayout tabs = row();
            tabs.setBackground(Ui.box(context, Ui.RAISED, Ui.BORDER, Ui.RADIUS_PILL));
            tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
            tabs.addView(tab(Tr.t("Same Wi-Fi"), !internet, () -> internet = false), weight(0));
            tabs.addView(tab(Tr.t("Internet"), internet, () -> internet = true), weight(dp(3)));
            content.addView(tabs, Ui.matchWidth(dp(2)));

            content.addView(line(internet ? Tr.t("Play from anywhere: with a friend by room code, or with anyone in a public "
                    + "room. Mobile data works too.")
                    : Tr.t("Both phones on the same Wi-Fi, or on one phone's hotspot. No code needed."), 12.5f, Ui.SECONDARY));
            final boolean blocked = internet && !online;
            if (blocked) {
                content.addView(notice(info.relayTooNew ? Tr.t("Co-op over the internet needs a newer app version.")
                        : Tr.t("Co-op over the internet isn't available right now. Playing on the same Wi-Fi still works."),
                        Ui.PENDING), Ui.matchWidth(dp(6)));
            } else if (internet && info.serverMs == -2) {
                content.addView(notice(Tr.t("The co-op server doesn't answer. Check this phone's internet connection."),
                        Ui.WARNING), Ui.matchWidth(dp(6)));
            }

            if (!info.again.isEmpty() && !wide) {
                final LinearLayout.LayoutParams at = Ui.matchWidth(dp(8));
                at.height = dp(46);
                content.addView(primary(info.again, actions::again), at);
            }
            final View host = card(R.drawable.ic_coop_host, Tr.t("Host a Room"), Tr.t("Player 1"),
                    Tr.t("Your save is played, and the progress is kept in it."), blocked ? null : () -> {
                        if (internet) opening = true;
                        else actions.host(false);
                    });
            final View join = card(R.drawable.ic_coop_join, Tr.t("Join a Room"), Tr.t("Player 2"),
                    Tr.t("You play on the host's save. Your own save is not changed."), blocked ? null : () -> {
                        if (internet) typingCode = true;
                        else actions.browse();
                    });
            content.addView(pair(host, join), Ui.matchWidth(dp(8)));

            if ((internet && !blocked || !info.again.isEmpty()) && wide && !details) {
                // Beside each other: under each other the second was below the edge of a phone held sideways. The name is
                // in Co-op Settings too.
                content.addView(pair(setupBox(false), info.again.isEmpty() ? nameRow() : primary(info.again, actions::again)), Ui.matchWidth(dp(8)));
            } else {
                setupCard(false);
                if (internet && !blocked) content.addView(nameRow(), Ui.matchWidth(dp(8)));
            }
            buttons(plain(Tr.t("Close"), actions::close), plain(wide ? Tr.t("Co-op Settings") : Tr.t("Settings"), actions::settings),
                    howToPlay());
        });
    }

    private View howToPlay() {
        final boolean small = !wide && CoopStart.largeLetters(context);
        final TextView button = plain(small ? "?" : Tr.t("How to Play"), actions::help);
        if (small) button.setMinWidth(dp(44));
        button.setContentDescription(Tr.t("How to Play"));
        return button;
    }

    /** The name other players see in internet rooms (strangers too, in a public one). */
    private View nameRow() {
        final LinearLayout row = row();
        row.setPadding(dp(14), dp(8), dp(10), dp(8));
        row.setBackground(Ui.box(context, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        final TextView name = Ui.text(context, Tr.t("Your name in the room: {name}").replace("{name}", info.nick), 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(name, weight(0));
        row.addView(Ui.chip(context, Tr.t("Change"), false, true, v -> actions.rename()));
        return row;
    }

    /** Opening a room over the internet: who may come in. */
    private void opening() {
        page("open:" + info.nick + setupShape(), () -> {
            content.addView(heading(Tr.t("Who may join?")));
            final View closed = card(R.drawable.ic_coop_join, Tr.t("Private Room"), Tr.t("With the code"),
                    Tr.t("Only players you send the room code to."), () -> open(false));
            final View everyone = card(R.drawable.ic_coop, Tr.t("Public Room"), Tr.t("In the list"),
                    Tr.t("Shown in the room list, for anyone who looks for a friend to play with. You can remove a player."),
                    () -> open(true));
            content.addView(pair(closed, everyone), Ui.matchWidth(dp(8)));
            content.addView(line(Tr.t("In the list others see your name, your patch and your mods, nothing else."), 12.5f, Ui.SECONDARY));
            content.addView(nameRow(), Ui.matchWidth(dp(8)));
            buttons(plain(Tr.t("Back"), () -> opening = false), null, null);
        });
    }

    private void open(boolean isPublic) {
        opening = false;
        actions.host(isPublic);
    }

    /** Joining over the internet: the code from player 1's screen, or a public room. */
    private void typing() {
        page("code:" + details + setupShape(), () -> {
            final LinearLayout left = column();
            left.addView(heading(Tr.t("Type the room code")));
            left.addView(line(Tr.t("Player 1 sees it on their screen after tapping Host a Room."), 12.5f, Ui.SECONDARY));
            detach(code);
            final LinearLayout.LayoutParams at = Ui.matchWidth(dp(8));
            at.height = dp(58);
            left.addView(code, at);
            final LinearLayout under = row();
            under.setPadding(0, dp(6), 0, 0);
            codeNote = line("", 12, Ui.MUTED);
            under.addView(codeNote, weight(0));
            under.addView(Ui.chip(context, Tr.t("Paste"), false, true, v -> paste()));
            left.addView(under);
            final LinearLayout right = column();
            right.addView(heading(Tr.t("Or join a public room")));
            roomList = column();
            roomsShown = "";
            right.addView(roomList, Ui.matchWidth(0));
            content.addView(pair(left, right), Ui.matchWidth(0));
            showRooms();
            setupCard(false);
            joinButton = primary(Tr.t("Join"), this::joinTyped);
            buttons(plain(Tr.t("Back"), () -> typingCode = false), null, joinButton);
            codeState();
            code.requestFocus();
        });
    }

    /** The public rooms, in their own part of the page: what is typed beside them stays. */
    private void showRooms() {
        final StringBuilder key = new StringBuilder().append(rooms.state).append(':').append(rooms.total).append(':').append(rooms.others);
        for (CoopRooms.Room r : rooms.rooms) {
            key.append('|').append(r.code).append(r.same).append(r.ageSeconds / 60).append(r.host).append(r.patch).append(r.mods);
        }
        if (key.toString().equals(roomsShown)) return;
        roomsShown = key.toString();
        final int at = roomList.indexOfChild(roomList.getFocusedChild());  // a gamepad stays on its line
        roomList.removeAllViews();
        for (CoopRooms.Room r : rooms.rooms) roomList.addView(publicRoom(r), Ui.matchWidth(dp(6)));
        if (rooms.rooms.isEmpty()) {
            roomList.addView(line(rooms.state == CoopRooms.ASKING ? Tr.t("Looking for rooms…")
                    : rooms.state == CoopRooms.NO_ANSWER ? Tr.t("The co-op server doesn't answer. Check this phone's internet connection.")
                    : rooms.state == CoopRooms.NOT_OFFERED ? Tr.t("The co-op server has no room list yet. Rooms with a code work.")
                    : Tr.t("Nobody has a public room open right now. Open one yourself: Host a Room > Public Room."),
                    12.5f, Ui.SECONDARY));
        }
        final int more = rooms.total - rooms.rooms.size();
        if (more > 0) roomList.addView(line(Tr.t("{n} more rooms").replace("{n}", String.valueOf(more)), 12, Ui.MUTED));
        if (rooms.others > 0) {
            // A PC's room counts as another version as long as "Play with a PC" is off here.
            roomList.addView(line((info.crossPlay ? Tr.t("{n} rooms run another app version.")
                    : Tr.t("{n} rooms run another app version, or were made on a PC.")).replace("{n}", String.valueOf(rooms.others)),
                    12, Ui.MUTED));
        }
        if (at >= 0 && at < roomList.getChildCount()) roomList.getChildAt(at).requestFocus();
    }

    private View publicRoom(CoopRooms.Room r) {
        // same: the app and the game file. The patch and the mods are player 1's own check, which this phone can follow.
        final boolean patch = !r.patch.isEmpty() && !r.patch.equals(info.patch);
        final boolean mods = !r.mods.isEmpty() && !sameMods(r.mods);
        final boolean ready = r.same && !patch && !mods, join = r.same && (!patch || actions.canFollow(r.patch));
        final LinearLayout card = row();
        card.setPadding(dp(14), dp(9), dp(14), dp(9));
        final LinearLayout words = column();
        final TextView name = Ui.text(context, r.host, 15, Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(name);
        words.addView(line(ready ? Tr.t("Ready to play")
                : !r.same ? Tr.t("Other game files")
                : patch && join ? Tr.t("Patch {patch}: this phone can change to it").replace("{patch}", patchName(r.patch))
                : patch ? Tr.t("Patch {patch}").replace("{patch}", patchName(r.patch))
                : Tr.t("Mods: {mods}").replace("{mods}", modsName(r.mods)), 12, ready ? Ui.SUCCESS : Ui.PENDING));
        final int minutes = r.ageSeconds / 60;
        words.addView(Ui.text(context, (ready ? patchName(r.patch) + "  ·  " + modsName(r.mods) + "  ·  " : "")
                + (minutes < 1 ? Tr.t("just opened") : Tr.t("open for {n} min").replace("{n}", String.valueOf(minutes))), 11.5f, Ui.MUTED));
        card.addView(words, weight(0));
        card.setBackground(Ui.touchBox(context, Ui.CARD, join ? Ui.GOLD : Ui.BORDER, Ui.RADIUS_CARD));
        if (join) {
            final TextView open = Ui.text(context, Tr.t("Join"), 14, Ui.GOLD2);
            open.setPadding(dp(10), 0, 0, 0);
            card.addView(open);
        }
        // One that differs can be tapped too: the next page says what to change, or changes the patch and the mods.
        tap(card, () -> actions.joinCode(r.code));
        return card;
    }

    /** The list's mods are cut to what the server keeps of them. */
    private boolean sameMods(String theirs) {
        return theirs.equals(info.mods) || theirs.length() > 80 && info.mods.startsWith(theirs);
    }

    private void codeState() {
        if (joinButton == null || codeNote == null || !typingCode) return;
        final String typed = code.getText().toString();
        final boolean whole = typed.length() == CODE_LENGTH, good = CODE.matcher(typed).matches();
        enable(joinButton, good);
        codeNote.setText(whole && !good ? Tr.t("A code never has 0, O, 1, I or L. Check it again.")
                : Tr.t("{n} of 6 characters").replace("{n}", String.valueOf(typed.length())));
        codeNote.setTextColor(whole && !good ? Ui.PENDING : Ui.MUTED);
    }

    private void joinTyped() {
        final String typed = code.getText().toString();
        if (CODE.matcher(typed).matches()) actions.joinCode(typed);
    }

    /** The code out of the clipboard: alone, or in the message that Share sends. */
    private void paste() {
        final String found = codeIn(actions.clipboard());
        if (found.isEmpty()) {
            codeNote.setText(Tr.t("There is no room code in the clipboard."));
            codeNote.setTextColor(Ui.PENDING);
            return;
        }
        code.setText(found);
        code.setSelection(found.length());
    }

    static String codeIn(String text) {
        if (text == null) return "";
        final String alone = text.trim().toUpperCase(Locale.ROOT);
        if (CODE.matcher(alone).matches()) return alone;
        final Matcher in = CODE.matcher(text);
        String last = "";
        while (in.find()) last = in.group();
        return last;
    }

    /** Player 1's room: the code (internet) or how to find it (Wi-Fi), the two players, Start. */
    private void hosting(JSONObject lobby) {
        final boolean online = lobby.optBoolean("relay"), listed = online && lobby.optBoolean("public");
        final String room = lobby.optString("code");
        final JSONObject other = member(lobby, 1);
        final String who = other != null ? other.optString("name") : null;
        final String refusedName = lobby.optString("refusedName");
        final JSONObject refused = lobby.optJSONObject("refused");
        final boolean turnedAway = !refusedName.isEmpty() && refused != null && !refused.optString("field").isEmpty();
        final String message = lobby.optString("message");
        final String addresses = addresses(lobby.optJSONArray("addresses"));
        final java.util.List<CoopCheck.Line> check = CoopCheck.lines(info.phone, true);
        page("host:" + checkShape(check) + online + listed + ":" + room + ":" + who + ":" + refusedName + ":" + (turnedAway ? refused.toString() : "")
                + ":" + message + ":" + addresses + ":" + details + setupShape(), () -> {
            if (online && room.isEmpty()) {
                busy(Tr.t("Making a room…"), Tr.t("The co-op server is preparing your code."));
                buttons(plain(Tr.t("Cancel"), actions::leave), null, null);
                return;
            }
            steps(who == null ? 1 : 2);
            final LinearLayout left = box();
            if (online) {
                left.addView(Ui.caption(context, Tr.t("Room code")));
                final TextView big = Ui.text(context, room, 34, Ui.GOLD2);
                big.setTypeface(Typeface.DEFAULT_BOLD);
                big.setLetterSpacing(0.16f);
                big.setSingleLine(true);
                big.setTextIsSelectable(true);
                left.addView(big);
                final LinearLayout send = row();
                send.addView(Ui.chip(context, Tr.t("Share"), true, true, v -> actions.share(room)));
                final LinearLayout.LayoutParams gap = wrap();
                gap.leftMargin = dp(8);
                send.addView(Ui.chip(context, Tr.t("Copy"), false, true, v -> actions.copy(room)), gap);
                left.addView(send, Ui.matchWidth(dp(4)));
                final LinearLayout open = row();
                open.setPadding(0, dp(10), 0, dp(2));
                final LinearLayout words = column();
                words.addView(Ui.text(context, listed ? Tr.t("Public Room") : Tr.t("Private Room"), 14, Ui.TEXT));
                words.addView(Ui.text(context, listed ? Tr.t("Shown in the room list") : Tr.t("Only with the code"), 12,
                        listed ? Ui.SUCCESS : Ui.SECONDARY));
                open.addView(words, weight(0));
                open.addView(Ui.toggle(context, listed));
                tap(open, () -> actions.setPublic(!listed));
                left.addView(open, Ui.matchWidth(0));
            } else {
                left.addView(Ui.caption(context, Tr.t("On the other phone")));
                left.addView(line(Tr.t("Co-op > Same Wi-Fi > Join a Room"), 14, Ui.TEXT));
                if (!addresses.isEmpty()) {
                    left.addView(line(Tr.t("If the room doesn't show up there, join by address: ") + addresses, 11.5f, Ui.MUTED));
                }
            }
            final LinearLayout right = column();
            right.addView(player(1, lobby, true), Ui.matchWidth(0));
            final LinearLayout second = player(2, lobby, false);
            if (who != null) second.addView(Ui.chip(context, Tr.t("Remove Player"), false, true, v -> actions.remove(who)));
            right.addView(second, Ui.matchWidth(dp(6)));
            if (check.isEmpty() && who != null) right.addView(CoopCheck.box(context, info.phone, check, this::fix), Ui.matchWidth(dp(6)));
            content.addView(pair(left, right), Ui.matchWidth(dp(8)));
            if (!check.isEmpty()) content.addView(CoopCheck.box(context, info.phone, check, this::fix), Ui.matchWidth(dp(8)));

            if (turnedAway) {
                content.addView(notice(Tr.t("{name} can't join: {reason}").replace("{name}", refusedName)
                        .replace("{reason}", reason(refused))
                        + ("patch".equals(refused.optString("field")) || "mods".equals(refused.optString("field"))
                        ? " " + Tr.t("Their phone can change to your patch and mods if it has them: wait a moment.") : ""), Ui.WARNING),
                        Ui.matchWidth(dp(8)));
            }
            if (!message.isEmpty()) content.addView(notice(lobbyMessage(message), Ui.WARNING), Ui.matchWidth(dp(8)));
            content.addView(line(who == null ? listed ? Tr.t("Players who look for a room see yours. You can send the code too. "
                    + "Keep this window open.")
                    : online ? Tr.t("Send the code to your friend. Keep this window open.")
                    : Tr.t("Keep this window open until your friend is in.")
                    : Tr.t("Player 2 is in. Tap Start: both phones restart into co-op with your save."), 12.5f,
                    who == null ? Ui.SECONDARY : Ui.TEXT));
            setupCard(turnedAway);
            final TextView start = primary(who == null ? Tr.t("Waiting for player 2…") : Tr.t("Start"), actions::start);
            enable(start, who != null);
            final TextView settings = plain(Tr.t("Co-op Settings"), actions::settings);
            if (!wide) {  // three buttons don't fit beside each other there
                final LinearLayout.LayoutParams at = Ui.matchWidth(dp(8));
                at.height = dp(44);
                content.addView(settings, at);
            }
            buttons(plain(Tr.t("Close Room"), actions::leave), wide ? settings : null, start);
        });
    }

    /** Looking for rooms on this Wi-Fi. */
    private void browsing(JSONObject lobby) {
        final JSONArray rooms = lobby.optJSONArray("rooms");
        final int count = rooms != null ? rooms.length() : 0;
        final boolean longer = lobby.optLong("browsingMs") > 8000;
        final String asking = lobby.optString("asking");
        final StringBuilder key = new StringBuilder("browse:" + longer + ":" + asking + ":" + byAddress + info.seeking);
        for (int i = 0; i < count; ++i) {
            final JSONObject r = rooms.optJSONObject(i);
            if (r != null) key.append('|').append(r.optString("id")).append(r.optString("host")).append(r.optBoolean("full"))
                    .append(r.optJSONObject("difference"));
        }
        page(key.toString(), () -> {
            if (count == 0) {
                busy(!info.seeking.isEmpty() ? Tr.t("Waiting for {name}'s room…").replace("{name}", info.seeking)
                                : asking.isEmpty() ? Tr.t("Looking for rooms…") : Tr.t("Asking {address}…").replace("{address}", asking),
                        info.seeking.isEmpty() ? Tr.t("Player 1 taps Host a Room; the room then shows up here.")
                                : Tr.t("You go in automatically as soon as it is open."));
            } else {
                content.addView(heading(Tr.t("Rooms on this Wi-Fi")));
            }
            for (int i = 0; i < count; ++i) {
                final JSONObject r = rooms.optJSONObject(i);
                if (r != null) content.addView(roomCard(r), Ui.matchWidth(dp(6)));
            }
            if (count == 0 && longer) {
                final LinearLayout tips = box();
                tips.addView(Ui.caption(context, Tr.t("No room yet?")));
                tips.addView(line("•  " + Tr.t("Both phones must be on the same Wi-Fi, or one on the other's hotspot."), 12.5f, Ui.TEXT));
                tips.addView(line("•  " + Tr.t("Public Wi-Fi often keeps phones apart: use one phone's hotspot."), 12.5f, Ui.TEXT));
                tips.addView(line("•  " + Tr.t("Or join by address, below."), 12.5f, Ui.TEXT));
                content.addView(tips, Ui.matchWidth(dp(8)));
            }
            content.addView(folder(Tr.t("Join by address"), byAddress, () -> byAddress = !byAddress));
            if (byAddress) {
                content.addView(line(Tr.t("Type the address that player 1's screen shows."), 12, Ui.SECONDARY));
                final LinearLayout entry = row();
                detach(address);
                entry.addView(address, new LinearLayout.LayoutParams(0, dp(46), 1f));
                final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
                at.leftMargin = dp(10);
                entry.addView(plain(Tr.t("Join"), this::joinAddress), at);
                content.addView(entry, Ui.matchWidth(dp(4)));
            }
            buttons(plain(Tr.t("Back"), actions::leave), null, null);
        });
    }

    private void joinAddress() {
        final String typed = address.getText().toString().trim();
        if (!typed.isEmpty()) actions.joinAddress(typed);
    }

    private View roomCard(JSONObject r) {
        final JSONObject difference = r.optJSONObject("difference");
        final boolean differs = difference != null && !difference.optString("field").isEmpty();
        final boolean full = r.optBoolean("full");
        final String id = r.optString("id");
        final LinearLayout card = row();
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        final LinearLayout words = column();
        final TextView name = Ui.text(context, Tr.t("{name}'s room").replace("{name}", r.optString("host")), 15, full ? Ui.MUTED : Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        words.addView(name);
        words.addView(line(differs ? reason(difference) : full ? Tr.t("Already has two players") : Tr.t("Ready to play"), 12,
                differs ? Ui.PENDING : full ? Ui.MUTED : Ui.SUCCESS));
        card.addView(words, weight(0));
        final boolean open = !full && !differs;
        card.setBackground(Ui.touchBox(context, Ui.CARD, open ? Ui.GOLD : Ui.BORDER, Ui.RADIUS_CARD));
        if (open) card.addView(Ui.text(context, Tr.t("Join"), 14, Ui.GOLD2));
        // A room that differs can still be tapped: the next page then says what to change.
        if (!full) tap(card, () -> actions.joinRoom(id));
        return card;
    }

    private void joining(JSONObject lobby) {
        final String room = lobby.optString("code");
        page("joining:" + room, () -> {
            busy(room.isEmpty() ? Tr.t("Joining the room…") : Tr.t("Joining room {code}…").replace("{code}", room),
                    Tr.t("Comparing both phones and measuring the connection."));
            buttons(plain(Tr.t("Cancel"), actions::leave), null, null);
        });
    }

    /** Player 2 in the room: everything is done, player 1 starts. */
    private void inRoom(JSONObject lobby) {
        final JSONObject host = member(lobby, 0);
        final java.util.List<CoopCheck.Line> check = CoopCheck.lines(info.phone, false);
        page("inroom:" + checkShape(check) + (host != null ? host.optString("name") : "") + info.following, () -> {
            steps(2);
            content.addView(pair(player(1, lobby, false), player(2, lobby, true)), Ui.matchWidth(dp(8)));
            content.addView(notice(Tr.t("You're in. Waiting for player 1 to tap Start…"), Ui.SUCCESS), Ui.matchWidth(dp(8)));
            content.addView(CoopCheck.box(context, info.phone, check, this::fix), Ui.matchWidth(dp(8)));
            if (!info.following.isEmpty()) content.addView(line(info.following, 12.5f, Ui.TEXT));
            content.addView(line(Tr.t("You play on the host's save. Your own save is not changed."), 12.5f, Ui.SECONDARY));
            buttons(plain(Tr.t("Leave"), actions::leave), null, null);
        });
    }

    private void starting(boolean host) {
        page("starting:" + host, () -> {
            steps(3);
            busy(host ? Tr.t("Sending your save to player 2…") : Tr.t("Getting the host's save…"),
                    Tr.t("This takes a few seconds. Don't close the app."));
            buttons(plain(Tr.t("Cancel"), actions::leave), null, null);
        });
    }

    private void restarting() {
        page("restart:", () -> {
            steps(3);
            busy(Tr.t("Starting co-op…"), Tr.t("The game starts again with the host's save."));
            footer.removeAllViews();
        });
    }

    /** What went wrong, both phones side by side when they differ, and what to do now. */
    private void failed(JSONObject lobby) {
        final JSONObject mismatch = lobby.optJSONObject("mismatch");
        final boolean differs = mismatch != null && !mismatch.optString("field").isEmpty();
        final String error = lobby.optString("relayError");
        final int detail = lobby.optInt("relayDetail");
        final String message = lobby.optString("message");
        final CoopFollow.Offer offer = differs ? actions.offer(mismatch) : new CoopFollow.Offer();
        final int follow = offer.needs;
        page("failed:" + (differs ? mismatch.toString() : error + detail + message) + ":" + follow + details + setupShape(), () -> {
            final String title, about;
            if (differs) {
                title = follow == CoopFollow.MODS ? Tr.t("Player 1's mods aren't all on this phone")
                        : differenceTitle(mismatch.optString("field"));
                about = follow == CoopFollow.READY ? followText(offer)
                        : follow == CoopFollow.MISSING ? Tr.t("Player 1's patch isn't on this phone yet. Install it from the Patch "
                        + "page: the app then goes back to the room by itself, and after the session your own patch is back.")
                        : follow == CoopFollow.MODS ? Tr.t("Do this first, then join the room again:")
                        : differenceAdvice(mismatch);
            } else if (!error.isEmpty()) {
                title = relayTitle(error);
                about = relayAdvice(error, detail);
            } else {
                title = lobbyMessage(message);
                about = "The host closed the room.".equals(message)
                        ? Tr.t("Ask player 1 to host a new room, then join again.")
                        : "The storage is almost full.".equals(message) ? Tr.t("Free up some storage, then try again.")
                        : Tr.t("Try again. If it keeps happening, both players go back to the first page and start over.");
            }
            final TextView head = heading(title);
            head.setTextColor(Ui.DANGER_TEXT);
            content.addView(head);
            if (differs && comparable(mismatch)) {
                final String field = mismatch.optString("field");
                content.addView(pair(side(Tr.t("This phone"), value(field, mismatch.optString("ours"))),
                        side(Tr.t("The other phone"), value(field, mismatch.optString("theirs")))), Ui.matchWidth(dp(8)));
            }
            content.addView(line(about, 13.5f, Ui.TEXT));
            for (int i = 0; i < offer.lacks.size() && i < MOST_LACKS; ++i) {
                content.addView(line("•  " + lack(offer.lacks.get(i), actions.modName(offer.lacks.get(i).theirs.id)), 13.5f, Ui.TEXT));
            }
            if (offer.lacks.size() > MOST_LACKS) {
                content.addView(line(Tr.t("... and {n} more.").replace("{n}", String.valueOf(offer.lacks.size() - MOST_LACKS)),
                        12.5f, Ui.SECONDARY));
            }
            if (differs && follow == CoopFollow.NO && !mismatch.optString("mods").isEmpty()) {
                content.addView(notice(Tr.t("The mods differ too. Player 1 has: {theirs}. This phone has: {ours}.")
                        .replace("{theirs}", modsName(mismatch.optString("mods"))).replace("{ours}", modsName(info.mods)),
                        Ui.PENDING), Ui.matchWidth(dp(8)));
            }
            if (!differs && "mismatch".equals(error)) setupCard(true);
            final boolean another = "no_room".equals(error) || "full".equals(error) || "removed".equals(error);
            buttons(plain(Tr.t("Back"), actions::leave), null, follow == CoopFollow.MODS
                    ? primary(Tr.t("Open the Library"), () -> actions.library(fromLibrary(offer)))
                    : follow != CoopFollow.NO
                    ? primary(follow == CoopFollow.MISSING ? Tr.t("Install the Patch")
                            : offer.mods == null ? Tr.t("Use Player 1's Patch")
                            : offer.patch.isEmpty() ? Tr.t("Use Player 1's Mods") : Tr.t("Use Player 1's Patch and Mods"),
                            () -> actions.follow(offer))
                    : another ? primary("no_room".equals(error) ? Tr.t("Change the Code") : Tr.t("Other Rooms"), () -> {
                        actions.leave();
                        typingCode = true;
                    }) : primary(Tr.t("Try Again"), actions::retry));
        });
    }

    private static final int MOST_LACKS = 6;

    /** What changes on this phone for the session, before anything does. */
    private String followText(CoopFollow.Offer offer) {
        if (offer.mods == null) {
            return Tr.t("This phone can change to player 1's patch for this session. The game "
                    + "starts again and goes back to the room by itself; afterwards your own patch is back.");
        }
        final StringBuilder names = new StringBuilder();
        for (CoopMods.Mod m : offer.mods) names.append(names.length() == 0 ? "" : ", ").append(actions.modName(m.id));
        final String text = !offer.patch.isEmpty()
                ? Tr.t("This phone can change to player 1's patch and mods for this session (mods: {mods}). The game starts again "
                        + "once and goes back to the room by itself; afterwards your own patch and mods are back.")
                : offer.mods.isEmpty()
                ? Tr.t("Player 1 plays without mods. This phone can do so too for this session: the game starts again and goes back "
                        + "to the room by itself; afterwards your own mods are back.")
                : Tr.t("This phone can play player 1's mods, in their order, for this session: {mods}. The game starts again and "
                        + "goes back to the room by itself; afterwards your own mods are back.");
        return text.replace("{mods}", offer.mods.isEmpty() ? Tr.t("no mods") : names);
    }

    /** One mod that keeps this phone out, and what to do about it. */
    static String lack(CoopMods.Need n, String name) {
        final String text;
        switch (n.why) {
            case MISSING: text = Tr.t("Install {mod} {theirs} from the Library."); break;
            case OLDER: text = Tr.t("Update {mod} to {theirs}: this phone has {ours}."); break;
            case NEWER: text = Tr.t("{mod}: player 1 has {theirs}, this phone {ours}. Player 1 updates it."); break;
            default: text = Tr.t("{mod} {theirs} is another file here. Both install it again from the Library."); break;
        }
        return text.replace("{mod}", name).replace("{theirs}", n.theirs.version).replace("{ours}", n.ours);
    }

    /** The one mod to open the Library at, "" when there are several (or it is player 1's turn). */
    private static String fromLibrary(CoopFollow.Offer offer) {
        return offer.lacks.size() == 1 && offer.lacks.get(0).why != CoopMods.Why.NEWER ? offer.lacks.get(0).theirs.id : "";
    }

    private void fix(CoopRules.Trouble what) {
        actions.fix(what);
        actions.changed();
    }

    private String checkShape(java.util.List<CoopCheck.Line> lines) {
        final StringBuilder s = new StringBuilder().append(info.phone.wifiMhz >= 5925 ? 6 : info.phone.wifiMhz >= 4900 ? 5 : 0).append(info.phone.heat >= 0);
        for (CoopCheck.Line line : lines) s.append(line.what).append(line.text).append(line.fix).append('|');
        return s.append(':').toString();
    }

    // --- this phone ------------------------------------------------------------------------------

    private String setupShape() {
        return ":" + info.app + info.patch + info.extra + info.mods + info.files + info.ready;
    }

    /** What must be the same on both phones: one line, opened to compare the phones line by line. */
    private void setupCard(boolean open) { content.addView(setupBox(open), Ui.matchWidth(dp(8))); }

    private View setupBox(boolean open) {
        final boolean all = details || open;
        final LinearLayout box = box();
        final LinearLayout head = row();
        final LinearLayout words = column();
        words.addView(Ui.caption(context, Tr.t("Must be the same on both phones")));
        if (!all) {
            final int mods = info.modCount();
            words.addView(line(Tr.t("App") + " " + info.app + "  ·  "
                    + ("none".equals(info.patch) ? "" : Tr.t("Patch") + " ") + patchName(info.patch)
                    + (info.extra.isEmpty() ? "" : " +") + "  ·  "
                    + (mods == 0 ? Tr.t("no mods") : mods == 1 ? Tr.t("1 mod") : Tr.t("{n} mods").replace("{n}", String.valueOf(mods))),
                    12.5f, Ui.TEXT));
        }
        head.addView(words, weight(0));
        if (!open) head.addView(Ui.text(context, all ? Tr.t("Close details") : Tr.t("Details"), 12.5f, Ui.GOLD2));
        box.addView(head);
        if (all) {
            box.addView(fact(Tr.t("App"), info.app + " (" + info.versionCode + ")", Ui.TEXT));
            box.addView(fact(Tr.t("Patch"), patchName(info.patch) + (info.extra.isEmpty() ? "" : "  +  " + info.extra),
                    info.extra.isEmpty() ? Ui.TEXT : Ui.PENDING));
            box.addView(fact(Tr.t("Mods"), modsName(info.mods), Ui.TEXT));
            box.addView(fact(Tr.t("Game files"), info.ready ? info.files : Tr.t("not loaded yet"), info.ready ? Ui.TEXT : Ui.PENDING));
            box.addView(fact(Tr.t("Connection"), info.connection.isEmpty() ? Tr.t("none") : info.connection,
                    info.connection.isEmpty() ? Ui.WARNING : Ui.TEXT));
            if (info.relayKnown) {
                final LinearLayout server = fact(Tr.t("Co-op server"), serverLine(), Ui.MUTED);
                serverText = (TextView) server.getChildAt(1);
                box.addView(server);
            }
        }
        if (!open) {
            box.setBackground(Ui.touchBox(context, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
            tap(box, () -> details = !details);
        }
        return box;
    }

    private String serverLine() {
        return info.serverMs == -1 ? Tr.t("checking…") : info.serverMs == -2 ? Tr.t("no answer") : pingLine(info.serverMs);
    }

    private LinearLayout fact(String name, String value, int color) {
        final LinearLayout row = row();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(4), 0, 0);
        row.addView(Ui.text(context, name, 12, Ui.MUTED), new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(Ui.text(context, value, 12, color), weight(0));
        return row;
    }

    // --- texts -----------------------------------------------------------------------------------

    static String pingLine(int ms) {
        return (ms <= GOOD_MS ? Tr.t("Good") : ms <= FAIR_MS ? Tr.t("Fair") : Tr.t("Slow")) + "  ·  " + ms + " ms";
    }

    static int quality(int ms) { return ms <= GOOD_MS ? Ui.SUCCESS : ms <= FAIR_MS ? Ui.PENDING : Ui.WARNING; }

    /** Why a phone can't play with the other one, in one sentence (a room in the list, a player turned away). */
    static String reason(JSONObject d) {
        final String field = d.optString("field");
        final String ours = value(field, d.optString("ours")), theirs = value(field, d.optString("theirs"));
        switch (field) {
            case "app": return fill(Tr.t("app version {theirs}, this phone has {ours}."), ours, theirs);
            case "game": return Tr.t("another game file.");
            case "patch": return fill(Tr.t("patch {theirs}, this phone has {ours}."), ours, theirs);
            case "mods":
                return ours.equals(theirs) ? Tr.t("the same mods, but a mod's file differs.")
                        : fill(Tr.t("mods {theirs}, this phone has {ours}."), ours, theirs);
            case "files": return Tr.t("other game files.");
            case "sim": return fill(Tr.t("another co-op version ({theirs}, this phone has {ours})."), ours, theirs);
            default: return Tr.t("the phones are set up differently.");
        }
    }

    private static String differenceTitle(String field) {
        switch (field) {
            case "app": case "sim": return Tr.t("The app versions differ");
            case "game": case "files": return Tr.t("The game files differ");
            case "patch": return Tr.t("The patches differ");
            case "mods": return Tr.t("The mods differ");
            default: return Tr.t("The phones are set up differently");
        }
    }

    private static String differenceAdvice(JSONObject d) {
        switch (d.optString("field")) {
            case "app": case "sim": return Tr.t("Install the same app version on both phones, then try again.");
            case "game": return Tr.t("Both phones need the same Japanese game file (S3HJ08).");
            case "files": return Tr.t("One phone has another or a changed copy of the game. Use the same game file and patch on both.");
            case "patch": return Tr.t("Choose the same translation patch on both phones, then try again.");
            case "mods":
                return d.optString("ours").equals(d.optString("theirs"))
                        ? Tr.t("The names are the same, but a mod's file differs. Remove that mod and install it again from the "
                                + "same place on both phones.")
                        : Tr.t("Turn on the mods player 1 has on, in the same order, then join again.");
            default: return Tr.t("Compare the app, the patch and the mods on both phones.");
        }
    }

    /** The two values say something to a player (not two codes, not twice the same). */
    private static boolean comparable(JSONObject d) {
        final String field = d.optString("field");
        return !"files".equals(field) && !d.optString("ours").equals(d.optString("theirs"));
    }

    private static String value(String field, String value) {
        return "patch".equals(field) ? patchName(value) : "mods".equals(field) ? modsName(value) : value;
    }

    private static String relayTitle(String error) {
        switch (error) {
            case "no_room": return Tr.t("There is no room with that code");
            case "full": return Tr.t("That room already has two players");
            case "mismatch": return Tr.t("The phones are set up differently");
            case "rate_limit": return Tr.t("Too many tries");
            case "old_version": return Tr.t("The app needs an update");
            case "server_full": return Tr.t("The co-op server is full");
            case "removed": return Tr.t("Player 1 removed you from the room");
            case "unreachable": return Tr.t("The co-op server can't be reached");
            case "no_answer": return Tr.t("The room didn't answer");
            default: return Tr.t("The co-op server refused the request");
        }
    }

    /** What to do when the relay said no (runtime NetplayLobby::Snapshot::relayError). */
    private String relayAdvice(String error, int detail) {
        switch (error) {
            case "no_room": return Tr.t("Check the code with player 1. A code stops working when their room is closed.");
            case "full": return Tr.t("Someone else was faster. Choose another room, or ask player 1 to open a new one.");
            case "removed": return Tr.t("You can't go back to this room. Choose another one, or open your own.");
            case "mismatch": return versionAdvice(detail, info.versionCode, info.crossPlay);
            case "rate_limit": return Tr.t("Wait a minute, then try again.");
            case "old_version": return Tr.t("Update the app on both phones, then try again.");
            case "server_full": return Tr.t("Try again later, or play on the same Wi-Fi.");
            case "unreachable": return Tr.t("Check this phone's internet connection, or play on the same Wi-Fi.");
            case "no_answer": return Tr.t("Ask player 1 whether their room is still open, then try again.");
            default: return Tr.t("Try again. If it keeps happening, update the app on both phones.");
        }
    }

    /**
     * The room at the server has another version number than this phone sent. theirs: a version code, or below 0 (0x80000000
     * and up) the number of the co-op version that a device with "Play with a PC" on sends instead, as every PC does (runtime
     * NetplayCompat::RelayAppVersion); 0 when the server doesn't say. The same number but another game file doesn't come here
     * (netplay_lobby.cpp makes that a difference of its own).
     */
    static String versionAdvice(int theirs, int ours, boolean crossPlay) {
        if (theirs < 0) {
            return crossPlay ? Tr.t("The two devices have different co-op versions. Install the newest SB3Utage on both, then try again.")
                    : Tr.t("This room was made on a PC, or on a phone with \"Play with a PC (experimental)\" on. Turn it on here "
                            + "too: Co-op Settings > Advanced, then join again.");
        }
        if (theirs == 0) return Tr.t("Compare the app, the patch and the mods on both phones.");
        if (crossPlay) {
            return Tr.t("Player 1 doesn't have \"Play with a PC (experimental)\" on. Turn it off here to join their room.");
        }
        return theirs == ours
                ? Tr.t("The app version is the same, but the patch, the mods or the game file differ. Compare these "
                        + "lines with player 1's screen (Details):")
                : Tr.t("Player 1 has app version {theirs}, this phone {ours}. Install the same version on both.")
                        .replace("{theirs}", String.valueOf(theirs)).replace("{ours}", String.valueOf(ours));
    }

    static String patchName(String value) {
        return "none".equals(value) ? Tr.t("no patch (Japanese)") : value;
    }

    static String modsName(String value) {
        return "none".equals(value) || value.isEmpty() ? Tr.t("no mods") : value;
    }

    private static String fill(String template, String ours, String theirs) {
        return template.replace("{ours}", ours).replace("{theirs}", theirs);
    }

    /** The lobby's own messages (English in the runtime), in the app's language. */
    static String lobbyMessage(String message) {
        switch (message) {
            case "That room is full.": return Tr.t("That room already has two players.");
            case "That room has already started.": return Tr.t("That room has already started.");
            case "The room didn't answer.": return Tr.t("The room didn't answer.");
            case "Lost the connection to the room.": return Tr.t("Lost the connection to the room.");
            case "The host closed the room.": return Tr.t("Player 1 closed the room.");
            case "You are no longer in the room.": return Tr.t("Player 1 removed you from the room.");
            case "A player didn't answer. Try starting again.": return Tr.t("Player 2 didn't answer. Tap Start again.");
            case "The save is too big to send.": return Tr.t("The save is too big to send.");
            case "Another program is using the LAN play port (UDP 52130).":
                return Tr.t("Another app is using the co-op port (UDP 52130).");
            case "Couldn't open a network socket.": return Tr.t("Couldn't open a network connection.");
            case "The storage is almost full.": return Tr.t("The phone's storage is almost full.");
            default: return message.isEmpty() ? Tr.t("Co-op stopped") : message;
        }
    }

    private static String addresses(JSONArray list) {
        if (list == null) return "";
        final StringBuilder s = new StringBuilder();
        for (int i = 0; i < list.length(); ++i) {
            final String item = list.optString(i);
            if (item.isEmpty() || item.startsWith("100.")) continue;  // Tailscale: not for a Wi-Fi room
            if (s.length() > 0) s.append(", ");
            s.append(item);
        }
        return s.toString();
    }

    private static JSONObject member(JSONObject lobby, int slot) {
        final JSONArray members = lobby.optJSONArray("members");
        for (int i = 0; members != null && i < members.length(); ++i) {
            final JSONObject m = members.optJSONObject(i);
            if (m != null && m.optInt("slot") == slot) return m;
        }
        return null;
    }

    // --- pieces ----------------------------------------------------------------------------------

    /** Rebuilds the page only when what it shows changes, so taps and typing aren't lost. */
    private void page(String key, Runnable build) {
        if (key.equals(shape)) return;
        final boolean samePage = key.substring(0, key.indexOf(':')).equals(shape.isEmpty() ? "" : shape.substring(0, shape.indexOf(':')));
        shape = key;
        pingText = serverText = joinButton = codeNote = null;
        roomList = null;
        final int at = content.getFocusables(View.FOCUS_FORWARD).indexOf(content.findFocus());
        content.removeAllViews();
        build.run();
        if (content.isInTouchMode() || typingCode) return;
        // A gamepad: stay on the line just opened; on a new page, stand on what comes next (Host, Start, Try Again).
        final java.util.ArrayList<View> now = content.getFocusables(View.FOCUS_FORWARD);
        final View next = samePage && at >= 0 && at < now.size() ? now.get(at) : key.startsWith("first:") && now.size() > 2 ? now.get(2)
                : footer.getChildAt(footer.getChildCount() - 1);
        if (next != null) next.requestFocus();
    }

    /** Back on the left, the page's own step on the right. */
    private void buttons(View left, View middle, View right) {
        footer.removeAllViews();
        footer.addView(left, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        if (middle == null && right != null && !wide && CoopStart.largeLetters(context)) {
            // Upright with large letters: the page's own step takes the room that is left, its text cut at the end.
            ((TextView) right).setEllipsize(android.text.TextUtils.TruncateAt.END);
            ((TextView) right).setMinWidth(0);
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, dp(44), 1f);
            at.leftMargin = dp(8);
            footer.addView(right, at);
            return;
        }
        footer.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
        for (View view : new View[] {middle, right}) {
            if (view == null) continue;
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            at.leftMargin = dp(8);
            footer.addView(view, at);
        }
    }

    private TextView plain(String label, Runnable run) { return button(label, Ui.PLAIN, run); }

    private TextView primary(String label, Runnable run) { return button(label, Ui.PRIMARY, run); }

    private TextView button(String label, int style, Runnable run) {
        final TextView button = Ui.text(context, label, 14, style == Ui.PRIMARY ? Ui.ON_PLATE : Ui.TEXT);
        button.setTypeface(Ui.MEDIUM);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setMinWidth(dp(style == Ui.PRIMARY ? 132 : 84));
        button.setPadding(dp(16), 0, dp(16), 0);
        button.setBackground(Ui.plate(context, style, false));
        tap(button, run);
        return button;
    }

    private void tap(View view, Runnable run) {
        view.setOnClickListener(v -> {
            run.run();
            actions.changed();
        });
    }

    private static void enable(TextView button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : 0.45f);
    }

    /** Room open, friend in, start: where the two players are now. */
    private void steps(int now) {
        final String[] names = {Tr.t("Room"), Tr.t("Friend in"), Tr.t("Start")};
        final LinearLayout row = row();
        for (int i = 0; i < names.length; ++i) {
            final boolean done = i < now, next = i == now;
            if (i > 0) {
                final View bar = new View(context);
                bar.setBackgroundColor(done ? Ui.SUCCESS : Ui.BORDER_STRONG);
                final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, Math.max(1, dp(1)), 1f);
                at.leftMargin = at.rightMargin = dp(8);
                row.addView(bar, at);
            }
            final TextView mark = Ui.text(context, done ? "✓" : String.valueOf(i + 1), 11, done || next ? 0xFFFFFFFF : Ui.MUTED);
            mark.setGravity(Gravity.CENTER);
            mark.setBackground(Ui.box(context, done ? 0xFF2E8B57 : next ? Ui.ACCENT : Ui.RAISED, done || next ? 0 : Ui.BORDER, Ui.RADIUS_PILL));
            row.addView(mark, new LinearLayout.LayoutParams(dp(20), dp(20)));
            final TextView name = Ui.text(context, names[i], 12, done || next ? Ui.TEXT : Ui.MUTED);
            name.setPadding(dp(6), 0, 0, 0);
            row.addView(name);
        }
        content.addView(row, Ui.matchWidth(dp(2)));
    }

    /** A player's place in the room: who, or that it is still free. */
    private LinearLayout player(int number, JSONObject lobby, boolean self) {
        final JSONObject m = member(lobby, number - 1);
        final LinearLayout box = row();
        box.setPadding(dp(10), dp(8), dp(12), dp(8));
        final boolean here = m != null || self;
        box.setBackground(Ui.box(context, Ui.CARD, here ? Ui.BORDER_STRONG : Ui.BORDER, Ui.RADIUS_CARD));
        final TextView badge = Ui.text(context, "P" + number, 12, here ? Ui.ON_PLATE : Ui.MUTED);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.box(context, here ? 0xFF9E1B22 : Ui.RAISED, 0, 8));
        box.addView(badge, new LinearLayout.LayoutParams(dp(34), dp(34)));
        final LinearLayout words = column();
        words.setPadding(dp(10), 0, 0, 0);
        final String name = m != null ? m.optString("name") : "";
        final TextView title = Ui.text(context, here ? name.isEmpty() ? Tr.t("This phone") : name : Tr.t("Waiting…"), 14, here ? Ui.TEXT : Ui.MUTED);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(title);
        final TextView about = Ui.text(context, self ? Tr.t("You") : here ? Tr.t("Connected") : Tr.t("Not here yet"), 12,
                self ? Ui.SECONDARY : here ? Ui.SUCCESS : Ui.MUTED);
        words.addView(about);
        if (!self && here) pingText = about;
        box.addView(words, weight(0));
        return box;
    }

    /** A big choice: an icon, its name, who you are then, and what it means. */
    private View card(int icon, String title, String role, String about, Runnable run) {
        final LinearLayout card = column();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(Ui.touchBox(context, Ui.CARD, run != null ? Ui.GOLD : Ui.BORDER, Ui.RADIUS_CARD));
        final LinearLayout head = row();
        head.addView(Ui.icon(context, icon, run != null ? Ui.GOLD2 : Ui.MUTED, 22));
        final TextView name = Ui.text(context, title, 16, run != null ? Ui.TEXT : Ui.MUTED);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(dp(10), 0, dp(6), 0);
        head.addView(name, weight(0));
        head.addView(Ui.text(context, role, 11.5f, Ui.GOLD));
        card.addView(head);
        card.addView(line(about, 12.5f, Ui.SECONDARY));
        if (run != null) tap(card, run);
        else card.setAlpha(0.6f);
        return card;
    }

    /** One phone's side of a difference. */
    private View side(String who, String value) {
        final LinearLayout box = box();
        box.addView(Ui.caption(context, who));
        box.addView(line(value, 13.5f, Ui.TEXT));
        return box;
    }

    private void busy(String title, String about) {
        final LinearLayout row = row();
        row.setPadding(0, dp(12), 0, dp(12));
        final ProgressBar wheel = new ProgressBar(context);
        wheel.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        row.addView(wheel, new LinearLayout.LayoutParams(dp(34), dp(34)));
        final LinearLayout words = column();
        words.setPadding(dp(14), 0, 0, 0);
        words.addView(heading(title));
        words.addView(line(about, 12.5f, Ui.SECONDARY));
        row.addView(words, weight(0));
        content.addView(row, Ui.matchWidth(0));
    }

    /** A sentence in a frame of its colour. */
    private View notice(String text, int color) {
        final TextView view = Ui.text(context, text, 12.5f, Ui.TEXT);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setBackground(Ui.box(context, (color & 0xFFFFFF) | 0x1F000000, (color & 0xFFFFFF) | 0x80000000, Ui.RADIUS_CARD));
        return view;
    }

    private View folder(String title, boolean open, Runnable toggle) {
        final TextView view = Ui.text(context, title + (open ? "  ▾" : "  ▸"), 12.5f, Ui.SECONDARY);
        view.setPadding(dp(2), dp(10), dp(12), dp(6));
        tap(view, toggle);
        return view;
    }

    private View tab(String label, boolean on, Runnable click) {
        final TextView tab = Ui.text(context, label, 13.5f, on ? 0xFFFFFFFF : Ui.SECONDARY);
        tab.setTypeface(Ui.MEDIUM);
        tab.setGravity(Gravity.CENTER);
        tab.setMinHeight(dp(36));
        tab.setBackground(Ui.touchBox(context, on ? Ui.ACCENT : Ui.RAISED, 0, Ui.RADIUS_PILL));
        tap(tab, click);
        return tab;
    }

    /** Side by side on a wide window, one under the other on a narrow one. */
    private View pair(View a, View b) {
        final LinearLayout both = new LinearLayout(context);
        both.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (wide) {
            both.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            at.leftMargin = dp(8);
            both.addView(b, at);
        } else {
            both.addView(a, Ui.matchWidth(0));
            both.addView(b, Ui.matchWidth(dp(8)));
        }
        return both;
    }

    private TextView heading(String text) {
        final TextView view = Ui.text(context, text, 17, Ui.TEXT);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView line(String text, float sp, int color) {
        final TextView view = Ui.text(context, text, sp, color);
        view.setPadding(0, dp(5), 0, dp(1));
        return view;
    }

    private LinearLayout box() {
        final LinearLayout box = column();
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.setBackground(Ui.box(context, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        return box;
    }

    private LinearLayout column() {
        final LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        final LinearLayout view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private EditText field(String hint, int type, float sp) {
        final EditText field = new EditText(context);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(0x557D8290);
        field.setTextSize(sp);
        field.setInputType(type);
        field.setPadding(dp(12), 0, dp(12), 0);
        field.setBackground(Ui.box(context, Ui.RAISED, Ui.BORDER_STRONG, Ui.RADIUS_CONTROL));
        return field;
    }

    private static void detach(View view) {
        if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
    }

    private static LinearLayout.LayoutParams weight(int leftMargin) {
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        at.leftMargin = leftMargin;
        return at;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return Ui.dp(context, value);
    }
}
