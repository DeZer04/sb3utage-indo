using System.ComponentModel;
using System.Drawing.Drawing2D;
using System.Drawing.Text;

namespace SB3Utage.Launcher;

/// <summary>A rounded card (the Android launcher's Ui.CARD boxes); its children sit inside its padding.</summary>
internal class Card : Panel
{
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public Color Fill { get; set; } = Theme.Card;
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public Color Edge { get; set; } = Theme.Border;
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public int Radius { get; set; } = 12;

    public Card()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw | ControlStyles.UserPaint, true);
        Padding = new Padding(16, 14, 16, 14);
    }

    protected override void OnControlAdded(ControlEventArgs e)
    {
        base.OnControlAdded(e);
        if (e.Control is not Card) e.Control!.BackColor = Fill;
    }

    protected override void OnPaintBackground(PaintEventArgs e)
    {
        e.Graphics.Clear(Parent?.BackColor ?? Theme.Bg);
        var s = Theme.Scale(this);
        Theme.FillRound(e.Graphics, Fill, Edge, new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), Radius * s);
    }
}

/// <summary>The launcher's buttons (Ui.button on Android): rounded, an icon before the text, Primary in the accent colour.</summary>
internal sealed class FlatButton : Button
{
    public enum Kind { Primary, Plain, Danger, Ghost }

    private bool hover, down;

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public Kind Style { get; set; } = Kind.Plain;
    /// <summary>A Segoe Fluent Icons glyph (Theme.Icon*), or null.</summary>
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public string? Glyph { get; set; }
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public float GlyphSize { get; set; } = 10f;

    public FlatButton()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint, true);
        FlatStyle = FlatStyle.Flat;
        FlatAppearance.BorderSize = 0;
        Cursor = Cursors.Hand;
        AutoSize = true;
        Padding = new Padding(14, 7, 14, 7);
        Margin = new Padding(0, 0, 8, 8);
        Font = Theme.Font(9.5f, FontStyle.Bold);
    }

    public FlatButton(string text, Kind style, string? glyph = null) : this()
    {
        Text = text;
        Style = style;
        Glyph = glyph;
    }

    public override Size GetPreferredSize(Size proposedSize)
    {
        var text = TextRenderer.MeasureText(Text, Font, Size.Empty, TextFormatFlags.NoPadding | TextFormatFlags.SingleLine);
        var icon = IconWidth();
        return new Size(Padding.Horizontal + icon + text.Width, Padding.Vertical + Math.Max(text.Height, Font.Height));
    }

    private int IconWidth()
    {
        if (Glyph == null || Theme.IconFamily == null) return 0;
        using var font = new Font(Theme.IconFamily, GlyphSize);
        return TextRenderer.MeasureText(Glyph, font, Size.Empty, TextFormatFlags.NoPadding).Width + (int)(8 * Theme.Scale(this));
    }

    protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
    protected override void OnMouseLeave(EventArgs e) { hover = false; down = false; Invalidate(); base.OnMouseLeave(e); }
    protected override void OnMouseDown(MouseEventArgs e) { down = true; Invalidate(); base.OnMouseDown(e); }
    protected override void OnMouseUp(MouseEventArgs e) { down = false; Invalidate(); base.OnMouseUp(e); }
    protected override void OnEnabledChanged(EventArgs e) { Invalidate(); base.OnEnabledChanged(e); }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Card);
        var (fill, text) = Style switch
        {
            Kind.Primary => (down ? Theme.AccentPressed : hover ? Theme.Blend(Theme.Accent, Color.White, 0.1f) : Theme.Accent, Color.White),
            Kind.Danger => (down ? Theme.BorderStrong : hover ? Theme.Hover : Theme.Raised, Theme.Danger),
            Kind.Ghost => (down ? Theme.Raised : hover ? Theme.Raised : Color.Transparent, Theme.Secondary),
            _ => (down ? Theme.BorderStrong : hover ? Theme.Hover : Theme.Raised, Theme.Text),
        };
        if (!Enabled)
        {
            fill = Style == Kind.Primary ? Theme.AccentDim : Style == Kind.Ghost ? Color.Transparent : Theme.Blend(Theme.Raised, Theme.Card, 0.5f);
            text = Theme.Muted;
        }
        var s = Theme.Scale(this);
        if (fill.A > 0) Theme.FillRound(g, fill, Style == Kind.Plain || Style == Kind.Danger ? Theme.BorderStrong : Color.Empty,
            new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), 8 * s);
        if (Focused && ShowFocusCues)
        {
            // Keyboard focus: a ring just inside the edge.
            using var pen = new Pen(Style == Kind.Primary ? Color.FromArgb(200, 255, 255, 255) : Theme.Secondary, 1.5f * s);
            using var path = Theme.Round(new RectangleF(2.5f * s, 2.5f * s, Width - 5.5f * s, Height - 5.5f * s), 6 * s);
            g.DrawPath(pen, path);
        }
        var icon = IconWidth();
        var textSize = TextRenderer.MeasureText(g, Text, Font, Size.Empty, TextFormatFlags.NoPadding | TextFormatFlags.SingleLine);
        var x = (Width - icon - textSize.Width) / 2;
        if (icon > 0)
        {
            using var font = new Font(Theme.IconFamily!, GlyphSize);
            var glyph = TextRenderer.MeasureText(g, Glyph, font, Size.Empty, TextFormatFlags.NoPadding);
            TextRenderer.DrawText(g, Glyph, font, new Point(x, (Height - glyph.Height) / 2 + 1), text, TextFormatFlags.NoPadding);
        }
        TextRenderer.DrawText(g, Text, Font, new Point(x + icon, (Height - textSize.Height) / 2), text, TextFormatFlags.NoPadding | TextFormatFlags.SingleLine);
    }
}

