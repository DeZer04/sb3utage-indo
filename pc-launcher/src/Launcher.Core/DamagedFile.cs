using System.Globalization;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// The game stopped on a game file it couldn't read: the ISO or RVZ read in place is damaged or cut short there, or a
/// file of the extracted game or of a patch is missing. The game writes a note (runtime dvd.cpp FailDamagedGameFile,
/// to BASARA_DAMAGED_FILE_NOTE, set by <see cref="GameSetup.Launch"/>) and ends; the launcher reads it once the game
/// has closed and says what to do, as the Android app's DamagedFile.java does.
/// </summary>
public sealed class DamagedFile
{
    public enum Source { Image, Patch, GameFolder, Mods }

    public const string NoteName = "damaged_file.txt";

    /// <summary>The game's path of the file ("files/...").</summary>
    public string File = "";
    /// <summary>Where it was read from on this PC.</summary>
    public string Host = "";
    /// <summary>The reader's own words, with its trace code.</summary>
    public string Error = "";
    public Source Where;
    /// <summary>How far into the ISO or RVZ the damage is, or -1.</summary>
    public int Percent = -1;

    private static readonly Regex At = new(@"@0x([0-9A-Fa-f]+)\]", RegexOptions.CultureInvariant);

    public static string NotePath(RuntimeLayout layout) => Path.Combine(layout.DataDir, NoteName);

    /// <summary>The note the last game left, read and deleted; null when there is none.</summary>
    public static DamagedFile? Take(RuntimeLayout layout)
    {
        var path = NotePath(layout);
        if (!System.IO.File.Exists(path)) return null;
        string text;
        try
        {
            text = System.IO.File.ReadAllText(path);
        }
        catch (IOException)
        {
            return null;
        }
        finally
        {
            try { System.IO.File.Delete(path); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
        return Parse(text, layout.PatchDir, Path.Combine(layout.ModsDir, ".layer"), Path.Combine(layout.OwnModsDir, ".layer"));
    }

    /// <summary>
    /// The note's "key: value" lines; a patch's files are read from under `patchDir` (Riivolution), the mods' merged
    /// files from under one of `layerDirs` (Mods\.layer).
    /// </summary>
    public static DamagedFile? Parse(string text, string patchDir, params string[] layerDirs)
    {
        string file = "", host = "", error = "", source = "";
        long size = 0;
        foreach (var raw in text.Replace("\r", "").Split('\n'))
        {
            var colon = raw.IndexOf(':');
            if (colon <= 0) continue;
            var value = raw[(colon + 1)..].Trim();
            switch (raw[..colon].Trim())
            {
                case "file": file = value; break;
                case "host": host = value; break;
                case "source": source = value; break;
                case "error": error = value; break;
                case "image size": long.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out size); break;
            }
        }
        if (file.Length == 0 && host.Length == 0) return null;
        var damage = new DamagedFile { File = file, Host = host, Error = error };
        static bool Under(string host, string? dir) => dir != null &&
            host.Replace('/', '\\').StartsWith((Path.TrimEndingDirectorySeparator(Path.GetFullPath(dir)) + Path.DirectorySeparatorChar).Replace('/', '\\'),
                StringComparison.OrdinalIgnoreCase);
        damage.Where = source == "image" ? Source.Image
            : Under(host, patchDir) ? Source.Patch
            : layerDirs.Any(dir => Under(host, dir)) ? Source.Mods
            : Source.GameFolder;
        var at = At.Match(error);
        if (damage.Where == Source.Image && size > 0 && at.Success &&
            long.TryParse(at.Groups[1].Value, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var offset))
        {
            damage.Percent = (int)Math.Min(100, offset * 100 / size);
        }
        return damage;
    }

    /// <summary>What happened and what to do, in the player's language.</summary>
    public string Body()
    {
        switch (Where)
        {
            case Source.Image:
                var text = Tr.T("The game stopped because it couldn't read this file from your game file (ISO or RVZ):") + "\n" + File +
                           "\n\n" + Tr.T("That part of the game file is damaged or missing.");
                if (Percent >= 0) text += " " + Tr.F("It is at %d%% of the file.", Percent);
                return text + " " + Tr.T("This usually means the download or copy didn't finish or got corrupted. The launcher can't repair it: download or copy the game file again, then choose the new one in the Game tab. Dolphin can check a copy (right-click the game > Properties > Verify).");
            case Source.Mods:
                return Tr.T("The game stopped because a file the mods made is missing or damaged:") + "\n" + File + "\n\n" +
                       Tr.T("It is made again from your mods at the next start. If it happens again, turn the mods off in the Mods tab.");
            case Source.Patch:
                return Tr.T("The game stopped because a file of the translation patch is missing or damaged:") + "\n" + File + "\n\n" +
                       Tr.T("Install the patch again in the Patch tab.");
            default:
                return Tr.T("The game stopped because one of the game's files is missing or damaged:") + "\n" + File + "\n\n" +
                       Tr.T("Extract the game again with Dolphin (right-click the game > Extract Entire Disc), or choose your ISO or RVZ in the Game tab.");
        }
    }
}
