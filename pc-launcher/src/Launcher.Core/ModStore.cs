using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace SB3Utage.Launcher;

/// <summary>
/// Mods (.sb3umod, docs/sb3umod-spec.md): characters, weapons and textures laid over the game and the translation patch
/// in use, as the Android app's Mods.java. Each installed mod keeps its folder, &lt;data&gt;\Mods\&lt;id&gt; (the package as it
/// came, a copy of its mod.json, its texture pack unpacked, its preview), and the player ticks and orders them
/// (launcher.json "mods", top wins). At Play the launcher merges the ticked ones (ModLayer) into
/// &lt;data&gt;\Mods\.layer\&lt;key&gt;, made again only when the key (patch, mods, order, packages) or the game file changes;
/// Config.toml then lays it over the patch (overlay_roots = [layer, patch]). A mod that fails its checks stays off and
/// its row says why.
/// The project's own characters (ModPackage.Reserved, and whatever the project signed: ModSign.Marked) are only to be had by
/// download, so they aren't kept among the player's files: they and every layer with one of them are in OwnHome, laid out alike.
/// </summary>
public sealed class ModStore
{
    public const string PackageName = "package.sb3umod", ManifestName = "mod.json", InstalledName = "installed.json",
        TexturesName = "textures", PreviewName = "preview.jpg", Extension = ".sb3umod", ReadmeName = "README.txt";

    private readonly GameSetup setup;

    /// <summary>&lt;data&gt;\Mods.</summary>
    public string Home { get; }
    /// <summary>Where the project's own characters are (RuntimeLayout.OwnModsDir).</summary>
    public string OwnHome { get; }

    /// <summary>Where the layer of `plan` is or will be: merged files, one folder per key.</summary>
    public string LayerDir(Plan plan) =>
        Path.Combine(plan.ApplyOrder.Any(m => ModPackage.Reserved109.Contains(m.Id) || IsOwn(Path.GetDirectoryName(m.PackageFile)!)) ? OwnHome : Home, ".layer");

    /// <summary>Both places a layer may be.</summary>
    public IEnumerable<string> LayerDirs => new[] { Home, OwnHome }.Select(home => Path.Combine(home, ".layer"));

    public ModStore(GameSetup setup, string home, string ownHome)
    {
        this.setup = setup;
        Home = home;
        OwnHome = ownHome;
    }

