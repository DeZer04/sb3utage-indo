using System.Diagnostics;

namespace SB3Utage.Launcher;

/// <summary>
/// What the launcher tells the game before it starts, through Config.toml and the environment, as the Android
/// app's AppFiles.writeConfig and GameActivity do: the data folder (SB3UTAGE_DATA_DIR), the game file ([paths]
/// dvd_root), the mods' merged layer and the patch in use laid over it ([paths] overlay_roots = [layer, patch]: the
/// player's other roots stay, after them), and the texture packs in their order (BASARA_TEXTURE_PACKS: the mods', the
/// player's own folder, the patch's; [video] texture_replacements on while a mod or the patch brings textures).
/// </summary>
public sealed class GameSetup
{
    public RuntimeLayout Layout { get; }
    public PatchStore Patches { get; }
    public LauncherSettings Settings { get; }
    /// <summary>The installed mods (.sb3umod) and the layer merged from the ticked ones.</summary>
    public ModStore Mods { get; }
    /// <summary>The texture packs the game plays, in their order.</summary>
    public TexturePacks Textures { get; }
    /// <summary>The member's code for the mod library's early access.</summary>
    public EarlyAccess Early { get; }

    public GameSetup(RuntimeLayout layout, LauncherSettings settings)
    {
        Layout = layout;
        Settings = settings;
        Patches = new PatchStore(layout.PatchDir);
        Mods = new ModStore(this, layout.ModsDir, layout.OwnModsDir);
        Textures = new TexturePacks(this);
        Early = new EarlyAccess(layout.EarlyPath);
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

    /// <summary>Whether `root` (as Config.toml names it) is one of the launcher's patch folders or a mods layer.</summary>
    private bool IsManaged(string root)
    {
        try
        {
            var full = Path.TrimEndingDirectorySeparator(Path.GetFullPath(Path.Combine(Path.GetDirectoryName(Layout.ConfigPath)!, root)));
            foreach (var managed in Mods.LayerDirs.Prepend(Layout.PatchDir))
            {
                var dir = Path.TrimEndingDirectorySeparator(Path.GetFullPath(managed));
                if (string.Equals(full, dir, StringComparison.OrdinalIgnoreCase)
                    || full.StartsWith(dir + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
                {
                    return true;
                }
            }
            return false;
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
        // The mods' layer for the ticked mods on this patch, when it is made (Play prepares it first). Anything wrong
        // with the mods leaves them out, never the game unplayable.
        ModStore.Plan? plan = null;
        string? layer = null;
        try
        {
            plan = Mods.MakePlan();
            layer = Mods.OverlayRoot(plan);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or InvalidDataException)
        {
            plan = null;
            layer = null;
        }

        // [paths] overlay_roots: the mods' layer, then the patch in use (the runtime gives the first root the highest
        // priority), then the player's own roots; the launcher's other patch folders and older layers never.
        var hadRoots = config.GetRaw("paths", "overlay_roots") != null;
        var roots = config.GetStringList("paths", "overlay_roots").Where(r => !IsManaged(r)).ToList();
        if (active != null) roots.Insert(0, Path.GetFullPath(Patches.Root(active.Id)));
        if (layer != null) roots.Insert(0, Path.GetFullPath(layer));
        if (roots.Count > 0) config.Set("paths", "overlay_roots", ConfigToml.QuoteList(roots));
        else if (hadRoots) config.Remove("paths", "overlay_roots");

        // Texture packs, first wins (TexturePacks.Layers, the Android app's order): the mods' (top mod first), the
        // player's own folder while they have texture replacement on, the patch's. Textures a mod or the patch brings
        // need the index on, the player's setting or not.
        var playerTextures = Textures.PlayerTexturesOn(config);
        var packs = Textures.Layers(plan, config);
        if (packs.Any(p => p.Kind != TextureNames.Kind.Folder))
        {
            if (!playerTextures)
            {
                Override(config, "video", "texture_replacements", "true");
                // Dumps follow replacement in the runtime: the player's dumps stay off while only these textures are on.
                Override(config, "video", "texture_dumps", "false");
            }
            environment["BASARA_TEXTURE_PACKS"] = TextureNames.EnvValue(packs);
        }
        else
        {
            RestoreOverrides(config);
        }

        if (OwnOugiUntouched(config))
        {
            config.Set("video", "own_ougi", ConfigToml.Bool(true));
            config.Set("video", "own_ougi_chosen", ConfigToml.Bool(false));
        }

        // Save states belong to the patch they were made with (the game's menu, F9 > Save States), "<id> <version>" or
        // "none", as the Android app names it, with "+m:<first 8 of the layer key>" after it while mods are played
        // (Mods.stateTag); the in-game menu speaks the launcher's language.
        var modsTag = plan != null ? Mods.StateTag(plan) : "";
        // Co-op compares the mods and names them to both players (netplay_compat.cpp), as Mods.playedNames on Android.
        if (modsTag.Length > 0) environment["BASARA_MODS"] = Mods.PlayedNames(plan!);
        // A game file with a translation in it: the mods' names show as with the patch in the launcher (utage_roster.cpp).
        environment["BASARA_DISC_LANGUAGE"] = plan != null ? Mods.TranslatedDisc(plan) : "";
        environment["BASARA_MODS_SET"] = modsTag.Length > 0 ? Mods.PlayedSet(plan!) : "none";  // exactly, for the other device
        // The mods by their shown names, also those that aren't played: the game's menu names the character a save state needs.
        environment["BASARA_MOD_NAMES"] = Mods.ShownNames();
        environment["BASARA_STATE_PATCH"] = (active == null ? "none" : active.Id + " " + (active.Version.Length > 0 ? active.Version : "?")) + modsTag;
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
    public Process Launch(Action<Process>? exited = null, bool coop = false)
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
        start.Environment.Remove("BASARA_MODS");
        start.Environment.Remove("BASARA_MODS_SET");
        start.Environment.Remove("BASARA_MOD_NAMES");
        start.Environment.Remove("BASARA_DISC_LANGUAGE");
        start.Environment.Remove("BASARA_PC_COOP");
        if (coop) start.Environment["BASARA_PC_COOP"] = "1";  // the game's menu opens on Co-op (pc_menu.cpp)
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
        /// <summary>Fill on a screen wider than 16:9: more at the sides instead of a stretched picture (real_widescreen, on unless false).</summary>
        public bool WiderView = true;
        /// <summary>Fill with Wider View: the HUD, text and menus keep their own shape (fill_2d).</summary>
        public bool UnstretchedHud;
        public bool ShowFps;
        public bool VSync;
        /// <summary>The game's own characters carry every learned Secret Art into the battle (utage_own_ougi.inc; also F9 > Controls). SetOwnOugi writes it.</summary>
        public bool OwnOugi = true;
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
        o.WiderView = config.GetBool("video", "real_widescreen") ?? true;
        o.UnstretchedHud = config.GetBool("video", "fill_2d") ?? false;
        o.ShowFps = config.GetBool("video", "show_fps") ?? false;
        o.VSync = config.GetBool("video", "vsync") ?? false;
        o.OwnOugi = OwnOugiUntouched(config) || config.GetBool("video", "own_ougi") == true;
        return o;
    }

    /// <summary>
    /// The Secret Arts' switch was never touched: on from the start, as in the app (1.1.0). The runtime's own default stays off, so
    /// the launcher writes own_ougi = true at every start, with own_ougi_chosen = false: in a room with a 1.0.9 it is then off, as
    /// there. Until 1.0.9 only the switch itself wrote own_ougi, so one without own_ougi_chosen is the player's choice, and so is a
    /// false one whatever stands beside it (switched off in a 1.0.9 that shares this Config.toml).
    /// </summary>
    private static bool OwnOugiUntouched(ConfigToml config) =>
        config.GetBool("video", "own_ougi") is not { } on || (on && config.GetBool("video", "own_ougi_chosen") == false);

    /// <summary>The player set the Secret Arts' switch.</summary>
    public void SetOwnOugi(bool on)
    {
        Layout.PrepareConfig();
        var config = ConfigToml.Load(Layout.ConfigPath);
        config.Set("video", "own_ougi", ConfigToml.Bool(on));
        config.Set("video", "own_ougi_chosen", ConfigToml.Bool(true));
        config.Save();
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
        if (o.WiderView != current.WiderView) config.Set("video", "real_widescreen", ConfigToml.Bool(o.WiderView));
        if (o.UnstretchedHud != current.UnstretchedHud) config.Set("video", "fill_2d", ConfigToml.Bool(o.UnstretchedHud));
        if (o.ShowFps != current.ShowFps) config.Set("video", "show_fps", ConfigToml.Bool(o.ShowFps));
        if (o.VSync != current.VSync) config.Set("video", "vsync", ConfigToml.Bool(o.VSync));
        config.Save();
    }

    /// <summary>
    /// The game started again by itself: it does so into and out of a co-op session (netplay_start.cpp starts the new
    /// one, then ends). The running game, watched like the one Launch started, or null when none runs.
    /// </summary>
    public Process? Restarted(Action<Process> exited)
    {
        if (Layout.GameExe == null) return null;
        foreach (var process in Process.GetProcessesByName(Path.GetFileNameWithoutExtension(Layout.GameExe)))
        {
            try
            {
                if (string.Equals(process.MainModule?.FileName, Layout.GameExe, StringComparison.OrdinalIgnoreCase) && !process.HasExited)
                {
                    process.Exited += (_, _) => exited(process);
                    process.EnableRaisingEvents = true;
                    return process;
                }
            }
            catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException)
            {
                // Ended meanwhile, or not ours to look at.
            }
            process.Dispose();
        }
        return null;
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
