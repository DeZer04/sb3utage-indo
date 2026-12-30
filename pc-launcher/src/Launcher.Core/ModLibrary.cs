using System.Net;
using System.Reflection;
using System.Text.Json;

namespace SB3Utage.Launcher;

/// <summary>
/// The mod library (server/modlib/FORMAT.md in the Android branch): an index.json of mods on a web server, each a
/// content-addressed .sb3umod with its SHA-256 and preview (the Android app's ModLibrary). Where it is, in this order:
/// SB3UTAGE_MOD_LIBRARY, the build's ModLibrary property (a test build: AssemblyMetadata "ModLibrary"), the online
/// list's "mods_library". Without any, the library shows the online list's own "mods". A download goes through
/// ModStore.Download (size and SHA-256 checked, then the normal install).
/// </summary>
public static class ModLibrary
{
    public const int FormatVersion = 1;
    private const long IndexLimit = 8L << 20, PreviewLimit = 1L << 20;

    public sealed class Entry
    {
        public string Id = "", Name = "", Version = "", Author = "", Description = "", Url = "", Sha256 = "", AppMin = "", License = "";
        public string Updated = "", Added = "";
        public string? Preview;
        public long Size;
        public bool BasesAny = true, HasTextures;
        public List<string> Tested = new(), TexturesBase = new(), Requires = new(), Conflicts = new(), Tags = new(), Characters = new(), Touches = new();
        public List<Version> Versions = new();
        /// <summary>The package's format_version ("package_format"; 1 when the list doesn't say).</summary>
        public int Format = 1;
        /// <summary>The newest version, when it asks for a newer SB3Utage and this entry stands for an older one that plays here (Older); else null.</summary>
        public Version? Newest;
        /// <summary>Only an app may fetch it (FORMAT.md, access `app`), with a short-lived link from the list at AppOnlyIndex (LoadEarly).</summary>
        public bool AppOnly;
        public string? AppOnlyIndex;
        /// <summary>The same for a mod that is open to everybody ("app_url" in the place of "url"): no code, the launcher says that it is one.</summary>
        public bool FromApp;
        /// <summary>Early access: only a member's list has it (LoadEarly).</summary>
        public bool Early;
        /// <summary>When an early access mod opens to everybody by itself (Unix ms, the server's clock); 0: not said.</summary>
        public long Opens;
        /// <summary>A character of the project's that is still to come: nobody gets a file of it yet, members neither.</summary>
        public bool Announced;
        /// <summary>What the server says about when, one line for the player; "" for nothing.</summary>
        public string Note = "";
        /// <summary>One of Listing.Soon: no version, no file.</summary>
        public bool Closed => Version.Length == 0;

        /// <summary>What ModStore.Download takes: the online list's mod fields.</summary>
        public PatchCatalog.OnlineMod Online()
        {
            var m = new PatchCatalog.OnlineMod
            {
                Id = Id, Name = Name, Version = Version, Author = Author, Description = Description, Url = Url, Size = Size,
                Sha256 = Sha256, AppMin = AppMin, Preview = Preview, AppOnlyIndex = AppOnlyIndex,
            };
            if (FromApp) m.Headers["X-App-Only"] = "1";
            return m;
        }

        public string Haystack() => string.Join(" ", new[] { Name, Id, Author, Description, Early ? "early access" : "" }.Concat(Tags).Concat(Characters)).ToLowerInvariant();
    }

    public sealed class Version : ModVersions.One
    {
        public string Date = "", Notes = "";
        /// <summary>As Entry.FromApp.</summary>
        public bool FromApp;
    }

    public sealed class Listing
    {
        public readonly List<Entry> Mods = new();
        /// <summary>The index URL, or null: the online list's mods.</summary>
        public string? Source;
        public string Title = "";
        public DateTime? Fetched;
        /// <summary>The server couldn't be reached: a saved copy shows.</summary>
        public bool Stale;
        public string? Error;
        /// <summary>Why the early access mods aren't in it, although a code is saved.</summary>
        public string? EarlyError;
        /// <summary>
        /// What isn't open yet (FORMAT.md, `soon`): early access mods with a day, for who isn't a member, and characters that are
        /// announced. Name, words and picture, no file or version.
        /// </summary>
        public readonly List<Entry> Soon = new();
        /// <summary>The server's time (Unix ms) at TickCount64 0, from its answer; 0: it didn't answer.</summary>
        public long Clock;

