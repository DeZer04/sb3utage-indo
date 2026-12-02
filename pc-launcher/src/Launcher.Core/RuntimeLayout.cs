using System.Runtime.InteropServices;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// Where the PC game keeps its things, worked out the way the runtime does (runtime/include/runtime_config.h):
/// the program (SB3Utage.exe, or WiiCompiled.exe as a build names it) beside the launcher; its user data in
/// &lt;root&gt;/UserData when a portable.txt is found from the program's folder up to 4 levels above it, else in
/// Documents\SB3Utage (the pc/release build) or Documents\BasaraSaveData (builds before it). Config.toml,
/// NAND, Cache and Logs live there; the launcher adds Riivolution\ (installed patches), Patch\ (downloads) and
/// launcher.json, as SB3Utage/ on an Android phone.
/// </summary>
public sealed class RuntimeLayout
{
    public const string ConfigFileName = "Config.toml";
    public const string PortableMarker = "portable.txt";
    public const string ReleaseDataName = "SB3Utage";
    public const string OlderDataName = "BasaraSaveData";
    private const int PortableSearchDepth = 4;

    /// <summary>The game's program, or null when none is beside the launcher.</summary>
    public string? GameExe { get; }
    /// <summary>The installation folder (the program's, or the one above a "compat" build's).</summary>
    public string InstallDir { get; }
    /// <summary>The portable root (holding portable.txt), or null for a normal installation.</summary>
    public string? PortableRoot { get; }
    /// <summary>Config.toml, NAND, Cache, Logs, and the launcher's Riivolution, Patch and launcher.json.</summary>
    public string DataDir { get; }
    /// <summary>How DataDir was chosen, for the log and the About text.</summary>
    public string DataDirReason { get; }

    public string ConfigPath => Path.Combine(DataDir, ConfigFileName);
    public string PatchDir => Path.Combine(DataDir, "Riivolution");
    public string DownloadDir => Path.Combine(DataDir, "Patch");
    public string LogsDir => Path.Combine(DataDir, "Logs");
    public string SettingsPath => Path.Combine(DataDir, "launcher.json");
    /// <summary>The runtime's own texture folder (aurora: &lt;userPath&gt;/texture_replacements).</summary>
    public string TextureDir => Path.Combine(DataDir, "texture_replacements");
    /// <summary>True for Documents\SB3Utage, the release layout (pc/release), false for Documents\BasaraSaveData.</summary>
    public bool ReleaseLayout { get; }

    private RuntimeLayout(string? gameExe, string installDir, string? portableRoot, string dataDir, string reason, bool release)
    {
        GameExe = gameExe;
        InstallDir = installDir;
        PortableRoot = portableRoot;
        DataDir = dataDir;
        DataDirReason = reason;
        ReleaseLayout = release;
    }

    /// <summary>
    /// The layout for the program beside the launcher (`launcherDir`), or `gameExe` when given (--game-exe), and
    /// `dataDir` when given (--data-dir: the player's choice wins over what is worked out).
    /// </summary>
    public static RuntimeLayout Find(string launcherDir, string? gameExe = null, string? dataDir = null)
    {
        gameExe ??= new[] { "SB3Utage.exe", "WiiCompiled.exe" }.Select(n => Path.Combine(launcherDir, n)).FirstOrDefault(File.Exists);
        if (gameExe != null) gameExe = Path.GetFullPath(gameExe);
        var programDir = gameExe != null ? Path.GetDirectoryName(gameExe)! : Path.GetFullPath(launcherDir);
        var installDir = InstallationDirectory(programDir);
        var portable = FindPortableRoot(installDir);
        if (!string.IsNullOrEmpty(dataDir))
        {
            return new RuntimeLayout(gameExe, installDir, portable, Path.GetFullPath(dataDir), "--data-dir",
                !Path.GetFileName(Path.TrimEndingDirectorySeparator(dataDir)).Equals(OlderDataName, StringComparison.OrdinalIgnoreCase));
        }
        if (portable != null)
        {
            return new RuntimeLayout(gameExe, installDir, portable, Path.Combine(portable, "UserData"),
                "portable (" + Path.Combine(portable, PortableMarker) + ")", gameExe == null || !UsesOlderDataName(gameExe));
        }
        var documents = DocumentsFolder();
        var release = gameExe == null || !UsesOlderDataName(gameExe);
        var name = release ? ReleaseDataName : OlderDataName;
        return new RuntimeLayout(gameExe, installDir, null, Path.Combine(documents, name),
            release ? "Documents (release build)" : "Documents (a build before pc/release: BasaraSaveData)", release);
    }

