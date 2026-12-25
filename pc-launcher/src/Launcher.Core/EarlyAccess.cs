using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace SB3Utage.Launcher;

/// <summary>
/// A member's early access code (the Android app's ModLibrary.earlyKey) and the number this install goes by, so the
/// library can count the devices a code is used on. The number is random and says nothing about the PC or its user.
/// Both are sealed with Windows' DPAPI for the Windows account that entered them: a copy of the folder on another PC
/// holds neither, and starts as a new device.
/// </summary>
public sealed class EarlyAccess
{
    private sealed class Data
    {
        [JsonPropertyName("code")] public string? Code { get; set; }
        [JsonPropertyName("device")] public string? Device { get; set; }
    }

    private static readonly byte[] Purpose = Encoding.ASCII.GetBytes("sb3utage/early-access/1");
    private readonly string file;
    private readonly object gate = new();
    private Data? data;

    public EarlyAccess(string file) => this.file = file;

    /// <summary>The member's code (SB3-XXXXX-XXXXX-XXXXX), or null; a membership code that an older launcher kept is none.</summary>
    public string? Code
    {
        get
        {
            lock (gate) return Read().Code is { } code && !IsMembershipCode(code) ? code : null;
        }
    }

    /// <summary>An older launcher kept a membership code as if it were the app's: it is never sent, and the page says why.</summary>
    public bool HasMembershipCode
    {
        get
        {
            lock (gate) return Read().Code is { } code && IsMembershipCode(code);
        }
    }

    /// <summary>A membership code (SBM-XXXXX-XXXXX-XXXXX), whole or in part: the website takes it, and makes the app's code after that.</summary>
    public static bool IsMembershipCode(string code) =>
        Regex.Replace(code, "[^0-9A-Za-z]", "").StartsWith("SBM", StringComparison.OrdinalIgnoreCase);

    public static string MembershipCodeHint => Tr.T("This is a membership code. Enter it on the Membership page of the website, then make an app code (it starts with SB3-) there.");

    /// <summary>This install's number; made and kept the first time it is asked for. Thrown when it can't be kept.</summary>
    public string Device
    {
        get
        {
            lock (gate)
            {
                if (Read().Device == null) data = null;  // another launcher window may have made it meanwhile
                var d = Read();
                if (d.Device == null) Write(new Data { Code = d.Code, Device = Guid.NewGuid().ToString() });
                return data!.Device!;
            }
        }
    }

    /// <summary>`code` null: no early access any more (the number stays). False: it can't be a code, or it is the website's (IsMembershipCode).</summary>
    public bool SetCode(string? code)
    {
        if (code != null && (IsMembershipCode(code) || !Regex.IsMatch(code, "^[0-9A-Za-z -]{15,40}$"))) return false;
        lock (gate) Write(new Data { Code = code?.Replace(" ", ""), Device = Read().Device });
        return true;
    }

    private Data Read()
    {
        if (data != null) return data;
        try
        {
            if (File.Exists(file)) data = JsonSerializer.Deserialize<Data>(Dpapi(File.ReadAllBytes(file), seal: false));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or CryptographicException or JsonException)
        {
            // another PC's or another Windows account's file, or a damaged one: as if there were none
        }
        return data ??= new Data();
    }

    private void Write(Data now)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        var part = file + ".tmp";
        File.WriteAllBytes(part, Dpapi(JsonSerializer.SerializeToUtf8Bytes(now), seal: true));
        File.Move(part, file, overwrite: true);
        data = now;
    }

    // --- DPAPI (crypt32) ---------------------------------------------------------------------------------

    [StructLayout(LayoutKind.Sequential)]
    private struct Blob
    {
        public int Size;
        public IntPtr Data;
    }

    private const int NoUi = 1;  // CRYPTPROTECT_UI_FORBIDDEN

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptProtectData(ref Blob input, string? description, ref Blob entropy, IntPtr reserved, IntPtr prompt, int flags, out Blob output);

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptUnprotectData(ref Blob input, IntPtr description, ref Blob entropy, IntPtr reserved, IntPtr prompt, int flags, out Blob output);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);

    private static byte[] Dpapi(byte[] bytes, bool seal)
    {
        var input = GCHandle.Alloc(bytes, GCHandleType.Pinned);
        var extra = GCHandle.Alloc(Purpose, GCHandleType.Pinned);
        try
        {
            var from = new Blob { Size = bytes.Length, Data = input.AddrOfPinnedObject() };
            var entropy = new Blob { Size = Purpose.Length, Data = extra.AddrOfPinnedObject() };
            Blob to;
            var done = seal ? CryptProtectData(ref from, null, ref entropy, IntPtr.Zero, IntPtr.Zero, NoUi, out to)
                : CryptUnprotectData(ref from, IntPtr.Zero, ref entropy, IntPtr.Zero, IntPtr.Zero, NoUi, out to);
            if (!done)
            {
                var why = new CryptographicException(Marshal.GetLastWin32Error());
                if (seal) throw new IOException(why.Message, why);  // can't be kept: said as a write that failed
                throw why;
            }
            try
            {
                var result = new byte[to.Size];
                Marshal.Copy(to.Data, result, 0, to.Size);
                return result;
            }
            finally
            {
                LocalFree(to.Data);
            }
        }
        finally
        {
            input.Free();
            extra.Free();
        }
    }
}