/// <summary>The Android launcher's segmented tabs (Patch, Game, Settings, About).</summary>
internal sealed class Segments : Control
{
    private readonly List<(string Glyph, string Text)> items = new();
    private int selected, hover = -1;

    public event EventHandler? SelectedChanged;

    public Segments()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw | ControlStyles.UserPaint | ControlStyles.Selectable, true);
        Font = Theme.Font(10f, FontStyle.Bold);
        Cursor = Cursors.Hand;
        Height = 40;
        TabStop = true;
    }

    public void SetItems(IEnumerable<(string Glyph, string Text)> list)
    {
        items.Clear();
        items.AddRange(list);
        Invalidate();
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public int Selected
    {
        get => selected;
        set
        {
            if (value == selected || value < 0 || value >= items.Count) return;
            selected = value;
            Invalidate();
            SelectedChanged?.Invoke(this, EventArgs.Empty);
        }
    }

    private RectangleF Segment(int i)
    {
        var pad = 4 * Theme.Scale(this);
        var w = (Width - 2 * pad) / Math.Max(1, items.Count);
        return new RectangleF(pad + i * w, pad, w, Height - 2 * pad);
    }

    private int HitTest(Point p)
    {
        for (var i = 0; i < items.Count; ++i) if (Segment(i).Contains(p)) return i;
        return -1;
    }

    protected override void OnMouseMove(MouseEventArgs e) { var h = HitTest(e.Location); if (h != hover) { hover = h; Invalidate(); } base.OnMouseMove(e); }
    protected override void OnMouseLeave(EventArgs e) { hover = -1; Invalidate(); base.OnMouseLeave(e); }
    protected override void OnMouseDown(MouseEventArgs e) { var h = HitTest(e.Location); if (h >= 0 && Enabled) Selected = h; Focus(); base.OnMouseDown(e); }

    protected override bool IsInputKey(Keys keyData) => keyData is Keys.Left or Keys.Right || base.IsInputKey(keyData);

    protected override void OnKeyDown(KeyEventArgs e)
    {
        if (e.KeyCode == Keys.Left) Selected = Math.Max(0, selected - 1);
        else if (e.KeyCode == Keys.Right) Selected = Math.Min(items.Count - 1, selected + 1);
        base.OnKeyDown(e);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Bg);
        var s = Theme.Scale(this);
        Theme.FillRound(g, Theme.Card, Theme.Border, new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), 10 * s);
        for (var i = 0; i < items.Count; ++i)
        {
            var r = Segment(i);
            var on = i == selected;
            if (on) Theme.FillRound(g, Theme.Accent, Color.Empty, r, 8 * s);
            else if (i == hover) Theme.FillRound(g, Theme.Raised, Color.Empty, r, 8 * s);
            var color = on ? Color.White : i == hover ? Theme.Text : Theme.Secondary;
            var (glyph, text) = items[i];
            var textSize = TextRenderer.MeasureText(g, text, Font, Size.Empty, TextFormatFlags.NoPadding);
            var iconWidth = 0;
            Font? iconFont = null;
            if (Theme.IconFamily != null)
            {
                iconFont = new Font(Theme.IconFamily, 10.5f);
                iconWidth = TextRenderer.MeasureText(g, glyph, iconFont, Size.Empty, TextFormatFlags.NoPadding).Width + (int)(7 * s);
            }
            var x = (int)(r.X + (r.Width - iconWidth - textSize.Width) / 2);
            var y = (int)(r.Y + (r.Height - textSize.Height) / 2);
            if (iconFont != null)
            {
                var size = TextRenderer.MeasureText(g, glyph, iconFont, Size.Empty, TextFormatFlags.NoPadding);
                TextRenderer.DrawText(g, glyph, iconFont, new Point(x, (int)(r.Y + (r.Height - size.Height) / 2) + 1), color, TextFormatFlags.NoPadding);
                iconFont.Dispose();
            }
            TextRenderer.DrawText(g, text, Font, new Point(x + iconWidth, y), color, TextFormatFlags.NoPadding);
        }
    }
}

