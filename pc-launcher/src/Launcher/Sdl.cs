using System.Runtime.InteropServices;

namespace SB3Utage.Launcher;

/// <summary>
/// The gamepads, read with the game's own SDL3.dll (beside the launcher), so the Kontrol tab sees the pads, their types,
/// names and button names as the game does. Everything stays off when SDL3.dll can't be loaded (the tab then maps the
/// keyboard and keeps the gamepad map as it is).
/// </summary>
internal static class Sdl
{
    private const string Lib = "SDL3";
    private const uint InitGamepad = 0x00002000;

    public const int ButtonCount = 26, AxisCount = 6;
    public const int AxisLeftX = 0, AxisLeftY = 1, AxisRightX = 2, AxisRightY = 3, AxisLeftTrigger = 4, AxisRightTrigger = 5;
    public const int ButtonGuide = 5;

    [StructLayout(LayoutKind.Sequential)]
    private struct Guid16
    {
        public ulong Low, High;
    }

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    [return: MarshalAs(UnmanagedType.U1)]
    private static extern bool SDL_SetHint([MarshalAs(UnmanagedType.LPUTF8Str)] string name, [MarshalAs(UnmanagedType.LPUTF8Str)] string value);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    [return: MarshalAs(UnmanagedType.U1)]
    private static extern bool SDL_Init(uint flags);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_QuitSubSystem(uint flags);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetError();

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_free(IntPtr memory);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_SetGamepadEventsEnabled([MarshalAs(UnmanagedType.U1)] bool enabled);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_SetJoystickEventsEnabled([MarshalAs(UnmanagedType.U1)] bool enabled);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_UpdateGamepads();

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_FlushEvents(uint minType, uint maxType);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern int SDL_AddGamepadMappingsFromFile([MarshalAs(UnmanagedType.LPUTF8Str)] string file);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepads(out int count);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_OpenGamepad(uint id);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepadFromID(uint id);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    [return: MarshalAs(UnmanagedType.U1)]
    private static extern bool SDL_GetGamepadButton(IntPtr gamepad, int button);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern short SDL_GetGamepadAxis(IntPtr gamepad, int axis);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern int SDL_GetGamepadType(IntPtr gamepad);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepadName(IntPtr gamepad);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepadSerial(IntPtr gamepad);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern Guid16 SDL_GetGamepadGUIDForID(uint id);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern void SDL_GUIDToString(Guid16 guid, byte[] text, int size);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepadStringForButton(int button);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_GetGamepadStringForAxis(int axis);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern int SDL_GetGamepadButtonFromString([MarshalAs(UnmanagedType.LPUTF8Str)] string name);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern int SDL_GetGamepadAxisFromString([MarshalAs(UnmanagedType.LPUTF8Str)] string name);

    // The test pad (SB3UTAGE_TEST_PAD): an SDL virtual gamepad the launcher's checks press through a file.
    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint SDL_AttachVirtualJoystick(IntPtr desc);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr SDL_OpenJoystick(uint id);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    [return: MarshalAs(UnmanagedType.U1)]
    private static extern bool SDL_SetJoystickVirtualButton(IntPtr joystick, int button, [MarshalAs(UnmanagedType.U1)] bool down);

    [DllImport(Lib, CallingConvention = CallingConvention.Cdecl)]
    [return: MarshalAs(UnmanagedType.U1)]
    private static extern bool SDL_SetJoystickVirtualAxis(IntPtr joystick, int axis, short value);

    private static bool tried, ready;
    private static string? testPadFile;
    private static IntPtr testPad;
    private static DateTime testPadStamp;

    /// <summary>Why the gamepads can't be read ("" when they can).</summary>
    public static string Problem { get; private set; } = "";

