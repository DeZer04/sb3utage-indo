using System.Text.Json;

namespace SB3Utage.Launcher;

/// <summary>
/// Is there a newer SB3Utage for Windows? The project's GitHub releases (as the Android app's Updater.java reads
/// them, pre-releases included, drafts not), and their Windows download, sb3utage-&lt;version&gt;-windows-x64.zip
/// (D:\basara_scratch\pc_release\package.ps1). The launcher only shows it and opens the release page: replacing a
/// running program's own folder is left to the player.
/// </summary>
public static class UpdateCheck
{
    public const string Releases = "https://api.github.com/repos/DeZer04/sb3utage-indo/releases?per_page=20";
    public const string ZipSuffix = "-windows-x64.zip";

    /// <summary>
    /// Started by RecompLauncher (RECOMPLAUNCHER=1, recomplauncher.json): it installs and updates SB3Utage itself, so
    /// nothing here looks for a new version then (its rule: no update check or self-update under the launcher).
    /// </summary>
    public static bool ByRecompLauncher => Environment.GetEnvironmentVariable("RECOMPLAUNCHER") == "1";

    public sealed class Release
    {
        public string Version = "";
        public string Page = "";
        public string? ZipUrl;
        public long Size;
    }

    /// <summary>The installed game's version: build-fingerprint.json's "Version" beside the program, or null.</summary>
    public static string? InstalledVersion(RuntimeLayout layout)
    {
        var file = Path.Combine(layout.InstallDir, "build-fingerprint.json");
        try
        {
            if (!File.Exists(file)) return null;
            using var document = JsonDocument.Parse(File.ReadAllText(file));
            return PatchStore.OptString(document.RootElement, "Version", null);
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    /// <summary>The newest release with a Windows download, or null when there is none yet (or RecompLauncher updates it).</summary>
    public static async Task<Release?> Latest(CancellationToken cancel = default)
    {
        if (ByRecompLauncher) return null;
        var url = Environment.GetEnvironmentVariable("SB3UTAGE_UPDATE_URL");
        var text = await Net.GetText(string.IsNullOrEmpty(url) ? Releases : url, "application/vnd.github+json", cancel).ConfigureAwait(false);
        if (text == null) return null;
        using var document = JsonDocument.Parse(text);
        var list = document.RootElement;
        var releases = list.ValueKind == JsonValueKind.Array ? list.EnumerateArray().ToList() : new List<JsonElement> { list };
        Release? best = null;
        foreach (var json in releases)
        {
            if (json.ValueKind != JsonValueKind.Object) continue;
            if (json.TryGetProperty("draft", out var draft) && draft.ValueKind == JsonValueKind.True) continue;
            var tag = PatchStore.OptString(json, "tag_name", null);
            if (tag == null) continue;
            // PC releases are tagged pc-v<version> (the Android app reads a tag it can't parse as 0.x and leaves it).
            var version = tag.StartsWith("pc-", StringComparison.OrdinalIgnoreCase) ? tag[3..] : tag;
            var release = new Release
            {
                Version = version.TrimStart('v', 'V'),
                Page = PatchStore.OptString(json, "html_url", "") ?? "",
            };
            if (json.TryGetProperty("assets", out var assets) && assets.ValueKind == JsonValueKind.Array)
            {
                foreach (var asset in assets.EnumerateArray())
                {
                    var name = PatchStore.OptString(asset, "name", "") ?? "";
                    if (!name.EndsWith(ZipSuffix, StringComparison.OrdinalIgnoreCase)) continue;
                    release.ZipUrl = PatchStore.OptString(asset, "browser_download_url", null);
                    release.Size = PatchStore.OptLong(asset, "size");
                    break;
                }
            }
            if (release.ZipUrl == null) continue;
            if (best == null || Net.IsNewer(release.Version, best.Version)) best = release;
        }
        return best;
    }
}
