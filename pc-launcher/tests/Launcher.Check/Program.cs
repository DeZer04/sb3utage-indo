// Checks of the PC launcher's logic (pc-launcher/src/Launcher.Core) against real files:
//   Launcher.Check unit [CATALOG.json]                 texts, versions, Config.toml editing, launch config, .patch headers
//   Launcher.Check install PATCH GAME PATCH_DIR [--cancel-after N] [--id-check]
//                                                      installs PATCH from GAME (ISO/RVZ or extracted folder) into
//                                                      PATCH_DIR/<id> as the launcher does, then checks the tree
//   Launcher.Check verify PATCH PATCH_DIR              the installed tree holds exactly the patch's files, right
//   Launcher.Check header PATCH                        what the .patch says about itself
//   Launcher.Check game PATH                           what the runtime would read for PATH, and why it can't play
//   Launcher.Check layout EXE                          where that program keeps its data
// Exit code 0 when every check passed.
using System.Buffers.Binary;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using SB3Utage.Launcher;

var failures = 0;
void Check(bool ok, string what)
{
    if (!ok) ++failures;
    Console.WriteLine((ok ? "ok   " : "FAIL ") + what);
}

if (args.Length == 0)
{
    Console.WriteLine("usage: Launcher.Check unit|install|verify|header|game|layout ...");
    return 2;
}
Tr.Init(Tr.Language.English);
switch (args[0])
{
    case "unit":
        Unit(args.Length > 1 ? args[1] : null);
        break;
    case "install":
        Install(args[1], args[2], args[3], args.Contains("--cancel-after") ? int.Parse(args[Array.IndexOf(args, "--cancel-after") + 1]) : -1);
        break;
    case "verify":
        Verify(args[1], args[2]);
        break;
    case "header":
        {
            var info = PatchStore.Read(args[1]);
            Console.WriteLine($"id {info.Id}, name {info.Name}, version {info.Version}, files {info.Files}, bytes {info.Bytes}, " +
                              $"xml {info.XmlName} ({info.Xml?.Length} chars), update_from {info.UpdateFrom ?? "-"}, removed {info.Removed.Count}, " +
                              $"total {info.TotalFiles}/{info.TotalBytes}");
            break;
        }
    case "game":
        {
            var root = GameData.Find(args[1]);
            Console.WriteLine("find: " + (root ?? "(none)"));
            if (root != null) Console.WriteLine("problem: " + (GameData.Problem(root) ?? "(none: playable)"));
            break;
        }
    case "layout":
        {
            var sw = Stopwatch.StartNew();
            var older = RuntimeLayout.UsesOlderDataName(args[1]);
            Console.WriteLine($"uses Documents\\BasaraSaveData: {older} ({sw.ElapsedMilliseconds} ms)");
            sw.Restart();
            Console.WriteLine($"reads SB3UTAGE_DATA_DIR: {RuntimeLayout.ReadsDataDirVariable(args[1])} ({sw.ElapsedMilliseconds} ms)");
            var layout = RuntimeLayout.Find(Path.GetDirectoryName(Path.GetFullPath(args[1]))!, args[1]);
            Console.WriteLine($"exe {layout.GameExe}\ninstall {layout.InstallDir}\nportable {layout.PortableRoot ?? "-"}\ndata {layout.DataDir} ({layout.DataDirReason})\nbeside game {layout.BesideGame() ?? "-"}");
            break;
        }
    case "launch":
        Launch(args[1], args[2], args.Length > 3 && args[3] != "-" ? args[3] : null, args.Length > 4 ? int.Parse(args[4]) : 45,
            args.Length > 5 ? args[5] : null);
        break;
    default:
        Console.WriteLine("unknown command " + args[0]);
        return 2;
}

// --- launch: what Play does, from choosing the game to the running program ----------------------------

