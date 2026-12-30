namespace SB3Utage.Launcher;

/// <summary>One row of the mod list: a heading, an installed mod, a mod to install, or a line of text.</summary>
internal sealed class ModRow
{
    public enum RowKind { Header, Installed, Available, Note }

    public RowKind Kind;
    /// <summary>"i:&lt;id&gt;" (installed), "f:&lt;file&gt;" (a package on this PC), "o:&lt;id&gt;" (online), "" (heading, text).</summary>
    public string Key = "";
    public string Name = "";
    public string? Version, Author, About, State;
    public Color StateColor = Theme.Muted;
    public bool On;
    public ModStore.Installed? Mod;
    public List<string> Warnings = new();
    public string? File;                         // a package on this PC
    public ModPackage.Manifest? Manifest;        // its manifest
    public PatchCatalog.OnlineMod? Online;       // the online list's
    public ModLibrary.Entry? Library;            // the mod library's (LibraryCard)
    public bool Installable = true;

    public bool Selectable => Kind is RowKind.Installed or RowKind.Available;
}

/// <summary>
/// The mods as tiles (PatchList's look): an on/off box, name and version, the author, what may keep it from working;
/// headings for the installed mods and the ones to install. Space or a click on the box turns a mod on or off.
/// </summary>
internal sealed class ModList : ListBox
{
    private const int Gap = 8, PadX = 14, PadY = 10, Box = 18, Space = 12;

    /// <summary>The on/off box of an installed mod was clicked (or Space pressed on it).</summary>
    public event Action<ModRow>? Toggle;
    /// <summary>A row was double-clicked (Enter): install it, or turn it on/off.</summary>
    public event Action<ModRow>? Activate;

    public ModList()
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

    public IReadOnlyList<ModRow> Rows => Items.Cast<ModRow>().ToList();
    public ModRow? SelectedRow => SelectedItem as ModRow;

    public void SetRows(IReadOnlyList<ModRow> rows, string? selectedKey)
    {
        BeginUpdate();
        try
        {
            var top = TopIndex;
            var first = Items.Count == 0;
            Items.Clear();
            foreach (var row in rows) Items.Add(row);
            var index = rows.ToList().FindIndex(r => r.Selectable && r.Key == selectedKey);
            if (index < 0) index = rows.ToList().FindIndex(r => r.Selectable);
            SelectedIndex = index;
            if (!first && rows.Count > 0) TopIndex = Math.Min(top, rows.Count - 1);
        }
        finally
        {
            EndUpdate();
        }
    }

    private int lastGood = -1;

    protected override void OnSelectedIndexChanged(EventArgs e)
    {
        // Headings and text lines are not chosen: the next mod (or the one before) is.
        if (SelectedItem is ModRow { Selectable: false })
        {
            var down = SelectedIndex >= lastGood;
            var i = SelectedIndex;
            while (i >= 0 && i < Items.Count && !((ModRow)Items[i]).Selectable) i += down ? 1 : -1;
            if (i < 0 || i >= Items.Count)
            {
                i = SelectedIndex;
                while (i >= 0 && i < Items.Count && !((ModRow)Items[i]).Selectable) i += down ? -1 : 1;
            }
            SelectedIndex = i >= 0 && i < Items.Count ? i : lastGood;
            return;
        }
        lastGood = SelectedIndex;
        base.OnSelectedIndexChanged(e);
    }

    private int S(int value) => (int)Math.Round(value * DeviceDpi / 96.0);
    private Font Title => Theme.Font(Font.SizeInPoints + 1.5f, FontStyle.Bold);
    private Font Small => Theme.Font(Font.SizeInPoints - 0.5f, FontStyle.Bold);
    private Font Heading => Theme.Font(Font.SizeInPoints - 1f, FontStyle.Bold);
    private int TextWidth => Math.Max(S(120), ClientSize.Width - S(PadX * 2 + Box + Space + 2));
    private static readonly TextFormatFlags Wrap = TextFormatFlags.WordBreak | TextFormatFlags.NoPadding | TextFormatFlags.NoPrefix;

    private Rectangle BoxRect(Rectangle bounds) => new(bounds.Left + S(PadX), bounds.Top + S(PadY) + S(2), S(Box), S(Box));

