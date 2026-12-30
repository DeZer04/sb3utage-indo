using System.Security.Cryptography;
using System.Text;
using SB3Utage.Launcher;

/// <summary>
/// The mods' 1.0.9 parts that came after the first ones: translated game files (docs/sb3umod-spec.md "Translated discs"; the
/// cases of tools/sb3umod/LayerTest.java), where the project's own characters are kept, and what the library has "soon".
/// </summary>
internal static partial class ModChecks
{
    private const string TalkFile = "nativeWii/rom/jpn/id/msg_m001_pl000.arc", BodyFile = "nativeWii/rom/player/pl016/pl016.arc";

    /// <summary>A talk file whose glyph numbers are the letters' places in `text` (a space: a glyph that is no letter).</summary>
    private static byte[] Talk(string text)
    {
        List<byte> asc = new() { 0, (byte)'C', (byte)'S', (byte)'A', 0, 0, 0, 0 }, msg = new() { 0, (byte)'G', (byte)'S', (byte)'M', 0, 0, 0, 0 };
        static void U16(List<byte> b, int v)
        {
            b.Add((byte)(v >> 8));
            b.Add((byte)v);
        }
        for (var c = 0; c < 128; ++c) U16(asc, char.IsAsciiLetter((char)c) ? 0x200 + c : 0xFFFF);
        U16(msg, text.Length >> 16);
        U16(msg, text.Length);
        for (var i = 0; i < 6; ++i) U16(msg, 1);
        foreach (var c in text) U16(msg, char.IsAsciiLetter(c) ? 0x200 + c : 0x300);
        return MakeArc(7, ("msg\\m001_00\\jpn\\m001_00", 0x10C460E6, 2, msg.ToArray(), true), ("msg\\m001_00\\jpn\\m001_00", 0x5E0EF076, 2, asc.ToArray(), true));
    }

    private static string Times(string s, int n) => string.Concat(Enumerable.Repeat(s, n));