    private bool IsOwn(string dir) => string.Equals(Path.GetDirectoryName(dir), OwnHome, StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// The installed mods' folders by id: those in Mods and those in OwnHome. One of the project's own characters in Mods isn't
    /// one of them, unless this launcher put it there itself before it had a place of its own (ToMove).
    /// </summary>
    private SortedDictionary<string, string> Folders()
    {
        var dirs = new SortedDictionary<string, string>(StringComparer.Ordinal);
        foreach (var home in new[] { Home, OwnHome })
        {
            try
            {
                if (!Directory.Exists(home)) continue;
                foreach (var dir in Directory.GetDirectories(home)) if (!Path.GetFileName(dir).StartsWith('.')) dirs[Path.GetFileName(dir)] = dir;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
            }
        }
        return dirs;
    }

    /// <summary>The folder of mod `id`, which may not be there.</summary>
    private string Folder(string id)
    {
        var own = Path.Combine(OwnHome, id);
        return Directory.Exists(own) ? own : Path.Combine(Home, id);
    }

    // --- the project's own characters from before they had a place of their own ----------------------------

    private bool Listed(string id) => setup.Settings.Mods.Any(m => m?.Id == id);

    /// <summary>Whether this launcher itself installed character `id` in Mods and hasn't moved it yet: it plays from there until then.</summary>
    private bool ToMove(string id) => ModPackage.Reserved109.Contains(id) && !setup.Settings.OwnModsMoved && Listed(id) && !Directory.Exists(Path.Combine(OwnHome, id));

    private readonly object moving = new();

    /// <summary>
    /// Moves them into OwnHome, once in the life of an installation: a folder that is put into Mods by hand later is no way to
    /// install one. Off the UI thread, never while the game runs; one that can't be moved now (no space) is tried again. One
    /// this version doesn't take (a test build's, without a signature) stays where it is, unused.
    /// </summary>
    public void MoveOwn()
    {
        lock (moving)
        {
            if (setup.Settings.OwnModsMoved || setup.GameRunning()) return;
            var all = true;
            foreach (var id in ModPackage.Reserved109)
            {
                var from = Path.Combine(Home, id);
                var file = Path.Combine(from, PackageName);
                try
                {
                    if (Directory.Exists(Path.Combine(OwnHome, id)))  // closed before the old one was gone, or downloaded again
                    {
                        if (Listed(id)) PatchStore.DeleteRecursively(from);
                        continue;
                    }
                    if (!Listed(id) || !File.Exists(file)) continue;
                    try
                    {
                        ModSign.Check(file, ReadPackage(file), AppVersion);
                    }
                    catch (PatchException e)
                    {
                        Log("mod " + id + ": left in the Mods folder, not used: " + e.Message);
                        continue;
                    }
                    Install(file, true);
                    PatchStore.DeleteRecursively(from);
                    Log("mod " + id + ": moved into the launcher's own storage");
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException)
                {
                    all = false;
                    Log("mod " + id + ": not moved into the launcher's own storage: " + e.Message);
                }
            }
            if (!all) return;
            // What is left of them there: the layers (made again), stopped downloads.
            ModLayer.TryDelete(Path.Combine(Home, ".layer"));
            var downloads = Path.Combine(Home, ".download");
            try
            {
                if (Directory.Exists(downloads))
                {
                    foreach (var file in Directory.GetFiles(downloads))
                    {
                        if (ModPackage.Reserved109.Any(id => Path.GetFileName(file).StartsWith(id + "-", StringComparison.Ordinal))) File.Delete(file);
                    }
                }
                setup.Settings.OwnModsMoved = true;
                setup.Settings.Save();
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                setup.Settings.OwnModsMoved = false;  // again the next time
            }
        }
    }

    /// <summary>The layers in OwnHome go with the last character there: the player doesn't see them.</summary>
    private void TidyOwn()
    {
        var layers = Path.Combine(OwnHome, ".layer");
        if (!Directory.Exists(layers) || setup.GameRunning()) return;
        if (Directory.GetDirectories(OwnHome).All(d => Path.GetFileName(d).StartsWith('.'))) ModLayer.TryDelete(layers);
    }

    /// <summary>An installed mod.</summary>
    public sealed class Installed
    {
        public readonly string Id, Sha256, Dir;
        public readonly ModPackage.Manifest Manifest;
        public readonly long Size;

        public Installed(string id, ModPackage.Manifest manifest, string sha256, long size, string dir)
        {
            Id = id;
            Manifest = manifest;
            Sha256 = sha256;
            Size = size;
            Dir = dir;
        }

        public string Name => Manifest.Name;
        public string Version => Manifest.Version;
        public string PackageFile => Path.Combine(Dir, PackageName);
        public string Preview => Path.Combine(Dir, PreviewName);

        /// <summary>Its texture pack, when it has one.</summary>
        public string? Textures()
        {
            var t = Path.Combine(Dir, TexturesName);
            try
            {
                return Directory.Exists(t) && Directory.EnumerateFileSystemEntries(t).Any() ? t : null;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                return null;
            }
        }

        public ModLayer.Mod LayerMod() => new(Id, Manifest.Version, Sha256, PackageFile, Manifest);
    }

    /// <summary>One row of the list: a mod and its tick.</summary>
    public sealed class Entry
    {
        public readonly Installed Mod;
        public bool On;

        public Entry(Installed mod, bool on)
        {
            Mod = mod;
            On = on;
        }
    }

    // --- the installed mods -----------------------------------------------------------------------------

    /// <summary>Parsed mod.json by folder, while installed.json stays the same (a list is drawn often).</summary>
    private readonly Dictionary<string, Installed> cache = new();

    /// <summary>Folders in Mods that aren't played, as last looked up: why, for the Mods tab.</summary>
    public IReadOnlyList<string> Refused { get; private set; } = Array.Empty<string>();

    /// <summary>Every installed mod (folders with their package and installed.json), by id.</summary>
    public List<Installed> InstalledAll()
    {
        var all = new List<Installed>();
        var refused = new List<string>();
        ModPackage.App = AppVersion;
        foreach (var dir in Folders().Values)
        {
            var mod = Read(dir, refused);
            if (mod != null) all.Add(mod);
        }
        Refused = refused;
        return all;
    }

    public Installed? Find(string id) => ModPackage.ValidId(id) ? Read(Folder(id)) : null;

    private Installed? Read(string dir, List<string>? refused = null)
    {
        var marker = Path.Combine(dir, InstalledName);
        try
        {
            var info = new FileInfo(marker);
            if (!info.Exists || !File.Exists(Path.Combine(dir, PackageName))) return null;
            var stamp = dir + "|" + info.LastWriteTimeUtc.Ticks + "|" + info.Length;
            lock (cache)
            {
                if (cache.TryGetValue(stamp, out var known)) return known;
            }
            using var document = JsonDocument.Parse(ReadText(marker));
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) return null;
            var sha = o.TryGetProperty("sha256", out var s) && s.ValueKind == JsonValueKind.String ? s.GetString() : null;
            var size = o.TryGetProperty("size", out var z) && z.TryGetInt64(out var n) ? n : 0;
            var manifest = ModPackage.Parse(ReadText(Path.Combine(dir, ManifestName)));
            if (manifest.Id != Path.GetFileName(dir) || sha == null) return null;
            var mod = new Installed(manifest.Id, manifest, sha, size, dir);
            var package = Path.Combine(dir, PackageName);
            if (!IsOwn(dir) && (manifest.IsReserved109 || ModSign.Marked(package)))  // (not a player's own from before an id was reserved)
            {
                if (ToMove(manifest.Id)) return mod;  // it moves soon: not kept in the cache
                refused?.Add(Tr.F("%s only comes from the Mod Library. Install it there.", manifest.Name));
                return null;  // put there by hand
            }
            try
            {
                foreach (var line in ModPackage.Look(manifest, package, MoveWords.Known)) Log("mod " + manifest.Id + ": words this version doesn't know: " + line);
            }
            catch (Exception e) when (e is IOException or InvalidDataException or UnauthorizedAccessException)
            {
                Log("mod " + manifest.Id + ": its move file: " + e.Message);
            }
            lock (cache) cache[stamp] = mod;
            return mod;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException)
        {
            return null;
        }
    }