void Launch(string exe, string game, string? patch, int seconds, string? dataDir)
{
    var layout = RuntimeLayout.Find(Path.GetDirectoryName(Path.GetFullPath(exe))!, exe, dataDir);
    Console.WriteLine($"program reads SB3UTAGE_DATA_DIR: {layout.LauncherAware}");
    var fresh = !File.Exists(layout.ConfigPath);
    layout.PrepareConfig();
    if (fresh) Console.WriteLine("first Config.toml written; " + (Directory.Exists(layout.LogsDir) ? "a Logs folder is there already" : "no Logs folder yet (the program wrote it and stopped)")
                                 + ", first line: " + File.ReadLines(layout.ConfigPath).First());
    Console.WriteLine($"data {layout.DataDir} ({layout.DataDirReason})");
    var settings = LauncherSettings.Load(layout.SettingsPath);
    var setup = new GameSetup(layout, settings);
    Console.WriteLine("game: " + setup.ChooseGame(game));
    if (patch != null)
    {
        var info = PatchStore.Read(patch);
        var root = setup.EffectiveGame().Root!;
        Check(setup.Patches.Install(info, () => GameData.OpenFiles(root), (_, _, _, _) => { }, CancellationToken.None), "installed " + info.Label);
        setup.UsePatch(info.Id);
    }
    Check(setup.LaunchProblem() == null, "nothing stops Play: " + (setup.LaunchProblem() ?? "ok"));
    using var process = setup.Launch();
    Console.WriteLine("Config.toml [paths] after Play: dvd_root " + ConfigToml.Load(layout.ConfigPath).GetRaw("paths", "dvd_root")
                      + ", overlay_roots " + ConfigToml.Load(layout.ConfigPath).GetRaw("paths", "overlay_roots"));
    Check(setup.GameRunning(), "the game's program is seen running");
    var exited = process.WaitForExit(seconds * 1000);
    if (!exited)
    {
        process.Kill(entireProcessTree: true);
        process.WaitForExit();
    }
    Console.WriteLine(exited ? $"the game ended by itself after <{seconds} s, code 0x{process.ExitCode:X8}" : $"the game ran {seconds} s (closed by the check)");
    Check(!exited, "the game kept running");
}
Console.WriteLine(failures == 0 ? "all checks passed" : failures + " check(s) failed");
return failures == 0 ? 0 : 1;

// --- unit ---------------------------------------------------------------------------------------------

void Unit(string? catalogJson)
{
    // texts shared with the Android app keep Java's format specifiers
    Check(Tr.Printf("%.1f GB, %s, %d %%", 1.26, "x", 3L) == "1.3 GB, x, 3 %", "printf %.1f %s %d %%");
    Check(Tr.Printf("%2$s from %1$s", "a", "b") == "b from a", "printf positional %1$s");
    Check(Tr.Printf("Downloading… %d of %d MB", 12L, 265L) == "Downloading… 12 of 265 MB", "printf download line");
    Tr.Init(Tr.Language.Indonesian);
    Check(Tr.F("Installing… %d of %d files", 3, 10) == "Memasang… 3 dari 10 file", "Indonesian: install progress");
    Check(Tr.T("No Patch") == "Tanpa Patch", "Indonesian: No Patch");
    Tr.Init(Tr.Language.English);
    Check(Tr.T("No Patch") == "No Patch", "English again");

    Check(Net.IsNewer("1.3.2", "1.3.1"), "1.3.2 > 1.3.1");
    Check(!Net.IsNewer("1.3", "1.3.0"), "1.3 == 1.3.0");
    Check(Net.IsNewer("1.0.7", "1.0.7-dev3"), "1.0.7 > 1.0.7-dev3");
    Check(!Net.IsNewer("1.0.7-dev3", "1.0.7"), "1.0.7-dev3 < 1.0.7");
    Check(Net.IsNewer("1.10", "1.9"), "1.10 > 1.9");

    ConfigChecks();
    LaunchConfigChecks();
    HeaderChecks();
    DamagedFileChecks();
    if (catalogJson != null) CatalogChecks(File.ReadAllText(catalogJson));
}

