package android.content;
public class Context {
    public ContentResolver getContentResolver() { return new ContentResolver(); }
    public java.io.File getCacheDir() { return io.github.dezer04.sb3utage.AppFiles.cache; }
}
