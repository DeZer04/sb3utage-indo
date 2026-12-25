using System.Buffers.Binary;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// Which base (the original Japanese game, or a translation patch) a texture pack was made for. A patch redraws many UI
/// textures, which changes their names: a pack made on the Japanese game misses those on the patch, and one made on the
/// patch misses them on the Japanese game. The launcher carries the Android app's map per patch version
/// (app/src/main/assets/texture_bases/&lt;id&gt;@&lt;version&gt;.bin, embedded as texture_bases.&lt;name&gt;.bin; written by
/// tools/u_texture_basemap.py): the names only the disc has and those only the patch has, each as the first 8 bytes of
/// SHA-1 of the name, sorted. Ported from TextureBase.java.
/// </summary>
public static class TextureBase
{
    /// <summary>The original game's base tag (ModLayer.BaseTag).</summary>
    public const string Jp = "jp";
    private static readonly byte[] Magic = Encoding.ASCII.GetBytes("SB3UTB1\n");
    private const string ResourcePrefix = "texture_bases.";

    /// <summary>One map: the names only the disc has and those only the patch has.</summary>
    public sealed class Map
    {
        public readonly string Tag;  // <id>@<version>
        private readonly ulong[] discOnly, patchOnly;

        public Map(string tag, ulong[] discOnly, ulong[] patchOnly)
        {
            Tag = tag;
            this.discOnly = discOnly;
            this.patchOnly = patchOnly;
        }

        public bool DiscOnly(ulong h) => Array.BinarySearch(discOnly, h) >= 0;
        public bool PatchOnly(ulong h) => Array.BinarySearch(patchOnly, h) >= 0;
    }

    public static Map Read(string tag, Stream stream)
    {
        var all = ModPackage.ReadAll(stream, 64 << 20);
        if (all.Length < Magic.Length + 8 || !all.AsSpan(0, Magic.Length).SequenceEqual(Magic)) throw new InvalidDataException("not a texture base map: " + tag);
        var discs = BinaryPrimitives.ReadInt32BigEndian(all.AsSpan(Magic.Length));
        var patches = BinaryPrimitives.ReadInt32BigEndian(all.AsSpan(Magic.Length + 4));
        if (discs < 0 || patches < 0 || discs > (1 << 22) || patches > (1 << 22) || all.Length < Magic.Length + 8 + 8L * (discs + patches))
        {
            throw new InvalidDataException("damaged texture base map: " + tag);
        }
        var disc = new ulong[discs];
        var patch = new ulong[patches];
        var p = Magic.Length + 8;
        for (var i = 0; i < discs; ++i, p += 8) disc[i] = BinaryPrimitives.ReadUInt64BigEndian(all.AsSpan(p));
        for (var i = 0; i < patches; ++i, p += 8) patch[i] = BinaryPrimitives.ReadUInt64BigEndian(all.AsSpan(p));
        Array.Sort(disc);
        Array.Sort(patch);
        return new Map(tag, disc, patch);
    }

    /// <summary>A name (TextureNames.Key) as the maps hold it: the first 8 bytes of its SHA-1, big-endian.</summary>
    public static ulong Hash(string key) => BinaryPrimitives.ReadUInt64BigEndian(SHA1.HashData(Encoding.UTF8.GetBytes(key)));

    /// <summary>"full@1.4.0" -&gt; "full".</summary>
    public static string Id(string tag)
    {
        var at = tag.IndexOf('@');
        return at < 0 ? tag : tag[..at];
    }

    /// <summary>"full@1.4.0" -&gt; "1.4.0".</summary>
    public static string Version(string tag)
    {
        var at = tag.IndexOf('@');
        return at < 0 ? "" : tag[(at + 1)..];
    }

    /// <summary>
    /// The shipped map for base `tag` among `available` (map names without .bin): that version's, else the newest of that
    /// patch's, else the newest of its family's (Full Indo for Full Indo + Sin-Nohara), else null (no map: no warning).
    /// The Japanese game has none of its own.
    /// </summary>
    public static string? Pick(string tag, ICollection<string> available)
    {
        if (Family(tag) == Jp) return null;
        if (available.Contains(tag)) return tag;
        return Newest(available, Id(tag), false) ?? Newest(available, Family(tag), true);
    }

    private static string? Newest(IEnumerable<string> available, string want, bool byFamily)
    {
        string? best = null;
        foreach (var a in available)
        {
            if ((byFamily ? Family(a) : Id(a)) != want) continue;
            if (best == null || ModPackage.CompareVersions(Version(a), Version(best)) > 0) best = a;
        }
        return best;
    }

    /// <summary>What a pack's names say about its base, against the base in use.</summary>
    public sealed class Verdict
    {
        public int OtherBase;   // its names only the other base has: they can't show here
        public int ThisBase;    // its names only this base has
        public bool OnPatch;    // the base in use is a patch (else the Japanese game)

        /// <summary>Most of its names that differ between the two bases are the other base's: made for it.</summary>
        public bool MadeForOther => OtherBase >= 5 && OtherBase > 2 * ThisBase;
    }

    /// <summary>
    /// The pack's keys against the base in use: on a patch, its map's disc-only names are the other base's; on the
    /// Japanese game, the patch-only names of the shipped maps are (and their disc-only names this base's).
    /// </summary>
    public static Verdict Judge(IEnumerable<string> keys, bool onPatch, IReadOnlyList<Map> maps)
    {
        var v = new Verdict { OnPatch = onPatch };
        if (maps.Count == 0) return v;
        foreach (var k in keys)
        {
            var h = Hash(k);
            bool other = false, mine = false;
            foreach (var m in maps)
            {
                other |= onPatch ? m.DiscOnly(h) : m.PatchOnly(h);
                mine |= onPatch ? m.PatchOnly(h) : m.DiscOnly(h);
            }
            if (other) ++v.OtherBase;
            else if (mine) ++v.ThisBase;
        }
        return v;
    }