// The game's note on a game file it couldn't read (runtime dvd.cpp FailDamagedGameFile), as the launcher reads it.
void DamagedFileChecks()
{
    const string patchDir = @"C:\Users\p\Documents\SB3Utage\Riivolution";
    var image = DamagedFile.Parse("file: files/nativeWii/rom/battle.arc\nhost: F:\\Games\\utage.rvz\\files\\nativeWii\\rom\\battle.arc\n" +
                                  "source: image\nerror: RVZ chunk looks damaged [D-RVZ-3 @0x80000000]\nimage size: 4294967296\n", patchDir);
    Check(image != null && image.Where == DamagedFile.Source.Image && image.Percent == 50 && image.File == "files/nativeWii/rom/battle.arc",
        "damaged note: an ISO/RVZ read in place, half way in");
    var patch = DamagedFile.Parse("file: files/nativeWii/msg/a.arc\nhost: C:\\Users\\p\\Documents\\SB3Utage\\Riivolution\\full\\S3HJ08\\a.arc\n" +
                                  "source: folder\nerror: the file is shorter than listed\n", patchDir);
    Check(patch != null && patch.Where == DamagedFile.Source.Patch && patch.Percent == -1, "damaged note: a patch's file");
    var folder = DamagedFile.Parse("file: files/x.arc\nhost: D:\\Game\\files\\x.arc\nsource: folder\nerror: missing\n", patchDir);
    Check(folder != null && folder.Where == DamagedFile.Source.GameFolder, "damaged note: an extracted game's file");
    Check(DamagedFile.Parse("", patchDir) == null, "damaged note: an empty note is none");
    // As the PC build wrote it (2026-12-05, a patch file removed while the game ran): the host path mixes / and \.
    var real = DamagedFile.Parse("file: /nativeWii/rom/jpn/select/story_00.arc\n" +
                                 "host: F:/basara_work/pc_test_data/Riivolution/full/S3HJ08/nativeWii\\rom\\jpn\\select\\story_00.arc\n" +
                                 "source: folder\nerror: host file is missing or cannot be opened\n",
                                 @"F:\basara_work\pc_test_data\Riivolution");
    Check(real != null && real.Where == DamagedFile.Source.Patch, "damaged note: the PC build's own note (a patch file, / and \\ mixed)");
    Tr.Init(Tr.Language.Indonesian);
    Check(image!.Body().Contains("Letaknya di 50% dari file.") && patch!.Body().Contains("tab Patch"), "damaged note: Indonesian advice");
    Tr.Init(Tr.Language.English);
}

