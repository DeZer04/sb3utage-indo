using System.Buffers;
using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Runtime;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>A failure to show the player as it is (already in their language).</summary>
public class PatchException : IOException
{
    public PatchException(string message) : base(message) { }
    public PatchException(string message, Exception inner) : base(message, inner) { }
}

/// <summary>What a .patch (or an installed patch's patch.json) says about itself (GamePatch.Info).</summary>
public sealed class PatchInfo
{
    public string Id = "", Name = "", Version = "", Description = "";
    public int Files;
    public long Bytes;            // the game data it writes
    public string XmlName = "S3HJ08.xml";
    public string? Xml;
    public string? File;          // the .patch, when read from one
    public string? UpdateFrom;    // an update (format 3): the version it goes over; null for a whole patch
    public readonly List<string> Removed = new();  // an update: files that version has and this one not
    public int TotalFiles;        // an update: the whole version's count and size, for patch.json
    public long TotalBytes;

    public string Label => Name + (string.IsNullOrEmpty(Version) ? "" : " v" + Version);
}

/// <summary>
/// The translation patches, ported from the Android app's GamePatch.java (tools/u_make_patch.py): a .patch
/// holds, for every game file the translation changes, a VCDIFF against the original disc's file (or the
/// whole file when it is new). Installing reads the originals from the player's own game (the ISO/RVZ in
/// place, or the extracted folder), checks them, and writes the results with the package's Riivolution XML
/// into &lt;data&gt;/Riivolution/&lt;id&gt;; the runtime lays the chosen one over the game (Config.toml
/// overlay_roots). Each patch keeps its own folder, so switching is instant. An install that stops carries on
/// where it was: finished files whose SHA-1 matches are kept. A format 2 patch also carries a texture pack
/// (Textures/), and a format 3 patch is an update over one older version (update_from, removed, totals).
///
/// Format (big-endian): "SB3UPAT1", u32 header length, header JSON, then per file: u16+UTF-8 output path
/// (S3HJ08/... or Textures/...), u16+UTF-8 disc path (empty for a new file), u8 kind (0 VCDIFF, 1 whole),
/// u32 source size, 20-byte source SHA-1, u32 result size, 20-byte result SHA-1, u32 payload length,
/// payload (zlib); then "SB3UEND1" and u32 file count.
/// </summary>
public sealed class PatchStore
{
    public const string Full = "full", Desc = "desc", FullSn = "full-sn";
    /// <summary>A Riivolution package copied by hand into the Riivolution folder (riivolution/, S3HJ08/).</summary>
    public const string Manual = "manual";
    private static readonly byte[] Magic = Encoding.ASCII.GetBytes("SB3UPAT1");
    private static readonly byte[] End = Encoding.ASCII.GetBytes("SB3UEND1");
    private const string Marker = "patch.json";
    /// <summary>Written before an update starts, with the version it goes over: patch.json is gone until it ends.</summary>
    private const string Updating = "updating.txt";
    private static readonly Regex IdPattern = new("^[a-z0-9_-]{1,32}$", RegexOptions.CultureInvariant);

    /// <summary>The Riivolution folder (SB3Utage/Riivolution on Android): one folder per installed patch.</summary>
    public string Dir { get; }

    public PatchStore(string dir) => Dir = dir;

    public static bool ValidId(string id) => IdPattern.IsMatch(id);

    // --- reading a .patch ----------------------------------------------------------------------------