    /// <summary>NSMBW's compat rule: a "compat" folder whose parent has dsp_coef.bin is not the installation.</summary>
    private static string InstallationDirectory(string programDir)
    {
        var parent = Path.GetDirectoryName(programDir);
        if (Path.GetFileName(programDir) == "compat" && parent != null && File.Exists(Path.Combine(parent, "dsp_coef.bin")))
        {
            return parent;
        }
        return programDir;
    }

    /// <summary>The folder holding portable.txt from `start` up to 4 levels above it (not NSMBW's old release marker).</summary>
    private static string? FindPortableRoot(string start)
    {
        var current = start;
        for (var level = 0; level <= PortableSearchDepth; ++level)
        {
            var marker = Path.Combine(current, PortableMarker);
            if (File.Exists(marker) && !IsReleasedNsmbwMarker(marker)) return current;
            var parent = Path.GetDirectoryName(current);
            if (string.IsNullOrEmpty(parent) || parent == current) break;
            current = parent;
        }
        return null;
    }

    private static bool IsReleasedNsmbwMarker(string marker)
    {
        try
        {
            using var reader = new StreamReader(marker);
            var line = reader.ReadLine() ?? "";
            return line.StartsWith("Keep this file: settings, saves and caches stay in the UserData", StringComparison.Ordinal);
        }
        catch (IOException)
        {
            return false;
        }
    }

