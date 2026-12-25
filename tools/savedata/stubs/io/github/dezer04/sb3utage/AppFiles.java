package io.github.dezer04.sb3utage;
import java.io.File;
public class AppFiles {
    public static File data, home, cache;
    static File dataDir(android.content.Context c) { return data; }
    static File homeSub(String name) { return home == null ? null : new File(home, name); }
}
