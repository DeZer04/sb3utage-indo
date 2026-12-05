using System.Diagnostics;

namespace SB3Utage.Launcher;

/// <summary>
/// What the launcher tells the game before it starts, through Config.toml and the environment, as the Android
/// app's AppFiles.writeConfig and GameActivity do: the data folder (SB3UTAGE_DATA_DIR), the game file ([paths]
/// dvd_root), the patch in use laid over it ([paths] overlay_roots: the player's other roots stay, after it), and a
/// patch's own textures (BASARA_TEXTURE_PACKS, with [video] texture_replacements on while that patch is used).
/// </summary>
public sealed class GameSetup
{
    public RuntimeLayout Layout { get; }
    public PatchStore Patches { get; }
    public LauncherSettings Settings { get; }

    public GameSetup(RuntimeLayout layout, LauncherSettings settings)
    {
        Layout = layout;
        Settings = settings;
        Patches = new PatchStore(layout.PatchDir);
    }

    // --- the game file ------------------------------------------------------------------------------

    /// <summary>Config.toml's dvd_root, resolved as the runtime does (relative to Config.toml), or null.</summary>
    public string? ConfiguredGame()
    {
        if (!File.Exists(Layout.ConfigPath)) return null;
        var value = ConfigToml.Load(Layout.ConfigPath).GetString("paths", "dvd_root");
        if (string.IsNullOrWhiteSpace(value)) return null;
        try
        {
            return Path.GetFullPath(Path.Combine(Path.GetDirectoryName(Layout.ConfigPath)!, value));
        }
        catch (Exception e) when (e is ArgumentException or NotSupportedException or PathTooLongException)
        {
            return value;
        }
    }

    /// <summary>The game the runtime will read: one beside the program wins, then Config.toml's (Find's answer).</summary>
    public (string? Root, bool Beside) EffectiveGame()
    {
        var beside = Layout.BesideGame();
        if (beside != null) return (beside, true);
        var configured = ConfiguredGame();
        return (configured == null ? null : GameData.Find(configured) ?? configured, false);
    }

    /// <summary>Why the game can't be played (or have a patch made from it), or null when it can.</summary>
    public string? GameProblem()
    {
        var (root, _) = EffectiveGame();
        if (root == null) return Tr.T("Choose your game file first.");
        if (!File.Exists(root) && !Directory.Exists(root))
        {
            return Tr.T("The game file can't be opened: it was moved, renamed or deleted. Choose it again.");
        }
        return GameData.Problem(root);
    }

    /// <summary>Plays `path` (an ISO/RVZ, or an extracted folder) from now on; thrown with why when it can't be played.</summary>
    public string ChooseGame(string path)
    {
        var root = GameData.Find(path) ?? throw new PatchException(File.Exists(path) || Directory.Exists(path)
            ? Tr.T("That folder isn't an extracted game: it needs the files and sys folders Dolphin's Extract Entire Disc makes.")
            : Tr.T("The game file can't be opened: it was moved, renamed or deleted. Choose it again."));
        var problem = GameData.Problem(root);
        if (problem != null) throw new PatchException(problem);
        Layout.PrepareConfig();
        var config = ConfigToml.Load(Layout.ConfigPath);
        config.Set("paths", "dvd_root", ConfigToml.Quote(root));
        config.Save();
        return root;
    }

    // --- the patch in use ---------------------------------------------------------------------------

    /// <summary>The patch played (installed), or null for the original game.</summary>
    public PatchInfo? ActivePatch()
    {
        var id = Settings.ActivePatch;
        return id.Length == 0 ? null : Patches.Installed(id);
    }

    public void UsePatch(string id)
    {
        Settings.ActivePatch = id;
        Settings.Save();
    }

