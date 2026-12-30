using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// The mods' merged files (docs/sb3umod-spec.md, "Applying"): for each game file the active mods change, the active
/// patch's file (or the original disc's) with each mod's members put in, lowest priority first, every member checked
/// against the original disc by SHA-1. Written as a Riivolution root, &lt;data&gt;\Mods\.layer\&lt;key&gt;
/// (riivolution\S3HJ08_mods.xml, sb3umods\...), which the runtime lays over the patch (Config.toml overlay_roots =
/// [layer, patch]: the first root wins). A mod whose check fails is refused whole: the layer is built again without
/// it, and layer.json says why. Ported from the Android app's ModLayer.java (same key, same files, same layer.json).
/// </summary>
public static class ModLayer
{
    public const string XmlName = "S3HJ08_mods.xml";
    public const string Folder = "sb3umods";
    public const string Marker = "layer.json";
    private const string Merge = "sb3umod-merge-3";  // 2: ArcDeflate packs the changed members, the same bytes everywhere; 3: `lang`
    /// <summary>A talk file that every translation of the game's texts brings, and a patch of the item descriptions doesn't.</summary>
    private const string Talk = "nativeWii/rom/jpn/id/msg_m001_pl000.arc";

    /// <summary>A source of game files: the file at `path` ("nativeWii/..." below files/), or null when it has none.</summary>
    public delegate byte[]? Files(string path);

    /// <summary>done files, files in all, the one being merged.</summary>
    public delegate void Progress(int done, int total, string path);

    /// <summary>An installed mod as the layer takes it: its package and what identifies this copy of it.</summary>
    public sealed class Mod
    {
        public readonly string Id, Version, Sha256, PackageFile;
        public readonly ModPackage.Manifest? Manifest;

        public Mod(string id, string version, string sha256, string packageFile, ModPackage.Manifest? manifest)
        {
            Id = id;
            Version = version;
            Sha256 = sha256;
            PackageFile = packageFile;
            Manifest = manifest;
        }

        public string Name => Manifest?.Name ?? Id;

        internal Mod In(string language)
        {
            var m = Manifest!.In(language);
            return m == Manifest ? this : new Mod(Id, Version, Sha256, PackageFile, m);
        }
    }

    /// <summary>What a build made (also read back from layer.json).</summary>
    public sealed class Result
    {
        public string Key = "", Base = "";
        public readonly List<string> Kept = new();                                           // apply order
        public readonly Dictionary<string, string> Refused = new();                          // id -> why (in order)
        public readonly List<string> RefusedOrder = new();
        public readonly Dictionary<string, List<string>> OverriddenBy = new();               // id -> mods that win some of its parts
        public readonly Dictionary<string, int> SharedWithPatch = new();                     // id -> members the patch changed too
        public readonly List<string> Files = new();                                          // disc paths in the layer
        public readonly Dictionary<string, string> Extra = new();                            // the caller's own notes (game file...)
        public bool Create;

        internal void Refuse(string id, string why)
        {
            if (!Refused.ContainsKey(id)) RefusedOrder.Add(id);
            Refused[id] = why;
        }
    }

    /// <summary>A mod refused while merging: the build starts again without it.</summary>
    private sealed class Refusal : Exception
    {
        public readonly string Id;
        /// <summary>Because of what the game file has, not because of the mod or the other mods.</summary>
        public readonly bool Disc;

        public Refusal(string id, string reason, bool disc = false) : base(reason)
        {
            Id = id;
            Disc = disc;
        }

        public static Refusal NotOriginal(string id, string path) => new(id, ModLayer.NotOriginal(path), true);
    }

    /// <summary>Common words of the two translations. A game file with one of them has hundreds in Talk, the Japanese one at most a few.</summary>
    private static readonly HashSet<string> Indonesian = new() { "yang", "aku", "kau", "ini", "itu", "jangan", "kalau", "tidak", "nggak", "dari" },
        English = new() { "the", "you", "to", "that", "is", "your", "this", "my", "and", "of" };
    private const int Translated = 100;
    private const uint Msg = 0x10C460E6, Asc = 0x5E0EF076;

    /// <summary>
    /// The language of the game file itself: "id" or "en" when it is a translated one (our ISO patch put into the disc), by the
    /// words of its Talk: its first MSG is glyph numbers, its ASC says which of them are letters. Else "ja", also when that
    /// can't be read (a damaged file).
    /// </summary>
    public static string DiscLanguage(Files disc)
    {
        try
        {
            var file = disc(Talk);
            if (!ArcFile.IsArc(file)) return "ja";
            byte[]? text = null, letters = null;
            foreach (var m in ArcFile.Parse(file!).Members)
            {
                if (text == null && m.Type == Msg) text = m.Content();
                if (letters == null && m.Type == Asc) letters = m.Content();
            }
            if (text == null || letters == null || text.Length < 16) return "ja";
            var glyphs = new char[0x1000];
            for (var c = 'A'; c <= 'z' && 8 + 2 * c + 1 < letters.Length; ++c)
            {
                var glyph = letters[8 + 2 * c] << 8 | letters[8 + 2 * c + 1];
                if (char.IsAsciiLetter(c) && glyph < glyphs.Length) glyphs[glyph] = char.ToLowerInvariant(c);
            }
            var units = (long)System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(text.AsSpan(8));
            if (units * 2 > text.Length - 16) return "ja";
            int indonesian = 0, english = 0;
            var word = new StringBuilder();
            for (var at = text.Length - (int)units * 2; at + 1 < text.Length; at += 2)
            {
                var code = text[at] << 8 | text[at + 1];
                var letter = code < glyphs.Length ? glyphs[code] : '\0';
                if (letter != 0)
                {
                    word.Append(letter);
                    continue;
                }
                if (Indonesian.Contains(word.ToString())) ++indonesian;
                else if (English.Contains(word.ToString())) ++english;
                word.Clear();
            }
            return Math.Max(indonesian, english) < Translated ? "ja" : indonesian > english ? "id" : "en";
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            return "ja";
        }
    }

    /// <summary>What tells our released translated discs apart: a caption file that is another one in each, and the smithy's texts.</summary>
    private const string Captions = "nativeWii/rom/demo/evm/evm029_01.arc", Smithy = "nativeWii/rom/jpn/tenka/smith.arc";
    private static readonly Dictionary<string, string> Discs = new()
    {
        ["961cb9058c9b4a2bab5e2b59b35c28e1c6e91e48"] = "Indonesian 1.3.2",
        ["b559afc1a9124f3deb90c8e0833e2a5cb53a5bef"] = "Indonesian 1.4.1",
        ["b2f569329ab6c7c2ee6c20ca10a97d21f8a90974"] = "English 1.0",
        ["0902e930d36dc155abfa2f59cf61e688b9708240"] = "English 1.0.1",
        ["dc6514a5576af60d6f38b4e38532389e7c66c1f2"] = "Japanese",
        ["8d7572e701299a48128e786149a039e91951c684"] = "Japanese with Indonesian item texts 1.0",
    };

    /// <summary>Which game file this is, for the log: "Japanese", "Indonesian 1.4.1", or that it is none of ours.</summary>
    public static string DiscName(Files disc, string language)
    {
        foreach (var path in new[] { Captions, Smithy })
        {
            try
            {
                if (disc(path) is { } file && Discs.TryGetValue(Sha1(file), out var name)) return name;
            }
            catch (Exception e) when (e is not OutOfMemoryException)
            {
                // no name for it, then
            }
        }
        return (language == "id" ? "Indonesian" : language == "en" ? "English" : "Japanese") + ", but none this app knows";
    }

    /// <summary>"jp" for the original game, else "&lt;patch id&gt;@&lt;version&gt;".</summary>
    public static string BaseTag(string? patchId, string? patchVersion) =>
        string.IsNullOrEmpty(patchId) ? "jp" : patchId + "@" + (patchVersion ?? "");

