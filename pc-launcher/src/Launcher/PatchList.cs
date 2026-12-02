namespace SB3Utage.Launcher;

/// <summary>One row of the patch list: No Patch, then one per patch (HomePage.patchRow).</summary>
internal sealed class PatchRow
{
    public string Id = "";  // "" for No Patch
    public string Name = "";
    public string? Version;
    public string? About;
    public string? State;
    public Color StateColor = Theme.Muted;
}

/// <summary>The patches as the Android launcher lists them: a tile each, a radio mark, name and version, what it is, its state.</summary>
internal sealed class PatchList : ListBox
{
    private const int Gap = 8, PadX = 14, PadY = 11, Radio = 18, Space = 12;

    public PatchList()
    {
        DrawMode = DrawMode.OwnerDrawVariable;
        IntegralHeight = false;
        BorderStyle = BorderStyle.None;
        BackColor = Theme.Card;
        ForeColor = Theme.Text;
        Font = Theme.Font(9.5f);
        SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        Theme.DarkControl(this);
    }

    public IReadOnlyList<PatchRow> Rows => Items.Cast<PatchRow>().ToList();

    /// <summary>Shows `rows` with the row of `selectedId` chosen; heights measured again (a width change needs it too).</summary>
    public void SetRows(IReadOnlyList<PatchRow> rows, string selectedId)
    {
        BeginUpdate();
        try
        {
            // A refill (the online list arriving, a patch chosen or installed, a new width) keeps the
            // player's scroll position: the list jumped back to the top by itself (user, 2026-12-02).
            var firstFill = Items.Count == 0;
            var top = TopIndex;
            Items.Clear();
            foreach (var row in rows) Items.Add(row);
            var index = rows.ToList().FindIndex(r => r.Id == selectedId);
            SelectedIndex = index >= 0 ? index : rows.Count > 0 ? 0 : -1;
            chosenId = SelectedId;
            if (!firstFill && rows.Count > 0)
            {
                TopIndex = Math.Min(top, rows.Count - 1);
            }
            // The first fill starts from the top (No Patch first) whenever the chosen row is still seen whole there.
            else if (SelectedIndex > 0 && IsHandleCreated)
            {
                var bottom = 0;
                for (var i = 0; i <= SelectedIndex; ++i) bottom += GetItemHeight(i);
                if (bottom <= ClientSize.Height) TopIndex = 0;
            }
        }
        finally
        {
            EndUpdate();
        }
    }

    public string? SelectedId => SelectedItem is PatchRow row ? row.Id : null;

    /// <summary>The row chosen last (kept apart: the list is filled again on a resize, before its handle may say).</summary>
    private string? chosenId;

    protected override void OnSelectedIndexChanged(EventArgs e)
    {
        if (SelectedId != null) chosenId = SelectedId;
        base.OnSelectedIndexChanged(e);
    }

    private int S(int value) => (int)Math.Round(value * DeviceDpi / 96.0);

    private Font Title => Theme.Font(Font.SizeInPoints + 1.5f, FontStyle.Bold);
    private Font Small => Theme.Font(Font.SizeInPoints - 0.5f, FontStyle.Bold);

    private int TextWidth => Math.Max(S(120), ClientSize.Width - S(PadX * 2 + Radio + Space + 2));

    private static readonly TextFormatFlags Wrap = TextFormatFlags.WordBreak | TextFormatFlags.NoPadding | TextFormatFlags.NoPrefix;

