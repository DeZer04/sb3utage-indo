namespace SB3Utage.Launcher;

/// <summary>
/// The player's game as the PC runtime finds and checks it (runtime/src/game_folder.cpp Find/Problem): an
/// ISO or RVZ read in place, or a folder Dolphin's Extract Entire Disc made (files/ and sys/fst.bin, maybe
/// in a DATA folder), and only the Japanese disc S3HJ08.
/// </summary>
public static class GameData
{
    public const string GameId = "S3HJ08";

    /// <summary>The names the runtime looks for beside the program before Config.toml (pc/release: also the file).</summary>
    public static readonly string[] BesideNames = { "game", "game.iso", "game.rvz" };

    public static bool IsExtractedDisc(string path) =>
        Directory.Exists(Path.Combine(path, "files")) && File.Exists(Path.Combine(path, "sys", "fst.bin"));

    /// <summary>What the runtime would read for `path`: the file itself, the folder, its DATA folder; null when neither.</summary>
    public static string? Find(string? path)
    {
        if (string.IsNullOrEmpty(path)) return null;
        if (File.Exists(path)) return path;
        if (IsExtractedDisc(path)) return path;
        var data = Path.Combine(path, "DATA");
        return IsExtractedDisc(data) ? data : null;
    }

    public static bool IsImage(string root) => File.Exists(root);

    /// <summary>Why the game at `root` (Find's answer) can't be played, or null when it can.</summary>
    public static string? Problem(string root)
    {
        if (File.Exists(root))
        {
            byte[] header;
            try
            {
                header = DiscReader.ReadHeader(root);
            }
            catch (PatchException e)
            {
                return e.Message;
            }
            return HeaderProblem(header);
        }
        if (!IsExtractedDisc(root))
        {
            return Tr.T("That folder isn't an extracted game: it needs the files and sys folders Dolphin's Extract Entire Disc makes.");
        }
        var boot = new byte[8];
        try
        {
            using var stream = File.OpenRead(Path.Combine(root, "sys", "boot.bin"));
            if (stream.ReadAtLeast(boot, boot.Length, throwOnEndOfStream: false) < boot.Length)
            {
                return Tr.T("That folder has no sys/boot.bin, so the game can't be identified.");
            }
        }
        catch (IOException)
        {
            return Tr.T("That folder has no sys/boot.bin, so the game can't be identified.");
        }
        catch (UnauthorizedAccessException)
        {
            return Tr.T("That folder has no sys/boot.bin, so the game can't be identified.");
        }
        return HeaderProblem(boot);
    }

    /// <summary>The first 8 bytes of the disc name the game (6 characters) and its revision.</summary>
    public static string? HeaderProblem(byte[] header)
    {
        var id = System.Text.Encoding.ASCII.GetString(header, 0, 6);
        if (id != GameId)
        {
            return Tr.F("That is %s, not Sengoku Basara 3 Utage (S3HJ08). This port runs only the Japanese disc.", id.Trim('\0', ' '));
        }
        return null;
    }

    /// <summary>The original game's files for the patch installer: from the ISO/RVZ in place, or the extracted folder.</summary>
    public static IGameFiles OpenFiles(string root) =>
        File.Exists(root) ? new ImageFiles(DiscReader.Open(root)) : new FolderFiles(root);

    private sealed class ImageFiles : IGameFiles
    {
        private readonly DiscReader disc;
        public ImageFiles(DiscReader disc) => this.disc = disc;
        public byte[]? Read(string path) => disc.ReadFile(path);
        public void Dispose() => disc.Dispose();
    }

    private sealed class FolderFiles : IGameFiles
    {
        private readonly string root;
        public FolderFiles(string root) => this.root = root;

        public byte[]? Read(string path)
        {
            var file = Path.Combine(root, path.Replace('/', Path.DirectorySeparatorChar));
            return File.Exists(file) ? File.ReadAllBytes(file) : null;
        }

        public void Dispose() { }
    }
}

/// <summary>The original disc's files by their disc path ("files/nativeWii/..."); null when the game has none.</summary>
public interface IGameFiles : IDisposable
{
    byte[]? Read(string path);
}
