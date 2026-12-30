using System.IO.Compression;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// A .sb3umod package (docs/sb3umod-spec.md): a zip with mod.json, payload/ (VCDIFFs against the original disc's
/// members, or whole new content), textures/ (a Dolphin-style texture pack) and preview.jpg. Open() reads and checks
/// the manifest; ModLayer applies it. Ported from the Android app's ModPackage.java: the same checks, the same
/// messages (in the player's language).
/// </summary>
public sealed class ModPackage : IDisposable
{
    public const string Game = "S3HJ08";
    public const int FormatVersion = 5;  // 2 (spec draft 3): `from` copies and `characters`; 3: `former_ids`; 4: `patch` in a skin; 5: `copy`
    /// <summary>Of Reserved, those that 1.0.9 knows already: a folder of one of these in Mods was put there by hand (ModStore.ByHand).</summary>
    public static readonly string[] Reserved109 = { "azai", "hanbei", "katsuie", "ashikaga" };
    /// <summary>
    /// The ids of the project's own extra characters, also of those still to come: a released launcher takes a mod of these ids
    /// from the Mod Library only (ModStore.TakesFile), signed (ModSign). One that isn't in the list is ours by its signature all
    /// the same (ModSign.Marked), so a new character needs no new launcher. The same list as in the app's ModPackage.java.
    /// </summary>
    public static readonly string[] Reserved =
    {
        "azai", "hanbei", "katsuie", "ashikaga",
        // Basara 4 Sumeragi
        "sakon", "matabei", "shikanosuke", "naotora", "maria", "mitsuhide", "rikyu", "hideyoshi",
        // Basara 2 Heroes
        "nohime", "ranmaru", "itsuki", "zabi", "yoshimoto", "musashi", "kennyo",
        // Sanada Yukimura-den
        "masayuki", "nobuyuki", "benmaru", "bontenmaru", "yd-yukimura", "yd-masamune", "ydyuki", "ydmasa",
    };
    /// <summary>The game's version (ModStore sets it), for a package that isn't understood because it is for a later one; empty: not known.</summary>
    public static string App { get; set; } = "";
    /// <summary>The languages a file entry may bring its own ops for (`lang`); which one plays: ModLayer.Language.</summary>
    public static readonly string[] Languages = { "id", "en", "ja" };
    private static readonly Regex IdPattern = new("^[a-z0-9_-]{1,40}$", RegexOptions.CultureInvariant);
    private static readonly Regex CharacterIdPattern = new("^[a-z0-9_]{1,24}$", RegexOptions.CultureInvariant);
    private static readonly Regex Hex8 = new("^[0-9a-fA-F]{8}$", RegexOptions.CultureInvariant);
    private static readonly Regex Hex40 = new("^[0-9a-fA-F]{40}$", RegexOptions.CultureInvariant);

    public static bool ValidId(string? id) => id != null && IdPattern.IsMatch(id);

    /// <summary>One op on an ARC member, or on a whole file (kind "file": member and type unused).</summary>
    public sealed class Op
    {
        public string Member = "";     // as stored, backslashes
        public uint Type;
        public int Flags;
        public string Kind = "";       // patch | replace | add | remove
        public long SrcSize = -1, DstSize = -1;
        public string? SrcSha1, DstSha1;
        public string? Payload;
        public string? CopyPath;       // add, instead of a payload: the ARC of the player's own disc that has the member already, else null
        public string CopyKey = "";    //   and the member in it (ArcFile.Key)
        public string? After;          // add: "name:type" to insert after, or null

        public string Key => ArcFile.Key(Member, Type);
    }

    public sealed class Target
    {
        public string Path = "";       // "nativeWii/rom/..." below files/
        public string? From;           // draft 3: a new file made from this disc file (an extra character's copy), else null
        public bool Arc;               // kind "arc"; else "file"
        public long OrigSize = -1;     // the original JP file's size (-1: a new file); with From, the source's
        public string? SkinOf;         // a skin: the mod whose extra character's file this changes, else null
        public readonly List<Op> Ops = new();
        public Dictionary<string, List<Op>>? Lang;  // language (Languages) -> the ops that stand for Ops in it; null: Ops in every one

        /// <summary>This target as it plays in `language`.</summary>
        public Target In(string language)
        {
            if (Lang == null || !Lang.TryGetValue(language, out var own)) return this;
            var n = new Target { Path = Path, From = From, Arc = Arc, OrigSize = OrigSize, SkinOf = SkinOf };
            n.Ops.AddRange(own);
            return n;
        }
    }