    /// <summary>The list in the player's order (top wins): saved ticks and order, a mod not in it yet on top and on.</summary>
    public List<Entry> Load()
    {
        var found = new Dictionary<string, Installed>();
        foreach (var mod in InstalledAll()) found[mod.Id] = mod;
        var entries = new List<Entry>();
        foreach (var choice in setup.Settings.Mods)
        {
            if (choice?.Id != null && found.Remove(choice.Id, out var mod)) entries.Add(new Entry(mod, choice.On));
        }
        // Not in the saved list: put in Mods\ by hand, or installed before the list was saved.
        foreach (var mod in found.Values.OrderBy(m => m.Id, StringComparer.Ordinal)) entries.Insert(0, new Entry(mod, true));
        return entries;
    }

    public void Save(IEnumerable<Entry> entries)
    {
        setup.Settings.Mods = entries.Select(e => new LauncherSettings.ModChoice { Id = e.Mod.Id, On = e.On }).ToList();
        setup.Settings.Save();
    }

    // --- what the game plays --------------------------------------------------------------------------

    /// <summary>The ticked mods, lowest priority first (as ModLayer applies them), the base and the key.</summary>
    public sealed class Plan
    {
        public readonly List<Entry> Entries;  // as the player has them, the top one first
        /// <summary>Not always the player's order: where it makes no difference, every order is this one (ModLayer.Canonical).</summary>
        public List<ModLayer.Mod> ApplyOrder = new();
        public string BaseTag = "jp";
        public string PatchId = "";
        public string? PatchRoot;
        /// <summary>Null: no mod ticked.</summary>
        public string? Key;

        public Plan(List<Entry> entries) => Entries = entries;
    }

    public Plan MakePlan()
    {
        var plan = new Plan(Load());
        for (var i = plan.Entries.Count - 1; i >= 0; --i)
        {
            if (plan.Entries[i].On) plan.ApplyOrder.Add(plan.Entries[i].Mod.LayerMod());
        }
        plan.ApplyOrder = ModLayer.Canonical(plan.ApplyOrder);
        var patch = setup.ActivePatch();
        if (patch != null)
        {
            plan.PatchId = patch.Id;
            plan.PatchRoot = setup.Patches.Root(patch.Id);
            plan.BaseTag = ModLayer.BaseTag(patch.Id, patch.Version);
        }
        if (plan.ApplyOrder.Count > 0) plan.Key = ModLayer.Key(plan.BaseTag, plan.ApplyOrder);
        return plan;
    }

    /// <summary>The version mods' app_min is compared with: the game's (build-fingerprint.json), else the launcher's.</summary>
    public string AppVersion => UpdateCheck.InstalledVersion(setup.Layout) ?? Net.Version;

    /// <summary>What the layer was made from: the game file (another dump may differ), noted in layer.json.</summary>
    public string GameStamp()
    {
        var (root, _) = setup.EffectiveGame();
        if (root == null) return "none";
        try
        {
            var full = Path.GetFullPath(root);
            if (!File.Exists(full)) return full;
            var info = new FileInfo(full);
            return full + "|" + info.Length + "|" + info.LastWriteTimeUtc.Ticks;
        }
        catch (Exception e) when (e is IOException or ArgumentException or NotSupportedException or UnauthorizedAccessException)
        {
            return root;
        }
    }

    /// <summary>The finished layer for the ticked mods now, made from this game file and by this version's rule of signed mods, or null.</summary>
    public string? ReadyLayer(Plan plan)
    {
        if (plan.Key == null) return null;
        var dir = ModLayer.Ready(LayerDir(plan), plan.Key);
        if (dir == null) return null;
        var info = ModLayer.ReadInfo(dir);
        if (info == null || !info.Extra.TryGetValue("game", out var game) || game != GameStamp()) return null;
        if (ModLayer.LeftOut(info, AppVersion)) return null;
        return plan.ApplyOrder.Any(m => m.Manifest!.IsReserved109 || IsOwn(Path.GetDirectoryName(m.PackageFile)!)) && info.Extra.GetValueOrDefault("signed") != ModSign.Rule(AppVersion) ? null : dir;
    }

