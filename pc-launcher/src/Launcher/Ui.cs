using System.Diagnostics;

namespace SB3Utage.Launcher;

/// <summary>The launcher's dialogs (Windows task dialogs, in the player's language) and small helpers.</summary>
internal static class Ui
{
    public static Icon? AppIcon()
    {
        using var stream = typeof(Ui).Assembly.GetManifestResourceStream("app.ico");
        return stream == null ? null : new Icon(stream);
    }

    public static void Message(IWin32Window? owner, string title, string text)
    {
        var page = new TaskDialogPage
        {
            Caption = Header.AppName,
            Heading = title,
            Text = text,
            Icon = TaskDialogIcon.Information,
            Buttons = { new TaskDialogButton(Tr.T("OK")) },
        };
        Show(owner, page);
    }

    /// <summary>An error; `details` (a stack, a path) folded away under "Details".</summary>
    public static void Error(IWin32Window? owner, string title, string text, string? details = null)
    {
        var page = new TaskDialogPage
        {
            Caption = Header.AppName,
            Heading = title,
            Text = text,
            Icon = TaskDialogIcon.Error,
            Buttons = { new TaskDialogButton(Tr.T("OK")) },
        };
        if (!string.IsNullOrEmpty(details))
        {
            page.Expander = new TaskDialogExpander(details) { CollapsedButtonText = Tr.T("Details"), ExpandedButtonText = Tr.T("Details") };
        }
        Show(owner, page);
    }

    /// <summary>True when the player chose `yes`.</summary>
    public static bool Confirm(IWin32Window? owner, string title, string text, string yes, bool danger = false)
    {
        var accept = new TaskDialogButton(yes);
        var cancel = new TaskDialogButton(Tr.T("Cancel"));
        var page = new TaskDialogPage
        {
            Caption = Header.AppName,
            Heading = title,
            Text = text,
            Icon = danger ? TaskDialogIcon.Warning : TaskDialogIcon.None,
            Buttons = { accept, cancel },
            // Enter does not delete anything.
            DefaultButton = danger ? cancel : accept,
        };
        return Show(owner, page) == accept;
    }

    private static TaskDialogButton Show(IWin32Window? owner, TaskDialogPage page) =>
        owner != null ? TaskDialog.ShowDialog(owner, page) : TaskDialog.ShowDialog(page);

    /// <summary>A folder in Explorer (made first when it isn't there yet).</summary>
    public static void OpenFolder(string folder)
    {
        try
        {
            Directory.CreateDirectory(folder);
            Process.Start(new ProcessStartInfo("explorer.exe", "\"" + folder + "\"") { UseShellExecute = false });
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception)
        {
            Error(null, Tr.T("Couldn't open the folder"), e.Message, folder);
        }
    }

    /// <summary>Explorer with `file` selected.</summary>
    public static void ShowFile(string file)
    {
        try
        {
            Process.Start(new ProcessStartInfo("explorer.exe", "/select,\"" + file + "\"") { UseShellExecute = false });
        }
        catch (System.ComponentModel.Win32Exception e)
        {
            Error(null, Tr.T("Couldn't open the folder"), e.Message, file);
        }
    }

    public static void OpenUrl(string url)
    {
        try
        {
            Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        }
        catch (System.ComponentModel.Win32Exception e)
        {
            Error(null, Tr.T("Couldn't open the page"), e.Message, url);
        }
    }

    public static string Gb(long bytes) => Tr.Printf("%.2f GB", bytes / (double)(1L << 30));

    /// <summary>Decimal, as the release notes and the website give sizes.</summary>
    public static string Mb(long bytes) => Tr.Printf("%d MB", Math.Max(1, (long)Math.Round(bytes / 1e6)));
}

/// <summary>A thin progress bar in the launcher's colours; -1 runs it back and forth (nothing to count yet).</summary>
internal sealed class ProgressStrip : Control
{
    private int value = -1;
    private float phase;
    private readonly System.Windows.Forms.Timer timer = new() { Interval = 30 };

    public ProgressStrip()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw | ControlStyles.UserPaint, true);
        Height = 6;
        timer.Tick += (_, _) =>
        {
            phase = (phase + 0.015f) % 1.4f;
            Invalidate();
        };
    }

    /// <summary>0..1000, or -1.</summary>
    [System.ComponentModel.DesignerSerializationVisibility(System.ComponentModel.DesignerSerializationVisibility.Hidden)]
    public int Value
    {
        get => value;
        set
        {
            this.value = value;
            timer.Enabled = value < 0 && Visible;
            Invalidate();
        }
    }

    protected override void OnVisibleChanged(EventArgs e)
    {
        base.OnVisibleChanged(e);
        timer.Enabled = value < 0 && Visible;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Bg);
        var track = new RectangleF(0, 0, Width - 1, Height - 1);
        Theme.FillRound(g, Theme.Raised, Color.Empty, track, Height / 2f);
        RectangleF bar;
        if (value < 0)
        {
            var w = Width * 0.3f;
            var x = (phase - 0.3f) * Width;
            bar = RectangleF.Intersect(new RectangleF(x, 0, w, Height - 1), track);
        }
        else
        {
            bar = new RectangleF(0, 0, (Width - 1) * Math.Clamp(value, 0, 1000) / 1000f, Height - 1);
        }
        if (bar.Width > 1) Theme.FillRound(g, Theme.Accent, Color.Empty, bar, Height / 2f);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) timer.Dispose();
        base.Dispose(disposing);
    }
}