void ConfigChecks()
{
    var dir = TempDir("config");
    var path = Path.Combine(dir, "Config.toml");
    File.WriteAllText(path, RuntimeLayout.DefaultConfig(true).Replace("\n", "\r\n"), new UTF8Encoding(true));  // with a BOM, CRLF
    var config = ConfigToml.Load(path);
    Check(config.GetBool("video", "texture_replacements") == false, "reads texture_replacements = false");
    Check(config.GetString("paths", "dvd_root") == null, "a commented dvd_root is no value");
    config.Set("paths", "dvd_root", ConfigToml.Quote(@"E:\Games\Utage (Japan).rvz"));
    config.Set("video", "texture_dumps", "true");
    config.Set("cheats", "infinite_hp", "false");
    config.Save();
    var text = File.ReadAllText(path);
    Check(text.Contains("dvd_root = \"E:\\\\Games\\\\Utage (Japan).rvz\"\r\n"), "dvd_root written as toml11 writes it (escaped, CRLF)");
    Check(text.IndexOf("texture_dumps = true", StringComparison.Ordinal) < text.IndexOf("[audio]", StringComparison.Ordinal)
          && !text.Contains("texture_dumps = false"), "texture_dumps replaced in place");
    Check(text.TrimEnd().EndsWith("[cheats]\r\ninfinite_hp = false", StringComparison.Ordinal), "a new section goes at the end");
    Check(!text.StartsWith('\uFEFF'), "the byte order mark is gone");
    config = ConfigToml.Load(path);
    Check(config.GetString("paths", "dvd_root") == @"E:\Games\Utage (Japan).rvz", "dvd_root read back");

    // a hand-edited overlay_roots over several lines, with comments, and the ';' form
    File.WriteAllText(path, "[paths]\noverlay_roots = [\n  'D:\\Mods\\A', # mine\n  \"D:\\\\Mods\\\\B\",\n]\ndvd_root = 'x'\n\n[video]\nshow_fps = true # on\n");
    config = ConfigToml.Load(path);
    var roots = config.GetStringList("paths", "overlay_roots");
    Check(roots.SequenceEqual(new[] { @"D:\Mods\A", @"D:\Mods\B" }), "multi-line overlay_roots read: " + string.Join("|", roots));
    Check(config.GetBool("video", "show_fps") == true, "a value with a comment after it");
    config.Set("paths", "overlay_roots", ConfigToml.QuoteList(new[] { @"C:\P\full", @"D:\Mods\A" }));
    Check(config.ToString() == "[paths]\noverlay_roots = [\"C:\\\\P\\\\full\", \"D:\\\\Mods\\\\A\"]\ndvd_root = 'x'\n\n[video]\nshow_fps = true # on\n",
        "multi-line overlay_roots replaced whole");
    Check(config.Remove("paths", "overlay_roots") && config.GetRaw("paths", "overlay_roots") == null, "overlay_roots removed");
    File.WriteAllText(path, "[paths]\noverlay_roots = \"D:\\\\A; D:\\\\B\"\n");
    Check(ConfigToml.Load(path).GetStringList("paths", "overlay_roots").SequenceEqual(new[] { @"D:\A", @"D:\B" }), "';' overlay_roots read");
    // a key added to a section goes after its last real line, not after the blank before the next header
    File.WriteAllText(path, "[video]\nshow_fps = true\n\n[audio]\nvolume = 1.0\n");
    config = ConfigToml.Load(path);
    config.Set("video", "texture_replacements", "true");
    Check(config.ToString() == "[video]\nshow_fps = true\ntexture_replacements = true\n\n[audio]\nvolume = 1.0\n", "new key placed as WriteSetting places it");
}

