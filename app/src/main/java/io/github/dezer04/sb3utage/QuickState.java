package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

/**
 * The place of the gamepads' Quick Save among the save states: States/quick.sbs and quick.json, beside the player's five slots.
 *
 * <p>The game itself knows the slots 1 to 5 only (runtime/src/hle/savestate.cpp, kSlots). So the quick one goes through slot
 * SLOT: the player's files there step aside (".aside") while the game writes or reads, and are back when it is done. What is
 * going on stands in quick.op, so that a run that ends in the middle (a swipe, an empty battery) is put right by the next
 * one: recover(). Pure Java (tools/gamepad/QuickStateTest.java stops it after every single step).
 */
class QuickState {
    /** Quick Save's own number, where the five slots are 1 to 5. */
    static final int QUICK = 0;
    /** The slot it goes through. */
    static final int SLOT = 5;
    static final int SAVE = 1, LOAD = 2;
    private static final String STATE = ".sbs", INFO = ".json", ASIDE = ".aside";

    private final File dir;
    private int running;  // SAVE or LOAD between begin() and end(), else 0

    QuickState(File dir) { this.dir = dir; }

    /** Where the file of a slot (1 to 5, or QUICK) is right now. */
    File file(int slot, String extension) {
        if (slot == QUICK) return running == LOAD && extension.equals(STATE) ? slot(extension) : quick(extension);
        // Aside after the run too, when it could not be put back yet (free).
        return slot == SLOT && (running != 0 || aside(extension).exists()) ? aside(extension) : new File(dir, "slot" + slot + extension);
    }

    boolean filled() { return file(QUICK, STATE).isFile() && file(QUICK, INFO).isFile(); }

    private File quick(String extension) { return new File(dir, "quick" + extension); }
    private File slot(String extension) { return new File(dir, "slot" + SLOT + extension); }
    private File aside(String extension) { return new File(dir, "slot" + SLOT + extension + ASIDE); }
    private File note() { return new File(dir, "quick.op"); }

    /** Before the game is asked for slot SLOT: makes room there for a SAVE, lays the quick one there for a LOAD. False: nothing was done. */
    boolean begin(int op) {
        if (running != 0 || !recover() || op == LOAD && !filled()) return false;
        try {
            Files.createDirectories(dir.toPath());
            // Which files the slot has: without it nobody could tell the player's from the game's new ones later. Written
            // beside it first, so that a note that is there is whole.
            final File draft = new File(dir, "quick.op.tmp");
            write(draft, (op == LOAD ? "load" : "save") + (slot(STATE).exists() ? " state" : "") + (slot(INFO).exists() ? " info" : "") + " end");
            move(draft, note());
            move(slot(STATE), aside(STATE));
            move(slot(INFO), aside(INFO));
            if (op == LOAD) move(quick(STATE), slot(STATE));  // the game reads this file alone
        } catch (IOException e) {
            recover();
            return false;
        }
        running = op;
        return true;
    }

    /** The game is done, or did not take it. saved: a SAVE has written its files. False: something is not in its place yet. */
    boolean end(boolean saved) {
        if (running == 0) return false;
        final boolean unsaved = running == SAVE && !saved;
        running = 0;
        try {
            // What is there now is the game's half-made one: the player's files are aside.
            if (unsaved) {
                remove(slot(STATE));
                remove(slot(INFO));
            }
        } catch (IOException e) {
            return false;
        }
        return recover();
    }

    /** At the start of a run, before the game can ask for a state: puts right what the last one left. False: not possible now. */
    boolean recover() {
        if (running != 0 || !note().isFile()) return true;
        try {
            final List<String> words = Arrays.asList(new String(Files.readAllBytes(note().toPath()), StandardCharsets.UTF_8).split(" "));
            // The slot's file is not the player's: theirs is aside, or there was none. A note that lost its words (a phone
            // that went off) proves only the first.
            final boolean whole = words.contains("end");
            final boolean newState = aside(STATE).exists() || whole && !words.contains("state");
            final boolean newInfo = aside(INFO).exists() || whole && !words.contains("info");
            if (words.contains("save")) {
                // Cut off between the game's two files: the quick save before this one stays.
                if (newState && slot(STATE).exists() && !(newInfo && slot(INFO).exists())) remove(slot(STATE));
                if (newState) move(slot(STATE), quick(STATE));
                if (newInfo) move(slot(INFO), quick(INFO));
            } else if (newState && !quick(STATE).exists()) {
                move(slot(STATE), quick(STATE));
            }
            move(aside(STATE), slot(STATE));
            move(aside(INFO), slot(INFO));
            remove(note());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Whether the game may save into or load from one of the player's slots. Not SLOT as long as the storage doesn't let their
     * files back: a save there would be taken for the quick one at the next recover(), and a load would read the wrong file.
     */
    boolean free(int slot) { return recover() || slot != SLOT; }

    // The only ways this class touches the disk; the test stops them one by one.

    /** Whole or not at all, over a file that is there; nothing to do without `from`. */
    void move(File from, File to) throws IOException {
        if (!from.exists()) return;
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            if (!to.exists()) throw e;
            Files.delete(to.toPath());  // a storage that renames over nothing, as savestate.cpp WriteFileAtomic allows for
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
    }

    void write(File file, String text) throws IOException {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    void remove(File file) throws IOException {
        Files.deleteIfExists(file.toPath());
    }
}
