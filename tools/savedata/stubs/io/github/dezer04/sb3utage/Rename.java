package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** File.renameTo as on Android, where it replaces an existing file. Used by tools/savedata/test.sh with a JDK that doesn't. */
final class Rename {
    static boolean to(File from, File to) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Says what this JDK's own File.renameTo does with an existing file. */
    public static void main(String[] args) throws IOException {
        final File a = File.createTempFile("rename", ".a"), b = File.createTempFile("rename", ".b");
        try {
            System.out.println(a.renameTo(b) ? "replaces" : "refuses");
        } finally {
            Files.deleteIfExists(a.toPath());
            Files.deleteIfExists(b.toPath());
        }
    }
}
