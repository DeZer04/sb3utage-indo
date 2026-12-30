using System.Reflection;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// Whether this SB3Utage knows every word of an extra character's move file (moveset.toml). The game passes over a word it
/// doesn't know, so a character made for a later version plays wrongly without a sign of it; the launcher says so at the mod.
/// The words it knows are the app's assets/roster_words.txt, made from the game's own source (tools/roster_words.py): one word a
/// line, "table/word" with the nearest named table above it, "table/*" when the names below it are the author's own (then the
/// words below such a name count as the table's), "*_item" when every known word may have that ending; what follows a tab is for
/// the tools. Ported from the app's MoveWords.java.
/// </summary>
public sealed class MoveWords
{
    /// <summary>The highest `format` of a move file the game takes (kMovesetFormat in utage_roster.cpp); a file without one is 1.</summary>
    public const int HighestFormat = 1;

    /// <summary>"&lt;word&gt;_item": the word's second value, for the time the character wears his own item.</summary>
    private const string Ending = "_item";

    private readonly HashSet<string> known = new(StringComparer.Ordinal);

    private static readonly Lazy<MoveWords?> Built = new(() =>
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("roster_words.txt");
        if (stream == null) return null;
        using var reader = new StreamReader(stream, Encoding.UTF8);
        return new MoveWords(reader.ReadToEnd());
    });

    /// <summary>The words this version's game knows, or null when it was built without the list.</summary>
    public static MoveWords? Known => Built.Value;

    public MoveWords(string list)
    {
        foreach (var line in list.Split('\n'))
        {
            var word = line.Split('\t')[0].Trim();
            if (word.Length > 0 && word[0] != '#') known.Add(word);
        }
    }

    /// <summary>The words of `toml` that this list doesn't have, each once, as the list would write them; also those below such a one.</summary>
    public List<string> Unknown(string toml)
    {
        var found = new List<string>();
        if (known.Count == 0) return found;
        var ending = known.Contains("*" + Ending);
        foreach (var path in new Scan(toml).Paths)
        {
            var table = "";
            var free = false;  // the last name was the author's own: what comes now is a word of `table`
            foreach (var name in path)
            {
                var word = table.Length == 0 ? name : table + "/" + name;
                if (ending && word.EndsWith(Ending, StringComparison.Ordinal) && known.Contains(word[..^Ending.Length])) table = name[..^Ending.Length];
                else if (known.Contains(word)) table = name;
                else if (!free && known.Contains(table.Length == 0 ? "*" : table + "/*"))
                {
                    free = true;
                    continue;
                }
                else
                {
                    if (!found.Contains(word)) found.Add(word);
                    table = name;
                }
                free = false;
            }
        }
        return found;
    }

    /// <summary>The `format` at the top of `toml`; 1 when there is none.</summary>
    public static long Format(string toml) =>
        long.TryParse(new Scan(toml).Format?.Replace("_", ""), System.Globalization.NumberStyles.AllowLeadingSign, System.Globalization.CultureInfo.InvariantCulture, out var n) ? n : 1;

    /// <summary>Every key of a TOML text with the tables it is in. It goes as far as it understands the text and never throws.</summary>
    public sealed class Scan
    {
        public readonly List<string[]> Paths = new();
        public string? Format;
        private readonly HashSet<string> seen = new(StringComparer.Ordinal);
        private readonly string s;
        private int at;

        public Scan(string toml)
        {
            s = toml;
            try
            {
                Document();
            }
            catch (Exception e) when (e is IndexOutOfRangeException or ArgumentException)
            {
                // cut short, or no TOML: the game says so itself
            }
        }

        private void Document()
        {
            var table = new List<string>();
            while (Blank(true))
            {
                if (s[at] == '[')
                {
                    var many = s[at + 1] == '[';
                    at += many ? 2 : 1;
                    table = Key(new List<string>());
                    if (s[at] != ']') return;
                    at += many ? 2 : 1;
                }
                else
                {
                    var key = Key(table);
                    if (s[at++] != '=') return;
                    Blank(false);
                    var from = at;
                    if (!Value(key)) return;
                    if (key.Count == 1 && key[0] == "format") Format = s[from..at].Trim();
                }
            }
        }

        /// <summary>To the next thing that means something (`lines`: also in later lines); false at the end.</summary>
        private bool Blank(bool lines)
        {
            for (; at < s.Length; ++at)
            {
                var c = s[at];
                if (c == '#')
                {
                    while (at < s.Length && s[at] != '\n') ++at;
                    if (at == s.Length) return false;
                    if (!lines) return true;
                }
                else if (c == '\n' ? !lines : c is not (' ' or '\t' or '\r' or '\uFEFF')) return true;
            }
            return false;
        }

        /// <summary>A key, perhaps with dots, below `table`; it and the tables it names are noted.</summary>
        private List<string> Key(List<string> table)
        {
            var path = new List<string>(table);
            while (true)
            {
                Blank(false);
                var c = s[at];
                int from;
                if (c is '"' or '\'')
                {
                    from = ++at;
                    while (s[at] != c) ++at;
                    path.Add(s[from..at++]);
                }
                else
                {
                    from = at;
                    while (char.IsLetterOrDigit(s[at]) || s[at] is '_' or '-') ++at;
                    if (at == from) throw new IndexOutOfRangeException();
                    path.Add(s[from..at]);
                }
                if (seen.Add(string.Join('\u0001', path))) Paths.Add(path.ToArray());
                Blank(false);
                if (s[at] != '.') return path;
                ++at;
            }
        }

        /// <summary>Over a value; the keys of inline tables in it are below `path`. False when it isn't understood.</summary>
        private bool Value(List<string> path)
        {
            var c = s[at];
            if (c is '{' or '[')
            {
                var end = c == '{' ? '}' : ']';
                ++at;
                while (true)
                {
                    if (!Blank(true)) return false;
                    if (s[at] == ',') ++at;
                    else if (s[at] == end)
                    {
                        ++at;
                        return true;
                    }
                    else if (c == '{')
                    {
                        var key = Key(path);
                        if (s[at++] != '=' || !Blank(false) || !Value(key)) return false;
                    }
                    else if (!Value(path)) return false;
                }
            }
            if (c is '"' or '\'')
            {
                var three = new string(c, 3);
                if (string.CompareOrdinal(s, at, three, 0, 3) == 0)
                {
                    var end = s.IndexOf(three, at + 3, StringComparison.Ordinal);
                    while (c == '"' && end > 0 && Escaped(end)) end = s.IndexOf(three, end + 1, StringComparison.Ordinal);
                    if (end < 0) return false;
                    at = end + 3;
                    while (at < s.Length && s[at] == c) ++at;
                    return true;
                }
                for (++at; s[at] != c; ++at)
                {
                    if (s[at] == '\n') return false;
                    if (s[at] == '\\' && c == '"') ++at;
                }
                ++at;
                return true;
            }
            var start = at;
            while (at < s.Length && ",]}#\n".IndexOf(s[at]) < 0) ++at;
            return at > start;
        }

        private bool Escaped(int quote)
        {
            var n = 0;
            while (s[quote - 1 - n] == '\\') ++n;
            return n % 2 == 1;
        }
    }
}
