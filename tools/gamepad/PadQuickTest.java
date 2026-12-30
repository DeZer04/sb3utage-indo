package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Quick Save and Quick Load on a gamepad (PadQuick): what the game gets, what is kept, when it saves and loads. Run by gamepad_test.sh. */
public final class PadQuickTest {
    private static int all, bad;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    private static final String SELECT = "back", R1 = "rightshoulder", L1 = "leftshoulder";
    private static final String DEFAULT = "a=b,b=a,x=y,y=x,l=leftshoulder,r=rightshoulder,zl=lefttrigger,zr=righttrigger,"
            + "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";

    private static Map<String, String> map(String text) {
        final Map<String, String> map = new HashMap<>();
        for (String entry : text.split(",")) map.put(entry.split("=")[0], entry.split("=")[1]);
        return map;
    }

    /** A game with its clock: `log` has what the game got (+button, -button) and what was done, in order. */
    private static final class Game implements PadQuick.Host {
        final List<String> log = new ArrayList<>();
        final PadQuick quick = new PadQuick(this);
        String refused;  // why no load can start
        long now, due = -1;

        Game() { this(PadQuick.COMBINATION, PadQuick.COMBINATION, DEFAULT); }
        Game(String save, String load, String map) { quick.set(save, load, map(map)); }

        @Override public void save() { log.add("SAVE"); }
        @Override public boolean canLoad() {
            if (refused != null) log.add(refused);
            return refused == null;
        }
        @Override public void startHold() { log.add("hold"); due = now + PadQuick.HOLD_MS; }
        @Override public void stopHold() { log.add("stop"); due = -1; }
        @Override public void load() { log.add("LOAD"); }
        @Override public void select(Object press) { log.add("+" + press); log.add("-" + press); }
        @Override public void combined(int device) { log.add("no menu"); }

        Game wait(int ms) {
            now += ms;
            if (due >= 0 && now >= due) {
                due = -1;
                quick.timeUp();
            }
            return this;
        }
        private Game key(int pad, String button, String place, boolean down, boolean repeat) {
            if (!quick.key(pad, button, place, down, repeat, false, button)) log.add((down ? repeat ? "~" : "+" : "-") + button);
            return this;
        }
        Game down(int pad, String b) { return key(pad, b, b, true, false); }
        Game up(int pad, String b) { return key(pad, b, b, false, false); }
        Game down(String b) { return down(1, b); }
        Game up(String b) { return up(1, b); }
        Game again(String b) { return key(1, b, b, true, true); }
        String got() {
            final String text = String.join(" ", log);
            log.clear();
            return text;
        }
    }