    /// <summary>The header of the .patch at `file`, checked to be whole; thrown when it isn't a patch for this game.</summary>
    public static PatchInfo Read(string file)
    {
        PatchInfo info;
        try
        {
            using var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read);
            var magic = new byte[8];
            stream.ReadExactly(magic);
            // The ISO patches for Dolphin and the Wii (BSR2WII3, release disc-v*) sit next to the app's on the
            // releases page: say which file is which.
            if (Encoding.ASCII.GetString(magic).StartsWith("BSR2WII", StringComparison.Ordinal))
            {
                throw new PatchException(Tr.T("This is the ISO patch for Dolphin and the Wii, not for this launcher. "
                    + "Install the translation from the patch list instead: the launcher downloads it by itself."));
            }
            if (!magic.AsSpan().SequenceEqual(Magic)) throw new PatchException(Tr.T("Not a patch for SB3Utage."));
            var length = ReadInt(stream);
            if (length <= 0 || length > (16 << 20)) throw new PatchException(Tr.T("The patch is damaged."));
            var header = new byte[length];
            stream.ReadExactly(header);
            info = Parse(Encoding.UTF8.GetString(header));
            if (stream.Length < 8 + 4 + (long)length + 12) throw new PatchException(Tr.T("The patch is incomplete. Download it again."));
            stream.Seek(-12, SeekOrigin.End);
            var end = new byte[8];
            stream.ReadExactly(end);
            if (!end.AsSpan().SequenceEqual(End) || ReadInt(stream) != info.Files)
            {
                throw new PatchException(Tr.T("The patch is incomplete. Download it again."));
            }
        }
        catch (EndOfStreamException)
        {
            throw new PatchException(Tr.T("The patch is incomplete. Download it again."));
        }
        info.File = file;
        return info;
    }

    private static PatchInfo Parse(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) throw new PatchException(Tr.T("The patch is damaged."));
            var format = OptInt(o, "format");
            if (format < 1 || format > 3) throw new PatchException(Tr.T("This patch needs a newer SB3Utage."));
            if (OptString(o, "game", "") != GameData.GameId) throw new PatchException(Tr.T("Not a patch for SB3Utage."));
            var info = new PatchInfo { Id = OptString(o, "id", null) ?? throw new PatchException(Tr.T("The patch is damaged.")) };
            if (!ValidId(info.Id) || info.Id == Manual) throw new PatchException(Tr.T("The patch is damaged."));
            info.Name = OptString(o, "name", info.Id)!;
            info.Version = OptString(o, "version", "")!;
            info.Description = OptString(o, "description", "")!;
            info.Files = OptInt(o, "files");
            info.Bytes = OptLong(o, "bytes");
            info.XmlName = OptString(o, "xml_name", "S3HJ08.xml")!;
            info.Xml = OptString(o, "xml", null);
            if (format == 3)
            {
                info.UpdateFrom = OptString(o, "update_from", "")!;
                info.TotalFiles = OptInt(o, "total_files");
                info.TotalBytes = OptLong(o, "total_bytes");
                if (o.TryGetProperty("removed", out var removed) && removed.ValueKind == JsonValueKind.Array)
                {
                    foreach (var item in removed.EnumerateArray())
                    {
                        var path = item.ValueKind == JsonValueKind.String ? item.GetString()! : item.ToString();
                        if (!(path.StartsWith("S3HJ08/", StringComparison.Ordinal) || path.StartsWith("Textures/", StringComparison.Ordinal))
                            || path.Contains("..", StringComparison.Ordinal))
                        {
                            throw new PatchException(Tr.T("The patch is damaged."));
                        }
                        info.Removed.Add(path);
                    }
                }
                if (info.UpdateFrom.Length == 0 || info.TotalFiles <= 0) throw new PatchException(Tr.T("The patch is damaged."));
            }
            return info;
        }
        catch (JsonException)
        {
            throw new PatchException(Tr.T("The patch is damaged."));
        }
    }

    // org.json's opt* coerce numbers and strings into each other; so do these.
    internal static string? OptString(JsonElement o, string name, string? fallback)
    {
        if (!o.TryGetProperty(name, out var v) || v.ValueKind == JsonValueKind.Null) return fallback;
        return v.ValueKind == JsonValueKind.String ? v.GetString() : v.GetRawText();
    }

    internal static long OptLong(JsonElement o, string name)
    {
        if (!o.TryGetProperty(name, out var v)) return 0;
        if (v.ValueKind == JsonValueKind.Number) return v.TryGetInt64(out var l) ? l : (long)v.GetDouble();
        if (v.ValueKind == JsonValueKind.String && double.TryParse(v.GetString(), System.Globalization.NumberStyles.Float,
                System.Globalization.CultureInfo.InvariantCulture, out var d)) return (long)d;
        return 0;
    }

    internal static int OptInt(JsonElement o, string name) => (int)OptLong(o, name);

    private static int ReadInt(Stream stream)
    {
        Span<byte> b = stackalloc byte[4];
        stream.ReadExactly(b);
        return BinaryPrimitives.ReadInt32BigEndian(b);
    }

    // --- installed patches ---------------------------------------------------------------------------

    /// <summary>&lt;Dir&gt;/&lt;id&gt;, where patch `id` is installed (the Riivolution folder itself for a hand-copied package).</summary>
    public string Root(string id) => id == Manual ? Dir : Path.Combine(Dir, id);

    /// <summary>
    /// The texture pack installed with patch `id` (its Textures folder, when the patch is whole and has one), or
    /// null. The game plays it while that patch is on.
    /// </summary>
    public string? Textures(string id)
    {
        if (id.Length == 0 || id == Manual || Installed(id) == null) return null;
        var dir = Path.Combine(Root(id), "Textures");
        return Directory.Exists(dir) && Directory.EnumerateFileSystemEntries(dir).Any() ? dir : null;
    }

    /// <summary>The patch installed as `id` (whole: its marker is written last), or null.</summary>
    public PatchInfo? Installed(string id)
    {
        var root = Root(id);
        if (id == Manual)
        {
            var name = PatchName(root);
            return name == null ? null : new PatchInfo { Id = Manual, Name = name, Version = "" };
        }
        if (!ValidId(id)) return null;
        var marker = Path.Combine(root, Marker);
        if (!File.Exists(marker) || PatchName(root) == null) return null;
        try
        {
            using var document = JsonDocument.Parse(ReadText(marker));
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) return null;
            return new PatchInfo
            {
                Id = id,
                Name = OptString(o, "name", id)!,
                Version = OptString(o, "version", "")!,
                Description = OptString(o, "description", "")!,
                Files = OptInt(o, "files"),
                Bytes = OptLong(o, "bytes"),
            };
        }
        catch (JsonException)
        {
            return null;
        }
    }

    /// <summary>
    /// The version of patch `id` an update can go over: the installed one, or the one an update that stopped half
    /// way was going over (its patch.json is gone until it ends, so it can be carried on). Null: neither.
    /// </summary>
    public string? UpdateBase(string id)
    {
        var installed = Installed(id);
        if (installed != null) return installed.Version;
        if (id == Manual || !ValidId(id)) return null;
        var text = ReadText(Path.Combine(Root(id), Updating)).Trim();
        return text.Length == 0 ? null : text;
    }

    /// <summary>For the log: the patch played, "none", or the id and why it isn't used.</summary>
    public string LogName(string id)
    {
        if (id.Length == 0) return "none";
        var info = Installed(id);
        return info == null ? id + " (not installed)" : info.Label;
    }

    /// <summary>Every installed patch: the folders under the Riivolution folder, then a package copied by hand.</summary>
    public List<PatchInfo> InstalledAll()
    {
        var all = new List<PatchInfo>();
        if (Directory.Exists(Dir))
        {
            var roots = Directory.GetDirectories(Dir);
            Array.Sort(roots, StringComparer.Ordinal);
            foreach (var root in roots)
            {
                var info = Installed(Path.GetFileName(root));
                if (info != null) all.Add(info);
            }
        }
        var manual = Installed(Manual);
        if (manual != null) all.Add(manual);
        return all;
    }

    /// <summary>Patch `id`'s folder and everything in it. A hand-copied package loses only its two folders.</summary>
    public void Remove(string id)
    {
        var root = Root(id);
        if (id == Manual)
        {
            DeleteRecursively(Path.Combine(root, "riivolution"));
            DeleteRecursively(Path.Combine(root, "S3HJ08"));
        }
        else if (ValidId(id))
        {
            DeleteRecursively(root);
        }
    }

    /// <summary>The name of the patch at `root` (its XML's first section), or null when no Riivolution XML is there.</summary>
    public static string? PatchName(string root)
    {
        var dir = Path.Combine(root, "riivolution");
        if (!Directory.Exists(dir)) return null;
        var xmls = Directory.GetFiles(dir).Where(f => f.EndsWith(".xml", StringComparison.OrdinalIgnoreCase)).ToArray();
        if (xmls.Length == 0) return null;
        Array.Sort(xmls, StringComparer.Ordinal);
        try
        {
            var m = Regex.Match(File.ReadAllText(xmls[0], Encoding.UTF8), "<section\\s+name=\"([^\"]+)\"");
            return m.Success ? m.Groups[1].Value : Path.GetFileName(xmls[0]);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return Path.GetFileName(xmls[0]);
        }
    }

    // --- installing ----------------------------------------------------------------------------------

    /// <summary>done bytes, total bytes, files done, files in all.</summary>
    public delegate void Progress(long done, long total, int files, int totalFiles);

    /// <summary>
    /// Installs `info` (read from its .patch) over the player's game (`openOriginals`, opened once the checks pass).
    /// Thrown with what went wrong (in the player's language); returns false when `cancel` was set (the files so
    /// far stay for the next try), true when done. Off the UI thread.
    /// </summary>
    public bool Install(PatchInfo info, Func<IGameFiles> openOriginals, Progress progress, CancellationToken cancel)
    {
        if (info.File == null) throw new ArgumentException("not read from a file", nameof(info));
        var root = Root(info.Id);
        var update = info.UpdateFrom != null;
        if (update && info.UpdateFrom != UpdateBase(info.Id))
        {
            throw new PatchException(Tr.F("This is an update from %1$s %2$s only. Install the whole patch instead.",
                info.Name, info.UpdateFrom));
        }
        Directory.CreateDirectory(root);
        if (update) WriteText(Path.Combine(root, Updating), info.UpdateFrom!);
        // Not whole until the marker is back: the runtime must not use a half-written patch.
        File.Delete(Path.Combine(root, Marker));
        var free = FreeSpace(root);
        if (free >= 0 && free < (update ? info.Bytes : info.Bytes - FolderSize(root)) + (64L << 20))
        {
            throw new PatchException(Tr.F("Not enough space: the patch needs %.1f GB on this drive, %.1f GB is free.",
                info.Bytes / 1e9, free / 1e9));
        }
        using var originals = openOriginals();
        var threads = Math.Max(1, Math.Min(4, Environment.ProcessorCount - 2));
        using var inFlight = new SemaphoreSlim(threads + 1);
        // The memory the files being rebuilt may hold at once, in MiB (Entry.CostMb). A file that needs more
        // than all of it waits until it is the only one.
        var budgetMb = MemoryBudgetMb();
        var memory = new MemoryGate(budgetMb);
        var pool = ArrayPool<byte>.Create(64 << 20, 2);
        // Each file leaves its arrays behind; with much memory installed the collector lets them pile up (a
        // whole install grew to ~1 GB), so it is asked to collect after every 64 MB written.
        long submitted = 0, collectedAt = 0;
        var jobs = new List<Task>();
        var outputs = new HashSet<string>(StringComparer.Ordinal);
        long done = 0;
        var filesDone = 0;
        Exception? failure = null;
        void Fail(Exception e) => Interlocked.CompareExchange(ref failure, e, null);
        try
        {
            using var stream = new FileStream(info.File, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
            stream.Seek(8, SeekOrigin.Begin);
            var headerLength = ReadInt(stream);
            stream.Seek(headerLength, SeekOrigin.Current);
            for (var i = 0; i < info.Files; ++i)
            {
                if (cancel.IsCancellationRequested || Volatile.Read(ref failure) != null) break;
                Entry entry;
                try
                {
                    entry = Entry.Read(stream);
                    if (!(entry.Output.StartsWith("S3HJ08/", StringComparison.Ordinal) || entry.Output.StartsWith("Textures/", StringComparison.Ordinal))
                        || entry.Output.Contains("..", StringComparison.Ordinal))
                    {
                        throw new PatchException(Tr.T("The patch is damaged."));
                    }
                }
                catch (EndOfStreamException)
                {
                    Fail(new PatchException(Tr.T("The patch is incomplete. Download it again.")));
                    break;
                }
                catch (IOException e)
                {
                    Fail(e);  // the jobs still queued skip themselves
                    break;
                }
                outputs.Add(entry.Output);
                submitted += entry.ResultSize;
                if (submitted - collectedAt >= (64 << 20))
                {
                    collectedAt = submitted;
                    // The large arrays of the files done are free but scattered: compacted, the heap gives memory back.
                    GCSettings.LargeObjectHeapCompactionMode = GCLargeObjectHeapCompactionMode.CompactOnce;
                    GC.Collect(2, GCCollectionMode.Forced, blocking: true, compacting: true);
                }
                inFlight.Wait();
                var cost = Math.Min(budgetMb, entry.CostMb());
                memory.Acquire(cost);
                jobs.Add(Task.Run(() =>
                {
                    try
                    {
                        if (Volatile.Read(ref failure) == null && !cancel.IsCancellationRequested)
                        {
                            Apply(entry, root, originals, pool);
                            var bytes = Interlocked.Add(ref done, entry.ResultSize);
                            progress(bytes, info.Bytes, Interlocked.Increment(ref filesDone), info.Files);
                        }
                    }
                    catch (IOException e)
                    {
                        Fail(e);
                    }
                    catch (Exception e) when (e is UnauthorizedAccessException or OutOfMemoryException or InvalidDataException
                                                  or ArgumentException or IndexOutOfRangeException)
                    {
                        Fail(new PatchException(entry.Output + ": " + e.Message, e));
                    }
                    finally
                    {
                        memory.Release(cost);
                        inFlight.Release();
                    }
                }));
            }
        }
        finally
        {
            // Every job ends before the disc closes: they read from it.
            try
            {
                Task.WaitAll(jobs.ToArray());
            }
            catch (AggregateException)
            {
                // its failure is in `failure`
            }
        }
        if (failure != null)
        {
            if (failure is IOException io) throw io;
            throw new PatchException(failure.Message, failure);
        }
        if (cancel.IsCancellationRequested) return false;
        if (update)
        {
            // An update names the files its version dropped; every other one stays.
            foreach (var path in info.Removed) File.Delete(Path.Combine(root, path));
        }
        else
        {
            // Files an older version of this patch wrote and this one no longer has.
            PruneOthers(Path.Combine(root, "S3HJ08"), "S3HJ08", outputs);
            PruneOthers(Path.Combine(root, "Textures"), "Textures", outputs);
        }
        var xmlDir = Path.Combine(root, "riivolution");
        DeleteRecursively(xmlDir);
        Directory.CreateDirectory(xmlDir);
        if (info.Xml == null || info.XmlName.Contains('/') || info.XmlName.Contains('\\') || info.XmlName.Contains(".."))
        {
            throw new PatchException(Tr.T("The patch is damaged."));
        }
        WriteText(Path.Combine(xmlDir, info.XmlName), info.Xml);
        WriteText(Path.Combine(root, Marker), MarkerJson(info, update));
        File.Delete(Path.Combine(root, Updating));
        return true;
    }

    /// <summary>patch.json as the app writes it: org.json's JSONObject.toString(1) on Android.</summary>
    public static string MarkerJson(PatchInfo info, bool update)
    {
        var text = new StringBuilder();
        text.Append("{\n");
        text.Append(" \"id\": ").Append(AndroidJson(info.Id)).Append(",\n");
        text.Append(" \"name\": ").Append(AndroidJson(info.Name)).Append(",\n");
        text.Append(" \"version\": ").Append(AndroidJson(info.Version)).Append(",\n");
        text.Append(" \"description\": ").Append(AndroidJson(info.Description)).Append(",\n");
        text.Append(" \"files\": ").Append(update ? info.TotalFiles : info.Files).Append(",\n");
        text.Append(" \"bytes\": ").Append(update ? info.TotalBytes : info.Bytes).Append('\n');
        text.Append('}');
        return text.ToString();
    }

    /// <summary>A JSON string the way Android's org.json JSONStringer writes it (it escapes '/' too).</summary>
    private static string AndroidJson(string value)
    {
        var text = new StringBuilder(value.Length + 2).Append('"');
        foreach (var c in value)
        {
            switch (c)
            {
                case '"': case '\\': case '/': text.Append('\\').Append(c); break;
                case '\t': text.Append("\\t"); break;
                case '\b': text.Append("\\b"); break;
                case '\n': text.Append("\\n"); break;
                case '\r': text.Append("\\r"); break;
                case '\f': text.Append("\\f"); break;
                default:
                    if (c <= 0x1F) text.Append("\\u").Append(((int)c).ToString("x4"));
                    else text.Append(c);
                    break;
            }
        }
        return text.Append('"').ToString();
    }

    private static void PruneOthers(string dir, string rel, HashSet<string> keep)
    {
        if (!Directory.Exists(dir)) return;
        foreach (var child in Directory.GetFileSystemEntries(dir))
        {
            var path = rel + "/" + Path.GetFileName(child);
            if (Directory.Exists(child))
            {
                PruneOthers(child, path, keep);
                if (!Directory.EnumerateFileSystemEntries(child).Any()) Directory.Delete(child);
            }
            else if (!keep.Contains(path))
            {
                File.Delete(child);
            }
        }
    }

    /// <summary>One game file of a patch.</summary>
    private sealed class Entry
    {
        public string Output = "", DiscPath = "";
        public int Kind;
        public long SourceSize, ResultSize;
        public readonly byte[] SourceSha1 = new byte[20], ResultSha1 = new byte[20];
        public byte[]? Payload;

        /// <summary>Roughly the memory Apply holds for this file, in MiB: its payload, the original, the delta, the result.</summary>
        public int CostMb()
        {
            var bytes = (Payload?.Length ?? 0) + SourceSize + 2 * ResultSize;
            return (int)Math.Max(1, (bytes + (1 << 20) - 1) >> 20);
        }

        public static Entry Read(Stream stream)
        {
            var e = new Entry { Output = Utf(stream), DiscPath = Utf(stream) };
            e.Kind = stream.ReadByte();
            if (e.Kind < 0) throw new EndOfStreamException();
            e.SourceSize = (uint)ReadInt(stream);
            stream.ReadExactly(e.SourceSha1);
            e.ResultSize = (uint)ReadInt(stream);
            stream.ReadExactly(e.ResultSha1);
            long length = (uint)ReadInt(stream);
            if (e.Kind > 1 || e.ResultSize > (256 << 20) || length > (256 << 20)) throw new PatchException(Tr.T("The patch is damaged."));
            e.Payload = new byte[length];
            stream.ReadExactly(e.Payload);
            return e;
        }

        private static string Utf(Stream stream)
        {
            Span<byte> n = stackalloc byte[2];
            stream.ReadExactly(n);
            var bytes = new byte[BinaryPrimitives.ReadUInt16BigEndian(n)];
            stream.ReadExactly(bytes);
            return Encoding.UTF8.GetString(bytes);
        }
    }

    /// <summary>One file: skipped when already there and right, else rebuilt from the original and written.</summary>
    private static void Apply(Entry entry, string root, IGameFiles originals, ArrayPool<byte> pool)
    {
        var output = Path.GetFullPath(Path.Combine(root, entry.Output));
        if (File.Exists(output) && new FileInfo(output).Length == entry.ResultSize && Sha1(output).AsSpan().SequenceEqual(entry.ResultSha1))
        {
            return;  // from an earlier, stopped install
        }
        byte[] result;
        if (entry.Kind == 0)
        {
            // The delta goes into a pooled buffer (it is only read once): less garbage, less memory while installing.
            byte[]? delta = null;
            try
            {
                int deltaLength;
                try
                {
                    deltaLength = InflateToPool(entry.Payload!, pool, out delta);
                }
                catch (IOException e)
                {
                    throw new PatchException(entry.Output + ": " + e.Message, e);
                }
                entry.Payload = null;  // only the inflated copy is needed from here
                var source = originals.Read(entry.DiscPath);
                if (source == null || source.Length != entry.SourceSize || !SHA1.HashData(source).AsSpan().SequenceEqual(entry.SourceSha1))
                {
                    throw new PatchException(Tr.F("Your game's %s isn't the original disc's, so the patch can't be put on it. "
                        + "Use a dump of the original S3HJ08 disc (not one already patched).", entry.DiscPath.Replace("files/", "")));
                }
                try
                {
                    result = Vcdiff.Decode(source, delta, deltaLength, (int)entry.ResultSize);
                }
                catch (IOException e)
                {
                    throw new PatchException(entry.Output + ": " + e.Message, e);
                }
            }
            finally
            {
                if (delta != null) pool.Return(delta);
            }
        }
        else
        {
            try
            {
                result = InflateExact(entry.Payload!, entry.ResultSize);
            }
            catch (IOException e)
            {
                throw new PatchException(entry.Output + ": " + e.Message, e);
            }
            entry.Payload = null;
        }
        if (result.Length != entry.ResultSize || !SHA1.HashData(result).AsSpan().SequenceEqual(entry.ResultSha1))
        {
            throw new PatchException(entry.Output + ": " + Tr.T("The patch is damaged."));
        }
        // A few tries, the folder made again before each (a player's install on Android stopped on a vanished
        // folder; a virus scanner holding the new file open does the same on Windows).
        var dir = Path.GetDirectoryName(output)!;
        Exception? last = null;
        for (var attempt = 0; attempt < 4; ++attempt)
        {
            if (attempt > 0) Thread.Sleep(150 * attempt);
            var temp = output + ".part";
            try
            {
                Directory.CreateDirectory(dir);
                File.WriteAllBytes(temp, result);
                File.Move(temp, output, overwrite: true);
                return;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                last = e;
            }
        }
        throw new PatchException(Tr.T("Couldn't write ") + output + (last != null ? " (" + last.Message + ")" : ""), last!);
    }

    /// <summary>A whole file's payload: exactly `size` bytes, or damaged.</summary>
    private static byte[] InflateExact(byte[] compressed, long size)
    {
        try
        {
            using var zlib = new ZLibStream(new MemoryStream(compressed, writable: false), CompressionMode.Decompress);
            var result = new byte[size];
            if (zlib.ReadAtLeast(result, result.Length, throwOnEndOfStream: false) != result.Length || zlib.ReadByte() >= 0)
            {
                throw new IOException(Tr.T("The patch is damaged."));
            }
            return result;
        }
        catch (InvalidDataException)
        {
            throw new IOException(Tr.T("The patch is damaged."));
        }
    }

    /// <summary>A delta's payload into a buffer from `pool` (returned in `buffer`, to give back); its length.</summary>
    private static int InflateToPool(byte[] compressed, ArrayPool<byte> pool, out byte[] buffer)
    {
        buffer = pool.Rent(Math.Max(1 << 16, compressed.Length * 4));
        try
        {
            using var zlib = new ZLibStream(new MemoryStream(compressed, writable: false), CompressionMode.Decompress);
            var length = 0;
            for (;;)
            {
                if (length == buffer.Length)
                {
                    if (length >= (256 << 20)) throw new IOException(Tr.T("The patch is damaged."));
                    var bigger = pool.Rent(length * 2);
                    Buffer.BlockCopy(buffer, 0, bigger, 0, length);
                    pool.Return(buffer);
                    buffer = bigger;
                }
                var n = zlib.Read(buffer, length, buffer.Length - length);
                if (n <= 0) return length;
                length += n;
            }
        }
        catch (InvalidDataException)
        {
            throw new IOException(Tr.T("The patch is damaged."));
        }
    }

    /// <summary>The SHA-1 of a file, read in pieces: a movie's whole copy is not held for it.</summary>
    private static byte[] Sha1(string file)
    {
        using var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
        return SHA1.HashData(stream);
    }

    /// <summary>
    /// What the files being rebuilt at once may hold, in MiB: 1/64 of the memory, 96 to 192. The largest file (a
    /// movie, ~28 MB) costs about 100; more buys little speed (the disc is read one piece at a time, the threads
    /// only share the decoding) and costs much: the collector's heap grows to about three times this.
    /// </summary>
    private static int MemoryBudgetMb()
    {
        var total = GC.GetGCMemoryInfo().TotalAvailableMemoryBytes;
        var mb = total > 0 ? total / 64 >> 20 : 128;
        return (int)Math.Clamp(mb, 96, 192);
    }

    /// <summary>A counting gate that takes several units at once (Java's Semaphore.acquire(n)).</summary>
    private sealed class MemoryGate
    {
        private readonly object sync = new();
        private int left;
        public MemoryGate(int units) => left = units;

        public void Acquire(int units)
        {
            lock (sync)
            {
                while (left < units) Monitor.Wait(sync);
                left -= units;
            }
        }

        public void Release(int units)
        {
            lock (sync)
            {
                left += units;
                Monitor.PulseAll(sync);
            }
        }
    }

    // --- files ---------------------------------------------------------------------------------------

    internal static long FreeSpace(string path)
    {
        try
        {
            var full = Path.GetFullPath(path);
            var root = Path.GetPathRoot(full);
            return root == null ? -1 : new DriveInfo(root).AvailableFreeSpace;
        }
        catch (Exception e) when (e is IOException or ArgumentException or UnauthorizedAccessException)
        {
            return -1;  // a network share: not checked
        }
    }

    internal static long FolderSize(string dir)
    {
        if (!Directory.Exists(dir)) return 0;
        long total = 0;
        foreach (var file in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
        {
            try
            {
                total += new FileInfo(file).Length;
            }
            catch (IOException)
            {
            }
        }
        return total;
    }

    internal static void DeleteRecursively(string path)
    {
        if (Directory.Exists(path))
        {
            foreach (var file in Directory.EnumerateFiles(path, "*", SearchOption.AllDirectories))
            {
                File.SetAttributes(file, FileAttributes.Normal);  // a read-only file copied by hand
            }
            Directory.Delete(path, recursive: true);
        }
        else if (File.Exists(path))
        {
            File.Delete(path);
        }
    }

    internal static string ReadText(string file)
    {
        try
        {
            if (!File.Exists(file)) return "";
            using var stream = File.OpenRead(file);
            var bytes = new byte[Math.Min(stream.Length, 1 << 20)];
            var read = stream.ReadAtLeast(bytes, bytes.Length, throwOnEndOfStream: false);
            return Encoding.UTF8.GetString(bytes, 0, read);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return "";
        }
    }

    /// <summary>UTF-8 without a byte order mark, as Java's getBytes(UTF_8).</summary>
    internal static void WriteText(string file, string text) =>
        File.WriteAllBytes(file, new UTF8Encoding(false).GetBytes(text));
}