    /// <summary>What the last build for the ticked mods found (refusals, overrides), or null when not built yet.</summary>
    public ModLayer.Result? LayerInfo(Plan plan) => ModLayer.ReadInfo(ReadyLayer(plan));

    /// <summary>
    /// The language the game file itself was translated to, "id" or "en", while mods are played; else "". The game then shows
    /// their names as it does with the patch in the launcher.
    /// </summary>
    public string TranslatedDisc(Plan plan) => LayerInfo(plan)?.Extra.GetValueOrDefault("disc_language") is { } language && language != "ja" ? language : "";

    /// <summary>Whether the game needs a layer it doesn't have yet: ticked mods, and none built for them.</summary>
    public bool NeedsBuild()
    {
        var plan = MakePlan();
        return plan.Key != null && ReadyLayer(plan) == null;
    }

    /// <summary>Config.toml's first overlay root: the layer, when it is ready and holds files; else null.</summary>
    public string? OverlayRoot(Plan plan)
    {
        var dir = ReadyLayer(plan);
        var info = ModLayer.ReadInfo(dir);
        return info != null && info.Files.Count > 0 ? dir : null;
    }

    /// <summary>The mods' texture packs the game plays, top mod first: only of the mods the layer took.</summary>
    public List<(string Path, Installed Mod)> TexturePacks(Plan plan)
    {
        var packs = new List<(string, Installed)>();
        var info = LayerInfo(plan);
        if (info == null) return packs;
        var player = Enumerable.Reverse(plan.Entries).Where(e => e.On).Select(e => e.Mod.Id).ToList();
        foreach (var id in Enumerable.Reverse(ModLayer.TextureOrder(player, plan.ApplyOrder.Select(m => m.Id).ToList(), info.Kept)))
        {
            var mod = Find(id);
            if (mod?.Textures() is { } textures) packs.Add((textures, mod));
        }
        return packs;
    }

    /// <summary>For the save state tag: "+m:&lt;first 8 of the key&gt;" while a layer is played, else "".</summary>
    public string StateTag(Plan plan) => ReadyLayer(plan) != null ? "+m:" + plan.Key![..8] : "";

    /// <summary>Co-op's names for the mods played, "id version" each, top mod first (Mods.playedNames), or "".</summary>
    public string PlayedNames(Plan plan) => ReadyLayer(plan) == null
        ? ""
        : string.Join(", ", Enumerable.Reverse(plan.ApplyOrder).Select(m => m.Id + " " + m.Version));

    /// <summary>The mods played, exactly (BASARA_MODS_SET, CoopMods.text): "id&lt;TAB&gt;version&lt;TAB&gt;sha256" a line, top first, or "none".
    /// In the order they are merged in: a device that takes this list as it is gets this one's key.</summary>
    public string PlayedSet(Plan plan) => ReadyLayer(plan) == null || plan.ApplyOrder.Count == 0
        ? "none"
        : string.Join("\n", Enumerable.Reverse(plan.ApplyOrder).Select(m => m.Id + "\t" + m.Version + "\t" + m.Sha256));

    /// <summary>BASARA_MOD_NAMES: "id&lt;TAB&gt;shown name" a line, the mods installed now and those the settings remember. The
    /// names of the installed ones are remembered (the caller saves the settings).</summary>
    public string ShownNames()
    {
        var names = setup.Settings.ModNames;
        foreach (var mod in InstalledAll()) names[mod.Id] = string.Join(' ', mod.Name.Split('\t', '\r', '\n')).Trim();
        return string.Join("\n", names.OrderBy(n => n.Key, StringComparer.Ordinal).Select(n => n.Key + "\t" + n.Value));
    }

    /// <summary>For the log: the ticked mods and the layer, or "none".</summary>
    public string LogLine(Plan plan)
    {
        if (plan.Key == null) return "none";
        var s = new StringBuilder();
        for (var i = plan.ApplyOrder.Count - 1; i >= 0; --i)
        {
            s.Append(s.Length == 0 ? "" : ", ").Append(plan.ApplyOrder[i].Id).Append(' ').Append(plan.ApplyOrder[i].Version);
        }
        var info = LayerInfo(plan);
        s.Append(" (layer ").Append(plan.Key[..8]);
        s.Append(info == null ? ", not built" : ", " + info.Files.Count + " files, disc: " + info.Extra.GetValueOrDefault("disc_name"));
        if (info != null && info.Refused.Count > 0) s.Append(", refused [").Append(string.Join(", ", info.RefusedOrder)).Append(']');
        return s.Append(')').ToString();
    }

    // --- building the layer -------------------------------------------------------------------------