    /// <summary>
    /// The language the game talks on this base, which says what a package with `lang` ops plays: the game file's own without a
    /// patch or with one that leaves the talk alone, "en" for a patch with "en" as a part of its id (full-en), "id" for every
    /// other. It follows from the patch, its version and the game file, so it needs no place in the key.
    /// </summary>
    public static string Language(string baseTag, Files? patch, string discLanguage) =>
        patch?.Invoke(Talk) == null ? discLanguage : baseTag.Split('@')[0].Split('-', '_').Contains("en") ? "en" : "id";

    /// <summary>The layer key: sha1(MERGE + base + per mod in apply order id@version:sha256), hex.</summary>
    public static string Key(string baseTag, IEnumerable<Mod> applyOrder)
    {
        var s = new StringBuilder(Merge).Append(baseTag);
        foreach (var m in applyOrder) s.Append(m.Id).Append('@').Append(m.Version).Append(':').Append(m.Sha256);
        return Hex(SHA1.HashData(Encoding.UTF8.GetBytes(s.ToString())));
    }

    /// <summary>
    /// `applyOrder` in the one order that stands for every order that gives the same game (the app's ModLayer.canonical,
    /// which must give the same one): most mods have nothing to do with each other, and moving one of those must not make
    /// the files anew. Where the order says something, a pair stays as the player has it (Tied); among the rest the
    /// smallest id comes first. docs/sb3umod-spec.md "The order that counts"
    /// </summary>
    public static List<Mod> Canonical(IReadOnlyList<Mod> applyOrder)
    {
        // A skin made for a former id moves with its character past others (Follow), which may be tied to the skin: as it is.
        var former = applyOrder.SelectMany(m => m.Manifest?.FormerIds ?? new List<string>()).ToHashSet();
        if (applyOrder.Any(m => m.Manifest?.SkinOwners().Overlaps(former) == true)) return applyOrder.ToList();
        var after = new List<HashSet<int>>();     // for each mod: those below it that must stay below it
        var last = new Dictionary<string, int>();  // a file, or what else ties mods -> the highest one so far
        for (var i = 0; i < applyOrder.Count; ++i)
        {
            var m = applyOrder[i].Manifest;
            var below = new HashSet<int>();
            var ties = new HashSet<string>();
            foreach (var target in m?.Files ?? new List<ModPackage.Target>())
            {
                ties.Add(target.Path.ToLowerInvariant());
                if (target.SkinOf != null) ties.Add("skins");
            }
            if (m?.Characters.Count > 0) ties.Add("characters");
            foreach (var tie in ties)
            {
                if (last.TryGetValue(tie, out var other)) below.Add(other);
                last[tie] = i;
            }
            for (var j = 0; j < i; ++j) if (Tied(m, applyOrder[j].Manifest)) below.Add(j);
            after.Add(below);
        }
        var output = new List<Mod>();
        var left = Enumerable.Range(0, applyOrder.Count).ToList();
        while (left.Count > 0)
        {
            var next = left.Where(i => !after[i].Overlaps(left)).MinBy(i => applyOrder[i].Id, StringComparer.Ordinal);
            left.Remove(next);
            output.Add(applyOrder[next]);
        }
        return output;
    }

    /// <summary>
    /// Whether one of the two names the other: needs it, can't be on with it, is it under another id, or is a skin of it.
    /// One that can't be read (null) could be anything.
    /// </summary>
    private static bool Tied(ModPackage.Manifest? a, ModPackage.Manifest? b) =>
        a == null || b == null || NamesOther(a, b) || NamesOther(b, a) || a.SameAs(b);

    private static bool NamesOther(ModPackage.Manifest a, ModPackage.Manifest b) =>
        a.Requires.Contains(b.Id) || a.Conflicts.Contains(b.Id) || a.SkinOwners().Contains(b.Id);

    /// <summary>
    /// The mods whose texture packs play, lowest priority first: a pack is no part of the layer, so those the layer `kept`
    /// (merged in the order `applied`) go as the player has them. Only the skins that Follow moved go with their character.
    /// </summary>
    public static List<string> TextureOrder(IReadOnlyList<string> player, IReadOnlyList<string> applied, IReadOnlyList<string> kept) =>
        // Another order than the player's: Follow had nothing to move.
        player.SequenceEqual(applied) ? kept.ToList() : player.Where(kept.Contains).ToList();

    /// <summary>
    /// The rules checked before merging (app version, base, conflicts, requires): id -> why, for the mods that stay off,
    /// in the order found. `applyOrder` lowest priority first; a conflict keeps the higher one.
    /// </summary>
    public static List<KeyValuePair<string, string>> Precheck(IReadOnlyList<Mod> applyOrder, string? appVersion, string baseTag) =>
        Precheck(applyOrder, appVersion, baseTag, new List<KeyValuePair<string, string>>());

    /// <summary>Precheck, with `already` refused (while merging) before the conflicts and requires are weighed.</summary>
    public static List<KeyValuePair<string, string>> Precheck(IReadOnlyList<Mod> applyOrder, string? appVersion, string baseTag,
                                                              List<KeyValuePair<string, string>> already) =>
        Weigh(applyOrder, appVersion, baseTag, already, out _);

    /// <summary>
    /// Skins made for a former id of a character that is on (that id's own package being off): they paint the character
    /// under its present id, their paths and `requires` renamed. A mod that is nothing but such a skin comes right above
    /// the character when it is below. A former id stands for nothing else in `requires` (modpkg._follow).
    /// </summary>
    private static List<Mod> Follow(IReadOnlyList<Mod> kept)
    {
        var at = new Dictionary<string, int>();
        for (var i = 0; i < kept.Count; ++i) at[kept[i].Id] = i;
        var now = new Dictionary<string, string>();
        foreach (var m in kept) foreach (var old in m.Manifest?.FormerIds ?? new List<string>()) if (!at.ContainsKey(old)) now[old] = m.Id;
        if (now.Count == 0) return kept.ToList();
        var output = new List<Mod>();
        var above = new Dictionary<string, List<Mod>>();
        for (var i = 0; i < kept.Count; ++i)
        {
            var m = kept[i];
            var owners = m.Manifest?.Files.Select(t => t.SkinOf ?? "").Distinct().ToList() ?? new List<string>();
            var names = owners.Where(o => now.ContainsKey(o) && !m.Manifest!.Requires.Contains(now[o])).ToDictionary(o => o, o => now[o]);
            if (names.Count > 0) m = new Mod(m.Id, m.Version, m.Sha256, m.PackageFile, m.Manifest!.Repainting(names));
            if (owners.Count == 1 && names.TryGetValue(owners[0], out var owner) && at[owner] > i)
            {
                if (!above.TryGetValue(owner, out var waiting)) above[owner] = waiting = new List<Mod>();
                waiting.Add(m);
            }
            else output.Add(m);
            if (above.Remove(m.Id, out var skins)) output.AddRange(skins);
        }
        return output;
    }

