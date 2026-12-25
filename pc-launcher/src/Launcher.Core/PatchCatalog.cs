using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;

namespace SB3Utage.Launcher;

/// <summary>
/// Where the launcher's patches come from, ported from the Android app's PatchCatalog.java: the online list
/// (patches.json beside the releases) and .patch files on this PC (&lt;data&gt;/Patch, Downloads). One Choice per
/// patch id, in the list's order: Full Patch Indo, Full Indo + Sin-Nohara Textures and Descriptions Only always,
/// any other found after them.
/// </summary>
public sealed class PatchCatalog
{
    /// <summary>
    /// The online list: {"patches":[{"id","name","version","description","url","size","sha256","updates"}],
    /// "patches2":[...]}. patches2 holds the format 2 patches (with textures), which apps before 1.0.4 can't install.
    /// </summary>
    public const string CatalogUrl = "https://raw.githubusercontent.com/DeZer04/sb3utage-indo/main/patches.json";

    /// <summary>One patch in the list: what is installed, what can be downloaded, what is on this PC.</summary>
    public sealed class Choice
    {
        public readonly string Id;
        public string Name, Description;
        public PatchInfo? Installed;
        public PatchInfo? Local;    // a .patch on this PC
        public Online? Online;      // the online list's entry

        public Choice(string id, string name, string description)
        {
            Id = id;
            Name = name;
            Description = description;
        }

        /// <summary>The newest version there is to install (on this PC or online), or null.</summary>
        public string? Newest()
        {
            string? l = Local?.Version, o = Online?.Version;
            if (l == null) return o;
            if (o == null) return l;
            return Net.IsNewer(o, l) ? o : l;
        }

        /// <summary>Something newer than what is installed (or anything, when nothing is).</summary>
        public bool Installable()
        {
            var newest = Newest();
            return newest != null && (Installed == null || Net.IsNewer(newest, Installed.Version));
        }
    }

    public sealed class Online
    {
        public string Version = "", Url = "";
        public string? Sha256;
        public long Size;
        public string? From;  // an update: the version it goes over
        /// <summary>Small updates to this version (tools/u_patch_update.py), each from one older version.</summary>
        public readonly List<Online> Updates = new();
    }

    private readonly PatchStore store;
    /// <summary>Where downloads go and .patch files are looked for first (SB3Utage/Patch on Android).</summary>
    public string DownloadDir { get; }

    public PatchCatalog(PatchStore store, string downloadDir)
    {
        this.store = store;
        DownloadDir = downloadDir;
    }

    /// <summary>The list as known without the network: installed patches and .patch files on this PC.</summary>
    public List<Choice> Local()
    {
        var choices = new List<Choice>
        {
            new(PatchStore.Full, "Full Patch Indo", Tr.T("The whole game in Indonesian: menus, story, items and descriptions.")),
            new(PatchStore.FullSn, Tr.T("Full Indo + Sin-Nohara Textures"),
                Tr.T("Full Patch Indo with Sin-Nohara's texture mod: their menus and titles where they made them, "
                     + "Full Patch Indo everywhere else.")),
            new(PatchStore.Desc, Tr.T("Descriptions Only"),
                Tr.T("Only the descriptions are in Indonesian; the rest of the game stays Japanese.")),
        };
        foreach (var file in PatchFiles())
        {
            try
            {
                var info = PatchStore.Read(file);
                if (info.UpdateFrom != null) continue;  // an update is not a patch of its own (Download gets it)
                var choice = Find(choices, info.Id, info.Name, info.Description);
                if (choice.Local == null || Net.IsNewer(info.Version, choice.Local.Version)) choice.Local = info;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                // not a patch, or not whole yet (still downloading)
            }
        }
        foreach (var info in store.InstalledAll())
        {
            var about = info.Id == PatchStore.Manual ? Tr.T("Copied by hand into the Riivolution folder.") : info.Description;
            Find(choices, info.Id, info.Name, about).Installed = info;
        }
        return choices;
    }