        /// <summary>The server's time (Unix ms), whatever this PC's clock says; 0 when it is not known.</summary>
        public long Now => Clock == 0 ? 0 : Clock + Environment.TickCount64;
    }

    /// <summary>"2027-01-08T12:00:00Z" in Unix ms; 0 when it isn't a time.</summary>
    public static long Time(string utc) =>
        DateTimeOffset.TryParseExact(utc, new[] { "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss.FFFFFFF'Z'" }, System.Globalization.CultureInfo.InvariantCulture,
            System.Globalization.DateTimeStyles.AssumeUniversal, out var time) ? Math.Max(0, time.ToUnixTimeMilliseconds()) : 0;

    /// <summary>When an early access mod opens to everybody, for the player. `now`: Listing.Now; `day`: `opens` in the player's own words.</summary>
    public static string OpensLine(long opens, long now, string day)
    {
        if (now <= 0) return Tr.F("Open to everybody from %s", day);
        if (opens <= now) return Tr.T("Open to everybody now. Refresh the list.");
        var hours = (opens - now + 3_599_999) / 3_600_000;
        if (hours >= 36) return Tr.F("Opens to everybody in %1$d days (%2$s)", (long)Math.Floor(hours / 24.0 + 0.5), day);
        if (hours > 2) return Tr.F("Opens to everybody in %1$d hours (%2$s)", hours, day);
        return Tr.F("Opens to everybody in less than 2 hours (%s)", day);
    }

    /// <summary>The same for `e` of `listing`, in this PC's time zone; "" when it isn't said. An announced one without a day, or whose day is over: "Coming soon".</summary>
    public static string OpensLine(Entry e, Listing? listing)
    {
        var now = listing?.Now ?? 0;
        if (e.Announced && (e.Opens == 0 || (now > 0 && e.Opens <= now))) return Tr.T("Coming soon");
        if (e.Opens == 0) return "";
        var culture = System.Globalization.CultureInfo.GetCultureInfo(Tr.Current == Tr.Language.Indonesian ? "id-ID" : "en-GB");
        return OpensLine(e.Opens, now, DateTimeOffset.FromUnixTimeMilliseconds(e.Opens).LocalDateTime.ToString("d MMM yyyy HH':'mm", culture));
    }

    // --- where -------------------------------------------------------------------------------------------

    /// <summary>The library set in this build (AssemblyMetadata "ModLibrary"), or "".</summary>
    public static string BuiltIn =>
        typeof(ModLibrary).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>().FirstOrDefault(a => a.Key == "ModLibrary")?.Value ?? "";

    /// <summary>The index URL (…/index.json), or null when the library is set nowhere.</summary>
    public static string? IndexUrl(string? catalogJson)
    {
        var url = Environment.GetEnvironmentVariable("SB3UTAGE_MOD_LIBRARY") ?? "";
        if (url.Length == 0) url = BuiltIn;
        if (url.Length == 0 && catalogJson != null)
        {
            try
            {
                using var doc = JsonDocument.Parse(catalogJson);
                if (doc.RootElement.ValueKind == JsonValueKind.Object && doc.RootElement.TryGetProperty("mods_library", out var v) &&
                    v.ValueKind == JsonValueKind.String)
                {
                    url = v.GetString() ?? "";
                }
            }
            catch (JsonException)
            {
                url = "";
            }
        }
        url = url.Trim();
        if (url.Length == 0 || !(url.StartsWith("https://", StringComparison.Ordinal) || url.StartsWith("http://", StringComparison.Ordinal))) return null;
        return url.EndsWith(".json", StringComparison.Ordinal) ? url : url + (url.EndsWith('/') ? "" : "/") + "index.json";
    }

    // --- reading -------------------------------------------------------------------------------------------

