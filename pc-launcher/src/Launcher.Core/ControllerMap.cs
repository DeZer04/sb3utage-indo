using System.Globalization;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// The Classic Controller the game reads, as the game's own F9 menu (Controls, pc_menu.cpp) sets it, so the launcher's
/// Kontrol tab and that menu write the same Config.toml: [input] gamepad_map (SDL button names, VirtualRemote's
/// "a=b,b=a,..." plus lstick= / rstick=; empty is the PC layout), [keyboard] (SDL key names, Keybinds), [input]
/// left_stick_* / right_stick_* (deadzone, sensitivity, invert), the players' gamepads in controller_ports.dat (aurora)
/// and the custom presets in controller_presets.txt ("name&lt;TAB&gt;gamepad_map&lt;TAB&gt;keys").
/// </summary>
public static class ControllerMap
{
    /// <summary>A Classic input: its gamepad_map key, its name on the Classic Controller, what it does, its Keybinds action.</summary>
    public sealed record Input(string Key, string Name, string What, int KeyAction);

    /// <summary>gamepad_map's buttons in VirtualRemote's order (HOME is left out: the game never gets it).</summary>
    public static readonly Input[] Inputs =
    {
        new("a", "A", "BASARA", 4), new("b", "B", "Jump", 5), new("x", "X", "Skill", 6), new("y", "Y", "Attack", 7),
        new("l", "L", "Guard", 8), new("r", "R", "Skill 3", 9), new("zl", "ZL", "Boost / Drive", 10), new("zr", "ZR", "固有奥義", 11),
        new("plus", "+", "START", 12), new("minus", "-", "SELECT", 13),
        new("up", "D-pad Up", "", 0), new("down", "D-pad Down", "", 1), new("left", "D-pad Left", "", 2), new("right", "D-pad Right", "", 3),
    };

    /// <summary>The keyboard's stick keys (keyboard only: a gamepad's sticks are whole sticks).</summary>
    public static readonly (int Action, string Name)[] StickKeys =
    {
        (15, "L Stick Up"), (16, "L Stick Down"), (17, "L Stick Left"), (18, "L Stick Right"),
        (19, "R Stick Up"), (20, "R Stick Down"), (21, "R Stick Left"), (22, "R Stick Right"),
    };

    /// <summary>Keybinds' actions: their [keyboard] keys and default keys (keybinds.cpp).</summary>
    public static readonly string[] KeyConfigNames =
    {
        "up", "down", "left", "right", "classic_a", "classic_b", "classic_x", "classic_y", "classic_l", "classic_r",
        "classic_zl", "classic_zr", "plus", "minus", "classic_home", "lstick_up", "lstick_down", "lstick_left",
        "lstick_right", "rstick_up", "rstick_down", "rstick_left", "rstick_right",
    };

    public static readonly string[] DefaultKeys =
    {
        "Up", "Down", "Left", "Right", "X,Space", "Z,Left Shift", "V", "C,Left Ctrl", "Q", "E", "1", "3",
        "Return,Escape", "-,Tab", "H", "W", "S", "A", "D", "I", "K", "J", "L",
    };

    public const int ActionCount = 23, KeysPerAction = 2;

    /// <summary>
    /// The presets: the PC layout (what an empty map plays: aurora's PAD, Classic A on the right face button, guard on
    /// LT), the PS3 one (SB3 on the PS3 and the Android app: guard on L1, boost on L2) and the Nintendo one (A and B
    /// where the Xbox labels have them).
    /// </summary>
    public const string PresetXbox = "a=b,b=a,x=y,y=x,l=lefttrigger,r=righttrigger,zl=leftshoulder,zr=rightshoulder,"
                                     + "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";
    public const string PresetPlayStation = "a=b,b=a,x=y,y=x,l=leftshoulder,r=rightshoulder,zl=lefttrigger,zr=righttrigger,"
                                            + "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";
    public const string PresetNintendo = "a=a,b=b,x=x,y=y,l=leftshoulder,r=rightshoulder,zl=lefttrigger,zr=righttrigger,"
                                         + "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";

    // --- the gamepad's buttons -----------------------------------------------------------------------------------