    /// <summary>discs.json: the same file on a translated disc as on the Japanese one with that translation as the launcher's patch.</summary>
    public static void TranslatedDiscs(string work)
    {
        static byte[] B(string s) => Encoding.UTF8.GetBytes(s);
        static byte[] Named(params string[] members) => MakeArc(7, members.Select(m => (m.Split('=')[0], 0xABCDu, 2, B(m.Split('=')[1]), true)).ToArray());
        byte[] japanese = Talk(Times("H hu m ok the d a t b ", 20)), indonesian = Talk(Times("Aku  yang menang KAU jangan ", 60)), english = Talk(Times("the end is near and you ", 60));
        var original = Named("a=a original", "b=b original", "c=c original", "d=d original", "e=e original", "f=f original");
        // The translation changed b and e, took c and f away, and has d as the mod makes it.
        var translated = Named("a=a original", "b=b Indonesian", "d=d result", "e=e Indonesian");
        var others = Named("a=a original", "b=b of somebody else", "d=d result", "e=e Indonesian");
        const string needs = "This mod needs the original Japanese game file, and yours has a patch in it already. Choose the original game file, then turn on the language patch in the Patch tab.";
        const string old = "Your game's rom/player/pl016/pl016.arc isn't the original disc's, so the mod can't be put on it.";
        static ModLayer.Files Disc(byte[]? talk, byte[] file) => path => path == TalkFile ? talk : path == BodyFile ? file : null;

        Check(ModLayer.DiscLanguage(Disc(japanese, original)) == "ja" && ModLayer.DiscLanguage(Disc(indonesian, translated)) == "id" && ModLayer.DiscLanguage(Disc(english, translated)) == "en",
            "translated disc: the language it talks");
        var n = 0;
        string On(ModLayer.Files disc, ModLayer.Files? patch, string json, params (string Name, string Content)[] entries)
        {
            var file = Path.Combine(work, "ways.sb3umod");
            var all = new Dictionary<string, byte[]> { ["mod.json"] = B(json) };
            foreach (var (name, content) in entries) all[name] = B(content);
            WriteZip(file, all);
            var layers = Path.Combine(work, "disc" + ++n);
            var r = ModLayer.Build(layers, disc, patch, new[] { Mod(file) }, patch == null ? "jp" : "full@1", "1.0.9", null, null, CancellationToken.None)!;
            if (r.Refused.Count > 0) return r.Refused.Values.First();
            var arc = File.ReadAllBytes(Path.Combine(layers, r.Key, "sb3umods", BodyFile["nativeWii/".Length..]));
            return Sha1Hex(arc)[..8] + ": " + string.Join(", ", ArcFile.Parse(arc).Members.Select(m => Encoding.UTF8.GetString(m.Content())));
        }
        static string ModJson(string members, int size, string more = "") => "{\"format\":\"sb3umod\",\"format_version\":3,\"game\":\"S3HJ08\",\"id\":\"test-mod\",\"name\":\"Test\",\"version\":\"1.0\",\"author\":\"test\"," + more +
            "\"files\":[{\"path\":\"" + BodyFile + "\",\"kind\":\"arc\",\"orig_size\":" + size + ",\"members\":[" + members + "]}]}";
        const string type = "0000abcd";
        var changes = ModJson(string.Join(",", new[] { "b", "c", "d" }.Select(m => Op(m, type, "replace", B(m + " original"), B(m + " result"), "payload/" + m + ".bin"))
            .Concat(new[] { "e", "f" }.Select(m => Op(m, type, "remove", B(m + " original"), null, null)))), 1);
        ModLayer.Files disc = Disc(japanese, original), patch = Disc(indonesian, translated);
        ModLayer.Files? patched = null;
        string Ways(string? discs, params (string, string)[] more) => On(disc, patched, changes, new[] { ("payload/b.bin", "b result"), ("payload/c.bin", "c result"), ("payload/d.bin", "d result") }
            .Concat(discs == null ? Array.Empty<(string, string)>() : new[] { ("discs.json", discs) }).Concat(more).ToArray());
        static string Way(string? has, string result, string payload) => "{" + (has == null ? "" : $"\"src_sha1\":\"{Sha1Hex(has)}\",\"src_size\":{has.Length},") + $"\"dst_sha1\":\"{Sha1Hex(result)}\",\"payload\":\"{payload}\"}}";
        string b = Way("b Indonesian", "b result", "payload/b.bin"), c = Way(null, "c result", "payload/c.bin"),
            e = $"{{\"src_sha1\":\"{Sha1Hex("e Indonesian")}\",\"src_size\":12,\"orig_sha1\":\"{Sha1Hex("e original")}\"}}";
        var order = ",\"order\":{\"" + BodyFile + "\":[" + string.Join(",", "abcdef".Select(m => $"\"{m}:{type}\"")) + "]}}";
        var good = "{\"format\":1,\"ways\":[" + b + "," + c + "," + e + "]" + order;
        void Is(string want, string got, string what) => Check(got == want, "translated disc: " + what + (got == want ? "" : $": {got}, not {want}"));
        void Bad(string end, string got, string what) => Check(got.StartsWith("The mod package is damaged. (", StringComparison.Ordinal) && got.EndsWith(end, StringComparison.Ordinal), $"translated disc: {what}: {got}");

        const string all = "a original, b result, c result, d result";
        patched = patch;
        var want = Ways(null);
        Is(all, want[10..], "the Japanese disc and the launcher's patch");
        Is(want, Ways("no JSON at all"), "what isn't needed isn't read");
        patched = null;
        Is(all, Ways(good)[10..], "the Japanese disc alone");
        disc = Disc(indonesian, translated);
        Is(want, Ways(good), "the same file, byte for byte");
        Is("a original, b result, d result, c result", Ways("{\"format\":1,\"ways\":[" + b + "," + c + "," + e + "]}")[10..], "without the order a member goes last");
        Is(needs, Ways(null), "no discs.json");
        Is(needs, Ways(good.Replace("\"format\":1", "\"format\":2")), "discs.json of a later tool");
        Is(needs, Ways("{\"format\":1,\"ways\":[" + b + "," + c + "]" + order), "one change without a way: the whole mod stays off");
        Check(Ways("Not JSON").Contains("discs.json: "), "translated disc: discs.json that is no JSON");
        Bad("discs.json: way)", Ways(good.Replace(Sha1Hex("b result"), Sha1Hex("else"))), "a way to something the mod doesn't make");
        Bad("discs.json: payload)", Ways(good.Replace("payload/b.bin", "discs/b.bin")), "a way whose file is missing");
        Bad("discs.json: payload)", Ways(good.Replace("payload/b.bin", "mod.json")), "a way to another entry");
        Bad("discs.json: a way twice)", Ways(good.Replace("[" + b, "[" + b + "," + b)), "a way twice");
        Bad("discs.json: order)", Ways(good.Replace("{\"" + BodyFile, "{\"nativeWii/rom/else.arc")), "the order of another file");
        Bad("(rom/player/pl016/pl016.arc)", Ways(good.Replace("payload/b.bin", "discs/b.bin"), ("discs/b.bin", "b damaged")), "a way that makes something else");
        Bad("(rom/player/pl016/pl016.arc)", Ways(good.Replace("payload/b.bin", "discs/b.vcdiff"), ("discs/b.vcdiff", "no VCDIFF")), "a damaged difference");
        Bad("discs.json: ways)", Ways("{\"format\":1,\"ways\":[" + Times("1,", 20_000) + "1]}"), "too many ways");
        Bad("discs.json: order)", Ways("{\"format\":1,\"order\":{\"" + BodyFile + "\":[" + Times("\"a:1\",", 200_000) + "\"a:1\"]}}"), "too many names");
        Check(Ways("{\"format\":1}" + new string(' ', 5 << 20)).StartsWith("The mod package is damaged.", StringComparison.Ordinal), "translated disc: discs.json of 5 MB");
        disc = Disc(indonesian, others);
        Is(needs, Ways(good), "somebody else's translation");

        // Without ways: said that the game file is our translation already, and only then.
        byte[] was = B("the body of the general"), other = B("another body of the man");
        static byte[] Model(params (uint Type, byte[] Data)[] members) => MakeArc(7, members.Select(m => ("model\\pl016", m.Type, 2, m.Data, true)).ToArray());
        byte[] file = Model((0xABCD, was)), changed = Model((0xABCD, other)), longer = Model((0xABCD, was), (0x1234, other));
        byte[] cut = indonesian[..40], broken = (byte[])indonesian.Clone();
        for (var i = broken.Length - 60; i < broken.Length; ++i) broken[i] ^= 0x55;
        string Said(byte[]? talk, byte[] body, string more = "") => On(Disc(talk, body), null, ModJson(Op("model\\pl016", type, "remove", was, null, null), file.Length, more)) is var said && said.Contains("pl016.arc") || said.Contains(' ') && said[8] != ':' ? said : "taken";
        Is("taken", Said(japanese, file), "the original disc");
        Is("taken", Said(indonesian, file), "a file the patch leaves alone");
        Is("taken", Said(indonesian, longer), "another member of the file changed");
        Is(needs, Said(indonesian, changed), "a disc patched to Indonesian, this member changed");
        Is(needs, Said(english, changed), "a disc patched to English");
        Is(old, Said(japanese, changed), "a Japanese disc with another file");
        Is(old, Said(japanese, new byte[file.Length]), "a damaged Japanese disc");
        Is(old, Said(null, changed), "no talk file");
        Is(old, Said(cut, changed), "a talk file that was cut off");
        Is(old, Said(broken, changed), "a damaged talk file");
        var based = Said(indonesian, changed, "\"bases\":{\"any\":false,\"tested\":[\"full\"]},");
        Check(based != needs && based != old && based != "taken", "translated disc: refused for another reason: " + based);
    }