    /// <summary>Starts SDL's gamepads once (with the game's own gamecontrollerdb.txt); false when SDL3.dll can't.</summary>
    public static bool Start(string dataDir)
    {
        if (tried) return ready;
        tried = true;
        try
        {
            SDL_SetHint("SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS", "1");
            if (!SDL_Init(InitGamepad))
            {
                Problem = Marshal.PtrToStringUTF8(SDL_GetError()) ?? "SDL_Init";
                return false;
            }
            // Polled by the tab's timer: no events pile up.
            SDL_SetGamepadEventsEnabled(false);
            SDL_SetJoystickEventsEnabled(false);
            var db = Path.Combine(dataDir, "gamecontrollerdb.txt");
            if (File.Exists(db)) SDL_AddGamepadMappingsFromFile(db);
            ready = true;
            testPadFile = Environment.GetEnvironmentVariable("SB3UTAGE_TEST_PAD");
            if (!string.IsNullOrEmpty(testPadFile)) AttachTestPad();
        }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException or BadImageFormatException)
        {
            Problem = e.Message;
        }
        return ready;
    }

    public static bool Ready => ready;

    /// <summary>A connected gamepad as SDL and aurora see it.</summary>
    internal sealed record Pad(uint Id, IntPtr Handle, string Name, int Type, string Guid, string Serial)
    {
        public ControllerMap.PadStyle Style => ControllerMap.StyleOf(Type);
    }

    private static readonly Dictionary<uint, Pad> Open = new();

    /// <summary>Updates the pads (and the test pad's file); the connected ones in SDL's order.</summary>
    public static List<Pad> Poll()
    {
        var list = new List<Pad>();
        if (!ready) return list;
        PollTestPad();
        SDL_UpdateGamepads();
        SDL_FlushEvents(0, 0xFFFF);
        var ids = SDL_GetGamepads(out var count);
        var seen = new HashSet<uint>();
        try
        {
            for (var i = 0; i < count; ++i)
            {
                var id = (uint)Marshal.ReadInt32(ids, i * 4);
                seen.Add(id);
                if (!Open.TryGetValue(id, out var pad))
                {
                    var handle = SDL_OpenGamepad(id);
                    if (handle == IntPtr.Zero) continue;
                    var text = new byte[33];
                    SDL_GUIDToString(SDL_GetGamepadGUIDForID(id), text, text.Length);
                    var guid = System.Text.Encoding.ASCII.GetString(text).TrimEnd('\0');
                    pad = new Pad(id, handle, Marshal.PtrToStringUTF8(SDL_GetGamepadName(handle)) ?? "Gamepad", SDL_GetGamepadType(handle), guid,
                        ControllerMap.NormalizeSerial(Marshal.PtrToStringUTF8(SDL_GetGamepadSerial(handle))));
                    Open[id] = pad;
                }
                list.Add(pad);
            }
        }
        finally
        {
            if (ids != IntPtr.Zero) SDL_free(ids);
        }
        foreach (var gone in Open.Keys.Where(k => !seen.Contains(k)).ToList()) Open.Remove(gone);
        return list;
    }

    public static bool Button(Pad pad, int button) => ready && SDL_GetGamepadButton(pad.Handle, button);

    public static short Axis(Pad pad, int axis) => ready ? SDL_GetGamepadAxis(pad.Handle, axis) : (short)0;

    /// <summary>gamepad_map's names: "a", "leftshoulder", "lefttrigger"...</summary>
    public static string ButtonName(int button) => ready ? Marshal.PtrToStringUTF8(SDL_GetGamepadStringForButton(button)) ?? "" : "";

    public static string AxisName(int axis) => ready ? Marshal.PtrToStringUTF8(SDL_GetGamepadStringForAxis(axis)) ?? "" : "";

    /// <summary>A gamepad_map source down now: a button by name, or a trigger past half way.</summary>
    public static bool SourceDown(Pad pad, string source, out byte analog)
    {
        analog = 0;
        if (!ready || source.Length == 0) return false;
        var button = SDL_GetGamepadButtonFromString(source);
        if (button >= 0)
        {
            var down = SDL_GetGamepadButton(pad.Handle, button);
            analog = down ? (byte)255 : (byte)0;
            return down;
        }
        var axis = SDL_GetGamepadAxisFromString(source);
        if (axis < 0) return false;
        var value = SDL_GetGamepadAxis(pad.Handle, axis);
        analog = (byte)Math.Clamp(value * 255 / 32767, 0, 255);
        return value >= 16384;
    }

    // --- the test pad ----------------------------------------------------------------------------------------

    private static void AttachTestPad()
    {
        // SDL_VirtualJoystickDesc (SDL 3.4, 136 bytes on 64-bit): version, type, ..., naxes, nbuttons, ..., name.
        var desc = Marshal.AllocHGlobal(136);
        for (var i = 0; i < 136; ++i) Marshal.WriteByte(desc, i, 0);
        Marshal.WriteInt32(desc, 0, 136);
        Marshal.WriteInt16(desc, 4, 1);            // SDL_JOYSTICK_TYPE_GAMEPAD
        // SB3UTAGE_TEST_PAD_ID=vvvv:pppp (hex USB ids) makes it another maker's pad, e.g. 054c:09cc a DualShock 4.
        var ids = (Environment.GetEnvironmentVariable("SB3UTAGE_TEST_PAD_ID") ?? "").Split(':');
        if (ids.Length == 2 && ushort.TryParse(ids[0], System.Globalization.NumberStyles.HexNumber, null, out var vendor)
            && ushort.TryParse(ids[1], System.Globalization.NumberStyles.HexNumber, null, out var product))
        {
            Marshal.WriteInt16(desc, 8, (short)vendor);
            Marshal.WriteInt16(desc, 10, (short)product);
        }
        Marshal.WriteInt16(desc, 12, AxisCount);
        Marshal.WriteInt16(desc, 14, ButtonCount);
        // The game's own test pad's name (pc_menu.cpp "vpad attach"): the same GUID, so a player's pad chosen here is it there.
        Marshal.WriteIntPtr(desc, 40, Marshal.StringToCoTaskMemUTF8("SB3Utage test pad"));
        testPad = SDL_OpenJoystick(SDL_AttachVirtualJoystick(desc));
    }

    /// <summary>The test pad's file: "btn NAME 1|0" and "axis NAME VALUE" lines (SDL names, -1..1), read when it changes.</summary>
    private static void PollTestPad()
    {
        if (testPad == IntPtr.Zero || testPadFile == null || !File.Exists(testPadFile)) return;
        var stamp = File.GetLastWriteTimeUtc(testPadFile);
        if (stamp == testPadStamp) return;
        testPadStamp = stamp;
        string[] lines;
        try
        {
            lines = File.ReadAllLines(testPadFile);
        }
        catch (IOException)
        {
            testPadStamp = default;
            return;
        }
        foreach (var line in lines)
        {
            var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length != 3) continue;
            if (parts[0] == "btn")
            {
                var button = SDL_GetGamepadButtonFromString(parts[1]);
                if (button >= 0) SDL_SetJoystickVirtualButton(testPad, button, parts[2] == "1");
            }
            else if (parts[0] == "axis" && float.TryParse(parts[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var value))
            {
                var axis = SDL_GetGamepadAxisFromString(parts[1]);
                if (axis >= 0) SDL_SetJoystickVirtualAxis(testPad, axis, (short)(Math.Clamp(value, -1f, 1f) * 32767));
            }
        }
    }
}
