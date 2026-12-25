using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace SB3Utage.Launcher;

/// <summary>
/// The desktop Mod Studio's live preview: SB3UtageLauncher.exe --live &lt;session&gt; [--live-parent &lt;pid&gt;] runs the game
/// with the studio's unsaved mod on top of the player's game and patch, in a profile of its own, and keeps the game up
/// to date while the modder works. No window: the studio talks to it through the session folder, which it made.
///
/// The session folder (the studio's; nothing outside it and the profile is written):
///   session.json   the studio's settings: {"protocol":1, "profile":"&lt;folder&gt;", "copy_saves":true, "lang":"id"}
///   requests\      the studio's asks, done in name order and deleted: &lt;name&gt;.sb3umod (play this package from now on,
///                  merged the way Play merges mods), stop (end the game and the session)
///   textures\      the studio's live texture pack (PNGs with Dolphin names), first of the packs the game plays
///   live\          the game's BASARA_LIVE_DIR (runtime live_preview.cpp): cmd\ (the studio writes "op=textures" there
///                  itself; this launcher "op=files"), result\, status.txt, and gen\&lt;n&gt;\ (the merged files, the first
///                  one an overlay root from the start, the later ones swapped in while playing)
///   launcher.json  this launcher's state for the studio; launcher.log
///
/// The player's things stay as they are: the game runs with its own data folder (the profile: Config.toml from the
/// player's with the session's paths, a fresh copy of the player's saves when copy_saves, its own shader cache), never
/// the player's, and the player's installed mods are not played. At the end (the game closed, a stop request, the
/// studio gone) the game is ended and live\, requests\ and textures\ are deleted; the profile stays for the next time.
/// </summary>
public sealed class LiveSession : IDisposable
{
    public const int Protocol = 1;
    private const string ProfileMarker = ".sb3u-live-profile";
    private const long MaxSavesBytes = 512L << 20;

    private readonly GameSetup setup;
    private readonly string session, live, requests, textures, statusFile, logFile;
    private readonly int parentPid;
    private string profile = "";
    private bool copySaves = true;
    private IGameFiles? originals;
    private ModLayer.Files? patchFiles;
    private string baseTag = "jp", patchLabel = "";
    private Process? game;
    private int generation;
    // The game's view of each file the session changed: its content (sha-256) and the host file it reads.
    private readonly Dictionary<string, string> current = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string> pointer = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string> baseSha = new(StringComparer.Ordinal);
    // Sent to the game and not answered yet: command name -> the game's view before it, of the files it swaps (put back
    // for a file the game refused, which it still reads from where it did).
    private readonly Dictionary<string, Dictionary<string, (string? Sha, string? Host)>> waiting = new(StringComparer.Ordinal);
    private readonly Status status = new();

    private sealed class Status
    {
        public string State = "starting", Message = "", Request = "", Result = "";
        public List<string> Failed = new();
        public List<string> Files = new();
        public int Applied;
    }

    private LiveSession(GameSetup setup, string session, int parentPid)
    {
        this.setup = setup;
        this.session = session;
        this.parentPid = parentPid;
        live = Path.Combine(session, "live");
        requests = Path.Combine(session, "requests");
        textures = Path.Combine(session, "textures");
        statusFile = Path.Combine(session, "launcher.json");
        logFile = Path.Combine(session, "launcher.log");
    }

    /// <summary>The live session in `sessionDir` from start to end; the exit code (0: the game ran and ended).</summary>
    public static int Run(GameSetup setup, string sessionDir, int parentPid)
    {
        var dir = Path.GetFullPath(sessionDir);
        if (!Directory.Exists(dir) || !File.Exists(Path.Combine(dir, "session.json"))) return 2;  // not a studio's session
        using var s = new LiveSession(setup, dir, parentPid);
        try
        {
            s.Start();
            s.Loop();
            return 0;
        }
        catch (OperationCanceledException)
        {
            s.Log("stopped before the game started");
            return 0;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or ArgumentException
                                      or JsonException or InvalidOperationException or System.ComponentModel.Win32Exception)
        {
            s.Log("failed: " + e);
            s.status.State = "failed";
            s.status.Message = e.Message;
            s.WriteStatus();
            return 1;
        }
        finally
        {
            s.End();
        }
    }

