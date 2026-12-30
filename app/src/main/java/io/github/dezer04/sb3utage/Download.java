package io.github.dezer04.sb3utage;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * One file from the internet, for mods, patches and the app's own updates. A download that breaks off goes on by itself: the
 * rest is asked for from where it stopped (HTTP Range), RETRIES times at most with a pause before each. Only then it fails,
 * with Broken: plain words for the player, what really happened as its cause for the log. Whether the bytes are the right
 * ones is the caller's to check (SHA-256). Pure Java (tools/download/DownloadTest.java).
 */
final class Download {
    private Download() {}

    static final int RETRIES = 3;
    /** Before each new try: a phone needs a moment to change from Wi-Fi to mobile data. */
    static long[] pausesMs = {1000, 3000, 6000};

    /** A new connection for each try, its headers set, not yet connected. */
    interface Opener { HttpURLConnection open() throws IOException; }

    /** Told of each break that is gone on from, before the pause: how far it was, which try comes now, and why. */
    interface Again { void broke(long done, int tries, IOException why); }

    /** The connection was lost, or never made (`begun` false); getMessage() is for the player, getCause() for the log. */
    static final class Broken extends IOException {
        final boolean begun;

        Broken(boolean begun, String message, IOException cause) {
            super(message, cause);
            this.begun = begun;
        }
    }

    /** Where the bytes go. */
    interface Target {
        long have();
        /** The server sends the file from its start. True: what was there is dropped. False: it stays, those bytes are stepped over. */
        boolean restart() throws IOException;
        void write(byte[] bytes, int count) throws IOException;
    }

    /** A file on the phone that keeps what it has over a break, a cancel and the app's end. */
    static final class Part implements Target, Closeable {
        private final File file;
        private long have;
        private OutputStream out;

        Part(File file) {
            this.file = file;
            have = file.isFile() ? file.length() : 0;
        }

        @Override public long have() { return have; }

        @Override
        public boolean restart() throws IOException {
            close();
            if (file.exists() && !file.delete()) throw new IOException(ModPackage.t("Couldn't write ") + file);
            have = 0;
            return true;
        }

        @Override
        public void write(byte[] bytes, int count) throws IOException {
            if (out == null) out = new FileOutputStream(file, have > 0);
            out.write(bytes, 0, count);
            have += count;
        }

        @Override
        public void close() throws IOException {
            final OutputStream open = out;
            out = null;
            if (open != null) open.close();
        }
    }

    /** How it goes: `total` 0 or less while it isn't known. */
    interface Progress { void update(long done, long total); }

    /** An end that trying again doesn't change, with the words for the player: an answer that says no, or an Opener that can't. */
    static final class Final extends IOException {
        Final(String message) { super(message); }
    }

    /**
     * Fills `to` up to the end of the file. `size`: how large it must be, 0 unknown; `limit`: more than this is not it. False
     * when `cancel` said so; what is there is kept. A write that fails (the storage is full) and an answer that says no
     * (403, 404) end it at once.
     */
    static boolean run(Opener from, Target to, long size, long limit, BooleanSupplier cancel, Progress progress, Again again)
            throws IOException {
        final byte[] buffer = new byte[1 << 16];
        boolean begun = false;
        for (int tries = 0; ; ) {
            // All of it is there already (the app was closed before the check): asking for more than the end gets a 416.
            if (size > 0 && to.have() == size) return true;
            final long have = to.have();
            IOException broke = null;
            HttpURLConnection connection = null;
            try {
                int code = 0;
                long length = -1;
                try {
                    connection = from.open();
                    connection.setRequestProperty("Accept-Encoding", "identity");  // a Range counts the file's own bytes
                    if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
                    code = connection.getResponseCode();
                    length = connection.getContentLengthLong();
                } catch (Final e) {
                    throw e;
                } catch (IOException e) {
                    broke = e;
                }
                long skip = 0, total = size;
                if (broke != null) {
                    // no answer
                } else if (code == HttpURLConnection.HTTP_OK) {
                    if (have > 0 && !to.restart()) skip = have;
                    if (total <= 0) total = length;
                } else if (code == HttpURLConnection.HTTP_PARTIAL && startsAt(connection.getHeaderField("Content-Range"), have)) {
                    if (total <= 0 && length >= 0) total = have + length;
                } else if (code == HttpURLConnection.HTTP_BAD_GATEWAY || code == HttpURLConnection.HTTP_UNAVAILABLE
                        || code == HttpURLConnection.HTTP_GATEWAY_TIMEOUT) {
                    broke = new IOException("the server answered " + code);
                } else {
                    // Of another file than the server has now: from the start next time.
                    if (code == 416 || code == HttpURLConnection.HTTP_PARTIAL) to.restart();
                    throw new Final(ModPackage.t("The download answered ") + code);
                }
                InputStream in = null;
                while (broke == null) {
                    int n;
                    try {
                        if (in == null) {
                            in = connection.getInputStream();
                            begun = true;
                        }
                        n = in.read(buffer);
                    } catch (IOException e) {
                        broke = e;
                        break;
                    }
                    if (n < 0) {
                        if (total > 0 && to.have() < total) broke = new EOFException("ended after " + to.have() + " of " + total + " bytes");
                        break;
                    }
                    if (cancel.getAsBoolean()) return false;
                    if (skip > 0) {
                        final int over = (int) Math.min(skip, n);
                        skip -= over;
                        n -= over;
                        if (n == 0) continue;
                        System.arraycopy(buffer, over, buffer, 0, n);
                    }
                    if (to.have() + n > limit) {
                        to.restart();
                        throw new Final(ModPackage.t("The download is damaged. Try again."));
                    }
                    to.write(buffer, n);
                    progress.update(to.have(), total);
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (broke == null) return true;
            if (cancel.getAsBoolean()) return false;
            if (!begun) throw new Broken(false, ModPackage.t("The server can't be reached. Check the internet connection."), broke);
            if (tries == RETRIES) throw new Broken(true, ModPackage.t("The connection was lost."), broke);
            again.broke(to.have(), tries + 1, broke);
            if (!pause(pausesMs[tries++], cancel)) return false;
        }
    }

    /** A connection that broke or wasn't made, as opposed to an answer that was understood and says no. */
    static boolean network(IOException e) {
        return e instanceof java.net.SocketException || e instanceof java.io.InterruptedIOException || e instanceof EOFException
                || e instanceof java.net.UnknownHostException || e instanceof java.net.ProtocolException
                || e instanceof javax.net.ssl.SSLException;
    }

    /** "bytes 1000-1999/2000" goes on at `have`. */
    static boolean startsAt(String contentRange, long have) {
        return contentRange != null && contentRange.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").startsWith("bytes " + have + "-");
    }

    /** False when cancelled meanwhile. */
    private static boolean pause(long ms, BooleanSupplier cancel) {
        final long end = System.nanoTime() + ms * 1_000_000L;
        while (System.nanoTime() < end) {
            if (cancel.getAsBoolean()) return false;
            try {
                Thread.sleep(Math.min(100, ms));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancel.getAsBoolean();
    }
}