    /// <summary>`copy`: a piece of the game named in the package and taken from the player's disc (the cases of LayerTest.discPieces).</summary>
    public static void DiscPieces(string work)
    {
        static byte[] B(string s) => Encoding.UTF8.GetBytes(s);
        static byte[] Named(params string[] members) => MakeArc(7, members.Select(m => (m.Split('=')[0], 0xABCDu, 2, B(m.Split('=')[1]), true)).ToArray());
        const string enemyFile = "nativeWii/rom/enemy/m038.arc", bare = "\"payload\":\"payload/x.bin\"", damaged = "not opened: The mod package is damaged. (mod.json: ";
        const string needs = "This mod needs the original Japanese game file, and yours has a patch in it already. Choose the original game file, then turn on the language patch in the Patch tab.";
        const string not = "Your game's rom/enemy/m038.arc isn't the original disc's, so the mod can't be put on it.";
        byte[] japanese = Talk(Times("H hu m ok the d a t b ", 20)), indonesian = Talk(Times("Aku  yang menang KAU jangan ", 60));
        byte[] file = Named("a=a original", "own=the piece"), enemy = Named("z=z", "far=the piece", "b=another"), translated = Named("a=a Indonesian", "own=its piece"), notThis = Named("far=not this one");
        var read = new List<string>();
        ModLayer.Files Disc(byte[] talk, byte[]? far) => path =>
        {
            if (path is BodyFile or enemyFile) read.Add(path[(path.LastIndexOf('/') + 1)..]);
            return path == TalkFile ? talk : path == BodyFile ? file : path == enemyFile ? far : null;
        };
        static string Add(string name, string content, string source) =>
            $"{{\"member\":\"{name}\",\"type\":\"0000abcd\",\"flags\":2,\"op\":\"add\",\"dst_size\":{content.Length},\"dst_sha1\":\"{Sha1Hex(content)}\",{source}}}";
        static string Copy(string path, string member, string type = "0000abcd") => $"\"copy\":{{\"path\":\"{path}\",\"member\":\"{member}\",\"type\":\"{type}\"}}";
        ModLayer.Files disc = Disc(japanese, enemy);
        ModLayer.Files? patch = null;
        var n = 0;
        string Made(string json)
        {
            var package = Path.Combine(work, "pieces.sb3umod");
            WriteZip(package, new Dictionary<string, byte[]> { ["mod.json"] = B(json), ["payload/x.bin"] = B("the piece") });
            ModLayer.Mod mod;
            try
            {
                mod = Mod(package);
            }
            catch (IOException ex)
            {
                return "not opened: " + ex.Message;
            }
            var layers = Path.Combine(work, "pieces" + ++n);
            read.Clear();
            var r = ModLayer.Build(layers, disc, patch, new[] { mod }, patch == null ? "jp" : "full@1", "1.0.9", null, null, CancellationToken.None)!;
            var made = Path.Combine(layers, r.Key, "sb3umods", BodyFile["nativeWii/".Length..]);
            if (Directory.GetFileSystemEntries(layers).Length != 1) return "left behind";
            if (r.Refused.Count > 0) return (File.Exists(made) || r.Files.Count > 0 ? "HALF INSTALLED: " : "") + r.Refused.Values.First();
            var arc = File.ReadAllBytes(made);
            return Sha1Hex(arc)[..8] + ": " + string.Join(", ", ArcFile.Parse(arc).Members.Select(m => Encoding.UTF8.GetString(m.Content())));
        }
        static string Json(int format, params string[] members) => "{\"format\":\"sb3umod\",\"format_version\":" + format + ",\"game\":\"S3HJ08\",\"id\":\"test-mod\",\"name\":\"Test\",\"version\":\"1.0\",\"author\":\"test\"," +
            "\"files\":[{\"path\":\"" + BodyFile + "\",\"kind\":\"arc\",\"orig_size\":1,\"members\":[" + string.Join(",", members) + "]}]}";
        string Pieces(int format, params string[] members) => Made(Json(format, members));
        void Is(string want, string got, string what) => Check(got == want, "pieces of the disc: " + what + (got == want ? "" : $": {got}, not {want}"));

        string carried = Pieces(3, Add("x", "the piece", bare)), far = Add("x", "the piece", Copy(enemyFile, "far"));
        Is("a original, the piece, the piece", carried[10..], "one in the package");
        Is(carried, Pieces(5, Add("x", "the piece", bare)), "the same in the newest format");
        Is(carried, Pieces(5, far), "from another file: the same file, byte for byte");
        Is("pl016.arc m038.arc", string.Join(" ", read), "what was read for it");
        Is(carried, Pieces(5, Add("x", "the piece", Copy(BodyFile, "own"))), "from the file itself");
        Is("pl016.arc", string.Join(" ", read), "which was open already");
        Is("a original, the piece, the piece, another, the piece, z", Pieces(5, far, Add("y", "another", Copy(enemyFile, "b")), Add("v", "the piece", Copy(BodyFile, "own")), Add("w", "z", Copy(enemyFile, "z")))[10..], "four of them");
        Is("pl016.arc m038.arc", string.Join(" ", read), "each file read once");
        patch = path => path == TalkFile ? indonesian : path == BodyFile ? translated : path == enemyFile ? notThis : null;
        var over = Pieces(3, Add("x", "the piece", bare));
        Is("a Indonesian, its piece, the piece", over[10..], "over a patch that changed all of them");
        Is(over, Pieces(5, far), "the disc's, not the patch's");
        Is(over, Pieces(5, Add("x", "the piece", Copy(BodyFile, "own"))), "also from the file itself");
        patch = null;
        disc = Disc(indonesian, enemy);
        Is(carried, Pieces(5, far), "a translated disc that left it alone");
        var other = Named("z=z", "far=the pleco", "b=another");
        disc = Disc(indonesian, other);
        Is(needs, Pieces(5, far), "a translated disc that changed it");
        byte[] broken = (byte[])enemy.Clone(), many = (byte[])enemy.Clone();
        for (var i = 8 + 3 * ArcFile.EntrySize; i < broken.Length; ++i) broken[i] ^= 0x55;
        many[6] = 0x7F;
        foreach (var (wrong, what) in new (byte[]?, string)[] { (other, "another content of the same size"), (Named("z=z", "far=the piece and more"), "another size"), (Named("z=z", "b=another"), "no such member"),
            (null, "no such file"), (Array.Empty<byte>(), "an empty file"), (new byte[enemy.Length], "a file of zeros"), (enemy[..^9], "a file that was cut off"), (broken, "damaged contents"), (many, "a damaged table") })
        {
            disc = Disc(japanese, wrong);
            Is(not, Pieces(5, far), what);
            Is(not, Pieces(5, Op("a", "0000abcd", "remove", B("a original"), null, null), far), what + ", after a change that fits");
        }
        disc = Disc(japanese, enemy);
        Is(not, Pieces(5, Add("x", "the pleco", Copy(enemyFile, "far"))), "a wrong checksum in the package");
        Is(not, Pieces(5, Add("x", "the piece", Copy(enemyFile, "Far"))), "another spelling of the member");
        Is(not, Pieces(5, Add("x", "the piece", Copy(enemyFile, "far", "0000abce"))), "another type");
        Is(not, Pieces(5, Add("x", "the piece", Copy(enemyFile, new string('f', 63)))), "a name of 63 letters, the most an ARC has");
        foreach (var path in new[] { "../" + enemyFile, "nativeWii/../../secret.arc", "nativeWii/rom/../../../secret.arc", "/" + enemyFile, "nativeWii/./rom/enemy/m038.arc", @"nativeWii\\..\\secret.arc",
            "nativeWii//rom/enemy/m038.arc", "C:/" + enemyFile, "nativeWii/c:/x.arc", "rom/enemy/m038.arc", "nativeWii/", "", "nativeWii/roster/azai/azai/ui.arc" })
        {
            Is(damaged + "copy)", Pieces(5, Add("x", "the piece", Copy(path, "far"))), "from the path " + path);
        }
        foreach (var length in new[] { 0, 64, 300, 1_000_000 }) Is(damaged + "copy)", Pieces(5, Add("x", "the piece", Copy(enemyFile, new string('f', length)))), $"a name of {length} letters");
        Is(damaged + "copy)", Pieces(5, Add("x", "the piece", Copy(enemyFile, "\u6d45\u4e95"))), "a name no ARC can have");
        Is(damaged + "copy)", Pieces(5, Add("x", "the piece", Copy(enemyFile, "far", "abcd"))), "a type that is none");
        Is(damaged + "copy)", Pieces(5, Add("x", "the piece", "\"copy\":\"" + enemyFile + "\"")), "only a path");
        Is(damaged + "copy)", Pieces(5, Add("x", "the piece", Copy(enemyFile, "far") + "," + bare)), "a copy and a payload");
        Is(damaged + "copy)", Pieces(5, Op("a", "0000abcd", "replace", B("a original"), B("the piece"), "payload/a.bin").Replace("\"payload\":\"payload/a.bin\"", Copy(enemyFile, "far"))), "a replace with a copy");
        Is(damaged + "format_version)", Pieces(4, far), "a copy in format 4");
        Is(damaged + "payload)", Pieces(5, Add("x", "the piece", "\"flags\":2")), "neither a payload nor a copy");
        Is("not opened: This mod needs a newer SB3Utage.", Pieces(ModPackage.FormatVersion + 1, far), "the format after this one");
    }

