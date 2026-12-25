package io.github.dezer04.sb3utage;
class Sheet {
    static String last;
    private final String title;
    Sheet(android.app.Activity a, String title, String about) { this.title = title; }
    Sheet action(String t, Runnable r, boolean a, boolean b, Object o) { return this; }
    void show() { synchronized (Sheet.class) { last = title; Sheet.class.notifyAll(); } }
}