/// <summary>An on/off switch (the Android launcher's toggles).</summary>
internal sealed class Toggle : CheckBox
{
    public Toggle()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint, true);
        AutoSize = false;
        Size = new Size(46, 26);
        Cursor = Cursors.Hand;
        Text = "";
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Card);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        var s = Theme.Scale(this);
        var track = new RectangleF(1, (Height - 22 * s) / 2, Width - 2, 22 * s);
        Theme.FillRound(g, Checked ? (Enabled ? Theme.Accent : Theme.AccentDim) : Theme.Raised, Checked ? Color.Empty : Theme.BorderStrong, track, track.Height / 2);
        var d = track.Height - 6 * s;
        var x = Checked ? track.Right - d - 3 * s : track.X + 3 * s;
        using var knob = new SolidBrush(Checked ? Color.White : Theme.Secondary);
        g.FillEllipse(knob, x, track.Y + 3 * s, d, d);
    }
}

/// <summary>A dark drop-down list.</summary>
internal sealed class Dropdown : ComboBox
{
    public Dropdown()
    {
        DropDownStyle = ComboBoxStyle.DropDownList;
        DrawMode = DrawMode.OwnerDrawFixed;
        FlatStyle = FlatStyle.Flat;
        BackColor = Theme.Raised;
        ForeColor = Theme.Text;
        Font = Theme.Font(9.5f);
        ItemHeight = 24;
        Width = 220;
        Theme.DarkControl(this, "DarkMode_CFD");
    }