void LaunchConfigChecks()
{
    var dir = TempDir("launch");
    var data = Path.Combine(dir, "data");
    var layout = RuntimeLayout.Find(dir, null, data);
    var settings = LauncherSettings.Load(layout.SettingsPath);
    var setup = new GameSetup(layout, settings);
    // two installed patches: full (no textures), full-sn (with textures)
    foreach (var id in new[] { "full", "full-sn" })
    {
        var root = setup.Patches.Root(id);
        Directory.CreateDirectory(Path.Combine(root, "riivolution"));
        File.WriteAllText(Path.Combine(root, "riivolution", "S3HJ08.xml"), "<wiidisc version=\"1\"><section name=\"Test " + id + "\"/></wiidisc>");
        File.WriteAllText(Path.Combine(root, "patch.json"), PatchStore.MarkerJson(new PatchInfo { Id = id, Name = "Test " + id, Version = "1.0" }, false));
    }
    Directory.CreateDirectory(Path.Combine(setup.Patches.Root("full-sn"), "Textures"));
    File.WriteAllText(Path.Combine(setup.Patches.Root("full-sn"), "Textures", "tex1_4x4_0000000000000000_14.png"), "x");
    Check(setup.Patches.InstalledAll().Select(p => p.Id).SequenceEqual(new[] { "full", "full-sn" }), "both test patches read as installed");
    Check(setup.Patches.Textures("full-sn") != null && setup.Patches.Textures("full") == null, "only full-sn has textures");

    // the player's own Config.toml: an overlay root of theirs, dumps on, replacements off
    layout.PrepareConfig();
    var config = ConfigToml.Load(layout.ConfigPath);
    config.Set("paths", "overlay_roots", ConfigToml.QuoteList(new[] { @"D:\MyMod" }));
    config.Set("video", "texture_dumps", "true");
    config.Save();

    setup.UsePatch("full-sn");
    var env = setup.WriteLaunchConfig();
    config = ConfigToml.Load(layout.ConfigPath);
    var roots = config.GetStringList("paths", "overlay_roots");
    Check(roots.Count == 2 && roots[0] == Path.GetFullPath(setup.Patches.Root("full-sn")) && roots[1] == @"D:\MyMod",
        "full-sn first, the player's root after it: " + string.Join("|", roots));
    Check(config.GetBool("video", "texture_replacements") == true && config.GetBool("video", "texture_dumps") == false,
        "texture replacement on for the patch's textures, dumps off");
    Check(env.TryGetValue("BASARA_TEXTURE_PACKS", out var packs) && packs == setup.Patches.Textures("full-sn") + "\n",
        "BASARA_TEXTURE_PACKS is the patch's textures only (the player had theirs off)");

    setup.UsePatch("full");
    env = setup.WriteLaunchConfig();
    config = ConfigToml.Load(layout.ConfigPath);
    roots = config.GetStringList("paths", "overlay_roots");
    Check(roots.Count == 2 && roots[0] == Path.GetFullPath(setup.Patches.Root("full")), "switching: full replaces full-sn");
    Check(config.GetBool("video", "texture_replacements") == false && config.GetBool("video", "texture_dumps") == true,
        "the player's texture settings are back");
    Check(!env.ContainsKey("BASARA_TEXTURE_PACKS") && settings.Restore.Count == 0, "no texture environment, nothing left to restore");
    Check(env.TryGetValue("BASARA_STATE_PATCH", out var statePatch) && statePatch.StartsWith("full ", StringComparison.Ordinal),
        "save states belong to the patch in use (\"<id> <version>\")");
    Check(env.TryGetValue("SB3UTAGE_LANG", out var lang) && (lang == "id" || lang == "en"), "the game's menu gets the launcher's language");

    setup.UsePatch("");
    setup.WriteLaunchConfig();
    roots = ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots");
    Check(roots.SequenceEqual(new[] { @"D:\MyMod" }), "no patch: only the player's root stays");

    // the player had texture replacement on: their folder stays indexed after the patch's
    config = ConfigToml.Load(layout.ConfigPath);
    config.Set("video", "texture_replacements", "true");
    config.Save();
    setup.UsePatch("full-sn");
    env = setup.WriteLaunchConfig();
    Check(env["BASARA_TEXTURE_PACKS"] == setup.Patches.Textures("full-sn") + "\n" + layout.TextureDir + "\n", "the player's own textures after the patch's");
    Check(ConfigToml.Load(layout.ConfigPath).GetBool("video", "texture_dumps") == true, "their dumps stay on (their choice)");

    // a not-installed active patch plays the original game
    setup.Patches.Remove("full-sn");
    env = setup.WriteLaunchConfig();
    Check(ConfigToml.Load(layout.ConfigPath).GetStringList("paths", "overlay_roots").SequenceEqual(new[] { @"D:\MyMod" }) &&
          !env.ContainsKey("BASARA_TEXTURE_PACKS") && env.GetValueOrDefault("BASARA_STATE_PATCH") == "none",
        "a removed patch is not laid over the game (its save states are the original game's)");
    Check(!Directory.Exists(setup.Patches.Root("full-sn")), "Remove deletes the patch's folder");

    // display options: the defaults read from the first-start file, and only changed keys written
    var options = setup.ReadDisplayOptions();
    Check(options.DisplayMode == "windowed" && options.GraphicsApi == "auto" && options.ResolutionScale == 1f && options.Aspect == 2
          && !options.ShowFps && !options.VSync, "display options as the first-start Config.toml has them");
    options.DisplayMode = "borderless";
    options.ResolutionScale = 1.5f;
    options.Aspect = 1;
    options.VSync = true;
    setup.WriteDisplayOptions(options);
    var written = ConfigToml.Load(layout.ConfigPath);
    Check(written.GetRaw("video", "display_mode") == "\"borderless\"" && written.GetRaw("video", "resolution_multiplier") == "1.5"
          && written.GetRaw("video", "aspect_mode") == "1" && written.GetRaw("video", "vsync") == "true"
          && written.GetRaw("video", "graphics_api") == "\"auto\"" && written.GetRaw("video", "show_fps") == "false",
        "display options written as the game writes them, the others untouched");
    var back = setup.ReadDisplayOptions();
    Check(back.DisplayMode == "borderless" && back.ResolutionScale == 1.5f && back.Aspect == 1 && back.VSync, "display options read back");

    // first start: the runtime's own Config.toml text, with a pc/release build's Discord default
    var fresh = RuntimeLayout.Find(dir, null, Path.Combine(dir, "fresh"));
    fresh.PrepareConfig();
    var freshText = File.ReadAllText(fresh.ConfigPath);
    Check(freshText.Contains("[discord]\r\n") && freshText.Contains("enabled = false\r\n# client_id"), "first-start Config.toml (CRLF, Discord off)");
}