    /// <summary>
    /// Builds the layer for the ticked mods when it isn't there (off the UI thread). Returns its result (also when it was
    /// there already), or null when no mod is ticked or `cancel` was set. Thrown when it can't be made: the game then
    /// starts without mods.
    /// </summary>
    public ModLayer.Result? Build(ModLayer.Progress? progress, CancellationToken cancel)
    {
        MoveOwn();
        var plan = MakePlan();
        if (plan.Key == null) return null;
        var layers = LayerDir(plan);
        var ready = ReadyLayer(plan);
        if (ready != null) return ModLayer.ReadInfo(ready);
        var problem = setup.GameProblem();
        if (problem != null) throw new PatchException(problem);
        var (root, _) = setup.EffectiveGame();
        var extra = new Dictionary<string, string> { ["game"] = GameStamp(), ["app"] = "pc-launcher " + Net.Version, ["version"] = AppVersion, ["signed"] = ModSign.Rule(AppVersion) };
        // One line in the log each time, with the reason: a player on Android said the mods are prepared again and again (2026-12-25).
        var why = "because " + ModLayer.WhyAnew(layers, plan.Key, plan.BaseTag, plan.ApplyOrder, extra) + " [" + plan.Key[..8] + "]";
        extra["mods"] = ModLayer.Names(plan.ApplyOrder);
        if (plan.ApplyOrder.Any(m => m.Manifest!.AsksForLater)) extra["later"] = "yes";
        EnsureHome();
        using var originals = GameData.OpenFiles(root!);
        ModLayer.Files disc = path => originals.Read("files/" + path);
        var patch = plan.PatchRoot != null ? ModLayer.RiivolutionFiles(plan.PatchRoot) : null;
        var start = Environment.TickCount64;
        var done = "layer: not made: ";
        try
        {
            var result = ModLayer.Build(layers, disc, patch, plan.ApplyOrder, plan.BaseTag, AppVersion, extra, progress, cancel);
            if (result != null) foreach (var other in LayerDirs) if (other != layers) ModLayer.Tidy(other, null);
            done = result == null ? "layer: stopped by the player, was to be made "
                : string.Format(System.Globalization.CultureInfo.InvariantCulture, "layer: made in {0:0.0} s, {1} files, disc: {2}, ",
                    (Environment.TickCount64 - start) / 1000.0, result.Files.Count, result.Extra["disc_name"]);
            return result;
        }
        finally
        {
            Log(done + why);
        }
    }