    /// <summary>Draft 3: an extra playable character on a base character's moveset (runtime: utage_roster.cpp).</summary>
    public sealed class ExtraCharacter
    {
        public string Id = "", NameEn = "", NameId = "", NameJa = "", Unlock = "always";
        /// <summary>Its select page group (roster.toml group; ModLayer.RosterGroups): b4s, b2h, yd, npc or mod (default).</summary>
        public string Group = "mod";
        public int Base, Costume = 1;
        /// <summary>Its battle files carry resource names of their own (roster.toml name_tag).</summary>
        public bool OwnNames;
        /// <summary>Weapon sub-model slots of the base it has no weapon in (roster.toml hide_weapon_slots).</summary>
        public readonly List<int> HideWeaponSlots = new();
        /// <summary>Its weapons' level-1 attack by weapon type 0..6, -1 = the game's (roster.toml weapon_attack).</summary>
        public readonly List<int> WeaponAttack = new();
        /// <summary>Its own element on the select screen (roster.toml element; ModLayer.RosterElements), null = the base's.</summary>
        public string? Element;
        /// <summary>Its own level-1 HP, attack and defense (roster.toml stats), null = the base's.</summary>
        public double[]? Stats;
        /// <summary>What the package asks for and only a later version has, null = nothing: its page (here "mod") and its element (here the base's).</summary>
        public string? LaterGroup, LaterElement;
        /// <summary>Its move file has words this version's game doesn't know (Look): it plays, but not as it is meant.</summary>
        public bool LaterWords;
    }

    public sealed class Manifest
    {
        public string Id = "", Name = "", Version = "", Author = "", Description = "", License = "", AppMin = "";
        /// <summary>The bases its textures/ names fit ("jp", "&lt;patch id&gt;@&lt;version&gt;"); empty when not said.</summary>
        public readonly List<string> TexturesBase = new();
        public bool BasesAny = true;
        public readonly List<string> Tested = new();
        public readonly List<string> Requires = new();
        public readonly List<string> Conflicts = new();
        /// <summary>The ids its characters had before, the oldest first (docs/sb3umod-spec.md "A new id").</summary>
        public readonly List<string> FormerIds = new();
        /// <summary>A skin: the version of each character it was made with (spec "What a skin carries"), only for what is said to the player.</summary>
        public readonly Dictionary<string, string> MadeFor = new();
        public readonly List<Target> Files = new();
        public readonly List<ExtraCharacter> Characters = new();
        /// <summary>A character's move file is of a format this version's game doesn't take (Look): the mod stays off (ModLayer.Weigh).</summary>
        public bool LaterMoves;

        /// <summary>The id the resource names of its characters are made from: the oldest one, so they never change (modpkg.names_id).</summary>
        public string NamesId => FormerIds.Count == 0 ? Id : FormerIds[0];

        /// <summary>Whether it calls itself one of Reserved, now or before: whoever takes such an id also gets that character's progress and skins.</summary>
        public bool IsReserved => FormerIds.Append(Id).Intersect(Reserved).Any();

        /// <summary>The same of the ids 1.0.9 knows already.</summary>
        public bool IsReserved109 => FormerIds.Append(Id).Intersect(Reserved109).Any();

        /// <summary>Whether a character of it plays without a page or an element that only a later version has.</summary>
        public bool AsksForLater => Characters.Any(c => c.LaterGroup != null || c.LaterElement != null);

        /// <summary>Whether the two are one mod with an old and a new id: they are never on together.</summary>
        public bool SameAs(Manifest other) => FormerIds.Append(Id).Intersect(other.FormerIds.Append(other.Id)).Any();

        /// <summary>The mods whose characters its files change ("": a file that is no skin's).</summary>
        public HashSet<string> SkinOwners() => Files.Select(t => t.SkinOf ?? "").ToHashSet();

        /// <summary>This mod as it plays in `language`: a file with ops of its own for it takes those.</summary>
        public Manifest In(string language)
        {
            if (!Files.Any(t => t.Lang?.ContainsKey(language) == true)) return this;
            var m = Without(new Dictionary<string, string>());
            m.Files.AddRange(Files.Select(t => t.In(language)));
            return m;
        }

        /// <summary>All of this but its files, the mods in `names` (old -> new) under their new ids.</summary>
        private Manifest Without(IReadOnlyDictionary<string, string> names)
        {
            var m = new Manifest { Id = Id, Name = Name, Version = Version, Author = Author, Description = Description, License = License, AppMin = AppMin, BasesAny = BasesAny, LaterMoves = LaterMoves };
            m.TexturesBase.AddRange(TexturesBase);
            m.Tested.AddRange(Tested);
            m.Requires.AddRange(Requires.Select(r => names.TryGetValue(r, out var now) ? now : r));
            m.Conflicts.AddRange(Conflicts);
            m.FormerIds.AddRange(FormerIds);
            foreach (var (id, version) in MadeFor) m.MadeFor[names.TryGetValue(id, out var now) ? now : id] = version;
            m.Characters.AddRange(Characters);
            return m;
        }

        /// <summary>This skin with the characters of other mods under the ids they have now: `names` old -> new.</summary>
        public Manifest Repainting(IReadOnlyDictionary<string, string> names)
        {
            var m = Without(names);
            foreach (var t in Files)
            {
                if (t.SkinOf == null || !names.TryGetValue(t.SkinOf, out var now))
                {
                    m.Files.Add(t);
                    continue;
                }
                var n = new Target { Path = RosterFolder + now + t.Path[(RosterFolder.Length + t.SkinOf.Length)..], Arc = t.Arc, SkinOf = now };
                n.Ops.AddRange(t.Ops);
                m.Files.Add(n);
            }
            return m;
        }
    }