    private static Choice Find(List<Choice> choices, string id, string name, string description)
    {
        var choice = choices.FirstOrDefault(c => c.Id == id);
        if (choice == null)
        {
            choice = new Choice(id, name, description);
            choices.Add(choice);
        }
        return choice;
    }

    /// <summary>The .patch files in the download folder and Windows' Downloads (not their subfolders).</summary>
    public List<string> PatchFiles()
    {
        var files = new List<string>();
        foreach (var dir in new[] { DownloadDir, DownloadsFolder() })
        {
            if (string.IsNullOrEmpty(dir) || !Directory.Exists(dir)) continue;
            try
            {
                files.AddRange(Directory.GetFiles(dir, "*.patch").Where(f => f.EndsWith(".patch", StringComparison.OrdinalIgnoreCase)));
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
            }
        }
        return files;
    }

    /// <summary>The online list's text (network), or null when there is none yet (404). Thrown when it can't be reached.</summary>
    public static async Task<string?> FetchOnline(CancellationToken cancel = default)
    {
        var url = Environment.GetEnvironmentVariable("SB3UTAGE_PATCH_CATALOG");
        return await Net.GetText(string.IsNullOrEmpty(url) ? CatalogUrl : url, null, cancel).ConfigureAwait(false);
    }

    /// <summary>
    /// A mod in the online list (the Android app's PatchCatalog.OnlineMod): "mods": [{"id", "name", "version", "author",
    /// "description", "url", "size", "sha256", "app_min", "preview"}].
    /// </summary>
    public sealed class OnlineMod
    {
        public string Id = "", Name = "", Version = "", Author = "", Description = "", Url = "", AppMin = "";
        public string? Sha256, Preview;
        public long Size;
        /// <summary>A mod only the app may fetch: the list that gives its link (ModLibrary.AppLink).</summary>
        public string? AppOnlyIndex;
        /// <summary>Sent with the download, which is then never redirected.</summary>
        public readonly Dictionary<string, string> Headers = new();
    }

