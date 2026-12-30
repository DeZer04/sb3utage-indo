using System.Diagnostics;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using SB3Utage.Launcher;


/// <summary>
/// The mods (.sb3umod) checks: what needs no game file (Unit), and against the player's game files (Run): the Android
/// harness's cases (ModHarness/CrossCheck) ported, the Fuma packages against
/// tools/sb3umod's expected layers, every scenario applied again by tools/sb3umod (Python) and compared member by
/// member, and the launcher's own flow (install, tick, order, the layer at Play, Config.toml and the environment).
/// </summary>
internal static partial class ModChecks
{
    private static int failures, checks;

    public static int Failures => failures;

    private static void Check(bool ok, string what)
    {
        ++checks;
        if (!ok) ++failures;
        Console.WriteLine((ok ? "ok   " : "FAIL ") + what);
    }

    // --- without game files ---------------------------------------------------------------------------

    public static void Unit(string temp)
    {
        // ARC: an untouched member keeps its stream, a changed one is deflated anew, a stored member reads as it is.
        var a = new byte[3000];
        for (var i = 0; i < a.Length; ++i) a[i] = (byte)(i * 7);
        var b = Encoding.ASCII.GetBytes("stored as it is");
        var arcBytes = MakeArc(7, ("dir\\a", 0x241f5debu, 2, a, true), ("dir\\b", 0x58a15856u, 0, b, false));
        var arc = ArcFile.Parse(arcBytes);
        Check(arc.Version == 7 && arc.Members.Count == 2 && arc.Members[0].Key == "dir\\a:241f5deb", "ARC: parsed (version, members, key)");
        Check(arc.Members[0].Content().AsSpan().SequenceEqual(a) && arc.Members[1].Content().AsSpan().SequenceEqual(b), "ARC: zlib and stored members read");
        Check(arc.ToBytes().AsSpan().SequenceEqual(arcBytes), "ARC: written back byte for byte when nothing changed");
        var changed = Encoding.ASCII.GetBytes("a new member content, longer than before");
        arc.Members[1].Set(changed, 5);
        arc.Insert(1, "dir\\new", 0x12345678u, 2, b);
        var again = ArcFile.Parse(arc.ToBytes());
        Check(again.Members.Count == 3 && again.Members[1].Key == "dir\\new:12345678" && again.Members[2].Flags == 5
              && again.Members[2].Content().AsSpan().SequenceEqual(changed) && again.Members[0].SameStream(ArcFile.Parse(arcBytes).Members[0]),
            "ARC: changed and inserted members, the untouched stream reused");
        Check(Throws(() => ArcFile.Parse(new byte[] { 0, (byte)'C', (byte)'R', (byte)'A', 0, 7, 0, 9 })).Contains("cut short"), "ARC: a cut table is refused");

        // The order mods are merged in: moving one that has nothing to do with the others makes nothing anew.
        static ModLayer.Mod Made(string id, string path, params string[] requires)
        {
            var m = new ModPackage.Manifest { Id = id, Version = "1" };
            m.Files.Add(new ModPackage.Target { Path = path });
            m.Requires.AddRange(requires);
            return new ModLayer.Mod(id, "1", id, "", m);
        }
        static string Ids(IEnumerable<ModLayer.Mod> mods) => string.Join(",", mods.Select(m => m.Id));
        var (one, two, three) = (Made("one", "nativeWii/a.arc"), Made("two", "nativeWii/b.arc"), Made("three", "nativeWii/A.ARC"));
        Check(Ids(ModLayer.Canonical(new[] { two, one })) == "one,two" && Ids(ModLayer.Canonical(new[] { one, two })) == "one,two", "order: two mods that share nothing, one order");
        Check(Ids(ModLayer.Canonical(new[] { two, three, one })) == "three,one,two" && Ids(ModLayer.Canonical(new[] { one, two, three })) == "one,three,two",
            "order: two mods of the same file stay as the player has them");
        Check(Ids(ModLayer.Canonical(new[] { two, Made("needs", "nativeWii/c.arc", "two") })) == "two,needs", "order: a mod stays above one it needs");
        Check(string.Join(",", ModLayer.TextureOrder(new[] { "two", "one", "off" }, new[] { "off", "one", "two" }, new[] { "one", "two" })) == "two,one",
            "order: texture packs in the player's order, without a mod that is refused");

        // The packer: zlib 1.3.1's own streams at level 6 (Python's zlib.compress(Sample(kind, size), 6)), as the app's.
        foreach (var (kind, size, length, sha1) in new[]
                 {
                     (3, 0, 8, "e8ec3d88b62ebf526e4e5a4ff6162a3aa48a6b78"), (3, 1, 9, "9f5cc61b72724ae440aa8e09fe49cc3c1fb38996"),
                     (3, 2, 10, "d056e6a5b596ce7d120a81cb2a0eb1931b54779c"), (0, 100000, 120, "bb37752065b9dcb107ef1d51549bb747de44c0b3"),
                     (1, 100000, 100041, "549f986c1fbd34d213a265312825d6f7dab4bb4e"), (2, 70000, 24232, "7cd912af331d6c70f7099d70c5d4298225797524"),
                     (3, 5000, 452, "b947e7cd5b1a90588f8a44717a91f70772c600ec"), (3, 400000, 20650, "5e65203e530d7cd39561acd67b038661208e41d3"),
                 })
        {
            var stream = ArcFile.Deflate(Sample(kind, size));
            Check(stream.Length == length && Sha1Hex(stream) == sha1, $"packer: {size} bytes of kind {kind} as zlib packs them ({stream.Length})");
        }

        // mod.json
        Check(ModPackage.CompareVersions("1.10", "1.9") > 0 && ModPackage.CompareVersions("1.0.8.1-test", "1.0.8.1") == 0
              && ModPackage.CompareVersions("1.0.9", "1.0.8.1") > 0, "versions compare as the app's");
        var good = Manifest("good", "\"files\":[{\"path\":\"nativeWii/x.arc\",\"kind\":\"arc\",\"orig_size\":10,\"members\":[" +
                            "{\"member\":\"a\\\\b\",\"type\":\"0000ABCD\",\"flags\":2,\"op\":\"replace\",\"src_size\":1,\"src_sha1\":\"" + new string('A', 40) +
                            "\",\"dst_size\":1,\"dst_sha1\":\"" + new string('b', 40) + "\",\"payload\":\"payload/1.bin\"}," +
                            "{\"member\":\"a\\\\c\",\"type\":\"00000001\",\"flags\":2,\"op\":\"add\",\"dst_size\":1,\"dst_sha1\":\"" + new string('c', 40) +
                            "\",\"payload\":\"payload/2.bin\",\"after\":\"a\\\\b:0000ABCD\"}]}],\"textures_base\":\"jp\"");
        var m = ModPackage.Parse(good);
        Check(m.Id == "good" && m.Files.Count == 1 && m.Files[0].Ops[0].Type == 0xabcd && m.Files[0].Ops[0].SrcSha1 == new string('a', 40)
              && m.Files[0].Ops[1].After == "a\\b:0000abcd" && m.TexturesBase.SequenceEqual(new[] { "jp" }), "mod.json read (type, sha1 lower case, after, textures_base)");
        Check(ParseError(Manifest("x", "\"files\":[]").Replace("\"format_version\":1", $"\"format_version\":{ModPackage.FormatVersion + 1}")).Contains("newer"), "a newer format_version: needs a newer SB3Utage");
        Check(ParseError(Manifest("x", "\"files\":[]").Replace("S3HJ08", "RMCE01")).Contains("another game"), "another game's mod refused");
        Check(ParseError(Manifest("Bad Id", "\"files\":[]")).Contains("(id)"), "a bad id refused");
        Check(ParseError(Manifest("x", "\"files\":[{\"path\":\"../x.arc\",\"kind\":\"file\",\"op\":\"add\",\"dst_size\":1,\"dst_sha1\":\"" + new string('c', 40) + "\",\"payload\":\"payload/1.bin\"}]")).Contains("path"),
            "a path outside nativeWii/ refused");
        Check(ParseError(good.Replace("\"member\":\"a\\\\c\"", "\"member\":\"a\\\\b\"").Replace("\"type\":\"00000001\"", "\"type\":\"0000abcd\"")).Contains("member twice"),
            "a member listed twice refused");
        Check(ParseError("{\"format\":\"sb3umod\"").Contains("damaged"), "broken JSON: damaged");
        Check(ModLayer.Key("jp", new[] { new ModLayer.Mod("a", "1", "00", "", null) }) == Sha1Hex("sb3umod-merge-3jpa@1:00"), "layer key as the spec writes it");

        // extra characters (spec draft 3)
        const string added = "\"kind\":\"file\",\"op\":\"add\",\"dst_size\":1,\"dst_sha1\":\"cccccccccccccccccccccccccccccccccccccccc\",\"payload\":\"payload/1.bin\"";
        string WithCharacter(string character, string file = "") => Manifest("extra", "\"files\":[{\"path\":\"nativeWii/roster/extra/azai/ui.arc\"," + added + "}," +
            "{\"path\":\"nativeWii/roster/extra/azai/moveset.toml\"," + added + "}" + file + "],\"characters\":[" + character + "]")
            .Replace("\"format_version\":1", "\"format_version\":2");
        const string azai = "\"id\":\"azai\",\"base\":7,\"names\":{\"en\":\"Azai \\\"N\\\"\",\"ja\":\"\u6d45\u4e95\"}";
        var extra = ModPackage.Parse(WithCharacter("{" + azai + ",\"group\":\"b4s\",\"own_names\":true,\"hide_weapon_slots\":[2,3],\"weapon_attack\":[120,-1],\"element\":\"light\"," +
                                                   "\"stats\":{\"hp\":1300,\"attack\":100,\"defense\":97.5}}"));
        Check(extra.Characters.Count == 1 && extra.Characters[0].Base == 7 && extra.Characters[0].Costume == 1 && extra.Characters[0].Unlock == "always", "a character read, with its defaults");
        var toml = ModLayer.RosterToml(new[] { new ModLayer.Mod("extra", "0.1", "00", "", extra) })!;
        Check(toml.EndsWith("[[character]]\nkey = \"extra/azai\"\nmod_version = \"0.1\"\nbase = 7\ncostume = 1\nname_en = \"Azai \\\"N\\\"\"\n" +
                            "name_id = \"Azai \\\"N\\\"\"\nname_ja = \"\u6d45\u4e95\"\nunlock = \"always\"\ngroup = \"b4s\"\nelement = \"light\"\nstats = [1300, 100.0, 97.5]\n" +
                            "ui_tag = \"469ce28c70\"\nname_tag = \"ryq28\"\nhide_weapon_slots = [2, 3]\nweapon_attack = [120, -1]\n" +
                            "dir = \"/nativeWii/roster/extra/azai\"\nfiles = [\"moveset.toml\", \"ui.arc\"]\n\n", StringComparison.Ordinal), "roster.toml as the spec writes it");
        Check(ModLayer.RosterToml(new[] { new ModLayer.Mod("good", "1", "00", "", m) }) == null, "no character: no roster.toml");
        foreach (var (character, file, what) in new[]
                 {
                     (azai.Replace("azai", "Azai"), "", "character id"), (azai.Replace(":7", ":30"), "", "character azai"),
                     (azai.Replace("\"en\"", "\"xx\""), "", "character name azai"), (azai + ",\"own_names\":1", "", "character own_names azai"),
                     (azai + ",\"hide_weapon_slots\":[12]", "", "character hide_weapon_slots azai"), (azai + ",\"weapon_attack\":[1,2,3,4,5,6,7,8]", "", "character weapon_attack azai"),
                     (azai + ",\"element\":7", "", "character element azai"), (azai + ",\"stats\":{\"hp\":999,\"attack\":1,\"defense\":1}", "", "character stats azai"),
                     (azai, ",{\"path\":\"nativeWii/roster/extra/other/ui.arc\"," + added + "}", "no character owns nativeWii/roster/extra/other/ui.arc"),
                     (azai, ",{\"path\":\"nativeWii/rom/x.arc\",\"from\":\"nativeWii/rom/y.arc\"," + added + "}", "from: nativeWii/rom/x.arc"),
                     (azai, ",{\"path\":\"nativeWii/roster/extra/azai/x.arc\",\"from\":\"../y.arc\"," + added + "}", "from: nativeWii/roster/extra/azai/x.arc"),
                 })
        {
            var error = ParseError(WithCharacter("{" + character + "}", file));
            Check(error.Contains("(mod.json: " + what + ")"), "refused: " + what + (error.Contains(what) ? "" : " (said: " + error + ")"));
        }
        Check(ParseError(WithCharacter("{" + azai + "}").Replace("\"format_version\":2", "\"format_version\":1")).Contains("format_version"), "characters need format_version 2");

        // What only a later version knows is no damage: he plays without it, and the player is told (the app's ModPackageTest.java).
        string Got(string more)
        {
            var x = ModPackage.Parse(WithCharacter("{" + azai + more + "}"));
            var c = x.Characters[0];
            return $"{c.Group} {c.Element ?? "-"} {c.Unlock} {ModPackage.Later(x).Count}";
        }
        Check(Got("") == "mod - always 0" && Got(",\"group\":\"b4s\",\"element\":\"wind\",\"unlock\":\"with_base\"") == "b4s wind with_base 0", "later: a page, an element and a rule of this version");
        Check(Got(",\"group\":\"kessen\"") == "mod - always 1" && Got(",\"element\":\"water\"") == "mod - always 1" && Got(",\"unlock\":\"story\"") == "mod - always 0"
              && Got(",\"group\":\"kessen\",\"element\":\"water\"") == "mod - always 2", "later: an unknown page, element, rule");
        var app = ModPackage.App;
        try
        {
            ModPackage.App = "1.1.0";
            string For(string min) => ParseError(WithCharacter("{" + azai.Replace(":7", ":44") + "}").Replace("\"format_version\":2", "\"app_min\":\"" + min + "\",\"format_version\":2"));
            Check(For("1.2.0") == "Needs SB3Utage 1.2.0 or newer." && For("1.1.0").Contains("character azai"), "later: app_min is asked before \"damaged\": " + For("1.2.0"));
            ModPackage.App = "";
            Check(For("1.2.0").Contains("character azai"), "later: this version not known: as before");
        }
        finally
        {
            ModPackage.App = app;
        }

        // The move file's words (MoveWords), as in the app.
        var words = new MoveWords("# a list\nformat\nname\nrow\nrow/entries\nentries/lv\tsince 1.0.9\nstate\nstate/id\nstate/phase\nphase/fx\nfx/row\nmodes\nmodes/*\nmodes/speed\nmodes/look\nlook/spin\n");
        const string moves = "format = 1\nname = \"x = 1\" # y = 2\n[[row]]\nentries = [{lv = 1}, {lv = 2}]\n[[state]]\nid = 'a'\n[[state.phase]]\nfx = [{row = 1}]\n[modes.rage]\nspeed = 1.4\nlook = {spin = 3}\n[modes.\"Dark Rage\"]\nspeed = 2";
        string Strange(string text) => string.Join(", ", words.Unknown(text));
        Check(Strange(moves) == "", "words: all known, names of the author's own among them");
        Check(Strange(moves.Replace("fx = [{row = 1}]", "fx = [{row = 1}]\ndrag = 2")) == "phase/drag", "words: one in a table where it isn't known");
        Check(Strange("[[state]]\n[[state.phase]]\nfx = [{lv = 1}]\n[[row]]\nlv = 2\n[[lock]]\nid = 3\nwhat = {a = 1}\n[[lock]]\nid = 4") == "fx/lv, row/lv, lock, lock/id, lock/what, what/a", "words: each once, and those below an unknown one, as the game names them");
        var item = new MoveWords("*_item\nitem\nitem/name\nstate\nstate/rate\nstate/on\non/window\n");
        Check(item.Unknown("[item]\nname = 'x'\n[[state]]\nrate = 1\nrate_item = 2\non = {window = 1, window_item = 2}\non_item = {window = 3, window_item = 4}").Count == 0
              && string.Join(", ", item.Unknown("[[state]]\nlock_item = 1\nwindow_item = 2")) == "state/lock_item, state/window_item", "words: a word's value for his own item (_item)");
        Check(MoveWords.Known is { } built && built.Unknown("format = 1\n[[state]]\nno_such_word = 1").Count == 1, "words: the launcher has its list");
        Check(Strange("[modes.rage]\nheat = 1\nspeed = 2\nlook = {turn = 1, spin = 2}") == "modes/heat, look/turn", "words: below a name of the author's own");
        Check(new MoveWords("").Unknown("lock = 1").Count == 0, "words: without a list nothing is said");
        Check(MoveWords.Format("") == 1 && MoveWords.Format("format = 1") == 1 && MoveWords.Format("# format = 9\nformat = 2 # c\n[a]\nformat = 7") == 2 && MoveWords.Format("format=1_2") == 12, "words: the format at the top");
        var random = new Random(3);
        var crashed = 0;
        for (var i = 0; i < 30000; ++i)
        {
            var broken = new StringBuilder(moves);
            for (var k = random.Next(4); k >= 0; --k) broken[random.Next(broken.Length)] = "[]{}\"'=.,#\n\\ a1"[random.Next(15)];
            try
            {
                words.Unknown(i % 2 == 0 ? broken.ToString() : broken.ToString()[..random.Next(broken.Length)]);
            }
            catch (Exception)
            {
                ++crashed;
            }
        }
        Check(crashed == 0, $"words: 30,000 broken move files, {crashed} crash");

        // `lang`: a file entry's own ops for the language the game talks on the base
        string InLang(string ui, string arc = "") => WithCharacter("{" + azai + "}").Replace("azai/ui.arc\"," + added, "azai/ui.arc\"," + added + ",\"lang\":" + ui)
            .Replace("\"files\":[", "\"files\":[{\"path\":\"nativeWii/roster/extra/azai/rom/x.arc\",\"from\":\"nativeWii/rom/x.arc\",\"kind\":\"arc\",\"members\":[" +
                Member("n", "1") + "]" + arc + "},");
        static string Member(string name, string payload) => "{\"member\":\"" + name + "\",\"type\":\"0000abcd\",\"flags\":2," + added[(added.IndexOf(',') + 1)..].Replace("/1.bin", "/" + payload + ".bin") + "}";
        var english = "{\"en\":{" + added[(added.IndexOf(',') + 1)..].Replace("/1.bin", "/2.bin") + "},\"xx\":7}";
        var spoken = ModPackage.Parse(InLang(english, ",\"lang\":{\"ja\":{\"members\":[" + Member("n", "3") + "," + Member("m", "4") + "]}}"));
        string Plays(string language) => string.Join(" ", spoken.In(language).Files.Take(2).SelectMany(f => f.Ops).Select(op => op.Payload![8..^4]));
        Check(Plays("id") == "1 1" && Plays("en") == "1 2" && Plays("ja") == "3 4 1", $"lang: each language's own ops, else the normal list ({Plays("id")}, {Plays("en")}, {Plays("ja")})");
        Check(spoken.In("id") == spoken && spoken.In("ja").Files[0].From == "nativeWii/rom/x.arc" && spoken.In("ja").Characters.Count == 1 && spoken.In("ja").Files.Count == 3,
            "lang: the rest of the entry and of the mod stays");
        foreach (var (ui, what) in new[] { ("7", "lang: "), ("{\"en\":[]}", "lang: "), ("{\"en\":{}}", "op"), ("{\"ja\":{\"op\":\"remove\"}}", "src_sha1") })
        {
            Check(ParseError(InLang(ui)).Contains("(mod.json: " + what), "refused: lang " + ui);
        }
        Check(ParseError(InLang(english, ",\"lang\":{\"en\":{\"members\":[]}}")).Contains("no members"), "refused: a language's list without members");
        ModLayer.Files talk = path => path == "nativeWii/rom/jpn/id/msg_m001_pl000.arc" ? new byte[1] : null;
        Check(ModLayer.Language("jp", null, "ja") == "ja" && ModLayer.Language("desc@1.0", _ => null, "ja") == "ja"
              && ModLayer.Language("jp", null, "id") == "id" && ModLayer.Language("desc@1.0", _ => null, "en") == "en"
              && new[] { "full@1.4.0", "full-sn@1.4.0", "manual@1", "zen@1" }.All(tag => ModLayer.Language(tag, talk, "ja") == "id")
              && new[] { "full-en@1.0.1", "en@2", "my_en@1" }.All(tag => ModLayer.Language(tag, talk, "ja") == "en"), "the language of a base: none and desc ja, full-en en, the others id");

        // texture names and the base maps the launcher carries
        Check(TextureNames.IsTextureName("tex1_64x64_m_0123456789abcdef_14.png") && TextureNames.IsTextureName("TEX1_8x8_0123456789ABCDEF_$_9_arb.DDS")
              && !TextureNames.IsTextureName("tex1_64x64_0123456789abcdef_14_mip1.png"), "texture names read as aurora does");
        Check(TextureNames.Key("tex1_64x64_m_0123456789ABCDEF_14_arb.png") == "tex1_64x64_0123456789abcdef_14", "texture key: no _m, _arb, extension");
        var maps = TextureBase.Available();
        Check(maps.Contains("full@1.4.0") && maps.Contains("full-sn@1.4.0") && maps.Contains("desc@1.0"), "texture base maps embedded: " + string.Join(", ", maps));
        Check(TextureBase.Pick("full-sn@1.4.1", maps) == "full-sn@1.4.0" && TextureBase.Pick("full@9.9", maps) == "full@1.4.0"
              && TextureBase.Pick("jp", maps) == null && TextureBase.Family("full-sn@1.4.0") == "full", "base map picked by version, id, family");
        var full = TextureBase.Load("full@1.4.0");
        Check(full.Count == 1 && TextureBase.Load("jp").Count == maps.Count, "maps loaded (one for a patch, all on the Japanese game)");

        // the online list's mods
        var online = PatchCatalog.Mods("{\"patches\":[],\"mods\":[{\"id\":\"fuma-sayap-k2\",\"name\":\"Sayap\",\"version\":1.1,\"url\":\"https://x/y.sb3umod\"," +
                                       "\"size\":564968,\"sha256\":\"ab\",\"app_min\":\"1.0.8.1\"},{\"id\":\"Bad\",\"version\":\"1\",\"url\":\"u\"},{\"id\":\"nourl\",\"version\":\"1\"}]}");
        Check(online.Count == 1 && online[0].Version == "1.1" && online[0].Size == 564968 && online[0].AppMin == "1.0.8.1", "online mods read as the app reads them");
        Check(PatchCatalog.Mods("{\"patches\":[]}").Count == 0 && PatchCatalog.Mods("not json").Count == 0, "no mods online: none");

        // the mod library's index (server/modlib/FORMAT.md)
        var sha = new string('a', 64);
        var index = "{\"format\":\"sb3umod-library\",\"format_version\":1,\"mods\":[" +
                    "{\"id\":\"fuma-sayap-k2\",\"name\":\"Sayap\",\"version\":\"1.1\",\"url\":\"files/fuma-sayap-k2-1.1-aaaaaaaa.sb3umod\",\"size\":5,\"sha256\":\"" + sha + "\"," +
                    "\"preview\":\"previews/fuma-sayap-k2-1.1-aaaaaaaa.jpg\",\"bases\":{\"any\":false,\"tested\":[\"jp\",\"full@1.4.0\"]},\"tags\":[\"model\"],\"characters\":[\"Fuma Kotaro\"]," +
                    "\"versions\":[{\"version\":\"1.1\",\"date\":\"2026-12-19\"},{\"version\":\"1.0\"}]}," +
                    "{\"id\":\"nosha\",\"version\":\"1\",\"url\":\"files/x.sb3umod\"}," +
                    "{\"id\":\"tex\",\"version\":\"1\",\"url\":\"https://cdn.example/t.sb3umod\",\"sha256\":\"" + sha + "\",\"has_textures\":true,\"textures_base\":[\"jp\"],\"app_min\":\"99.0\"}]}";
        var listing = new ModLibrary.Listing();
        ModLibrary.Parse(index, "http://library.example:8080/mods/index.json", listing);
        var fuma = listing.Mods.FirstOrDefault(m => m.Id == "fuma-sayap-k2");
        Check(listing.Mods.Count == 2 && fuma != null && fuma.Url == "http://library.example:8080/mods/files/fuma-sayap-k2-1.1-aaaaaaaa.sb3umod"
              && fuma.Preview == "http://library.example:8080/mods/previews/fuma-sayap-k2-1.1-aaaaaaaa.jpg" && fuma.Versions.Count == 2,
              "library: relative URLs resolved, a mod without sha256 left out");
        Check(listing.Mods[1].Url == "https://cdn.example/t.sb3umod", "library: absolute URLs kept");
        Check(fuma != null && ModLibrary.Misfit(fuma, "full@1.4.0", "1.0.9") == null && ModLibrary.Misfit(fuma, "jp", "1.0.9") == null
              && ModLibrary.Misfit(fuma, "full@1.5.0", "1.0.9") != null && ModLibrary.Misfit(fuma, "desc@1.0", "1.0.9") != null, "library: bases.tested judged as ModLayer does");
        Check(ModLibrary.Misfit(listing.Mods[1], "jp", "1.0.9") != null && ModLibrary.TooNew(listing.Mods[1], "1.0.9"), "library: app_min too new");
        listing.Mods[1].AppMin = "";
        Check(ModLibrary.Misfit(listing.Mods[1], "jp", "1.0.9") == null && ModLibrary.Misfit(listing.Mods[1], "full@1.4.0", "1.0.9") != null,
              "library: textures_base against the base in use");
        var refused = false;
        try { ModLibrary.Parse("{\"format\":\"sb3umod-library\",\"format_version\":2,\"mods\":[]}", "http://x/", new ModLibrary.Listing()); }
        catch (IOException) { refused = true; }
        Check(refused, "library: a newer format is refused");
        var preset = Environment.GetEnvironmentVariable("SB3UTAGE_MOD_LIBRARY") is { Length: > 0 } || ModLibrary.BuiltIn.Length > 0;
        Check(preset || ModLibrary.IndexUrl("{\"mods_library\":\"https://example.org/mods/\"}") == "https://example.org/mods/index.json",
              "library: mods_library read from the online list" + (preset ? " (skipped: this build sets its own library)" : ""));

        // a damaged-file note from the mods' layer
        var damage = DamagedFile.Parse("file: /nativeWii/rom/player/pl008/pl008.arc\nhost: C:/d/Mods/.layer/abc/sb3umods\\rom\\player\\pl008\\pl008.arc\n" +
                                       "source: folder\nerror: host file is missing\n", @"C:\d\Riivolution", @"C:\d\Mods\.layer");
        Check(damage?.Where == DamagedFile.Source.Mods && damage.Body().Contains("Mods tab"), "damaged note: a file of the mods' layer");
    }