    /// <summary>
    /// Real packages with discs.json on every released translated disc: `orig` is the original disc's files folder, `discs` the
    /// folder of tools/sb3umod/discs.py (files.zip, discs.json). The layer has to be byte for byte the one of the Japanese disc
    /// with the same translation as the launcher's patch. Taken as in a test build, so without a signature too.
    /// </summary>
    public static void RealDiscs(string orig, string discs, string work, IReadOnlyList<string> packages)
    {
        using var zip = System.IO.Compression.ZipFile.OpenRead(Path.Combine(discs, "files.zip"));
        using var index = System.Text.Json.JsonDocument.Parse(File.ReadAllText(Path.Combine(discs, "discs.json")));
        byte[]? Japanese(string path) => Path.Combine(orig, path.Replace('/', '\\')) is var f && File.Exists(f) ? File.ReadAllBytes(f) : null;
        var mods = packages.Select(Mod).ToList();
        foreach (var disc in index.RootElement.EnumerateObject())
        {
            var files = disc.Value.GetProperty("files").EnumerateObject().ToDictionary(f => f.Name, f => f.Value[1].GetString()!);
            var language = disc.Value.GetProperty("language").GetString()!;
            byte[]? Changed(string path)
            {
                if (!files.TryGetValue(path, out var sha)) return null;
                using var s = zip.GetEntry(sha)!.Open();
                return ModPackage.ReadAll(s, 64 << 20);
            }
            var tag = (language == "en" ? "full-en@" : language == "ja" ? "desc@" : "full@") + disc.Name.Split('-')[1];
            ModLayer.Result Make(string to, ModLayer.Files game, ModLayer.Files? patch, string @base)
            {
                ModLayer.TryDelete(Path.Combine(work, to));
                return ModLayer.Build(Path.Combine(work, to), game, patch, mods, @base, "1.0.9-check", null, null, CancellationToken.None)!;
            }
            var clock = System.Diagnostics.Stopwatch.StartNew();
            var one = Make("disc", p => Changed(p) ?? Japanese(p), null, "jp");
            var seconds = clock.Elapsed.TotalSeconds;
            var two = Make("patch", Japanese, Changed, tag);
            var where = $"{string.Join(" + ", mods.Select(m => m.Id + " " + m.Version))} on {disc.Name}";
            Check(one.Refused.Count == 0 && two.Refused.Count == 0, $"{where}: taken ({seconds:0} s) " + string.Join(" | ", one.Refused.Values.Concat(two.Refused.Values)));
            Check(one.Extra["disc_language"] == language && two.Extra["disc_language"] == "ja", $"{where}: it talks {one.Extra["disc_language"]} ({one.Extra["disc_name"]})");
            string root1 = Path.Combine(work, "disc", one.Key, "sb3umods"), root2 = Path.Combine(work, "patch", two.Key, "sb3umods");
            // The Japanese disc's layer of a file no patch has is the same; one the mods leave alone isn't in either.
            var names = one.Files.Order(StringComparer.Ordinal).ToList();
            var differ = names.Where(f => !File.ReadAllBytes(Path.Combine(root1, f["nativeWii/".Length..])).AsSpan().SequenceEqual(File.ReadAllBytes(Path.Combine(root2, f["nativeWii/".Length..])))).ToList();
            Check(names.SequenceEqual(two.Files.Order(StringComparer.Ordinal)) && differ.Count == 0, $"{where}: {names.Count} files, {differ.Count} not as with the patch {string.Join(' ', differ.Take(5))}");
            ModLayer.TryDelete(Path.Combine(work, "disc"));
            ModLayer.TryDelete(Path.Combine(work, "patch"));
        }
    }

