package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;

/**
 * Quick Save's files beside the player's five slots (QuickState), with a stand-in for the game that reads and writes slot 5. Every
 * run is also cut off before each single step, as when the app is swiped away, and the next start cut off likewise; and every
 * step refused by the disk. Run by gamepad_test.sh, in the folder java.io.tmpdir names.
 */
public final class QuickStateTest {
    private static int all, bad;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        if (!good || !what.startsWith("(")) System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    private static final class Killed extends Error {}

    private static final File DIR = new File(System.getProperty("java.io.tmpdir"), "states");

    /** The class with a disk that ends the app (or refuses, once) before step `stop`. */
    private static final class Disk extends QuickState {
        int left;
        final boolean refuses;

        Disk(int stop, boolean refuses) {
            super(DIR);
            left = stop;
            this.refuses = refuses;
        }
        void step() throws IOException {
            if (left-- != 0) return;
            if (refuses) throw new IOException("no");
            throw new Killed();
        }
        @Override void move(File from, File to) throws IOException { if (from.exists()) step(); super.move(from, to); }
        @Override void write(File file, String text) throws IOException { step(); super.write(file, text); }
        @Override void remove(File file) throws IOException { if (file.exists()) step(); super.remove(file); }
        /** The game's part (savestate.cpp): the state, then its .json. */
        void game(String text) throws IOException {
            step();
            put("slot5.sbs", text + ".sbs");
            step();
            put("slot5.json", text + ".json");
        }
    }

    /** A disk that refuses everything from step `from` on, until it is `well` again. */
    private static final class Ill extends QuickState {
        int from;
        boolean well;

        Ill(int from) {
            super(DIR);
            this.from = from;
        }
        void step() throws IOException { if (!well && from-- <= 0) throw new IOException("no"); }
        @Override void move(File a, File b) throws IOException { if (a.exists()) step(); super.move(a, b); }
        @Override void write(File file, String text) throws IOException { step(); super.write(file, text); }
        @Override void remove(File file) throws IOException { if (file.exists()) step(); super.remove(file); }
    }

    private static String text(File file) throws IOException {
        return file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "nothing";
    }

