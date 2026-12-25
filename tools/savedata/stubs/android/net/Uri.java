package android.net;
public class Uri {
    public final java.io.File file;
    private Uri(java.io.File f) { file = f; }
    public static Uri fromFile(java.io.File f) { return new Uri(f); }
    public String getLastPathSegment() { return file.getName(); }
    @Override public String toString() { return file.getPath(); }
}