    /// <summary>
    /// The library (network). A saved copy in `cacheDir` answers when the server can't be reached or says it is
    /// unchanged (ETag). Never thrown: a listing with Error and no mods when there is nothing to show. `app`: this SB3Utage's
    /// version (ModStore.AppVersion); with it a mod whose newest version is for a later one stands for the newest that plays here.
    /// </summary>
    public static async Task<Listing> Load(string cacheDir, string? catalogJson, CancellationToken cancel = default, EarlyAccess? member = null, string app = "")
    {
        var url = IndexUrl(catalogJson);
        var listing = new Listing();
        if (url == null)
        {
            foreach (var m in PatchCatalog.Mods(catalogJson)) listing.Mods.Add(FromOnline(m));
            listing.Fetched = DateTime.Now;
            return listing;
        }
        listing.Source = url;
        Directory.CreateDirectory(cacheDir);
        var saved = Path.Combine(cacheDir, "index.json");
        var meta = Path.Combine(cacheDir, "index.meta");
        string? etag = null, savedUrl = null;
        DateTime? savedAt = null;
        try
        {
            var lines = File.ReadAllLines(meta);
            savedUrl = lines[0];
            etag = lines.Length > 1 && lines[1].Length > 0 ? lines[1] : null;
            if (lines.Length > 2 && long.TryParse(lines[2], out var ticks)) savedAt = new DateTime(ticks, DateTimeKind.Local);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or IndexOutOfRangeException)
        {
            // nothing saved
        }
        var haveSaved = url == savedUrl && File.Exists(saved);
        string? text = null;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, url);
            request.Headers.Accept.ParseAdd("application/json");
            if (haveSaved && etag != null) request.Headers.TryAddWithoutValidation("If-None-Match", etag);
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            timeout.CancelAfter(TimeSpan.FromSeconds(30));
            using var response = await Net.Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
            if (response.Headers.Date is { } date) listing.Clock = date.ToUnixTimeMilliseconds() - Environment.TickCount64;
            if (response.StatusCode == HttpStatusCode.NotModified && haveSaved)
            {
                text = await File.ReadAllTextAsync(saved, cancel).ConfigureAwait(false);
                savedAt = DateTime.Now;
                await File.WriteAllTextAsync(meta, url + "\n" + etag + "\n" + savedAt.Value.Ticks, cancel).ConfigureAwait(false);
            }
            else if (response.StatusCode == HttpStatusCode.OK)
            {
                if (response.Content.Headers.ContentLength > IndexLimit) throw new IOException(Tr.T("The mod library sent too much."));
                var bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false);
                if (bytes.Length > IndexLimit) throw new IOException(Tr.T("The mod library sent too much."));
                text = System.Text.Encoding.UTF8.GetString(bytes);
                Parse(text, url, new Listing());  // thrown when it isn't a library: not saved then
                await File.WriteAllTextAsync(saved, text, cancel).ConfigureAwait(false);
                savedAt = DateTime.Now;
                var tag = response.Headers.ETag?.ToString() ?? "";
                await File.WriteAllTextAsync(meta, url + "\n" + tag + "\n" + savedAt.Value.Ticks, cancel).ConfigureAwait(false);
            }
            else
            {
                throw new IOException(Tr.T("The mod library answered ") + (int)response.StatusCode);
            }
        }
        catch (Exception e) when (e is IOException or HttpRequestException or OperationCanceledException or JsonException or UnauthorizedAccessException)
        {
            listing.Error = e.Message;
            text = null;
            if (haveSaved)
            {
                try
                {
                    text = await File.ReadAllTextAsync(saved, CancellationToken.None).ConfigureAwait(false);
                    listing.Stale = true;
                }
                catch (IOException)
                {
                    text = null;
                }
            }
        }
        if (text == null) return listing;
        try
        {
            Parse(text, url, listing, app);
            listing.Fetched = savedAt;
        }
        catch (Exception e) when (e is JsonException or IOException)
        {
            listing.Mods.Clear();
            listing.Soon.Clear();
            listing.Error = e.Message;
        }
        if (member != null) await LoadEarly(url, listing, member, app, cancel).ConfigureAwait(false);
        listing.Soon.RemoveAll(x => listing.Mods.Any(e => e.Id == x.Id));  // a member has it already
        return listing;
    }

    // --- early access ------------------------------------------------------------------------------------

    /// <summary>A member's early access mods (FORMAT.md, "Membership"), on top of the public ones. Never saved: they may end.</summary>
    private static async Task LoadEarly(string baseUrl, Listing listing, EarlyAccess member, string app, CancellationToken cancel)
    {
        if (member.HasMembershipCode)  // kept before the window told the two apart
        {
            listing.EarlyError = EarlyAccess.MembershipCodeHint;
            return;
        }
        if (listing.Stale || listing.Error != null || member.Code == null || Resolve(baseUrl, "/kreator/early/index.json") is not { } url) return;
        try
        {
            foreach (var e in (await EarlyIndex(url, member, app, cancel).ConfigureAwait(false)).Mods)
            {
                e.Early = true;
                if (e.AppOnly) e.AppOnlyIndex = url;
                listing.Mods.RemoveAll(x => x.Id == e.Id);
                listing.Mods.Add(e);
            }
        }
        catch (Exception e) when (e is IOException or HttpRequestException or OperationCanceledException or JsonException or UnauthorizedAccessException)
        {
            listing.EarlyError = e.Message;
        }
    }

    private static async Task<Listing> EarlyIndex(string url, EarlyAccess member, string app, CancellationToken cancel)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        request.Headers.TryAddWithoutValidation("Authorization", "Bearer " + member.Code);
        request.Headers.TryAddWithoutValidation("X-Device", member.Device);  // a code is for the device that uses it first
        request.Headers.TryAddWithoutValidation("X-App-Only", "1");  // this launcher sends both with a download too (AppLink)
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        timeout.CancelAfter(TimeSpan.FromSeconds(30));
        using var response = await Net.Direct.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.Conflict)
        {
            throw new IOException(Tr.T("This early access code is used on another phone or PC. Make a new one on the Membership page."));
        }
        if (response.StatusCode == HttpStatusCode.Forbidden) throw new IOException(Tr.T("The early access code is wrong, or the membership has ended."));
        if (response.StatusCode != HttpStatusCode.OK) throw new IOException(Tr.T("The mod library answered ") + (int)response.StatusCode);
        if (response.Content.Headers.ContentLength > IndexLimit) throw new IOException(Tr.T("The mod library sent too much."));
        var bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false);
        if (bytes.Length > IndexLimit) throw new IOException(Tr.T("The mod library sent too much."));
        var got = new Listing();
        Parse(System.Text.Encoding.UTF8.GetString(bytes), url, got, app);
        return got;
    }

    /// <summary>
    /// A mod that only an app may fetch: its link is good for minutes, so it is asked for right before the download, and
    /// the member's code goes with it. Nothing to do for any other mod. `app`: as for Load, so that both choose the same version.
    /// </summary>
    public static async Task AppLink(PatchCatalog.OnlineMod m, EarlyAccess member, CancellationToken cancel, string app = "")
    {
        if (m.AppOnlyIndex == null) return;
        if (member.Code == null) throw new PatchException(Tr.T("The early access code is wrong, or the membership has ended."));
        try
        {
            var e = (await EarlyIndex(m.AppOnlyIndex, member, app, cancel).ConfigureAwait(false)).Mods.FirstOrDefault(x => x.Id == m.Id && SameOrigin(m.AppOnlyIndex, x.Url));
            if (e == null || e.Version != m.Version) throw new PatchException(Tr.T("The mod library has another version now. Refresh the list and try again."));
            m.Url = e.Url;
            m.Size = e.Size;
            m.Sha256 = e.Sha256;
            m.Headers["Authorization"] = "Bearer " + member.Code;
            m.Headers["X-Device"] = member.Device;
        }
        catch (OperationCanceledException e) when (!cancel.IsCancellationRequested)
        {
            throw new PatchException(Tr.T("The download stopped. Try again."), e);
        }
        catch (JsonException e)
        {
            throw new PatchException(e.Message, e);
        }
    }

    private static bool SameOrigin(string a, string b) =>
        Uri.TryCreate(a, UriKind.Absolute, out var x) && Uri.TryCreate(b, UriKind.Absolute, out var y) && x.Scheme == y.Scheme &&
        x.Port == y.Port && string.Equals(x.Host, y.Host, StringComparison.OrdinalIgnoreCase);

    /// <summary>The library's Membership page, or null when the library is set nowhere.</summary>
    public static string? MembershipPage(string? source) => source == null ? null : Resolve(source, "/kreator/early");

    /// <summary>index.json's mods into `into`, URLs made absolute against `baseUrl`. Thrown when it isn't a library this reads. `app`: as for Load.</summary>
    public static void Parse(string json, string baseUrl, Listing into, string app = "")
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object || Str(root, "format") != "sb3umod-library") throw new IOException(Tr.T("Not a mod library."));
        if (Long(root, "format_version") > FormatVersion) throw new IOException(Tr.T("The mod library needs a newer SB3Utage."));
        into.Title = Str(root, "title");
        if (root.TryGetProperty("soon", out var soon) && soon.ValueKind == JsonValueKind.Array)
        {
            foreach (var o in soon.EnumerateArray())
            {
                if (o.ValueKind != JsonValueKind.Object || !ModPackage.ValidId(Str(o, "id"))) continue;
                var e = new Entry { Id = Str(o, "id"), Name = Str(o, "name").Trim(), Author = Str(o, "author"), Description = Str(o, "description"), Note = Str(o, "note").Trim(), Opens = Time(Str(o, "opens")) };
                e.Announced = e.Opens == 0 || (o.TryGetProperty("announced", out var said) && said.ValueKind == JsonValueKind.True);
                e.Early = !e.Announced;
                if (e.Name.Length == 0) e.Name = e.Id;
                e.Preview = Resolve(baseUrl, Str(o, "preview"));
                into.Soon.Add(e);
            }
        }
        if (!root.TryGetProperty("mods", out var mods) || mods.ValueKind != JsonValueKind.Array) return;
        foreach (var o in mods.EnumerateArray())
        {
            if (o.ValueKind != JsonValueKind.Object) continue;
            var e = new Entry { Id = Str(o, "id"), Version = Str(o, "version"), Sha256 = Str(o, "sha256").ToLowerInvariant() };
            var url = Resolve(baseUrl, Str(o, "url"));
            e.AppOnly = o.TryGetProperty("app_only", out var ao) && ao.ValueKind == JsonValueKind.True;
            if (url == null && e.AppOnly && Resolve(baseUrl, Str(o, "app_url")) is { } appUrl && SameOrigin(baseUrl, appUrl))
            {
                url = appUrl;
                e.FromApp = true;
            }
            // Library mods are always pinned by their SHA-256: one without it is not offered.
            if (!ModPackage.ValidId(e.Id) || e.Version.Length == 0 || url == null || e.Sha256.Length != 64 || !e.Sha256.All(Uri.IsHexDigit)) continue;
            if (Str(o, "game", "S3HJ08") != "S3HJ08") continue;
            e.Url = url;
            e.Name = Str(o, "name", e.Id);
            if (e.Name.Trim().Length == 0) e.Name = e.Id;
            e.Author = Str(o, "author");
            e.Description = Str(o, "description");
            e.License = Str(o, "license");
            e.Size = Long(o, "size");
            e.AppMin = Str(o, "app_min");
            e.Format = (int)Math.Clamp(Long(o, "package_format"), 1, int.MaxValue);
            var preview = Str(o, "preview");
            e.Preview = preview.Length == 0 ? null : Resolve(baseUrl, preview);
            if (o.TryGetProperty("bases", out var bases) && bases.ValueKind == JsonValueKind.Object)
            {
                e.BasesAny = !(bases.TryGetProperty("any", out var any) && any.ValueKind == JsonValueKind.False);
                Strings(bases, "tested", e.Tested);
            }
            if (o.TryGetProperty("textures_base", out var tb) && tb.ValueKind == JsonValueKind.String && tb.GetString() is { Length: > 0 } one) e.TexturesBase.Add(one);
            else Strings(o, "textures_base", e.TexturesBase);
            Strings(o, "requires", e.Requires);
            Strings(o, "conflicts", e.Conflicts);
            Strings(o, "tags", e.Tags);
            Strings(o, "characters", e.Characters);
            Strings(o, "touches", e.Touches);
            e.HasTextures = o.TryGetProperty("has_textures", out var ht) ? ht.ValueKind == JsonValueKind.True : e.Tags.Contains("textures");
            e.Opens = Time(Str(o, "opens"));
            e.Updated = Str(o, "updated");
            e.Added = Str(o, "added");
            if (o.TryGetProperty("versions", out var versions) && versions.ValueKind == JsonValueKind.Array)
            {
                foreach (var v in versions.EnumerateArray())
                {
                    if (v.ValueKind != JsonValueKind.Object) continue;
                    var ver = new Version
                    {
                        Number = Str(v, "version"), Date = Str(v, "date"), Notes = Str(v, "notes"), AppMin = Str(v, "app_min"), Size = Long(v, "size"),
                        Sha256 = Str(v, "sha256").ToLowerInvariant(), Format = (int)Math.Clamp(Long(v, "package_format"), 0, int.MaxValue),
                        Url = Resolve(baseUrl, Str(v, "url")),
                    };
                    if (ver.Url == null && Resolve(baseUrl, Str(v, "app_url")) is { } appOnly && SameOrigin(baseUrl, appOnly))
                    {
                        ver.Url = appOnly;
                        ver.FromApp = true;
                    }
                    if (ver.Number.Length > 0) e.Versions.Add(ver);
                }
            }
            // (a paid mod's code gives its newest version only)
            if (app.Length > 0 && TooNew(e, app) && !(o.TryGetProperty("paid", out var paid) && paid.ValueKind == JsonValueKind.Object)) Older(e, app);
            into.Mods.Add(e);
        }
    }

    /// <summary>
    /// The newest version asks for a newer SB3Utage: `e` becomes the newest one that plays here, for installing and updating, and
    /// keeps the other in Newest. Without one that the list gives an address for, it stays as it is. What the list says only of the
    /// newest (bases, requires, characters) is taken to hold; the package itself is judged as any other when it is there.
    /// </summary>
    private static void Older(Entry e, string app)
    {
        var v = ModVersions.Playable(app, ModPackage.FormatVersion, e.Format, e.Versions);
        if (v == null || ModPackage.CompareVersions(v.Number, e.Version) >= 0) return;
        e.Newest = new Version { Number = e.Version, AppMin = e.AppMin, Format = e.Format };
        e.Version = v.Number;
        e.Url = v.Url!;
        e.Size = v.Size;
        e.Sha256 = v.Sha256;
        e.AppMin = v.AppMin;
        e.FromApp = v.FromApp;
        if (v.Format > 0) e.Format = v.Format;
    }

    /// <summary>"Version 1.0.3 needs SB3Utage 1.1.0.", or null when `e` is the newest.</summary>
    public static string? NewestLine(Entry e, string appVersion)
    {
        if (e.Newest == null) return null;
        return ModVersions.TooNew(appVersion, int.MaxValue, e.Newest.AppMin, 0)
            ? Tr.F("Version %s needs SB3Utage %s.", e.Newest.Number, e.Newest.AppMin) : Tr.F("Version %s needs a newer SB3Utage.", e.Newest.Number);
    }

    private static Entry FromOnline(PatchCatalog.OnlineMod m) => new()
    {
        Id = m.Id, Name = m.Name, Version = m.Version, Author = m.Author, Description = m.Description, Url = m.Url,
        Size = m.Size, Sha256 = m.Sha256 ?? "", AppMin = m.AppMin, Preview = m.Preview,
    };

    /// <summary>`reference` against `baseUrl` (RFC 3986); null when it isn't http(s).</summary>
    public static string? Resolve(string baseUrl, string reference)
    {
        if (reference.Length == 0) return null;
        if (!Uri.TryCreate(new Uri(baseUrl), reference, out var uri)) return null;
        return uri.Scheme is "http" or "https" ? uri.AbsoluteUri : null;
    }

    private static string Str(JsonElement o, string key, string fallback = "") =>
        o.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? fallback : fallback;

    private static long Long(JsonElement o, string key) =>
        o.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var n) ? n : 0;

    private static void Strings(JsonElement o, string key, List<string> into)
    {
        if (!o.TryGetProperty(key, out var a) || a.ValueKind != JsonValueKind.Array) return;
        foreach (var s in a.EnumerateArray())
        {
            if (s.ValueKind == JsonValueKind.String && s.GetString() is { Length: > 0 } text) into.Add(text);
        }
    }

    // --- what fits --------------------------------------------------------------------------------------

    /// <summary>
    /// Why `e` won't play with this game version (`appVersion`) and base ("jp", "&lt;patch&gt;@&lt;version&gt;"), or null when
    /// it fits: ModLayer.Precheck's rules and the texture base warning, judged before the download.
    /// </summary>
    public static string? Misfit(Entry e, string baseTag, string appVersion)
    {
        if (e.Format > ModPackage.FormatVersion) return Tr.T("This mod needs a newer SB3Utage.");
        if (TooNew(e, appVersion)) return Tr.F("Needs SB3Utage %s or newer.", e.AppMin);
        var baseId = baseTag.Contains('@') ? baseTag[..baseTag.IndexOf('@')] : baseTag;
        if (!e.BasesAny && !e.Tested.Contains(baseTag) && !e.Tested.Contains(baseId)) return Tr.F("Made only for: %s.", string.Join(", ", e.Tested));
        if (e.HasTextures && e.TexturesBase.Count > 0)
        {
            var now = TextureBase.Family(baseTag);
            if (e.TexturesBase.Any(t => TextureBase.Family(t) == now)) return null;
            var made = TextureBase.Family(e.TexturesBase[0]) == TextureBase.Jp ? Tr.T("the Japanese game") : e.TexturesBase[0];
            var plays = now == TextureBase.Jp ? Tr.T("the Japanese game") : baseTag;
            return Tr.F("Its textures were made for %s; the game plays %s.", made, plays);
        }
        return null;
    }

    public static bool TooNew(Entry e, string appVersion) => ModVersions.TooNew(appVersion, ModPackage.FormatVersion, e.AppMin, e.Format);

    // --- previews ---------------------------------------------------------------------------------------

    /// <summary>The preview's bytes from `cacheDir`\previews or the network; null when there is none or it fails.</summary>
    public static async Task<byte[]?> Preview(string cacheDir, string? url, CancellationToken cancel = default)
    {
        if (url == null) return null;
        var dir = Path.Combine(cacheDir, "previews");
        var name = url[(url.LastIndexOf('/') + 1)..];
        if (!System.Text.RegularExpressions.Regex.IsMatch(name, "^[a-z0-9_.-]{1,120}-[0-9a-f]{8}\\.jpg$"))
        {
            name = Convert.ToHexString(System.Security.Cryptography.SHA1.HashData(System.Text.Encoding.UTF8.GetBytes(url))).ToLowerInvariant() + ".jpg";
        }
        var file = Path.Combine(dir, name);
        try
        {
            if (File.Exists(file)) return await File.ReadAllBytesAsync(file, cancel).ConfigureAwait(false);
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            timeout.CancelAfter(TimeSpan.FromSeconds(30));
            using var response = await Net.Client.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode || response.Content.Headers.ContentLength > PreviewLimit) return null;
            var bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false);
            if (bytes.Length > PreviewLimit) return null;
            Directory.CreateDirectory(dir);
            var part = file + ".part";
            await File.WriteAllBytesAsync(part, bytes, cancel).ConfigureAwait(false);
            File.Move(part, file, overwrite: true);
            return bytes;
        }
        catch (Exception e) when (e is IOException or HttpRequestException or OperationCanceledException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