    public sealed class PadMap
    {
        /// <summary>Per Inputs row: an SDL button or trigger name, "" when it isn't on the gamepad.</summary>
        public readonly string[] Source = new string[Inputs.Length];
        public string Home = "guide";
        /// <summary>Which gamepad stick plays the Classic left / right stick: 0 the left, 1 the right, -1 none.</summary>
        public readonly int[] Stick = { 0, 1 };

        public PadMap()
        {
            for (var i = 0; i < Source.Length; ++i) Source[i] = "";
        }

        public PadMap Clone()
        {
            var copy = new PadMap { Home = Home };
            Array.Copy(Source, copy.Source, Source.Length);
            Array.Copy(Stick, copy.Stick, Stick.Length);
            return copy;
        }

        public bool SameAs(PadMap other) => Format(this) == Format(other);
    }

    /// <summary>A gamepad_map as pc_menu.cpp's ParsePadMap reads it: empty is the PC layout.</summary>
    public static PadMap Parse(string? text)
    {
        var map = new PadMap();
        var use = string.IsNullOrEmpty(text) ? PresetXbox : text;
        var named = new HashSet<string>(StringComparer.Ordinal);
        foreach (var entry in use.Split(','))
        {
            var eq = entry.IndexOf('=');
            if (eq < 0) continue;
            var key = entry[..eq].Trim();
            var value = entry[(eq + 1)..].Trim();
            if (key is "lstick" or "rstick")
            {
                map.Stick[key == "lstick" ? 0 : 1] = value == "leftstick" ? 0 : value == "rightstick" ? 1 : -1;
            }
            else if (key == "home")
            {
                map.Home = value;
            }
            else
            {
                for (var i = 0; i < Inputs.Length; ++i)
                {
                    if (key != Inputs[i].Key) continue;
                    map.Source[i] = value;
                    named.Add(key);
                }
            }
        }
        // A map names every button it has; the rest are not on the gamepad.
        if (!string.IsNullOrEmpty(text))
        {
            for (var i = 0; i < Inputs.Length; ++i) if (!named.Contains(Inputs[i].Key)) map.Source[i] = "";
        }
        return map;
    }

    /// <summary>pc_menu.cpp's FormatPadMap: never "" (that would be the PC layout).</summary>
    public static string Format(PadMap map)
    {
        var parts = new List<string>();
        for (var i = 0; i < Inputs.Length; ++i)
        {
            if (map.Source[i].Length > 0) parts.Add(Inputs[i].Key + "=" + map.Source[i]);
        }
        if (map.Home.Length > 0) parts.Add("home=" + map.Home);
        string[] stickNames = { "leftstick", "rightstick" };
        for (var s = 0; s < 2; ++s)
        {
            if (map.Stick[s] == s) continue;
            parts.Add((s == 0 ? "lstick=" : "rstick=") + (map.Stick[s] < 0 ? "none" : stickNames[map.Stick[s]]));
        }
        return parts.Count == 0 ? "none=none" : string.Join(",", parts);
    }

    /// <summary>Rows that share a gamepad input: (row, other row, the input).</summary>
    public static List<(int First, int Second, string Source)> Conflicts(PadMap map)
    {
        var found = new List<(int, int, string)>();
        for (var i = 0; i < Inputs.Length; ++i)
        {
            if (map.Source[i].Length == 0) continue;
            for (var j = i + 1; j < Inputs.Length; ++j)
            {
                if (map.Source[j] == map.Source[i]) found.Add((i, j, map.Source[i]));
            }
        }
        return found;
    }

    // --- the keyboard --------------------------------------------------------------------------------------------

    public sealed class Keyboard
    {
        /// <summary>Per Keybinds action: up to two SDL key names.</summary>
        public readonly List<string>[] Keys = new List<string>[ActionCount];

        public Keyboard()
        {
            for (var i = 0; i < ActionCount; ++i) Keys[i] = ParseKeys(DefaultKeys[i]);
        }

        public Keyboard Clone()
        {
            var copy = new Keyboard();
            for (var i = 0; i < ActionCount; ++i) copy.Keys[i] = new List<string>(Keys[i]);
            return copy;
        }

        /// <summary>Config.toml [keyboard] as Keybinds loads it: a missing or empty key is the default, "None" nothing.</summary>
        public static Keyboard Read(ConfigToml? config)
        {
            var keyboard = new Keyboard();
            if (config == null) return keyboard;
            for (var i = 0; i < ActionCount; ++i)
            {
                var saved = config.GetString("keyboard", KeyConfigNames[i]);
                if (!string.IsNullOrEmpty(saved)) keyboard.Keys[i] = ParseKeys(saved);
            }
            return keyboard;
        }

