package io.github.dezer04.sb3utage;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The player's reports on this phone (files/reports): the one being written, those that are not sent yet with their zip and
 * pictures, and the sent ones' numbers. One folder a report with its report.json, so that the launcher and the game, two
 * processes, never write over each other. Pure Java but for org.json (tools/report/ReportsTest.java).
 */
final class Reports {
    /** The kinds, as the server knows them (ReportSheet has their names). */
    static final String[] KINDS = {"closed", "picture", "slow", "sound", "coop", "character", "save", "other"};
    static final int TEXT_LEAST = 10, TEXT_MOST = 1000, CONTACT_MOST = 80, PICTURES = 2;
    /** So many sent ones stay in the list. */
    static final int KEPT = 20;
    private static final String DRAFT = "draft", NOTE = "report.json";

    static final class Report {
        final File dir;
        String kind = "", text = "", contact = "", error;
        /** Its own number, made once: the server knows by it that it has this one already. */
        String report = "";
        /** The server's, once it is sent. */
        String id = "", key = "", state = "", note = "";
        long time;

        Report(File dir) { this.dir = dir; }

        boolean sent() { return !id.isEmpty(); }
        File zip() { return new File(dir, "log.zip"); }
        File picture(int i) { return new File(dir, "shot" + (i + 1) + ".jpg"); }

        /** The parts after "meta", in the server's order. */
        Map<String, File> files() {
            final Map<String, File> files = new LinkedHashMap<>();
            if (zip().isFile()) files.put("log", zip());
            for (int i = 0; i < PICTURES; ++i) if (picture(i).isFile()) files.put("shot" + (i + 1), picture(i));
            return files;
        }

        int pictures() {
            int n = 0;
            for (int i = 0; i < PICTURES; ++i) if (picture(i).isFile()) ++n;
            return n;
        }

        /** Takes a picture out; the second one takes the place of the first. */
        void removePicture(int i) {
            //noinspection ResultOfMethodCallIgnored
            picture(i).delete();
            if (i == 0 && picture(1).isFile()) {
                //noinspection ResultOfMethodCallIgnored
                picture(1).renameTo(picture(0));
            }
        }
    }

    private final File root;

    Reports(File root) { this.root = root; }

    /** Only for reports, made with the first one: the server counts by it and it says nothing of the phone. */
    synchronized String install() throws IOException {
        final File file = new File(root, "install.txt");
        if (file.isFile()) {
            final String id = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
            if (id.length() == 36) return id;
        }
        final String id = UUID.randomUUID().toString();
        write(file, id);
        return id;
    }

    /** The one being written: what was typed is there again after a look at another app. */
    Report draft() {
        final Report r = read(new File(root, DRAFT));
        return r != null ? r : new Report(new File(root, DRAFT));
    }

    /** Send was pressed: the draft becomes a report of its own, which stays until it is sent or thrown away. */
    Report finish(Report draft, long now) throws IOException {
        draft.report = UUID.randomUUID().toString();
        draft.time = now;
        save(draft);
        final File dir = new File(root, draft.report);
        Files.move(draft.dir.toPath(), dir.toPath(), StandardCopyOption.ATOMIC_MOVE);
        final Report r = read(dir);
        if (r == null) throw new IOException("the report can't be read back");
        return r;
    }

    void save(Report r) throws IOException {
        final JSONObject o = new JSONObject();
        try {
            o.put("kind", r.kind).put("text", r.text).put("contact", r.contact).put("report", r.report).put("time", r.time)
                    .put("id", r.id).put("key", r.key).put("state", r.state).put("note", r.note);
            if (r.error != null) o.put("error", r.error);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        write(new File(r.dir, NOTE), o.toString());
    }

    /** It is on the server: its zip and pictures go, its number stays; of the sent ones the newest KEPT. */
    void sent(Report r, String id, String key) throws IOException {
        r.id = id;
        r.key = key;
        r.state = "new";
        save(r);
        for (File f : r.files().values()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        int n = 0;
        for (Report old : all()) if (old.sent() && ++n > KEPT) delete(old);
    }

    /** All but the draft, the newest first. */
    List<Report> all() {
        final List<Report> out = new ArrayList<>();
        final File[] dirs = root.listFiles(File::isDirectory);
        if (dirs != null) {
            for (File dir : dirs) {
                final Report r = dir.getName().equals(DRAFT) ? null : read(dir);
                if (r != null) out.add(r);
            }
        }
        out.sort((a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    int waiting() {
        int n = 0;
        for (Report r : all()) if (!r.sent()) ++n;
        return n;
    }

    void delete(Report r) {
        final File[] files = r.dir.listFiles();
        if (files != null) {
            for (File f : files) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        r.dir.delete();
    }

    private static Report read(File dir) {
        final File file = new File(dir, NOTE);
        if (!file.isFile()) return null;
        try {
            final JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            final Report r = new Report(dir);
            r.kind = o.optString("kind");
            r.text = o.optString("text");
            r.contact = o.optString("contact");
            r.report = o.optString("report");
            r.time = o.optLong("time");
            r.id = o.optString("id");
            r.key = o.optString("key");
            r.state = o.optString("state");
            r.note = o.optString("note");
            r.error = o.has("error") ? o.optString("error") : null;
            return r;
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    private static void write(File file, String text) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        final File temp = new File(file.getPath() + "." + UUID.randomUUID() + ".tmp");
        Files.write(temp.toPath(), text.getBytes(StandardCharsets.UTF_8));
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    // --- what goes to the server ------------------------------------------------------------------------

    /** As the server counts: characters, not halves of an emoji. */
    static int length(String text) { return text.codePointCount(0, text.length()); }

    static String cut(String text, int most) {
        return length(text) <= most ? text : text.substring(0, text.offsetByCodePoints(0, most));
    }

    /** The first part. `phone`: app, code, device, android, gpu, language. */
    String meta(Report r, Map<String, Object> phone) throws IOException {
        try {
            final JSONObject o = new JSONObject().put("report", r.report).put("install", install()).put("kind", r.kind)
                    .put("text", cut(r.text.trim(), TEXT_MOST)).put("contact", cut(r.contact.trim(), CONTACT_MOST));
            for (Map.Entry<String, Object> e : phone.entrySet()) {
                o.put(e.getKey(), e.getValue() instanceof String ? cut((String) e.getValue(), CONTACT_MOST) : e.getValue());
            }
            return o.toString();
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }
}
