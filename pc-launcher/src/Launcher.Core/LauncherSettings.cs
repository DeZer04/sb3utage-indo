using System.Text.Json;
using System.Text.Json.Serialization;

namespace SB3Utage.Launcher;

/// <summary>
/// The launcher's own settings (launcher.json in the game's data folder): the language, the patch in use (the
/// Android app's active_patch), the mods' order and ticks, and the Config.toml values it changed only for a patch's textures, kept so they
/// go back to the player's own when that patch is no longer used. The game file itself is Config.toml's
/// [paths] dvd_root, as the game sets it at first start.
/// </summary>
public sealed class LauncherSettings
{
    [JsonPropertyName("language")] public int Language { get; set; }
    [JsonPropertyName("activePatch")] public string ActivePatch { get; set; } = "";
    /// <summary>"section.key" -> the player's value before the launcher changed it (null: the key wasn't there).</summary>
    [JsonPropertyName("restore")] public Dictionary<string, string?> Restore { get; set; } = new();
    /// <summary>The installed mods in the player's order (top wins) and whether each is on (the Android app's AppSettings.mods).</summary>
    [JsonPropertyName("mods")] public List<ModChoice> Mods { get; set; } = new();

    /// <summary>Whether the project's own characters were moved out of the Mods folder (ModStore.MoveOwn).</summary>
    [JsonPropertyName("ownModsMoved")] public bool OwnModsMoved { get; set; }

    /// <summary>Mod id -> shown name of every mod that was here at a game start (ModStore.ShownNames), so a removed one still has it.</summary>
    [JsonPropertyName("modNames")] public Dictionary<string, string> ModNames { get; set; } = new();

    public sealed class ModChoice
    {
        [JsonPropertyName("id")] public string Id { get; set; } = "";
        [JsonPropertyName("on")] public bool On { get; set; }
    }

    [JsonIgnore] public string? FilePath { get; private set; }

    private static readonly JsonSerializerOptions Options = new() { WriteIndented = true };

    public static LauncherSettings Load(string path)
    {
        LauncherSettings? settings = null;
        try
        {
            if (File.Exists(path)) settings = JsonSerializer.Deserialize<LauncherSettings>(File.ReadAllText(path), Options);
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
            // a damaged file: the defaults
        }
        settings ??= new LauncherSettings();
        settings.ActivePatch ??= "";
        settings.Restore ??= new();
        settings.Mods ??= new();
        settings.ModNames ??= new();
        settings.FilePath = path;
        return settings;
    }

    public void Save()
    {
        if (FilePath == null) return;
        Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
        lock (Options) ConfigToml.WriteAllText(FilePath, JsonSerializer.Serialize(this, Options) + "\n");
    }
}