    protected override void OnMeasureItem(MeasureItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= Items.Count) return;
        var row = (ModRow)Items[e.Index];
        var width = TextWidth;
        if (row.Kind == ModRow.RowKind.Header)
        {
            using var heading = Heading;
            e.ItemHeight = TextRenderer.MeasureText(e.Graphics, row.Name, heading, new Size(width, int.MaxValue), Wrap).Height + S(14);
            return;
        }
        if (row.Kind == ModRow.RowKind.Note)
        {
            e.ItemHeight = Math.Min(255, TextRenderer.MeasureText(e.Graphics, row.Name, Font, new Size(ClientSize.Width - S(8), int.MaxValue), Wrap).Height + S(10));
            return;
        }
        using var title = Title;
        using var small = Small;
        var height = TextRenderer.MeasureText(e.Graphics, row.Name, title, new Size(width - S(60), int.MaxValue), Wrap).Height;
        foreach (var (text, font) in new[] { (row.Author, Font), (row.About, Font), (row.State, small) })
        {
            if (!string.IsNullOrEmpty(text)) height += S(3) + TextRenderer.MeasureText(e.Graphics, text, font, new Size(width, int.MaxValue), Wrap).Height;
        }
        e.ItemHeight = Math.Min(255, height + S(PadY * 2) + S(Gap));
    }

    protected override void OnDrawItem(DrawItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= Items.Count) return;
        var row = (ModRow)Items[e.Index];
        var g = e.Graphics;
        using (var back = new SolidBrush(BackColor)) g.FillRectangle(back, e.Bounds);
        if (row.Kind == ModRow.RowKind.Header)
        {
            using var heading = Heading;
            TextRenderer.DrawText(g, row.Name.ToUpperInvariant(), heading, new Rectangle(e.Bounds.Left + S(4), e.Bounds.Top + S(6), e.Bounds.Width, e.Bounds.Height), Theme.Muted, Wrap);
            return;
        }
        if (row.Kind == ModRow.RowKind.Note)
        {
            TextRenderer.DrawText(g, row.Name, Font, new Rectangle(e.Bounds.Left + S(4), e.Bounds.Top + S(3), e.Bounds.Width - S(8), e.Bounds.Height), row.StateColor, Wrap);
            return;
        }
        var chosen = (e.State & DrawItemState.Selected) != 0;
        var on = row.Kind == ModRow.RowKind.Installed && row.On;
        var tile = new RectangleF(e.Bounds.X + 1, e.Bounds.Y + 1, e.Bounds.Width - 3, e.Bounds.Height - S(Gap) - 1);
        Theme.FillRound(g, chosen ? Theme.Selected : Theme.Raised, chosen ? Theme.Accent : Theme.Border, tile, S(10), chosen ? 1.5f : 1f);
        var x = e.Bounds.Left + S(PadX);
        var y = e.Bounds.Top + S(PadY);
        var box = BoxRect(e.Bounds);
        if (row.Kind == ModRow.RowKind.Installed)
        {
            // The on/off box: filled with a tick when the mod is on.
            Theme.FillRound(g, on ? Theme.Accent : Theme.Card, on ? Theme.Accent : Theme.Muted, box, S(4), Math.Max(1.5f, S(2)));
            if (on)
            {
                using var pen = new Pen(Color.White, Math.Max(2f, S(2)));
                g.DrawLines(pen, new[] { new Point(box.Left + S(4), box.Top + S(9)), new Point(box.Left + S(8), box.Top + S(13)), new Point(box.Right - S(4), box.Top + S(5)) });
            }
        }
        else if (row.Library is { Closed: true })
        {
            if (Theme.IconFamily != null)
            {
                using var icons = new Font(Theme.IconFamily, 11f);
                TextRenderer.DrawText(g, "\uE72E", icons, Rectangle.Inflate(box, S(4), S(4)), Theme.Muted, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);  // a lock
            }
        }
        else
        {
            // A mod to install: a plus.
            using var pen = new Pen(row.Installable ? Theme.Pending : Theme.Muted, Math.Max(2f, S(2)));
            var c = new Point(box.Left + box.Width / 2, box.Top + box.Height / 2);
            g.DrawLine(pen, c.X - S(7), c.Y, c.X + S(7), c.Y);
            g.DrawLine(pen, c.X, c.Y - S(7), c.X, c.Y + S(7));
        }
        var left = x + S(Box + Space);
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
        TextRenderer.DrawText(g, row.Name, title, new Rectangle(left, y, width - S(60), nameSize.Height), row.Kind == ModRow.RowKind.Installed && !on ? Theme.Secondary : Theme.Text, Wrap);
        y += nameSize.Height;
        foreach (var (text, font, color) in new[] { (row.Author, Font, Theme.Secondary), (row.About, Font, Theme.Secondary) })
        {
            if (string.IsNullOrEmpty(text)) continue;
            y += S(3);
            var size = TextRenderer.MeasureText(g, text, font, new Size(width, int.MaxValue), Wrap);
            TextRenderer.DrawText(g, text, font, new Rectangle(left, y, width, size.Height), color, Wrap);
            y += size.Height;
        }
        if (!string.IsNullOrEmpty(row.State))
        {
            y += S(4);
            using (var dot = new SolidBrush(row.StateColor)) g.FillEllipse(dot, left, y + S(4), S(7), S(7));
            var size = TextRenderer.MeasureText(g, row.State, small, new Size(width - S(12), int.MaxValue), Wrap);
            TextRenderer.DrawText(g, row.State, small, new Rectangle(left + S(12), y, width - S(12), size.Height), row.StateColor, Wrap);
        }
    }

    protected override void OnMouseDown(MouseEventArgs e)
    {
        var index = IndexFromPoint(e.Location);
        if (e.Button == MouseButtons.Left && index >= 0 && index < Items.Count && Items[index] is ModRow { Kind: ModRow.RowKind.Installed } row)
        {
            var box = BoxRect(GetItemRectangle(index));
            box.Inflate(S(6), S(6));
            if (box.Contains(e.Location))
            {
                SelectedIndex = index;
                Toggle?.Invoke(row);
                return;
            }
        }
        base.OnMouseDown(e);
    }

    protected override void OnMouseDoubleClick(MouseEventArgs e)
    {
        base.OnMouseDoubleClick(e);
        if (SelectedRow is { } row && GetItemRectangle(SelectedIndex).Contains(e.Location)) Activate?.Invoke(row);
    }

    protected override void OnKeyDown(KeyEventArgs e)
    {
        if (e.KeyCode == Keys.Space && SelectedRow is { Kind: ModRow.RowKind.Installed } row)
        {
            Toggle?.Invoke(row);
            e.Handled = e.SuppressKeyPress = true;
            return;
        }
        if (e.KeyCode == Keys.Enter && SelectedRow is { } chosen)
        {
            Activate?.Invoke(chosen);
            e.Handled = e.SuppressKeyPress = true;
            return;
        }
        base.OnKeyDown(e);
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
        if (ClientSize.Width == lastWidth || Items.Count == 0) return;
        lastWidth = ClientSize.Width;
        SetRows(Rows, SelectedRow?.Key);
    }
}

/// <summary>
/// The Mods tab (the Android app's ModsPage, PC style): the installed mods, ticked and ordered (the higher one wins),
/// each with what may keep it from working, and the mods to install (packages in Downloads and the Mods folder, the
/// online list's); a .sb3umod chosen anywhere or dropped on the window. Beside the list, the chosen mod's picture and
/// details. Then the mod library (LibraryCard). Below, the texture packs in the order the game plays them, with base
/// warnings. The merge itself runs at Play (MainForm.PrepareMods).
/// </summary>
internal sealed class ModsPage : Panel
{
    private readonly GameSetup setup;
    private readonly MainForm host;
    private readonly TableLayoutPanel column = new();