    /// <summary>session.json's language ("id" or "en"), for Tr before the session starts; null when it has none.</summary>
    public static Tr.Language? Language(string sessionDir)
    {
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(Path.Combine(sessionDir, "session.json")));
            return PatchStore.OptString(doc.RootElement, "lang", null) switch
            {
                "id" => Tr.Language.Indonesian,
                "en" => Tr.Language.English,
                _ => null,
            };
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    // --- starting ------------------------------------------------------------------------------------------

    private void Start()
    {
        Log("live session " + session + " (launcher " + Net.Version + ", parent " + parentPid + ")");
        ReadSettings();
        WriteStatus();
        var problem = setup.LaunchProblem();
        if (problem != null) throw new PatchException(problem);
        if (!RuntimeLayout.SupportsLivePreview(setup.Layout.GameExe!))
        {
            throw new PatchException(Tr.T("This SB3Utage.exe has no live preview for Mod Studio. Update SB3Utage for PC."));
        }
        foreach (var d in new[] { live, requests, textures, Path.Combine(live, "cmd"), Path.Combine(live, "result") }) Directory.CreateDirectory(d);

        var (root, _) = setup.EffectiveGame();
        originals = GameData.OpenFiles(root!);
        var patch = setup.ActivePatch();
        if (patch != null)
        {
            patchFiles = ModLayer.RiivolutionFiles(setup.Patches.Root(patch.Id));
            baseTag = ModLayer.BaseTag(patch.Id, patch.Version);
            patchLabel = patch.Name + " " + patch.Version;
        }
        Log("game " + root + ", base " + baseTag);

        // The studio's mod as it was when it asked for the game: the first layer, an overlay root from the start. A mod
        // that can't be merged leaves the game without it (the studio shows why).
        string? first = null;
        var package = NextRequest(out var stop);
        if (stop) throw new OperationCanceledException();
        if (package != null && package.EndsWith(".none", StringComparison.Ordinal))
        {
            TryDeleteFile(package);
        }
        else if (package != null)
        {
            status.State = "building";
            WriteStatus();
            try
            {
                var layer = Merge(package, out var refusal);
                if (layer == null) status.Message = refusal ?? "";
                else if (Changes(layer).Count > 0) first = layer;
            }
            catch (Exception e) when (e is IOException or InvalidDataException or UnauthorizedAccessException)
            {
                Log("first merge failed: " + e);
                status.Message = e.Message;
            }
        }
        PrepareProfile(first, root!);
        LaunchGame();
    }

    private void ReadSettings()
    {
        using var doc = JsonDocument.Parse(File.ReadAllText(Path.Combine(session, "session.json")));
        var r = doc.RootElement;
        var asked = PatchStore.OptString(r, "profile", null);
        copySaves = !(r.TryGetProperty("copy_saves", out var c) && c.ValueKind == JsonValueKind.False);
        profile = Path.GetFullPath(string.IsNullOrWhiteSpace(asked) ? Path.Combine(session, "profile") : asked);
        // Never the player's own data folder, nor a folder around or inside it, nor someone else's folder.
        var data = Path.TrimEndingDirectorySeparator(Path.GetFullPath(setup.Layout.DataDir));
        var p = Path.TrimEndingDirectorySeparator(profile);
        if (Inside(p, data) || Inside(data, p)) throw new PatchException(Tr.T("The preview profile can't be the game's data folder."));
        if (Directory.Exists(p) && Directory.EnumerateFileSystemEntries(p).Any() && !File.Exists(Path.Combine(p, ProfileMarker)))
        {
            throw new PatchException(Tr.F("%s isn't empty and isn't a preview profile.", p));
        }
    }

