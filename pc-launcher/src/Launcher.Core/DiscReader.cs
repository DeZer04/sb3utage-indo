using System.Runtime.InteropServices;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// The player's ISO or RVZ read in place through basara_disc.dll (pc-launcher/native/basara_disc_c.cpp over
/// runtime/disc/disc_extract.cpp, the reader the game and the Android app use): its game ID, and the original
/// game's files for the patch installer.
/// </summary>
public sealed class DiscReader : IDisposable
{
    private const string Library = "basara_disc";
    private IntPtr handle;

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    private static extern int bd_read_header(string path, byte[] header, byte[] message, int messageSize);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    private static extern IntPtr bd_open(string path, byte[] message, int messageSize);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    private static extern long bd_file_size(IntPtr game, byte[] path);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    private static extern int bd_read_file(IntPtr game, byte[] path, byte[] output, long size, byte[] message, int messageSize);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    private static extern void bd_close(IntPtr game);

    private DiscReader(IntPtr handle) => this.handle = handle;

    /// <summary>The disc's first 8 bytes (game ID and revision); thrown with why when it can't be read as a disc.</summary>
    public static byte[] ReadHeader(string path)
    {
        var header = new byte[8];
        var message = new byte[1024];
        if (Call(() => bd_read_header(path, header, message, message.Length)) == 0) throw new PatchException(Text(message));
        return header;
    }

    /// <summary>The game in the image at `path`, read in place until disposed; thrown as ReadHeader.</summary>
    public static DiscReader Open(string path)
    {
        var message = new byte[1024];
        var game = Call(() => bd_open(path, message, message.Length));
        if (game == IntPtr.Zero) throw new PatchException(Text(message));
        return new DiscReader(game);
    }

    /// <summary>The disc's file at `path` ("files/nativeWii/..."), whole, or null when the game has none. Any thread.</summary>
    public byte[]? ReadFile(string path)
    {
        var game = handle;
        if (game == IntPtr.Zero) throw new ObjectDisposedException(nameof(DiscReader));
        var name = Utf8(path);
        var size = bd_file_size(game, name);
        if (size < 0) return null;
        if (size > Array.MaxLength) throw new PatchException(path + ": too large");
        var bytes = new byte[size];
        var message = new byte[1024];
        if (bd_read_file(game, name, bytes, size, message, message.Length) == 0) throw new PatchException(Text(message));
        return bytes;
    }

    public void Dispose()
    {
        var game = Interlocked.Exchange(ref handle, IntPtr.Zero);
        if (game != IntPtr.Zero) bd_close(game);
    }

    private static T Call<T>(Func<T> call)
    {
        try
        {
            return call();
        }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException or BadImageFormatException)
        {
            throw new PatchException(Tr.T("The disc reader (basara_disc.dll) is missing or broken. Download the launcher again.")
                + " (" + e.Message + ")");
        }
    }

    private static byte[] Utf8(string text)
    {
        var bytes = new byte[Encoding.UTF8.GetByteCount(text) + 1];
        Encoding.UTF8.GetBytes(text, 0, text.Length, bytes, 0);
        return bytes;
    }

    /// <summary>The reader's message (English, maybe with a trace code " [D535 @0x...]"), translated where known.</summary>
    private static string Text(byte[] message)
    {
        var length = Array.IndexOf(message, (byte)0);
        var text = Encoding.UTF8.GetString(message, 0, length < 0 ? message.Length : length);
        var code = text.IndexOf(" [D", StringComparison.Ordinal);
        return code < 0 ? Tr.T(text) : Tr.T(text[..code]) + text[code..];
    }
}