    private readonly Card modsCard = new(), libraryCard = new(), texturesCard = new();
    private readonly LibraryCard library;
    private readonly Label title = NewLabel(13f, Theme.Text, FontStyle.Bold), hint = NewLabel(9.5f, Theme.Muted), note = NewLabel(9f, Theme.Muted);
    private readonly FlatButton refresh = new("", FlatButton.Kind.Ghost, Theme.IconRefresh);
    private readonly ModList list = new();
    private readonly Panel details = new();
    private readonly FlowLayoutPanel actions = new(), general = new();
    private readonly FlatButton chooseFile = new("", FlatButton.Kind.Ghost, Theme.IconFile), openFolder = new("", FlatButton.Kind.Ghost, Theme.IconFolder);

    private readonly Label texTitle = NewLabel(13f, Theme.Text, FontStyle.Bold), texHint = NewLabel(9.5f, Theme.Muted);
    private readonly TableLayoutPanel texRows = new();

    private string? online;
    private bool onlineFailed, onlineDone;
    private Snapshot data = new();
    private int generation;
    private bool busy, running;
    private string? selectedKey;

    /// <summary>What the page shows, read off the UI thread.</summary>
    private sealed class Snapshot
    {
        public ModStore.Plan? Plan;
        public Dictionary<string, List<string>> Warnings = new();
        public List<(string File, ModPackage.Manifest Manifest)> Local = new();
        public List<TexLine> Textures = new();
        public bool PlayerTextures;
        public string? Error;
    }

    /// <summary>A line of the texture order.</summary>
    private sealed class TexLine
    {
        public string Title = "", Text = "";
        public string? Warning;
        public bool Folder, Indent;
    }

    public ModsPage(GameSetup setup, MainForm host)
    {
        this.setup = setup;
        this.host = host;
        library = new LibraryCard(setup, (online, name) => Install(null, online, name));
        library.Changed += Redraw;
        AutoScroll = true;
        BackColor = Theme.Bg;
        Theme.DarkControl(this);
        Build();
    }

    private static Label NewLabel(float size, Color color, FontStyle style = FontStyle.Regular) =>
        new() { AutoSize = true, Font = Theme.Font(size, style), ForeColor = color, Margin = new Padding(0, 0, 0, 4) };

    private int S(int value) => (int)Math.Round(value * Theme.Scale(this));

