package android.content;
public class Intent {
    public static final String ACTION_CREATE_DOCUMENT = "", ACTION_OPEN_DOCUMENT = "", CATEGORY_OPENABLE = "", EXTRA_TITLE = "";
    public Intent(String action) {}
    public Intent addCategory(String c) { return this; }
    public Intent setType(String t) { return this; }
    public Intent putExtra(String k, String v) { return this; }
    public Intent putExtra(String k, boolean v) { return this; }
    public android.net.Uri getData() { return null; }
}
