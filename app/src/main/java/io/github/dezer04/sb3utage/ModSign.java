package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The signature of the project's own characters (docs/sb3umod-spec.md "Signed packages"). It is the archive comment of the
 * package's zip, over every byte before it, so to everything else a signed package is a package like any other. A mod that
 * calls itself one of ModPackage.RESERVED must have it. All others are taken as they are, signed or not; only one that says a key
 * of this app signed it is held to that. Such a one is ours whatever its id (marked): it only comes from the Mod Library and is
 * kept in the app's own storage, as the reserved ones are. tools/sign makes the signatures.
 *
 * What it can't do: keep somebody from copying what is in a package into one with another id.
 */
final class ModSign {
    /** The public keys whose signature this app takes (base64 of X.509 SubjectPublicKeyInfo, P-256). Empty: nothing is checked. */
    static volatile List<String> keys = Collections.singletonList(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEJFoPo4AAuRuvaWwyTlDn78HYPTuNcoAjcFA7wN6np5kb0LtKjRjJg2gUqRisiodBqnaGaBkYByUF4FLDrR0s0w==");  // 7c7d59a8ddb16555

    private static final String MARK = "SB3UMOD-SIGN 1 ";
    /** MARK, which key (16 hex digits), a space, the signature's r and s (64 hex digits each). */
    private static final Pattern FORM = Pattern.compile(MARK + "([0-9a-f]{16}) ([0-9a-f]{128})");
    static final int LENGTH = MARK.length() + 16 + 1 + 128;
    /** A zip's last record without its comment; the comment's length is in its last two bytes. */
    private static final int END = 22;

    private ModSign() {}

    private static String t(String english) { return ModPackage.t(english); }

    /** Whether the app's version is a released one ("1.0.9"), not a test build ("1.0.9-rc5"). */
    static boolean released(String appVersion) { return appVersion != null && appVersion.matches("[0-9.]+"); }

    /** What check() asks for in this app, noted with a layer: one that was made by another rule is made anew (Mods.readyLayer). */
    static String rule(String appVersion) {
        if (keys.isEmpty()) return "none";
        final StringBuilder s = new StringBuilder(released(appVersion) ? "all" : "test");
        for (String key : keys) s.append(' ').append(signer(Base64.getDecoder().decode(key)));
        return s.toString();
    }

    /** Whether the package at `file` is one of the project's own characters, by its id or by its signature. */
    static boolean ours(ModPackage.Manifest manifest, File file) { return manifest.reserved() || marked(file); }

    /** Whether `file` says that a key of this app signed it: one of the project's own characters. Quick; check() proves it. */
    static boolean marked(File file) {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            final long size = in.length();
            if (size < END + LENGTH || !end(in, size, LENGTH)) return false;
            final byte[] comment = new byte[LENGTH];
            in.readFully(comment);
            final Matcher said = FORM.matcher(new String(comment, StandardCharsets.ISO_8859_1));
            if (!said.matches()) return false;
            for (String key : keys) if (signer(Base64.getDecoder().decode(key)).equals(said.group(1))) return true;
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Thrown (in the player's language) when `file` may not be the mod `manifest` says it is. A test build also takes a package
     * without a signature, so that a character can be tried before it is signed; a wrong signature is refused there too.
     */
    static void check(File file, ModPackage.Manifest manifest, String appVersion) throws IOException {
        check(file, manifest, appVersion, manifest.reserved());
    }

    /** `must`: a package without a signature is not taken. */
    static void check(File file, ModPackage.Manifest manifest, String appVersion, boolean must) throws IOException {
        if (keys.isEmpty()) return;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            final long size = in.length();
            if (size >= END && end(in, size, 0)) {
                if (!must || !released(appVersion)) return;
                throw new IOException(String.format(t("%s has no signature. Install it from the Mod Library."), manifest.name));
            }
            final byte[] comment = new byte[LENGTH];
            if (size >= END + LENGTH && end(in, size, LENGTH)) in.readFully(comment);
            final Matcher said = FORM.matcher(new String(comment, StandardCharsets.ISO_8859_1));
            if (!said.matches()) {
                if (!must) return;
                throw changed(manifest);
            }
            for (String key : keys) {
                final byte[] spki = Base64.getDecoder().decode(key);
                if (!signer(spki).equals(said.group(1))) continue;
                final Signature s = Signature.getInstance("SHA256withECDSA");
                s.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki)));
                signed(in, size - LENGTH, s);
                if (!s.verify(der(said.group(2)))) throw changed(manifest);
                return;
            }
            if (must) throw new IOException(String.format(t("%s is signed with a key this SB3Utage doesn't know. Update SB3Utage."), manifest.name));
        } catch (GeneralSecurityException e) {
            throw changed(manifest);
        }
    }

    private static IOException changed(ModPackage.Manifest manifest) {
        return new IOException(String.format(t("%s was changed or damaged after it was signed. Install it again from the Mod Library."), manifest.name));
    }

    /** Whether the zip of `size` bytes ends with its last record and a comment of `comment` bytes; `in` is then at the comment. */
    private static boolean end(RandomAccessFile in, long size, int comment) throws IOException {
        in.seek(size - END - comment);
        final byte[] end = new byte[END];
        in.readFully(end);
        return end[0] == 'P' && end[1] == 'K' && end[2] == 5 && end[3] == 6 && (end[20] & 0xFF | (end[21] & 0xFF) << 8) == comment;
    }

    /** Gives `s` the first `size` bytes of the file: what is signed. */
    private static void signed(RandomAccessFile in, long size, Signature s) throws IOException, GeneralSecurityException {
        in.seek(0);
        final byte[] buffer = new byte[1 << 16];
        for (long left = size; left > 0; ) {
            final int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n <= 0) throw new IOException("the file ends early");
            s.update(buffer, 0, n);
            left -= n;
        }
    }

    /** r and s as Java wants them. */
    private static byte[] der(String rs) {
        final byte[] r = new BigInteger(rs.substring(0, 64), 16).toByteArray(), s = new BigInteger(rs.substring(64), 16).toByteArray();
        final byte[] d = new byte[6 + r.length + s.length];
        d[0] = 0x30;
        d[1] = (byte) (d.length - 2);
        d[2] = d[4 + r.length] = 2;
        d[3] = (byte) r.length;
        d[5 + r.length] = (byte) s.length;
        System.arraycopy(r, 0, d, 4, r.length);
        System.arraycopy(s, 0, d, 6 + r.length, s.length);
        return d;
    }

    /** What a key is called: the start of the SHA-256 of its public half. */
    static String signer(byte[] spki) {
        try {
            return ModLayer.hex(MessageDigest.getInstance("SHA-256").digest(spki)).substring(0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