        /// <summary>The [keyboard] value Keybinds writes: the names joined with ",", "None" when unbound.</summary>
        public string Value(int action) => Keys[action].Count == 0 ? "None" : string.Join(",", Keys[action]);

        /// <summary>Writes the actions that differ from what Config.toml holds.</summary>
        public int Write(ConfigToml config)
        {
            var saved = Read(config);
            var written = 0;
            for (var i = 0; i < ActionCount; ++i)
            {
                if (Value(i) == saved.Value(i)) continue;
                config.Set("keyboard", KeyConfigNames[i], ConfigToml.Quote(Value(i)));
                ++written;
            }
            return written;
        }

        /// <summary>
        /// Keybinds::Bind: the key leaves every other action (returned: the last one it left, else -1) and takes
        /// `slot` of this one (or is added after its keys).
        /// </summary>
        public int Bind(int action, int slot, string name)
        {
            var moved = -1;
            for (var other = 0; other < ActionCount; ++other)
            {
                if (other != action && Keys[other].RemoveAll(k => string.Equals(k, name, StringComparison.OrdinalIgnoreCase)) > 0) moved = other;
            }
            var keys = Keys[action];
            if (!keys.Any(k => string.Equals(k, name, StringComparison.OrdinalIgnoreCase)))
            {
                if (slot < keys.Count) keys[slot] = name;
                else keys.Add(name);
            }
            return moved;
        }

        /// <summary>The PC menu's Change: the pressed key alone.</summary>
        public int BindOnly(int action, string name)
        {
            var moved = Bind(action, 0, name);
            Keys[action].RemoveAll(k => !string.Equals(k, name, StringComparison.OrdinalIgnoreCase));
            return moved;
        }

        public void Clear(int action) => Keys[action].Clear();

        public void Reset(int action) => Keys[action] = ParseKeys(DefaultKeys[action]);

        public void ResetAll()
        {
            for (var i = 0; i < ActionCount; ++i) Reset(i);
        }

        /// <summary>A preset's keys, as pc_menu.cpp's KeysText: "0=Up;1=Down;...;4=X,Space;...".</summary>
        public string Text()
        {
            var text = new StringBuilder();
            for (var i = 0; i < ActionCount; ++i) text.Append(i.ToString(CultureInfo.InvariantCulture)).Append('=').Append(string.Join(",", Keys[i])).Append(';');
            return text.ToString();
        }

        /// <summary>A preset's keys back (pc_menu.cpp's ApplyKeysText): the actions it names take its keys.</summary>
        public void ApplyText(string text)
        {
            foreach (var entry in text.Split(';'))
            {
                var eq = entry.IndexOf('=');
                if (eq < 0 || !int.TryParse(entry[..eq], NumberStyles.Integer, CultureInfo.InvariantCulture, out var action)) continue;
                if (action < 0 || action >= ActionCount) continue;
                Keys[action] = ParseKeys(entry[(eq + 1)..]).Take(KeysPerAction).ToList();
            }
        }
    }

    /// <summary>
    /// A [keyboard] value's keys as Keybinds' Parse reads them: comma separated SDL names, where a name may itself end
    /// in a comma ("," or "Keypad ,"); unknown names and "None" are left out; at most two.
    /// </summary>
    public static List<string> ParseKeys(string text)
    {
        var keys = new List<string>();
        var start = 0;
        while (start < text.Length)
        {
            var comma = text.IndexOf(',', start);
            var next = comma < 0 ? text.Length : comma + 1;
            var code = 0;
            if (comma >= 0)
            {
                code = KeyNames.Code(text.Substring(start, comma + 1 - start));
                if (code != 0 && next < text.Length && text[next] == ',') ++next;
            }
            if (code == 0) code = KeyNames.Code(comma < 0 ? text[start..] : text[start..comma]);
            if (code != 0) keys.Add(KeyNames.Name(code));
            start = next;
        }
        return keys.Distinct(StringComparer.OrdinalIgnoreCase).Take(KeysPerAction).ToList();
    }

    // --- the sticks ----------------------------------------------------------------------------------------------

