using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// The signature of the project's own characters (docs/sb3umod-spec.md "Signed packages"): the archive comment of the package's
/// zip, over every byte before it, so to everything else a signed package is a package like any other. Ported from the Android
/// app's ModSign.java: the same rule, the same messages. A mod that calls itself one of ModPackage.Reserved must have it; all
/// others are taken as they are, and only one that says a key of ours signed it is held to that. Such a one is ours whatever its
/// id (Marked): it only comes from the Mod Library and is kept in the launcher's own storage, as the reserved ones are.
/// </summary>
public static class ModSign
{
    /// <summary>The public keys whose signature the launcher takes (base64 of X.509 SubjectPublicKeyInfo, P-256). Empty: nothing is checked.</summary>
    public static IReadOnlyList<string> Keys { get; set; } = new[]
    {
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEJFoPo4AAuRuvaWwyTlDn78HYPTuNcoAjcFA7wN6np5kb0LtKjRjJg2gUqRisiodBqnaGaBkYByUF4FLDrR0s0w==",  // 7c7d59a8ddb16555
    };

    private const string Mark = "SB3UMOD-SIGN 1 ";
    /// <summary>Mark, which key (16 hex digits), a space, the signature's r and s (64 hex digits each).</summary>
    private static readonly Regex Form = new("^" + Mark + "([0-9a-f]{16}) ([0-9a-f]{128})\\z", RegexOptions.CultureInvariant);
    public const int Length = 160;
    /// <summary>A zip's last record without its comment; the comment's length is in its last two bytes.</summary>
    private const int End = 22;

    /// <summary>Whether a version is a released one ("1.0.9"), not a test build ("1.0.9-rc5").</summary>
    public static bool Released(string appVersion) => appVersion.Length > 0 && appVersion.All(c => c is >= '0' and <= '9' or '.');

    /// <summary>What Check asks for in this version, noted with a layer: one that was made by another rule is made anew (ModStore.ReadyLayer).</summary>
    public static string Rule(string appVersion) => Keys.Count == 0 ? "none"
        : (Released(appVersion) ? "all " : "test ") + string.Join(' ', Keys.Select(k => Signer(Convert.FromBase64String(k))));

    /// <summary>Whether the package at `file` is one of the project's own characters, by its id or by its signature.</summary>
    public static bool Ours(ModPackage.Manifest manifest, string file) => manifest.IsReserved || Marked(file);

    /// <summary>Whether `file` says that a key of ours signed it: one of the project's own characters. Quick; Check proves it.</summary>
    public static bool Marked(string file)
    {
        try
        {
            using var input = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 12);
            if (input.Length < End + Length || !Ends(input, input.Length, Length)) return false;
            var comment = new byte[Length];
            input.ReadExactly(comment);
            var said = Form.Match(Encoding.Latin1.GetString(comment));
            return said.Success && Keys.Any(k => Signer(Convert.FromBase64String(k)) == said.Groups[1].Value);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    /// <summary>
    /// Throws (in the player's language) when `file` may not be the mod `manifest` says it is. A test build also takes a package
    /// without a signature, so that a character can be tried before it is signed; a wrong signature is refused there too.
    /// </summary>
    public static void Check(string file, ModPackage.Manifest manifest, string appVersion) => Check(file, manifest, appVersion, manifest.IsReserved);

    /// <summary>`must`: a package without a signature is not taken.</summary>
    public static void Check(string file, ModPackage.Manifest manifest, string appVersion, bool must)
    {
        if (Keys.Count == 0) return;
        using var input = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
        var size = input.Length;
        if (size >= End && Ends(input, size, 0))
        {
            if (!must || !Released(appVersion)) return;
            throw new PatchException(Tr.F("%s has no signature. Install it from the Mod Library.", manifest.Name));
        }
        var comment = new byte[Length];
        if (size >= End + Length && Ends(input, size, Length)) input.ReadExactly(comment);
        var said = Form.Match(Encoding.Latin1.GetString(comment));
        if (!said.Success)
        {
            if (!must) return;
            throw Changed(manifest);
        }
        foreach (var key in Keys)
        {
            var spki = Convert.FromBase64String(key);
            if (Signer(spki) != said.Groups[1].Value) continue;
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(spki, out _);
            if (!ecdsa.VerifyHash(Hash(input, size - Length), Convert.FromHexString(said.Groups[2].Value), DSASignatureFormat.IeeeP1363FixedFieldConcatenation))
            {
                throw Changed(manifest);
            }
            return;
        }
        if (must) throw new PatchException(Tr.F("%s is signed with a key this SB3Utage doesn't know. Update SB3Utage.", manifest.Name));
    }

    private static PatchException Changed(ModPackage.Manifest manifest) =>
        new(Tr.F("%s was changed or damaged after it was signed. Install it again from the Mod Library.", manifest.Name));

    /// <summary>Whether the zip of `size` bytes ends with its last record and a comment of `comment` bytes; `input` is then at the comment.</summary>
    private static bool Ends(Stream input, long size, int comment)
    {
        input.Position = size - End - comment;
        var end = new byte[End];
        input.ReadExactly(end);
        return end[0] == 'P' && end[1] == 'K' && end[2] == 5 && end[3] == 6 && (end[20] | end[21] << 8) == comment;
    }

    /// <summary>The SHA-256 of the first `size` bytes: what is signed.</summary>
    private static byte[] Hash(Stream input, long size)
    {
        input.Position = 0;
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[1 << 16];
        for (var left = size; left > 0;)
        {
            var n = input.Read(buffer, 0, (int)Math.Min(buffer.Length, left));
            if (n <= 0) throw new EndOfStreamException();
            hash.AppendData(buffer, 0, n);
            left -= n;
        }
        return hash.GetHashAndReset();
    }

    /// <summary>What a key is called: the start of the SHA-256 of its public half.</summary>
    public static string Signer(byte[] spki) => ModLayer.Hex(SHA256.HashData(spki))[..16];
}
