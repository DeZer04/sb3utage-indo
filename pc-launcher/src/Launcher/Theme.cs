using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Runtime.InteropServices;

namespace SB3Utage.Launcher;

/// <summary>The Android launcher's dark look (Ui.java): its colours, fonts and rounded shapes, on Windows.</summary>
internal static class Theme
{
    public static readonly Color Bg = Color.FromArgb(0x0C, 0x0D, 0x11);
    public static readonly Color Window = Color.FromArgb(0x12, 0x13, 0x18);
    public static readonly Color Card = Color.FromArgb(0x1A, 0x1C, 0x23);
    public static readonly Color Raised = Color.FromArgb(0x24, 0x27, 0x31);
    public static readonly Color Hover = Color.FromArgb(0x2E, 0x32, 0x40);
    public static readonly Color Border = Color.FromArgb(0x2C, 0x2F, 0x3A);
    public static readonly Color BorderStrong = Color.FromArgb(0x3A, 0x3E, 0x4C);
    public static readonly Color Accent = Color.FromArgb(0xE5, 0x48, 0x4D);
    public static readonly Color AccentPressed = Color.FromArgb(0xFF, 0x63, 0x69);
    public static readonly Color AccentDim = Color.FromArgb(0x5A, 0x2A, 0x2E);
    public static readonly Color Selected = Blend(Card, Accent, 0.16f);
    public static readonly Color Text = Color.FromArgb(0xF2, 0xF3, 0xF5);
    public static readonly Color Secondary = Color.FromArgb(0xB4, 0xB8, 0xC2);
    public static readonly Color Muted = Color.FromArgb(0x7D, 0x82, 0x90);
    public static readonly Color Success = Color.FromArgb(0x46, 0xC3, 0x7B);
    public static readonly Color Pending = Color.FromArgb(0xF5, 0xB9, 0x42);
    public static readonly Color Danger = Color.FromArgb(0xFF, 0x7A, 0x7F);

    public static Color Blend(Color a, Color b, float t) => Color.FromArgb(
        (int)(a.R + (b.R - a.R) * t), (int)(a.G + (b.G - a.G) * t), (int)(a.B + (b.B - a.B) * t));

    private static readonly HashSet<string> Families =
        new InstalledFontCollection().Families.Select(f => f.Name).ToHashSet(StringComparer.OrdinalIgnoreCase);

    private static string Pick(params string[] names) => names.FirstOrDefault(Families.Contains) ?? "Segoe UI";

    public static readonly string TextFamily = Pick("Segoe UI Variable Text", "Segoe UI");
    public static readonly string DisplayFamily = Pick("Segoe UI Variable Display Semib", "Segoe UI Semibold");
    /// <summary>Windows 11's icon font, else Windows 10's; null when neither is there (icons are left out).</summary>
    public static readonly string? IconFamily = Families.Contains("Segoe Fluent Icons") ? "Segoe Fluent Icons"
        : Families.Contains("Segoe MDL2 Assets") ? "Segoe MDL2 Assets" : null;

    public static Font Font(float size, FontStyle style = FontStyle.Regular) => new(TextFamily, size, style);
    public static Font Display(float size) => new(DisplayFamily, size);

    // Icons of Segoe Fluent Icons / Segoe MDL2 Assets.
    public const string IconPlay = "", IconDownload = "", IconFolder = "", IconDelete = "",
        IconRefresh = "", IconSettings = "", IconInfo = "", IconCheck = "", IconCancel = "",
        IconPackage = "", IconFile = "", IconGlobe = "", IconWarning = "", IconSync = "",
        IconDocument = "", IconUpdate = "", IconGamepad = "", IconUndo = "",
        IconPuzzle = "", IconUp = "", IconDown = "";

    public static GraphicsPath Round(RectangleF r, float radius)
    {
        var path = new GraphicsPath();
        var d = Math.Min(radius * 2, Math.Min(r.Width, r.Height));
        if (d <= 1)
        {
            path.AddRectangle(r);
            return path;
        }
        path.AddArc(r.X, r.Y, d, d, 180, 90);
        path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
        path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
        path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }

    public static void FillRound(Graphics g, Color fill, Color border, RectangleF r, float radius, float borderWidth = 1f)
    {
        g.SmoothingMode = SmoothingMode.AntiAlias;
        using var path = Round(r, radius);
        using (var brush = new SolidBrush(fill)) g.FillPath(brush, path);
        if (border.A > 0 && borderWidth > 0)
        {
            using var pen = new Pen(border, borderWidth);
            g.DrawPath(pen, path);
        }
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    [DllImport("uxtheme.dll", CharSet = CharSet.Unicode)]
    private static extern int SetWindowTheme(IntPtr hwnd, string? app, string? idList);

    /// <summary>A dark title bar (Windows 10 2004 and later; earlier ones keep theirs).</summary>
    public static void DarkTitleBar(Form form)
    {
        var on = 1;
        if (DwmSetWindowAttribute(form.Handle, 20, ref on, sizeof(int)) != 0) DwmSetWindowAttribute(form.Handle, 19, ref on, sizeof(int));
        var color = ColorTranslator.ToWin32(Bg);
        DwmSetWindowAttribute(form.Handle, 35, ref color, sizeof(int));  // the caption colour (Windows 11)
    }

    /// <summary>Dark scroll bars and drop-downs for a system control.</summary>
    public static void DarkControl(Control control, string theme = "DarkMode_Explorer")
    {
        if (control.IsHandleCreated) SetWindowTheme(control.Handle, theme, null);
        else control.HandleCreated += (_, _) => SetWindowTheme(control.Handle, theme, null);
    }

    public static float Scale(Control control) => control.DeviceDpi / 96f;
}