    public sealed class Stick
    {
        /// <summary>Percent, -1: the PAD's own (8000 of 32767, about 24 %).</summary>
        public int Deadzone = -1;
        public int Sensitivity = 100;
        public bool InvertX, InvertY;

        public Stick Clone() => (Stick)MemberwiseClone();
        public bool IsDefault => Deadzone < 0 && Sensitivity == 100 && !InvertX && !InvertY;
        public bool SameAs(Stick o) => Deadzone == o.Deadzone && Sensitivity == o.Sensitivity && InvertX == o.InvertX && InvertY == o.InvertY;
    }

    public const int PadDeadzonePercent = 24, MaxDeadzone = 50, MinSensitivity = 25, MaxSensitivity = 300;

    private static string StickPrefix(int stick) => stick == 0 ? "left_stick_" : "right_stick_";

    /// <summary>[input] left_stick_* / right_stick_* as runtime_config.h reads them (out-of-range values are the default).</summary>
    public static Stick ReadStick(ConfigToml? config, int stick)
    {
        var s = new Stick();
        if (config == null) return s;
        var prefix = StickPrefix(stick);
        if (int.TryParse(config.GetRaw("input", prefix + "deadzone"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var dead) && dead is >= 0 and <= 90) s.Deadzone = dead;
        if (int.TryParse(config.GetRaw("input", prefix + "sensitivity"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var sens) && sens is >= 25 and <= 300) s.Sensitivity = sens;
        s.InvertX = config.GetBool("input", prefix + "invert_x") ?? false;
        s.InvertY = config.GetBool("input", prefix + "invert_y") ?? false;
        return s;
    }

    /// <summary>The four keys, as the PC menu writes them (-1 deadzone: the PAD's own).</summary>
    public static void WriteStick(ConfigToml config, int stick, Stick s)
    {
        var prefix = StickPrefix(stick);
        config.Set("input", prefix + "deadzone", s.Deadzone.ToString(CultureInfo.InvariantCulture));
        config.Set("input", prefix + "sensitivity", s.Sensitivity.ToString(CultureInfo.InvariantCulture));
        config.Set("input", prefix + "invert_x", ConfigToml.Bool(s.InvertX));
        config.Set("input", prefix + "invert_y", ConfigToml.Bool(s.InvertY));
    }

    /// <summary>
    /// virtual_remote.cpp's TunedStick: a stick (SDL axes, y down) as the game gets it, -1..1 with +y up: nothing inside
    /// the deadzone, the rest stretched over the whole way out, times the sensitivity, on the unit circle, axes turned.
    /// </summary>
    public static (float X, float Y) Tune(short rawX, short rawY, Stick t)
    {
        var x = Math.Clamp(rawX / 32767f, -1f, 1f);
        var y = Math.Clamp(-rawY / 32767f, -1f, 1f);
        var dead = t.Deadzone < 0 ? 8000f / 32767f : Math.Clamp(t.Deadzone, 0, 90) / 100f;
        var mag = MathF.Sqrt(x * x + y * y);
        if (mag <= dead || mag <= 0f) return (0f, 0f);
        var scaled = Math.Min(1f, (Math.Min(mag, 1f) - dead) / Math.Max(0.01f, 1f - dead) * (Math.Clamp(t.Sensitivity, 25, 300) / 100f));
        x = x / mag * scaled;
        y = y / mag * scaled;
        return (t.InvertX ? -x : x, t.InvertY ? -y : y);
    }

    // --- Config.toml as a whole ----------------------------------------------------------------------------------

    /// <summary>Everything the Kontrol tab sets, read from / written to Config.toml.</summary>
    public sealed class Settings
    {
        public PadMap Pad = Parse("");
        /// <summary>gamepad_map is set (else the PC layout through aurora's PAD, as an empty gamepad_map).</summary>
        public bool PadCustom;
        public Keyboard Keys = new();
        public readonly Stick[] Sticks = { new(), new() };

        public static Settings Read(ConfigToml? config)
        {
            var s = new Settings();
            var map = config?.GetString("input", "gamepad_map") ?? "";
            s.PadCustom = map.Length > 0;
            s.Pad = Parse(map);
            s.Keys = Keyboard.Read(config);
            s.Sticks[0] = ReadStick(config, 0);
            s.Sticks[1] = ReadStick(config, 1);
            return s;
        }

        public Settings Clone()
        {
            var copy = new Settings { Pad = Pad.Clone(), PadCustom = PadCustom, Keys = Keys.Clone() };
            copy.Sticks[0] = Sticks[0].Clone();
            copy.Sticks[1] = Sticks[1].Clone();
            return copy;
        }

        /// <summary>The gamepad_map value: "" for the PC layout.</summary>
        public string MapText => PadCustom ? Format(Pad) : "";

        /// <summary>Writes what differs from what `config` holds; true when anything was written.</summary>
        public bool Write(ConfigToml config)
        {
            var saved = Read(config);
            var changed = false;
            if (MapText != saved.MapText)
            {
                config.Set("input", "gamepad_map", ConfigToml.Quote(MapText));
                changed = true;
            }
            changed |= Keys.Write(config) > 0;
            for (var s = 0; s < 2; ++s)
            {
                if (Sticks[s].SameAs(saved.Sticks[s])) continue;
                WriteStick(config, s, Sticks[s]);
                changed = true;
            }
            return changed;
        }
    }

    // --- custom presets ------------------------------------------------------------------------------------------

    public sealed record Preset(string Name, string Map, string Keys);

    public static string PresetsPath(string dataDir) => Path.Combine(dataDir, "controller_presets.txt");

    /// <summary>controller_presets.txt: one "name&lt;TAB&gt;gamepad_map&lt;TAB&gt;keys" a line (the PC menu's too).</summary>
    public static List<Preset> ReadPresets(string path)
    {
        var list = new List<Preset>();
        if (!File.Exists(path)) return list;
        foreach (var line in File.ReadAllLines(path, Encoding.UTF8))
        {
            var parts = line.Split('\t');
            if (parts.Length < 2 || parts[0].Trim().Length == 0) continue;
            list.Add(new Preset(parts[0], parts[1].Trim(), parts.Length > 2 ? parts[2].Trim() : ""));
        }
        return list;
    }

    public static void WritePresets(string path, IEnumerable<Preset> presets)
    {
        var text = new StringBuilder();
        foreach (var p in presets) text.Append(p.Name).Append('\t').Append(p.Map).Append('\t').Append(p.Keys).Append('\n');
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        ConfigToml.WriteAllText(path, text.ToString());
    }

    /// <summary>A preset's name as the file can hold it (no tabs or line breaks, at most 47 characters as the PC menu's).</summary>
    public static string CleanPresetName(string name)
    {
        var clean = new string(name.Where(c => c != '\t' && c != '\r' && c != '\n').ToArray()).Trim();
        return clean.Length > 47 ? clean[..47] : clean;
    }

    // --- the gamepad's names -------------------------------------------------------------------------------------

    public enum PadStyle { Xbox, PlayStation, Nintendo }

    /// <summary>SDL_GamepadType to the names printed on the pad.</summary>
    public static PadStyle StyleOf(int sdlGamepadType) => sdlGamepadType switch
    {
        4 or 5 or 6 => PadStyle.PlayStation,          // PS3, PS4, PS5
        7 or 8 or 9 or 10 => PadStyle.Nintendo,       // Switch Pro, Joy-Con left / right / pair
        _ => PadStyle.Xbox,
    };

    public static string StyleName(PadStyle style) => style switch
    {
        PadStyle.PlayStation => "PlayStation",
        PadStyle.Nintendo => "Nintendo",
        _ => "Xbox",
    };

    private static readonly Dictionary<string, string[]> SourceNames = new(StringComparer.Ordinal)
    {
        // Xbox, PlayStation, Nintendo
        ["a"] = new[] { "A (bottom)", "✕ Cross (bottom)", "B (bottom)" },
        ["b"] = new[] { "B (right)", "○ Circle (right)", "A (right)" },
        ["x"] = new[] { "X (left)", "□ Square (left)", "Y (left)" },
        ["y"] = new[] { "Y (top)", "△ Triangle (top)", "X (top)" },
        ["leftshoulder"] = new[] { "LB", "L1", "L" },
        ["rightshoulder"] = new[] { "RB", "R1", "R" },
        ["lefttrigger"] = new[] { "LT", "L2", "ZL" },
        ["righttrigger"] = new[] { "RT", "R2", "ZR" },
        ["back"] = new[] { "View / Back", "Share / Create", "-" },
        ["start"] = new[] { "Menu / Start", "Options", "+" },
        ["guide"] = new[] { "Xbox", "PS", "Home" },
        ["leftstick"] = new[] { "LS (press)", "L3", "Left stick press" },
        ["rightstick"] = new[] { "RS (press)", "R3", "Right stick press" },
        ["dpup"] = new[] { "D-pad Up", "D-pad Up", "D-pad Up" },
        ["dpdown"] = new[] { "D-pad Down", "D-pad Down", "D-pad Down" },
        ["dpleft"] = new[] { "D-pad Left", "D-pad Left", "D-pad Left" },
        ["dpright"] = new[] { "D-pad Right", "D-pad Right", "D-pad Right" },
        ["misc1"] = new[] { "Share", "Mic", "Capture" },
    };

    /// <summary>A gamepad input's name as this pad's maker prints it (the SDL name for anything else).</summary>
    public static string SourceLabel(string source, PadStyle style)
    {
        if (source.Length == 0) return Tr.T("Not on the gamepad");
        if (!SourceNames.TryGetValue(source, out var names)) return source;
        return Tr.T(names[style == PadStyle.PlayStation ? 1 : style == PadStyle.Nintendo ? 2 : 0]);
    }

    /// <summary>Keys for display: "X / Space", or a dash when none.</summary>
    public static string KeysLabel(IReadOnlyList<string> keys) => keys.Count == 0 ? "—" : string.Join(" / ", keys);

    // --- the players' gamepads (aurora's controller_ports.dat) ----------------------------------------------------

    public enum PortState : byte { Unset = 0, None = 1, Controller = 2 }

    public sealed class Port
    {
        public PortState State;
        public string Guid = "", Serial = "";
    }

    public const int PortCount = 4;

    public static string PortsPath(string dataDir) => Path.Combine(dataDir, "controller_ports.dat");

    /// <summary>aurora's file: "CPRT", u32 version 2, four { u8 state, u32 length + GUID, u32 length + serial }.</summary>
    public static Port[] ReadPorts(string path)
    {
        var ports = Enumerable.Range(0, PortCount).Select(_ => new Port()).ToArray();
        try
        {
            if (!File.Exists(path)) return ports;
            using var reader = new BinaryReader(File.OpenRead(path), Encoding.UTF8);
            if (Encoding.ASCII.GetString(reader.ReadBytes(4)) != "CPRT" || reader.ReadUInt32() != 2) return ports;
            var read = new Port[PortCount];
            for (var i = 0; i < PortCount; ++i)
            {
                var state = reader.ReadByte();
                if (state > 2) return ports;
                read[i] = new Port { State = (PortState)state, Guid = ReadString(reader), Serial = ReadString(reader) };
            }
            return read;
        }
        catch (Exception e) when (e is IOException or EndOfStreamException or UnauthorizedAccessException or InvalidDataException)
        {
            return ports;
        }
    }

    private static string ReadString(BinaryReader reader)
    {
        var length = reader.ReadUInt32();
        if (length > 256) throw new InvalidDataException("controller_ports.dat: a string too long");
        return Encoding.UTF8.GetString(reader.ReadBytes((int)length));
    }

    public static void WritePorts(string path, Port[] ports)
    {
        using var memory = new MemoryStream();
        using (var writer = new BinaryWriter(memory, Encoding.UTF8, leaveOpen: true))
        {
            writer.Write(Encoding.ASCII.GetBytes("CPRT"));
            writer.Write(2u);
            for (var i = 0; i < PortCount; ++i)
            {
                var port = i < ports.Length ? ports[i] : new Port();
                writer.Write((byte)port.State);
                foreach (var text in new[] { port.Guid, port.Serial })
                {
                    var bytes = Encoding.UTF8.GetBytes(text);
                    writer.Write((uint)Math.Min(bytes.Length, 256));
                    writer.Write(bytes, 0, Math.Min(bytes.Length, 256));
                }
            }
        }
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllBytes(path, memory.ToArray());
    }

    /// <summary>aurora's normalize_serial: lower case, without ':' and '-'.</summary>
    public static string NormalizeSerial(string? serial) =>
        serial == null ? "" : new string(serial.Where(c => c != ':' && c != '-').Select(char.ToLowerInvariant).ToArray());
}
