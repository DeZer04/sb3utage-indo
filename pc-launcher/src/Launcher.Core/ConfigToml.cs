using System.Globalization;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// The game's Config.toml, changed one key at a time the way the runtime's own writer does
/// (RuntimeConfigFile::WriteSetting): comments, other keys and the player's own settings stay as they are; a
/// replaced key keeps its line, a new key goes after its section's last real line, a missing section goes at the
/// end; the file is written whole beside it and renamed over it. Values are read back for the few keys the
/// launcher manages ([paths] dvd_root and overlay_roots, [video] texture_replacements and texture_dumps).
/// </summary>
public sealed class ConfigToml
{
    private readonly List<string> lines;
    public string Path { get; }

    private ConfigToml(string path, List<string> lines)
    {
        Path = path;
        this.lines = lines;
    }

    public static ConfigToml Load(string path)
    {
        var lines = new List<string>();
        if (File.Exists(path))
        {
            var text = File.ReadAllText(path, Encoding.UTF8);  // a byte order mark is dropped
            foreach (var line in text.Split('\n')) lines.Add(line.EndsWith('\r') ? line[..^1] : line);
            if (lines.Count > 0 && lines[^1].Length == 0) lines.RemoveAt(lines.Count - 1);
        }
        return new ConfigToml(path, lines);
    }

    public IReadOnlyList<string> Lines => lines;

    public override string ToString() => string.Join("\n", lines) + (lines.Count > 0 ? "\n" : "");

    /// <summary>Writes the file whole to Config.toml.tmp, then renames it over Config.toml (CRLF, as the runtime's text-mode writes).</summary>
    public void Save() => WriteAllText(Path, ToString());