    protected override void OnMeasureItem(MeasureItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= Items.Count) return;
        var row = (PatchRow)Items[e.Index];
        var width = TextWidth;
        using var title = Title;
        using var small = Small;
        var height = TextRenderer.MeasureText(e.Graphics, row.Name, title, new Size(width - S(60), int.MaxValue), Wrap).Height;
        if (!string.IsNullOrEmpty(row.About))
        {
            height += S(3) + TextRenderer.MeasureText(e.Graphics, row.About, Font, new Size(width, int.MaxValue), Wrap).Height;
        }
        if (!string.IsNullOrEmpty(row.State))
        {
            height += S(6) + TextRenderer.MeasureText(e.Graphics, row.State, small, new Size(width, int.MaxValue), Wrap).Height;
        }
        e.ItemHeight = Math.Min(255, height + S(PadY * 2) + S(Gap));
    }

    protected override void OnDrawItem(DrawItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= Items.Count) return;
        var row = (PatchRow)Items[e.Index];
        var chosen = (e.State & DrawItemState.Selected) != 0;
        var g = e.Graphics;
        using (var back = new SolidBrush(BackColor)) g.FillRectangle(back, e.Bounds);
        var tile = new RectangleF(e.Bounds.X + 1, e.Bounds.Y + 1, e.Bounds.Width - 3, e.Bounds.Height - S(Gap) - 1);
        Theme.FillRound(g, chosen ? Theme.Selected : Theme.Raised, chosen ? Theme.Accent : Theme.Border, tile, S(10), chosen ? 1.5f : 1f);

        var x = e.Bounds.Left + S(PadX);
        var y = e.Bounds.Top + S(PadY);
        var radio = new Rectangle(x, y + S(2), S(Radio), S(Radio));
        using (var ring = new Pen(chosen ? Theme.Accent : Theme.Muted, Math.Max(1.5f, S(2))))
        {
            g.DrawEllipse(ring, radio);
        }
        if (chosen)
        {
            using var dot = new SolidBrush(Theme.Accent);
            g.FillEllipse(dot, Rectangle.Inflate(radio, -S(5), -S(5)));
        }

        var left = x + S(Radio + Space);
        var width = TextWidth;
        using var title = Title;
        using var small = Small;
        if (!string.IsNullOrEmpty(row.Version))
        {
            var version = "v" + row.Version;
            var size = TextRenderer.MeasureText(g, version, small, Size.Empty, TextFormatFlags.NoPadding);
            var pill = new RectangleF(e.Bounds.Right - S(PadX) - size.Width - S(14), y + S(1), size.Width + S(14), size.Height + S(6));
            Theme.FillRound(g, Theme.Card, Theme.BorderStrong, pill, pill.Height / 2);
            TextRenderer.DrawText(g, version, small, new Point((int)pill.X + S(7), (int)pill.Y + S(3)), Theme.Secondary, TextFormatFlags.NoPadding);
        }
        var nameSize = TextRenderer.MeasureText(g, row.Name, title, new Size(width - S(60), int.MaxValue), Wrap);
        TextRenderer.DrawText(g, row.Name, title, new Rectangle(left, y, width - S(60), nameSize.Height), Theme.Text, Wrap);
        y += nameSize.Height;
        if (!string.IsNullOrEmpty(row.About))
        {
            y += S(3);
            var size = TextRenderer.MeasureText(g, row.About, Font, new Size(width, int.MaxValue), Wrap);
            TextRenderer.DrawText(g, row.About, Font, new Rectangle(left, y, width, size.Height), Theme.Secondary, Wrap);
            y += size.Height;
        }
        if (!string.IsNullOrEmpty(row.State))
        {
            y += S(6);
            using (var dot = new SolidBrush(row.StateColor)) g.FillEllipse(dot, left, y + S(4), S(7), S(7));
            var size = TextRenderer.MeasureText(g, row.State, small, new Size(width - S(12), int.MaxValue), Wrap);
            TextRenderer.DrawText(g, row.State, small, new Rectangle(left + S(12), y, width - S(12), size.Height), row.StateColor, Wrap);
        }
    }

    protected override void OnPaintBackground(PaintEventArgs pevent)
    {
        using var back = new SolidBrush(BackColor);
        pevent.Graphics.FillRectangle(back, ClientRectangle);
    }

    private int lastWidth;

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        // Wrapped text needs new heights at a new width: the rows are put in again.
        if (ClientSize.Width == lastWidth || Items.Count == 0) return;
        lastWidth = ClientSize.Width;
        SetRows(Rows, chosenId ?? SelectedId ?? "");
    }
}