    /// <summary>
    /// Whether the program keeps its settings in Documents\BasaraSaveData (builds before pc/release), told from its
    /// own read-only data: L"BasaraSaveData" is the folder name there, and nowhere in a release build.
    /// </summary>
    public static bool UsesOlderDataName(string exe)
    {
        var needle = Encoding.Unicode.GetBytes(OlderDataName + "\0");
        try
        {
            using var stream = new FileStream(exe, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 1 << 16);
            foreach (var (offset, size) in ReadOnlySections(stream))
            {
                if (Contains(stream, offset, size, needle)) return true;
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
        return false;
    }

    /// <summary>The file ranges of a PE image's .rdata (where wide string literals are), or the whole file.</summary>
    private static List<(long Offset, long Size)> ReadOnlySections(FileStream stream)
    {
        var all = new List<(long, long)> { (0, stream.Length) };
        var head = new byte[4096];
        stream.Position = 0;
        if (stream.ReadAtLeast(head, head.Length, throwOnEndOfStream: false) < 0x40 || head[0] != 'M' || head[1] != 'Z') return all;
        var pe = BitConverter.ToInt32(head, 0x3C);
        if (pe <= 0 || pe + 24 > head.Length || head[pe] != 'P' || head[pe + 1] != 'E') return all;
        int sections = BitConverter.ToUInt16(head, pe + 6), optional = BitConverter.ToUInt16(head, pe + 20);
        var table = pe + 24 + optional;
        var found = new List<(long, long)>();
        for (var i = 0; i < sections && table + (i + 1) * 40 <= head.Length; ++i)
        {
            var at = table + i * 40;
            var name = Encoding.ASCII.GetString(head, at, 8).TrimEnd('\0');
            var rawSize = BitConverter.ToUInt32(head, at + 16);
            var rawOffset = BitConverter.ToUInt32(head, at + 20);
            if (name == ".rdata" && rawSize > 0) found.Add((rawOffset, rawSize));
        }
        return found.Count > 0 ? found : all;
    }

    private static bool Contains(FileStream stream, long offset, long size, byte[] needle)
    {
        var buffer = new byte[(4 << 20) + needle.Length];
        var keep = 0;
        stream.Position = offset;
        var left = size;
        while (left > 0)
        {
            var want = (int)Math.Min(left, buffer.Length - keep);
            var got = stream.ReadAtLeast(buffer.AsSpan(keep, want), want, throwOnEndOfStream: false);
            if (got <= 0) break;
            left -= got;
            var span = buffer.AsSpan(0, keep + got);
            if (span.IndexOf(needle) >= 0) return true;
            keep = Math.Min(needle.Length - 1, span.Length);
            span[^keep..].CopyTo(buffer);
        }
        return false;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int SHGetKnownFolderPath(in Guid id, uint flags, IntPtr token, out IntPtr path);

    /// <summary>Documents, as the runtime asks for it (FOLDERID_Documents, made when missing).</summary>
    private static string DocumentsFolder()
    {
        var documentsId = new Guid("FDD39AD0-238F-46AF-ADB4-6C85480369C7");
        try
        {
            if (SHGetKnownFolderPath(documentsId, 0x00008000 /* KF_FLAG_CREATE */, IntPtr.Zero, out var raw) == 0 && raw != IntPtr.Zero)
            {
                try
                {
                    return Marshal.PtrToStringUni(raw)!;
                }
                finally
                {
                    Marshal.FreeCoTaskMem(raw);
                }
            }
        }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException)
        {
        }
        return Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
    }

    // --- the game the runtime will read -------------------------------------------------------------

    /// <summary>
    /// A game beside the program ("game" folder, or game.iso / game.rvz): the runtime plays it whatever Config.toml
    /// names (game_folder.cpp). Null when there is none it can play.
    /// </summary>
    public string? BesideGame()
    {
        foreach (var name in GameData.BesideNames)
        {
            var found = GameData.Find(Path.Combine(InstallDir, name));
            if (found != null && GameData.Problem(found) == null) return found;
        }
        return null;
    }

    // --- first start -------------------------------------------------------------------------------

    /// <summary>
    /// What the runtime does before it reads Config.toml for the first time, done before the launcher writes it:
    /// Documents\... takes over the newest earlier user data (AdoptEarlierUserData; Logs stay behind), then a
    /// missing Config.toml gets the runtime's own first-start text (EnsureConfigFile).
    /// </summary>
    public void PrepareConfig()
    {
        Directory.CreateDirectory(DataDir);
        if (PortableRoot == null) AdoptEarlierUserData();
        if (!File.Exists(ConfigPath)) ConfigToml.WriteAllText(ConfigPath, DefaultConfig(ReleaseLayout));
    }

    private void AdoptEarlierUserData()
    {
        if (File.Exists(ConfigPath)) return;
        var candidates = new List<string> { Path.Combine(InstallDir, "UserData") };
        var parent = Path.GetDirectoryName(InstallDir);
        if (parent != null && Directory.Exists(parent))
        {
            try
            {
                foreach (var dir in Directory.GetDirectories(parent))
                {
                    if (string.Equals(dir, InstallDir, StringComparison.OrdinalIgnoreCase)) continue;
                    // The release build takes only other SB3Utage versions' data, not other ports'.
                    if (ReleaseLayout && !Path.GetFileName(dir).StartsWith("sb3utage", StringComparison.OrdinalIgnoreCase)) continue;
                    candidates.Add(Path.Combine(dir, "UserData"));
                }
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
            }
        }
        if (!ReleaseLayout)
        {
            candidates.Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "WiiCompiled"));
        }
        string? newest = null;
        var newestTime = DateTime.MinValue;
        foreach (var candidate in candidates)
        {
            var config = Path.Combine(candidate, ConfigFileName);
            if (!File.Exists(config)) continue;
            var time = File.GetLastWriteTimeUtc(config);
            if (newest == null || time > newestTime)
            {
                newest = candidate;
                newestTime = time;
            }
        }
        if (newest == null) return;
        CopySkippingExisting(newest, DataDir, top: true);
    }