    public string File { get; }
    public Manifest Info { get; }
    /// <summary>mod.json as written.</summary>
    public string Json { get; }
    private readonly ZipArchive zip;

    private ModPackage(string file, ZipArchive zip, Manifest manifest, string json)
    {
        File = file;
        this.zip = zip;
        Info = manifest;
        Json = json;
    }

    private static PatchException NotAPackage() => new(Tr.T("Not a mod package (.sb3umod), or it is damaged."));

    /// <summary>The package at `file`, its manifest checked; thrown (in the player's language) when it can't be used.</summary>
    public static ModPackage Open(string file)
    {
        ZipArchive zip;
        try
        {
            var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
            try
            {
                zip = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: false);
            }
            catch
            {
                stream.Dispose();
                throw;
            }
        }
        catch (Exception e) when (e is IOException or InvalidDataException or UnauthorizedAccessException or ArgumentException
                                      or NotSupportedException)
        {
            if (e is FileNotFoundException or DirectoryNotFoundException or UnauthorizedAccessException) throw new PatchException(e.Message, e);
            throw NotAPackage();
        }
        try
        {
            var entry = zip.GetEntry("mod.json");
            if (entry == null || entry.Length > (4 << 20)) throw NotAPackage();
            string json;
            using (var input = entry.Open()) json = Encoding.UTF8.GetString(ReadAll(input, 4 << 20));
            var manifest = Parse(json);
            foreach (var target in manifest.Files)
            {
                foreach (var op in target.Lang == null ? target.Ops : target.Ops.Concat(target.Lang.Values.SelectMany(own => own)))
                {
                    if (op.Payload != null && zip.GetEntry(op.Payload) == null)
                    {
                        throw new PatchException(Tr.T("The mod package is damaged: a file is missing in it.") + " (" + op.Payload + ")");
                    }
                }
            }
            return new ModPackage(file, zip, manifest, json);
        }
        catch (Exception e)
        {
            zip.Dispose();
            if (e is PatchException) throw;
            if (e is IOException or InvalidDataException) throw new PatchException(Tr.T("The mod package is damaged.") + " (" + e.Message + ")", e);
            throw;
        }
    }

    /// <summary>
    /// discs.json: how this mod's changes are made on a game file that has our translation in it already (docs/sb3umod-spec.md
    /// "Translated discs"). A way leads from the member such a disc has to the same result as from the original one.
    /// </summary>
    public sealed class DiscWays
    {
        internal const int MaxWays = 20_000, MaxOrders = 2_000, MaxNames = 200_000;
        /// <summary>The SHA-1 of what the disc has ("" for no such member) + '&gt;' + Goal(op) -&gt; the payload ("" for a remove).</summary>
        internal readonly Dictionary<string, string> Ways = new(StringComparer.Ordinal);
        /// <summary>The members of an ARC of the original disc in their order, where a translated one lacks some (keys: ArcFile.Key).</summary>
        public readonly Dictionary<string, List<string>> Order = new(StringComparer.Ordinal);

        /// <summary>What `op` makes, as a way names it: its result, or for a remove '-' and the original it takes away.</summary>
        internal static string Goal(Op op) => op.Kind == "remove" ? "-" + op.SrcSha1 : op.DstSha1!;

        /// <summary>The payload of the way from `have` (a SHA-1, "" for no such member) to what `op` makes, or null.</summary>
        public string? Way(string have, Op op) => Ways.GetValueOrDefault(have + ">" + Goal(op));
    }

    private DiscWays? discs;

    /// <summary>Its ways for translated discs, read when they are first asked for; empty when it has none. Thrown when they are damaged.</summary>
    public DiscWays Discs()
    {
        if (discs != null) return discs;
        var d = new DiscWays();
        var entry = zip.GetEntry("discs.json");
        if (entry == null) return discs = d;
        static PatchException Bad(string what) => new(Tr.T("The mod package is damaged.") + " (discs.json: " + what + ")");
        JsonDocument document;
        try
        {
            using var input = entry.Open();
            document = JsonDocument.Parse(ReadAll(input, 4 << 20), new JsonDocumentOptions { MaxDepth = 64 });
        }
        catch (Exception e) when (e is JsonException or InvalidDataException)
        {
            throw Bad(e.Message);
        }
        using (document)
        {
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) throw Bad("no object");
            var format = Number(o, "format", -1);
            if (format < 1) throw Bad("format");
            if (format > 1) return discs = d;  // of a later tool: as if there were none
            // Only for what this mod does: each way makes the result of one of its changes, each order is of a file it changes.
            var goals = new HashSet<string>(StringComparer.Ordinal);
            var sources = new HashSet<string>(StringComparer.Ordinal);
            foreach (var target in Info.Files)
            {
                if (target.SkinOf != null) continue;
                sources.Add(target.From ?? target.Path);
                foreach (var op in target.Lang == null ? target.Ops : target.Ops.Concat(target.Lang.Values.SelectMany(own => own)))
                {
                    if (op.Kind != "add") goals.Add(DiscWays.Goal(op));
                }
            }
            var ways = 0;
            foreach (var way in List(o, "ways"))
            {
                if (++ways > DiscWays.MaxWays || way.ValueKind != JsonValueKind.Object) throw Bad("ways");
                var have = way.TryGetProperty("src_sha1", out _) ? Sha1Hex(way, "src_sha1") : "";
                var remove = way.TryGetProperty("orig_sha1", out _);
                var to = Sha1Hex(way, remove ? "orig_sha1" : "dst_sha1");
                var payload = remove ? "" : String(way, "payload");
                if (have == null || to == null || !goals.Contains(remove ? "-" + to : to) || (remove && have.Length == 0)) throw Bad("way");
                if (!remove && (payload == null || !(payload.StartsWith("discs/", StringComparison.Ordinal) || payload.StartsWith("payload/", StringComparison.Ordinal))
                        || payload.Contains("..")
                        || (!payload.EndsWith(".bin", StringComparison.Ordinal) && (have.Length == 0 || !payload.EndsWith(".vcdiff", StringComparison.Ordinal)))
                        || zip.GetEntry(payload) == null))
                {
                    throw Bad("payload");
                }
                if (!d.Ways.TryAdd(have + ">" + (remove ? "-" + to : to), payload!)) throw Bad("a way twice");
            }
            if (o.TryGetProperty("order", out var orders) && orders.ValueKind != JsonValueKind.Null)
            {
                if (orders.ValueKind != JsonValueKind.Object) throw Bad("order");
                var names = 0;
                foreach (var e in orders.EnumerateObject())
                {
                    var order = new List<string>();
                    if (!sources.Contains(e.Name) || d.Order.Count >= DiscWays.MaxOrders) throw Bad("order");
                    foreach (var n in List(orders, e.Name))
                    {
                        if (n.ValueKind != JsonValueKind.String || !n.GetString()!.Contains(':') || ++names > DiscWays.MaxNames) throw Bad("order");
                        order.Add(n.GetString()!);
                    }
                    d.Order[e.Name] = order;
                }
            }
        }
        return discs = d;
    }

    /// <summary>A payload's bytes (at most `limit`).</summary>
    public byte[] Payload(string name, long limit)
    {
        var entry = zip.GetEntry(name) ?? throw new PatchException(Tr.T("The mod package is damaged: a file is missing in it.") + " (" + name + ")");
        using var input = entry.Open();
        return ReadAll(input, limit);
    }

    /// <summary>The image to show in mod lists, or null.</summary>
    public byte[]? Preview()
    {
        var entry = zip.GetEntry("preview.jpg");
        if (entry == null || entry.Length > (1 << 20)) return null;
        try
        {
            using var input = entry.Open();
            return ReadAll(input, 1 << 20);
        }
        catch (Exception e) when (e is IOException or InvalidDataException)
        {
            return null;
        }
    }

    private static bool IsTextureEntry(ZipArchiveEntry e) =>
        e.FullName.StartsWith("textures/", StringComparison.Ordinal) && !e.FullName.EndsWith('/');

    /// <summary>Whether it has a texture pack (files under textures/).</summary>
    public bool HasTextures() => zip.Entries.Any(IsTextureEntry);

    /// <summary>Unpacks textures/ into `dir` (made). Returns the number of files.</summary>
    public int ExtractTextures(string dir)
    {
        var files = 0;
        foreach (var e in zip.Entries)
        {
            if (!IsTextureEntry(e)) continue;
            var rel = e.FullName["textures/".Length..];
            if (rel.Length == 0 || rel.Contains("..") || rel.StartsWith('/') || rel.Contains('\\') || rel.Contains(':')
                || rel.IndexOfAny(Path.GetInvalidPathChars()) >= 0 || rel.Split('/').Any(p => p.Length == 0 || p.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0))
            {
                throw new PatchException(Tr.T("The mod package is damaged.") + " (" + e.FullName + ")");
            }
            var output = Path.Combine(dir, rel.Replace('/', Path.DirectorySeparatorChar));
            Directory.CreateDirectory(Path.GetDirectoryName(output)!);
            using (var input = e.Open())
            using (var file = new FileStream(output, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16))
            {
                input.CopyTo(file);
            }
            ++files;
        }
        return files;
    }

    public void Dispose() => zip.Dispose();

    // --- mod.json ---------------------------------------------------------------------------------------

    private static PatchException Damaged(string what) => new(Tr.T("The mod package is damaged.") + " (mod.json: " + what + ")");

    /// <summary>The manifest in `json`; throws (in the player's language) when it can't be used. One that is for a later version is said to be.</summary>
    public static Manifest Parse(string json)
    {
        try
        {
            return ReadManifest(json);
        }
        catch (PatchException)
        {
            var min = "";
            try
            {
                using var document = JsonDocument.Parse(json.TrimStart('\uFEFF'), new JsonDocumentOptions { MaxDepth = 64 });
                if (document.RootElement.ValueKind == JsonValueKind.Object && String(document.RootElement, "format") == "sb3umod") min = String(document.RootElement, "app_min") ?? "";
            }
            catch (JsonException)
            {
                // no JSON: damaged
            }
            if (min.Length > 0 && App.Length > 0 && CompareVersions(App, min) < 0) throw new PatchException(Tr.F("Needs SB3Utage %s or newer.", min));
            throw;
        }
    }

    private static Manifest ReadManifest(string json)
    {
        JsonDocument document;
        try
        {
            document = JsonDocument.Parse(json.TrimStart('﻿'), new JsonDocumentOptions { MaxDepth = 64 });
        }
        catch (JsonException e)
        {
            throw new PatchException(Tr.T("The mod package is damaged.") + " (mod.json: " + e.Message + ")");
        }
        using (document)
        {
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) throw new PatchException(Tr.T("The mod package is damaged.") + " (mod.json)");
            if (String(o, "format") != "sb3umod") throw NotAPackage();
            var format = Number(o, "format_version", -1);
            if (format < 1) throw new PatchException(Tr.T("The mod package is damaged.") + " (format_version)");
            if (format > FormatVersion) throw new PatchException(Tr.T("This mod needs a newer SB3Utage."));
            if (String(o, "game") != Game) throw new PatchException(Tr.T("This mod is for another game, not Sengoku Basara 3 Utage (S3HJ08)."));
            var m = new Manifest { Id = String(o, "id") ?? "" };
            if (!ValidId(m.Id)) throw new PatchException(Tr.T("The mod package is damaged.") + " (id)");
            m.Name = String(o, "name") ?? "";
            if (m.Name.Trim().Length == 0) m.Name = m.Id;
            m.Version = String(o, "version") ?? "";
            m.Author = String(o, "author") ?? "";
            m.Description = String(o, "description") ?? "";
            m.License = String(o, "license") ?? "";
            m.AppMin = String(o, "app_min") ?? "";
            // "textures_base": one tag, or a list (Mod Studio writes every base its HD names fit).
            if (String(o, "textures_base") is { } oneBase && oneBase.Trim().Length > 0) m.TexturesBase.Add(oneBase.Trim());
            foreach (var t in List(o, "textures_base"))
            {
                if (t.ValueKind == JsonValueKind.String && t.GetString()!.Trim().Length > 0) m.TexturesBase.Add(t.GetString()!.Trim());
            }
            if (o.TryGetProperty("bases", out var bases) && bases.ValueKind == JsonValueKind.Object)
            {
                m.BasesAny = !(bases.TryGetProperty("any", out var any) && any.ValueKind == JsonValueKind.False);
                foreach (var t in List(bases, "tested")) if (t.ValueKind == JsonValueKind.String) m.Tested.Add(t.GetString()!);
            }
            foreach (var r in List(o, "requires")) if (r.ValueKind == JsonValueKind.String && ValidId(r.GetString())) m.Requires.Add(r.GetString()!);
            foreach (var c in List(o, "conflicts")) if (c.ValueKind == JsonValueKind.String && ValidId(c.GetString())) m.Conflicts.Add(c.GetString()!);
            var paths = new HashSet<string>(StringComparer.Ordinal);
            foreach (var f in List(o, "files"))
            {
                if (f.ValueKind != JsonValueKind.Object) throw Damaged("files");
                var target = new Target { Path = String(f, "path") ?? "" };
                if (!ValidPath(target.Path)) throw Damaged("path");
                target.From = String(f, "from");
                if (target.From != null && (!ValidPath(target.From) || target.From == target.Path || !target.Path.StartsWith(RosterFolder, StringComparison.Ordinal)))
                {
                    throw Damaged("from: " + target.Path);
                }
                if (!paths.Add(target.Path.ToLowerInvariant())) throw Damaged("path twice: " + target.Path);
                var kind = String(f, "kind");
                target.OrigSize = Number(f, "orig_size", -1);
                target.Arc = kind == "arc";
                if (!target.Arc && kind != "file") throw Damaged("kind");
                target.Ops.AddRange(ReadOps(target, f, format));
                if (f.TryGetProperty("lang", out var lang) && lang.ValueKind != JsonValueKind.Null)
                {
                    if (lang.ValueKind != JsonValueKind.Object) throw Damaged("lang: " + target.Path);
                    target.Lang = new Dictionary<string, List<Op>>();
                    foreach (var l in Languages)  // (one this launcher doesn't know is passed over: its players have the normal list)
                    {
                        if (!lang.TryGetProperty(l, out var own) || own.ValueKind == JsonValueKind.Null) continue;
                        if (own.ValueKind != JsonValueKind.Object) throw Damaged("lang: " + target.Path);
                        target.Lang[l] = ReadOps(target, own, format);
                    }
                }
                m.Files.Add(target);
            }
            foreach (var c in List(o, "characters"))
            {
                if (c.ValueKind != JsonValueKind.Object) throw Damaged("characters");
                var character = ReadCharacter(c);
                if (m.Characters.Any(x => x.Id == character.Id)) throw Damaged("character id");
                m.Characters.Add(character);
            }
            // Files below nativeWii/roster/ belong to a character of this mod, or (a skin) of a mod it requires: then members
            // put into the character's ARC, whole or as a difference from the character's own; nothing is measured against the disc.
            var folders = m.Characters.Select(c => CharacterDir(m.Id, c.Id) + "/").ToList();
            foreach (var t in m.Files)
            {
                if (!t.Path.StartsWith(RosterFolder, StringComparison.Ordinal) || folders.Any(d => t.Path.StartsWith(d, StringComparison.Ordinal))) continue;
                var parts = t.Path.Split('/');
                if (parts.Length < 5 || parts[2] == m.Id || !m.Requires.Contains(parts[2])) throw Damaged("no character owns " + t.Path);
                if (!t.Arc || !t.Path.EndsWith(".arc", StringComparison.Ordinal) || t.From != null || t.OrigSize >= 0 || t.Lang != null || t.Ops.Any(op => op.Kind is not ("add" or "patch")))
                {
                    throw Damaged("skin: " + t.Path);
                }
                t.SkinOf = parts[2];
                if (format < (t.Ops.Any(op => op.Kind == "patch") ? 4 : 2)) throw Damaged("format_version");
            }
            if (format < 2 && m.Characters.Count > 0) throw Damaged("format_version");
            if (o.TryGetProperty("made_for", out var madeFor) && madeFor.ValueKind != JsonValueKind.Null)
            {
                if (madeFor.ValueKind != JsonValueKind.Object) throw Damaged("made_for");
                foreach (var e in madeFor.EnumerateObject())
                {
                    var made = e.Value.ValueKind == JsonValueKind.String ? e.Value.GetString()! : "";
                    if (!m.Requires.Contains(e.Name) || made.Length is 0 or > 40) throw Damaged("made_for");
                    m.MadeFor[e.Name] = made;
                }
            }
            if (o.TryGetProperty("former_ids", out var former) && former.ValueKind != JsonValueKind.Null)
            {
                foreach (var f in List(o, "former_ids"))
                {
                    var id = f.ValueKind == JsonValueKind.String ? f.GetString() : null;
                    if (!ValidId(id) || id == m.Id || m.FormerIds.Contains(id!) || m.Requires.Contains(id!) || m.Conflicts.Contains(id!)) throw Damaged("former_ids");
                    m.FormerIds.Add(id!);
                }
                if (m.FormerIds.Count is 0 or > 4 || m.Characters.Count == 0 || format < 3) throw Damaged("former_ids");
            }
            return m;
        }
    }

    private const string RosterFolder = "nativeWii/roster/";

    /// <summary>An extra character's folder on the disc: its files mirror its base's paths below it.</summary>
    public static string CharacterDir(string modId, string charId) => RosterFolder + modId + "/" + charId;

    private static ExtraCharacter ReadCharacter(JsonElement o)
    {
        var c = new ExtraCharacter { Id = String(o, "id") ?? "" };
        if (!CharacterIdPattern.IsMatch(c.Id)) throw Damaged("character id");
        var number = Number(o, "base", -1);
        var costume = Number(o, "costume", 1);
        if (number is < 0 or >= 30 || costume is not (0 or 1)) throw Damaged("character " + c.Id);
        c.Base = (int)number;
        c.Costume = (int)costume;
        if (o.TryGetProperty("names", out var names) && names.ValueKind == JsonValueKind.Object)
        {
            c.NameEn = String(names, "en") ?? "";
            c.NameId = String(names, "id") ?? "";
            c.NameJa = String(names, "ja") ?? "";
        }
        if (c.NameEn.Trim().Length == 0) throw Damaged("character name " + c.Id);
        c.Unlock = String(o, "unlock") == "with_base" ? "with_base" : "always";  // (a later version's rule: open from the start, as the game takes it)
        if (String(o, "group") is { } group)
        {
            if (ModLayer.RosterGroups.Any(g => g.Id == group)) c.Group = group;
            else c.LaterGroup = group;
        }
        if (o.TryGetProperty("own_names", out var own))
        {
            if (own.ValueKind is not (JsonValueKind.True or JsonValueKind.False or JsonValueKind.Null)) throw Damaged("character own_names " + c.Id);
            c.OwnNames = own.ValueKind == JsonValueKind.True;
        }
        foreach (var k in List(o, "hide_weapon_slots"))
        {
            var slot = Number(k, -1);
            if (slot is < 0 or >= 12) throw Damaged("character hide_weapon_slots " + c.Id);
            c.HideWeaponSlots.Add((int)slot);
        }
        foreach (var v in List(o, "weapon_attack"))
        {
            var attack = Number(v, -2);
            if (attack is < -1 or > 9999 || c.WeaponAttack.Count >= 7) throw Damaged("character weapon_attack " + c.Id);
            c.WeaponAttack.Add((int)attack);
        }
        if (o.TryGetProperty("element", out _))
        {
            c.Element = String(o, "element") ?? throw Damaged("character element " + c.Id);
            if (!ModLayer.RosterElements.Contains(c.Element)) (c.LaterElement, c.Element) = (c.Element, null);
        }
        if (o.TryGetProperty("stats", out var stats))
        {
            if (stats.ValueKind != JsonValueKind.Object || stats.EnumerateObject().Count() != 3) throw Damaged("character stats " + c.Id);
            double hp = Real(stats, "hp"), attack = Real(stats, "attack"), defense = Real(stats, "defense");
            if (!(hp >= 1000 && hp <= 99999 && attack >= 0 && attack <= 2000 && defense >= 0 && defense <= 2000)) throw Damaged("character stats " + c.Id);
            c.Stats = new[] { hp, attack, defense };
        }
        return c;
    }

    /// <summary>
    /// Looks into the move files of the characters in the package at `file` for what this version's game doesn't know:
    /// LaterMoves, LaterWords. Returns the words, for the log ("kojiro: phase/drag"). `words` null: only the format counts.
    /// </summary>
    public static List<string> Look(Manifest m, string file, MoveWords? words)
    {
        var found = new List<string>();
        if (m.Characters.Count == 0) return found;
        using var zip = ZipFile.OpenRead(file);
        foreach (var c in m.Characters)
        {
            var path = CharacterDir(m.Id, c.Id) + "/moveset.toml";
            var payload = m.Files.FirstOrDefault(t => t.Path == path && !t.Arc && t.Ops.Count > 0)?.Ops[0].Payload;
            if (payload == null || zip.GetEntry(payload) is not { } entry) continue;
            string toml;
            using (var input = entry.Open()) toml = Encoding.UTF8.GetString(ReadAll(input, 8 << 20));
            if (MoveWords.Format(toml) > MoveWords.HighestFormat) m.LaterMoves = true;
            var unknown = words?.Unknown(toml) ?? new List<string>();
            if (unknown.Count == 0) continue;
            c.LaterWords = true;
            found.Add(c.Id + ": " + string.Join(", ", unknown));
        }
        return found;
    }

    /// <summary>What the player is told about a character that asks for something only a later version has; it plays without it.</summary>
    public static List<string> Later(Manifest m)
    {
        var lines = new List<string>();
        if (m.Characters.Any(c => c.LaterGroup != null)) lines.Add(Tr.T("Its page on the select screen needs a newer SB3Utage. For now it is on the page Mods."));
        if (m.Characters.Any(c => c.LaterElement != null)) lines.Add(Tr.T("Its element needs a newer SB3Utage."));
        if (m.Characters.Any(c => c.LaterWords)) lines.Add(Tr.T("Some of its moves need a newer SB3Utage."));
        return lines;
    }

    /// <summary>The ops written in `o` for `target`: its "members" (kind "arc"), or `o` itself as the one op of a whole file.</summary>
    private static List<Op> ReadOps(Target target, JsonElement o, long format)
    {
        var ops = new List<Op>();
        if (!target.Arc)
        {
            var op = ReadOp(o, false, format);
            if (op.Kind == "remove") throw Damaged("op");
            if (op.Kind != "add" && target.OrigSize < 0) throw Damaged("orig_size");
            op.SrcSize = op.Kind == "add" ? -1 : target.OrigSize;
            ops.Add(op);
            return ops;
        }
        var keys = new HashSet<string>(StringComparer.Ordinal);
        foreach (var mo in List(o, "members"))
        {
            if (mo.ValueKind != JsonValueKind.Object) throw Damaged("members");
            var op = ReadOp(mo, true, format);
            if (!keys.Add(op.Key)) throw Damaged("member twice: " + op.Member);
            ops.Add(op);
        }
        if (ops.Count == 0) throw Damaged("no members: " + target.Path);
        return ops;
    }

    private static Op ReadOp(JsonElement o, bool member, long format)
    {
        var op = new Op { Kind = String(o, "op") ?? "" };
        if (op.Kind is not ("patch" or "replace" or "add" or "remove")) throw Damaged("op");
        if (member)
        {
            op.Member = String(o, "member") ?? "";
            if (op.Member.Length == 0 || op.Member.Any(c => c > 0xFF) || Encoding.Latin1.GetByteCount(op.Member) >= ArcFile.NameSize)
            {
                throw Damaged("member");
            }
            var type = String(o, "type");
            if (type == null || !Hex8.IsMatch(type)) throw Damaged("type");
            op.Type = Convert.ToUInt32(type, 16);
            op.Flags = (int)Number(o, "flags", 0);
            if (op.Flags is < 0 or > 7) throw Damaged("flags");
            op.SrcSize = Number(o, "src_size", -1);
            var after = String(o, "after");
            if (!string.IsNullOrEmpty(after))
            {
                var colon = after.LastIndexOf(':');
                if (colon <= 0 || !Hex8.IsMatch(after[(colon + 1)..])) throw Damaged("after");
                op.After = after[..(colon + 1)] + after[(colon + 1)..].ToLowerInvariant();
            }
        }
        op.SrcSha1 = Sha1Hex(o, "src_sha1");
        op.DstSha1 = Sha1Hex(o, "dst_sha1");
        op.DstSize = Number(o, "dst_size", -1);
        op.Payload = String(o, "payload");
        var needsSource = op.Kind != "add";
        var needsResult = op.Kind != "remove";
        if (needsSource && (op.SrcSha1 == null || (member && op.SrcSize < 0))) throw Damaged("src_sha1");
        if (needsResult && (op.DstSha1 == null || op.DstSize < 0 || op.DstSize > (256L << 20))) throw Damaged("dst_sha1");
        if (o.TryGetProperty("copy", out var copy) && copy.ValueKind != JsonValueKind.Null)
        {
            // A piece the game has already: named, not carried. Only into an ARC; a whole file is made by `from`.
            if (format < 5) throw Damaged("format_version");
            if (!member || op.Kind != "add" || op.Payload != null || copy.ValueKind != JsonValueKind.Object) throw Damaged("copy");
            string? name = String(copy, "member"), type = String(copy, "type");
            op.CopyPath = String(copy, "path");
            if (op.CopyPath == null || !ValidPath(op.CopyPath) || op.CopyPath.StartsWith(RosterFolder, StringComparison.Ordinal) || string.IsNullOrEmpty(name)
                || name.Length >= ArcFile.NameSize || name.Any(c => c > 0xFF) || type == null || !Hex8.IsMatch(type))
            {
                throw Damaged("copy");
            }
            op.CopyKey = ArcFile.Key(name, Convert.ToUInt32(type, 16));
            return op;
        }
        if (needsResult && (string.IsNullOrEmpty(op.Payload) || op.Payload.Contains(".."))) throw Damaged("payload");
        return op;
    }

    /// <summary>A disc path below files/ the layer can hold: under nativeWii/, plain names.</summary>
    private static bool ValidPath(string path)
    {
        if (!path.StartsWith("nativeWii/", StringComparison.Ordinal) || path.Length <= "nativeWii/".Length) return false;
        if (path.Contains('\\') || path.Contains("//") || path.EndsWith('/') || path.Contains(':')) return false;
        foreach (var part in path.Split('/')) if (part.Length == 0 || part == "." || part == "..") return false;
        return true;
    }

    private static string? String(JsonElement o, string name) =>
        o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

    /// <summary>A whole number (as the app's reader takes it: an integer, or a double without a fraction), else `fallback`.</summary>
    private static long Number(JsonElement o, string name, long fallback) => o.TryGetProperty(name, out var v) ? Number(v, fallback) : fallback;

    private static long Number(JsonElement v, long fallback)
    {
        if (v.ValueKind != JsonValueKind.Number) return fallback;
        if (v.TryGetInt64(out var l)) return l;
        var d = v.GetDouble();
        return d == Math.Round(d) && Math.Abs(d) < 9.2e18 ? (long)d : fallback;
    }

    /// <summary>A number as a double, NaN when it is none.</summary>
    private static double Real(JsonElement o, string name) =>
        o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : double.NaN;

    private static IEnumerable<JsonElement> List(JsonElement o, string name) =>
        o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Array ? v.EnumerateArray().ToList() : Enumerable.Empty<JsonElement>();

    private static string? Sha1Hex(JsonElement o, string name)
    {
        var s = String(o, name);
        return s != null && Hex40.IsMatch(s) ? s.ToLowerInvariant() : null;
    }

    public static byte[] ReadAll(Stream input, long limit)
    {
        using var output = new MemoryStream();
        var buffer = new byte[1 << 16];
        long total = 0;
        for (int n; (n = input.Read(buffer, 0, buffer.Length)) > 0;)
        {
            total += n;
            if (total > limit) throw new PatchException(Tr.T("The mod package is damaged.") + " (too large)");
            output.Write(buffer, 0, n);
        }
        return output.ToArray();
    }

    /// <summary>"1.10" &gt; "1.9": numbers compared part by part (text after a part's digits is ignored).</summary>
    public static int CompareVersions(string a, string b)
    {
        var x = a.Split('.');
        var y = b.Split('.');
        for (var i = 0; i < Math.Max(x.Length, y.Length); ++i)
        {
            long p = i < x.Length ? LeadingNumber(x[i]) : 0, q = i < y.Length ? LeadingNumber(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static long LeadingNumber(string part)
    {
        long v = 0;
        var i = 0;
        while (i < part.Length && part[i] is >= '0' and <= '9' && i < 15) v = v * 10 + (part[i++] - '0');
        return v;
    }

    /// <summary>`value` as JSON text (strings escaped), for the files ModLayer and Mods write (as the app writes them).</summary>
    public static string Quote(string value)
    {
        var output = new StringBuilder("\"");
        foreach (var c in value)
        {
            if (c is '"' or '\\') output.Append('\\').Append(c);
            else if (c < 0x20) output.Append("\\u").Append(((int)c).ToString("x4"));
            else output.Append(c);
        }
        return output.Append('"').ToString();
    }
}
