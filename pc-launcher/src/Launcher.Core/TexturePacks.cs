using System.Collections.Concurrent;

namespace SB3Utage.Launcher;

/// <summary>
/// The texture packs the game plays and in which order (the Android app's TexturePacks.java and TextureNames.order):
/// first wins, in BASARA_TEXTURE_PACKS (aurora texture_replacement.cpp index_all): the .sb3umod mods' packs (top mod
/// first), then the player's own texture folder (&lt;data&gt;\texture_replacements, while they have texture replacement on:
/// the PC game's one folder of texture mods), then the active patch's Textures\, then the HD cache. The player's
/// choices win over the patch. Also what each pack holds and whether its names fit the base in use (TextureBase).
/// </summary>
public sealed class TexturePacks
{
    private const string ReplacementsKey = "video.texture_replacements";
    private readonly GameSetup setup;

    public TexturePacks(GameSetup setup) => this.setup = setup;

    // --- what the game plays ------------------------------------------------------------------------------------

    /// <summary>
    /// Whether the player turned texture replacement on themselves: their value, which the launcher keeps aside while it
    /// sets it on for a patch's or a mod's textures (LauncherSettings.Restore).
    /// </summary>
    public bool PlayerTexturesOn(ConfigToml? config = null)
    {
        if (setup.Settings.Restore.TryGetValue(ReplacementsKey, out var kept)) return kept == "true";
        if (config == null)
        {
            if (!File.Exists(setup.Layout.ConfigPath)) return false;
            config = ConfigToml.Load(setup.Layout.ConfigPath);
        }
        return config.GetBool("video", "texture_replacements") ?? false;
    }

    /// <summary>Turns the player's own texture replacement on or off (Config.toml, or the value kept aside for them).</summary>
    public void SetPlayerTextures(bool on)
    {
        var value = on ? "true" : "false";
        if (setup.Settings.Restore.ContainsKey(ReplacementsKey))
        {
            setup.Settings.Restore[ReplacementsKey] = value;
            setup.Settings.Save();
            return;
        }
        setup.Layout.PrepareConfig();
        var config = ConfigToml.Load(setup.Layout.ConfigPath);
        config.Set("video", "texture_replacements", value);
        config.Save();
    }

    /// <summary>The active patch's own textures as a layer, or null.</summary>
    public TextureNames.Layer? PatchLayer()
    {
        var active = setup.ActivePatch();
        var dir = active != null ? setup.Patches.Textures(active.Id) : null;
        return dir == null ? null : new TextureNames.Layer(dir, TextureNames.Kind.Patch, active!.Name);
    }