    /// <summary>The same bytes for the same kind and size, here and in Python (the packer's references).</summary>
    private static byte[] Sample(int kind, int size)
    {
        var d = new byte[size];
        var x = unchecked((uint)size * 2654435761u + (uint)kind);
        uint Next() => (x = unchecked(x * 1103515245u + 12345u)) >> 16;
        for (var i = 0; i < size;)
        {
            var r = Next();
            if (kind == 0) d[i++] = 0;
            else if (kind == 1) d[i++] = (byte)r;
            else if (kind == 2) d[i++] = (byte)(97 + r % 5);
            else if (i > 300 && r % 4 == 0)
            {
                Next();
                var back = 1 + (int)((x >> 8) % (uint)Math.Min(i, 40000));
                for (var n = 3 + r / 4 % 280; n > 0 && i < size; --n, ++i) d[i] = d[i - back];
            }
            else d[i++] = (byte)(r & 0x3F);
        }
        return d;
    }

    // --- extra characters, against tools/sb3umod --------------------------------------------------------

    /// <summary>
    /// `packages` (lowest priority first) over the disc at `jp` and, with `fullRoot`, an installed patch: the launcher's
    /// layer against the one tools/sb3umod makes, the same files with the same bytes.
    /// </summary>
    public static void Characters(string jp, string? fullRoot, string? baseTag, string work, string python, string repo, IReadOnlyList<string> packages)
    {
        var layers = Path.Combine(work, "cs");
        ModLayer.TryDelete(layers);
        var (r, tag, label) = Layer(jp, fullRoot, baseTag, layers, packages);
        var reference = Path.Combine(work, "py");
        ModLayer.TryDelete(reference);
        var args = new List<string> { "-I", Path.Combine(repo, "tools", "sb3umod", "sb3umod.py"), "apply", "--orig", jp, "--out", reference, "--layout", "riivolution" };
        if (fullRoot != null) args.AddRange(new[] { "--base", Path.Combine(fullRoot, "S3HJ08"), "--base-label", tag });
        args.AddRange(packages);
        var (code, output) = RunProcess(python, args);
        Check(code == 0 && output.Contains("key " + r.Key + ";"), label + ": tools/sb3umod applied them, key " + r.Key[..12]);
        var layer = ModLayer.Ready(layers, r.Key)!;
        static List<string> Tree(string dir) => Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories).Select(f => Path.GetRelativePath(dir, f))
            .Where(f => f != ModLayer.Marker).OrderBy(f => f, StringComparer.Ordinal).ToList();
        var mine = Tree(layer);
        var theirs = Tree(reference);
        Check(mine.SequenceEqual(theirs), $"{label}: the same files ({mine.Count}, the reference {theirs.Count})");
        var bad = 0;
        long bytes = 0;
        foreach (var f in mine.Intersect(theirs))
        {
            var a = File.ReadAllBytes(Path.Combine(layer, f));
            bytes += a.Length;
            if (a.AsSpan().SequenceEqual(File.ReadAllBytes(Path.Combine(reference, f)))) continue;
            if (++bad <= 10) Console.WriteLine("     differs: " + f);
        }
        Check(bad == 0, $"{label}: every file byte for byte ({bytes >> 20} MB, {bad} differ)");
        ModLayer.TryDelete(layers);
        ModLayer.TryDelete(reference);
    }

    /// <summary>The website's membership code (SBM-) is told from the app's (SB3-): never kept, never sent, not even one an older launcher kept.</summary>
    public static void MembershipCode(string work)
    {
        var file = Path.Combine(work, "early.dat");
        var early = new EarlyAccess(file);
        foreach (var code in new[] { "SBM-ABCDE-FGHJK-MNPQR", "sbm-abcde-fghjk-mnpqr", "SBM ABCDE FGHJK MNPQR", " sB-m-ABCDEFGHJKMNPQR", "SBM-ABCDE" })
        {
            Check(EarlyAccess.IsMembershipCode(code) && !early.SetCode(code) && early.Code == null && !File.Exists(file), $"a membership code isn't kept: '{code}'");
        }
        Check(!EarlyAccess.IsMembershipCode("SB3-SBMAA-AAAAA-AAAAA") && early.SetCode("SB3-SBMAA-AAAAA-AAAAA") && early.Code == "SB3-SBMAA-AAAAA-AAAAA" && !early.HasMembershipCode, "the app's code is, with SBM in the middle too");
        var device = early.Device;
        Check(!early.SetCode("SBM-ABCDE-FGHJK-MNPQR") && early.Code == "SB3-SBMAA-AAAAA-AAAAA" && early.Device == device, "a membership code doesn't take its place");
        // as a launcher before this one left it
        var seal = typeof(EarlyAccess).GetMethod("Dpapi", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static)!;
        File.WriteAllBytes(file, (byte[])seal.Invoke(null, new object[] { Encoding.UTF8.GetBytes($"{{\"code\":\"SBM-ABCDE-FGHJK-MNPQR\",\"device\":\"{device}\"}}"), true })!);
        var older = new EarlyAccess(file);
        Check(older.HasMembershipCode && older.Code == null && older.Device == device, "one an older launcher kept: none to send, this install's number stays");
        Check(older.SetCode("SB3-AAAAA-AAAAA-AAAAA") && !older.HasMembershipCode && new EarlyAccess(file).Code == "SB3-AAAAA-AAAAA-AAAAA", "the app's code replaces it");
        Tr.Init(Tr.Language.Indonesian);
        Check(EarlyAccess.MembershipCodeHint == "Ini kode membership. Masukkan di halaman Membership di web, lalu buat kode aplikasi (diawali SB3-) di sana.", "what the window says in Indonesian");
        Tr.Init(Tr.Language.English);
    }

    /// <summary>
    /// The early access of a test library (server/modlib/portal.py on this PC) as the Mods tab uses it: the sealed code,
    /// the list, a mod only the app may fetch, another install with the same code, a wrong code.
    /// </summary>
    public static async Task Early(string index, string code, string work)
    {
        Environment.SetEnvironmentVariable("SB3UTAGE_MOD_LIBRARY", index);
        GameSetup Home(string name)
        {
            var dir = Path.GetFullPath(Path.Combine(work, name));
            Directory.CreateDirectory(dir);
            var layout = RuntimeLayout.Find(dir, null, dir);
            return new GameSetup(layout, LauncherSettings.Load(layout.SettingsPath));
        }
        async Task<string> Fails(Func<Task> what)
        {
            try
            {
                await what();
                return "";
            }
            catch (IOException e)
            {
                return e.Message;
            }
        }
        Task<ModLibrary.Listing> List(GameSetup s) => ModLibrary.Load(Path.Combine(s.Layout.DataDir, "cache"), null, member: s.Early);
        var first = Home("first");
        Check((await List(first)).Mods.All(m => !m.Early), "without a code: no early access mods");
        Check(!File.Exists(first.Layout.EarlyPath), "without a code nothing is kept");
        Check(!first.Early.SetCode("abc") && first.Early.Code == null, "a text that can't be a code is refused");
        Check(first.Early.SetCode(code), "the code is taken");
        var bytes = File.ReadAllBytes(first.Layout.EarlyPath);
        Check(new EarlyAccess(first.Layout.EarlyPath) is { } again && again.Code == code && Guid.TryParse(again.Device, out _) && again.Device == first.Early.Device, "it is read back, with this install's random number");
        bytes = File.ReadAllBytes(first.Layout.EarlyPath);
        Check(!Encoding.Latin1.GetString(bytes).Contains(code[4..9]) && !Encoding.Latin1.GetString(bytes).Contains(first.Early.Device[..8]), "neither can be read in the file");
        var listing = await List(first);
        var mod = listing.Mods.FirstOrDefault(m => m.Early && m.AppOnly);
        Check(listing.EarlyError == null && mod != null, $"the list has the member's mods {listing.EarlyError}");
        if (mod == null) return;
        Check(!File.ReadAllText(Path.Combine(first.Layout.DataDir, "cache", "index.json")).Contains(mod.Id), "the saved copy of the list doesn't name them");
        var online = mod.Online();
        Check(await Fails(() => first.Mods.Download(online, (_, _) => { }, CancellationToken.None)) is { Length: > 0 } no, "the link without the code: refused");
        await ModLibrary.AppLink(online, first.Early, CancellationToken.None);
        var got = await first.Mods.Download(online, (_, _) => { }, CancellationToken.None);
        Check(got?.Id == mod.Id, $"with it: installed {got?.Id} {got?.Version}");
        var second = Home("second");
        second.Early.SetCode(code);
        listing = await List(second);
        Check(listing.Mods.All(m => !m.Early) && listing.EarlyError != null, "the same code on another install: " + listing.EarlyError);
        Check(first.Early.Device != second.Early.Device, "another install has another number");
        Check(await Fails(() => ModLibrary.AppLink(mod.Online(), second.Early, CancellationToken.None)) is { Length: > 0 }, "and gets no link");
        second.Early.SetCode("SB3-AAAAA-AAAAA-AAAAA");
        listing = await List(second);
        Check(listing.EarlyError != null, "a wrong code: " + listing.EarlyError);
        File.WriteAllBytes(second.Layout.EarlyPath, bytes.Reverse().ToArray());
        Check(new EarlyAccess(second.Layout.EarlyPath).Code == null, "a damaged file: as if there were no code");
        first.Early.SetCode(null);
        Check((await List(first)).Mods.All(m => !m.Early) && first.Early.Code == null, "the code removed: the public list only");
    }

    /// <summary>The launcher's layer of `packages` in `layers`; returns it, the base's tag and a label for the checks.</summary>
    public static (ModLayer.Result Result, string Tag, string Label) Layer(string jp, string? fullRoot, string? baseTag, string layers, IReadOnlyList<string> packages)
    {
        // (the merge deletes every other layer beside its own)
        if (Directory.Exists(layers) && Directory.EnumerateFileSystemEntries(layers).Any()) throw new ArgumentException(layers + " isn't empty");
        ModLayer.Files disc = path =>
        {
            var f = Path.Combine(jp, path.Replace('/', '\\'));
            return File.Exists(f) ? File.ReadAllBytes(f) : null;
        };
        var tag = fullRoot == null ? "jp" : baseTag ?? throw new ArgumentException("--base needs --base-label");
        var mods = new List<ModLayer.Mod>();
        foreach (var file in packages)
        {
            using var package = ModPackage.Open(file);
            using var stream = File.OpenRead(file);
            mods.Add(new ModLayer.Mod(package.Info.Id, package.Info.Version, ModLayer.Hex(SHA256.HashData(stream)), file, package.Info));
        }
        var label = string.Join(" + ", mods.Select(m => m.Id + " " + m.Version)) + " on " + tag;
        var sw = Stopwatch.StartNew();
        var r = ModLayer.Build(layers, disc, fullRoot == null ? null : ModLayer.RiivolutionFiles(fullRoot), mods, tag, null, null, null, CancellationToken.None)!;
        Console.WriteLine($"{label}: layer built in {sw.ElapsedMilliseconds} ms, {r.Files.Count} files, {Process.GetCurrentProcess().PeakWorkingSet64 >> 20} MB at most");
        Check(r.Refused.Count == 0, label + ": nothing refused " + string.Join("; ", r.Refused.Select(x => x.Key + ": " + x.Value)));
        return (r, tag, label);
    }

    // --- against the game files ------------------------------------------------------------------------

    /// <summary>`jp`: the extracted disc's files folder; `fullRoot`: an installed Full patch (Riivolution root); `fuma`: the packages and expected layers.</summary>
    public static void Run(string jp, string fullRoot, string fuma, string work, string? python, string repo, string gameRoot)
    {
        Directory.CreateDirectory(work);
        ModLayer.Files disc = path =>
        {
            var f = Path.Combine(jp, path.Replace('/', '\\'));
            return File.Exists(f) ? File.ReadAllBytes(f) : null;
        };
        var full = ModLayer.RiivolutionFiles(fullRoot);
        var fullFiles = Path.Combine(fullRoot, "S3HJ08");

        // 1. The Fuma packages against tools/sb3umod's expected layers (the Android CrossCheck).
        foreach (var version in new[] { "1.0", "1.1" })
        {
            var pkg = Path.Combine(fuma, "fuma-sayap-k2-" + version + ".sb3umod");
            var mod = Mod(pkg);
            foreach (var @base in new[] { "jp", "full" })
            {
                var expected = Path.Combine(fuma, (version == "1.0" ? "expected" : "expected-1.1"), @base);
                var tag = @base == "jp" ? "jp" : "full@1.4.0";
                var layers = Path.Combine(work, "cross_" + version + "_" + @base);
                ModLayer.TryDelete(layers);
                var sw = Stopwatch.StartNew();
                var r = ModLayer.Build(layers, disc, @base == "jp" ? null : full, new[] { mod }, tag, "1.0.9", null, null, CancellationToken.None)!;
                var label = "fuma " + version + "/" + @base;
                Console.WriteLine($"{label}: key {r.Key}, {r.Files.Count} files, {sw.ElapsedMilliseconds} ms");
                // These layers were made before the key said "merge-2" (the packer): their key is the older one of the same mod.
                CompareWithReference(label, r, ModLayer.Ready(layers, r.Key)!, expected, Path.Combine(expected, "manifest.json"),
                    olderKey: Sha1Hex("sb3umod-merge-1" + tag + mod.Id + "@" + mod.Version + ":" + mod.Sha256));
            }
        }

        // 2. The Android harness's cases on the real files.
        var fuma11 = Path.Combine(fuma, "fuma-sayap-k2-1.1.sb3umod");
        var m = Mod(fuma11);
        var cases = Path.Combine(work, "packages");
        Directory.CreateDirectory(cases);

        // A wrong src_sha1: the whole mod is refused, nothing half-applied.
        var bad = Path.Combine(cases, "bad.sb3umod");
        Rewrite(fuma11, bad, json => System.Text.RegularExpressions.Regex.Replace(json, "\"src_sha1\": \"[0-9a-f]{3}", "\"src_sha1\": \"000", default, TimeSpan.FromSeconds(5)));
        {
            var mb = Mod(bad);
            var layers = Path.Combine(work, "layers_bad");
            ModLayer.TryDelete(layers);
            var r = ModLayer.Build(layers, disc, null, new[] { mb }, "jp", "1.0.9", null, null, CancellationToken.None)!;
            Check(r.Refused.ContainsKey(mb.Id) && r.Files.Count == 0 && r.Refused[mb.Id].Contains("isn't the original disc's"),
                "bad src_sha1: refused whole, no files (" + r.Refused.GetValueOrDefault(mb.Id) + ")");
            Check(!Directory.Exists(Path.Combine(ModLayer.Ready(layers, r.Key)!, "sb3umods")), "bad src_sha1: no sb3umods folder");
        }

        // test-b over fuma: replace (wins a member), add (after), remove, a whole-file replace, a texture.
        var plPath = "nativeWii/rom/player/pl008/pl008.arc";
        var plOrig = Member(Path.Combine(jp, plPath), "motion\\pl008\\pl008_pl:76820d81");
        var newPl = new byte[plOrig.Length + 16];
        plOrig.CopyTo(newPl, 0);
        var added = Encoding.ASCII.GetBytes("added member");
        var idPath = "nativeWii/rom/player/pl008/pl008_id.arc";
        var idOrig = Member(Path.Combine(jp, idPath), "misc\\tenka_sub_scene\\sub_scene:4323d83a");
        var smallPath = "nativeWii/rom/player/pl008/pl008_ab.arc";
        var smallOrig = File.ReadAllBytes(Path.Combine(jp, smallPath));
        var smallNew = Encoding.ASCII.GetBytes("whole new file");
        var testB = Path.Combine(cases, "test-b.sb3umod");
        WriteZip(testB, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-b", "\"files\":[" +
                "{\"path\":\"" + plPath + "\",\"kind\":\"arc\",\"orig_size\":" + new FileInfo(Path.Combine(jp, plPath)).Length + ",\"members\":[" +
                Op("motion\\pl008\\pl008_pl", "76820d81", "replace", plOrig, newPl, "payload/0001.bin") + "," +
                Op("test\\added", "12345678", "add", null, added, "payload/0002.bin", "motion\\pl008\\pl008_pl:76820d81") + "]}," +
                "{\"path\":\"" + idPath + "\",\"kind\":\"arc\",\"orig_size\":" + new FileInfo(Path.Combine(jp, idPath)).Length + ",\"members\":[" +
                Op("misc\\tenka_sub_scene\\sub_scene", "4323d83a", "remove", idOrig, null, null) + "]}," +
                "{\"path\":\"" + smallPath + "\",\"kind\":\"file\",\"orig_size\":" + smallOrig.Length + ",\"op\":\"replace\",\"src_size\":" + smallOrig.Length + ",\"src_sha1\":\"" + Sha1Hex(smallOrig) +
                "\",\"dst_size\":" + smallNew.Length + ",\"dst_sha1\":\"" + Sha1Hex(smallNew) + "\",\"payload\":\"payload/0003.bin\"}]", "\"version\":\"2.10\"")),
            ["payload/0001.bin"] = newPl,
            ["payload/0002.bin"] = added,
            ["payload/0003.bin"] = smallNew,
            ["textures/tex1_8x8_0123456789abcdef_14.png"] = Png(),
        });
        {
            var mb = Mod(testB);
            var layers = Path.Combine(work, "layers_ab");
            ModLayer.TryDelete(layers);
            var r = ModLayer.Build(layers, disc, full, new[] { m, mb }, "full@1.4.0", "1.0.9", null, null, CancellationToken.None)!;
            Console.WriteLine($"a+b: kept {string.Join(",", r.Kept)}, overridden {string.Join(";", r.OverriddenBy.Select(e => e.Key + "<" + string.Join(",", e.Value)))}, files {r.Files.Count}");
            Check(r.Kept.SequenceEqual(new[] { m.Id, mb.Id }), "a+b: both kept");
            Check(r.OverriddenBy.GetValueOrDefault(m.Id)?.Contains(mb.Id) == true, "a+b: fuma partly overridden by test-b");
            var fromManifests = ModLayer.Overrides(new[] { m, mb });
            Check(fromManifests.Count == r.OverriddenBy.Count && fromManifests.All(e => r.OverriddenBy[e.Key].SequenceEqual(e.Value)), "a+b: Overrides() from the manifests agrees");
            Check(r.Files.Count == 8, "a+b: 8 files (fuma's 7 and pl008_ab.arc)");
            var layer = ModLayer.Ready(layers, r.Key)!;
            var pl = ArcFile.Parse(File.ReadAllBytes(Path.Combine(layer, "sb3umods", "rom", "player", "pl008", "pl008.arc")));
            var at = pl.IndexOf("motion\\pl008\\pl008_pl:76820d81");
            Check(at >= 0 && pl.Members[at].Content().AsSpan().SequenceEqual(newPl), "a+b: test-b's replace wins");
            Check(at >= 0 && pl.Members[at + 1].Key == "test\\added:12345678" && pl.Members[at + 1].Content().AsSpan().SequenceEqual(added), "a+b: add after its member");
            Check(pl.Find("id\\texture\\jpn\\cp_name_army\\cp_name_army_008_a_ID_HQ:619cf7e7") != null, "a+b: the translation's cp_name member kept");
            var id = ArcFile.Parse(File.ReadAllBytes(Path.Combine(layer, "sb3umods", "rom", "player", "pl008", "pl008_id.arc")));
            Check(id.Find("misc\\tenka_sub_scene\\sub_scene:4323d83a") == null && id.Find("motion\\pl008\\pl008_id:76820d81") != null, "a+b: remove, fuma's member in pl008_id kept");
            Check(File.ReadAllBytes(Path.Combine(layer, "sb3umods", "rom", "player", "pl008", "pl008_ab.arc")).AsSpan().SequenceEqual(smallNew), "a+b: whole-file replace");
            Check(ModLayer.Key("full@1.4.0", new[] { m, mb }) == r.Key && ModLayer.Key("full@1.4.0", new[] { mb, m }) != r.Key, "a+b: the key depends on the order");
            Check(Directory.GetFileSystemEntries(layers).Length == 1, "a+b: only the current layer is kept");
            using var p = ModPackage.Open(testB);
            var tex = Path.Combine(work, "tex_b");
            ModLayer.TryDelete(tex);
            Check(p.HasTextures() && p.ExtractTextures(tex) == 1 && File.Exists(Path.Combine(tex, "tex1_8x8_0123456789abcdef_14.png")), "b: texture pack unpacked");
            var info = ModLayer.ReadInfo(layer);
            Check(info != null && info.Kept.SequenceEqual(r.Kept) && info.Files.SequenceEqual(r.Files) && info.OverriddenBy.Count == r.OverriddenBy.Count,
                "a+b: layer.json reads back");
            Check(File.ReadAllText(Path.Combine(layer, "riivolution", ModLayer.XmlName)) == ModLayer.Xml(false), "a+b: the layer's Riivolution XML (create=\"false\")");
        }

        // Rules before merging: requires, conflicts (the higher one stays), app_min, bases.
        var testC = Path.Combine(cases, "test-c.sb3umod");
        WriteZip(testC, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-c", "\"files\":[],\"requires\":[\"fuma-sayap-k2\"],\"conflicts\":[\"test-b\"]")),
            ["textures/tex1_16x16_00000000000000c0_14.png"] = Png(),
        });
        var testD = Path.Combine(cases, "test-d.sb3umod");
        WriteZip(testD, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-d", "\"files\":[],\"app_min\":\"1.0.9\",\"bases\":{\"any\":false,\"tested\":[\"jp\"]}")),
            ["textures/tex1_16x16_00000000000000d0_14.png"] = Png(),
        });
        {
            var mb = Mod(testB);
            var mc = Mod(testC);
            var md = Mod(testD);
            static string Ids(List<KeyValuePair<string, string>> r) => string.Join(",", r.Select(e => e.Key));
            Check(ModLayer.Precheck(new[] { m, mc }, "1.0.8.1", "jp").Count == 0, "rules: c over fuma is fine");
            Check(Ids(ModLayer.Precheck(new[] { mc, m }, "1.0.8.1", "jp")) == "test-c", "rules: c needs fuma below it");
            Check(ModLayer.Precheck(new[] { mc }, "1.0.8.1", "jp").Single().Value.Contains("turned on"), "rules: c needs fuma on");
            Check(Ids(ModLayer.Precheck(new[] { m, mb, mc }, "1.0.8.1", "jp")) == "test-b", "rules: a conflict keeps the higher one");
            Check(ModLayer.Precheck(new[] { md }, "1.0.8.1", "jp").Single().Value.Contains("1.0.9"), "rules: app_min");
            Check(ModLayer.Precheck(new[] { md }, "1.0.9", "full@1.4.0").Single().Value.Contains("Made only for"), "rules: bases");
            Check(ModLayer.Precheck(new[] { md }, "1.0.9", "jp").Count == 0, "rules: app and base fine");
            var c2 = Path.Combine(cases, "test-c2.sb3umod");
            WriteZip(c2, new() { ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-c", "\"files\":[],\"requires\":[\"fuma-sayap-k2\"]")) });
            var r = ModLayer.Build(Path.Combine(work, "layers_req"), disc, null, new[] { Mod(bad), Mod(c2) }, "jp", "1.0.9", null, null, CancellationToken.None)!;
            Check(r.Refused.ContainsKey("fuma-sayap-k2") && r.Refused.ContainsKey("test-c"), "rules: requires weighed again after a refusal while merging");
        }

        // A member the translation changed too: the mod wins, and the warning counts it (Full only).
        var defPath = "nativeWii/rom/player/pl008/pl008_def.arc";
        var cpKey = "id\\texture\\jpn\\cp_name_pl\\cp_name_pl_008_ID_HQ:241f5deb";
        var cpOrig = Member(Path.Combine(jp, defPath), cpKey);
        var cpMine = (byte[])cpOrig.Clone();
        cpMine[100] ^= 0x55;
        var testE = Path.Combine(cases, "test-e.sb3umod");
        WriteZip(testE, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-e", "\"files\":[{\"path\":\"" + defPath + "\",\"kind\":\"arc\",\"orig_size\":" +
                new FileInfo(Path.Combine(jp, defPath)).Length + ",\"members\":[" + Op("id\\texture\\jpn\\cp_name_pl\\cp_name_pl_008_ID_HQ", "241f5deb", "replace", cpOrig, cpMine, "payload/1.bin") + "]}]")),
            ["payload/1.bin"] = cpMine,
        });
        {
            var me = Mod(testE);
            var layers = Path.Combine(work, "layers_e");
            var r = ModLayer.Build(layers, disc, full, new[] { me }, "full@1.4.0", "1.0.9", null, null, CancellationToken.None)!;
            Check(r.SharedWithPatch.GetValueOrDefault("test-e") == 1, "shared: counted on Full");
            Check(Member(Path.Combine(ModLayer.Ready(layers, r.Key)!, "sb3umods", "rom", "player", "pl008", "pl008_def.arc"), cpKey).AsSpan().SequenceEqual(cpMine), "shared: the mod wins");
            r = ModLayer.Build(layers, disc, null, new[] { me }, "jp", "1.0.9", null, null, CancellationToken.None)!;
            Check(r.SharedWithPatch.Count == 0, "shared: none on JP");
        }

        // A cancelled build leaves nothing behind.
        {
            var layers = Path.Combine(work, "layers_cancel");
            ModLayer.TryDelete(layers);
            using var cancel = new CancellationTokenSource();
            var r = ModLayer.Build(layers, disc, null, new[] { m }, "jp", "1.0.9", null, (done, _, _) => { if (done >= 2) cancel.Cancel(); }, cancel.Token);
            Check(r == null && Directory.GetFileSystemEntries(layers).Length == 0, "cancel: no layer, no temporary folder");
        }

        // 3. Each scenario applied by tools/sb3umod too: the same key, mods, refusals, files, and every member.
        var testO = Path.Combine(cases, "test-copy.sb3umod");
        var copyKey = "motion\\pl008\\pl008:76820d81";
        var copyOrig = Member(Path.Combine(jp, defPath), copyKey);
        var copyNew = (byte[])copyOrig.Clone();
        copyNew[64] ^= 0x33;
        var m039 = "nativeWii/rom/enemy/m039.arc";
        WriteZip(testO, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-copy", "\"files\":[" +
                "{\"path\":\"" + m039 + "\",\"kind\":\"arc\",\"orig_size\":" + new FileInfo(Path.Combine(jp, m039)).Length + ",\"members\":[" + Op(copyKey.Split(':')[0], "76820d81", "replace", copyOrig, copyNew, "payload/1.bin") + "]}," +
                "{\"path\":\"" + defPath + "\",\"kind\":\"arc\",\"orig_size\":" + new FileInfo(Path.Combine(jp, defPath)).Length + ",\"members\":[" + Op(copyKey.Split(':')[0], "76820d81", "replace", copyOrig, copyNew, "payload/1.bin") + "]}]")),
            ["payload/1.bin"] = copyNew,
        });
        var testT = Path.Combine(cases, "test-tex.sb3umod");
        WriteZip(testT, new()
        {
            ["mod.json"] = Encoding.UTF8.GetBytes(Manifest("test-tex", "\"files\":[],\"textures_base\":[\"jp\"]")),
            ["textures/tex1_32x32_00000000000000e0_14.png"] = Png(),
            ["textures/sub/tex1_32x32_00000000000000e1_14.png"] = Png(),
        });
        var testW = Path.Combine(cases, "test-wrongbase.sb3umod");
        Rewrite(testO, testW, json => json.Replace("\"id\":\"test-copy\"", "\"id\":\"test-wrongbase\"")
            .Replace("\"files\":[", "\"bases\":{\"any\":false,\"tested\":[\"jp\"]},\"files\":["));
        var scenarios = new (string Name, string Base, string[] Packages)[]
        {
            ("fuma-jp", "jp", new[] { fuma11 }),
            ("fuma-full", "full", new[] { fuma11 }),
            ("order-fuma-b", "full", new[] { fuma11, testB }),
            ("order-b-fuma", "full", new[] { testB, fuma11 }),
            ("conflict", "jp", new[] { fuma11, testB, testC }),
            ("copies-over-fuma", "jp", new[] { fuma11, testO }),
            ("copies-under-fuma", "full", new[] { testO, fuma11 }),
            ("texture-only", "jp", new[] { testT }),
            ("wrong-base", "full", new[] { testW, testE }),
            ("right-base", "jp", new[] { testW }),
            ("bad-src", "jp", new[] { bad, testB }),
            ("shared-full", "full", new[] { testE, testB }),
        };
        if (python == null)
        {
            Console.WriteLine("(no --python: the tools/sb3umod comparison is skipped)");
        }
        else
        {
            foreach (var (name, @base, packages) in scenarios)
            {
                var mods = packages.Select(Mod).ToList();
                var tag = @base == "jp" ? "jp" : "full@1.4.0";
                var layers = Path.Combine(work, "py_" + name + "_cs");
                ModLayer.TryDelete(layers);
                var r = ModLayer.Build(layers, disc, @base == "jp" ? null : full, mods, tag, null, null, null, CancellationToken.None)!;
                var pyOut = Path.Combine(work, "py_" + name + "_py");
                ModLayer.TryDelete(pyOut);
                var manifest = Path.Combine(work, "py_" + name + ".json");
                var args = new List<string> { "-I", Path.Combine(repo, "tools", "sb3umod", "sb3umod.py"), "apply", "--orig", jp, "--out", pyOut, "--layout", "riivolution", "--manifest", manifest };
                if (@base != "jp") args.AddRange(new[] { "--base", fullFiles, "--base-label", tag });
                args.AddRange(packages);
                var sw = Stopwatch.StartNew();
                var (code, output) = RunProcess(python, args);
                Console.WriteLine($"{name}: python apply exit {code} in {sw.ElapsedMilliseconds} ms; C# kept [{string.Join(",", r.Kept)}] refused [{string.Join(",", r.RefusedOrder)}]");
                if (!File.Exists(manifest))
                {
                    Check(false, name + ": tools/sb3umod wrote no manifest\n" + output);
                    continue;
                }
                // With a mod refused, tools/sb3umod keys only the applied ones; the app (Android ModLayer, and this
                // launcher) keys every ticked one, so the key is known before the build (its cache check).
                var appliedKey = ModLayer.Key(tag, mods.Where(x => r.Kept.Contains(x.Id)));
                Check(r.Key == ModLayer.Key(tag, mods), "py " + name + ": the app's key covers every ticked mod");
                CompareWithReference("py " + name, r, ModLayer.Ready(layers, r.Key)!, pyOut, manifest, appliedKey);
            }
        }

        // 4. The launcher's own flow: install, list, tick, order, Play's layer, Config.toml and the environment.
        StoreFlow(work, gameRoot, fuma11, testB, testT, testC);
    }

    /// <summary>The layer `r` (at `layer`) against a tools/sb3umod layer (`refDir`, its member manifest `manifestFile`).</summary>
    private static void CompareWithReference(string label, ModLayer.Result r, string layer, string refDir, string manifestFile, string? appliedKey = null, string? olderKey = null)
    {
        using var document = JsonDocument.Parse(File.ReadAllText(manifestFile));
        var exp = document.RootElement;
        var refusedAny = exp.GetProperty("refused").GetArrayLength() > 0;
        if (!refusedAny || appliedKey == null) Check((olderKey ?? r.Key) == exp.GetProperty("key").GetString(), label + ": layer key equals the reference's " + r.Key);
        else Check(appliedKey == exp.GetProperty("key").GetString(), label + ": the reference's key (applied mods only) " + appliedKey);
        var applied = exp.GetProperty("mods").EnumerateArray().Select(x => x.GetProperty("id").GetString()!).ToList();
        Check(r.Kept.SequenceEqual(applied), label + ": the same mods applied [" + string.Join(",", applied) + "]");
        var refused = exp.GetProperty("refused").EnumerateArray().Select(x => x.GetProperty("id").GetString()!).OrderBy(x => x, StringComparer.Ordinal).ToList();
        Check(r.Refused.Keys.OrderBy(x => x, StringComparer.Ordinal).SequenceEqual(refused), label + ": the same mods refused [" + string.Join(",", refused) + "]");
        Check(r.Create == (exp.TryGetProperty("create", out var c) && c.ValueKind == JsonValueKind.True), label + ": create flag");
        var files = exp.GetProperty("files");
        var names = files.EnumerateObject().Select(f => f.Name).OrderBy(x => x, StringComparer.Ordinal).ToList();
        Check(r.Files.OrderBy(x => x, StringComparer.Ordinal).SequenceEqual(names), label + ": the same files (" + names.Count + ")");
        var members = 0;
        var bad = 0;
        foreach (var f in files.EnumerateObject())
        {
            var mine = Path.Combine(layer, "sb3umods", ModLayer.Display(f.Name).Replace('/', '\\'));
            var theirs = Path.Combine(refDir, "sb3umods", ModLayer.Display(f.Name).Replace('/', '\\'));
            if (!File.Exists(mine))
            {
                Check(false, label + ": missing " + mine);
                continue;
            }
            var mineBytes = File.ReadAllBytes(mine);
            if (!f.Value.TryGetProperty("members", out var list))
            {
                // a whole file: the same bytes
                Check(Sha1Hex(mineBytes) == f.Value.GetProperty("sha1").GetString() && (!File.Exists(theirs) || File.ReadAllBytes(theirs).AsSpan().SequenceEqual(mineBytes)),
                    label + ": whole file " + f.Name);
                continue;
            }
            var a = ArcFile.Parse(mineBytes);
            var b = File.Exists(theirs) ? ArcFile.Parse(File.ReadAllBytes(theirs)) : null;
            Check(a.Version == f.Value.GetProperty("arc_version").GetInt32(), label + ": ARC version " + f.Name);
            var expected = list.EnumerateArray().ToList();
            Check(a.Members.Count == expected.Count && (b == null || b.Members.Count == expected.Count), label + ": member count " + f.Name + " " + expected.Count);
            for (var i = 0; i < Math.Min(a.Members.Count, expected.Count); ++i)
            {
                var x = expected[i];
                var am = a.Members[i];
                var content = am.Content();
                ++members;
                var same = am.Name == x.GetProperty("member").GetString() && am.Type.ToString("x8") == x.GetProperty("type").GetString()
                           && am.Flags == x.GetProperty("flags").GetInt32() && content.Length == x.GetProperty("size").GetInt64()
                           && Sha1Hex(content) == x.GetProperty("sha1").GetString()
                           && (b == null || content.AsSpan().SequenceEqual(b.Members[i].Content()));
                if (!same)
                {
                    ++bad;
                    Check(false, label + ": member " + i + " " + am.Key + " in " + f.Name);
                }
            }
        }
        Check(bad == 0, label + ": " + members + " members identical to the reference (name, type, flags, size, sha1, bytes)");
    }

    // --- the launcher's flow ----------------------------------------------------------------------------

    private static void StoreFlow(string work, string gameRoot, string fuma11, string testB, string testT, string testC)
    {
        var dir = Path.Combine(work, "store");
        ModLayer.TryDelete(dir);
        var layout = RuntimeLayout.Find(dir, null, Path.Combine(dir, "data"));
        var settings = LauncherSettings.Load(layout.SettingsPath);
        var setup = new GameSetup(layout, settings);
        setup.ChooseGame(gameRoot);
        var store = setup.Mods;
        layout.PrepareConfig();
        var config = ConfigToml.Load(layout.ConfigPath);
        config.Set("paths", "overlay_roots", ConfigToml.QuoteList(new[] { @"D:\MyMod" }));
        config.Save();

        Check(store.Load().Count == 0 && !store.NeedsBuild(), "store: nothing installed, nothing to build");
        var fuma = store.Install(fuma11);
        store.AddOnTop(fuma.Id);
        Check(File.Exists(Path.Combine(store.Home, ModStore.ReadmeName)) && File.Exists(fuma.PackageFile) && File.Exists(Path.Combine(fuma.Dir, ModStore.ManifestName))
              && fuma.Sha256 == PatchCatalog.Sha256(fuma11), "store: installed (package, mod.json, README.txt, sha256 of the copy)");
        Check(store.Load().Single().On && store.NeedsBuild(), "store: on top, ticked; a layer is needed");
        var sw = Stopwatch.StartNew();
        var r = store.Build(null, CancellationToken.None)!;
        Console.WriteLine($"store: layer built in {sw.ElapsedMilliseconds} ms from {gameRoot}");
        Check(r.Kept.SequenceEqual(new[] { "fuma-sayap-k2" }) && r.Files.Count == 7 && !store.NeedsBuild(), "store: built (7 files); not needed again");
        sw.Restart();
        var again = store.Build(null, CancellationToken.None)!;
        Check(again.Key == r.Key && sw.ElapsedMilliseconds < 2000, $"store: Play again reuses the layer ({sw.ElapsedMilliseconds} ms)");
        var env = setup.WriteLaunchConfig();
        var roots = ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots");
        var plan = store.MakePlan();
        var layer = store.ReadyLayer(plan)!;
        Check(roots.Count == 2 && roots[0] == Path.GetFullPath(layer) && roots[1] == @"D:\MyMod", "store: overlay_roots = [layer, the player's root]: " + string.Join("|", roots));
        Check(env["BASARA_STATE_PATCH"] == "none+m:" + r.Key[..8], "store: save states tagged with the mods (" + env["BASARA_STATE_PATCH"] + ")");
        Check(!env.ContainsKey("BASARA_TEXTURE_PACKS"), "store: no texture packs (fuma has none)");

        // a patch in use: [layer, patch, the player's]; the base changes the key
        var patchRoot = setup.Patches.Root("full");
        Directory.CreateDirectory(Path.Combine(patchRoot, "riivolution"));
        File.WriteAllText(Path.Combine(patchRoot, "riivolution", "S3HJ08.xml"), "<wiidisc version=\"1\"><section name=\"Test full\"/></wiidisc>");
        File.WriteAllText(Path.Combine(patchRoot, "patch.json"), PatchStore.MarkerJson(new PatchInfo { Id = "full", Name = "Test full", Version = "1.4.0" }, false));
        Directory.CreateDirectory(Path.Combine(patchRoot, "Textures"));
        File.WriteAllBytes(Path.Combine(patchRoot, "Textures", "tex1_4x4_0000000000000000_14.png"), Png());
        setup.UsePatch("full");
        Check(store.NeedsBuild() && store.MakePlan().BaseTag == "full@1.4.0", "store: another patch needs another layer");
        env = setup.WriteLaunchConfig();
        roots = ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots");
        Check(roots.Count == 2 && roots[0] == Path.GetFullPath(patchRoot) && env["BASARA_STATE_PATCH"] == "full 1.4.0",
            "store: no layer yet: the patch alone, untagged (a failed or skipped build plays like this)");
        store.Build(null, CancellationToken.None);
        env = setup.WriteLaunchConfig();
        roots = ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots");
        Check(roots.Count == 3 && roots[0] == Path.GetFullPath(store.ReadyLayer(store.MakePlan())!) && roots[1] == Path.GetFullPath(patchRoot) && roots[2] == @"D:\MyMod",
            "store: overlay_roots = [layer, patch, the player's root]");
        Check(env["BASARA_TEXTURE_PACKS"] == setup.Patches.Textures("full") + "\n", "store: the patch's textures (fuma brings none)");

        // a texture-only mod and test-b: order, ticks, texture packs first
        var tex = store.Install(testT);
        store.AddOnTop(tex.Id);
        var b = store.Install(testB);
        store.AddOnTop(b.Id);
        var entries = store.Load();
        Check(entries.Select(e => e.Mod.Id).SequenceEqual(new[] { "test-b", "test-tex", "fuma-sayap-k2" }), "store: new mods on top");
        store.Build(null, CancellationToken.None);
        env = setup.WriteLaunchConfig();
        var cfg = ConfigToml.Load(layout.ConfigPath);
        var packs = env["BASARA_TEXTURE_PACKS"].Split('\n', StringSplitOptions.RemoveEmptyEntries);
        Check(packs.Length == 3 && packs[0] == b.Textures() && packs[1] == tex.Textures() && packs[2] == setup.Patches.Textures("full"),
            "store: texture packs = test-b's, test-tex's (top mod first), then the patch's");
        Check(cfg.GetBool("video", "texture_replacements") == true, "store: texture replacement on for them");
        // the player turns their own folder on: it comes after the mods, before the patch
        setup.Textures.SetPlayerTextures(true);
        env = setup.WriteLaunchConfig();
        packs = env["BASARA_TEXTURE_PACKS"].Split('\n', StringSplitOptions.RemoveEmptyEntries);
        Check(packs.Length == 4 && packs[2] == layout.TextureDir && packs[3] == setup.Patches.Textures("full"),
            "store: the player's texture folder after the mods' packs, before the patch's");
        setup.Textures.SetPlayerTextures(false);

        // order and ticks change the key; a mod turned off leaves the layer and the texture packs
        var key1 = store.MakePlan().Key;
        entries = store.Load();
        (entries[0], entries[2]) = (entries[2], entries[0]);
        store.Save(entries);
        var key2 = store.MakePlan().Key;
        Check(key1 != key2 && store.NeedsBuild(), "store: another order, another key");
        entries = store.Load();
        foreach (var e in entries) e.On = e.Mod.Id == "test-tex";
        store.Save(entries);
        var texOnly = store.Build(null, CancellationToken.None)!;
        env = setup.WriteLaunchConfig();
        roots = ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots");
        Check(texOnly.Files.Count == 0 && roots[0] == Path.GetFullPath(patchRoot), "store: a texture-only mod adds no overlay root");
        Check(env["BASARA_TEXTURE_PACKS"].StartsWith(tex.Textures() + "\n", StringComparison.Ordinal) && env["BASARA_STATE_PATCH"].Contains("+m:"),
            "store: its textures still play, the state tagged");

        // warnings: a refusal shows on its row; the base warning from textures_base
        var c = store.Install(testC);
        store.AddOnTop(c.Id);
        entries = store.Load();
        foreach (var e in entries) e.On = e.Mod.Id is "test-c" or "test-b" or "fuma-sayap-k2";
        store.Save(entries);
        plan = store.MakePlan();
        setup.Textures.LoadBase();
        var warnings = store.Warnings(plan, setup.Textures);
        Check(warnings["test-b"].Any(w => w.StartsWith("Off: Can't be on together with", StringComparison.Ordinal)), "store: test-b's row says why it is off: " + string.Join(" | ", warnings["test-b"]));
        entries = store.Load();
        foreach (var e in entries) e.On = e.Mod.Id == "test-tex";
        store.Save(entries);
        warnings = store.Warnings(store.MakePlan(), setup.Textures);
        Check(warnings["test-tex"].Any(w => w.Contains("made for the Japanese game; the game plays full@1.4.0")),
            "store: test-tex (textures_base jp) on full warns: " + string.Join(" | ", warnings["test-tex"]));
        setup.UsePatch("");
        setup.Textures.LoadBase();
        warnings = store.Warnings(store.MakePlan(), setup.Textures);
        Check(warnings["test-tex"].Count == 0, "store: test-tex on the Japanese game: no warning");

        // remove; a damaged layer dropped
        store.Remove("test-b");
        Check(store.Find("test-b") == null && !Directory.Exists(Path.Combine(store.Home, "test-b")) && store.Load().All(e => e.Mod.Id != "test-b"), "store: removed");
        store.DropLayers();
        Check(!store.LayerDirs.Any(Directory.Exists) && store.NeedsBuild(), "store: layers dropped, made again at the next Play");
        // a package that can't be used is refused at install, in the player's words
        var broken = Path.Combine(work, "packages", "broken.sb3umod");
        WriteZip(broken, new() { ["mod.json"] = Encoding.UTF8.GetBytes("{\"format\":\"sb3umod\",\"format_version\":99,\"game\":\"S3HJ08\",\"id\":\"x\"}") });
        Check(Throws(() => store.Install(broken)).Contains("newer SB3Utage"), "store: a newer format refused at install");
        File.WriteAllText(Path.Combine(work, "packages", "notzip.sb3umod"), "not a zip");
        Check(Throws(() => store.Install(Path.Combine(work, "packages", "notzip.sb3umod"))).Contains("Not a mod package"), "store: not a zip refused");
        Check(store.InstalledAll().Count == 3 && !Directory.EnumerateDirectories(store.Home, ".*installing").Any(), "store: nothing half-installed left");
    }

    // --- helpers ----------------------------------------------------------------------------------------

    private static ModLayer.Mod Mod(string package)
    {
        using var p = ModPackage.Open(package);
        return new ModLayer.Mod(p.Info.Id, p.Info.Version, PatchCatalog.Sha256(package), package, p.Info);
    }

    private static byte[] Member(string file, string key) => ArcFile.Parse(File.ReadAllBytes(file)).Find(key)!.Content();

    private static string Sha1Hex(byte[] b) => ModLayer.Sha1(b);
    private static string Sha1Hex(string s) => ModLayer.Sha1(Encoding.UTF8.GetBytes(s));

    private static string Manifest(string id, string rest, string version = "\"version\":\"1\"") =>
        "{\"format\":\"sb3umod\",\"format_version\":1,\"game\":\"S3HJ08\",\"id\":\"" + id + "\",\"name\":\"Test " + id + "\"," + version +
        ",\"author\":\"check\"," + rest + "}";

    private static string Op(string member, string type, string op, byte[]? src, byte[]? dst, string? payload, string? after = null)
    {
        var s = new StringBuilder("{\"member\":" + JsonSerializer.Serialize(member) + ",\"type\":\"" + type + "\",\"flags\":2,\"op\":\"" + op + "\"");
        if (src != null) s.Append(",\"src_size\":").Append(src.Length).Append(",\"src_sha1\":\"").Append(Sha1Hex(src)).Append('"');
        if (dst != null) s.Append(",\"dst_size\":").Append(dst.Length).Append(",\"dst_sha1\":\"").Append(Sha1Hex(dst)).Append('"');
        if (payload != null) s.Append(",\"payload\":\"").Append(payload).Append('"');
        if (after != null) s.Append(",\"after\":").Append(JsonSerializer.Serialize(after));
        return s.Append('}').ToString();
    }

    private static string ParseError(string json)
    {
        try
        {
            ModPackage.Parse(json);
            return "(nothing thrown)";
        }
        catch (IOException e)
        {
            return e.Message;
        }
    }

    private static string Throws(Action action)
    {
        try
        {
            action();
            return "(nothing thrown)";
        }
        catch (Exception e) when (e is IOException or InvalidDataException)
        {
            return e.Message;
        }
    }

    /// <summary>
    /// A character with a new id (docs/sb3umod-spec.md "A new id"), on made-up packages: the cases of tools/sb3umod
    /// test_former_ids and of the app's harness.
    /// </summary>
    public static void FormerIds(string work)
    {
        const uint tex = 0x241f5deb;
        const string cg = "roster\\t\\cg";
        static string Quote(string s) => System.Text.Json.JsonSerializer.Serialize(s);
        string Package(string name, string id, string more, string path, string op, byte[] data, int format)
        {
            var sha = ModLayer.Hex(SHA1.HashData(data));
            var how = $"\"op\": \"add\", \"payload\": \"payload/1.bin\", \"dst_size\": {data.Length}, \"dst_sha1\": \"{sha}\"";
            var file = op == "file" ? $"\"kind\": \"file\", {how}" : $"\"kind\": \"arc\", \"members\": [{{\"member\": {Quote(cg)}, \"type\": \"241f5deb\", \"flags\": 2, {how}}}]";
            var json = $"{{\"format\": \"sb3umod\", \"format_version\": {format}, \"game\": \"S3HJ08\", \"id\": \"{id}\", \"name\": \"{id}\", \"version\": \"1\", \"author\": \"x\", {more} \"files\": [{{\"path\": \"{path}\", {file}}}]}}";
            var to = Path.Combine(work, name + ".sb3umod");
            WriteZip(to, new Dictionary<string, byte[]> { ["mod.json"] = Encoding.UTF8.GetBytes(json), ["payload/1.bin"] = data });
            return to;
        }
        const string who = "\"characters\": [{\"id\": \"azai\", \"base\": 16, \"names\": {\"en\": \"Azai\"}, \"own_names\": true}],";
        static string At(string mod) => $"nativeWii/roster/{mod}/azai/portrait.arc";
        var art = MakeArc(7, (cg, tex, 2, Encoding.ASCII.GetBytes("old cg"), true));
        string Character(string id, string former = "", string more = "", int? format = null, string name = "") =>
            Package(name + id, id, (more.Length > 0 ? more : who) + (former.Length > 0 ? $" \"former_ids\": {former}," : ""), At(id), "file", art, format ?? (former.Length > 0 ? 3 : 2));
        string Skin(string id, string owner) => Package(id, id, $"\"requires\": [\"{owner}\"],", At(owner), "arc", Encoding.ASCII.GetBytes(id), 2);
        var n = 0;
        string State(params string[] files)
        {
            var mods = files.Select(f =>
            {
                using var p = ModPackage.Open(f);
                return new ModLayer.Mod(p.Info.Id, p.Info.Version, "0", f, p.Info);
            }).ToList();
            var layers = Path.Combine(work, "layers" + ++n);
            var r = ModLayer.Build(layers, _ => null, null, mods, "jp", null, null, null, CancellationToken.None)!;
            byte[] Read(string path) => File.ReadAllBytes(Path.Combine(layers, r.Key, "sb3umods", path["nativeWii/".Length..]));
            var arcs = r.Files.Where(f => f.EndsWith("portrait.arc")).Select(f => f.Split('/')[2] + "=" + Encoding.ASCII.GetString(ArcFile.Parse(Read(f)).Members[0].Content()));
            var tags = r.Files.Contains("nativeWii/roster/roster.toml")
                ? Encoding.UTF8.GetString(Read("nativeWii/roster/roster.toml")).Split('\n').Where(l => l.StartsWith("name_tag")).Select(l => l.Split('"')[1]) : Array.Empty<string>();
            return $"{string.Join(",", r.Kept)} | {string.Join(",", r.RefusedOrder)} | {string.Join(",", arcs)} | {string.Join(",", tags)}";
        }
        void Is(string want, string what, params string[] files)
        {
            var got = State(files);
            Check(got == want, $"new id: {what}" + (got == want ? "" : $": {got}, not {want}"));
        }
        string old = Character("azai-local"), now = Character("azai", "[\"azai-local\"]"), red = Skin("red", "azai-local"), blue = Skin("blue", "azai-local");
        {
            // why the mods' files are made again, for the log (ModLayer.WhyAnew)
            ModLayer.Mod As(string f, string sha) { using var p = ModPackage.Open(f); return new ModLayer.Mod(p.Info.Id, p.Info.Version, sha, f, p.Info); }
            var layers = Path.Combine(work, "why");
            ModLayer.Mod a1 = As(old, "11111111aa"), a2 = As(old, "22222222bb"), r1 = As(red, "33333333cc");
            var game = new Dictionary<string, string> { ["game"] = "x|1|1", ["signed"] = "rule" };
            string Why(string tag, Dictionary<string, string> from, params ModLayer.Mod[] mods) => ModLayer.WhyAnew(layers, ModLayer.Key(tag, mods), tag, mods, from);
            Check(Why("jp", game, a1, r1) == "there was none", "the mods' files made: there was none");
            ModLayer.Build(layers, _ => null, null, new[] { a1, r1 }, "jp", null, new Dictionary<string, string>(game) { ["mods"] = ModLayer.Names(new[] { a1, r1 }) }, null, CancellationToken.None);
            Check(Why("jp", game, a2, r1) is var up && up == "the mods changed: +azai-local 1 22222222 -azai-local 1 11111111", "another version of a mod: " + up);
            Check(Why("jp", game, r1, a1) == "the mods changed: their order", "the mods in another order");
            Check(Why("full@1.4.0", game, a1, r1) == "the patch changed: jp -> full@1.4.0", "another patch");
            Check(Why("jp", new() { ["game"] = "x|2|1", ["signed"] = "rule" }, a1, r1).StartsWith("the game file changed"), "another game file");
            Check(Why("jp", game, a1, r1) == "nothing changed (?)", "the same again: no reason");
            var marker = Path.Combine(ModLayer.Ready(layers, ModLayer.Key("jp", new[] { a1, r1 }))!, ModLayer.Marker);
            File.WriteAllText(marker, File.ReadAllText(marker).Replace(" \"files\": [", " \"files\": [" + string.Concat(Enumerable.Range(0, 60000).Select(i => $"\"nativeWii/x/{i:000000}.arc\", "))));
            Check(new FileInfo(marker).Length > 1 << 20 && ModLayer.ReadInfo(Path.GetDirectoryName(marker))?.Files.Count > 60000, "a list of files over 1 MiB is read");
        }
        Is("azai-local,red |  | azai-local=red | r9pms", "the old package and its skin", old, red);
        Is("azai,red | azai-local | azai=red | r9pms", "the new one on top: the skin is on it, the names stay", old, red, now);
        Is("azai-local,red | azai | azai-local=red | r9pms", "back to the old one", now, old, red);
        Is("azai,red,blue |  | azai=blue | r9pms", "two skins below it keep their order", red, blue, now);
        Is("azai,blue,red |  | azai=red | r9pms", "and the other way round", blue, red, now);
        Is("azai,blue,red |  | azai=red | r9pms", "one below, one above", blue, now, red);
        Is("azai | plain | azai=old cg | r9pms", "it counts for skins alone",
            now, Package("plain", "plain", "\"requires\": [\"azai-local\"],", "nativeWii/rom/new.bin", "file", new byte[] { 1 }, 1));
        Is("azai-local | later | azai-local=old cg | r9pms", "and only forward", old, Skin("later", "azai"));
        Is("azai-x | azai | azai-x=old cg | r9pms", "two mods that both had the id", now, Character("azai-x", "[\"azai-local\"]"));
        foreach (var (former, more, format) in new[] { ("[]", "", 3), ("[\"azai\"]", "", 3), ("[\"a\", \"a\"]", "", 3), ("\"a\"", "", 3), ("[1]", "", 3),
            ("[\"a\", \"b\", \"c\", \"d\", \"e\"]", "", 3), ("[\"a\"]", who + " \"requires\": [\"a\"],", 3), ("[\"a\"]", "", 2) })
        {
            var bad = Character("azai", former, more, format, "bad-");
            Check(Throws(() => ModPackage.Open(bad).Dispose()).Contains("former_ids"), $"new id: refused, former_ids {former} format {format}");
        }
        var newer = Character("azai", "[\"a\"]", "", ModPackage.FormatVersion + 1, "bad-");
        Check(Throws(() => ModPackage.Open(newer).Dispose()) == "This mod needs a newer SB3Utage.", "a package of a later format is refused whole");

        // The project's own characters: a released launcher takes them from the Mod Library only, a test build from a file too.
        var home = Path.Combine(work, "reserved");
        ModLayer.TryDelete(home);
        Directory.CreateDirectory(home);
        var layout = RuntimeLayout.Find(home, null, Path.Combine(home, "data"));
        var store = new GameSetup(layout, LauncherSettings.Load(layout.SettingsPath)).Mods;
        var (own, taken, other) = (Character("azai", name: "res-"), Character("someone", "[\"hanbei\"]", name: "res-"), Character("someone-else", "[\"azai-x\"]", name: "res-"));
        foreach (var (version, released) in new[] { ("1.0.9", true), ("1.0.9.1", true), ("1.0.9-rc5", false), ("1.0.9-test", false) })
        {
            File.WriteAllText(Path.Combine(layout.InstallDir, "build-fingerprint.json"), $"{{\"Version\": \"{version}\"}}");
            Check(store.AppVersion == version && ModSign.Released(version) == released, $"reserved ids: {version} is {(released ? "a released" : "a test")} version");
            foreach (var (file, id) in new[] { (own, "azai"), (taken, "someone") })
            {
                var said = Throws(() => store.Install(file));
                Check(released ? said == $"{id} only comes from the Mod Library. Install it there." && store.Find(id) == null : store.Find(id) != null, $"reserved ids: {id} from a file in {version}: {said}");
                store.Remove(id);
            }
            Check(store.Install(other).Id == "someone-else", $"reserved ids: another mod installs in {version}");
        }

        // Signed packages ("Signed packages" there), with keys made for this run and never written.
        const string unsigned = "azai has no signature. Install it from the Mod Library.", changed = "azai was changed or damaged after it was signed. Install it again from the Mod Library.",
            stranger = "azai is signed with a key this SB3Utage doesn't know. Update SB3Utage.";
        using ECDsa ours = ECDsa.Create(ECCurve.NamedCurves.nistP256), theirs = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        static byte[] Sign(byte[] zip, ECDsa key)  // as tools/sign/sign.ps1
        {
            var b = (byte[])zip.Clone();
            b[^2] = ModSign.Length;
            var signature = key.SignData(b, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
            return b.Concat(Encoding.ASCII.GetBytes($"SB3UMOD-SIGN 1 {ModSign.Signer(key.ExportSubjectPublicKeyInfo())} {Convert.ToHexString(signature).ToLowerInvariant()}")).ToArray();
        }
        string Put(string name, byte[] bytes)
        {
            var f = Path.Combine(home, name + ModStore.Extension);
            File.WriteAllBytes(f, bytes);
            return f;
        }
        string Said(byte[] bytes, string version)
        {
            var f = Put("said", bytes);
            try
            {
                using var pkg = ModPackage.Open(f);
                ModSign.Check(f, pkg.Info, version);
                return "";
            }
            catch (IOException e)
            {
                return e.Message;
            }
        }
        byte[] plain = File.ReadAllBytes(own), signed = Sign(plain, ours), foreign = Sign(plain, theirs), someone = File.ReadAllBytes(other), half = (byte[])signed.Clone();
        half[half.Length / 2] ^= 1;
        var before = ModSign.Keys;
        try
        {
            ModSign.Keys = Array.Empty<string>();
            Check(Said(plain, "1.0.9") == "" && Said(signed, "1.0.9") == "" && Said(foreign, "1.0.9") == "", "signed: no key in the launcher, nothing is checked");
            ModSign.Keys = new[] { Convert.ToBase64String(ours.ExportSubjectPublicKeyInfo()) };
            foreach (var (version, released) in new[] { ("1.0.9", true), ("1.0.9-rc6", false) })
            {
                Check(Said(plain, version) == (released ? unsigned : ""), $"signed: {version}, a character without a signature: {Said(plain, version)}");
                Check(Said(signed, version) == "", $"signed: {version}, a signed one is taken");
                Check(Said(foreign, version) == stranger, $"signed: {version}, one of another key: {Said(foreign, version)}");
                Check(Said(someone, version) == "" && Said(Sign(someone, theirs), version) == "", $"signed: {version}, any other mod as before");
                var passed = Enumerable.Range(0, signed.Length).Where(i =>
                {
                    var one = (byte[])signed.Clone();
                    one[i] ^= 1;
                    return Said(one, version) == "";
                }).ToList();
                Check(passed.Count == 0, $"signed: {version}, one byte changed at each of {signed.Length} places: {passed.Count} taken {string.Join(' ', passed)}");
            }

            // The whole way in the store: a download that is refused leaves the version before, and a layer that a test build made isn't played.
            var install = typeof(ModStore).GetMethod("Install", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance)!;
            string Library(byte[] bytes) => Throws(() =>
            {
                try { install.Invoke(store, new object[] { Put("download", bytes), true }); }
                catch (System.Reflection.TargetInvocationException e) { throw e.InnerException!; }
            });
            void Version(string version) => File.WriteAllText(Path.Combine(layout.InstallDir, "build-fingerprint.json"), $"{{\"Version\": \"{version}\"}}");
            Version("1.0.9");
            foreach (var m in store.InstalledAll()) store.Remove(m.Id);
            Check(Library(plain) == unsigned && store.Find("azai") == null, "signed: an unsigned download is refused");
            Check(Library(signed) == "(nothing thrown)" && File.ReadAllBytes(store.Find("azai")!.PackageFile).SequenceEqual(signed), "signed: a signed download is installed, byte for byte");
            Check(Library(plain) == unsigned && Library(half) == changed && Library(foreign) == stranger
                  && File.ReadAllBytes(store.Find("azai")!.PackageFile).SequenceEqual(signed) && !Directory.EnumerateDirectories(store.Home, ".*.installing").Any(),
                "signed: refused updates leave the installed one, and nothing half installed");
            // Its card says so before the first Play, when there is no layer yet that left it out.
            store.AddOnTop("azai");
            string Card(string version, byte[] bytes)
            {
                Version(version);
                File.WriteAllBytes(store.Find("azai")!.PackageFile, bytes);
                store.Save(store.Load().Select(e => { e.On = e.Mod.Id == "azai"; return e; }).ToList());
                return string.Join(" | ", store.Warnings(store.MakePlan(), null).GetValueOrDefault("azai") ?? new List<string>());
            }
            Check(Card("1.0.9", plain) == "Off: " + unsigned && Card("1.0.9", half) == "Off: " + changed && Card("1.0.9-rc6", plain) == "" && Card("1.0.9", signed) == "",
                "signed: the card says why before there is a layer: " + Card("1.0.9", plain));
            Card("1.0.9", signed);
            ModLayer.Result Layer(string version, params byte[][] packages)
            {
                var mods = packages.Select((b, i) =>
                {
                    var f = Put("layer" + i, b);
                    using var p = ModPackage.Open(f);
                    return new ModLayer.Mod(p.Info.Id, p.Info.Version, "0", f, p.Info);
                }).ToList();
                return ModLayer.Build(Path.Combine(work, "layers" + ++n), _ => null, null, mods, "jp", version, null, null, CancellationToken.None)!;
            }
            var skin = File.ReadAllBytes(Skin("red", "azai"));
            Check(string.Join(",", Layer("1.0.9", signed, skin).Kept) == "azai,red", "signed: an unsigned skin on the signed character");
            var without = Layer("1.0.9", plain, skin);
            Check(without.Kept.Count == 0 && without.Refused["azai"] == unsigned && without.Refused.ContainsKey("red"), "signed: a layer leaves an unsigned character out, and its skin");
            Check(string.Join(",", Layer("1.0.9-rc6", plain, skin).Kept) == "azai,red", "signed: a test build's layer takes both");
            Check(ModSign.Rule("1.0.9") != ModSign.Rule("1.0.9-rc6") && ModSign.Rule("1.0.9") == ModSign.Rule("1.0.9.1"), "signed: a test build's layer isn't a released one's: " + ModSign.Rule("1.0.9"));
        }
        finally
        {
            ModSign.Keys = before;
        }
    }

    /// <summary>The order mods are merged in (spec "The order that counts") against what the app's ModLayer.canonical said for made-up sets (named by SHA-1 there).</summary>
    public static void Order(string dir)
    {
        int lines = 0, moved = 0, wrong = 0;
        foreach (var set in Directory.GetDirectories(dir).OrderBy(d => d, StringComparer.Ordinal))
        {
            var mods = Directory.GetFiles(set, "*.sb3umod").Select(f =>
            {
                using var p = ModPackage.Open(f);
                return new ModLayer.Mod(p.Info.Id, p.Info.Version, ModLayer.Hex(SHA1.HashData(File.ReadAllBytes(f))), f, p.Info);
            }).ToDictionary(m => m.Id);
            foreach (var line in File.ReadAllLines(Path.Combine(set, "orders.txt")).Where(l => l.Length > 0))
            {
                var c = line.Split(' ');
                var order = ModLayer.Canonical(c[0].Split(',').Select(id => mods[id]).ToList());
                var got = string.Join(",", order.Select(m => m.Id)) + " " + ModLayer.Key("jp", order);
                ++lines;
                if (c[0] != c[1]) ++moved;
                if (got != c[1] + " " + c[2] && ++wrong <= 5) Console.WriteLine($"  {Path.GetFileName(set)}: {c[0]} became {got}, the app says {c[1]} {c[2]}");
            }
        }
        Check(lines > 0 && wrong == 0, $"order: {lines} lists of mods, {moved} of them merged in another order than the player's, {wrong} not as the app");
    }

    /// <summary>
    /// Skins that carry only their difference (docs/sb3umod-spec.md "What a skin carries"), on the packages that
    /// tools/sb3umod/skin_cases.py made: the same mods kept, the same files, and the reason a player reads.
    /// </summary>
    public static void SkinCases(string dir, string work)
    {
        static string Sorted(IEnumerable<string> ids) => string.Join(",", ids.OrderBy(x => x, StringComparer.Ordinal));
        byte[]? Read(string folder, string path) => File.Exists(Path.Combine(dir, folder, path)) ? File.ReadAllBytes(Path.Combine(dir, folder, path)) : null;
        var n = 0;
        foreach (var line in File.ReadAllLines(Path.Combine(dir, "cases.txt")))
        {
            var c = line.Split('=', 3);
            var want = c[1].Split(" | ");
            var patched = c[0].StartsWith("patch|");
            var mods = c[0][(c[0].IndexOf('|') + 1)..].Split(' ').Select(name =>
            {
                var f = Path.Combine(dir, name + ".sb3umod");
                using var p = ModPackage.Open(f);
                return new ModLayer.Mod(p.Info.Id, p.Info.Version, "0", f, p.Info);
            }).ToList();
            var layers = Path.Combine(work, "case" + ++n);
            var r = ModLayer.Build(layers, p => Read("game", p), patched ? p => Read("patch", p) : null, mods, patched ? "t@1" : "jp", null, null, null,
                CancellationToken.None)!;
            var arcs = string.Join(" ", r.Files.Where(f => f.EndsWith("pl016.arc") || f.EndsWith("ui.arc")).OrderBy(f => f, StringComparer.Ordinal)
                .Select(f => ModLayer.Hex(SHA1.HashData(File.ReadAllBytes(Path.Combine(layers, r.Key, "sb3umods", f["nativeWii/".Length..]))))[..10]));
            var why = string.Join(" ", r.RefusedOrder.Select(id => r.Refused[id]));
            var ok = Sorted(r.Kept) == Sorted(want[0].Split(',')) && Sorted(r.RefusedOrder) == want[1] && arcs == want[2] && c[2].Split('|').All(why.Contains);
            Check(ok, $"skin difference: {c[0]}" + (ok ? "" : $": {Sorted(r.Kept)} | {Sorted(r.RefusedOrder)} | {arcs}, not {c[1]}") + (why.Length > 0 ? $" ({why})" : ""));
        }
        for (var i = 0; File.Exists(Path.Combine(dir, $"bad{i}.sb3umod")); ++i)
        {
            var said = Throws(() => ModPackage.Open(Path.Combine(dir, $"bad{i}.sb3umod")).Dispose());
            Check(said.Contains(i == 0 ? "format_version" : "made_for"), $"skin difference: refused, bad{i} ({said})");
        }
    }

    /// <summary>A 1x1 PNG.</summary>
    private static byte[] Png() => Convert.FromBase64String("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    private static void WriteZip(string file, Dictionary<string, byte[]> entries)
    {
        using var zip = new ZipArchive(new FileStream(file, FileMode.Create), ZipArchiveMode.Create);
        foreach (var (name, data) in entries)
        {
            using var s = zip.CreateEntry(name, CompressionLevel.Optimal).Open();
            s.Write(data);
        }
    }

    private static void Rewrite(string from, string to, Func<string, string> edit)
    {
        var entries = new Dictionary<string, byte[]>();
        using (var zip = ZipFile.OpenRead(from))
        {
            foreach (var e in zip.Entries)
            {
                using var s = e.Open();
                var data = ModPackage.ReadAll(s, 64 << 20);
                if (e.FullName == "mod.json") data = Encoding.UTF8.GetBytes(edit(Encoding.UTF8.GetString(data)));
                entries[e.FullName] = data;
            }
        }
        WriteZip(to, entries);
    }

    /// <summary>An ARC with members (name, type, flags, content, compressed).</summary>
    private static byte[] MakeArc(int version, params (string Name, uint Type, int Flags, byte[] Data, bool Zlib)[] members)
    {
        using var output = new MemoryStream();
        var table = new byte[8 + members.Length * ArcFile.EntrySize];
        table[1] = (byte)'C'; table[2] = (byte)'R'; table[3] = (byte)'A';
        System.Buffers.Binary.BinaryPrimitives.WriteUInt16BigEndian(table.AsSpan(4), (ushort)version);
        System.Buffers.Binary.BinaryPrimitives.WriteUInt16BigEndian(table.AsSpan(6), (ushort)members.Length);
        var streams = members.Select(m => m.Zlib ? ArcFile.Deflate(m.Data) : m.Data).ToArray();
        var offset = table.Length;
        for (var i = 0; i < members.Length; ++i)
        {
            var e = 8 + i * ArcFile.EntrySize;
            Encoding.Latin1.GetBytes(members[i].Name).CopyTo(table, e);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 64), members[i].Type);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 68), (uint)streams[i].Length);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 72), (uint)((members[i].Data.Length << 3) | members[i].Flags));
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 76), (uint)offset);
            offset += streams[i].Length;
        }
        output.Write(table);
        foreach (var s in streams) output.Write(s);
        return output.ToArray();
    }

    private static (int Code, string Output) RunProcess(string exe, IEnumerable<string> args)
    {
        var start = new ProcessStartInfo(exe) { UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var a in args) start.ArgumentList.Add(a);
        using var process = Process.Start(start)!;
        var stdout = process.StandardOutput.ReadToEndAsync();
        var stderr = process.StandardError.ReadToEndAsync();
        process.WaitForExit();
        return (process.ExitCode, stdout.Result + stderr.Result);
    }
}