    private void Build()
    {
        column.AutoSize = true;
        column.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        column.ColumnCount = 1;
        column.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        column.Dock = DockStyle.Top;
        column.Margin = new Padding(0);
        column.Padding = new Padding(0, 0, 6, 0);
        column.BackColor = Theme.Bg;

        // The mods: the list and the chosen one's details side by side, the buttons under them.
        var grid = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Dock = DockStyle.Fill, Margin = new Padding(0), Padding = new Padding(0) };
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 300));
        refresh.Margin = new Padding(0);
        refresh.Anchor = AnchorStyles.Top | AnchorStyles.Right;
        refresh.Click += (_, _) =>
        {
            if (!busy) host.RefreshOnline();
        };
        grid.Controls.Add(title, 0, 0);
        grid.Controls.Add(refresh, 1, 0);
        grid.SetRowSpan(refresh, 2);
        grid.Controls.Add(hint, 0, 1);
        list.Height = 320;
        list.Dock = DockStyle.Fill;
        list.Margin = new Padding(0, 10, 10, 6);
        list.SelectedIndexChanged += (_, _) =>
        {
            if (list.SelectedRow is { } row)
            {
                selectedKey = row.Key;
                ShowDetails(row);
                ShowActions(row);
            }
        };
        list.Toggle += row => SetOn(row, !row.On);
        list.Activate += row =>
        {
            if (row.Kind == ModRow.RowKind.Installed) SetOn(row, !row.On);
            else if (row.Installable) _ = InstallRow(row);
        };
        details.AutoScroll = true;
        details.Dock = DockStyle.Fill;
        details.Height = 320;
        details.Margin = new Padding(0, 10, 0, 6);
        details.BackColor = Theme.Card;
        Theme.DarkControl(details);
        grid.Controls.Add(list, 0, 2);
        grid.Controls.Add(details, 1, 2);
        // One line for the chosen mod's buttons, one for the rest (a wrapping line doesn't size its card).
        foreach (var flow in new[] { actions, general })
        {
            flow.AutoSize = true;
            flow.WrapContents = false;
            flow.Dock = DockStyle.Fill;
            flow.Margin = new Padding(0, 4, 0, 0);
        }
        grid.Controls.Add(actions, 0, 3);
        grid.SetColumnSpan(actions, 2);
        chooseFile.Click += (_, _) =>
        {
            if (!busy) ChooseFile();
        };
        openFolder.Click += (_, _) =>
        {
            setup.Mods.EnsureHome();
            Ui.OpenFolder(setup.Mods.Home);
        };
        chooseFile.Tag = new ActionNeeds(true, true);
        foreach (var b in new[] { chooseFile, openFolder }) b.BackColor = Theme.Card;
        general.Controls.Add(chooseFile);
        general.Controls.Add(openFolder);
        grid.Controls.Add(general, 0, 4);
        grid.SetColumnSpan(general, 2);
        grid.Controls.Add(note, 0, 5);
        AddCard(modsCard, grid);
        AddCard(libraryCard, library.Body);

        // The texture order.
        var tex = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Dock = DockStyle.Fill, Margin = new Padding(0), Padding = new Padding(0) };
        tex.Controls.Add(texTitle);
        texHint.Margin = new Padding(0, 0, 0, 8);
        tex.Controls.Add(texHint);
        texRows.AutoSize = true;
        texRows.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        texRows.ColumnCount = 2;
        texRows.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        texRows.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        texRows.Dock = DockStyle.Fill;
        texRows.Margin = new Padding(0);
        tex.Controls.Add(texRows);
        AddCard(texturesCard, tex);
        Controls.Add(column);
    }

    private void AddCard(Card card, Control body)
    {
        card.AutoSize = true;
        card.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        card.Dock = DockStyle.Fill;
        card.Margin = new Padding(0, 0, 0, 12);
        card.Controls.Add(body);
        column.Controls.Add(card);
    }

    public void ApplyTexts()
    {
        title.Text = Tr.T("Mods");
        hint.Text = Tr.T("Characters, weapons and textures made by players. Tick the ones to play and put them in order: the higher one wins when two change the same part. They are laid over your game and the patch in use when the game starts; your game file isn't changed.");
        refresh.Text = Tr.T("Refresh");
        chooseFile.Text = Tr.T("Choose a .sb3umod File…");
        openFolder.Text = Tr.T("Open Mods Folder");
        note.Text = Tr.F("Mods are kept in %s, extra characters from the Mod Library in %s. A change applies the next time the game starts. You can also drop .sb3umod files on this window.", setup.Mods.Home, setup.Mods.OwnHome);
        texTitle.Text = Tr.T("Texture Order");
        texHint.Text = Tr.T("The game takes each texture from the first pack below that has it: the mods' textures (top mod first), your texture folder, then the textures of the patch in use.");
        library.ApplyTexts();
        Redraw();
    }

    /// <summary>The online list's text (null: none or not yet), from the window's reload.</summary>
    public void SetOnline(string? json, bool failed, bool done)
    {
        online = json;
        onlineFailed = failed;
        onlineDone = done;
        library.SetCatalog(json, done);
        Redraw();
    }

    public void SetState(bool isBusy, bool isRunning)
    {
        busy = isBusy;
        running = isRunning;
        foreach (Control c in actions.Controls.Cast<Control>().Concat(general.Controls.Cast<Control>()))
        {
            c.Enabled = !busy && (c.Tag is not ActionNeeds needs || (needs.Can && !(needs.NoGame && running)));
        }
        list.Enabled = !busy;
        refresh.Enabled = !busy;
        library.SetState(busy, running);
        foreach (var side in texRows.Controls.OfType<FlowLayoutPanel>())
        {
            foreach (var toggle in side.Controls.OfType<Toggle>()) toggle.Enabled = !busy;
        }
    }

    // --- reading ------------------------------------------------------------------------------------

    /// <summary>Reads the mods, the packages on this PC and the texture packs again (off the UI thread), then shows them.</summary>
    public async void Reload(bool rescan = false)
    {
        var mine = ++generation;
        library.Refresh();
        if (rescan) setup.Textures.Rescan();
        var snapshot = await Task.Run(Collect);
        if (IsDisposed || mine != generation) return;
        data = snapshot;
        Redraw();
        host.ModsChanged();
    }

    /// <summary>How many mods are on (as last read).</summary>
    public int OnCount => data.Plan?.Entries.Count(e => e.On) ?? 0;

    private Snapshot Collect()
    {
        var s = new Snapshot();
        try
        {
            setup.Mods.EnsureHome();
            setup.Mods.MoveOwn();
            foreach (var file in setup.Mods.PackageFiles())
            {
                try
                {
                    s.Local.Add((file, ModStore.ReadPackage(file)));
                }
                catch (IOException)
                {
                    // not a package, or still downloading
                }
            }
            var plan = s.Plan = setup.Mods.MakePlan();
            setup.Textures.LoadBase();
            foreach (var e in plan.Entries) if (e.Mod.Textures() is { } t) setup.Textures.Scan(t);
            s.Warnings = setup.Mods.Warnings(plan, setup.Textures);
            s.PlayerTextures = setup.Textures.PlayerTexturesOn();
            s.Textures = TextureLines(plan, s.Warnings, s.PlayerTextures);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or ArgumentException)
        {
            s.Error = e.Message;
        }
        return s;
    }

    /// <summary>The texture packs in the order the game will play them at the next start, with counts and base warnings.</summary>
    private List<TexLine> TextureLines(ModStore.Plan plan, Dictionary<string, List<string>> warnings, bool playerOn)
    {
        var lines = new List<TexLine>();
        var textures = setup.Textures;
        var layers = new List<TextureNames.Layer>();
        var keys = new Dictionary<string, HashSet<string>>(StringComparer.OrdinalIgnoreCase);
        // The ticked mods with textures, top first, unless a rule keeps them off.
        var info = setup.Mods.LayerInfo(plan);
        foreach (var e in plan.Entries)
        {
            if (!e.On || e.Mod.Textures() is not { } path) continue;
            if (info != null ? !info.Kept.Contains(e.Mod.Id) : warnings.GetValueOrDefault(e.Mod.Id)?.Any(w => w.StartsWith(Tr.T("Off: "), StringComparison.Ordinal)) == true) continue;
            var scan = textures.Scan(path);
            layers.Add(new TextureNames.Layer(path, TextureNames.Kind.ModFile, e.Mod.Name, e.Mod.Id));
            keys[path] = scan.Keys;
        }
        var folder = setup.Layout.TextureDir;
        var folderPacks = textures.FolderPacks();
        var folderKeys = new HashSet<string>(StringComparer.Ordinal);
        var folderInfos = new List<(string Name, TexturePacks.Info Info)>();
        foreach (var pack in folderPacks)
        {
            var scan = pack.Length == 0 ? textures.ScanLoose() : textures.Scan(pack);
            folderInfos.Add((pack.Length == 0 ? Tr.T("(Loose files)") : Path.GetFileName(pack), scan));
            folderKeys.UnionWith(scan.Keys);
        }
        if (playerOn)
        {
            layers.Add(new TextureNames.Layer(folder, TextureNames.Kind.Folder, Tr.T("Your texture folder")));
            keys[folder] = folderKeys;
        }
        var patch = textures.PatchLayer();
        TexturePacks.Info? patchInfo = null;
        if (patch != null)
        {
            patchInfo = textures.Scan(patch.Path);
            layers.Add(patch);
            keys[patch.Path] = patchInfo.Keys;
        }
        var covered = TextureNames.Overridden(layers, keys);
        foreach (var l in layers.Where(l => l.Kind == TextureNames.Kind.ModFile))
        {
            var scan = textures.Scan(l.Path);
            var text = Tr.F("%d textures", scan.Valid);
            if (covered.GetValueOrDefault(l.Path) > 0) text += " · " + Tr.F("%d covered by a pack above", covered[l.Path]);
            lines.Add(new TexLine { Title = l.Label, Text = text, Warning = textures.BaseWarning(scan, l.Label) });
        }
        var folderText = folderPacks.Count == 0
            ? Tr.F("Empty. Put texture packs (Dolphin names, tex1_...) in their own folders in %s.", folder)
            : Tr.F("%d textures in %d packs", folderKeys.Count, folderPacks.Count) + (playerOn && covered.GetValueOrDefault(folder) > 0 ? " · " + Tr.F("%d covered by a pack above", covered[folder]) : "");
        if (!playerOn) folderText = Tr.T("Off: the game doesn't use it.") + " " + folderText;
        lines.Add(new TexLine { Title = Tr.T("Your texture folder"), Text = folderText, Folder = true });
        foreach (var (name, scan) in folderInfos)
        {
            var text = Tr.F("%d textures", scan.Valid) + (textures.BaseShort(scan) is { } shortWarning ? "  " + shortWarning : "");
            lines.Add(new TexLine { Title = name, Text = text, Warning = playerOn ? textures.BaseWarning(scan, name) : null, Indent = true });
        }
        if (patch != null && patchInfo != null)
        {
            var text = Tr.F("%d textures that come with the patch in use. They play after the mods and your folder: where both have a texture, yours wins.", patchInfo.Valid);
            if (covered.GetValueOrDefault(patch.Path) > 0) text += " " + Tr.F("%d of them are also in your mods, so the mods' are used.", covered[patch.Path]);
            lines.Add(new TexLine { Title = Tr.T("Patch textures: ") + patch.Label, Text = text });
        }
        // The HD cache comes last of all; PC has no switch for HD Textures yet, so nothing is said about it.
        return lines;
    }

    // --- showing ------------------------------------------------------------------------------------

    private void Redraw()
    {
        if (IsDisposed) return;
        var rows = new List<ModRow>();
        var plan = data.Plan;
        var installed = new Dictionary<string, ModStore.Installed>();
        rows.Add(new ModRow { Kind = ModRow.RowKind.Header, Name = Tr.T("Installed") });
        var updates = library.Updates(plan);
        if (updates > 0)
        {
            rows.Add(new ModRow { Kind = ModRow.RowKind.Note, StateColor = Theme.Pending,
                Name = updates == 1 ? Tr.T("1 mod has an update in the Mod Library below.") : Tr.F("%d mods have an update in the Mod Library below.", updates) });
        }
        if (plan == null || plan.Entries.Count == 0)
        {
            rows.Add(new ModRow { Kind = ModRow.RowKind.Note, Name = data.Error ?? Tr.T("No mods installed yet."), StateColor = data.Error != null ? Theme.Danger : Theme.Muted });
        }
        else
        {
            foreach (var e in plan.Entries)
            {
                installed[e.Mod.Id] = e.Mod;
                var warnings = data.Warnings.GetValueOrDefault(e.Mod.Id) ?? new List<string>();
                var state = !e.On ? Tr.T("Off") : warnings.Count > 0 ? string.Join(" ", warnings) : Tr.T("On");
                rows.Add(new ModRow
                {
                    Kind = ModRow.RowKind.Installed, Key = "i:" + e.Mod.Id, Name = e.Mod.Name, Version = e.Mod.Version,
                    Author = e.Mod.Manifest.Author.Length > 0 ? Tr.T("by ") + e.Mod.Manifest.Author : null,
                    State = state, StateColor = !e.On ? Theme.Muted : warnings.Count > 0 ? Theme.Pending : Theme.Success,
                    On = e.On, Mod = e.Mod, Warnings = warnings,
                });
            }
        }
        rows.AddRange(setup.Mods.Refused.Select(why => new ModRow { Kind = ModRow.RowKind.Note, Name = why, StateColor = Theme.Pending }));
        // Packages on this PC and the online list's mods that are new, or newer than what is installed.
        var available = new List<ModRow>();
        var offered = new Dictionary<string, string>();
        foreach (var (file, mf) in data.Local)
        {
            var have = installed.GetValueOrDefault(mf.Id);
            if (!setup.Mods.TakesFile(mf, file)) continue;  // no row that can only end in an error
            if (have != null && ModPackage.CompareVersions(mf.Version, have.Version) <= 0) continue;
            if (offered.TryGetValue(mf.Id, out var known) && ModPackage.CompareVersions(mf.Version, known) <= 0) continue;
            offered[mf.Id] = mf.Version;
            available.RemoveAll(r => r.Manifest?.Id == mf.Id);
            available.Add(new ModRow
            {
                Kind = ModRow.RowKind.Available, Key = "f:" + file, Name = mf.Name, Version = mf.Version,
                Author = mf.Author.Length > 0 ? Tr.T("by ") + mf.Author : null, About = Shorten(mf.Description),
                State = (have != null ? Tr.T("Update · ") : "") + Tr.T("On this PC: ") + Path.GetFileName(file), StateColor = Theme.Pending,
                File = file, Manifest = mf,
            });
        }
        foreach (var m in PatchCatalog.Mods(online))
        {
            var have = installed.GetValueOrDefault(m.Id);
            if (have != null && ModPackage.CompareVersions(m.Version, have.Version) <= 0) continue;
            if (offered.TryGetValue(m.Id, out var known) && ModPackage.CompareVersions(m.Version, known) <= 0) continue;
            var tooNew = m.AppMin.Length > 0 && ModPackage.CompareVersions(setup.Mods.AppVersion, m.AppMin) < 0;
            available.Add(new ModRow
            {
                Kind = ModRow.RowKind.Available, Key = "o:" + m.Id, Name = m.Name, Version = m.Version,
                Author = m.Author.Length > 0 ? Tr.T("by ") + m.Author : null, About = Shorten(m.Description),
                State = tooNew ? Tr.F("Needs SB3Utage %s or newer.", m.AppMin)
                    : (have != null ? Tr.T("Update · ") : "") + Tr.T("Download") + (m.Size > 0 ? " · " + Ui.Mb(m.Size) : ""),
                StateColor = tooNew ? Theme.Muted : Theme.Pending, Online = m, Installable = !tooNew,
            });
        }
        if (available.Count > 0 || onlineFailed || !onlineDone)
        {
            rows.Add(new ModRow { Kind = ModRow.RowKind.Header, Name = Tr.T("Available") });
            rows.AddRange(available);
            if (onlineFailed) rows.Add(new ModRow { Kind = ModRow.RowKind.Note, Name = Tr.T("The online list can't be reached: only the mods on this PC show.") });
            else if (!onlineDone) rows.Add(new ModRow { Kind = ModRow.RowKind.Note, Name = Tr.T("Checking the online list…") });
        }
        list.SetRows(rows, selectedKey);
        if (list.SelectedRow is { } row)
        {
            ShowDetails(row);
            ShowActions(row);
        }
        else
        {
            ShowDetails(null);
            ShowActions(null);
        }
        library.Redraw(plan);
        ShowTextures();
    }

    private static string? Shorten(string text) => text.Length <= 160 ? (text.Length == 0 ? null : text) : text[..157].TrimEnd() + "…";

    private void ShowDetails(ModRow? row)
    {
        details.SuspendLayout();
        foreach (Control c in details.Controls.Cast<Control>().ToList())
        {
            if (c is PictureBox { Image: { } image }) image.Dispose();
            c.Dispose();
        }
        details.Controls.Clear();
        var inner = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Dock = DockStyle.Top, Margin = new Padding(0), Padding = new Padding(4, 0, 8, 0), BackColor = Theme.Card };
        var wrap = Math.Max(S(200), details.ClientSize.Width - S(24));
        Label Add(string text, float size, Color color, FontStyle style = FontStyle.Regular, int top = 0)
        {
            var label = NewLabel(size, color, style);
            label.Text = text;
            label.MaximumSize = new Size(wrap, 0);
            label.Margin = new Padding(0, top, 0, 4);
            inner.Controls.Add(label);
            return label;
        }
        if (row == null)
        {
            Add(Tr.T("Choose a mod to see what it changes."), 9.5f, Theme.Muted);
        }
        else
        {
            var mf = row.Mod?.Manifest ?? row.Manifest;
            var image = PreviewOf(row);
            if (image != null)
            {
                var width = Math.Min(wrap, image.Width);
                var picture = new PictureBox
                {
                    Image = image, SizeMode = PictureBoxSizeMode.Zoom, Margin = new Padding(0, 0, 0, 8),
                    Size = new Size(width, (int)((long)image.Height * width / Math.Max(1, image.Width))),
                };
                inner.Controls.Add(picture);
            }
            Add(row.Name + (string.IsNullOrEmpty(row.Version) ? "" : " v" + row.Version), 11.5f, Theme.Text, FontStyle.Bold);
            if (row.Author != null) Add(row.Author, 9.5f, Theme.Secondary);
            var description = mf?.Description ?? row.Online?.Description ?? "";
            if (description.Length > 0) Add(description, 9.5f, Theme.Secondary, top: 4);
            foreach (var w in row.Warnings) Add("⚠ " + w.TrimStart('⚠', ' '), 9.5f, Theme.Pending, FontStyle.Bold, 4);
            if (mf != null)
            {
                var files = ModStore.DescribeFiles(mf);
                Add(files.Count == 0 ? Tr.T("Changes no game file (textures only).") : Tr.T("Changes:") + "\n• " + string.Join("\n• ", files), 9f, Theme.Secondary, top: 6);
                if (row.Mod?.Textures() != null) Add(Tr.T("Has its own textures, played while the mod is on."), 9f, Theme.Secondary);
                if (mf.Requires.Count > 0) Add(Tr.T("Needs: ") + string.Join(", ", mf.Requires), 9f, Theme.Muted);
                if (mf.Conflicts.Count > 0) Add(Tr.T("Not together with: ") + string.Join(", ", mf.Conflicts), 9f, Theme.Muted);
                if (mf.AppMin.Length > 0) Add(Tr.F("For SB3Utage %s and newer.", mf.AppMin), 9f, Theme.Muted);
                if (mf.License.Length > 0) Add(Tr.T("License: ") + mf.License, 9f, Theme.Muted);
            }
            if (row.Mod != null) Add(row.Mod.Id + " · " + Tr.Printf("%.1f MB", row.Mod.Size / 1e6), 9f, Theme.Muted, top: 4);
            else if (row.File != null) Add(row.File, 9f, Theme.Muted, top: 4);
            else if (row.Online != null) Add(row.Online.Id + (row.Online.Size > 0 ? " · " + Ui.Mb(row.Online.Size) : ""), 9f, Theme.Muted, top: 4);
        }
        details.Controls.Add(inner);
        details.ResumeLayout();
    }

    /// <summary>The picture of an installed mod, or of a package on this PC; null without one.</summary>
    private static Image? PreviewOf(ModRow row)
    {
        try
        {
            byte[]? bytes = null;
            if (row.Mod != null && File.Exists(row.Mod.Preview)) bytes = File.ReadAllBytes(row.Mod.Preview);
            else if (row.File != null)
            {
                using var pkg = ModPackage.Open(row.File);
                bytes = pkg.Preview();
            }
            return bytes == null ? null : Image.FromStream(new MemoryStream(bytes));
        }
        catch (Exception e) when (e is IOException or ArgumentException or OutOfMemoryException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    private void ShowActions(ModRow? row)
    {
        actions.SuspendLayout();
        foreach (Control c in actions.Controls.Cast<Control>().ToList()) c.Dispose();
        actions.Controls.Clear();
        if (row?.Kind == ModRow.RowKind.Installed)
        {
            var entries = data.Plan?.Entries ?? new List<ModStore.Entry>();
            var at = entries.FindIndex(e => e.Mod.Id == row.Mod!.Id);
            AddAction(row.On ? Tr.T("Turn Off") : Tr.T("Turn On"), row.On ? FlatButton.Kind.Plain : FlatButton.Kind.Primary, row.On ? Theme.IconCancel : Theme.IconCheck, () => SetOn(row, !row.On));
            AddAction(Tr.T("Move Up"), FlatButton.Kind.Plain, Theme.IconUp, () => MoveMod(row, -1), can: at > 0);
            AddAction(Tr.T("Move Down"), FlatButton.Kind.Plain, Theme.IconDown, () => MoveMod(row, 1), can: at >= 0 && at < entries.Count - 1);
            AddAction(Tr.T("Remove"), FlatButton.Kind.Danger, Theme.IconDelete, () => Remove(row), noGame: true);
        }
        else if (row?.Kind == ModRow.RowKind.Available && row.Installable)
        {
            var update = row.State?.StartsWith(Tr.T("Update · "), StringComparison.Ordinal) == true;
            var label = (update ? Tr.T("Update") : Tr.T("Install")) + (row.Online != null && row.Online.Size > 0 ? " (" + Ui.Mb(row.Online.Size) + ")" : "");
            AddAction(label, FlatButton.Kind.Primary, row.Online != null ? Theme.IconDownload : Theme.IconCheck, () => _ = InstallRow(row), noGame: true);
        }
        actions.ResumeLayout();
        SetState(busy, running);
    }

    /// <summary>What an action button needs besides the window being free: the game closed, a condition of its own.</summary>
    private sealed record ActionNeeds(bool NoGame, bool Can);

    private FlatButton AddAction(string text, FlatButton.Kind style, string glyph, Action run, bool noGame = false, bool can = true)
    {
        var button = new FlatButton(text, style, glyph) { BackColor = Theme.Card, Tag = new ActionNeeds(noGame, can) };
        button.Click += (_, _) =>
        {
            if (!busy) run();
        };
        actions.Controls.Add(button);
        return button;
    }

    private void ShowTextures()
    {
        texRows.SuspendLayout();
        foreach (Control c in texRows.Controls.Cast<Control>().ToList()) c.Dispose();
        texRows.Controls.Clear();
        texRows.RowStyles.Clear();
        // The texts beside the folder's Open and on/off: the card's inside less their width.
        var wrap = Math.Max(S(240), ClientSize.Width - S(8) - texturesCard.Padding.Horizontal - S(200));
        var row = 0;
        var number = 0;
        foreach (var line in data.Textures)
        {
            var text = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Dock = DockStyle.Fill, Margin = new Padding(line.Indent ? S(28) : 0, line.Indent ? 0 : 6, 0, line.Indent ? 0 : 2) };
            var heading = NewLabel(line.Indent ? 9.5f : 10.5f, line.Indent ? Theme.Secondary : Theme.Text, FontStyle.Bold);
            heading.Text = line.Indent ? "• " + line.Title : ++number + ".  " + line.Title;
            heading.MaximumSize = new Size(wrap, 0);
            heading.Margin = new Padding(0, 0, 0, line.Indent ? 0 : 2);
            text.Controls.Add(heading);
            if (line.Text.Length > 0)
            {
                var body = NewLabel(9f, Theme.Muted);
                body.Text = line.Text;
                body.MaximumSize = new Size(wrap, 0);
                body.Margin = new Padding(line.Indent ? S(10) : S(22), 0, 0, 2);
                text.Controls.Add(body);
            }
            if (line.Warning != null)
            {
                var warning = NewLabel(9f, Theme.Pending, FontStyle.Bold);
                warning.Text = line.Warning;
                warning.MaximumSize = new Size(wrap, 0);
                warning.Margin = new Padding(line.Indent ? S(10) : S(22), 0, 0, 2);
                text.Controls.Add(warning);
            }
            texRows.Controls.Add(text, 0, row);
            if (line.Folder)
            {
                var side = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 6, 0, 0), Anchor = AnchorStyles.Top | AnchorStyles.Right };
                var open = new FlatButton(Tr.T("Open"), FlatButton.Kind.Ghost, Theme.IconFolder) { BackColor = Theme.Card };
                open.Click += (_, _) => Ui.OpenFolder(setup.Layout.TextureDir);
                var toggle = new Toggle { Checked = data.PlayerTextures, Margin = new Padding(8, 4, 0, 0), Size = new Size(S(46), S(26)), AccessibleName = Tr.T("Use your texture folder") };
                toggle.CheckedChanged += (_, _) =>
                {
                    if (busy || toggle.Checked == data.PlayerTextures) return;
                    try
                    {
                        setup.Textures.SetPlayerTextures(toggle.Checked);
                    }
                    catch (Exception e) when (e is IOException or UnauthorizedAccessException)
                    {
                        Ui.Error(FindForm(), Tr.T("Couldn't save the setting"), e.Message, setup.Layout.ConfigPath);
                    }
                    Reload();
                };
                side.Controls.Add(open);
                side.Controls.Add(toggle);
                texRows.Controls.Add(side, 1, row);
            }
            ++row;
        }
        texRows.ResumeLayout();
        SetState(busy, running);
    }

    // --- changing the list --------------------------------------------------------------------------

    private void SetOn(ModRow row, bool on)
    {
        if (busy || data.Plan == null || row.Mod == null) return;
        var entries = data.Plan.Entries;
        var entry = entries.FirstOrDefault(e => e.Mod.Id == row.Mod.Id);
        if (entry == null) return;
        entry.On = on;
        Save(entries);
    }

    private void MoveMod(ModRow row, int by)
    {
        if (busy || data.Plan == null || row.Mod == null) return;
        var entries = data.Plan.Entries;
        var at = entries.FindIndex(e => e.Mod.Id == row.Mod.Id);
        var to = at + by;
        if (at < 0 || to < 0 || to >= entries.Count) return;
        (entries[at], entries[to]) = (entries[to], entries[at]);
        Save(entries);
    }

    private void Save(List<ModStore.Entry> entries)
    {
        try
        {
            setup.Mods.Save(entries);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            Ui.Error(FindForm(), Tr.T("Couldn't save the setting"), e.Message, setup.Layout.SettingsPath);
        }
        Reload();
    }

    private void Remove(ModRow row)
    {
        if (row.Mod == null || host.GameInTheWay()) return;
        var mod = row.Mod;
        if (!Ui.Confirm(FindForm(), Tr.T("Remove ") + mod.Name + "?", setup.Mods.IsOurs(mod)
                    ? Tr.T("Its files are deleted from this PC. You can download it again from the Mod Library.")
                    : Tr.F("Its files are deleted from %s. You can install it again later.", setup.Mods.Home),
                Tr.T("Remove"), danger: true))
        {
            return;
        }
        host.StartWork(Tr.T("Remove ") + mod.Name, cancellable: false);
        Task.Run(() => setup.Mods.Remove(mod.Id)).ContinueWith(t =>
        {
            host.EndWork();
            if (t.Exception != null) Ui.Error(FindForm(), Tr.T("Couldn't remove the mod"), t.Exception.InnerException?.Message ?? t.Exception.Message, mod.Dir);
            selectedKey = null;
            Reload(rescan: true);
        }, TaskScheduler.FromCurrentSynchronizationContext());
    }

    // --- installing ---------------------------------------------------------------------------------

    private void ChooseFile()
    {
        using var dialog = new OpenFileDialog
        {
            Title = Tr.T("Choose a .sb3umod file"),
            Filter = Tr.T("SB3Utage mod") + " (*.sb3umod)|*.sb3umod|" + Tr.T("All files") + " (*.*)|*.*",
            InitialDirectory = PatchCatalog.DownloadsFolder() ?? "",
            Multiselect = true,
        };
        if (dialog.ShowDialog(FindForm()) == DialogResult.OK) _ = InstallFiles(dialog.FileNames);
    }

    /// <summary>Installs chosen or dropped packages, each read and confirmed first.</summary>
    public async Task InstallFiles(IEnumerable<string> files)
    {
        foreach (var file in files)
        {
            if (busy) return;
            ModPackage.Manifest mf;
            try
            {
                mf = await Task.Run(() => ModStore.ReadPackage(file));
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException)
            {
                Ui.Error(FindForm(), Tr.T("Can't use this file"), e.Message, file);
                continue;
            }
            if (!Confirm(mf)) continue;
            if (!await Install(file, null, mf.Name)) return;
        }
    }

    private Task<bool> InstallRow(ModRow row)
    {
        if (row.Online != null) return Install(null, row.Online, row.Online.Name);
        if (row.File != null && row.Manifest != null && Confirm(row.Manifest)) return Install(row.File, null, row.Manifest.Name);
        return Task.FromResult(false);
    }

    /// <summary>What the package is and what installing it does; true when the player chose Install.</summary>
    private bool Confirm(ModPackage.Manifest mf)
    {
        var text = new List<string>();
        if (mf.Author.Length > 0) text.Add(Tr.T("by ") + mf.Author);
        if (mf.Description.Length > 0) text.Add(mf.Description);
        var have = setup.Mods.Find(mf.Id);
        if (have != null)
        {
            text.Add(ModPackage.CompareVersions(mf.Version, have.Version) > 0
                ? Tr.F("Updates the installed v%s.", have.Version) : Tr.F("Replaces the installed v%s.", have.Version));
        }
        if (mf.AppMin.Length > 0 && ModPackage.CompareVersions(setup.Mods.AppVersion, mf.AppMin) < 0)
        {
            text.Add(Tr.F("Needs SB3Utage %s or newer.", mf.AppMin) + " " + Tr.T("It installs, but stays off until the app is updated."));
        }
        return Ui.Confirm(FindForm(), mf.Name + (mf.Version.Length == 0 ? "" : " v" + mf.Version), string.Join("\n\n", text), Tr.T("Install"));
    }

    /// <summary>Installs `file`, or downloads `online` and installs it, with progress; the mod goes on top, ticked.</summary>
    private async Task<bool> Install(string? file, PatchCatalog.OnlineMod? online, string name)
    {
        if (host.GameInTheWay()) return false;
        var token = host.StartWork(Tr.T("Installing ") + name, cancellable: online != null);
        host.WorkProgress(-1, online != null ? Tr.T("Starting…") : Tr.T("Checking the mod…"));
        string? failure = null;
        Exception? cause = null;
        ModStore.Installed? done = null;
        try
        {
            if (online != null)
            {
                await Task.Run(() => ModLibrary.AppLink(online, setup.Early, token, setup.Mods.AppVersion));
                done = await setup.Mods.Download(online, (got, total) => host.WorkProgress(total > 0 ? (int)(got * 1000 / total) : -1,
                    Tr.F("Downloading… %d of %d MB", got >> 20, total >> 20)), token);
            }
            else
            {
                done = await Task.Run(() => setup.Mods.Install(file!));
            }
            if (done != null) setup.Mods.AddOnTop(done.Id);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or HttpRequestException)
        {
            failure = e.Message;
            cause = e;
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            // stopped by the player
        }
        var stopped = token.IsCancellationRequested;
        host.EndWork();
        if (done != null) selectedKey = "i:" + done.Id;
        Reload(rescan: true);
        if (failure != null)
        {
            Ui.Error(FindForm(), Tr.T("The mod couldn't be installed"), failure, (file ?? (online?.AppOnlyIndex != null ? online.Id : online?.Url)) + "\n\n" + cause);
            return false;
        }
        if (stopped)
        {
            Ui.Message(FindForm(), Tr.T("Stopped"), Tr.T("Stopped. Install again to carry on."));
            return false;
        }
        if (done != null) host.Notice(done.Name + Tr.T(" is installed and on."));
        return done != null;
    }

    // --- layout -------------------------------------------------------------------------------------

    protected override void OnResize(EventArgs eventargs)
    {
        base.OnResize(eventargs);
        column.MaximumSize = new Size(ClientSize.Width, 0);
        column.Width = ClientSize.Width;
        // The card's inside: the column's width less its padding and the card's.
        var inside = Math.Max(S(240), ClientSize.Width - S(6) - modsCard.Padding.Horizontal - S(2));
        var detailsWidth = Math.Clamp(ClientSize.Width * 34 / 100, S(220), S(340));
        if (modsCard.Controls.Count > 0 && modsCard.Controls[0] is TableLayoutPanel grid && grid.ColumnStyles.Count > 1)
        {
            grid.ColumnStyles[1].Width = detailsWidth;
        }
        // The hint and the note sit in the list's column; the texture order's hint across its card.
        foreach (var label in new[] { hint, note }) label.MaximumSize = new Size(Math.Max(S(200), inside - detailsWidth - S(10)), 0);
        texHint.MaximumSize = new Size(inside, 0);
        list.Height = details.Height = S(330);
        library.Layout(detailsWidth, S(330), inside);
    }

    private int laidWidth;

    protected override void OnSizeChanged(EventArgs e)
    {
        base.OnSizeChanged(e);
        // Wrapped texts in the details and the texture order are made again at a new width.
        if (Math.Abs(ClientSize.Width - laidWidth) < S(40) || !IsHandleCreated) return;
        laidWidth = ClientSize.Width;
        BeginInvoke(() =>
        {
            if (IsDisposed) return;
            ShowDetails(list.SelectedRow);
            library.Relayout();
            ShowTextures();
        });
    }
}
