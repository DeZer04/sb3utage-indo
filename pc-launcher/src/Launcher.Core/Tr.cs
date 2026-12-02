using System.Globalization;
using System.Reflection;

namespace SB3Utage.Launcher;

/// <summary>
/// The launcher's language, as the Android app's Tr.java: the source keeps the English text, lang/id.txt holds
/// "English&lt;TAB&gt;Indonesian" pairs (\n for a line break), and any text missing there stays English. Auto
/// picks Indonesian on a Windows set to Indonesian (its language or region), English everywhere else.
/// </summary>
public static class Tr
{
    public enum Language { Auto = 0, English = 1, Indonesian = 2 }

    private static readonly Dictionary<string, string> Table = new(StringComparer.Ordinal);
    private static Language loaded = (Language)(-1);

    /// <summary>The language in use (never Auto).</summary>
    public static Language Current { get; private set; } = Language.English;

    public static void Init(Language setting)
    {
        var language = Resolve(setting);
        Current = language;
        if (language == loaded) return;
        loaded = language;
        Table.Clear();
        if (language != Language.Indonesian) return;
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("lang.id.txt");
        if (stream == null) return;
        using var reader = new StreamReader(stream, System.Text.Encoding.UTF8);
        for (string? line; (line = reader.ReadLine()) != null;)
        {
            var tab = line.IndexOf('\t');
            if (tab <= 0 || line.StartsWith('#')) continue;
            Table[line[..tab].Replace("\\n", "\n")] = line[(tab + 1)..].Replace("\\n", "\n");
        }
    }

    /// <summary>Auto: Indonesian when Windows' display language or region is Indonesia's, else English.</summary>
    public static Language Resolve(Language setting)
    {
        if (setting != Language.Auto) return setting;
        var culture = CultureInfo.CurrentUICulture;
        string region;
        try
        {
            region = RegionInfo.CurrentRegion.TwoLetterISORegionName;
        }
        catch (ArgumentException)
        {
            region = "";
        }
        return culture.TwoLetterISOLanguageName is "id" or "in" || region == "ID" ? Language.Indonesian : Language.English;
    }

    public static string T(string english) => Table.TryGetValue(english, out var text) ? text : english;

    /// <summary>
    /// T(format) filled in the way the app's String.format(Locale.ROOT, ...) does: the texts (and lang/id.txt)
    /// are shared with the Android app, so they keep Java's %s, %d, %1$s, %.1f.
    /// </summary>
    public static string F(string englishFormat, params object?[] args) => Printf(T(englishFormat), args);

    public static string Printf(string format, params object?[] args)
    {
        var text = new System.Text.StringBuilder(format.Length + 32);
        var next = 0;
        for (var i = 0; i < format.Length; ++i)
        {
            var c = format[i];
            if (c != '%' || i + 1 >= format.Length)
            {
                text.Append(c);
                continue;
            }
            var j = i + 1;
            if (format[j] == '%')
            {
                text.Append('%');
                i = j;
                continue;
            }
            // %[index$][width][.precision]conversion
            var start = j;
            while (j < format.Length && char.IsDigit(format[j])) ++j;
            int? index = null;
            if (j < format.Length && format[j] == '$' && j > start)
            {
                index = int.Parse(format[start..j], CultureInfo.InvariantCulture) - 1;
                ++j;
                while (j < format.Length && char.IsDigit(format[j])) ++j;  // width, ignored
            }
            int? precision = null;
            if (j < format.Length && format[j] == '.')
            {
                var p = ++j;
                while (j < format.Length && char.IsDigit(format[j])) ++j;
                precision = j > p ? int.Parse(format[p..j], CultureInfo.InvariantCulture) : 0;
            }
            if (j >= format.Length)
            {
                text.Append(format, i, format.Length - i);
                break;
            }
            var conversion = format[j];
            var argument = index ?? next++;
            var value = argument >= 0 && argument < args.Length ? args[argument] : null;
            switch (conversion)
            {
                case 'd':
                    text.Append(Convert.ToInt64(value, CultureInfo.InvariantCulture).ToString(CultureInfo.InvariantCulture));
                    break;
                case 'f':
                    text.Append(Convert.ToDouble(value, CultureInfo.InvariantCulture)
                        .ToString("F" + (precision ?? 6), CultureInfo.InvariantCulture));
                    break;
                case 's':
                    text.Append(Convert.ToString(value, CultureInfo.InvariantCulture));
                    break;
                default:
                    text.Append(format, i, j - i + 1);
                    break;
            }
            i = j;
        }
        return text.ToString();
    }
}