    protected override void OnDrawItem(DrawItemEventArgs e)
    {
        // A list emptied while it is drawn (the Kontrol tab's presets) still asks for its old items.
        if (e.Index < 0 || e.Index >= Items.Count) return;
        var selected = (e.State & DrawItemState.Selected) != 0 && (e.State & DrawItemState.ComboBoxEdit) == 0;
        using (var back = new SolidBrush(selected ? Theme.Hover : Theme.Raised)) e.Graphics.FillRectangle(back, e.Bounds);
        var text = GetItemText(Items[e.Index]);
        var r = e.Bounds;
        r.X += 6;
        r.Width -= 6;
        TextRenderer.DrawText(e.Graphics, text, Font, r, Enabled ? Theme.Text : Theme.Muted,
            TextFormatFlags.VerticalCenter | TextFormatFlags.Left | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
    }
}

/// <summary>A word or two on a coloured pill: the game's and the patch's state in the header.</summary>
internal sealed class Chip : Control
{
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public Color Dot { get; set; } = Theme.Muted;

    public Chip()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.SupportsTransparentBackColor, true);
        Font = Theme.Font(9f, FontStyle.Bold);
        ForeColor = Theme.Text;
        BackColor = Color.Transparent;
    }

    protected override void OnTextChanged(EventArgs e)
    {
        base.OnTextChanged(e);
        var size = TextRenderer.MeasureText(Text, Font, Size.Empty, TextFormatFlags.NoPadding);
        var s = Theme.Scale(this);
        Size = new Size(size.Width + (int)(30 * s), size.Height + (int)(10 * s));
        Invalidate();
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        var s = Theme.Scale(this);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        Theme.FillRound(g, Color.FromArgb(150, 0, 0, 0), Color.FromArgb(60, 255, 255, 255), new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), Height / 2f);
        using (var dot = new SolidBrush(Dot)) g.FillEllipse(dot, 10 * s, (Height - 8 * s) / 2, 8 * s, 8 * s);
        var size = TextRenderer.MeasureText(g, Text, Font, Size.Empty, TextFormatFlags.NoPadding);
        TextRenderer.DrawText(g, Text, Font, new Point((int)(23 * s), (Height - size.Height) / 2), ForeColor, TextFormatFlags.NoPadding);
    }
}

/// <summary>
/// The launcher's header (the Android title card): the app's icon (the Android launcher icon, tools/make-icon.py)
/// on the icon's own background colour, the name, the turning disc (from GameTDB once there is a game, cached;
/// DiscArt.java), and the state of the game and the patch as chips.
/// </summary>
internal sealed class Header : Control
{
    /// <summary>The Android adaptive icon's background (res/values/colors.xml ic_launcher_background).</summary>
    public static readonly Color IconBackground = Color.FromArgb(0x4A, 0x0E, 0x10);
    public const string AppName = "SB3Utage Launcher";

    private readonly Image? icon = LoadImage("icon.png");
    private Image? disc;
    private float angle;
    private readonly System.Windows.Forms.Timer spin = new() { Interval = 33 };
    public readonly Chip GameChip = new(), PatchChip = new();

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public string Caption { get; set; } = "";