    private static void CopySkippingExisting(string from, string to, bool top)
    {
        Directory.CreateDirectory(to);
        foreach (var entry in Directory.GetFileSystemEntries(from))
        {
            var name = Path.GetFileName(entry);
            if (top && name == "Logs") continue;
            var target = Path.Combine(to, name);
            try
            {
                if (Directory.Exists(entry)) CopySkippingExisting(entry, target, top: false);
                else if (!File.Exists(target)) File.Copy(entry, target);
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                // as std::filesystem::copy with an error_code: what can't be copied is left
            }
        }
    }

    /// <summary>The runtime's first-start Config.toml (EnsureConfigFile; pc/release: Discord off by default).</summary>
    public static string DefaultConfig(bool release) =>
        "# WiiCompiled user configuration\n"
        + "# paths.dvd_root is your Sengoku Basara 3 Utage (S3HJ08), extracted with\n"
        + "# Dolphin's Extract Entire Disc. The game asks for it at first start.\n\n"
        + "[video]\n"
        + "widescreen = true\n"
        + "force_16_9 = false\n"
        + "resolution_multiplier = 1.0\n"
        + "frame_interpolation_fps = 0\n"
        + "display_mode = \"windowed\"\n"
        + "graphics_api = \"auto\"\n"
        + "skip_unready_pipelines = true\n"
        + "disable_copy_filter = true\n"
        + "show_fps = false\n"
        + "# Dolphin-style custom textures. When enabled, the renderer indexes\n"
        + "# texture_replacements/ next to this file at startup and substitutes\n"
        + "# any tex1_<W>x<H>_<hash>[_<tlut hash>]_<format>.dds or .png it finds\n"
        + "# there for the matching game texture. texture_dumps writes every\n"
        + "# unmatched texture to Cache/texture_dumps under the name a\n"
        + "# replacement would need. Both are read once, at startup.\n"
        + "texture_replacements = false\n"
        + "texture_dumps = false\n\n"
        + "[audio]\n"
        + "volume = 1.0\n"
        + "music_volume = 1.0\n"
        + "sound_effects_volume = 1.0\n"
        + "ui_volume = 1.0\n"
        + "voices_volume = 1.0\n"
        + "muted = false\n"
        + "attenuate_music_when_media_plays = false\n"
        + "# Runs the AX/DSP voice mix on its own thread, joined before the\n"
        + "# guest can observe it. Set to false to mix inline on the guest\n"
        + "# thread exactly as the runtime did before.\n"
        + "mix_worker = true\n\n"
        + "[network]\n"
        + "enabled = true\n\n"
        + "[discord]\n"
        + "# Rich Presence talks only to a locally-running Discord client.\n"
        + "# Retro Rewind supplies its official app ID automatically. Set this\n"
        + (release
            ? "# to a Discord application ID of your own to show it (SB3Utage has none yet).\n" + "enabled = false\n"
            : "# to WiiCompiled's Discord application ID for basic base-game presence.\n" + "enabled = true\n")
        + "# client_id = \"123456789012345678\"\n\n"
        + "[paths]\n"
        + "# dvd_root = \"D:\\\\Games\\\\Basara\"\n"
        + "# nand_root = \"D:\\\\WiiNand\"\n"
        + "# retro_rewind_root = \"D:\\\\RetroRewind\\\\RetroRewind6\"\n"
        + "# overlay_roots = [\"D:\\\\RetroRewind\"]\n";
}