    private static void put(String name, String text) throws IOException {
        Files.write(new File(DIR, name).toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> files() throws IOException {
        final Map<String, String> files = new TreeMap<>();
        for (File file : DIR.listFiles()) {
            if (file.getName().endsWith(".tmp")) continue;  // a draft: the next save writes over it
            files.put(file.getName(), new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        }
        return files;
    }

    /** slot5: 0 empty, 1 filled, 2 its state without a .json. quick: filled or not. Slot 1 is always there. */
    private static void start(int slot5, boolean quick) throws IOException {
        DIR.mkdirs();
        for (File file : DIR.listFiles()) file.delete();
        put("slot1.sbs", "one");
        put("slot1.json", "one");
        if (slot5 > 0) put("slot5.sbs", "five.sbs");
        if (slot5 == 1) put("slot5.json", "five.json");
        if (quick) {
            put("quick.sbs", "old.sbs");
            put("quick.json", "old.json");
        }
    }

    private static final int SAVED = 0, NOT_SAVED = 1, LOADED = 2;

    /** One Quick Save or Quick Load from the button to the game's answer; false when it was refused before. */
    private static boolean run(Disk disk, int what) throws IOException {
        if (!disk.begin(what == LOADED ? QuickState.LOAD : QuickState.SAVE)) return false;
        if (what == SAVED) disk.game("new");
        if (what == LOADED) {
            final File read = new File(DIR, "slot5.sbs");
            is("old.sbs", new String(Files.readAllBytes(read.toPath()), StandardCharsets.UTF_8), "(the game reads the quick one");
        }
        return disk.end(what == SAVED);
    }

    public static void main(String[] args) throws IOException {
        // What the menu shows, step by step.
        start(1, false);
        QuickState q = new QuickState(DIR);
        is(false, q.filled(), "nothing saved yet");
        is(false, q.begin(QuickState.LOAD), "... so nothing to load");
        is(true, q.begin(QuickState.SAVE), "a save begins");
        is(false, new File(DIR, "slot5.sbs").exists(), "slot 5 is free for the game");
        is("five.sbs", new String(Files.readAllBytes(q.file(5, ".sbs").toPath()), StandardCharsets.UTF_8), "the list still finds the player's slot 5");
        is(false, q.begin(QuickState.SAVE) || q.begin(QuickState.LOAD), "a second one is refused while it runs");
        put("slot5.sbs", "new.sbs");
        put("slot5.json", "new.json");
        is(false, q.filled(), "half done it isn't shown yet");
        is(true, new QuickState(DIR).file(5, ".sbs").exists(), "(another look");
        is(true, q.end(true) && q.filled(), "done: there it is");
        is("{quick.json=new.json, quick.sbs=new.sbs, slot1.json=one, slot1.sbs=one, slot5.json=five.json, slot5.sbs=five.sbs}", files(), "and the five slots are as before");
        is(true, q.begin(QuickState.LOAD) && q.filled(), "a load begins, the list still shows it");
        is("new.sbs", new String(Files.readAllBytes(q.file(QuickState.QUICK, ".sbs").toPath()), StandardCharsets.UTF_8), "... with its own file");
        is(true, q.end(false), "loaded, or refused by the game");
        is("{quick.json=new.json, quick.sbs=new.sbs, slot1.json=one, slot1.sbs=one, slot5.json=five.json, slot5.sbs=five.sbs}", files(), "everything in its place");
        is(false, q.end(true), "an answer nobody waits for: nothing happens");

        // Every step cut off or refused.
        int cuts = 0;
        for (int slot5 = 0; slot5 < 3; ++slot5) {
            for (boolean quick : new boolean[] {false, true}) {
                for (int what = SAVED; what <= LOADED; ++what) {
                    if (what == LOADED && !quick) continue;
                    start(slot5, quick);
                    final Map<String, String> before = files(), after = new TreeMap<>(before);
                    if (what == SAVED) {
                        after.put("quick.sbs", "new.sbs");
                        after.put("quick.json", "new.json");
                    }
                    final String name = "(slot 5 " + slot5 + ", quick " + quick + ", what " + what;
                    is(true, run(new Disk(-1, false), what), name);
                    is(after, files(), name + " whole");
                    for (boolean refuses : new boolean[] {false, true}) {
                        for (int stop = 0; ; ++stop) {
                            boolean cut = false;
                            for (int second = 0; ; ++second) {
                                start(slot5, quick);
                                final Disk disk = new Disk(stop, refuses);
                                try {
                                    run(disk, what);
                                } catch (Killed e) {
                                    cut = true;
                                } catch (IOException e) {
                                    disk.end(false);  // the game could not write: it says "fail"
                                }
                                cut |= disk.left < 0;
                                // The next start, itself cut off once.
                                final Disk next = new Disk(second, refuses);
                                boolean again = false;
                                try {
                                    next.recover();
                                } catch (Killed e) {
                                    again = true;
                                }
                                again |= next.left < 0;
                                is(true, new QuickState(DIR).recover(), name + " put right");
                                final Map<String, String> now = files();
                                if (!now.equals(after)) is(before, now, name + ", stopped at " + stop + " and " + second + (refuses ? " by the disk" : ""));
                                else is(after, now, name);
                                ++cuts;
                                if (!again) break;
                            }
                            if (!cut) break;
                        }
                    }
                }
            }
        }
        is(true, cuts > 100, cuts + " runs stopped somewhere: slot 5 is always the player's, the quick save the old or the new one, whole");

        // The storage doesn't let slot 5 back, and the player saves from the menu.
        start(1, false);
        Ill ill = new Ill(5);  // the note, its name, two files aside, the new state in its place: then nothing more
        ill.begin(QuickState.SAVE);
        put("slot5.sbs", "new.sbs");
        put("slot5.json", "new.json");
        is(false, ill.end(true), "the storage refuses in the middle of putting away");
        is("false true true true true", ill.free(5) + " " + ill.free(1) + " " + ill.free(2) + " " + ill.free(3) + " " + ill.free(4), "slot 5 is refused, the other four are not");
        is("five.sbs five.json", text(ill.file(5, ".sbs")) + " " + text(ill.file(5, ".json")), "the list still shows the player's slot 5");
        is(false, ill.begin(QuickState.SAVE) || ill.begin(QuickState.LOAD), "no quick save or load either");
        ill.well = true;
        is(true, ill.free(5), "the storage is well again: slot 5 may be used");
        is("five.sbs five.json new.sbs new.json", text(ill.file(5, ".sbs")) + " " + text(ill.file(5, ".json")) + " " + text(ill.file(0, ".sbs")) + " " + text(ill.file(0, ".json")), "... with the player's save in it, and the quick one in its place");
        int menu = 0, refused = 0;
        for (int slot5 = 0; slot5 < 3; ++slot5) {
            for (boolean quick : new boolean[] {false, true}) {
                for (int what = SAVED; what <= LOADED; ++what) {
                    if (what == LOADED && !quick) continue;
                    for (int from = 0; from < 14; ++from) {
                        for (boolean before : new boolean[] {false, true}) {  // well again before the menu's save, or only afterwards
                            start(slot5, quick);
                            ill = new Ill(from);
                            if (ill.begin(what == LOADED ? QuickState.LOAD : QuickState.SAVE)) {
                                if (what == SAVED) {
                                    put("slot5.sbs", "new.sbs");
                                    put("slot5.json", "new.json");
                                }
                                ill.end(what == SAVED);
                            }
                            ill.well = before;
                            String state = slot5 > 0 ? "five.sbs" : "nothing", info = slot5 == 1 ? "five.json" : "nothing";
                            if (ill.free(5)) {
                                put("slot5.sbs", state = "menu.sbs");
                                put("slot5.json", info = "menu.json");
                                ++menu;
                            } else {
                                ++refused;
                            }
                            is(true, new QuickState(DIR).recover(), "(the next start");
                            is(state + " " + info, text(new File(DIR, "slot5.sbs")) + " " + text(new File(DIR, "slot5.json")), "(slot 5 " + slot5 + ", quick " + quick + ", what " + what + ", ill from " + from + ", well " + before);
                            is(false, "menu.sbs".equals(text(new File(DIR, "quick.sbs"))) || "five.sbs".equals(text(new File(DIR, "quick.sbs"))), "(never the player's as the quick one");
                        }
                    }
                }
            }
        }
        is(true, menu > 50 && refused > 50, "the storage ill from any step on: " + menu + " saves from the menu into slot 5 all stay there, " + refused + " refused");

        // A note without its words (the phone went off).
        start(1, true);
        q = new QuickState(DIR);
        q.begin(QuickState.LOAD);
        put("quick.op", "");
        is(true, new QuickState(DIR).recover(), "a note that lost its words in the middle of a load");
        is("{quick.json=old.json, quick.sbs=old.sbs, slot1.json=one, slot1.sbs=one, slot5.json=five.json, slot5.sbs=five.sbs}", files(), "... both saves are back");
        start(1, false);
        put("quick.op", "");
        new QuickState(DIR).recover();
        is("{slot1.json=one, slot1.sbs=one, slot5.json=five.json, slot5.sbs=five.sbs}", files(), "... and with nothing moved yet the player's slot 5 stays theirs");

        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