    /// <summary>
    /// Every pack the game plays, in its order: .sb3umod mods (of `plan`'s layer; none without one), the player's texture
    /// folder, the patch's textures.
    /// </summary>
    public List<TextureNames.Layer> Layers(ModStore.Plan? plan, ConfigToml? config = null)
    {
        var mods = new List<TextureNames.Layer>();
        try
        {
            if (plan != null)
            {
                mods.AddRange(setup.Mods.TexturePacks(plan).Select(p => new TextureNames.Layer(p.Path, TextureNames.Kind.ModFile, p.Mod.Name, p.Mod.Id)));
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException)
        {
            mods.Clear();  // the mods' textures stay out; the rest plays
        }
        var folders = new List<TextureNames.Layer>();
        if (PlayerTexturesOn(config)) folders.Add(new TextureNames.Layer(setup.Layout.TextureDir, TextureNames.Kind.Folder, Tr.T("Your texture folder")));
        return TextureNames.Order(mods, folders, PatchLayer());
    }

    // --- what is in each pack -----------------------------------------------------------------------------------

    /// <summary>What a scan found in one pack.</summary>
    public sealed class Info
    {
        public int Valid;           // names the game can match
        public int Bad;             // .png/.dds whose name it cannot match
        public string? BadSample;
        public int Duplicates;      // the same texture twice in this pack
        public int Unreadable;      // named right, but neither PNG nor DDS inside (often a JPEG): skipped
        public long Bytes;
        public readonly HashSet<string> Keys = new(StringComparer.Ordinal);
        internal IReadOnlyList<TextureBase.Map>? VerdictMaps;
        internal TextureBase.Verdict? Verdict;
    }

    private readonly ConcurrentDictionary<string, Info> infos = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>Forgets what was scanned (a pack was added, removed or changed).</summary>
    public void Rescan() => infos.Clear();

    /// <summary>The scan of the pack at `dir` (made once until Rescan; off the UI thread: a pack can hold thousands of files).</summary>
    public Info Scan(string dir) => infos.GetOrAdd(Path.GetFullPath(dir), path =>
    {
        var info = new Info();
        ScanInto(path, info);
        return info;
    });

    /// <summary>The scan when made already, else null.</summary>
    public Info? Scanned(string dir) => infos.TryGetValue(Path.GetFullPath(dir), out var info) ? info : null;

    /// <summary>The packs inside the player's texture folder: its folders (not Dump, HD-Cache or dot folders), then its loose files ("").</summary>
    public List<string> FolderPacks()
    {
        var output = new List<string>();
        var root = setup.Layout.TextureDir;
        if (!Directory.Exists(root)) return output;
        try
        {
            var dirs = Directory.GetDirectories(root).Where(d => IsPackFolder(Path.GetFileName(d))).ToArray();
            Array.Sort(dirs, StringComparer.OrdinalIgnoreCase);
            output.AddRange(dirs);
            if (Directory.EnumerateFiles(root).Any(f => IsImage(Path.GetFileName(f)))) output.Add("");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
        return output;
    }

    /// <summary>The loose files directly in the player's texture folder, scanned as one pack.</summary>
    public Info ScanLoose() => infos.GetOrAdd("*" + Path.GetFullPath(setup.Layout.TextureDir), _ =>
    {
        var info = new Info();
        ScanInto(setup.Layout.TextureDir, info, recursive: false);
        return info;
    });

    private static bool IsPackFolder(string name) =>
        !name.StartsWith('.') && !name.Equals("Dump", StringComparison.OrdinalIgnoreCase) && !name.Equals("HD-Cache", StringComparison.OrdinalIgnoreCase);

    private static bool IsImage(string name) =>
        name.EndsWith(".png", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".dds", StringComparison.OrdinalIgnoreCase);

    private static void ScanInto(string dir, Info info, bool recursive = true)
    {
        IEnumerable<string> entries;
        try
        {
            entries = Directory.EnumerateFileSystemEntries(dir).ToList();
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return;
        }
        foreach (var path in entries)
        {
            var name = Path.GetFileName(path);
            if (Directory.Exists(path))
            {
                if (recursive && IsPackFolder(name)) ScanInto(path, info);
            }
            else if (TextureNames.IsTextureName(name))
            {
                if (!ReadableImage(path))
                {
                    ++info.Unreadable;
                    continue;
                }
                ++info.Valid;
                try { info.Bytes += new FileInfo(path).Length; } catch (IOException) { }
                if (!info.Keys.Add(TextureNames.Key(name))) ++info.Duplicates;
            }
            else if (IsImage(name) && !name.Contains("_mip", StringComparison.OrdinalIgnoreCase))
            {
                ++info.Bad;
                info.BadSample ??= name;
            }
        }
    }

    /// <summary>PNG or DDS inside, whatever the name says (aurora load_texture_file reads it the same way).</summary>
    private static bool ReadableImage(string file)
    {
        Span<byte> magic = stackalloc byte[4];
        try
        {
            using var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 16);
            if (stream.ReadAtLeast(magic, 4, throwOnEndOfStream: false) != 4) return false;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
        return (magic[0] == 0x89 && magic[1] == 'P' && magic[2] == 'N' && magic[3] == 'G') ||
               (magic[0] == 'D' && magic[1] == 'D' && magic[2] == 'S' && magic[3] == ' ');
    }

    /// <summary>Of each layer, how many of its textures a layer before it already replaces (scanned layers only).</summary>
    public Dictionary<string, int> Overridden(IEnumerable<TextureNames.Layer> layers)
    {
        var keys = new Dictionary<string, HashSet<string>>(StringComparer.OrdinalIgnoreCase);
        foreach (var l in layers) if (Scanned(l.Path) is { } i) keys[l.Path] = i.Keys;
        return TextureNames.Overridden(layers, keys);
    }

    // --- the base a pack was made for (TextureBase) ------------------------------------------------------------

    private readonly object baseLock = new();
    private string? baseLoaded;
    private IReadOnlyList<TextureBase.Map> baseMaps = Array.Empty<TextureBase.Map>();
    private bool baseOnPatch;

    /// <summary>The base the game plays now: "jp", or "&lt;patch id&gt;@&lt;version&gt;"; "" for a hand-made patch.</summary>
    public string BaseTag()
    {
        var id = setup.Settings.ActivePatch;
        if (id.Length == 0) return TextureBase.Jp;
        if (id == PatchStore.Manual) return "";
        var info = setup.Patches.Installed(id);
        return info == null ? TextureBase.Jp : ModLayer.BaseTag(id, info.Version);
    }

    /// <summary>The maps for the base in use, loaded when the base changed.</summary>
    public void LoadBase()
    {
        var tag = BaseTag();
        lock (baseLock)
        {
            if (tag == baseLoaded) return;
        }
        var maps = TextureBase.Load(tag);
        lock (baseLock)
        {
            baseOnPatch = tag != TextureBase.Jp;
            baseMaps = maps;
            baseLoaded = tag;
        }
    }

    /// <summary>What a pack's names say about its base against the base in use, or null without maps for this base.</summary>
    public TextureBase.Verdict? Verdict(Info? i)
    {
        IReadOnlyList<TextureBase.Map> maps;
        bool onPatch;
        lock (baseLock)
        {
            if (i == null || baseLoaded == null || baseMaps.Count == 0) return null;
            maps = baseMaps;
            onPatch = baseOnPatch;
        }
        lock (i)
        {
            if (!ReferenceEquals(i.VerdictMaps, maps))
            {
                i.Verdict = TextureBase.Judge(i.Keys, onPatch, maps);
                i.VerdictMaps = maps;
            }
            return i.Verdict;
        }
    }

    /// <summary>"⚠ for the Japanese game" / "⚠ for the Indo patch", or null when the pack fits the base in use.</summary>
    public string? BaseShort(Info? i)
    {
        var v = Verdict(i);
        if (v == null || !v.MadeForOther) return null;
        return v.OnPatch ? Tr.T("⚠ for the Japanese game") : Tr.T("⚠ for the Indo patch");
    }

    /// <summary>One sentence on a pack made for the other base, or null.</summary>
    public string? BaseWarning(Info? i, string label)
    {
        var v = Verdict(i);
        if (v == null || !v.MadeForOther) return null;
        return v.OnPatch
            ? Tr.F("⚠ %s was made for the Japanese game: %d of its textures are ones the patch in use redrew, so they can't show here.", label, v.OtherBase)
            : Tr.F("⚠ %s was made for the Indo patch: %d of its textures are the patch's own and show only with it on.", label, v.OtherBase);
    }

    /// <summary>
    /// For an .sb3umod with textures: what its names say about its base, else its declared bases ("textures_base")
    /// against the base in use. Null when they fit.
    /// </summary>
    public string? ModBaseWarning(IReadOnlyList<string> declared, string textures)
    {
        var v = Verdict(Scanned(textures));
        if (v != null && v.MadeForOther)
        {
            return v.OnPatch
                ? Tr.F("Its textures were made for the Japanese game: %d can't show on this patch.", v.OtherBase)
                : Tr.F("Its textures were made for the Indo patch: %d show only with it on.", v.OtherBase);
        }
        string? now;
        lock (baseLock) now = baseLoaded;
        if (declared.Count == 0 || string.IsNullOrEmpty(now)) return null;
        if (declared.Any(d => TextureBase.Family(d) == TextureBase.Family(now))) return null;
        if (v != null && v.OtherBase == 0) return null;  // none of its names differ between the two bases: all show
        return Tr.F("Its textures were made for %s; the game plays %s.", BaseName(declared[0]), BaseName(now));
    }

    private static string BaseName(string tag) => TextureBase.Family(tag) == TextureBase.Jp ? Tr.T("the Japanese game") : tag;
}