void HeaderChecks()
{
    var dir = TempDir("header");
    var marker = PatchStore.MarkerJson(new PatchInfo { Id = "full", Name = "A/B \"x\"", Version = "1.3.2", Description = "", Files = 3, Bytes = 99 }, false);
    Check(marker == "{\n \"id\": \"full\",\n \"name\": \"A\\/B \\\"x\\\"\",\n \"version\": \"1.3.2\",\n \"description\": \"\",\n \"files\": 3,\n \"bytes\": 99\n}",
        "patch.json as Android's org.json writes it");
    var bad = Path.Combine(dir, "iso.patch");
    File.WriteAllBytes(bad, Encoding.ASCII.GetBytes("BSR2WII3 and the rest"));
    Check(Throws(() => PatchStore.Read(bad)).Contains("ISO patch"), "an ISO patch is named as one");
    File.WriteAllBytes(bad, Encoding.ASCII.GetBytes("NOTAPATCH-------"));
    Check(Throws(() => PatchStore.Read(bad)) == "Not a patch for SB3Utage.", "not a patch");
    // a whole header and a cut-off end
    var header = Encoding.UTF8.GetBytes("{\"format\":1,\"game\":\"S3HJ08\",\"id\":\"desc\",\"files\":0,\"xml\":\"<x/>\"}");
    var whole = new MemoryStream();
    whole.Write(Encoding.ASCII.GetBytes("SB3UPAT1"));
    whole.Write(BigEndian(header.Length));
    whole.Write(header);
    whole.Write(Encoding.ASCII.GetBytes("SB3UEND1"));
    whole.Write(BigEndian(0));
    File.WriteAllBytes(bad, whole.ToArray());
    Check(PatchStore.Read(bad).Id == "desc", "a minimal patch reads");
    File.WriteAllBytes(bad, whole.ToArray()[..^3]);
    Check(Throws(() => PatchStore.Read(bad)) == "The patch is incomplete. Download it again.", "a cut-off patch is incomplete");
    var newer = Encoding.UTF8.GetBytes("{\"format\":4,\"game\":\"S3HJ08\",\"id\":\"desc\",\"files\":0}");
    whole.SetLength(0);
    whole.Write(Encoding.ASCII.GetBytes("SB3UPAT1"));
    whole.Write(BigEndian(newer.Length));
    whole.Write(newer);
    File.WriteAllBytes(bad, whole.ToArray());
    Check(Throws(() => PatchStore.Read(bad)) == "This patch needs a newer SB3Utage.", "format 4 needs a newer launcher");
}