    /// <summary>Precheck's answer, and in `kept` the mods that stay on in the order they are merged (Follow).</summary>
    private static List<KeyValuePair<string, string>> Weigh(IReadOnlyList<Mod> applyOrder, string? appVersion, string baseTag,
                                                            List<KeyValuePair<string, string>> already, out List<Mod> kept)
    {
        var refused = new OrderedMap(already);
        var baseId = baseTag.Contains('@') ? baseTag[..baseTag.IndexOf('@')] : baseTag;
        foreach (var m in applyOrder)
        {
            var mf = m.Manifest;
            if (refused.Contains(m.Id)) continue;
            if (mf == null)
            {
                refused.Put(m.Id, Tr.T("The mod package is damaged."));
            }
            else if (mf.AppMin.Length > 0 && appVersion != null && ModPackage.CompareVersions(appVersion, mf.AppMin) < 0)
            {
                refused.Put(m.Id, Tr.F("Needs SB3Utage %s or newer.", mf.AppMin));
            }
            else if (mf.LaterMoves)
            {
                refused.Put(m.Id, Tr.T("This mod needs a newer SB3Utage."));
            }
            else if (!mf.BasesAny && !mf.Tested.Contains(baseTag) && !mf.Tested.Contains(baseId))
            {
                refused.Put(m.Id, Tr.F("Made only for: %s.", string.Join(", ", mf.Tested)));
            }
        }
        // Conflicts: from the top of the list down, a mod is kept unless it clashes with one kept already.
        kept = new List<Mod>();
        for (var i = applyOrder.Count - 1; i >= 0; --i)
        {
            var m = applyOrder[i];
            if (refused.Contains(m.Id)) continue;
            Mod? clash = null;
            foreach (var k in kept)
            {
                if (m.Manifest!.Conflicts.Contains(k.Id) || k.Manifest!.Conflicts.Contains(m.Id) || m.Manifest.SameAs(k.Manifest)) clash = k;
            }
            if (clash != null) refused.Put(m.Id, Tr.F("Can't be on together with %s.", clash.Name));
            else kept.Insert(0, m);
        }
        kept = Follow(kept);
        // Requires: each one on and lower in priority; refusing one may break another, so until nothing changes.
        for (var again = true; again;)
        {
            again = false;
            for (var i = 0; i < kept.Count; ++i)
            {
                var m = kept[i];
                foreach (var need in m.Manifest!.Requires)
                {
                    var at = -1;
                    for (var j = 0; j < kept.Count; ++j) if (kept[j].Id == need) at = j;
                    if (at >= 0 && at < i) continue;
                    var needName = need;
                    foreach (var a in applyOrder) if (a.Id == need) needName = a.Name;
                    refused.Put(m.Id, at < 0 ? Tr.F("Needs the mod %s, turned on.", needName) : Tr.F("Needs %s below it in the list.", needName));
                    kept.RemoveAt(i);
                    again = true;
                    break;
                }
                if (again) break;
            }
        }
        return refused.Items;
    }

    /// <summary>An insertion-ordered id -> reason map (Java's LinkedHashMap: a put again keeps the first place).</summary>
    private sealed class OrderedMap
    {
        public readonly List<KeyValuePair<string, string>> Items;
        public OrderedMap(IEnumerable<KeyValuePair<string, string>> from) => Items = from.ToList();
        public bool Contains(string id) => Items.Any(e => e.Key == id);

        public void Put(string id, string why)
        {
            var at = Items.FindIndex(e => e.Key == id);
            if (at >= 0) Items[at] = new(id, why);
            else Items.Add(new(id, why));
        }
    }