    public Header()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw | ControlStyles.UserPaint, true);
        Height = 150;
        Controls.Add(GameChip);
        Controls.Add(PatchChip);
        spin.Tick += (_, _) =>
        {
            angle = (angle + 0.6f) % 360f;
            Invalidate(DiscBounds());
        };
    }

    /// <summary>The disc art, or null to show none; it turns while the launcher is in front.</summary>
    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public Image? Disc
    {
        get => disc;
        set
        {
            disc = value;
            spin.Enabled = value != null && Visible;
            Invalidate();
        }
    }

    public void Pause(bool paused) => spin.Enabled = !paused && disc != null;

    private static Image? LoadImage(string name)
    {
        using var stream = typeof(Header).Assembly.GetManifestResourceStream(name);
        return stream == null ? null : Image.FromStream(stream);
    }

    private Rectangle DiscBounds()
    {
        var size = Height - (int)(28 * Theme.Scale(this));
        return new Rectangle(Width - size - (int)(22 * Theme.Scale(this)), (Height - size) / 2, size, size);
    }

    protected override void OnLayout(LayoutEventArgs levent)
    {
        base.OnLayout(levent);
        var s = Theme.Scale(this);
        var left = IconBounds().Right + (int)(18 * s);
        GameChip.Location = new Point(left, Height - GameChip.Height - (int)(22 * s));
        PatchChip.Location = new Point(GameChip.Right + (int)(8 * s), GameChip.Top);
        if (PatchChip.Right > DiscBounds().Left - 8)
        {
            PatchChip.Location = new Point(left, GameChip.Top - PatchChip.Height - (int)(6 * s));
        }
    }

    private Rectangle IconBounds()
    {
        var pad = (int)(14 * Theme.Scale(this));
        var side = Height - 2 * pad;
        return new Rectangle(pad, pad, side, side);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Bg);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
        var s = Theme.Scale(this);
        var bounds = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
        using (var path = Theme.Round(bounds, 14 * s))
        {
            // The icon's own background colour, so the icon sits on it as on a phone's home screen.
            using var brush = new SolidBrush(IconBackground);
            g.FillPath(brush, path);
            using var edge = new Pen(Color.FromArgb(60, 255, 255, 255));
            g.DrawPath(edge, path);
        }
        if (icon != null)
        {
            var r0 = IconBounds();
            using (var shadow = new SolidBrush(Color.FromArgb(70, 0, 0, 0)))
            using (var shape = Theme.Round(new RectangleF(r0.X + 2 * s, r0.Y + 3 * s, r0.Width, r0.Height), r0.Width * 0.22f))
            {
                g.FillPath(shadow, shape);
            }
            g.DrawImage(icon, r0);
        }
        var caption = IconBounds().Right + (int)(18 * s);
        using (var title = Theme.Display(17f))
        {
            TextRenderer.DrawText(g, AppName, title, new Point(caption, (int)(18 * s)), Color.White, TextFormatFlags.NoPadding);
            using var sub = Theme.Font(9.5f);
            var titleHeight = TextRenderer.MeasureText(g, AppName, title, Size.Empty, TextFormatFlags.NoPadding).Height;
            TextRenderer.DrawText(g, Caption, sub, new Point(caption + (int)(2 * s), (int)(22 * s) + titleHeight), Color.FromArgb(0xE8, 0xC9, 0xCA), TextFormatFlags.NoPadding);
        }
        var r = DiscBounds();
        using (var shadow = new SolidBrush(Color.FromArgb(90, 0, 0, 0))) g.FillEllipse(shadow, r.X + 3 * s, r.Y + 4 * s, r.Width, r.Height);
        if (disc != null)
        {
            var state = g.Save();
            using (var round = new GraphicsPath())
            {
                round.AddEllipse(r);
                g.SetClip(round);
            }
            g.TranslateTransform(r.X + r.Width / 2f, r.Y + r.Height / 2f);
            g.RotateTransform(angle);
            g.DrawImage(disc, -r.Width / 2f, -r.Height / 2f, r.Width, r.Height);
            g.Restore(state);
        }
        else
        {
            // No art yet: a plain disc.
            using var body = new LinearGradientBrush(r, Color.FromArgb(0xD9, 0xDC, 0xE3), Color.FromArgb(0x8A, 0x8F, 0x9C), 45f);
            g.FillEllipse(body, r);
            using var ring = new Pen(Color.FromArgb(80, 0, 0, 0), 1.5f * s);
            g.DrawEllipse(ring, Rectangle.Inflate(r, -(int)(r.Width * 0.18f), -(int)(r.Height * 0.18f)));
        }
        var hole = Rectangle.Inflate(r, -(int)(r.Width * 0.43f), -(int)(r.Height * 0.43f));
        using (var center = new SolidBrush(Color.FromArgb(0x2A, 0x0B, 0x0D))) g.FillEllipse(center, hole);
        using (var rim = new Pen(Color.FromArgb(120, 255, 255, 255), 1f)) g.DrawEllipse(rim, r);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            spin.Dispose();
            icon?.Dispose();
            disc?.Dispose();
        }
        base.Dispose(disposing);
    }
}