    private static bool Inside(string path, string dir) =>
        string.Equals(path, dir, StringComparison.OrdinalIgnoreCase) ||
        path.StartsWith(dir + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);

    /// <summary>The profile's Config.toml (the player's, with the session's paths) and a fresh copy of the player's saves.</summary>
    private void PrepareProfile(string? firstLayer, string gameRoot)
    {
        Directory.CreateDirectory(profile);
        File.WriteAllText(Path.Combine(profile, ProfileMarker), "SB3Utage Mod Studio live preview profile: the game's data while previewing a mod.\r\n");
        var player = File.Exists(setup.Layout.ConfigPath) ? ConfigToml.Load(setup.Layout.ConfigPath) : null;
        var configPath = Path.Combine(profile, RuntimeLayout.ConfigFileName);
        ConfigToml.WriteAllText(configPath, player?.ToString() ?? "");
        var config = ConfigToml.Load(configPath);

        if (copySaves)
        {
            var nandRoot = player?.GetString("paths", "nand_root");
            var playerNand = string.IsNullOrWhiteSpace(nandRoot) ? Path.Combine(setup.Layout.DataDir, "NAND")
                : Path.GetFullPath(Path.Combine(setup.Layout.DataDir, nandRoot));
            CopySaves(playerNand, Path.Combine(profile, "NAND"));
            CopySaves(Path.Combine(setup.Layout.DataDir, "Saves"), Path.Combine(profile, "Saves"));
        }
        config.Remove("paths", "nand_root");
        config.Set("paths", "dvd_root", ConfigToml.Quote(Path.GetFullPath(gameRoot)));
        var roots = new List<string>();
        if (firstLayer != null) roots.Add(firstLayer);
        var patch = setup.ActivePatch();
        if (patch != null) roots.Add(Path.GetFullPath(setup.Patches.Root(patch.Id)));
        // The player's own roots (not the launcher's patch folders or mod layers), made absolute: they were relative to
        // the player's Config.toml.
        foreach (var r in player?.GetStringList("paths", "overlay_roots") ?? new List<string>())
        {
            string full;
            try { full = Path.GetFullPath(Path.Combine(setup.Layout.DataDir, r)); }
            catch (Exception e) when (e is ArgumentException or NotSupportedException or PathTooLongException) { continue; }
            if (Inside(full, Path.GetFullPath(setup.Layout.PatchDir)) || setup.Mods.LayerDirs.Any(dir => Inside(full, Path.GetFullPath(dir)))) continue;
            roots.Add(full);
        }
        if (roots.Count > 0) config.Set("paths", "overlay_roots", ConfigToml.QuoteList(roots));
        else config.Remove("paths", "overlay_roots");
        config.Set("video", "texture_replacements", "true");
        config.Set("video", "texture_dumps", "false");
        // In a window beside the studio, whatever the player plays in.
        config.Set("video", "display_mode", ConfigToml.Quote("windowed"));
        config.Set("network", "enabled", "false");
        config.Set("discord", "enabled", "false");
        config.Save();
        Log("profile " + profile + (copySaves ? " (saves copied)" : "") + ", roots: " + string.Join(" | ", roots));
    }

