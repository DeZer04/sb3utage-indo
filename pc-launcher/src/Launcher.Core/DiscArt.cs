namespace SB3Utage.Launcher;

/// <summary>
/// The game's disc picture for the launcher's header, as the Android app's DiscArt.java: from GameTDB once there is a
/// game (never shipped with the launcher), kept in the data folder's Cache\launcher.
/// </summary>
public static class DiscArt
{
    public const string Url = "https://art.gametdb.com/wii/disc/JA/S3HJ08.png";
    private const long MaxBytes = 4 << 20;

    public static string CachePath(RuntimeLayout layout) => Path.Combine(layout.DataDir, "Cache", "launcher", "S3HJ08_disc.png");

    /// <summary>The cached picture, or null.</summary>
    public static string? Cached(RuntimeLayout layout)
    {
        var file = CachePath(layout);
        return File.Exists(file) && new FileInfo(file).Length is > 0 and <= MaxBytes ? file : null;
    }

    /// <summary>The picture, fetched when it isn't cached yet; null when it can't be had now.</summary>
    public static async Task<string?> Get(RuntimeLayout layout, CancellationToken cancel = default)
    {
        var cached = Cached(layout);
        if (cached != null) return cached;
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            timeout.CancelAfter(TimeSpan.FromSeconds(10));
            using var response = await Net.Client.GetAsync(Url, timeout.Token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode) return null;
            var bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false);
            // A PNG, and not too big.
            if (bytes.Length is 0 or > (int)MaxBytes || bytes.Length < 8 || bytes[0] != 0x89 || bytes[1] != (byte)'P') return null;
            var file = CachePath(layout);
            Directory.CreateDirectory(Path.GetDirectoryName(file)!);
            var part = file + ".part";
            await File.WriteAllBytesAsync(part, bytes, timeout.Token).ConfigureAwait(false);
            File.Move(part, file, overwrite: true);
            return file;
        }
        catch (Exception e) when (e is HttpRequestException or OperationCanceledException or IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
