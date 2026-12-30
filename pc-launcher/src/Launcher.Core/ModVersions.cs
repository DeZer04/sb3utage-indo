namespace SB3Utage.Launcher;

/// <summary>Which version of a library mod this launcher gets, when the newest asks for a newer SB3Utage: the Android app's ModVersions.java.</summary>
public static class ModVersions
{
    /// <summary>One version as the library's list has it.</summary>
    public class One
    {
        public string Number = "", AppMin = "", Sha256 = "";
        /// <summary>Null: the list gives no address, so it can't be fetched.</summary>
        public string? Url;
        public long Size;
        /// <summary>The package's format_version; 0: the list doesn't say.</summary>
        public int Format;
    }

    /// <summary>Whether an SB3Utage `app` that reads packages up to `reads` can't play a version that asks for this much.</summary>
    public static bool TooNew(string app, int reads, string appMin, int format) =>
        format > reads || (appMin.Length > 0 && ModPackage.CompareVersions(app, appMin) < 0);

    /// <summary>
    /// The newest of `all` that `app` can play and fetch, or null. `newestFormat`: the newest version's package format; where a
    /// version doesn't say its own, and the newest is of a format this launcher can't read, it isn't guessed at.
    /// </summary>
    public static T? Playable<T>(string app, int reads, int newestFormat, IEnumerable<T> all) where T : One
    {
        T? best = null;
        foreach (var v in all)
        {
            var format = v.Format > 0 ? v.Format : newestFormat;
            if (v.Number.Length == 0 || v.Url == null || v.Size <= 0 || v.Sha256.Length != 64 || !v.Sha256.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f')
                || TooNew(app, reads, v.AppMin, format)) continue;
            if (best == null || ModPackage.CompareVersions(v.Number, best.Number) > 0) best = v;
        }
        return best;
    }
}
