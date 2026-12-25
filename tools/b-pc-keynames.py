"""Writes pc-launcher/src/Launcher.Core/KeyNames.cs from SDL 3's tables (scancode names, Windows scan codes), so the
launcher's Kontrol tab names keys as the game does. Run it again after an SDL update: python tools/b-pc-keynames.py"""
import re
from pathlib import Path

repo = Path(__file__).resolve().parent.parent
sdl = repo / 'third_party' / 'deps' / 'SDL'
out = repo / 'pc-launcher' / 'src' / 'Launcher.Core' / 'KeyNames.cs'

enum = {}
for m in re.finditer(r'^\s*(SDL_SCANCODE_\w+)\s*=\s*(\d+)', (sdl / 'include/SDL3/SDL_scancode.h').read_text(encoding='utf-8'), re.M):
    enum[m.group(1)] = int(m.group(2))

keymap = (sdl / 'src/events/SDL_keymap.c').read_text(encoding='utf-8')
start = keymap.index('static const char *SDL_scancode_names[SDL_SCANCODE_COUNT]')
body = keymap[start:keymap.index('};', start)]
names = {}
for m in re.finditer(r'/\*\s*(\d+)\s*\*/\s*(NULL|"((?:[^"\\]|\\.)*)")', body):
    if m.group(2) != 'NULL':
        raw = m.group(3)
        names[int(m.group(1))] = bytes(raw, 'utf-8').decode('unicode_escape')

win = (sdl / 'src/events/scancodes_windows.h').read_text(encoding='utf-8')
table = []
for m in re.finditer(r'/\*0x([0-9a-fA-F]+)\*/\s*(SDL_SCANCODE_\w+)', win):
    table.append((int(m.group(1), 16), enum[m.group(2)]))
assert len(table) == 256 and all((i & 0x7F) | (0x80 if i > 0xFF else 0) == idx for idx, (i, _) in enumerate(table)), len(table)


def cs(s):
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'


lines = []
lines.append('// Generated from SDL 3.4 (SDL_scancode.h, SDL_keymap.c, scancodes_windows.h) by tools/b-pc-keynames.py; do not edit.')
lines.append('namespace SB3Utage.Launcher;')
lines.append('')
lines.append('/// <summary>')
lines.append('/// SDL\'s key names, as the game writes them into Config.toml [keyboard] (SDL_GetScancodeName), and Windows\' scan codes')
lines.append('/// turned into SDL scancodes the way SDL\'s Windows keyboard does, so the launcher names a pressed key as the game would.')
lines.append('/// </summary>')
lines.append('public static class KeyNames')
lines.append('{')
lines.append('    private static readonly Dictionary<int, string> Names = new()')
lines.append('    {')
for code in sorted(names):
    lines.append(f'        [{code}] = {cs(names[code])},')
lines.append('    };')
lines.append('')
lines.append('    /// <summary>Windows scan code (the low byte, | 0x80 when extended) to SDL scancode.</summary>')
lines.append('    private static readonly ushort[] WindowsTable =')
lines.append('    {')
row = []
for i, (_, code) in enumerate(table):
    row.append(str(code))
    if len(row) == 16:
        lines.append('        ' + ', '.join(row) + ',')
        row = []
lines.append('    };')
lines.append('')
lines.append('    // A name two keys share is the first one, as SDL_GetScancodeFromName finds it.')
lines.append('    private static readonly Dictionary<string, int> Codes = Names.GroupBy(p => p.Value, StringComparer.OrdinalIgnoreCase)')
lines.append('        .ToDictionary(g => g.Key, g => g.Min(p => p.Key), StringComparer.OrdinalIgnoreCase);')
lines.append('')
lines.append('    /// <summary>SDL_GetScancodeName: "" for none.</summary>')
lines.append('    public static string Name(int scancode) => Names.TryGetValue(scancode, out var name) ? name : "";')
lines.append('')
lines.append('    /// <summary>SDL_GetScancodeFromName (any case), 0 when it isn\'t a key\'s name.</summary>')
lines.append('    public static int Code(string name) => Codes.TryGetValue(name.Trim(), out var code) ? code : 0;')
lines.append('')
lines.append('    /// <summary>A WM_KEYDOWN\'s SDL scancode from its lParam (scan code, extended bit), as SDL\'s WindowsScanCodeToSDLScanCode.</summary>')
lines.append('    public static int FromWindows(long lParam, int virtualKey)')
lines.append('    {')
lines.append('        var scan = (int)((lParam >> 16) & 0x7F);')
lines.append('        var extended = (lParam & (1L << 24)) != 0;')
lines.append('        if (scan == 0) return 0;')
lines.append('        if (scan == 0x45 && !extended) return WindowsTable[0xC6];  // Pause (0xE046)')
lines.append('        return WindowsTable[scan | (extended ? 0x80 : 0)];')
lines.append('    }')
lines.append('')
lines.append('    /// <summary>The Windows scan code of an SDL scancode (| 0xE000 when extended, as MapVirtualKey takes it), 0 when none.</summary>')
lines.append('    public static int ToWindows(int scancode)')
lines.append('    {')
lines.append('        if (scancode == 0) return 0;')
lines.append('        for (var i = 1; i < WindowsTable.Length; ++i)')
lines.append('        {')
lines.append('            if (WindowsTable[i] == scancode) return (i & 0x7F) | ((i & 0x80) != 0 ? 0xE000 : 0);')
lines.append('        }')
lines.append('        return 0;')
lines.append('    }')
lines.append('}')
out.write_text('\n'.join(lines) + '\n', encoding='utf-8', newline='\r\n')
print(len(names), 'names', out)