    /// <summary>The online list's mods (FetchOnline's text): none when it has none or can't be read.</summary>
    public static List<OnlineMod> Mods(string? json)
    {
        var mods = new List<OnlineMod>();
        if (json == null) return mods;
        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("mods", out var list) || list.ValueKind != JsonValueKind.Array)
            {
                return mods;
            }
            foreach (var o in list.EnumerateArray())
            {
                if (o.ValueKind != JsonValueKind.Object || !o.TryGetProperty("url", out _) || !o.TryGetProperty("version", out _)) continue;
                var m = new OnlineMod { Id = PatchStore.OptString(o, "id", "")! };
                if (!ModPackage.ValidId(m.Id)) continue;
                m.Name = PatchStore.OptString(o, "name", m.Id)!;
                m.Version = PatchStore.OptString(o, "version", "")!;
                m.Author = PatchStore.OptString(o, "author", "")!;
                m.Description = PatchStore.OptString(o, "description", "")!;
                m.Url = PatchStore.OptString(o, "url", "")!;
                m.Size = PatchStore.OptLong(o, "size");
                m.Sha256 = PatchStore.OptString(o, "sha256", null);
                m.AppMin = PatchStore.OptString(o, "app_min", "")!;
                m.Preview = PatchStore.OptString(o, "preview", null);
                mods.Add(m);
            }
        }
        catch (JsonException)
        {
            // a list this version can't read: the mods on this PC still show
        }
        return mods;
    }

    /// <summary>Adds the online list's entries (FetchOnline's text) to `choices`; a list that can't be read adds nothing.</summary>
    public static void Merge(List<Choice> choices, string? json)
    {
        if (json == null) return;
        try
        {
            using var document = JsonDocument.Parse(json);
            var list = document.RootElement;
            if (list.ValueKind != JsonValueKind.Object || !list.TryGetProperty("patches", out var patches)) return;
            Merge(choices, patches);
            if (list.TryGetProperty("patches2", out var more)) Merge(choices, more);
        }
        catch (JsonException)
        {
            // a list this version can't read: the patches on this PC still show
        }
    }

    private static void Merge(List<Choice> choices, JsonElement patches)
    {
        if (patches.ValueKind != JsonValueKind.Array) return;
        foreach (var p in patches.EnumerateArray())
        {
            // org.json stops at the first entry it can't read; so does this.
            if (p.ValueKind != JsonValueKind.Object) return;
            var id = PatchStore.OptString(p, "id", null);
            var version = PatchStore.OptString(p, "version", null);
            var url = PatchStore.OptString(p, "url", null);
            if (id == null || version == null || url == null) return;
            if (!PatchStore.ValidId(id) || id == PatchStore.Manual) continue;
            var choice = choices.FirstOrDefault(c => c.Id == id);
            if (choice == null)
            {
                choice = new Choice(id, PatchStore.OptString(p, "name", id)!, PatchStore.OptString(p, "description", "")!);
                choices.Add(choice);
            }
            if (p.TryGetProperty("name", out _)) choice.Name = PatchStore.OptString(p, "name", choice.Name)!;
            if (p.TryGetProperty("description", out _)) choice.Description = PatchStore.OptString(p, "description", choice.Description)!;
            var online = new Online
            {
                Version = version,
                Url = url,
                Size = PatchStore.OptLong(p, "size"),
                Sha256 = PatchStore.OptString(p, "sha256", null),
            };
            // "updates": [{"from", "url", "size", "sha256"}]: apps before 1.0.6.2 ignore it and take the whole patch.
            if (p.TryGetProperty("updates", out var updates) && updates.ValueKind == JsonValueKind.Array)
            {
                foreach (var up in updates.EnumerateArray())
                {
                    if (up.ValueKind != JsonValueKind.Object) continue;
                    var from = PatchStore.OptString(up, "from", null);
                    var updateUrl = PatchStore.OptString(up, "url", null);
                    if (from == null || updateUrl == null) continue;
                    online.Updates.Add(new Online
                    {
                        Version = online.Version,
                        From = from,
                        Url = updateUrl,
                        Size = PatchStore.OptLong(up, "size"),
                        Sha256 = PatchStore.OptString(up, "sha256", null),
                    });
                }
            }
            choice.Online = online;
        }
    }

    /// <summary>
    /// What a download of `choice` fetches: the small update when the online list has one from the version on this
    /// PC (installed, or the one an update that stopped half way was going over), else the whole patch. Null:
    /// nothing online.
    /// </summary>
    public Online? Source(Choice choice)
    {
        var online = choice.Online;
        if (online == null) return null;
        var @base = store.UpdateBase(choice.Id);
        if (@base != null)
        {
            foreach (var update in online.Updates) if (update.From == @base) return update;
        }
        return online;
    }

    /// <summary>
    /// Downloads `choice`'s online patch to the download folder (going on from a stopped download), checks it and
    /// returns it read. Null when `cancel` was set.
    /// </summary>
    public async Task<PatchInfo?> Download(Choice choice, Action<long, long> progress, CancellationToken cancel)
    {
        var online = Source(choice) ?? throw new PatchException(Tr.T("Not available yet"));
        Directory.CreateDirectory(DownloadDir);
        var version = online.Version + (online.From != null ? "-from-" + online.From : "");
        var safe = new string(version.Select(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '_' or '-' ? c : '_').ToArray());
        var file = Path.Combine(DownloadDir, "sb3utage-" + choice.Id + "-" + safe + ".patch");
        var part = file + ".part";
        var free = PatchStore.FreeSpace(DownloadDir);
        var have = File.Exists(part) ? new FileInfo(part).Length : 0;
        if (online.Size > 0 && free >= 0 && free < online.Size - have + (32L << 20))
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
            using var answer = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            answer.CancelAfter(TimeSpan.FromSeconds(30));
            HttpResponseMessage response;
            try
            {
                response = await Net.Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, answer.Token).ConfigureAwait(false);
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
                if (response.StatusCode == System.Net.HttpStatusCode.OK)
                {
                    have = 0;  // the server sends it from the start
                }
                else if (response.StatusCode != System.Net.HttpStatusCode.PartialContent)
                {
                    throw new PatchException(Tr.T("The download answered ") + (int)response.StatusCode);
                }
                var total = online.Size > 0 ? online.Size : have + (response.Content.Headers.ContentLength ?? -1);
                await using var input = await response.Content.ReadAsStreamAsync(cancel).ConfigureAwait(false);
                await using var output = new FileStream(part, have > 0 ? FileMode.Append : FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16);
                var buffer = new byte[1 << 16];
                var done = have;
                var lastReport = Environment.TickCount64;
                for (;;)
                {
                    int n;
                    // A stalled connection ends the download after 30 s without a byte (the app's read timeout: 15 s).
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
                    if (Environment.TickCount64 - lastReport >= 100)
                    {
                        lastReport = Environment.TickCount64;
                        progress(done, total);
                    }
                }
                progress(done, total);
            }
        }
        if (online.Size > 0 && new FileInfo(part).Length != online.Size) throw new PatchException(Tr.T("The download stopped. Try again."));
        if (!string.IsNullOrEmpty(online.Sha256) && !online.Sha256.Equals(Sha256(part), StringComparison.OrdinalIgnoreCase))
        {
            File.Delete(part);
            throw new PatchException(Tr.T("The download is damaged. Try again."));
        }
        File.Move(part, file, overwrite: true);
        return PatchStore.Read(file);
    }

    /// <summary>
    /// Whether the .patch on this PC can stand in for the online list's file: anything but the same version can, the
    /// same version only when it is that file (size and SHA-256). A copy downloaded some other way can come out
    /// damaged in the middle with both ends whole. Reads the whole file.
    /// </summary>
    public static bool MatchesOnline(Choice choice)
    {
        var online = choice.Online;
        if (online == null || choice.Local?.File == null || string.IsNullOrEmpty(online.Sha256) || online.Version != choice.Local.Version)
        {
            return true;
        }
        var file = choice.Local.File;
        if (online.Size > 0 && new FileInfo(file).Length != online.Size) return false;
        return online.Sha256.Equals(Sha256(file), StringComparison.OrdinalIgnoreCase);
    }

    public static string Sha256(string file)
    {
        using var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
        return Convert.ToHexString(SHA256.HashData(stream)).ToLowerInvariant();
    }

    /// <summary>A downloaded .patch (in the download folder) once it is installed: the installed copy is what counts.</summary>
    public bool IsDownload(string? file) =>
        file != null && string.Equals(Path.GetDirectoryName(Path.GetFullPath(file)), Path.GetFullPath(DownloadDir), StringComparison.OrdinalIgnoreCase)
        && Path.GetFileName(file).StartsWith("sb3utage-", StringComparison.Ordinal);

    // --- Windows' Downloads folder -------------------------------------------------------------------

    private static readonly Guid DownloadsId = new("374DE290-123F-4565-9164-39C4925E467B");

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int SHGetKnownFolderPath(in Guid id, uint flags, IntPtr token, out IntPtr path);

    public static string? DownloadsFolder()
    {
        try
        {
            if (SHGetKnownFolderPath(DownloadsId, 0, IntPtr.Zero, out var raw) == 0 && raw != IntPtr.Zero)
            {
                try
                {
                    return Marshal.PtrToStringUni(raw);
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
        var profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        return string.IsNullOrEmpty(profile) ? null : Path.Combine(profile, "Downloads");
    }
}