    public static void main(String[] args) {
        // SELECT alone.
        Game g = new Game();
        is("", g.down(SELECT).got(), "SELECT down: the game hears nothing yet");
        is("+back -back", g.up(SELECT).got(), "let go alone: one press, the taunt");
        is("+back -back", g.down(SELECT).again(SELECT).again(SELECT).wait(3000).up(SELECT).got(), "held for long: still one press, at the end");
        g.down(SELECT);
        g.quick.reset();
        is("-back", g.up(SELECT).got(), "the menu opened while it was held: no taunt afterwards");
        g.quick.key(1, SELECT, SELECT, true, false, false, SELECT);
        g.quick.key(1, SELECT, SELECT, false, false, true, SELECT);
        is("", g.got(), "Android takes the press back: no taunt");

        // Save, in every order of letting go.
        is("no menu SAVE", g.down(SELECT).down(R1).got(), "SELECT + R1: saves at once");
        is("", g.up(R1).up(SELECT).got(), "R1 let go first: the game got nothing at all");
        is("no menu SAVE", g.down(SELECT).down(R1).up(SELECT).up(R1).got(), "SELECT let go first: likewise");
        is("no menu SAVE", g.down(SELECT).down(R1).again(R1).again(SELECT).wait(5000).again(R1).up(R1).up(SELECT).got(), "both held for long: one save");
        is("+rightshoulder -rightshoulder", g.down(R1).up(R1).got(), "R1 alone afterwards is the game's: nothing hangs");
        is("+back -back", g.down(SELECT).up(SELECT).got(), "... and so is SELECT");
        is("+rightshoulder -rightshoulder +back -back", g.down(R1).down(SELECT).up(R1).up(SELECT).got(), "R1 before SELECT is no combination");
        is("+rightshoulder +back -back -rightshoulder", g.down(R1).down(SELECT).up(SELECT).up(R1).got(), "... in either order");
        is("+rightshoulder -rightshoulder no menu SAVE", g.down(R1).down(SELECT).up(R1).down(R1).up(R1).up(SELECT).got(), "... but the next R1 with SELECT held is one");
        is("no menu SAVE no menu SAVE", g.down(SELECT).down(R1).up(R1).down(R1).up(R1).up(SELECT).got(), "R1 twice: asked twice (the game refuses while one runs)");
        is("+a -a +back -back", g.down(SELECT).down("a").up("a").up(SELECT).got(), "another button with SELECT is the game's");

        // Load.
        is("no menu hold", g.down(SELECT).down(L1).wait(499).got(), "SELECT + L1: nothing before half a second");
        is("LOAD", g.wait(1).got(), "then it loads");
        is("", g.wait(5000).again(L1).up(L1).up(SELECT).wait(1000).got(), "still held, then let go: once, and nothing for the game");
        is("no menu hold stop", g.down(SELECT).down(L1).wait(300).up(L1).wait(1000).up(SELECT).got(), "L1 let go too early: no load, no taunt");
        is("no menu hold stop", g.down(SELECT).down(L1).wait(300).up(SELECT).wait(1000).up(L1).got(), "SELECT let go too early: likewise");
        is("no menu hold no menu", g.down(SELECT).down(L1).wait(100).down(R1).got(), "R1 while a load is held: no save over what it loads");
        is("LOAD", g.wait(400).up(L1).up(R1).up(SELECT).got(), "... and the load goes on");
        is("+leftshoulder -leftshoulder", g.down(L1).up(L1).got(), "L1 alone afterwards is the game's: guard doesn't hang");
        g.refused = "no quick save yet";
        is("no menu no quick save yet", g.down(SELECT).down(L1).wait(1000).up(L1).up(SELECT).got(), "refused (nothing saved yet, a room, one runs): said at once, no load later");
        g.refused = null;

        // Away in the middle.
        g.down(SELECT).down(L1);
        g.quick.reset();
        is("no menu hold stop", g.wait(1000).got(), "another window comes while it is held: no load");
        is("-leftshoulder -back", g.up(L1).up(SELECT).got(), "the releases that come after it are harmless");
        g.down(SELECT).down(L1);
        g.quick.removed(1);
        is("no menu hold stop", g.wait(1000).got(), "the pad goes off while it is held: no load");
        is("+leftshoulder -leftshoulder", g.down(L1).up(L1).got(), "it is back: L1 is guard");
        g.down(SELECT).down(R1);
        g.got();
        is("no menu SAVE", g.down(SELECT).down(R1).up(R1).up(SELECT).got(), "releases that never came don't matter for the next presses");

        // Two pads.
        is("+rightshoulder +back -back -rightshoulder", g.down(1, SELECT).down(2, R1).up(1, SELECT).up(2, R1).got(), "SELECT of one pad and R1 of another: no combination");
        is("no menu hold", g.down(2, SELECT).down(2, L1).wait(100).got(), "the second pad may load");
        is("+back -back +leftshoulder -leftshoulder", g.down(1, SELECT).up(1, SELECT).down(1, L1).up(1, L1).got(), "the first one's buttons don't end that");
        g.quick.removed(1);
        is("LOAD", g.wait(400).up(2, L1).up(2, SELECT).got(), "... nor when it goes off");

        // Off, and buttons of their own.
        g = new Game(PadQuick.OFF, PadQuick.OFF, DEFAULT);
        is("+back +rightshoulder -rightshoulder -back", g.down(SELECT).down(R1).up(R1).up(SELECT).got(), "both off: everything is the game's, SELECT at once");
        g = new Game(PadQuick.COMBINATION, PadQuick.OFF, DEFAULT);
        is("+leftshoulder -leftshoulder +back -back", g.down(SELECT).down(L1).wait(900).up(L1).up(SELECT).got(), "only the load off: SELECT + L1 is nothing");
        g = new Game("rightstick", "leftstick", DEFAULT);
        is("SAVE", g.down("rightstick").again("rightstick").up("rightstick").got(), "R3 alone saves, and is not the lock or zoom button");
        is("hold stop", g.down("leftstick").wait(200).up("leftstick").wait(900).got(), "L3 for the load: a tap is no load");
        is("hold LOAD", g.down("leftstick").wait(500).up("leftstick").got(), "... held it is");
        is("+back +rightshoulder", g.down(SELECT).down(R1).got(), "SELECT has no combination then: the game's at once");
        g = new Game("rightstick", PadQuick.COMBINATION, DEFAULT);
        is("SAVE +back -back", g.down(SELECT).down("rightstick").up("rightstick").up(SELECT).got(), "one with a button, one with SELECT: SELECT's own press is what the game gets");
        is("no menu hold LOAD", g.down(SELECT).down(L1).wait(500).up(SELECT).up(L1).got(), "... and SELECT + L1 loads");

        // Triggers and the D-pad's hat.
        g = new Game("righttrigger", "dpup", DEFAULT.replace("zr=righttrigger,", "").replace("up=dpup,", ""));
        g.quick.axis(1, "righttrigger", 0.3f);
        g.quick.axis(1, "righttrigger", 0.7f);
        g.quick.axis(1, "righttrigger", 1f);
        g.quick.axis(1, "righttrigger", 0.5f);
        g.quick.axis(1, "righttrigger", 0.65f);
        is("SAVE", g.got(), "a trigger pulled: one save, also when it trembles");
        g.quick.axis(1, "righttrigger", 0f);
        g.quick.axis(1, "righttrigger", 1f);
        is("SAVE", g.got(), "pulled again: another");
        g.quick.axis(1, "righttrigger", 0f);
        g.down("righttrigger");
        g.quick.axis(1, "righttrigger", 1f);
        g.up("righttrigger");
        g.quick.axis(1, "righttrigger", 0f);
        is("SAVE", g.got(), "a pad that sends the trigger as a button and as an axis: one save");
        g.quick.axis(1, "righttrigger", 1f);
        g.down("righttrigger");
        g.quick.axis(1, "righttrigger", 0f);
        g.up("righttrigger");
        is("SAVE", g.got(), "... in either order");
        g.quick.axis(1, "dpup", 1f);
        g.wait(500);
        g.quick.axis(1, "dpup", 0f);
        g.quick.axis(1, "dpup", 1f);
        g.wait(100);
        g.quick.axis(1, "dpup", 0f);
        is("hold LOAD hold stop", g.wait(900).got(), "the D-pad's arrow for the load: held yes, tapped no");
        is(false, g.quick.wants("lefttrigger"), "the other axes are nothing to it");

        // Pads with numbers, and SELECT somewhere else.
        g = new Game();
        g.key(1, "joy28", SELECT, true, false).key(1, "joy27", R1, true, false).key(1, "joy27", R1, false, false).key(1, "joy28", SELECT, false, false);
        is("no menu SAVE", g.got(), "a pad with numbered buttons: 9 and 8 are SELECT and R1");
        g.key(1, "joy28", SELECT, true, false).key(1, "joy28", SELECT, false, false);
        is("+joy28 -joy28", g.got(), "... and 9 alone is SELECT, by its own name");
        final String attack = DEFAULT.replace("y=x", "y=back").replace("minus=back,", "");
        g = new Game(PadQuick.COMBINATION, PadQuick.COMBINATION, attack);
        is("+back +rightshoulder -rightshoulder -back", g.down(SELECT).down(R1).up(R1).up(SELECT).got(), "Select plays ATTACK: held in a fight, so no combination");
        is(false, PadQuick.canCombine(map(attack)), "... and Gamepad Buttons says so");
        final String moved = DEFAULT.replace("minus=back", "minus=leftstick");
        g = new Game(PadQuick.COMBINATION, PadQuick.COMBINATION, moved);
        is("no menu SAVE +leftstick -leftstick", g.down("leftstick").down(R1).up(R1).up("leftstick").down("leftstick").up("leftstick").got(), "a pad without Select, SELECT put on L3: L3 + R1 saves, L3 alone taunts");
        is(true, PadQuick.canCombine(map(moved)), "... Gamepad Buttons shows the combination");
        g = new Game(PadQuick.COMBINATION, PadQuick.COMBINATION, attack + ",minus=leftstick");
        is("no menu SAVE +back", g.down("leftstick").down(R1).up(R1).up("leftstick").down(SELECT).got(), "Select plays ATTACK and L3 plays SELECT: L3 is the one");
        final String trigger = DEFAULT.replace("minus=back", "minus=lefttrigger").replace("zl=lefttrigger,", "");
        g = new Game(PadQuick.COMBINATION, PadQuick.COMBINATION, trigger);
        is("+lefttrigger +rightshoulder", g.down("lefttrigger").down(R1).got(), "SELECT put on a trigger, which the game reads itself: no combination with that");
        is(true, PadQuick.canCombine(map(trigger)), "... with the pad's own Select there is one");
        is("no menu SAVE", new Game(PadQuick.COMBINATION, PadQuick.OFF, "none=none").down(SELECT).down(R1).got(), "no button of the pad plays anything: the combination works");
        g = new Game();
        is(false, g.quick.key(1, null, null, true, false, false, "?"), "a key without a name: the game's");

        // Settings changed while playing.
        g = new Game();
        g.down(SELECT).down(L1);
        g.quick.set(PadQuick.COMBINATION, PadQuick.COMBINATION, map(DEFAULT));
        is("no menu hold LOAD", g.wait(500).got(), "the same settings read again: a load being held goes on");
        g.up(L1).up(SELECT).down(SELECT).down(L1);
        g.quick.set(PadQuick.OFF, PadQuick.OFF, map(DEFAULT));
        is("no menu hold stop", g.wait(900).got(), "switched off: it ends");

        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
