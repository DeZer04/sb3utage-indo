package io.github.dezer04.sb3utage;
class LogShare {
    static String lastError;
    static Sheet errorSheet(android.app.Activity a, String title, String about, String what, Throwable why) { lastError = title + ": " + about; return new Sheet(a, title, about); }
}