    /// <summary>The project's own characters: their own place, moved there once, and no way in by hand.</summary>
    public static void OwnStorage(string work)
    {
        var data = Path.Combine(work, "data");
        Directory.CreateDirectory(work);
        var layout = RuntimeLayout.Find(work, null, data);
        Check(layout.OwnModsDir == Path.Combine(layout.DataDir, "Characters"), "storage: a portable copy keeps the characters in its own data folder: " + Path.GetRelativePath(work, layout.OwnModsDir));
        string At(string name, string? marker)
        {
            var program = Path.Combine(work, name);
            Directory.CreateDirectory(program);
            if (marker != null) File.WriteAllText(Path.Combine(program, marker), "");
            return RuntimeLayout.Find(program).OwnModsDir;
        }
        Check(At("carried", "portable.txt") == Path.Combine(work, "carried", "UserData", "Characters"), "storage: with portable.txt that is UserData");
        Check(At("installed", null) == Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SB3Utage", "Mods"), "storage: a normal installation keeps them in %LOCALAPPDATA%\\SB3Utage\\Mods");
        void Version(string version) => File.WriteAllText(Path.Combine(layout.InstallDir, "build-fingerprint.json"), $"{{\"Version\": \"{version}\"}}");
        GameSetup Start() => new(layout, LauncherSettings.Load(layout.SettingsPath));

        string Package(string id, string version, string more = "")
        {
            var portrait = Encoding.UTF8.GetBytes(id + version);
            var character = id == "plain" ? "" : "\"characters\":[{\"id\":\"azai\",\"base\":16,\"names\":{\"en\":\"Azai\"},\"own_names\":true}],";
            var json = "{\"format\":\"sb3umod\",\"format_version\":3,\"game\":\"S3HJ08\",\"id\":\"" + id + "\",\"name\":\"Name " + id + "\",\"version\":\"" + version + "\",\"author\":\"x\"," + more + character +
                       "\"files\":[{\"path\":\"nativeWii/" + (id == "plain" ? "rom/plain.bin" : "roster/" + id + "/azai/portrait.arc") + "\",\"kind\":\"file\",\"op\":\"add\",\"payload\":\"payload/1.bin\",\"dst_size\":" +
                       portrait.Length + ",\"dst_sha1\":\"" + Sha1Hex(portrait) + "\"}]}";
            var to = Path.Combine(work, id + "-" + version + ModStore.Extension);
            WriteZip(to, new() { ["mod.json"] = Encoding.UTF8.GetBytes(json), ["payload/1.bin"] = portrait });
            return to;
        }
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        string Signed(string file)
        {
            var zip = File.ReadAllBytes(file);
            zip[^2] = ModSign.Length;
            var signature = key.SignData(zip, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
            File.WriteAllBytes(file, zip.Concat(Encoding.ASCII.GetBytes($"SB3UMOD-SIGN 1 {ModSign.Signer(key.ExportSubjectPublicKeyInfo())} {Convert.ToHexString(signature).ToLowerInvariant()}")).ToArray());
            return file;
        }
        string azai = Signed(Package("azai", "1.0")), unsigned = Package("hanbei", "0.2"), plain = Package("plain", "1.0");
        string mods = Path.Combine(data, "Mods"), own = layout.OwnModsDir;
        // As a launcher before this one left it: package and installed.json in Mods, the mod in the settings' list.
        void Before(string id, string package, bool listed)
        {
            var dir = Path.Combine(mods, id);
            Directory.CreateDirectory(dir);
            File.Copy(package, Path.Combine(dir, "package" + ModStore.Extension), true);
            using (var p = ModPackage.Open(package)) File.WriteAllText(Path.Combine(dir, "mod.json"), p.Json);
            File.WriteAllText(Path.Combine(dir, "installed.json"), "{\"sha256\": \"" + ModLayer.Hex(SHA256.HashData(File.ReadAllBytes(package))) + "\", \"size\": " + new FileInfo(package).Length + "}");
            var settings = LauncherSettings.Load(layout.SettingsPath);
            settings.Mods.RemoveAll(m => m.Id == id);
            if (listed) settings.Mods.Add(new LauncherSettings.ModChoice { Id = id, On = true });
            settings.Save();
        }
        string List(ModStore store) => string.Join(",", store.Load().Select(e => e.Mod.Id + (e.On ? "+" : "-")));
        bool Own(string id) => File.Exists(Path.Combine(own, id, "package" + ModStore.Extension));
        bool Shared(string id) => Directory.Exists(Path.Combine(mods, id));
        void Clean()
        {
            ModLayer.TryDelete(data);
            Directory.CreateDirectory(data);
        }
        var keys = ModSign.Keys;
        try
        {
            ModSign.Keys = new[] { Convert.ToBase64String(key.ExportSubjectPublicKeyInfo()) };
            Version("1.0.9");

            // The move: once, the list as the player had it.
            Before("azai", azai, true);
            Before("plain", plain, true);
            Before("hanbei", unsigned, true);
            Directory.CreateDirectory(Path.Combine(mods, ".layer", "old"));
            Directory.CreateDirectory(Path.Combine(mods, ".download"));
            File.WriteAllText(Path.Combine(mods, ".download", "azai-1.0.sb3umod"), "x");
            File.WriteAllText(Path.Combine(mods, ".download", "plain-1.0.sb3umod"), "x");
            var setup = Start();
            Check(List(setup.Mods).StartsWith("azai+,plain+", StringComparison.Ordinal), "storage: before the move everything plays from where it is: " + List(setup.Mods));
            setup.Mods.MoveOwn();
            Check(Own("azai") && !Shared("azai") && Shared("plain") && !Own("plain"), "storage: the character moved, another mod didn't");
            Check(File.ReadAllBytes(setup.Mods.Find("azai")!.PackageFile).SequenceEqual(File.ReadAllBytes(azai)), "storage: byte for byte");
            Check(Shared("hanbei") && !Own("hanbei"), "storage: one without a signature stays where it is");
            Check(List(setup.Mods) == "azai+,plain+", "storage: the order and the ticks are the player's: " + List(setup.Mods));
            Check(setup.Mods.Refused.SequenceEqual(new[] { "Name hanbei only comes from the Mod Library. Install it there." }), "storage: and the Mods tab says why the other isn't there: " + string.Join(" | ", setup.Mods.Refused));
            Check(!Directory.Exists(Path.Combine(mods, ".layer")) && !File.Exists(Path.Combine(mods, ".download", "azai-1.0.sb3umod")) && File.Exists(Path.Combine(mods, ".download", "plain-1.0.sb3umod")),
                "storage: the old layers and the character's stopped download are gone, another mod's isn't");
            Check(Start().Settings.OwnModsMoved, "storage: kept that it is done");

            // Later, a folder put there by hand is no way in.
            Clean();
            Start().Mods.MoveOwn();
            Before("azai", azai, true);
            setup = Start();
            setup.Mods.MoveOwn();
            Check(List(setup.Mods) == "" && setup.Mods.Find("azai") == null && Shared("azai") && !Own("azai") && setup.Mods.Refused.Count == 1, "storage: put into Mods by hand after that: not used, not touched");
            // Nor on the first start: the launcher didn't install it.
            Clean();
            Before("azai", azai, false);
            setup = Start();
            setup.Mods.MoveOwn();
            Check(List(setup.Mods) == "" && Shared("azai") && !Own("azai") && setup.Mods.Refused.Count == 1, "storage: put there by hand before the first start: the same");

            // Closed between the copy and the old folder's end.
            Clean();
            Before("azai", azai, true);
            setup = Start();
            setup.Mods.MoveOwn();
            setup.Settings.OwnModsMoved = false;
            setup.Settings.Save();
            Before("azai", azai, true);
            setup = Start();
            Check(List(setup.Mods) == "azai+" && setup.Mods.Find("azai")!.PackageFile.StartsWith(own, StringComparison.OrdinalIgnoreCase), "storage: closed in between, both there: one, the new one");
            setup.Mods.MoveOwn();
            Check(!Shared("azai") && Own("azai") && List(setup.Mods) == "azai+" && setup.Settings.OwnModsMoved, "storage: the next start ends the move");
            // Closed while it was copied: a half one is made again.
            Clean();
            Before("azai", azai, true);
            Directory.CreateDirectory(Path.Combine(own, ".azai.installing"));
            File.WriteAllText(Path.Combine(own, ".azai.installing", "package" + ModStore.Extension), "half");
            setup = Start();
            Check(List(setup.Mods) == "azai+", "storage: closed while it was copied: the old one plays");
            setup.Mods.MoveOwn();
            Check(Own("azai") && !Shared("azai") && !Directory.Exists(Path.Combine(own, ".azai.installing")) && List(setup.Mods) == "azai+", "storage: and it is copied anew");

            // It can't be moved now (no space is one reason): it plays from where it is, and the next start tries again.
            Clean();
            Before("azai", azai, true);
            File.WriteAllText(own, "in the way");
            setup = Start();
            setup.Mods.MoveOwn();
            Check(List(setup.Mods) == "azai+" && Shared("azai") && !setup.Settings.OwnModsMoved, "storage: not possible now: it plays from the old place");
            File.Delete(own);
            setup.Mods.MoveOwn();
            Check(Own("azai") && !Shared("azai") && setup.Settings.OwnModsMoved, "storage: later it is");

            // The merged files: with a character in the list all of them are in its place, else in Mods; never in both.
            setup.Mods.Install(plain);
            setup.Mods.AddOnTop("plain");
            var own1 = setup.Mods.LayerDir(setup.Mods.MakePlan());
            Check(own1 == Path.Combine(own, ".layer") && setup.Mods.LayerDirs.SequenceEqual(new[] { Path.Combine(mods, ".layer"), own1 }), "storage: a layer with a character is beside it");
            setup.Mods.Save(setup.Mods.Load().Select(x => { x.On = x.Mod.Id == "plain"; return x; }).ToList());
            Check(setup.Mods.LayerDir(setup.Mods.MakePlan()) == Path.Combine(mods, ".layer"), "storage: one without is in Mods");
            Directory.CreateDirectory(Path.Combine(own1, "x"));
            setup.Mods.Remove("azai");
            Check(!Own("azai") && setup.Mods.Find("azai") == null && !Directory.Exists(own1), "storage: removed, and its layers with the last one");
            // The game's menu names the character a save state needs: also one that isn't here any more.
            Check(setup.Mods.ShownNames() == "plain\tName plain", "names: the installed mods: " + setup.Mods.ShownNames());
            setup.Settings.ModNames["azai"] = "Azai Nagamasa (Basara 4 Sumeragi)";
            setup.Settings.Save();
            Check(Start().Mods.ShownNames() == "azai\tAzai Nagamasa (Basara 4 Sumeragi)\nplain\tName plain", "names: and the ones that were here at an earlier start");

            // From a file: only in a test build, and then into its own place as well.
            Check(Throws(() => setup.Mods.Install(azai)) == "Name azai only comes from the Mod Library. Install it there." && !Own("azai"), "storage: not from a file");
            Version("1.0.9-rc7");
            setup = Start();
            Check(setup.Mods.Install(unsigned).Id == "hanbei" && Own("hanbei") && !Shared("hanbei"), "storage: a test build takes one from a file, into the same place");

            // Characters still to come, one nobody has heard of, and what players make.
            var install = typeof(ModStore).GetMethod("Install", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance)!;
            string sakon = Package("sakon", "1.0"), unheard = Signed(Package("somebody-new", "1.0")), made = Package("musashi-x4k2", "1.0"), before = Package("musashi", "0.1");
            Version("1.1.0");
            Clean();
            setup = Start();
            Check(Throws(() => setup.Mods.Install(sakon)) == "Name sakon only comes from the Mod Library. Install it there.", "ours: a planned one, not from a file");
            Check(Throws(() => setup.Mods.Install(unheard)) == "Name somebody-new only comes from the Mod Library. Install it there.", "ours: one this version has never heard of, by its signature");
            Check(setup.Mods.Install(made).Id == "musashi-x4k2" && Shared("musashi-x4k2") && !Own("musashi-x4k2"), "ours: a player's character installs from a file, among the player's mods");
            Check(((ModStore.Installed)install.Invoke(setup.Mods, new object[] { unheard, true })!).Id == "somebody-new" && Own("somebody-new") && !Shared("somebody-new")
                  && setup.Mods.IsOurs(setup.Mods.Find("somebody-new")!) && !setup.Mods.IsOurs(setup.Mods.Find("musashi-x4k2")!), "ours: from the library into the launcher's own storage");
            Clean();
            Before("somebody-new", unheard, true);
            Before("musashi", before, true);
            setup = Start();
            Check(List(setup.Mods) == "musashi+" && setup.Mods.Refused.SequenceEqual(new[] { "Name somebody-new only comes from the Mod Library. Install it there." }),
                "ours: a signed one put into Mods by hand isn't played; a player's own mod from before its id was reserved stays: " + List(setup.Mods));
            Check(string.Join("|", setup.Mods.Warnings(setup.Mods.MakePlan(), null)["musashi"]) == "", "ours: and it says nothing wrong about it");

            // A mod that the version before left out is looked at again.
            var layer = new ModLayer.Result();
            layer.Extra["version"] = "1.0.9";
            Check(!ModLayer.LeftOut(layer, "1.1.0"), "update: nothing was left out: the layer stays");
            layer.Refused["x"] = "Needs SB3Utage 1.1.0 or newer.";
            Check(ModLayer.LeftOut(layer, "1.1.0") && !ModLayer.LeftOut(layer, "1.0.9"), "update: 1.0.9 left a mod for 1.1.0 out: made again");
            layer.Refused.Clear();
            layer.Extra["later"] = "yes";
            Check(ModLayer.LeftOut(layer, "1.1.0"), "update: a character without his page then: made again");
        }
        finally
        {
            ModSign.Keys = keys;
        }
    }

    /// <summary>An SB3Utage that is too old for a mod's newest version gets the newest it can play: the cases of tools/modlib/ModVersionsTest.java, then the list itself.</summary>
    public static void LibraryOlder()
    {
        // "1.0.3 1.1.0" "1.0.2 1.0.9 f5" "1.0 1.0.9 nourl": version, app_min ("-" none), and what is special
        static string Pick(string app, int newestFormat, params string[] versions) => ModVersions.Playable(app, 5, newestFormat, versions.Select(s =>
        {
            var w = s.Split(' ');
            return new ModVersions.One
            {
                Number = w[0], AppMin = w[1] == "-" ? "" : w[1], Url = w.Contains("nourl") ? null : "https://x/" + w[0], Size = w.Contains("nosize") ? 0 : 100,
                Sha256 = w.Contains("nosha") ? "" : new string('a', 64), Format = w.FirstOrDefault(x => x[0] == 'f' && x.Length > 1) is { } f ? int.Parse(f[1..]) : 0,
            };
        }))?.Number ?? "none";
        void Is(string want, string got, string what) => Check(want == got, "older version: " + what + (want == got ? "" : ": " + got + ", wanted " + want));
        Is("1.0.2", Pick("1.0.9", 5, "1.0.3 1.1.0 f5", "1.0.2 1.0.9 f5", "1.0.1 1.0.9 f5"), "1.0.9 gets the newest it can play");
        Is("1.0.3", Pick("1.1.0", 5, "1.0.3 1.1.0 f5", "1.0.2 1.0.9 f5"), "1.1.0 gets the newest");
        Is("1.0.3", Pick("1.1.0-rc3", 5, "1.0.3 1.1.0", "1.0.2 1.0.9"), "a candidate counts as its version");
        Is("none", Pick("1.0.8.1", 5, "1.0.3 1.1.0", "1.0.2 1.0.9"), "nothing plays: nothing");
        Is("none", Pick("1.0.9", 5, "1.0.3 1.1.0", "1.0.2 1.0.9 nourl"), "no address: nothing");
        Is("1.0.1", Pick("1.0.9", 5, "1.0.3 1.1.0", "1.0.2 1.0.9 nourl", "1.0.1 1.0.9"), "the next one with an address");
        Is("none", Pick("1.0.9", 5, "1.0.2 1.0.9 nosha"), "without a SHA-256 it isn't fetched");
        Is("none", Pick("1.0.9", 5, "1.0.2 1.0.9 nosize"), "nor without a size");
        Is("1.10", Pick("1.0.9", 5, "1.9 1.0.9", "1.10 1.0.9", "1.11 2.0"), "by number, whatever the order");
        Is("1.0", Pick("1.1.0", 6, "2.0 1.1.0 f6", "1.0 1.0.9 f5"), "a package of a kind this launcher can't read is left out");
        Is("none", Pick("1.1.0", 6, "2.0 1.1.0", "1.0 1.0.9"), "and when the list doesn't say the kind, it isn't guessed");
        Is("1.0", Pick("1.0.9", 5, "2.0 1.1.0", "1.0 -"), "no app_min: any");
        Is("none", Pick("1.0.9", 5), "an empty list");
        Is("True False True", ModVersions.TooNew("1.0.9", 5, "1.1.0", 1) + " " + ModVersions.TooNew("1.1.0", 5, "1.1.0", 5) + " " + ModVersions.TooNew("9", 5, "", 6), "too new by the app, by neither, by the package");

        string sha3 = new('3', 64), sha2 = new('2', 64), sha1 = new('1', 64);
        string V(string v, string min, string sha, string address, int format = 5) =>
            $"{{\"version\":\"{v}\",\"app_min\":\"{min}\",\"package_format\":{format},\"size\":{v.Length},\"sha256\":\"{sha}\",{address}}}";
        string Mod(string id, string top, params string[] versions) => $"{{\"id\":\"{id}\",\"version\":\"1.0.3\",\"size\":9,\"sha256\":\"{sha3}\",{top},\"versions\":[{string.Join(",", versions)}]}}";
        var json = "{\"format\":\"sb3umod-library\",\"format_version\":1,\"mods\":[" + string.Join(",",
            Mod("open", "\"url\":\"files/o3\",\"app_min\":\"1.1.0\"", V("1.0.3", "1.1.0", sha3, "\"url\":\"files/o3\""), V("1.0.2", "1.0.9", sha2, "\"url\":\"files/o2\""), V("1.0", "1.0.9", sha1, "\"url\":\"files/o1\"")),
            Mod("azai", "\"app_only\":true,\"app_url\":\"app/a3\",\"app_min\":\"1.1.0\"", V("1.0.3", "1.1.0", sha3, "\"app_url\":\"app/a3\""), V("1.0.2", "1.0.9", sha2, "\"app_url\":\"app/a2\"")),
            Mod("away", "\"url\":\"files/w3\",\"app_min\":\"1.1.0\"", V("1.0.3", "1.1.0", sha3, "\"url\":\"files/w3\""), V("1.0.2", "1.0.9", sha2, "\"app_url\":\"https://other.example/w2\"")),
            Mod("kind", "\"url\":\"files/k3\",\"app_min\":\"1.0.9\",\"package_format\":99", V("1.0.3", "1.0.9", sha3, "\"url\":\"files/k3\"", 99), V("1.0.2", "1.0.9", sha2, "\"url\":\"files/k2\"")),
            Mod("paid", "\"url\":\"files/p3\",\"app_min\":\"1.1.0\",\"paid\":{\"price\":25000}", V("1.0.3", "1.1.0", sha3, "\"url\":\"files/p3\""), V("1.0.2", "1.0.9", sha2, "\"url\":\"files/p2\""))) + "]}";
        string Of(string app, string id)
        {
            var listing = new ModLibrary.Listing();
            ModLibrary.Parse(json, "https://example.org/mods/index.json", listing, app);
            var e = listing.Mods.First(m => m.Id == id);
            var o = e.Online();
            return $"{o.Version} {o.Url[(o.Url.LastIndexOf('/') + 1)..]} {o.Size} {o.Sha256![..1]} {(o.Headers.ContainsKey("X-App-Only") ? "app" : "open")} {(ModLibrary.TooNew(e, app) ? "too new" : "plays")} | {ModLibrary.NewestLine(e, app)}";
        }
        Is("1.0.2 o2 5 2 open plays | Version 1.0.3 needs SB3Utage 1.1.0.", Of("1.0.9", "open"), "the list, 1.0.9");
        Is("1.0.3 o3 9 3 open plays | ", Of("1.1.0-rc14", "open"), "the list, a candidate of 1.1.0: the newest, nothing said");
        Is("1.0.2 a2 5 2 app plays | Version 1.0.3 needs SB3Utage 1.1.0.", Of("1.0.9", "azai"), "one that only the app gives out, with its header");
        Is("1.0.3 w3 9 3 open too new | ", Of("1.0.9", "away"), "an app address of another server isn't taken: as before");
        Is("1.0.2 k2 5 2 open plays | Version 1.0.3 needs a newer SB3Utage.", Of("1.1.0", "kind"), "a package of a later kind");
        Is("1.0.3 p3 9 3 open too new | ", Of("1.0.9", "paid"), "a paid mod: the newest or nothing");
        Is("1.0.3 o3 9 3 open too new | ", Of("", "open"), "a version that isn't known: the newest, as it is");
    }

    /// <summary>`soon` in the library's list: early access mods with a day, and characters that are announced (server/modlib/FORMAT.md).</summary>
    public static void LibrarySoon()
    {
        var listing = new ModLibrary.Listing();
        ModLibrary.Parse("{\"format\":\"sb3umod-library\",\"format_version\":1,\"mods\":[],\"soon\":[" +
            "{\"id\":\"hanbei\",\"name\":\"Takenaka Hanbei\",\"author\":\"SB3\",\"description\":\"d\",\"opens\":\"2027-01-08T12:00:00Z\",\"preview\":\"previews/h.jpg\"}," +
            "{\"id\":\"azai\",\"name\":\" Azai Nagamasa \",\"announced\":true,\"note\":\" Opens with 1.0.9. \"}," +
            "{\"id\":\"katsuie\",\"name\":\"K\",\"announced\":true,\"opens\":\"2027-01-08T12:00:00Z\"}," +
            "{\"id\":\"ashikaga\",\"opens\":\"soon\"},{\"id\":\"Bad Id\"},7]}", "https://example.org/mods/index.json", listing);
        string Of(string id) => listing.Soon.FirstOrDefault(e => e.Id == id) is { } e ? $"{e.Name}|{e.Early}|{e.Announced}|{e.Opens}|{e.Note}|{e.Closed}|{e.Url}" : "none";
        var day = new DateTimeOffset(2027, 1, 8, 12, 0, 0, TimeSpan.Zero).ToUnixTimeMilliseconds();
        Check(listing.Soon.Count == 4 && listing.Mods.Count == 0, $"soon: {listing.Soon.Count} read, nothing to install");
        Check(Of("hanbei") == $"Takenaka Hanbei|True|False|{day}||True|" && listing.Soon[0].Preview == "https://example.org/mods/previews/h.jpg", "soon: early access with its day: " + Of("hanbei"));
        Check(Of("azai") == "Azai Nagamasa|False|True|0|Opens with 1.0.9.|True|", "soon: announced, with its note: " + Of("azai"));
        Check(Of("katsuie") == $"K|False|True|{day}||True|", "soon: announced with a day");
        Check(Of("ashikaga") == "ashikaga|False|True|0||True|", "soon: without a day that can be read: as announced, by its id: " + Of("ashikaga"));
        var none = new ModLibrary.Listing();
        ModLibrary.Parse("{\"format\":\"sb3umod-library\",\"format_version\":1,\"mods\":[],\"soon\":7}", "https://example.org/", none);
        Check(none.Soon.Count == 0, "soon: no list, none");
        Check(ModLibrary.Time("2027-01-08T12:00:00Z") == day && ModLibrary.Time("2027-01-08") == 0 && ModLibrary.Time("") == 0, "soon: times read");

        const long hour = 3_600_000;
        foreach (var (left, line) in new[]
                 {
                     (0L, "Open to everybody now. Refresh the list."), (1L, "Opens to everybody in less than 2 hours (DAY)"), (2 * hour, "Opens to everybody in less than 2 hours (DAY)"),
                     (2 * hour + 1, "Opens to everybody in 3 hours (DAY)"), (35 * hour, "Opens to everybody in 35 hours (DAY)"), (36 * hour, "Opens to everybody in 2 days (DAY)"),
                     (60 * hour - 1, "Opens to everybody in 3 days (DAY)"), (7 * 24 * hour, "Opens to everybody in 7 days (DAY)"),
                 })
        {
            Check(ModLibrary.OpensLine(day, day - left, "DAY") == line, $"soon: {left / (double)hour:0.##} hours before: " + ModLibrary.OpensLine(day, day - left, "DAY"));
        }
        Check(ModLibrary.OpensLine(day, 0, "DAY") == "Open to everybody from DAY", "soon: the server's time isn't known: the day alone");
        var entry = listing.Soon.ToDictionary(e => e.Id);
        ModLibrary.Listing At(long now) => new() { Clock = now - Environment.TickCount64 };
        Check(ModLibrary.OpensLine(entry["azai"], At(day - 9 * hour)) == "Coming soon" && ModLibrary.OpensLine(entry["katsuie"], At(day + 1)) == "Coming soon"
              && ModLibrary.OpensLine(entry["katsuie"], At(day - 48 * hour)).StartsWith("Opens to everybody in 2 days (", StringComparison.Ordinal), "soon: an announced one without a day, and one whose day is over: Coming soon");
        Check(ModLibrary.OpensLine(new ModLibrary.Entry { Early = true }, At(day)) == "", "soon: a member's mod without a day: nothing said");
        Tr.Init(Tr.Language.Indonesian);
        var said = ModLibrary.OpensLine(entry["hanbei"], At(day - 48 * hour));
        Check(said.StartsWith("Terbuka untuk semua dalam 2 hari (", StringComparison.Ordinal) && said.Contains("Jan 2027") && ModLibrary.OpensLine(entry["azai"], null) == "Segera hadir", "soon: in Indonesian: " + said);
        Tr.Init(Tr.Language.English);
    }
}