    /// <summary>
    /// A base tag ("jp", "&lt;patch id&gt;@&lt;version&gt;", or an .sb3umod's "textures_base") reduced to what decides the
    /// names: "jp", or the patch id without "-sn" (Full Indo + Sin-Nohara is Full Indo's game files plus a texture pack).
    /// </summary>
    public static string Family(string? tag)
    {
        if (string.IsNullOrEmpty(tag) || tag == Jp) return Jp;
        var id = Id(tag);
        return id.EndsWith("-sn", StringComparison.Ordinal) ? id[..^3] : id;
    }

    // --- the maps the launcher carries ----------------------------------------------------------------

    /// <summary>The embedded maps' names ("full@1.4.0").</summary>
    public static List<string> Available() =>
        Assembly.GetExecutingAssembly().GetManifestResourceNames()
            .Where(n => n.StartsWith(ResourcePrefix, StringComparison.Ordinal) && n.EndsWith(".bin", StringComparison.Ordinal))
            .Select(n => n[ResourcePrefix.Length..^4]).OrderBy(n => n, StringComparer.Ordinal).ToList();

    /// <summary>The maps for base `tag` (that patch's; on the Japanese game, every patch's); empty when there is none.</summary>
    public static List<Map> Load(string tag)
    {
        var maps = new List<Map>();
        var available = Available();
        var wanted = new List<string>();
        if (tag == Jp) wanted.AddRange(available);
        else if (tag.Length > 0 && Pick(tag, available) is { } pick) wanted.Add(pick);
        foreach (var name in wanted)
        {
            using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(ResourcePrefix + name + ".bin");
            if (stream == null) continue;
            try
            {
                maps.Add(Read(name, stream));
            }
            catch (InvalidDataException)
            {
                // a damaged map: no warning from it
            }
        }
        return maps;
    }
}

/// <summary>
/// Texture replacement names and the order texture packs play in (TextureNames.java). The names are read as aurora's
/// texture_replacement_util.hpp parse_name reads them.
/// </summary>
public static class TextureNames
{
    /// <summary>
    /// tex1_&lt;w&gt;x&lt;h&gt;[_m]_&lt;hash&gt;[_&lt;palette hash&gt;]_&lt;format&gt;.png|.dds once "_arb" is taken out (Dolphin's
    /// arbitrary-mipmap tag, anywhere in the name). "$" stands for any hash.
    /// </summary>
    private static readonly Regex Name = new(
        "^tex1_[1-9]\\d*x[1-9]\\d*_(m_)?([0-9a-f]{1,16}|\\$)(_([0-9a-f]{1,16}|\\$))?_\\d+\\.(png|dds)$",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex MipPrefix = new("^(tex1_\\d+x\\d+)_m_", RegexOptions.CultureInvariant);
    private const string Arb = "_arb";

    private static string WithoutArb(string name)
    {
        var arb = name.ToLowerInvariant().LastIndexOf(Arb, StringComparison.Ordinal);
        return arb < 0 ? name : name[..arb] + name[(arb + Arb.Length)..];
    }

    /// <summary>A replacement the game can match (not a _mipN level file).</summary>
    public static bool IsTextureName(string name) => Name.IsMatch(WithoutArb(name));

    /// <summary>The texture a file replaces: lower case, without the extension, "_arb" and "_m".</summary>
    public static string Key(string fileName)
    {
        var s = WithoutArb(fileName);
        var dot = s.LastIndexOf('.');
        if (dot >= 0) s = s[..dot];
        return MipPrefix.Replace(s.ToLowerInvariant(), "$1_", 1);
    }

    public enum Kind { ModFile, Folder, Patch }

    /// <summary>One texture pack as the game gets it: an .sb3umod mod's, the player's texture folder, or the patch's.</summary>
    public sealed class Layer
    {
        public readonly string Path;   // what the game is told (BASARA_TEXTURE_PACKS line)
        public readonly Kind Kind;
        public readonly string Label;  // shown to the player
        public readonly string? ModId;

        public Layer(string path, Kind kind, string label, string? modId = null)
        {
            Path = path;
            Kind = kind;
            Label = label;
            ModId = modId;
        }
    }

    /// <summary>
    /// The player's choices win: the .sb3umod mods' packs (top mod first), then the player's texture mods, then the
    /// active patch's textures. The HD cache comes after all of them (aurora index_all).
    /// </summary>
    public static List<Layer> Order(IEnumerable<Layer> modFiles, IEnumerable<Layer> folders, Layer? patch)
    {
        var output = new List<Layer>(modFiles);
        output.AddRange(folders);
        if (patch != null) output.Add(patch);
        return output;
    }

    /// <summary>BASARA_TEXTURE_PACKS: one pack a line, first wins (aurora index_all, try_emplace).</summary>
    public static string EnvValue(IEnumerable<Layer> layers) => string.Concat(layers.Select(l => l.Path + "\n"));

    /// <summary>Of each layer, how many of its textures a layer before it already replaces (that one shows).</summary>
    public static Dictionary<string, int> Overridden(IEnumerable<Layer> layers, IReadOnlyDictionary<string, HashSet<string>> keys)
    {
        var output = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        var taken = new HashSet<string>(StringComparer.Ordinal);
        foreach (var l in layers)
        {
            if (!keys.TryGetValue(l.Path, out var k)) continue;
            var n = 0;
            foreach (var key in k) if (!taken.Add(key)) ++n;
            output[l.Path] = n;
        }
        return output;
    }
}