    /// <summary>
    /// Which mods win parts of each mod (the same member, or the whole file), from the manifests alone: id -> the ids
    /// above it that override some of it. `applyOrder` lowest priority first.
    /// </summary>
    public static Dictionary<string, List<string>> Overrides(IReadOnlyList<Mod> applyOrder)
    {
        applyOrder = Follow(applyOrder);
        var output = new Dictionary<string, List<string>>();
        // Only a file two mods change can be won by one of them: a new character's own files, nearly all of a big mod's,
        // are nobody else's.
        var first = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var shared = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var m in applyOrder)
        {
            if (m.Manifest == null) continue;
            foreach (var target in m.Manifest.Files)
            {
                if (!first.TryAdd(target.Path, m.Id) && first[target.Path] != m.Id) shared.Add(target.Path);
            }
        }
        if (shared.Count == 0) return output;
        var owners = new Dictionary<string, Dictionary<string, string>>(StringComparer.OrdinalIgnoreCase);  // path -> member key, or "*": the whole file -> id
        foreach (var m in applyOrder)
        {
            if (m.Manifest == null) continue;
            foreach (var target in m.Manifest.Files)
            {
                if (!shared.Contains(target.Path)) continue;
                if (!owners.TryGetValue(target.Path, out var owner)) owners[target.Path] = owner = new Dictionary<string, string>();
                if (!target.Arc)
                {
                    // The whole file: every earlier part of it goes.
                    foreach (var id in owner.Values) if (id != m.Id) AddTo(output, id, m.Id);
                    owner.Clear();
                    owner["*"] = m.Id;
                    continue;
                }
                if (owner.TryGetValue("*", out var whole) && whole != m.Id && whole != target.SkinOf) AddTo(output, whole, m.Id);
                foreach (var op in target.Ops)
                {
                    owner.TryGetValue(op.Key, out var prev);
                    owner[op.Key] = m.Id;
                    if (prev != null && prev != m.Id && prev != target.SkinOf) AddTo(output, prev, m.Id);
                }
            }
        }
        return output;
    }

    private static readonly Regex FolderTag = new("<folder\\b[^>]*>", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex External = new("\\bexternal\\s*=\\s*\"([^\"]*)\"", RegexOptions.CultureInvariant);
    private static readonly Regex Disc = new("\\bdisc\\s*=\\s*\"([^\"]*)\"", RegexOptions.CultureInvariant);

    /// <summary>
    /// A Riivolution package at `root` (riivolution\*.xml beside its folders: an installed patch) as a source of files:
    /// its XMLs' folder patches with a disc path (external -&gt; disc; XMLs in name order, the later mapping wins, as the
    /// runtime takes them), else its S3HJ08 folder (every patch the launcher installs).
    /// </summary>
    public static Files RiivolutionFiles(string root)
    {
        var folders = new List<(string External, string Disc)>();  // both without outer slashes
        var xmlDir = Path.Combine(root, "riivolution");
        if (Directory.Exists(xmlDir))
        {
            var xmls = Directory.GetFiles(xmlDir).Where(f => f.EndsWith(".xml", StringComparison.OrdinalIgnoreCase)).ToArray();
            Array.Sort(xmls, StringComparer.Ordinal);
            foreach (var xml in xmls)
            {
                try
                {
                    foreach (Match tag in FolderTag.Matches(File.ReadAllText(xml, Encoding.UTF8)))
                    {
                        var e = External.Match(tag.Value);
                        var d = Disc.Match(tag.Value);
                        if (e.Success && d.Success) folders.Add((TrimSlashes(e.Groups[1].Value), TrimSlashes(d.Groups[1].Value)));
                    }
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException)
                {
                    // an unreadable XML maps nothing
                }
            }
        }
        if (folders.Count == 0) folders.Add(("S3HJ08/nativeWii", "nativeWii"));
        return path =>
        {
            for (var i = folders.Count - 1; i >= 0; --i)
            {
                var disc = folders[i].Disc;
                string rest;
                if (disc.Length == 0) rest = path;  // the whole disc
                else if (path.StartsWith(disc + "/", StringComparison.OrdinalIgnoreCase)) rest = path[(disc.Length + 1)..];
                else continue;
                var file = Path.Combine(root, folders[i].External.Replace('/', Path.DirectorySeparatorChar), rest.Replace('/', Path.DirectorySeparatorChar));
                if (File.Exists(file)) return File.ReadAllBytes(file);
            }
            return null;
        };
    }

    private static string TrimSlashes(string s) => s.Replace('\\', '/').Trim('/');

    /// <summary>The finished layer for `key` under `layers` (its marker written last), or null.</summary>
    public static string? Ready(string? layers, string? key)
    {
        if (layers == null || key == null) return null;
        var dir = Path.Combine(layers, key);
        return File.Exists(Path.Combine(dir, Marker)) ? dir : null;
    }

    /// <summary>
    /// Builds the layer for `applyOrder` (lowest priority first) over `patch` (null: the original game) into
    /// `layers`\&lt;key&gt;, written to a temporary folder first and renamed when whole; the other layers there are deleted.
    /// Thrown when it can't be made at all (the game file can't be read, no space); a mod that fails its checks is only
    /// left out (Result.Refused). Returns null when `cancel` was set.
    /// </summary>
    public static Result? Build(string layers, Files disc, Files? patch, IReadOnlyList<Mod> applyOrder, string baseTag, string? appVersion,
                                IReadOnlyDictionary<string, string>? extra, Progress? progress, CancellationToken cancel)
    {
        var key = Key(baseTag, applyOrder);
        Directory.CreateDirectory(layers);
        var temp = Path.Combine(layers, key + ".tmp-" + Environment.TickCount64.ToString("x") + "-" + Environment.ProcessId);
        var failedMerge = new List<KeyValuePair<string, string>>();
        var discLanguage = DiscLanguage(disc);
        var language = Language(baseTag, patch, discLanguage);
        Result result;
        try
        {
            while (true)
            {
                TryDelete(temp);
                // A mod refused while merging may break another's "requires": the rules are weighed again.
                var refused = Weigh(applyOrder, appVersion, baseTag, failedMerge, out var active);
                active = active.ConvertAll(m => m.In(language));
                result = new Result();
                foreach (var (id, why) in refused) result.Refuse(id, why);
                try
                {
                    if (!MergeInto(temp, disc, patch, active, appVersion, result, progress, cancel))
                    {
                        TryDelete(temp);
                        return null;
                    }
                    break;
                }
                catch (Refusal r)
                {
                    failedMerge.Add(new(r.Id, r.Disc && discLanguage != "ja" ? Tr.T("This mod needs the original Japanese game file, and yours "
                        + "has a patch in it already. Choose the original game file, then turn on the language patch in the Patch tab.") : r.Message));
                }
            }
            result.Key = key;
            result.Base = baseTag;
            if (extra != null) foreach (var (k, v) in extra) result.Extra[k] = v;
            result.Extra["disc_name"] = DiscName(disc, discLanguage);
            result.Extra["disc_language"] = discLanguage;
            WriteXml(Path.Combine(temp, "riivolution"), result.Create);
            WriteText(Path.Combine(temp, Marker), ToJson(result));
            var done = Path.Combine(layers, key);
            TryDelete(done);
            MoveDirectory(temp, done);
        }
        catch
        {
            TryDelete(temp);
            throw;
        }
        Tidy(layers, key);
        return result;
    }

    /// <summary>Deletes the layers of other mod lists or patches (made again when they come back: they are small).</summary>
    public static void Tidy(string layers, string? key)
    {
        if (!Directory.Exists(layers)) return;
        foreach (var other in Directory.EnumerateFileSystemEntries(layers).ToList())
        {
            var name = Path.GetFileName(other);
            if (name == key) continue;
            // Another build in progress is left alone for a while.
            if (name.Contains(".tmp-") && (DateTime.UtcNow - Directory.GetLastWriteTimeUtc(other)).TotalMinutes < 10) continue;
            TryDelete(other);
        }
    }

    /// <summary>The merge into `output`; false when cancelled.</summary>
    private static bool MergeInto(string output, Files disc, Files? patch, List<Mod> active, string? appVersion, Result result, Progress? progress,
                                  CancellationToken cancel)
    {
        var paths = new SortedSet<string>(StringComparer.Ordinal);
        var targets = new Dictionary<string, Dictionary<string, ModPackage.Target>>();  // mod id -> path -> what it does to it
        foreach (var m in active)
        {
            var own = new Dictionary<string, ModPackage.Target>();
            foreach (var target in m.Manifest!.Files)
            {
                paths.Add(target.Path);
                own[target.Path] = target;
            }
            targets[m.Id] = own;
        }
        var packages = new Dictionary<string, ModPackage>();
        var pieces = new Pieces(disc);
        var overriddenBy = new Dictionary<string, List<string>>();
        var shared = new Dictionary<string, int>();
        var orderedShared = new List<string>();
        var create = false;
        try
        {
            foreach (var m in active)
            {
                try
                {
                    packages[m.Id] = ModPackage.Open(m.PackageFile);
                    ModSign.Check(m.PackageFile, m.Manifest!, appVersion ?? "", m.Manifest!.IsReserved109);  // (a player's own from before an id was reserved stays)
                }
                catch (IOException e)
                {
                    throw new Refusal(m.Id, e.Message);
                }
            }
            var done = 0;
            foreach (var path in paths)
            {
                if (cancel.IsCancellationRequested) return false;
                progress?.Invoke(done, paths.Count, path);
                pieces.Drop();
                // Draft 3: a copy (From) starts from its source as the base has it; its ops are the source's.
                var sourcePath = path;
                string? copier = null;
                foreach (var m in active)
                {
                    if (!targets[m.Id].TryGetValue(path, out var t) || t.From == null) continue;
                    sourcePath = t.From;
                    copier = m.Id;
                }
                if (copier != null)
                {
                    if (disc(path) != null) throw new Refusal(copier, NotOriginal(path));
                    create = true;
                }
                // What a skin's differences are measured against: these members as the character's own package makes them.
                var measured = new HashSet<string>();
                foreach (var m in active)
                {
                    if (!targets[m.Id].TryGetValue(path, out var t) || t.SkinOf == null) continue;
                    foreach (var op in t.Ops) if (op.Kind == "patch") measured.Add(op.Key);
                }
                var own = new Dictionary<string, byte[]?>();
                var original = disc(sourcePath);
                var fromPatch = patch?.Invoke(sourcePath);
                var current = fromPatch ?? original;
                var patched = fromPatch != null;
                ArcFile? arc = null, originalArc = null;
                List<string>? originalKeys = null;
                var owner = new Dictionary<string, string>();
                string? wholeOwner = null;
                foreach (var m in active)
                {
                    if (!targets[m.Id].TryGetValue(path, out var target)) continue;
                    var pkg = packages[m.Id];
                    if (target.OrigSize >= 0 && original == null) throw Refusal.NotOriginal(m.Id, path);
                    if (!target.Arc)
                    {
                        var op = target.Ops[0];
                        var made = Made(m, pkg, op, original, path)!;
                        if (wholeOwner != null && wholeOwner != m.Id) AddTo(overriddenBy, wholeOwner, m.Id);
                        foreach (var prev in owner.Values) if (prev != m.Id) AddTo(overriddenBy, prev, m.Id);
                        owner.Clear();
                        if (wholeOwner == null && patched && !(original != null && fromPatch.AsSpan().SequenceEqual(original)))
                        {
                            Count(shared, orderedShared, m.Id);
                        }
                        wholeOwner = m.Id;
                        if (original == null && fromPatch == null) create = true;
                        current = made;
                        arc = null;
                        if (measured.Count > 0) OwnMembers(made, measured, own);
                        continue;
                    }
                    if (target.SkinOf != null)
                    {
                        // A skin: members into the ARC of an extra character lower in the order.
                        if (!targets.TryGetValue(target.SkinOf, out var owned) || !owned.ContainsKey(path) || current == null)
                        {
                            throw new Refusal(m.Id, Tr.F("The mod %s has no %s: this mod is for another version of it.", target.SkinOf, Display(path)));
                        }
                        try
                        {
                            arc ??= ArcFile.Parse(current);
                        }
                        catch (InvalidDataException)
                        {
                            throw new Refusal(m.Id, NotOriginal(path));
                        }
                        foreach (var op in target.Ops)
                        {
                            byte[]? source = null;
                            if (op.Kind == "patch" && (!own.TryGetValue(op.Key, out source) || source == null
                                    || source.Length != op.SrcSize || Sha1(source) != op.SrcSha1))
                            {
                                throw new Refusal(m.Id, OtherVersion(m, target.SkinOf, active, path));
                            }
                            var made = op.CopyPath != null ? pieces.Read(m, op, null) : Checked(m, pkg, op, source, path);
                            owner.TryGetValue(op.Key, out var prev);
                            owner[op.Key] = m.Id;
                            // (the character itself is meant to be changed: only another skin's work is "overridden")
                            if (prev != null && prev != m.Id && prev != target.SkinOf) AddTo(overriddenBy, prev, m.Id);
                            var @base = arc.Find(op.Key);
                            if (@base != null) @base.Set(made, op.Flags);
                            else arc.Insert(InsertAt(arc, Array.Empty<string>(), op), op.Member, op.Type, op.Flags, made);
                        }
                        continue;
                    }
                    if (original == null) throw Refusal.NotOriginal(m.Id, path);
                    if (originalArc == null)
                    {
                        try
                        {
                            originalArc = ArcFile.Parse(original);
                        }
                        catch (InvalidDataException)
                        {
                            throw Refusal.NotOriginal(m.Id, path);
                        }
                    }
                    if (arc == null)
                    {
                        if (current == null) throw Refusal.NotOriginal(m.Id, path);
                        try
                        {
                            arc = ArcFile.Parse(current);
                        }
                        catch (InvalidDataException)
                        {
                            if (ReferenceEquals(current, original)) throw Refusal.NotOriginal(m.Id, path);
                            throw new PatchException(Tr.F("The patch's %s is damaged. Install the patch again.", Display(path)));
                        }
                    }
                    if (wholeOwner != null && wholeOwner != m.Id) AddTo(overriddenBy, wholeOwner, m.Id);
                    if (measured.Count > 0) OwnMembers(original, measured, own);
                    foreach (var op in target.Ops)
                    {
                        var key = op.Key;
                        var source = op.Kind == "add" ? null : originalArc.Find(key);
                        byte[]? made;
                        if (op.CopyPath != null)
                        {
                            made = pieces.Read(m, op, op.CopyPath == sourcePath ? originalArc : null);
                        }
                        else
                        {
                            try
                            {
                                made = Made(m, pkg, op, source?.Content(), path);
                            }
                            catch (InvalidDataException)
                            {
                                throw Refusal.NotOriginal(m.Id, path);
                            }
                        }
                        if (measured.Contains(key)) own[key] = made;
                        owner.TryGetValue(key, out var prev);
                        owner[key] = m.Id;
                        if (prev != null && prev != m.Id) AddTo(overriddenBy, prev, m.Id);
                        var @base = arc.Find(key);
                        if (@base != null && prev == null && wholeOwner == null && patched && ChangedByPatch(@base, originalArc.Find(key)))
                        {
                            Count(shared, orderedShared, m.Id);
                        }
                        if (op.Kind == "remove")
                        {
                            if (@base != null) arc.Members.Remove(@base);
                        }
                        else if (@base != null)
                        {
                            @base.Set(made!, op.Flags);
                        }
                        else
                        {
                            // Where it stood in the original: a translated disc may lack it, then the package says it.
                            var order = source == null && op.Kind != "add" ? pkg.Discs().Order.GetValueOrDefault(sourcePath) : null;
                            order ??= originalKeys ??= originalArc.Members.ConvertAll(x => x.Key);
                            arc.Insert(InsertAt(arc, order, op), op.Member, op.Type, op.Flags, made!);
                        }
                    }
                }
                var bytes = arc != null ? arc.ToBytes() : current;
                if (bytes == null) continue;  // nothing to write (cannot happen: a target always makes a file)
                WriteFile(Path.Combine(output, Folder, Display(path).Replace('/', Path.DirectorySeparatorChar)), bytes);
                result.Files.Add(path);
                ++done;
            }
            progress?.Invoke(done, paths.Count, "");
        }
        finally
        {
            foreach (var p in packages.Values) p.Dispose();
            ArcFile.DonePacking();
        }
        foreach (var m in active) result.Kept.Add(m.Id);
        // Draft 3: the extra characters of the applied mods, for the runtime (utage_roster.cpp).
        var roster = RosterToml(active);
        if (roster != null)
        {
            void Add(string name, byte[] bytes)
            {
                WriteFile(Path.Combine(output, Folder, "roster", name), bytes);
                result.Files.Add("nativeWii/roster/" + name);
            }
            Add("roster.toml", new UTF8Encoding(false).GetBytes(roster));
            // the select pages' title canvas (the runtime draws each page's title into it)
            Add("select.arc", Convert.FromBase64String(SelectArc));
            // element 7's (quake) icon for the element panes (utage_element7.cpp)
            Add("element7.arc", Convert.FromBase64String(Element7Arc));
            create = true;
        }
        foreach (var (id, by) in overriddenBy) result.OverriddenBy[id] = by;
        foreach (var id in orderedShared) result.SharedWithPatch[id] = shared[id];
        result.Create = create;
        return true;
    }

    // --- extra characters (draft 3) ---------------------------------------------------------------------

    private const string RosterBaseTitle = "Basara 3 Utage";

    /// <summary>The select screen's page groups in page order after the game's own page (modpkg.ROSTER_GROUPS).</summary>
    public static readonly IReadOnlyList<(string Id, string Title)> RosterGroups = new[]
    {
        ("b4s", "Basara 4 Sumeragi"), ("b2h", "Basara 2 Heroes"), ("yd", "Sanada Yukimura-den"), ("npc", "Utage NPC Generals"), ("mod", "Mods"),
    };

    /// <summary>A character's own element on the select screen (modpkg.ROSTER_ELEMENTS).</summary>
    public static readonly IReadOnlyList<string?> RosterElements = new[] { "fire", "lightning", "dark", "light", "ice", "wind", "quake" };

    /// <summary>nativeWii/roster/element7.arc, element 7's (quake) icon: the bytes of modpkg.ELEMENT7_ARC_B64.</summary>
    private const string Element7Arc =
        "AENSQQAHAAFyb3N0ZXJcZWxlbWVudDdcaWNvbgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d6wAABKAABAoCAAAAWH"
        + "ja7dnBa9tWAAZweaI4l23Jf5AsYUluHhvsmikuTcwYoWQstwXJGp69NpBm0GOaWJu8auCDDj740KRWiMEq8cEHHXSwizV0UIYHOTSHwOxNAQeU4kIHOSx7"
        + "T7KytY3pxugY9PsJ50nW05Pa8L2n98IsXV1kGOZb8hllLsGvird+P6d7d0aZYeaN1ZWVNXKwRD5T5BM5p+cif7nghv+TfLNe6de5vN4XF/UKpJxhBli8uh"
        + "Qjdeh59vz8fD2ou77kn1xn6PGV51r+DwzTW47EGJkLjmP+dwuMqs0wSlJP1z1t2vQMvWiF/6mqtuBfZXrlhCLMMEXXcMz9raFBd5C5GLkDAwCvTOy5VNOM"
        + "BgmWOZrgWmWUWY4Ujw1H1WoVkt35ulfNFDSFL1p5gWyb5r42RPfULD26ZCPfalOm5+/zpNamuun/zPrXZw29YC2TrldPkJYVlbRc0Kp3615wvuiGzxb0Hg"
        + "yjp2nvMcwY5Gm06bD/edm/DOD1NcMUrKDUM/0y0S/TZBR2tqJ5wagEWSX58lNazSh8mN+XbWH2Sa+wTY54M+6lFKH08Gm5l1O43U6VzfOO1pMPLHPizO6m"
        + "bNGRejl30hZt0b+a3KW4EbRhi5WGSkpHaibVDXpmK2o6hhM8CX1KNavwejq4H+mLrODVSc/0y0S/TM/gFw/Qz/mgMsz5oPIi4cFev1Q4P7P3dxsK1xSflr"
        + "2Uyh9Fad53H9KjA6spduccySbnjqIk55J7jR79uTlSuBnjeZ7mfa9D3iI2W1KpQVs3JyqderzAhzl/oRRoP1DNhDkfVAIg/383/2pYZmmp+lkvbHSvHUYV"
        + "oTbhj+dkJCcJlwsb7lyv3CtXWYM1J2yxmzqK1pN7nV7uzG6TkZ2O745Gk16P19i9zl5nt1HpdFOOVGMP3DPbkSod0kLOjLcnH7n1OG2b9BCSJ3sp2lP0cv"
        + "Q9wZZK23lBEaoZWp/m3ZHq8fxHtDTGFQ75B/gH+U88Ow8oWH7Os4oQvPcrfDAPUDfDeUGVpWlvkyyT8ZzkudSosc1kS1Lo7Hx7t9HaCUZzmtVwVLfpqM42"
        + "43aSvMXHa+O0nzBYe4f2DJVOq9nSmmKNbT9wFTvZkx+59Fq/hSTZpOass/NkuBlvZ35773AozPnBDwarcHq6W6k06FPu/Vz6xSDzgou8J56dB4TzAoDXXm"
        + "Twapg8G6zz0bW/fDboF0bJfqhoKYLM3fuV1Pnup4/dU33uyfV2qzz/zhg/plqGc/h9d7/5jTFh5Gqy++PJiMLJY2qJ1tdI76HwpyP1k+aJ99jIyWMyp00q"
        + "HJ1L+O8cwr1jw/FOuw9qbOm+/m7xjj5vnpLZvlfTC5bpbQ3RvwFU08a+Ni3PVu/ms3QNcLn/Zxr2/XCdLxLBLxjgVb4/KMKVT+ne8Avngt6jaAW9h+nR3m"
        + "O5v9749uMYE6zmlxOmv7q/wBSPgwSHPRJdzb+8ZQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAID/hbcWxdtrX6+K"
        + "t6Y++eyD69P+d2+KX4k3xJtrH37+pbBy8180/gdgt/Hw";

    /// <summary>nativeWii/roster/select.arc, the page title canvas: the bytes of modpkg.SELECT_ARC_B64.</summary>
    private const string SelectArc =
        "AENSQQAHAAFyb3N0ZXJcc2VsZWN0XHRpdGxlAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d6wAAAOMACAoCAAAAWH"
        + "ja7c09SgQxGAbgb1bsRDzClmtn4QFstrWQAadSUFIIKwszWbC08woewjMas1FEZKxsnyfk78ubJIZ1HxEvtS9jxt2YpvdSF123jJNYjNttrruh9tW+WtrZ"
        + "jwuPbexqe/vKzOduvnOvdb6IP/Tr4axm9ucHpZTnlu3a/7H4vHf462UAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAACYc9ynp7wb07S6vD6/Om21oylt0n2+zQ95k/7z+Af+PB4b";

    /// <summary>
    /// roster.toml: the page groups, then one [[character]] per extra character of `active`, lowest priority first; null
    /// when none. The same text as the app's and tools/sb3umod's.
    /// </summary>
    public static string? RosterToml(IReadOnlyList<Mod> active)
    {
        static string Q(string s) => ModPackage.Quote(s);
        // A TOML float: 100 is written 100.0.
        static string Real(double v)
        {
            var s = v.ToString("R", CultureInfo.InvariantCulture);
            return s.Contains('.') || s.Contains('E') ? s : s + ".0";
        }
        var s = new StringBuilder("# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).\nformat = 1\n");
        s.Append("base_title = ").Append(Q(RosterBaseTitle)).Append("\n\n");
        foreach (var (id, title) in RosterGroups) s.Append("[[group]]\nid = ").Append(Q(id)).Append("\ntitle = ").Append(Q(title)).Append("\n\n");
        var any = false;
        foreach (var m in active)
        {
            foreach (var c in m.Manifest!.Characters)
            {
                any = true;
                var folder = ModPackage.CharacterDir(m.Id, c.Id);
                var files = m.Manifest.Files.Where(t => t.Path.StartsWith(folder + "/", StringComparison.Ordinal))
                             .Select(t => t.Path[(folder.Length + 1)..]).OrderBy(f => f, StringComparer.Ordinal);
                s.Append("[[character]]\n");
                s.Append("key = ").Append(Q(m.Id + "/" + c.Id)).Append('\n');
                s.Append("mod_version = ").Append(Q(m.Version)).Append('\n');
                s.Append("base = ").Append(c.Base).Append('\n');
                s.Append("costume = ").Append(c.Costume).Append('\n');
                s.Append("name_en = ").Append(Q(c.NameEn)).Append('\n');
                s.Append("name_id = ").Append(Q(c.NameId.Length == 0 ? c.NameEn : c.NameId)).Append('\n');
                s.Append("name_ja = ").Append(Q(c.NameJa)).Append('\n');
                s.Append("unlock = ").Append(Q(c.Unlock)).Append('\n');
                s.Append("group = ").Append(Q(c.Group)).Append('\n');
                if (c.Element != null) s.Append("element = ").Append(Q(c.Element)).Append('\n');
                if (c.Stats != null) s.Append("stats = [").Append((long)c.Stats[0]).Append(", ").Append(Real(c.Stats[1])).Append(", ").Append(Real(c.Stats[2])).Append("]\n");
                s.Append("ui_tag = ").Append(Q(UiTag(m.Manifest!.NamesId, c.Id))).Append('\n');
                if (c.OwnNames) s.Append("name_tag = ").Append(Q(NameTag(m.Manifest!.NamesId, c.Id))).Append('\n');
                if (c.HideWeaponSlots.Count > 0) s.Append("hide_weapon_slots = [").Append(string.Join(", ", c.HideWeaponSlots)).Append("]\n");
                if (c.WeaponAttack.Count > 0) s.Append("weapon_attack = [").Append(string.Join(", ", c.WeaponAttack)).Append("]\n");
                s.Append("dir = ").Append(Q("/" + folder)).Append('\n');
                s.Append("files = [").Append(string.Join(", ", files.Select(Q))).Append("]\n\n");
            }
        }
        return any ? s.ToString() : null;
    }

    /// <summary>The member names of a character's ui.arc / portrait.arc: roster\&lt;tag&gt;\face, \cg, \name.</summary>
    public static string UiTag(string modId, string charId) => Sha1(Encoding.UTF8.GetBytes(modId + "/" + charId))[..10];

    /// <summary>A character's own resource-name token: 'r' + 4 base-36 digits of its ui tag (modpkg.name_tag).</summary>
    public static string NameTag(string modId, string charId)
    {
        var v = Convert.ToInt64(UiTag(modId, charId), 16) % (36L * 36 * 36 * 36);
        var s = new char[4];
        for (var i = 3; i >= 0; --i, v /= 36) s[i] = "0123456789abcdefghijklmnopqrstuvwxyz"[(int)(v % 36)];
        if (s[0] == 'p') s[0] = 'q';
        return "r" + new string(s);
    }

    private static void Count(Dictionary<string, int> counts, List<string> order, string id)
    {
        if (!counts.ContainsKey(id)) order.Add(id);
        counts[id] = counts.GetValueOrDefault(id) + 1;
    }

    /// <summary>
    /// What `op` makes on this disc, whose member (or whole file) is `have`, null when it has none (null for a remove). Told by
    /// checksums alone: from the original; on a translated disc also when it has the result already, or by a way in the package.
    /// </summary>
    private static byte[]? Made(Mod m, ModPackage pkg, ModPackage.Op op, byte[]? have, string path)
    {
        if (op.Kind == "add") return Checked(m, pkg, op, null, path);
        var remove = op.Kind == "remove";
        var sha1 = have == null ? "" : Sha1(have);
        if (sha1 == op.SrcSha1 && have!.Length == op.SrcSize) return remove ? null : Checked(m, pkg, op, have, path);
        if (remove ? have == null : sha1 == op.DstSha1) return have;
        string? way;
        try
        {
            way = pkg.Discs().Way(sha1, op);
        }
        catch (IOException e)
        {
            throw new Refusal(m.Id, e.Message);
        }
        if (way != null) return remove ? null : Checked(m, pkg, op, way, way.EndsWith(".vcdiff", StringComparison.Ordinal), have, path);
        throw have != null ? Refusal.NotOriginal(m.Id, path) : new Refusal(m.Id,
            Tr.F("Your game's %s has no %s: the mod is for another version of the game.", Display(path), op.Member), true);
    }

    /// <summary>
    /// The members an `add` takes from the player's own disc (`copy`), never from the patch over it. Of the ARCs it has to open
    /// for them only the last one is held, and none once the file they go into is made.
    /// </summary>
    private sealed class Pieces
    {
        private readonly Files disc;
        private string? path;
        private ArcFile? arc;

        public Pieces(Files disc) => this.disc = disc;

        public void Drop()
        {
            path = null;
            arc = null;
        }

        /// <summary>The member `op` names, checked; `open`: the original's ARC of that path when it is read already, else null.</summary>
        public byte[] Read(Mod m, ModPackage.Op op, ArcFile? open)
        {
            if (open == null && op.CopyPath != path)
            {
                Drop();
                var file = disc(op.CopyPath!);
                try
                {
                    if (file != null) arc = ArcFile.Parse(file);
                }
                catch (InvalidDataException)
                {
                    // no ARC: it has no such member
                }
                path = op.CopyPath;
            }
            var member = (open ?? arc)?.Find(op.CopyKey);
            byte[]? made = null;
            try
            {
                if (member != null && member.Size == op.DstSize) made = member.Content();
            }
            catch (InvalidDataException)
            {
                // a damaged one
            }
            if (made == null || Sha1(made) != op.DstSha1) throw Refusal.NotOriginal(m.Id, op.CopyPath!);
            return made;
        }
    }

    /// <summary>The checked result of a patch, replace or add op.</summary>
    private static byte[] Checked(Mod m, ModPackage pkg, ModPackage.Op op, byte[]? source, string path) =>
        Checked(m, pkg, op, op.Payload!, op.Kind == "patch", source, path);

    /// <summary>The same from `name` in the package: a difference from `source`, or the result whole.</summary>
    private static byte[] Checked(Mod m, ModPackage pkg, ModPackage.Op op, string name, bool difference, byte[]? source, string path)
    {
        byte[] made;
        try
        {
            var payload = pkg.Payload(name, 256L << 20);
            made = difference ? Vcdiff.Decode(source!, payload, (int)op.DstSize) : payload;
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            throw new Refusal(m.Id, Tr.T("The mod package is damaged.") + " (" + Display(path) + ")");
        }
        if (made.Length != op.DstSize || Sha1(made) != op.DstSha1) throw new Refusal(m.Id, Tr.T("The mod package is damaged.") + " (" + Display(path) + ")");
        return made;
    }

    /// <summary>Whether the patch's member differs from the original's (its content, not only its stream).</summary>
    private static bool ChangedByPatch(ArcFile.Member @base, ArcFile.Member? original)
    {
        if (original == null) return true;
        if (@base.SameStream(original)) return false;
        if (@base.Size != original.Size) return true;
        try
        {
            return !@base.Content().AsSpan().SequenceEqual(original.Content());
        }
        catch (InvalidDataException)
        {
            return true;
        }
    }

    /// <summary>The members of `arc` (a file's bytes) that skins are measured against, into `own`.</summary>
    private static void OwnMembers(byte[] arc, HashSet<string> measured, Dictionary<string, byte[]?> own)
    {
        try
        {
            var file = ArcFile.Parse(arc);
            foreach (var key in measured)
            {
                var member = file.Find(key);
                if (member != null) own[key] = member.Content();
            }
        }
        catch (InvalidDataException)
        {
            own.Clear();  // no ARC: the skin says that it doesn't fit
        }
    }

    /// <summary>Why a skin's difference doesn't fit the character that is on, and which of the two is the older one.</summary>
    private static string OtherVersion(Mod skin, string character, List<Mod> active, string path)
    {
        var on = active.LastOrDefault(m => m.Id == character);
        var (name, have) = (on?.Name ?? character, on?.Version ?? "");
        if (!skin.Manifest!.MadeFor.TryGetValue(character, out var made) || made == have)
        {
            return Tr.F("This mod is for another version of %1$s: %2$s is different in it.", name, Display(path));
        }
        return Tr.F("Made for %1$s %2$s. You have %3$s, and what this mod changes is different in it.", name, made, have) + " "
            + (ModPackage.CompareVersions(have, made) < 0 ? Tr.F("Update %s first.", name) : Tr.T("The mod needs an update from its maker."));
    }

    /// <summary>Where a member the base lacks goes: after `after`, else after its neighbour in the original, else last.</summary>
    private static int InsertAt(ArcFile arc, IReadOnlyList<string> original, ModPackage.Op op)
    {
        if (op.After != null)
        {
            var at = arc.IndexOf(op.After);
            if (at >= 0) return at + 1;
        }
        var inOriginal = -1;
        for (var i = 0; op.Kind != "add" && inOriginal < 0 && i < original.Count; ++i) if (original[i] == op.Key) inOriginal = i;
        for (var i = inOriginal - 1; i >= 0; --i)
        {
            var at = arc.IndexOf(original[i]);
            if (at >= 0) return at + 1;
        }
        return op.Kind == "add" || inOriginal < 0 ? arc.Members.Count : 0;
    }

    private static void AddTo(Dictionary<string, List<string>> map, string id, string by)
    {
        if (!map.TryGetValue(id, out var list)) map[id] = list = new List<string>();
        if (!list.Contains(by)) list.Add(by);
    }

    private static string NotOriginal(string path) =>
        Tr.F("Your game's %s isn't the original disc's, so the mod can't be put on it.", Display(path));

    /// <summary>A disc path as players know it: rom/player/pl008/pl008.arc.</summary>
    public static string Display(string path) =>
        path.StartsWith("nativeWii/", StringComparison.Ordinal) ? path["nativeWii/".Length..] : path;

    /// <summary>The layer's Riivolution XML (tools/sb3umod writes the same).</summary>
    public static string Xml(bool create) =>
        "<wiidisc version=\"1\" root=\"\">\n"
        + "  <id game=\"S3H\" disc=\"0\" version=\"0\" />\n"
        + "  <options>\n"
        + "    <section name=\"Sengoku Basara 3 Utage (Mods)\">\n"
        + "      <option name=\"Mods\" default=\"1\">\n"
        + "        <choice name=\"Aktif\">\n"
        + "          <patch id=\"sb3umods\" />\n"
        + "        </choice>\n"
        + "      </option>\n"
        + "    </section>\n"
        + "  </options>\n"
        + "  <patch id=\"sb3umods\">\n"
        + "    <folder external=\"/" + Folder + "\" disc=\"/nativeWii\" create=\"" + (create ? "true" : "false") + "\" recursive=\"true\" />\n"
        + "  </patch>\n"
        + "</wiidisc>\n";

    private static void WriteXml(string dir, bool create)
    {
        Directory.CreateDirectory(dir);
        WriteText(Path.Combine(dir, XmlName), Xml(create));
    }

    // --- layer.json -------------------------------------------------------------------------------------

    public static string ToJson(Result r)
    {
        static string Q(string? s) => ModPackage.Quote(s ?? "");
        static string L(IEnumerable<string> items) => "[" + string.Join(", ", items.Select(Q)) + "]";
        var s = new StringBuilder("{\n");
        s.Append(" \"key\": ").Append(Q(r.Key)).Append(",\n");
        s.Append(" \"base\": ").Append(Q(r.Base)).Append(",\n");
        s.Append(" \"kept\": ").Append(L(r.Kept)).Append(",\n");
        s.Append(" \"refused\": {").Append(string.Join(", ", r.RefusedOrder.Select(id => Q(id) + ": " + Q(r.Refused[id])))).Append("},\n");
        s.Append(" \"overridden_by\": {").Append(string.Join(", ", r.OverriddenBy.Select(e => Q(e.Key) + ": " + L(e.Value)))).Append("},\n");
        s.Append(" \"shared_with_patch\": {").Append(string.Join(", ", r.SharedWithPatch.Select(e => Q(e.Key) + ": " + e.Value))).Append("},\n");
        s.Append(" \"extra\": {").Append(string.Join(", ", r.Extra.Select(e => Q(e.Key) + ": " + Q(e.Value)))).Append("},\n");
        s.Append(" \"create\": ").Append(r.Create ? "true" : "false").Append(",\n");
        s.Append(" \"files\": ").Append(L(r.Files)).Append("\n}\n");
        return s.ToString();
    }

    /// <summary>The most a layer.json is read of. It names every file of the layer: four characters have about 200 KB.</summary>
    private const long InfoMax = 32L << 20;

    /// <summary>The layer's list for its notes (Result.Extra "mods"): "id version checksum" each, lowest priority first.</summary>
    public static string Names(IEnumerable<Mod> applyOrder) =>
        string.Join(", ", applyOrder.Select(m => m.Id + " " + m.Version + " " + m.Sha256[..Math.Min(8, m.Sha256.Length)]));

    /// <summary>Why the layer of `key` has to be made, in words for the log ("the mods changed: +azai 0.97 1a2b3c4d"); `now`: what it is made from besides the mods and the patch ("game", "signed").</summary>
    public static string WhyAnew(string layers, string key, string baseTag, IReadOnlyList<Mod> applyOrder, IReadOnlyDictionary<string, string> now)
    {
        if (Ready(layers, key) is { } dir)
        {
            if (ReadInfo(dir) is not { } made) return "its " + Marker + " can't be read";
            if (made.Extra.GetValueOrDefault("game") != now.GetValueOrDefault("game")) return "the game file changed (another one, or its size or date)";
            if (LeftOut(made, now.GetValueOrDefault("version"))) return "SB3Utage changed (" + made.Extra.GetValueOrDefault("version") + " -> " + now.GetValueOrDefault("version") + "), and it left something out before";
            return made.Extra.GetValueOrDefault("signed") != now.GetValueOrDefault("signed") ? "the rule of signed mods changed" : "nothing changed (?)";
        }
        var last = !Directory.Exists(layers) ? null : new DirectoryInfo(layers).GetDirectories().Where(d => File.Exists(Path.Combine(d.FullName, Marker)))
            .OrderByDescending(d => File.GetLastWriteTimeUtc(Path.Combine(d.FullName, Marker))).Select(d => ReadInfo(d.FullName)).FirstOrDefault(r => r != null);
        if (last == null) return "there was none";
        var why = new List<string>();
        if (last.Base != baseTag) why.Add("the patch changed: " + last.Base + " -> " + baseTag);
        string? was = last.Extra.GetValueOrDefault("mods"), names = Names(applyOrder);
        if (was != names)
        {
            string[] old = was?.Split(", ") ?? Array.Empty<string>(), list = names.Split(", ");
            var diff = string.Concat(list.Except(old).Select(m => " +" + m).Concat(old.Except(list).Select(m => " -" + m)));
            why.Add("the mods changed" + (was == null ? "" : diff.Length > 0 ? ":" + diff : ": their order"));
        }
        return why.Count > 0 ? string.Join("; ", why) : "this launcher merges in another way";
    }

    /// <summary>
    /// Whether another version than `version` made this layer and left a mod out, or didn't know what one asks for ("later"):
    /// this version may take it (a mod for 1.1.0, installed with 1.0.9, stayed off after the update).
    /// </summary>
    public static bool LeftOut(Result made, string? version) =>
        made.Extra.GetValueOrDefault("version") != version && (made.Refused.Count > 0 || made.Extra.ContainsKey("later"));

    /// <summary>layer.json of the layer at `dir`, or null.</summary>
    public static Result? ReadInfo(string? dir)
    {
        if (dir == null) return null;
        var marker = Path.Combine(dir, Marker);
        try
        {
            if (!File.Exists(marker) || new FileInfo(marker).Length > InfoMax) return null;
            using var document = JsonDocument.Parse(File.ReadAllText(marker, Encoding.UTF8));
            var o = document.RootElement;
            if (o.ValueKind != JsonValueKind.Object) return null;
            var r = new Result { Key = Text(o, "key"), Base = Text(o, "base") };
            foreach (var v in JsonArray(o, "kept")) r.Kept.Add(Text(v));
            foreach (var v in JsonArray(o, "files")) r.Files.Add(Text(v));
            foreach (var e in JsonObject(o, "refused")) r.Refuse(e.Name, Text(e.Value));
            foreach (var e in JsonObject(o, "overridden_by")) r.OverriddenBy[e.Name] = e.Value.ValueKind == JsonValueKind.Array ? e.Value.EnumerateArray().Select(Text).ToList() : new();
            foreach (var e in JsonObject(o, "shared_with_patch")) if (e.Value.TryGetInt32(out var n)) r.SharedWithPatch[e.Name] = n;
            foreach (var e in JsonObject(o, "extra")) r.Extra[e.Name] = Text(e.Value);
            r.Create = o.TryGetProperty("create", out var c) && c.ValueKind == JsonValueKind.True;
            return r;
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException or InvalidOperationException)
        {
            return null;
        }
    }

    private static string Text(JsonElement v) => v.ValueKind == JsonValueKind.String ? v.GetString()! : v.ToString();
    private static string Text(JsonElement o, string name) => o.TryGetProperty(name, out var v) ? Text(v) : "";

    private static IEnumerable<JsonElement> JsonArray(JsonElement o, string name) =>
        o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Array ? v.EnumerateArray() : Enumerable.Empty<JsonElement>();

    private static IEnumerable<JsonProperty> JsonObject(JsonElement o, string name) =>
        o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Object ? v.EnumerateObject() : Enumerable.Empty<JsonProperty>();

    // --- files ------------------------------------------------------------------------------------------

    private static void WriteFile(string file, byte[] bytes)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        File.WriteAllBytes(file, bytes);
    }

    private static void WriteText(string file, string text) => WriteFile(file, new UTF8Encoding(false).GetBytes(text));

    /// <summary>A folder renamed, with a few tries (a virus scanner may hold a new file open for a moment).</summary>
    private static void MoveDirectory(string from, string to)
    {
        for (var attempt = 0; ; ++attempt)
        {
            try
            {
                Directory.Move(from, to);
                return;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                if (attempt >= 4) throw new PatchException(Tr.T("Couldn't write ") + to + " (" + e.Message + ")", e);
                Thread.Sleep(150 * (attempt + 1));
            }
        }
    }

    /// <summary>A file or folder deleted as far as it can be (what can't be stays: the next build tries again).</summary>
    public static void TryDelete(string path)
    {
        try
        {
            PatchStore.DeleteRecursively(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
    }

    public static string Sha1(byte[] bytes) => Hex(SHA1.HashData(bytes));

    public static string Hex(byte[] bytes) => Convert.ToHexString(bytes).ToLowerInvariant();
}