void CatalogChecks(string json)
{
    var dir = TempDir("catalog");
    var store = new PatchStore(Path.Combine(dir, "Riivolution"));
    var catalog = new PatchCatalog(store, Path.Combine(dir, "Patch"));
    var choices = catalog.Local();
    PatchCatalog.Merge(choices, json);
    Check(choices.Select(c => c.Id).Take(3).SequenceEqual(new[] { "full", "full-sn", "desc" }), "the list's order: full, full-sn, desc");
    var full = choices.First(c => c.Id == "full");
    Check(full.Online != null && full.Online.Updates.Count >= 1 && full.Installable(), "full: online with updates, installable");
    Check(catalog.Source(full) == full.Online, "nothing installed: the whole patch");
    // full 1.3.1 installed (marker and XML only): the update from 1.3.1 is what a download fetches
    var root = store.Root("full");
    Directory.CreateDirectory(Path.Combine(root, "riivolution"));
    File.WriteAllText(Path.Combine(root, "riivolution", "S3HJ08.xml"), "<section name=\"x\"/>");
    File.WriteAllText(Path.Combine(root, "patch.json"), PatchStore.MarkerJson(new PatchInfo { Id = "full", Name = "Full Patch Indo", Version = "1.3.1" }, false));
    choices = catalog.Local();
    PatchCatalog.Merge(choices, json);
    full = choices.First(c => c.Id == "full");
    var source = catalog.Source(full);
    Check(source?.From == "1.3.1" && source.Url.Contains("update-from-1.3.1"), "1.3.1 installed: the small update from 1.3.1 (" + source?.Url + ")");
    // an update that stopped half way: its base is in updating.txt while patch.json is gone
    File.Delete(Path.Combine(root, "patch.json"));
    File.WriteAllText(Path.Combine(root, "updating.txt"), "1.3");
    Check(store.UpdateBase("full") == "1.3" && catalog.Source(full)?.From == "1.3", "a stopped update carries on from its base");
    Check(PatchCatalog.MatchesOnline(full), "no local copy: nothing to compare");
}

// --- install and verify -------------------------------------------------------------------------------

void Install(string patch, string game, string patchDir, int cancelAfter)
{
    var info = PatchStore.Read(patch);
    var root = GameData.Find(game) ?? game;
    var problem = GameData.Problem(root);
    Check(problem == null, "the game can be played: " + (problem ?? root));
    if (problem != null) return;
    var store = new PatchStore(patchDir);
    using var cancel = new CancellationTokenSource();
    var sw = Stopwatch.StartNew();
    var lastPrint = 0L;
    var peak = 0L;
    bool done;
    try
    {
        done = store.Install(info, () => GameData.OpenFiles(root), (bytes, total, files, totalFiles) =>
        {
            if (cancelAfter >= 0 && files >= cancelAfter) cancel.Cancel();
            var now = sw.ElapsedMilliseconds;
            var working = Process.GetCurrentProcess().WorkingSet64;
            if (working > Interlocked.Read(ref peak)) Interlocked.Exchange(ref peak, working);
            if (now - Interlocked.Read(ref lastPrint) > 2000 || files == totalFiles)
            {
                Interlocked.Exchange(ref lastPrint, now);
                Console.WriteLine($"  {files}/{totalFiles} files, {bytes / 1e6:F1} of {total / 1e6:F1} MB, {now / 1000.0:F1} s, working set {working >> 20} MB, GC heap {GC.GetGCMemoryInfo().HeapSizeBytes >> 20} MB, committed {GC.GetGCMemoryInfo().TotalCommittedBytes >> 20} MB");
            }
        }, cancel.Token);
    }
    catch (IOException e)
    {
        Check(false, "install threw: " + e.Message);
        return;
    }
    Console.WriteLine($"install: {(done ? "done" : "stopped")} in {sw.Elapsed.TotalSeconds:F1} s, peak working set {peak >> 20} MB");
    if (cancelAfter >= 0)
    {
        Check(!done, "cancelled: Install returns false");
        Check(store.Installed(info.Id) == null, "cancelled: not installed (no patch.json)");
        return;
    }
    Check(done, "install finished");
    var installed = store.Installed(info.Id);
    Check(installed != null && installed.Version == info.Version, "installed as " + store.LogName(info.Id));
    Verify(patch, patchDir);
}