    /// <summary>A line in Logs\launcher.log (begun anew at 256 KB).</summary>
    private void Log(string line)
    {
        try
        {
            Directory.CreateDirectory(setup.Layout.LogsDir);
            var file = Path.Combine(setup.Layout.LogsDir, "launcher.log");
            if (File.Exists(file) && new FileInfo(file).Length > 256 << 10) File.Delete(file);
            File.AppendAllText(file, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss", System.Globalization.CultureInfo.InvariantCulture) + " " + line + "\n");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
    }

    /// <summary>The bytes of the target files (for the log and the progress text).</summary>
    public static long BuildSize(Plan plan) =>
        plan.ApplyOrder.Sum(m => m.Manifest?.Files.Sum(t => Math.Max(0, t.OrigSize)) ?? 0);

    /// <summary>After the game found a file of the layer damaged: it is made again at the next start.</summary>
    public void DropLayers()
    {
        foreach (var dir in LayerDirs) ModLayer.TryDelete(dir);
    }

    // --- installing ---------------------------------------------------------------------------------

    /// <summary>The Mods folder with its README.txt (written when missing or changed).</summary>
    public void EnsureHome()
    {
        Directory.CreateDirectory(Home);
        var readme = Path.Combine(Home, ReadmeName);
        try
        {
            if (!File.Exists(readme) || ReadText(readme) != Readme) PatchStore.WriteText(readme, Readme);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // only a help text
        }
    }

    /// <summary>The Mods folder's README.txt (the Android app's SB3Utage/README.txt names its Mods folder the same way).</summary>
    public const string Readme =
        "SB3Utage Mods (.sb3umod)\r\n"
        + "\r\n"
        + "Mods made with SB3Utage Mod Studio: characters, weapons and textures laid over your game and the\r\n"
        + "translation patch in use. Your game file isn't changed.\r\n"
        + "\r\n"
        + "Installing: SB3Utage Launcher > Mods tab > Choose a .sb3umod File, or drop the file on the launcher's\r\n"
        + "window. A .sb3umod left in this folder or in Downloads is offered there too.\r\n"
        + "Each installed mod gets a folder here, named after its id (the package, its mod.json, its textures).\r\n"
        + "Tick the mods to play and order them in the Mods tab: the higher one wins when two change the same part.\r\n"
        + "The extra characters from the Mod Library (such as Azai Nagamasa) aren't kept in this folder: the note in the\r\n"
        + "Mods tab says where they are.\r\n"
        + "\r\n"
        + ".layer\\     The files the launcher merges from the ticked mods when you press Play. Made again when the\r\n"
        + "            mods, their order or the patch change. Safe to delete.\r\n"
        + ".download\\  Mods being downloaded from the online list.\r\n"
        + "\r\n"
        + "--- Bahasa Indonesia ---\r\n"
        + "\r\n"
        + "Mod buatan SB3Utage Mod Studio: karakter, senjata, dan tekstur yang dipasang di atas game dan patch\r\n"
        + "terjemahan yang dipakai. File game-mu tidak diubah.\r\n"
        + "\r\n"
        + "Cara memasang: SB3Utage Launcher > tab Mod > Pilih File .sb3umod, atau seret file-nya ke jendela\r\n"
        + "launcher. File .sb3umod yang ada di folder ini atau di Downloads juga ditawarkan di sana.\r\n"
        + "Tiap mod yang terpasang punya folder di sini, sesuai id-nya (paket, mod.json, dan teksturnya).\r\n"
        + "Centang mod yang mau dipakai dan urutkan di tab Mod: yang lebih atas menang bila dua mod mengubah\r\n"
        + "bagian yang sama.\r\n"
        + "Karakter tambahan dari Library Mod (misalnya Azai Nagamasa) tidak disimpan di folder ini: tempatnya\r\n"
        + "tertulis di tab Mod.\r\n"
        + "\r\n"
        + ".layer\\     File gabungan dari mod yang dicentang, dibuat launcher saat kamu menekan Main. Dibuat lagi bila\r\n"
        + "            mod, urutannya, atau patch berubah. Aman dihapus.\r\n"
        + ".download\\  Mod yang sedang diunduh dari daftar online.\r\n";

    /// <summary>.sb3umod files in Downloads and in the Mods folder (not their subfolders).</summary>
    public List<string> PackageFiles()
    {
        var files = new List<string>();
        foreach (var dir in new[] { PatchCatalog.DownloadsFolder(), Home })
        {
            if (dir == null || !Directory.Exists(dir)) continue;
            try
            {
                foreach (var f in Directory.EnumerateFiles(dir, "*" + Extension))
                {
                    if (f.EndsWith(Extension, StringComparison.OrdinalIgnoreCase)) files.Add(f);
                }
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
            }
        }
        return files;
    }

    /// <summary>The manifest of the package at `file` (its zip read, checked); thrown when it can't be used.</summary>
    public static ModPackage.Manifest ReadPackage(string file)
    {
        using var pkg = ModPackage.Open(file);
        return pkg.Info;
    }

    /// <summary>Whether a package the player has as a file may be installed: the project's own characters only in a test build.</summary>
    public bool TakesFile(ModPackage.Manifest manifest, string file) => !ModSign.Released(AppVersion) || !ModSign.Ours(manifest, file);

    /// <summary>Whether it is one of the project's own characters, installed from the Mod Library.</summary>
    public bool IsOurs(Installed mod) => IsOwn(mod.Dir);

    /// <summary>Installs a package that the player has as a file.</summary>
    public Installed Install(string file) => Install(file, false);

    /// <summary>
    /// Installs the package at `file` as its id's folder (replacing an installed version), its copy checked and its
    /// texture pack unpacked; returns it. Off the UI thread. `fromLibrary`: a download whose SHA-256 fits.
    /// </summary>
    private Installed Install(string file, bool fromLibrary)
    {
        EnsureHome();
        var manifest = ReadPackage(file);
        if (!fromLibrary && !TakesFile(manifest, file))
        {
            throw new PatchException(Tr.F("%s only comes from the Mod Library. Install it there.", manifest.Name));
        }
        var home = ModSign.Ours(manifest, file) ? OwnHome : Home;
        var dir = Path.Combine(home, manifest.Id);
        var part = Path.Combine(home, "." + manifest.Id + ".installing");
        ModLayer.TryDelete(part);
        Directory.CreateDirectory(home);
        var length = new FileInfo(file).Length;
        var free = PatchStore.FreeSpace(home);
        if (free >= 0 && free < length * 3 + (32L << 20))
        {
            throw new PatchException(Tr.F("Not enough space: the mod needs %.0f MB, %.0f MB is free.", length * 3 / 1e6, free / 1e6));
        }
        try
        {
            Directory.CreateDirectory(part);
            var copy = Path.Combine(part, PackageName);
            var sha256 = Copy(file, copy);
            using (var pkg = ModPackage.Open(copy))
            {
                if (pkg.Info.Id != manifest.Id) throw new PatchException(Tr.T("The mod package is damaged."));
                ModSign.Check(copy, pkg.Info, AppVersion);
                if (pkg.HasTextures()) pkg.ExtractTextures(Path.Combine(part, TexturesName));
                if (pkg.Preview() is { } preview) File.WriteAllBytes(Path.Combine(part, PreviewName), preview);
                File.WriteAllBytes(Path.Combine(part, ManifestName), Encoding.UTF8.GetBytes(pkg.Json));
            }
            var info = "{\"sha256\": " + ModPackage.Quote(sha256) + ", \"size\": " + new FileInfo(copy).Length
                       + ", \"from\": " + ModPackage.Quote(Path.GetFileName(file)) + ", \"installed\": "
                       + DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + "}\n";
            PatchStore.WriteText(Path.Combine(part, InstalledName), info);
            PatchStore.DeleteRecursively(dir);
            Directory.Move(part, dir);
        }
        catch
        {
            ModLayer.TryDelete(part);
            throw;
        }
        return Read(dir) ?? throw new PatchException(Tr.T("The mod package is damaged."));
    }

    /// <summary>Puts a newly installed mod at the top of the list, ticked.</summary>
    public void AddOnTop(string id)
    {
        var entries = Load();
        var it = entries.FirstOrDefault(e => e.Mod.Id == id);
        if (it == null) return;
        entries.Remove(it);
        it.On = true;
        entries.Insert(0, it);
        Save(entries);
    }

    /// <summary>Deletes mod `id`'s folder and its place in the list.</summary>
    public void Remove(string id)
    {
        var entries = Load();
        entries.RemoveAll(e => e.Mod.Id == id);
        if (ModPackage.ValidId(id)) PatchStore.DeleteRecursively(Folder(id));
        TidyOwn();
        Save(entries);
    }

    /// <summary>Copies `from` to `to`, returning the SHA-256 of what was written.</summary>
    private static string Copy(string from, string to)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        using (var input = new FileStream(from, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16))
        using (var output = new FileStream(to, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16))
        {
            var buffer = new byte[1 << 16];
            for (int n; (n = input.Read(buffer, 0, buffer.Length)) > 0;)
            {
                hash.AppendData(buffer, 0, n);
                output.Write(buffer, 0, n);
            }
        }
        return ModLayer.Hex(hash.GetHashAndReset());
    }

    private static string ReadText(string file)
    {
        if (new FileInfo(file).Length > (8 << 20)) throw new IOException("too large: " + file);
        return File.ReadAllText(file, Encoding.UTF8);
    }

    // --- the online list ------------------------------------------------------------------------------

    /// <summary>
    /// Downloads `online` into .download beside where it will be installed (going on from a stopped download), checks its size
    /// and SHA-256, installs it and deletes the download. Null when `cancel` was set.
    /// </summary>
    public async Task<Installed?> Download(PatchCatalog.OnlineMod online, Action<long, long> progress, CancellationToken cancel)
    {
        EnsureHome();
        // (one that only the launcher may fetch is one of ours, or a member's: not among the player's files)
        var downloads = Path.Combine(ModPackage.Reserved.Contains(online.Id) || online.Headers.Count > 0 ? OwnHome : Home, ".download");
        Directory.CreateDirectory(downloads);
        var safe = new string(online.Version.Select(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '_' or '-' ? c : '_').ToArray());
        var file = Path.Combine(downloads, online.Id + "-" + safe + Extension);
        var part = file + ".part";
        var have = File.Exists(part) ? new FileInfo(part).Length : 0;
        var free = PatchStore.FreeSpace(downloads);
        if (online.Size > 0 && free >= 0 && free < online.Size * 3 - have + (32L << 20))
        {
            throw new PatchException(Tr.F("Not enough space: the download needs %.0f MB, %.0f MB is free.", online.Size / 1e6, free / 1e6));
        }
        if (online.Size > 0 && have > online.Size)
        {
            File.Delete(part);
            have = 0;
        }
        using (var request = new HttpRequestMessage(HttpMethod.Get, online.Url))
        {
            if (have > 0) request.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(have, null);
            foreach (var (name, value) in online.Headers) request.Headers.TryAddWithoutValidation(name, value);
            using var answer = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            answer.CancelAfter(TimeSpan.FromSeconds(30));
            HttpResponseMessage response;
            try
            {
                response = await (online.Headers.Count > 0 ? Net.Direct : Net.Client).SendAsync(request, HttpCompletionOption.ResponseHeadersRead, answer.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (cancel.IsCancellationRequested)
            {
                return null;
            }
            catch (OperationCanceledException e)
            {
                throw new PatchException(Tr.T("The download stopped. Try again."), e);
            }
            using (response)
            {
                if (response.StatusCode == System.Net.HttpStatusCode.OK) have = 0;
                else if (response.StatusCode != System.Net.HttpStatusCode.PartialContent) throw new PatchException(Tr.T("The download answered ") + (int)response.StatusCode);
                var total = online.Size > 0 ? online.Size : have + (response.Content.Headers.ContentLength ?? -1);
                await using var input = await response.Content.ReadAsStreamAsync(cancel).ConfigureAwait(false);
                await using var output = new FileStream(part, have > 0 ? FileMode.Append : FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16);
                var buffer = new byte[1 << 16];
                var done = have;
                for (;;)
                {
                    int n;
                    using (var read = CancellationTokenSource.CreateLinkedTokenSource(cancel))
                    {
                        read.CancelAfter(TimeSpan.FromSeconds(30));
                        try
                        {
                            n = await input.ReadAsync(buffer, read.Token).ConfigureAwait(false);
                        }
                        catch (OperationCanceledException) when (cancel.IsCancellationRequested)
                        {
                            return null;
                        }
                        catch (Exception e) when (e is OperationCanceledException or IOException or HttpRequestException)
                        {
                            throw new PatchException(Tr.T("The download stopped. Try again."), e);
                        }
                    }
                    if (n <= 0) break;
                    await output.WriteAsync(buffer.AsMemory(0, n), cancel).ConfigureAwait(false);
                    done += n;
                    progress(done, total);
                }
            }
        }
        if (online.Size > 0 && new FileInfo(part).Length != online.Size) throw new PatchException(Tr.T("The download stopped. Try again."));
        if (!string.IsNullOrEmpty(online.Sha256) && !online.Sha256.Equals(PatchCatalog.Sha256(part), StringComparison.OrdinalIgnoreCase))
        {
            File.Delete(part);
            throw new PatchException(Tr.T("The download is damaged. Try again."));
        }
        File.Move(part, file, overwrite: true);
        try
        {
            // The list (online list, mod library) names the mod: a package of another id or version is not it.
            var got = ReadPackage(file);
            if (got.Id != online.Id || ModPackage.CompareVersions(got.Version, online.Version) != 0)
            {
                throw new PatchException(Tr.F("The download is %s v%s, not the %s v%s the list names.", got.Id, got.Version, online.Id, online.Version));
            }
            return Install(file, !string.IsNullOrEmpty(online.Sha256));
        }
        finally
        {
            try { File.Delete(file); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
    }

    // --- what each row says ---------------------------------------------------------------------------

    /// <summary>Per mod id, the warnings its row shows (empty: none), from the rules, the manifests and the last build.</summary>
    public Dictionary<string, List<string>> Warnings(Plan plan, TexturePacks? textures)
    {
        var output = new Dictionary<string, List<string>>();
        var names = plan.Entries.ToDictionary(e => e.Mod.Id, e => e.Mod.Name);
        var info = LayerInfo(plan);
        // Before the first Play there is no layer that says it: the rules, and the signatures it will ask for.
        var refused = info != null ? info.Refused
            : ModLayer.Precheck(plan.ApplyOrder, AppVersion, plan.BaseTag,
                                plan.ApplyOrder.Select(m => KeyValuePair.Create(m.Id, SignProblem(m)!)).Where(e => e.Value != null).ToList())
                .ToDictionary(e => e.Key, e => e.Value);
        foreach (var e in plan.Entries)
        {
            var lines = new List<string>();
            var mf = e.Mod.Manifest;
            if (mf.AppMin.Length > 0 && ModPackage.CompareVersions(AppVersion, mf.AppMin) < 0)
            {
                lines.Add(Tr.F("Needs SB3Utage %s or newer.", mf.AppMin));
            }
            else if (e.On && refused.TryGetValue(e.Mod.Id, out var why))
            {
                lines.Add(Tr.T("Off: ") + why);
            }
            lines.AddRange(ModPackage.Later(mf));
            // Its texture pack made for the other base (the Japanese game, or a patch: TextureBase).
            var pack = e.On ? e.Mod.Textures() : null;
            if (pack != null && textures?.ModBaseWarning(mf.TexturesBase, pack) is { } baseWarning) lines.Add(baseWarning);
            output[e.Mod.Id] = lines;
        }
        var overrides = info != null ? info.OverriddenBy : ModLayer.Overrides(plan.ApplyOrder);
        foreach (var (id, by) in overrides)
        {
            if (!output.TryGetValue(id, out var lines)) continue;
            lines.Add(Tr.F("Partly overridden by %s.", string.Join(", ", by.Select(b => names.GetValueOrDefault(b, b)))));
        }
        if (info != null)
        {
            foreach (var id in info.SharedWithPatch.Keys)
            {
                if (output.TryGetValue(id, out var lines)) lines.Add(Tr.T("Changes a part the translation also changes: the mod's is used there."));
            }
        }
        return output;
    }

    /// <summary>Why the layer will refuse this package's signature, or null. A signed package is read whole: asked once per state of the file.</summary>
    private string? SignProblem(ModLayer.Mod mod)
    {
        try
        {
            var file = new FileInfo(mod.PackageFile);
            return _signProblems.GetOrAdd($"{file.FullName}|{file.Length}|{file.LastWriteTimeUtc.Ticks}|{ModSign.Rule(AppVersion)}", _ =>
            {
                try { ModSign.Check(mod.PackageFile, mod.Manifest!, AppVersion, mod.Manifest!.IsReserved109); return null; }
                catch (PatchException e) { return e.Message; }
            });
        }
        catch (IOException) { return null; }  // the layer says it
        catch (UnauthorizedAccessException) { return null; }
    }

    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, string?> _signProblems = new();

    /// <summary>Files a mod changes, for its details ("rom/player/pl008/pl008.arc (3 parts)").</summary>
    public static List<string> DescribeFiles(ModPackage.Manifest manifest) =>
        manifest.Files.Select(t => ModLayer.Display(t.Path) + (t.Arc ? Tr.F(" (%d parts)", t.Ops.Count) : "")).ToList();
}
