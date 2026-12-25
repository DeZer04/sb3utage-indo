package android.app;
public class Activity extends android.content.Context {
    public static final int RESULT_OK = -1;
    public void startActivityForResult(android.content.Intent i, int request) {}
    public void runOnUiThread(Runnable r) { r.run(); }
}
