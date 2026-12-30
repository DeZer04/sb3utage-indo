package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Collections;

/**
 * Check Game Files on real files, with the app's own disc reader built for the PC (disc_check.sh):
 * DiscCheck file_sums.bin IMAGE-or-FOLDER [id@version PATCH-FOLDER]. Prints the line the app writes into its log.
 */
public final class DiscCheck {
    static native int open(String path);

    public static void main(String[] args) throws Exception {
        final FileSums sums = FileSums.read(new FileInputStream(args[0]));
        final long start = System.nanoTime();
        final FileCheck check = new FileCheck(sums, size -> true, (done, total) -> { });
        final String[] tag = args.length > 3 ? args[2].split("@") : null;
        final FileCheck.PatchAt patch = tag == null ? null : new FileCheck.PatchAt(new File(args[3]), tag[0], tag[1], args[2]);
        final FileCheck.Report report;
        if (new File(args[1]).isDirectory()) {
            report = check.run(new FileCheck.Folder(new File(args[1]), "unpacked"), null, patch, Collections.emptyList());
        } else {
            System.loadLibrary("basara_disc");
            final int fd = open(args[1]);
            if (fd < 0) throw new IOException("can't open " + args[1]);
            long disc = 0;
            String failure = null;
            try {
                disc = DiscImport.openGame(fd);
            } catch (IOException e) {
                failure = e.getMessage();
            }
            final long game = disc;
            report = check.run(failure != null ? null : new FileCheck.Image() {
                @Override public byte[] read(String path) throws IOException { return DiscImport.readFile(game, path); }
                @Override public String kind() { return "image"; }
                @Override public boolean alive() {
                    try {
                        return DiscImport.readHeader(fd).length == 8;
                    } catch (IOException e) {
                        return false;
                    }
                }
            }, failure, patch, Collections.emptyList());
        }
        System.out.println((report.allGood() ? "GOOD    " : report.damaged() ? "DAMAGED " : "OTHER   ") + new File(args[1]).getName() + ": " + report.logLine());
    }
}