void Verify(string patch, string patchDir)
{
    var info = PatchStore.Read(patch);
    var store = new PatchStore(patchDir);
    var root = store.Root(info.Id);
    // The patch's entries read here on their own (not through PatchStore): output path, result size and SHA-1.
    var expected = new Dictionary<string, (long Size, byte[] Sha1)>(StringComparer.Ordinal);
    using (var stream = new FileStream(patch, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 20))
    {
        var four = new byte[4];
        stream.Seek(8, SeekOrigin.Begin);
        stream.ReadExactly(four);
        stream.Seek(BinaryPrimitives.ReadInt32BigEndian(four), SeekOrigin.Current);
        var two = new byte[2];
        for (var i = 0; i < info.Files; ++i)
        {
            stream.ReadExactly(two);
            var output = new byte[BinaryPrimitives.ReadUInt16BigEndian(two)];
            stream.ReadExactly(output);
            stream.ReadExactly(two);
            stream.Seek(BinaryPrimitives.ReadUInt16BigEndian(two) + 1 + 4 + 20, SeekOrigin.Current);
            stream.ReadExactly(four);
            var size = BinaryPrimitives.ReadUInt32BigEndian(four);
            var sha1 = new byte[20];
            stream.ReadExactly(sha1);
            stream.ReadExactly(four);
            stream.Seek(BinaryPrimitives.ReadUInt32BigEndian(four), SeekOrigin.Current);
            expected[Encoding.UTF8.GetString(output)] = (size, sha1);
        }
    }
    var files = Directory.EnumerateFiles(root, "*", SearchOption.AllDirectories)
        .Select(f => Path.GetRelativePath(root, f).Replace('\\', '/')).ToHashSet(StringComparer.Ordinal);
    var wrong = 0;
    foreach (var (path, (size, sha1)) in expected)
    {
        var file = Path.Combine(root, path);
        if (!File.Exists(file) || new FileInfo(file).Length != size || !SHA1.HashData(File.ReadAllBytes(file)).AsSpan().SequenceEqual(sha1))
        {
            if (++wrong <= 10) Console.WriteLine("  wrong or missing: " + path);
        }
    }
    Check(wrong == 0, $"every one of the {expected.Count} files is there with the patch's size and SHA-1");
    if (info.UpdateFrom != null)
    {
        // an update keeps every other file of its base; the ones it names as removed are gone
        Check(info.Removed.All(r => !files.Contains(r)), $"the {info.Removed.Count} removed file(s) are gone");
        Check(!files.Contains("updating.txt"), "updating.txt is gone once the update is whole");
    }
    else
    {
        var extra = files.Where(f => !expected.ContainsKey(f) && f != "patch.json" && f != "riivolution/" + info.XmlName).ToList();
        foreach (var f in extra.Take(10)) Console.WriteLine("  extra: " + f);
        Check(extra.Count == 0, "nothing else in the folder but riivolution/" + info.XmlName + " and patch.json");
    }
    if (info.UpdateFrom == null)
    {
        Check(File.ReadAllText(Path.Combine(root, "riivolution", info.XmlName)) == info.Xml, "the Riivolution XML is the header's, byte for byte");
        Check(File.ReadAllText(Path.Combine(root, "patch.json")) == PatchStore.MarkerJson(info, false), "patch.json as the app writes it");
    }
    Check(!files.Any(f => f.EndsWith(".part", StringComparison.Ordinal)), "no .part files left");
}

// --- helpers ------------------------------------------------------------------------------------------

string TempDir(string name)
{
    var dir = Path.Combine(Path.GetTempPath(), "sb3utage-launcher-check", name);
    if (Directory.Exists(dir)) Directory.Delete(dir, true);
    Directory.CreateDirectory(dir);
    return dir;
}

string Throws(Action action)
{
    try
    {
        action();
        return "(nothing thrown)";
    }
    catch (IOException e)
    {
        return e.Message;
    }
}

byte[] BigEndian(int value)
{
    var bytes = new byte[4];
    BinaryPrimitives.WriteInt32BigEndian(bytes, value);
    return bytes;
}
