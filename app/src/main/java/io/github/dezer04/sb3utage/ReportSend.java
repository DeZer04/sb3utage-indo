package io.github.dezer04.sb3utage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Sends a report to the server and asks what became of the ones before (the server's side: proposal/server-report). Only what the
 * player has pressed Send for, only to SITE, and nothing in it says who asks: no code, no cookie. A report whose answer got lost
 * can be sent again: its own number makes the server answer as the first time. Pure Java but for org.json, which Android has
 * (tools/report/ReportSendTest.java); off the UI thread.
 */
final class ReportSend {
    static final String SITE = "https://basaraserver.ai.id/api/report";
    /** What the server takes: the zip, a picture, all of it. */
    static final long ZIP = 12L << 20, PICTURE = 3L << 19, ALL = 15L << 20;
    private static final int CONNECT_MS = 15000, READ_MS = 60000, STALL_MS = 45000, ANSWER = 256 << 10;

    enum Result { SENT, TOO_BIG, TOO_MANY, CLOSED, REFUSED, LATER, NO_NETWORK, CANCELLED }

    static final class Answer {
        final Result result;
        /** Of a report that was SENT. */
        final String id, key;
        /** For our log only. */
        final String why;

        Answer(Result result, String id, String key, String why) {
            this.result = result;
            this.id = id;
            this.key = key;
            this.why = why;
        }
        private static Answer no(Result result, String why) { return new Answer(result, null, null, why); }
    }

    private final String site, agent;
    /** Between the two tries. */
    long againMs = 2000;
    long stallMs = STALL_MS;

    ReportSend(String site, String version) {
        this.site = site;
        agent = "SB3Utage/" + version + " (Android)";
    }

    /** `files`: the parts after "meta", by name ("log", "shot1", "shot2"). Tries once more by itself when the connection broke. */
    Answer send(String meta, Map<String, File> files, BooleanSupplier cancelled, Download.Progress progress) {
        for (int i = 0; ; ++i) {
            final Answer answer = once(meta, files, cancelled, progress);
            if (i > 0 || answer.result != Result.LATER && answer.result != Result.NO_NETWORK) return answer;
            for (long waited = 0; waited < againMs; waited += 100) {
                if (cancelled.getAsBoolean()) return Answer.no(Result.CANCELLED, "");
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return Answer.no(Result.CANCELLED, "interrupted");
                }
            }
        }
    }

    private Answer once(String meta, Map<String, File> files, BooleanSupplier cancelled, Download.Progress progress) {
        final String line = "----sb3utage" + java.util.UUID.randomUUID().toString().replace("-", "");
        final Map<byte[], File> parts = new LinkedHashMap<>();
        long total = 0;
        parts.put(("--" + line + "\r\nContent-Disposition: form-data; name=\"meta\"\r\nContent-Type: application/json\r\n\r\n" + meta + "\r\n")
                .getBytes(StandardCharsets.UTF_8), null);
        for (Map.Entry<String, File> f : files.entrySet()) {
            final boolean zip = f.getKey().equals("log");
            parts.put(("--" + line + "\r\nContent-Disposition: form-data; name=\"" + f.getKey() + "\"; filename=\"" + f.getKey() + (zip ? ".zip" : ".jpg")
                    + "\"\r\nContent-Type: " + (zip ? "application/zip" : "image/jpeg") + "\r\n\r\n").getBytes(StandardCharsets.UTF_8), f.getValue());
        }
        final byte[] end = ("--" + line + "--\r\n").getBytes(StandardCharsets.UTF_8);
        for (Map.Entry<byte[], File> p : parts.entrySet()) total += p.getKey().length + (p.getValue() == null ? 0 : p.getValue().length() + 2);
        total += end.length;
        final Guard guard = new Guard(cancelled, stallMs);
        HttpURLConnection c = null;
        boolean connected = false;
        try {
            c = open("", "multipart/form-data; boundary=" + line);
            c.setFixedLengthStreamingMode(total);
            guard.watch(c);
            long done = 0;
            IOException broke = null;
            try (OutputStream out = c.getOutputStream()) {
                connected = true;
                final byte[] buffer = new byte[16 << 10];
                for (Map.Entry<byte[], File> p : parts.entrySet()) {
                    out.write(p.getKey());
                    done += p.getKey().length;
                    if (p.getValue() == null) continue;
                    try (InputStream in = new FileInputStream(p.getValue())) {
                        for (int n; (n = in.read(buffer)) > 0; ) {
                            out.write(buffer, 0, n);
                            done += n;
                            guard.moved();
                            progress.update(done, total);
                        }
                    }
                    out.write('\r');
                    out.write('\n');
                    done += 2;
                }
                out.write(end);
            } catch (IOException e) {
                broke = e;  // the server may have said no before all of it was there: its answer counts
            }
            if (guard.cancelled()) return Answer.no(Result.CANCELLED, "");
            guard.waiting();
            try {
                return answer(c);
            } catch (IOException e) {
                throw broke != null ? broke : e;
            }
        } catch (IOException | RuntimeException e) {
            return guard.cancelled() ? Answer.no(Result.CANCELLED, "") : Answer.no(connected ? Result.LATER : Result.NO_NETWORK, String.valueOf(e));
        } finally {
            guard.end();
            if (c != null) c.disconnect();
        }
    }

    private static Answer answer(HttpURLConnection c) throws IOException {
        final int code = c.getResponseCode();
        final JSONObject o = json(c, code);
        if (code == 200 && o != null && o.optBoolean("ok")) {
            final String id = o.optString("id"), key = o.optString("key");
            if (id.matches("[A-Za-z0-9-]{1,20}") && !key.isEmpty() && key.length() <= 200) return new Answer(Result.SENT, id, key, "");
        }
        final String why = "HTTP " + code + (o == null ? "" : " " + o.optString("error") + " " + o.optString("what"));
        // Without our JSON it is the web server's own page: the portal is starting again.
        if (code == 413) return Answer.no(Result.TOO_BIG, why);
        if (code == 429) return Answer.no(Result.TOO_MANY, why);
        if (code == 503 && o != null && "closed".equals(o.optString("error"))) return Answer.no(Result.CLOSED, why);
        if (code == 400 && o != null) return Answer.no(Result.REFUSED, why);
        return Answer.no(Result.LATER, why);
    }

    /** What the server says of the reports ({id, key} each, the first 20 of them): id -> {state, note}. Those it doesn't have any more are missing. */
    Map<String, String[]> states(List<String[]> reports) throws IOException {
        final Map<String, String[]> out = new LinkedHashMap<>();
        if (reports.isEmpty()) return out;
        final HttpURLConnection c = open("/state", "application/json");
        try {
            final JSONArray list = new JSONArray();
            for (String[] r : reports.subList(0, Math.min(20, reports.size()))) list.put(new JSONObject().put("id", r[0]).put("key", r[1]));
            final byte[] body = new JSONObject().put("reports", list).toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream to = c.getOutputStream()) {
                to.write(body);
            }
            final int code = c.getResponseCode();
            final JSONObject o = json(c, code);
            final JSONArray states = code == 200 && o != null && o.optBoolean("ok") ? o.optJSONArray("reports") : null;
            if (states == null) throw new IOException("HTTP " + code);
            for (int i = 0; i < states.length(); ++i) {
                final JSONObject s = states.optJSONObject(i);
                if (s != null) out.put(s.optString("id"), new String[] {s.optString("state"), s.optString("note")});
            }
            return out;
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            c.disconnect();
        }
    }

    private HttpURLConnection open(String path, String type) throws IOException {
        final HttpURLConnection c = (HttpURLConnection) new URL(site + path).openConnection();
        c.setConnectTimeout(CONNECT_MS);
        c.setReadTimeout(READ_MS);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("User-Agent", agent);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", type);
        return c;
    }

    /** The answer when it is one of ours, else null. */
    private static JSONObject json(HttpURLConnection c, int code) throws IOException {
        final InputStream from = code >= 400 ? c.getErrorStream() : c.getInputStream();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = from == null ? new ByteArrayInputStream(new byte[0]) : from) {
            final byte[] buffer = new byte[4096];
            for (int n; out.size() <= ANSWER && (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        }
        try {
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (JSONException | StackOverflowError e) {
            return null;
        }
    }

    /**
     * Ends a connection that the player gave up, or that has stood still: a write waits on a dead mobile network for a quarter
     * of an hour, and Java has no time limit for it.
     */
    private static final class Guard {
        private final BooleanSupplier cancelled;
        private final long stallMs;
        private final Thread thread;
        private volatile long last = System.nanoTime();
        private volatile boolean over, waiting, gaveUp;

        Guard(BooleanSupplier cancelled, long stallMs) {
            this.cancelled = cancelled;
            this.stallMs = stallMs;
            thread = new Thread(this::run, "report-guard");
            thread.setDaemon(true);
        }

        private HttpURLConnection connection;

        void watch(HttpURLConnection c) {
            connection = c;
            thread.start();
        }
        void moved() { last = System.nanoTime(); }
        /** All is sent: from here on the connection's own time limit counts. */
        void waiting() { waiting = true; }
        boolean cancelled() { return gaveUp || cancelled.getAsBoolean(); }
        void end() { over = true; }

        private void run() {
            while (!over) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
                if (over) return;
                gaveUp = cancelled.getAsBoolean();
                if (gaveUp || !waiting && (System.nanoTime() - last) / 1000000 > stallMs) {
                    connection.disconnect();
                    return;
                }
            }
        }
    }
}
