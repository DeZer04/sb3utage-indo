package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Download against a server that breaks off, stalls, refuses and forgets what a Range is. tools/download/download_test.sh */
final class DownloadTest {
    private static int bad, all;
    private static final byte[] FILE = new byte[3_000_000];

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    /** What the server does with its next request: each step serves one connection; after the last one it sends all of it. */
    private static final class Step {
        int code;              // answer this instead of the file, 0: the file
        int bytes = -1;        // so many bytes of the body, then the connection is gone; -1: all
        boolean reset;         // gone with a reset, as a phone sees "connection abort", not with an orderly end
        boolean noRange;       // answer 200 with the file from its start, whatever is asked
        boolean wrongRange;    // a 206 that begins somewhere else
        boolean stall;         // no more bytes, but the connection stays
        boolean noLength;      // no Content-Length
        static Step cut(int bytes) { final Step s = new Step(); s.bytes = bytes; return s; }
        static Step reset(int bytes) { final Step s = cut(bytes); s.reset = true; return s; }
        static Step answer(int code) { final Step s = new Step(); s.code = code; return s; }
    }

    private static ServerSocket server;
    private static final List<Step> steps = new ArrayList<>();
    private static final List<String> asked = new ArrayList<>();  // the Range of each request, "-" without one

    private static void serve() {
        while (true) {
            try (Socket s = server.accept()) {
                final StringBuilder head = new StringBuilder();
                final InputStream in = s.getInputStream();
                for (int c; !head.toString().endsWith("\r\n\r\n") && (c = in.read()) >= 0; ) head.append((char) c);
                String range = "-";
                for (String line : head.toString().split("\r\n")) if (line.toLowerCase(Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
                final Step step;
                synchronized (steps) {
                    asked.add(range);
                    step = steps.isEmpty() ? new Step() : steps.remove(0);
                }
                final OutputStream out = s.getOutputStream();
                if (step.code != 0) {
                    out.write(("HTTP/1.1 " + step.code + " x\r\nContent-Length: 2\r\nConnection: close\r\n\r\nno").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    continue;
                }
                int from = range.equals("-") || step.noRange ? 0 : Integer.parseInt(range.replaceAll("bytes=(\\d+)-", "$1"));
                if (from >= FILE.length && from > 0) {
                    out.write("HTTP/1.1 416 x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    continue;
                }
                if (step.wrongRange) from = 5;
                final int left = FILE.length - from;
                out.write(("HTTP/1.1 " + (from > 0 ? "206 x\r\nContent-Range: bytes " + from + "-" + (FILE.length - 1) + "/" + FILE.length : "200 x")
                        + (step.noLength ? "" : "\r\nContent-Length: " + left) + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(FILE, from, step.bytes < 0 ? left : Math.min(left, step.bytes));
                out.flush();
                if (step.stall) Thread.sleep(700);
                if (step.reset) {
                    Thread.sleep(60);  // what was sent arrives first
                    s.setSoLinger(true, 0);
                }
            } catch (IOException | InterruptedException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private static final List<String> breaks = new ArrayList<>();
    private static boolean cancelAtBreak;

    /** One download as Mods and PatchCatalog make it; "how it ended | the bytes are right | what was asked for". */
    private static String get(File part, long size, long limit, long cancelAt, Step... todo) throws Exception {
        synchronized (steps) {
            steps.clear();
            asked.clear();
            steps.addAll(Arrays.asList(todo));
        }
        breaks.clear();
        final boolean[] cancel = new boolean[1];
        final long[] last = new long[1];
        String end;
        try (Download.Part to = new Download.Part(part)) {
            end = Download.run(DownloadTest::open, to, size, limit, () -> cancel[0], (done, total) -> {
                last[0] = done;
                if (cancelAt > 0 && done >= cancelAt) cancel[0] = true;
            }, (done, tries, why) -> {
                breaks.add(tries + "@" + done);
                if (cancelAtBreak) cancel[0] = true;
            }) ? "whole" : "cancelled";
        } catch (Download.Broken e) {
            end = (e.begun ? "lost" : "not reached") + (e.getCause() == null ? " WITHOUT A CAUSE" : "");
        } catch (IOException e) {
            end = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        final byte[] got = part.isFile() ? Files.readAllBytes(part.toPath()) : new byte[0];
        final boolean right = got.length <= FILE.length && Arrays.equals(got, Arrays.copyOf(FILE, got.length));
        synchronized (steps) {
            return end + "|" + got.length + (right ? " right" : " WRONG") + "|" + String.join(" ", asked);
        }
    }

    private static HttpURLConnection open() throws IOException {
        final HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + server.getLocalPort() + "/x").openConnection();
        c.setConnectTimeout(300);
        c.setReadTimeout(300);
        return c;
    }

    public static void main(String[] args) throws Exception {
        new Random(5).nextBytes(FILE);
        Download.pausesMs = new long[] {20, 30, 40};
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        final Thread thread = new Thread(DownloadTest::serve, "server");
        thread.setDaemon(true);
        thread.start();
        final File part = File.createTempFile("download", ".part");
        final long n = FILE.length, max = Long.MAX_VALUE;
        final String done = "whole|" + n + " right|";

        part.delete();
        is(done + "-", get(part, n, n, 0), "nothing breaks: one request, no Range");
        is("[]", breaks, "and no word of a break");
        part.delete();
        is(done + "- bytes=1000000-", get(part, n, n, 0, Step.cut(1_000_000)), "an orderly end too early: goes on from there");
        is("[1@1000000]", breaks, "and says so once");
        part.delete();
        final String reset = get(part, n, n, 0, Step.reset(1_000_000));
        is(true, reset.startsWith(done + "- ") && breaks.size() == 1, "a reset in the middle, as the phone had it: goes on (" + reset + ")");
        part.delete();
        is(done + "- bytes=500000- bytes=1100000- bytes=1100007-", get(part, n, n, 0, Step.cut(500_000), Step.cut(600_000), Step.cut(7)), "three breaks: still whole");
        part.delete();
        is("lost|1300 right|- bytes=1000- bytes=1100- bytes=1200-", get(part, n, n, 0, Step.cut(1000), Step.cut(100), Step.cut(100), Step.cut(100)), "a fourth: given up, what there is stays");
        is(done + "bytes=1300-", get(part, n, n, 0), "the next tap goes on from there");
        is(done, get(part, n, n, 0), "all of it there already: nothing asked");
        part.delete();
        final Step stall = Step.cut(2_000_000);
        stall.stall = true;
        final String stalled = get(part, n, n, 0, stall);  // the server is asleep for longer than one timeout
        is(true, stalled.startsWith(done + "- bytes=2000000-"), "no more bytes on an open connection: the timeout is a break too (" + stalled + ")");
        part.delete();
        is(done + "- bytes=9000- bytes=9000- bytes=9000-", get(part, n, n, 0, Step.cut(9000), Step.answer(503), Step.answer(502)), "a gateway that is away for a moment");
        part.delete();
        final Step forgets = new Step();
        forgets.noRange = true;
        is(done + "- bytes=9000-", get(part, n, n, 0, Step.cut(9000), forgets), "a server that doesn't know Range: from the start, right in the end");
        part.delete();
        final Step wrong = new Step();
        wrong.wrongRange = true;
        is("Final: The download answered 206|0 right|- bytes=9000-", get(part, n, n, 0, Step.cut(9000), wrong), "a piece from another place is not taken");
        part.delete();
        is("Final: The download answered 403|0 right|-", get(part, n, n, 0, Step.answer(403)), "403: no second try");
        is("Final: The download answered 404|9000 right|- bytes=9000-", get(part, n, n, 0, Step.cut(9000), Step.answer(404)), "gone in between: what there is stays");
        Files.write(part.toPath(), new byte[(int) n + 5]);
        is("Final: The download answered 416|0 right|bytes=" + (n + 5) + "-", get(part, 0, max, 0), "more there than the server has: dropped");
        part.delete();
        is("Final: The download is damaged. Try again.|0 right|-", get(part, 0, 1000, 0), "more than the limit is not it");
        part.delete();
        is(done + "- bytes=700-", get(part, 0, max, 0, Step.cut(700)), "without a size in the list the server's own counts");
        part.delete();
        final Step open = new Step();
        open.noLength = true;
        is(done + "-", get(part, 0, max, 0, open), "without any length the end is the end");
        part.delete();
        final String stopped = get(part, n, n, 1_000_000);
        is(true, stopped.startsWith("cancelled|") && stopped.contains(" right|-"), "cancelled: what there is stays (" + stopped + ")");
        part.delete();
        cancelAtBreak = true;
        is("cancelled|9000 right|-", get(part, n, n, 0, Step.cut(9000)), "cancelled in the pause: no further request");
        cancelAtBreak = false;

        // The app's own update goes into the installer's stream, which can't go back: those bytes are stepped over.
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final Download.Target oneWay = new Download.Target() {
            @Override public long have() { return stream.size(); }
            @Override public boolean restart() { return false; }
            @Override public void write(byte[] bytes, int count) { stream.write(bytes, 0, count); }
        };
        synchronized (steps) {
            asked.clear();
            steps.clear();
            steps.addAll(Arrays.asList(Step.cut(1_234_567), forgets));
        }
        is("true true [-, bytes=1234567-]", Download.run(DownloadTest::open, oneWay, n, n, () -> false, (a, b) -> { }, (a, b, c) -> { }) + " "
                + Arrays.equals(FILE, stream.toByteArray()) + " " + asked, "a stream that can't go back, and a server without Range");
        // A full storage is not the network's fault.
        final int[] asks = new int[1];
        String full;
        try {
            full = "" + Download.run(() -> { ++asks[0]; return open(); }, new Download.Target() {
                @Override public long have() { return 0; }
                @Override public boolean restart() { return true; }
                @Override public void write(byte[] bytes, int count) throws IOException { throw new IOException("ENOSPC"); }
            }, n, n, () -> false, (a, b) -> { }, (a, b, c) -> { });
        } catch (IOException e) {
            full = e.getClass().getSimpleName() + " " + e.getMessage();
        }
        is("IOException ENOSPC 1", full + " " + asks[0], "the storage is full: said as it is, no new try");
        // The server goes away in the middle and doesn't come back; and one that was never there.
        part.delete();
        final Step last = Step.cut(9000);
        synchronized (steps) {
            asked.clear();
        }
        final Thread closer = new Thread(() -> {
            try {
                while (true) {
                    synchronized (steps) {
                        if (!asked.isEmpty()) break;
                    }
                    Thread.sleep(1);
                }
                server.close();
            } catch (IOException | InterruptedException ignored) {
            }
        });
        closer.start();
        is("lost|9000 right|-", get(part, n, n, 0, last), "the server is gone after the break: given up after the tries");
        is("[1@9000, 2@9000, 3@9000]", breaks, "all three of them");
        is("not reached|9000 right|", get(part, n, n, 0), "no server at all: said at once, nothing is lost");
        is("[]", breaks, "without waiting for new tries");
        for (String s : new String[] {"bytes 5-9/10|5|true", "Bytes  5-9/10|5|true", "bytes 50-99/100|5|false", "bytes */10|5|false", "null|5|false"}) {
            final String[] x = s.split("\\|");
            is(x[2], Download.startsAt(x[0].equals("null") ? null : x[0], Long.parseLong(x[1])), "Content-Range " + x[0] + " at " + x[1]);
        }
        System.out.println(all - bad + " of " + all + " right");
        part.delete();
        if (bad > 0) System.exit(1);
    }
}