    public static void WriteAllText(string path, string text)
    {
        var directory = System.IO.Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(directory)) Directory.CreateDirectory(directory);
        var temporary = path + ".tmp";
        File.WriteAllBytes(temporary, new UTF8Encoding(false).GetBytes(text.Replace("\r\n", "\n").Replace("\n", "\r\n")));
        File.Move(temporary, path, overwrite: true);
    }

    // --- lines, as runtime_config.h reads them ------------------------------------------------------

    /// <summary>The line without its comment (RemoveComment: a # outside quotes).</summary>
    private static string RemoveComment(string line)
    {
        bool inSingle = false, inDouble = false, escaped = false;
        for (var i = 0; i < line.Length; ++i)
        {
            var ch = line[i];
            if (inDouble && ch == '\\' && !escaped)
            {
                escaped = true;
                continue;
            }
            if (ch == '\'' && !inDouble) inSingle = !inSingle;
            else if (ch == '"' && !inSingle && !escaped) inDouble = !inDouble;
            else if (ch == '#' && !inSingle && !inDouble) return line[..i];
            escaped = false;
        }
        return line;
    }

    /// <summary>The section's header line and the line after its last one (or Count).</summary>
    private (int Start, int End) FindSection(string section)
    {
        int start = lines.Count, end = lines.Count;
        for (var i = 0; i < lines.Count; ++i)
        {
            var trimmed = RemoveComment(lines[i]).Trim();
            if (trimmed.Length >= 2 && trimmed[0] == '[' && trimmed[^1] == ']')
            {
                var found = trimmed[1..^1].Trim();
                if (start != lines.Count)
                {
                    end = i;
                    break;
                }
                if (found == section) start = i;
            }
        }
        return (start, end);
    }

    /// <summary>The line holding `key` in `section`, or -1.</summary>
    private int FindKey(string section, string key, out int sectionStart, out int sectionEnd)
    {
        (sectionStart, sectionEnd) = FindSection(section);
        if (sectionStart == lines.Count) return -1;
        for (var i = sectionStart + 1; i < sectionEnd; ++i)
        {
            var uncommented = RemoveComment(lines[i]).Trim();
            var equals = uncommented.IndexOf('=');
            if (equals >= 0 && uncommented[..equals].Trim() == key) return i;
        }
        return -1;
    }

    /// <summary>The raw value of `key` in `section` (a multi-line array joined), or null when it isn't there.</summary>
    public string? GetRaw(string section, string key)
    {
        var line = FindKey(section, key, out _, out _);
        if (line < 0) return null;
        var last = ValueEnd(line);
        var text = new StringBuilder();
        for (var i = line; i <= last; ++i) text.Append(RemoveComment(lines[i])).Append('\n');
        var all = text.ToString();
        return all[(all.IndexOf('=') + 1)..].Trim();
    }

    /// <summary>
    /// Sets `key` in `section` to `value` (TOML text: FormatString's quoted string, true, a number, an array), as
    /// WriteSetting does. A value that spanned several lines (an array) is replaced whole.
    /// </summary>
    public void Set(string section, string key, string value)
    {
        var replacement = key + " = " + value;
        var line = FindKey(section, key, out var start, out var end);
        if (start == lines.Count)
        {
            if (lines.Count > 0 && lines[^1].Length != 0) lines.Add("");
            lines.Add("[" + section + "]");
            lines.Add(replacement);
            return;
        }
        if (line >= 0)
        {
            var last = ValueEnd(line);
            lines.RemoveRange(line + 1, last - line);
            lines[line] = replacement;
            return;
        }
        // After the section's last real line, not after the blank line before the next header.
        var insertAt = end;
        while (insertAt > start + 1 && lines[insertAt - 1].Trim().Length == 0) --insertAt;
        lines.Insert(insertAt, replacement);
    }

    /// <summary>Removes `key` from `section` (all the lines of its value). False when it wasn't there.</summary>
    public bool Remove(string section, string key)
    {
        var line = FindKey(section, key, out _, out _);
        if (line < 0) return false;
        lines.RemoveRange(line, ValueEnd(line) - line + 1);
        return true;
    }

    /// <summary>The last line of the value that starts on `line`: an array or string can go on over several.</summary>
    private int ValueEnd(int line)
    {
        var depth = 0;
        var started = false;
        for (var i = line; i < lines.Count; ++i)
        {
            var text = lines[i];
            var at = i == line ? text.IndexOf('=') + 1 : 0;
            for (; at < text.Length; ++at)
            {
                var c = text[at];
                if (c == '#') break;
                if (c == '"' || c == '\'')
                {
                    // a string: to its closing quote on this line (multi-line strings are not expected here)
                    var quote = c;
                    for (++at; at < text.Length; ++at)
                    {
                        if (quote == '"' && text[at] == '\\') ++at;
                        else if (text[at] == quote) break;
                    }
                    started = true;
                    continue;
                }
                if (c == '[' || c == '{')
                {
                    ++depth;
                    started = true;
                }
                else if (c == ']' || c == '}')
                {
                    --depth;
                }
                else if (!char.IsWhiteSpace(c))
                {
                    started = true;
                }
            }
            if (started && depth <= 0) return i;
            if (!started) return line;  // "key =" and nothing: not TOML, taken as one line
        }
        return started ? lines.Count - 1 : line;
    }

    // --- values --------------------------------------------------------------------------------------

    public bool? GetBool(string section, string key) => GetRaw(section, key) switch
    {
        "true" => true,
        "false" => false,
        _ => null,
    };

    public string? GetString(string section, string key)
    {
        var raw = GetRaw(section, key);
        if (raw == null) return null;
        var at = 0;
        return ParseString(raw, ref at);
    }

    /// <summary>overlay_roots as the runtime reads it: an array of strings, or one string of roots split by ';'.</summary>
    public List<string> GetStringList(string section, string key)
    {
        var raw = GetRaw(section, key);
        var list = new List<string>();
        if (raw == null) return list;
        var at = 0;
        if (raw.StartsWith('['))
        {
            ++at;
            while (at < raw.Length)
            {
                SkipSpaceAndComments(raw, ref at);
                if (at >= raw.Length || raw[at] == ']') break;
                if (raw[at] == ',')
                {
                    ++at;
                    continue;
                }
                var value = ParseString(raw, ref at);
                if (value == null) break;
                if (value.Trim().Length > 0) list.Add(value.Trim());
            }
            return list;
        }
        var single = ParseString(raw, ref at);
        if (single != null)
        {
            foreach (var part in single.Split(';')) if (part.Trim().Length > 0) list.Add(part.Trim());
        }
        return list;
    }

    private static void SkipSpaceAndComments(string text, ref int at)
    {
        while (at < text.Length)
        {
            if (char.IsWhiteSpace(text[at])) ++at;
            else if (text[at] == '#')
            {
                while (at < text.Length && text[at] != '\n') ++at;
            }
            else break;
        }
    }

    /// <summary>A TOML basic ("...") or literal ('...') string at `at`, or null when there is none.</summary>
    private static string? ParseString(string text, ref int at)
    {
        SkipSpaceAndComments(text, ref at);
        if (at >= text.Length) return null;
        var quote = text[at];
        if (quote == '\'')
        {
            var close = text.IndexOf('\'', at + 1);
            if (close < 0) return null;
            var literal = text[(at + 1)..close];
            at = close + 1;
            return literal;
        }
        if (quote != '"') return null;
        var value = new StringBuilder();
        for (++at; at < text.Length; ++at)
        {
            var c = text[at];
            if (c == '"')
            {
                ++at;
                return value.ToString();
            }
            if (c != '\\' || at + 1 >= text.Length)
            {
                value.Append(c);
                continue;
            }
            var e = text[++at];
            switch (e)
            {
                case 'b': value.Append('\b'); break;
                case 't': value.Append('\t'); break;
                case 'n': value.Append('\n'); break;
                case 'f': value.Append('\f'); break;
                case 'r': value.Append('\r'); break;
                case 'e': value.Append('\u001B'); break;
                case 'u' when at + 4 < text.Length:
                    value.Append(CodePoint(text.AsSpan(at + 1, 4)));
                    at += 4;
                    break;
                case 'U' when at + 8 < text.Length:
                    value.Append(CodePoint(text.AsSpan(at + 1, 8)));
                    at += 8;
                    break;
                default: value.Append(e); break;
            }
        }
        return null;
    }

    private static string CodePoint(ReadOnlySpan<char> hex)
    {
        try
        {
            return char.ConvertFromUtf32(int.Parse(hex, NumberStyles.HexNumber, CultureInfo.InvariantCulture));
        }
        catch (Exception e) when (e is FormatException or OverflowException or ArgumentOutOfRangeException)
        {
            return "\uFFFD";
        }
    }

    /// <summary>A TOML basic string, as the runtime's FormatString (toml11) writes one: "F:\\Games\\Basara".</summary>
    public static string Quote(string value)
    {
        var text = new StringBuilder(value.Length + 2).Append('"');
        foreach (var c in value)
        {
            switch (c)
            {
                case '"': text.Append("\\\""); break;
                case '\\': text.Append("\\\\"); break;
                case '\b': text.Append("\\b"); break;
                case '\t': text.Append("\\t"); break;
                case '\n': text.Append("\\n"); break;
                case '\f': text.Append("\\f"); break;
                case '\r': text.Append("\\r"); break;
                default:
                    if (c < 0x20 || c == 0x7F) text.Append("\\u").Append(((int)c).ToString("X4", CultureInfo.InvariantCulture));
                    else text.Append(c);
                    break;
            }
        }
        return text.Append('"').ToString();
    }

    /// <summary>An array of TOML basic strings: ["a", "b"].</summary>
    public static string QuoteList(IEnumerable<string> values) => "[" + string.Join(", ", values.Select(Quote)) + "]";

    public static string Bool(bool value) => value ? "true" : "false";
}