    /// <summary>Whether `root` (as Config.toml names it) is one of the launcher's patch folders.</summary>
    private bool IsManaged(string root)
    {
        try
        {
            var full = Path.GetFullPath(Path.Combine(Path.GetDirectoryName(Layout.ConfigPath)!, root));
            var dir = Path.TrimEndingDirectorySeparator(Path.GetFullPath(Layout.PatchDir));
            return string.Equals(Path.TrimEndingDirectorySeparator(full), dir, StringComparison.OrdinalIgnoreCase)
                   || full.StartsWith(dir + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
        }
        catch (Exception e) when (e is ArgumentException or NotSupportedException or PathTooLongException)
        {
            return false;
        }
    }

    /// <summary>
    /// Writes what the game reads at start for the patch in use into Config.toml (the player's other settings and
    /// overlay roots stay) and returns the environment the game needs for it.
    /// </summary>
    public Dictionary<string, string> WriteLaunchConfig()
    {
        Layout.PrepareConfig();
        var config = ConfigToml.Load(Layout.ConfigPath);
        var before = config.ToString();
        var environment = new Dictionary<string, string>();
        var active = ActivePatch();

        // [paths] overlay_roots: the patch in use first (the runtime gives the first root the highest priority),
        // then the player's own roots; the launcher's other patch folders never.
        var hadRoots = config.GetRaw("paths", "overlay_roots") != null;
        var roots = config.GetStringList("paths", "overlay_roots").Where(r => !IsManaged(r)).ToList();
        if (active != null) roots.Insert(0, Path.GetFullPath(Patches.Root(active.Id)));
        if (roots.Count > 0) config.Set("paths", "overlay_roots", ConfigToml.QuoteList(roots));
        else if (hadRoots) config.Remove("paths", "overlay_roots");

        // A patch with its own textures (format 2): the index needs texture replacement on, Custom Textures or not.
        var textures = active != null ? Patches.Textures(active.Id) : null;
        if (textures != null)
        {
            var playerTextures = Settings.Restore.TryGetValue("video.texture_replacements", out var kept)
                ? kept == "true"
                : config.GetBool("video", "texture_replacements") ?? false;
            if (!playerTextures)
            {
                Override(config, "video", "texture_replacements", "true");
                // Dumps follow replacement in the runtime: the player's dumps stay off while only the patch's textures are on.
                Override(config, "video", "texture_dumps", "false");
            }
            // The patch's textures first, then the player's own texture folder when they turned it on themselves.
            environment["BASARA_TEXTURE_PACKS"] = textures + "\n" + (playerTextures ? Layout.TextureDir + "\n" : "");
        }
        else
        {
            RestoreOverrides(config);
        }

        // Save states belong to the patch they were made with (the game's menu, F9 > Save States), "<id> <version>" or
        // "none", as the Android app names it; the in-game menu speaks the launcher's language.
        environment["BASARA_STATE_PATCH"] = active == null ? "none" : active.Id + " " + (active.Version.Length > 0 ? active.Version : "?");
        environment["SB3UTAGE_LANG"] = Tr.Current == Tr.Language.Indonesian ? "id" : "en";
        if (UpdateCheck.InstalledVersion(Layout) is { } version) environment["BASARA_APP_VERSION"] = version;

        if (config.ToString() != before) config.Save();
        Settings.Save();
        return environment;
    }

    /// <summary>Sets `key` for a patch, keeping the player's value to put back (once: the first one is theirs).</summary>
    private void Override(ConfigToml config, string section, string key, string value)
    {
        var raw = config.GetRaw(section, key);
        if (raw == value) return;
        var name = section + "." + key;
        if (!Settings.Restore.ContainsKey(name)) Settings.Restore[name] = raw;
        config.Set(section, key, value);
    }

    /// <summary>The player's values back, where Config.toml still holds what the launcher set.</summary>
    private void RestoreOverrides(ConfigToml config)
    {
        foreach (var (name, original) in Settings.Restore.ToList())
        {
            var dot = name.IndexOf('.');
            if (dot > 0)
            {
                var section = name[..dot];
                var key = name[(dot + 1)..];
                var set = key == "texture_replacements" ? "true" : key == "texture_dumps" ? "false" : null;
                if (set == null || config.GetRaw(section, key) == set)
                {
                    if (original == null) config.Remove(section, key);
                    else config.Set(section, key, original);
                }
            }
            Settings.Restore.Remove(name);
        }
    }

    // --- starting the game --------------------------------------------------------------------------

    /// <summary>Why Play can't start the game, or null.</summary>
    public string? LaunchProblem()
    {
        if (Layout.GameExe == null || !File.Exists(Layout.GameExe))
        {
            return Tr.T("SB3Utage.exe isn't in the launcher's folder. Put the launcher in the folder of the game's program (SB3Utage.exe) and start it from there.");
        }
        var problem = GameProblem();
        return problem == null ? null : Tr.T("The game can't be played.") + " " + problem;
    }

    /// <summary>
    /// Writes Config.toml and starts the game; thrown with why when it can't. `exited` (any thread) is told when it
    /// ends, however soon: it is listened for before the program starts.
    /// </summary>
    public Process Launch(Action<Process>? exited = null)
    {
        var problem = LaunchProblem();
        if (problem != null) throw new PatchException(problem);
        var environment = WriteLaunchConfig();
        var start = new ProcessStartInfo(Layout.GameExe!)
        {
            UseShellExecute = false,
            WorkingDirectory = Path.GetDirectoryName(Layout.GameExe!)!,
        };
        start.Environment.Remove("BASARA_TEXTURE_PACKS");
        foreach (var (name, value) in environment) start.Environment[name] = value;
        // The data folder the launcher set up (Config.toml, patches): the game uses it, whatever it would find itself.
        start.Environment[RuntimeLayout.DataDirVariable] = Layout.DataDir;
        // A game file it can't read: the game leaves a note there before it ends (DamagedFile, shown once it closed).
        var note = DamagedFile.NotePath(Layout);
        try { File.Delete(note); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        start.Environment["BASARA_DAMAGED_FILE_NOTE"] = note;
        var process = new Process { StartInfo = start, EnableRaisingEvents = exited != null };
        if (exited != null) process.Exited += (_, _) => exited(process);
        if (!process.Start()) throw new PatchException(Tr.T("The game didn't start."));
        return process;
    }

    // --- display options (the game's own [video] keys, as its F10 settings bar writes them) ---------

    public static readonly string[] DisplayModes = { "windowed", "borderless", "exclusive" };
    public static readonly string[] GraphicsApis = { "auto", "d3d12", "vulkan" };
    public static readonly float[] ResolutionScales = { 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f };

    public sealed class DisplayOptions
    {
        public string DisplayMode = "windowed";
        public string GraphicsApi = "auto";
        public float ResolutionScale = 1f;
        /// <summary>0 original 4:3, 1 16:9, 2 fill the window (DisplaySettings).</summary>
        public int Aspect = 2;
        public bool ShowFps;
        public bool VSync;
    }

    /// <summary>The display settings Config.toml holds, with the runtime's defaults for what it doesn't.</summary>
    public DisplayOptions ReadDisplayOptions()
    {
        var o = new DisplayOptions();
        if (!File.Exists(Layout.ConfigPath)) return o;
        var config = ConfigToml.Load(Layout.ConfigPath);
        if (config.GetString("video", "display_mode") is { } mode && DisplayModes.Contains(mode)) o.DisplayMode = mode;
        if (config.GetString("video", "graphics_api") is { } api && GraphicsApis.Contains(api)) o.GraphicsApi = api;
        if (float.TryParse(config.GetRaw("video", "resolution_multiplier"), System.Globalization.NumberStyles.Float,
                System.Globalization.CultureInfo.InvariantCulture, out var scale) && ResolutionScales.Contains(scale))
        {
            o.ResolutionScale = scale;
        }
        // aspect_mode, else the older keys as main.cpp reads them: force_16_9 -> 16:9, widescreen off -> 4:3, else Fill.
        if (int.TryParse(config.GetRaw("video", "aspect_mode"), out var aspect) && aspect is >= 0 and <= 2) o.Aspect = aspect;
        else o.Aspect = config.GetBool("video", "force_16_9") == true ? 1 : config.GetBool("video", "widescreen") == false ? 0 : 2;
        o.ShowFps = config.GetBool("video", "show_fps") ?? false;
        o.VSync = config.GetBool("video", "vsync") ?? false;
        return o;
    }

    /// <summary>Writes the display settings that differ from what Config.toml holds (the others stay as they are).</summary>
    public void WriteDisplayOptions(DisplayOptions o)
    {
        Layout.PrepareConfig();
        var current = ReadDisplayOptions();
        var config = ConfigToml.Load(Layout.ConfigPath);
        if (o.DisplayMode != current.DisplayMode) config.Set("video", "display_mode", ConfigToml.Quote(o.DisplayMode));
        if (o.GraphicsApi != current.GraphicsApi) config.Set("video", "graphics_api", ConfigToml.Quote(o.GraphicsApi));
        if (o.ResolutionScale != current.ResolutionScale)
        {
            config.Set("video", "resolution_multiplier", o.ResolutionScale.ToString("0.0##", System.Globalization.CultureInfo.InvariantCulture));
        }
        if (o.Aspect != current.Aspect) config.Set("video", "aspect_mode", o.Aspect.ToString(System.Globalization.CultureInfo.InvariantCulture));
        if (o.ShowFps != current.ShowFps) config.Set("video", "show_fps", ConfigToml.Bool(o.ShowFps));
        if (o.VSync != current.VSync) config.Set("video", "vsync", ConfigToml.Bool(o.VSync));
        config.Save();
    }

    /// <summary>The game's program running now (started by this launcher or not), so its files are in use.</summary>
    public bool GameRunning()
    {
        if (Layout.GameExe == null) return false;
        var name = Path.GetFileNameWithoutExtension(Layout.GameExe);
        foreach (var process in Process.GetProcessesByName(name))
        {
            using (process)
            {
                try
                {
                    if (string.Equals(process.MainModule?.FileName, Layout.GameExe, StringComparison.OrdinalIgnoreCase)) return true;
                }
                catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException)
                {
                    return true;  // can't look at it: taken as ours
                }
            }
        }
        return false;
    }
}
