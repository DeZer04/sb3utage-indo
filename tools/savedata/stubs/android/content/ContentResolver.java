package android.content;
public class ContentResolver {
    public java.io.InputStream openInputStream(android.net.Uri u) throws java.io.IOException { return new java.io.FileInputStream(u.file); }
    public java.io.OutputStream openOutputStream(android.net.Uri u) throws java.io.IOException { return new java.io.FileOutputStream(u.file); }
}