    /// <summary>`from` copied to `to` (replacing it), when it is there and not too large; the player's copy is only read.</summary>
    private void CopySaves(string from, string to)
    {
        ModLayer.TryDelete(to);
        if (!Directory.Exists(from)) return;
        var files = Directory.EnumerateFiles(from, "*", SearchOption.AllDirectories).ToList();
        var bytes = files.Sum(f => new FileInfo(f).Length);
        if (bytes > MaxSavesBytes)
        {
            Log("saves not copied: " + from + " holds " + (bytes >> 20) + " MB");
            return;
        }
        foreach (var file in files)
        {
            var target = Path.Combine(to, Path.GetRelativePath(from, file));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target, overwrite: true);
        }
        Log("saves copied: " + from + " (" + files.Count + " files)");
    }

    private void LaunchGame()
    {
        var exe = setup.Layout.GameExe!;
        var start = new ProcessStartInfo(exe) { UseShellExecute = false, WorkingDirectory = Path.GetDirectoryName(exe)! };
        // Async disc reads (1.0.9, BASARA_DVD_ASYNC=1) would read on another thread while a swap is made: off here.
        foreach (var name in new[] { "BASARA_TEXTURE_PACKS", "BASARA_LIVE_DIR", "AURORA_TEXTURE_WATCH", "BASARA_DVD_ASYNC" }) start.Environment.Remove(name);
        start.Environment[RuntimeLayout.DataDirVariable] = profile;
        start.Environment["BASARA_LIVE_DIR"] = live;
        // The studio's pack first, then what the player plays: their own folder when it is on, the patch's textures.
        var packs = new List<TextureNames.Layer> { new(textures, TextureNames.Kind.ModFile, "Mod Studio") };
        if (setup.Textures.PlayerTexturesOn()) packs.Add(new TextureNames.Layer(setup.Layout.TextureDir, TextureNames.Kind.Folder, "player"));
        if (setup.Textures.PatchLayer() is { } patchPack) packs.Add(patchPack);
        start.Environment["BASARA_TEXTURE_PACKS"] = TextureNames.EnvValue(packs);
        var patch = setup.ActivePatch();
        start.Environment["BASARA_STATE_PATCH"] = (patch == null ? "none" : patch.Id + " " + (patch.Version.Length > 0 ? patch.Version : "?")) + "+live";
        start.Environment["SB3UTAGE_LANG"] = Tr.Current == Tr.Language.Indonesian ? "id" : "en";
        if (UpdateCheck.InstalledVersion(setup.Layout) is { } version) start.Environment["BASARA_APP_VERSION"] = version;
        start.Environment["BASARA_DAMAGED_FILE_NOTE"] = Path.Combine(profile, "damaged-file.txt");
        game = Process.Start(start) ?? throw new PatchException(Tr.T("The game didn't start."));
        Log("game started, pid " + game.Id);
        status.State = "running";
        WriteStatus();
    }

    // --- while the game runs -------------------------------------------------------------------------------

    private void Loop()
    {
        var lastParentCheck = DateTime.UtcNow;
        while (true)
        {
            if (game!.HasExited)
            {
                Log("game ended, exit code " + game.ExitCode);
                status.State = "ended";
                return;
            }
            if (parentPid > 0 && (DateTime.UtcNow - lastParentCheck).TotalSeconds >= 2)
            {
                lastParentCheck = DateTime.UtcNow;
                if (!ProcessAlive(parentPid))
                {
                    Log("the studio is gone: ending the game");
                    status.State = "ended";
                    return;
                }
            }
            var package = NextRequest(out var stop);
            if (stop)
            {
                Log("stop asked");
                status.State = "ended";
                return;
            }
            if (package != null) Apply(package);
            TakeResults();
            Thread.Sleep(200);
        }
    }

    private static bool ProcessAlive(int pid)
    {
        try
        {
            using var p = Process.GetProcessById(pid);
            return !p.HasExited;
        }
        catch (Exception e) when (e is ArgumentException or InvalidOperationException or System.ComponentModel.Win32Exception)
        {
            return false;
        }
    }

    /// <summary>
    /// The newest state asked for (older ones are dropped: only the last counts): a package (.sb3umod), or a .none (the
    /// mod changes no file now); null when none waits.
    /// </summary>
    private string? NextRequest(out bool stop)
    {
        stop = File.Exists(Path.Combine(requests, "stop"));
        if (stop || !Directory.Exists(requests)) return null;
        var asked = Directory.GetFiles(requests).Where(f => f.EndsWith(".sb3umod", StringComparison.OrdinalIgnoreCase) || f.EndsWith(".none", StringComparison.OrdinalIgnoreCase))
            .OrderBy(f => Path.GetFileName(f), StringComparer.Ordinal).ToList();
        if (asked.Count == 0) return null;
        for (var i = 0; i < asked.Count - 1; ++i) TryDeleteFile(asked[i]);
        var file = asked[^1];
        // The studio writes "<name>.sb3umod.part" and renames it: a .sb3umod is whole. Moved aside so the next can come.
        var taken = Path.Combine(live, "request-" + generation.ToString("D4") + Path.GetExtension(file).ToLowerInvariant());
        File.Move(file, taken, overwrite: true);
        status.Request = Path.GetFileNameWithoutExtension(file);
        return taken;
    }

    private void Apply(string package)
    {
        status.State = "applying";
        status.Message = "";
        WriteStatus();
        string? layer, refusal = null;
        try
        {
            layer = package.EndsWith(".none", StringComparison.Ordinal) ? NoFiles(package) : Merge(package, out refusal);
            if (layer == null)
            {
                status.State = "running";
                status.Message = refusal ?? Tr.T("The mod could not be put on your game.");
                WriteStatus();
                return;
            }
        }
        catch (Exception e) when (e is IOException or InvalidDataException or UnauthorizedAccessException)
        {
            Log("merge failed: " + e);
            status.State = "running";
            status.Message = e.Message;
            WriteStatus();
            return;
        }
        var before = new Dictionary<string, (string? Sha, string? Host)>(StringComparer.Ordinal);
        var changed = Changes(layer, before);
        if (changed.Count == 0)
        {
            status.State = "running";
            status.Result = "same";
            status.Files.Clear();
            status.Failed.Clear();
            WriteStatus();
            return;
        }
        var name = "l" + generation.ToString("D4");
        var text = new StringBuilder("op=files\n");
        foreach (var (path, host) in changed)
        {
            text.Append("file=/").Append(path).Append('|').Append(Path.GetRelativePath(live, host).Replace('\\', '/')).Append('\n');
        }
        WriteCommand(name, text.ToString());
        waiting[name] = before;
        Log(name + ": " + changed.Count + " file(s) sent: " + string.Join(", ", changed.Select(c => c.Path)));
        status.State = "waiting";
        WriteStatus();
    }

    /// <summary>An empty layer (the mod changes no file now): the files earlier layers changed go back.</summary>
    private string NoFiles(string request)
    {
        TryDeleteFile(request);
        var dir = Path.Combine(live, "gen", generation.ToString("D4"), "none");
        ++generation;
        Directory.CreateDirectory(dir);
        Log("no files asked: earlier layers' files go back");
        return dir;
    }

    /// <summary>
    /// The package merged onto the player's game and patch into live\gen\&lt;n&gt; (as Play merges mods); the layer's folder,
    /// or null with why when the mod was refused.
    /// </summary>
    private string? Merge(string package, out string? refusal)
    {
        refusal = null;
        var manifest = ModStore.ReadPackage(package);
        string sha;
        using (var stream = File.OpenRead(package)) sha = ModLayer.Hex(SHA256.HashData(stream));
        var mod = new ModLayer.Mod(manifest.Id, manifest.Version, sha, package, manifest);
        var dir = Path.Combine(live, "gen", generation.ToString("D4"));
        ++generation;
        ModLayer.Files disc = p => originals!.Read("files/" + p);
        var extra = new Dictionary<string, string> { ["live"] = "mod studio" };
        var result = ModLayer.Build(dir, disc, patchFiles, new[] { mod }, baseTag, setup.Mods.AppVersion, extra, null, CancellationToken.None)!;
        TryDeleteFile(package);
        if (result.Refused.Count > 0)
        {
            refusal = string.Join("; ", result.RefusedOrder.Select(id => result.Refused[id]));
            Log("refused: " + refusal);
            return null;
        }
        Log("merged " + manifest.Id + " " + manifest.Version + ": " + result.Files.Count + " file(s) in " + dir);
        return Path.Combine(dir, result.Key);
    }

    /// <summary>
    /// What the game must read anew after `layer`: its files whose content differs from what the game reads now, and
    /// the files an earlier layer changed that this one leaves out (back to the patch's or the disc's, written into
    /// the layer as a copy). The game's view is updated as if they were swapped.
    /// </summary>
    private List<(string Path, string Host)> Changes(string layer, Dictionary<string, (string? Sha, string? Host)>? before = null)
    {
        var info = ModLayer.ReadInfo(layer);
        var files = info?.Files ?? new List<string>();
        var output = new List<(string, string)>();
        void Point(string path, string sha, string host)
        {
            before?.TryAdd(path, (current.GetValueOrDefault(path), pointer.GetValueOrDefault(path)));
            current[path] = sha;
            pointer[path] = host;
            output.Add((path, host));
        }
        foreach (var path in files)
        {
            var host = LayerFile(layer, path);
            var sha = Sha256(File.ReadAllBytes(host));
            if (current.TryGetValue(path, out var had) && had == sha) continue;
            Point(path, sha, host);
        }
        foreach (var path in current.Keys.Except(files).ToList())
        {
            var bytes = patchFiles?.Invoke(path) ?? originals!.Read("files/" + path);
            if (bytes == null) continue;
            if (!baseSha.TryGetValue(path, out var original)) baseSha[path] = original = Sha256(bytes);
            if (current[path] == original) continue;
            var host = LayerFile(layer, path);
            Directory.CreateDirectory(Path.GetDirectoryName(host)!);
            File.WriteAllBytes(host, bytes);
            Point(path, original, host);
        }
        return output;
    }

    private static string LayerFile(string layer, string path) =>
        Path.Combine(layer, ModLayer.Folder, ModLayer.Display(path).Replace('/', Path.DirectorySeparatorChar));

    private static string Sha256(byte[] bytes) => ModLayer.Hex(SHA256.HashData(bytes));

    private void WriteCommand(string name, string text)
    {
        var dir = Path.Combine(live, "cmd");
        Directory.CreateDirectory(dir);
        var temp = Path.Combine(dir, name + ".tmp");
        File.WriteAllText(temp, text, new UTF8Encoding(false));
        File.Move(temp, Path.Combine(dir, name + ".cmd"), overwrite: true);
    }

    /// <summary>The game's answers to the file swaps sent: shown to the studio, then the old layers' files freed.</summary>
    private void TakeResults()
    {
        foreach (var name in waiting.Keys.ToList())
        {
            var file = Path.Combine(live, "result", name + ".txt");
            if (!File.Exists(file)) continue;
            string text;
            try { text = File.ReadAllText(file); }
            catch (IOException) { continue; }
            var before = waiting[name];
            waiting.Remove(name);
            TryDeleteFile(file);
            status.Files.Clear();
            status.Failed.Clear();
            foreach (var line in text.Split('\n').Select(l => l.TrimEnd('\r')))
            {
                if (line.StartsWith("ok=", StringComparison.Ordinal)) status.Files.Add(line[3..]);
                else if (line.StartsWith("fail=", StringComparison.Ordinal))
                {
                    status.Failed.Add(line[5..]);
                    var path = line[5..].Split('|')[0].TrimStart('/');
                    if (!before.TryGetValue(path, out var was)) continue;
                    if (was.Sha == null) current.Remove(path); else current[path] = was.Sha;
                    if (was.Host == null) pointer.Remove(path); else pointer[path] = was.Host;
                }
            }
            status.Applied++;
            status.Result = status.Failed.Count == 0 ? "swapped" : "partly";
            Log(name + ": " + status.Files.Count + " swapped, " + status.Failed.Count + " failed" +
                (status.Failed.Count > 0 ? " (" + string.Join("; ", status.Failed) + ")" : ""));
        }
        if (waiting.Count == 0 && status.State == "waiting")
        {
            status.State = "running";
            WriteStatus();
            FreeOldLayers();
        }
    }

    /// <summary>
    /// Deletes the merged files the game no longer reads: every layer's game files but the ones it points at now (the
    /// first layer's too: the game indexed that overlay root at its start, and a swapped file is read from its new
    /// place). The layers' XML and layer.json stay.
    /// </summary>
    private void FreeOldLayers()
    {
        var gens = Path.Combine(live, "gen");
        if (!Directory.Exists(gens)) return;
        var keep = new HashSet<string>(pointer.Values.Select(Path.GetFullPath), StringComparer.OrdinalIgnoreCase);
        var freed = 0;
        foreach (var file in Directory.EnumerateFiles(gens, "*", SearchOption.AllDirectories).ToList())
        {
            var full = Path.GetFullPath(file);
            if (keep.Contains(full) || !full.Contains(Path.DirectorySeparatorChar + ModLayer.Folder + Path.DirectorySeparatorChar)) continue;
            TryDeleteFile(file);
            ++freed;
        }
        if (freed > 0) Log("freed " + freed + " old layer file(s)");
    }

    // --- the end -------------------------------------------------------------------------------------------

    private void End()
    {
        try
        {
            if (game != null && !game.HasExited)
            {
                Log("ending the game");
                game.Kill(entireProcessTree: true);
                game.WaitForExit(10000);
            }
        }
        catch (Exception e) when (e is InvalidOperationException or System.ComponentModel.Win32Exception or NotSupportedException)
        {
            Log("could not end the game: " + e.Message);
        }
        originals?.Dispose();
        originals = null;
        foreach (var d in new[] { live, requests, textures }) ModLayer.TryDelete(d);
        if (status.State != "failed") status.State = "ended";
        WriteStatus();
        Log("session ended");
    }

    public void Dispose()
    {
        originals?.Dispose();
        game?.Dispose();
    }

    // --- the studio's view ---------------------------------------------------------------------------------

    private void WriteStatus()
    {
        static string Q(string s) => ModPackage.Quote(s);
        static string L(IEnumerable<string> items) => "[" + string.Join(", ", items.Select(Q)) + "]";
        var s = new StringBuilder("{\n");
        s.Append(" \"protocol\": ").Append(Protocol).Append(",\n");
        s.Append(" \"state\": ").Append(Q(status.State)).Append(",\n");
        s.Append(" \"message\": ").Append(Q(status.Message)).Append(",\n");
        s.Append(" \"launcher_pid\": ").Append(Environment.ProcessId).Append(",\n");
        s.Append(" \"game_pid\": ").Append(GamePid()).Append(",\n");
        s.Append(" \"base\": ").Append(Q(baseTag)).Append(",\n");
        s.Append(" \"patch\": ").Append(Q(patchLabel)).Append(",\n");
        s.Append(" \"profile\": ").Append(Q(profile)).Append(",\n");
        s.Append(" \"request\": ").Append(Q(status.Request)).Append(",\n");
        s.Append(" \"applied\": ").Append(status.Applied).Append(",\n");
        s.Append(" \"result\": ").Append(Q(status.Result)).Append(",\n");
        s.Append(" \"files\": ").Append(L(status.Files)).Append(",\n");
        s.Append(" \"failed\": ").Append(L(status.Failed)).Append(",\n");
        s.Append(" \"updated\": ").Append(Q(DateTime.UtcNow.ToString("o"))).Append("\n}\n");
        try
        {
            var temp = statusFile + ".tmp";
            File.WriteAllText(temp, s.ToString(), new UTF8Encoding(false));
            File.Move(temp, statusFile, overwrite: true);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // the studio reads it at the next change
        }
    }

    private int GamePid()
    {
        try { return game != null && !game.HasExited ? game.Id : 0; }
        catch (InvalidOperationException) { return 0; }
    }

    private void Log(string line)
    {
        try { File.AppendAllText(logFile, DateTime.Now.ToString("HH:mm:ss.fff") + " " + line + "\r\n"); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    private static void TryDeleteFile(string file)
    {
        try { File.Delete(file); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
}
