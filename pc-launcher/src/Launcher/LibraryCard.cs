namespace SB3Utage.Launcher;

/// <summary>
/// The Mods tab's Mod Library card (the Android app's LibraryPage): the library's mods in the mod list's look, a search,
/// "Fits my game" (the patch in use) and "Updates" (installed mods with a newer version); beside the list the chosen
/// mod's picture and details, Install or Update under it. Installing goes through ModsPage.Install
/// (ModStore.Download: size and SHA-256 checked, then the normal .sb3umod install).
/// </summary>
internal sealed class LibraryCard
{
    private static readonly TimeSpan RefreshAfter = TimeSpan.FromMinutes(5);
    private const int ShownMax = 200;

    private readonly GameSetup setup;
    private readonly Func<PatchCatalog.OnlineMod, string, Task<bool>> install;
    public readonly TableLayoutPanel Body = new() { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Dock = DockStyle.Fill, Margin = new Padding(0), Padding = new Padding(0) };
    private readonly Label title = NewLabel(13f, Theme.Text, FontStyle.Bold), status = NewLabel(9.5f, Theme.Muted), baseLine = NewLabel(9f, Theme.Muted), earlyLine = NewLabel(9f, Theme.Muted);
    private readonly FlatButton refresh = new("", FlatButton.Kind.Ghost, Theme.IconRefresh);
    private readonly TextBox search = new();
    private readonly Toggle fits = new(), updates = new();
    private readonly Label fitsLabel = NewLabel(9.5f, Theme.Secondary), updatesLabel = NewLabel(9.5f, Theme.Secondary);
    private readonly FlatButton earlyButton = new("", FlatButton.Kind.Ghost);
    private readonly ModList list = new();
    private readonly Panel details = new();
    private readonly FlowLayoutPanel filters = new(), actions = new(), early = new();
    private readonly System.Windows.Forms.Timer typing = new() { Interval = 250 };

    private ModLibrary.Listing? listing;
    private ModStore.Plan? plan;
    private string? catalog;
    private bool catalogDone, loading, busy, running;
    private DateTime loadedAt;
    private string? selectedKey;
    private int previewGeneration;

    public LibraryCard(GameSetup setup, Func<PatchCatalog.OnlineMod, string, Task<bool>> install)
    {
        this.setup = setup;
        this.install = install;
        Body.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        Body.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 300));
        refresh.Margin = new Padding(0);
        refresh.Anchor = AnchorStyles.Top | AnchorStyles.Right;
        refresh.BackColor = Theme.Card;
        refresh.Click += (_, _) =>
        {
            if (!busy) Refresh(force: true);
        };
        Body.Controls.Add(title, 0, 0);
        Body.Controls.Add(refresh, 1, 0);
        Body.SetRowSpan(refresh, 2);
        Body.Controls.Add(status, 0, 1);

        search.BorderStyle = BorderStyle.FixedSingle;
        search.BackColor = Theme.Raised;
        search.ForeColor = Theme.Text;
        search.Font = Theme.Font(10f);
        search.Width = 260;
        search.Margin = new Padding(0, 4, 16, 0);
        search.TextChanged += (_, _) =>
        {
            typing.Stop();
            typing.Start();
        };
        typing.Tick += (_, _) =>
        {
            typing.Stop();
            Redraw(plan);
        };
        filters.AutoSize = true;
        filters.WrapContents = false;
        filters.Dock = DockStyle.Fill;
        filters.Margin = new Padding(0, 6, 0, 0);
        filters.Controls.Add(search);
        foreach (var (toggle, label) in new[] { (fits, fitsLabel), (updates, updatesLabel) })
        {
            toggle.Margin = new Padding(0, 4, 6, 0);
            toggle.Size = new Size(46, 26);
            toggle.CheckedChanged += (_, _) => Redraw(plan);
            label.Margin = new Padding(0, 8, 16, 0);
            label.Click += (_, _) => toggle.Checked = !toggle.Checked;
            filters.Controls.Add(toggle);
            filters.Controls.Add(label);
        }
        Body.Controls.Add(filters, 0, 2);
        Body.SetColumnSpan(filters, 2);
        Body.Controls.Add(baseLine, 0, 3);
        Body.SetColumnSpan(baseLine, 2);
        early.AutoSize = true;
        early.WrapContents = false;
        early.Dock = DockStyle.Fill;
        early.Margin = new Padding(0);
        earlyLine.Margin = new Padding(0, 6, 10, 0);
        earlyButton.Margin = new Padding(0);
        earlyButton.Padding = new Padding(8, 3, 8, 3);
        earlyButton.BackColor = Theme.Card;
        earlyButton.Click += (_, _) => AskCode();
        early.Controls.Add(earlyLine);
        early.Controls.Add(earlyButton);
        Body.Controls.Add(early, 0, 4);
        Body.SetColumnSpan(early, 2);

        list.Height = 320;
        list.Dock = DockStyle.Fill;
        list.Margin = new Padding(0, 8, 10, 6);
        list.SelectedIndexChanged += (_, _) =>
        {
            if (list.SelectedRow is { } row)
            {
                selectedKey = row.Key;
                ShowDetails(row);
                ShowActions(row);
            }
        };
        list.Activate += row =>
        {
            if (row.Installable && row.Online != null && !busy) _ = install(row.Online, row.Name);
        };
        details.AutoScroll = true;
        details.Dock = DockStyle.Fill;
        details.Height = 320;
        details.Margin = new Padding(0, 8, 0, 6);
        details.BackColor = Theme.Card;
        Theme.DarkControl(details);
        Body.Controls.Add(list, 0, 5);
        Body.Controls.Add(details, 1, 5);
        actions.AutoSize = true;
        actions.WrapContents = false;
        actions.Dock = DockStyle.Fill;
        actions.Margin = new Padding(0, 4, 0, 0);
        Body.Controls.Add(actions, 0, 6);
        Body.SetColumnSpan(actions, 2);
    }

    private static Label NewLabel(float size, Color color, FontStyle style = FontStyle.Regular) =>
        new() { AutoSize = true, Font = Theme.Font(size, style), ForeColor = color, Margin = new Padding(0, 0, 0, 4) };

    private string CacheDir => Path.Combine(setup.Mods.Home, ".library");

    public void ApplyTexts()
    {
        title.Text = Tr.T("Mod Library");
        refresh.Text = Tr.T("Refresh");
        search.PlaceholderText = Tr.T("Search mods, characters, authors");
        fitsLabel.Text = Tr.T("Fits my game");
        updatesLabel.Text = Tr.T("Updates");
        fits.AccessibleName = fitsLabel.Text;
        updates.AccessibleName = updatesLabel.Text;
        Redraw(plan);
    }

    /// <summary>The online list as the window has it: it may say where the library is.</summary>
    public void SetCatalog(string? json, bool done)
    {
        // The first answer, or the list after a failed fetch: the library's place may have come with it.
        var first = done && (!catalogDone || (catalog == null && json != null));
        catalog = json;
        catalogDone = done;
        if (first && (listing == null || listing.Source != ModLibrary.IndexUrl(json))) Load();
    }

    /// <summary>Reads the library again unless a read is under way or a fresh one is there (`force`: always).</summary>
    public void Refresh(bool force = false)
    {
        if (!force && (loading || (listing != null && DateTime.Now - loadedAt < RefreshAfter))) return;
        if (!force && !catalogDone && ModLibrary.IndexUrl(null) == null) return;  // its place comes with the online list
        Load();
    }

    private async void Load()
    {
        if (loading) return;
        loading = true;
        loadedAt = DateTime.Now;
        Redraw(plan);
        var json = catalog;
        try
        {
            setup.Mods.EnsureHome();
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // the cache is then not written: the list still shows
        }
        var got = await Task.Run(() => ModLibrary.Load(CacheDir, json, member: setup.Early, app: setup.Mods.AppVersion));
        loading = false;
        if (Body.IsDisposed) return;
        listing = got;
        loadedAt = DateTime.Now;
        Changed?.Invoke();
        Redraw(plan);
    }

    /// <summary>The list came or changed: the Mods card's update line follows.</summary>
    public event Action? Changed;

    public void SetState(bool isBusy, bool isRunning)
    {
        busy = isBusy;
        running = isRunning;
        foreach (Control c in actions.Controls) c.Enabled = !busy && !running && c.Tag is true;
        list.Enabled = !busy;
        refresh.Enabled = !busy && !loading;
        earlyButton.Enabled = !busy && !loading;
    }

    /// <summary>Installed mods with a newer version in the library.</summary>
    public int Updates(ModStore.Plan? p)
    {
        if (listing == null || p == null) return 0;
        var have = p.Entries.ToDictionary(e => e.Mod.Id, e => e.Mod);
        return listing.Mods.Count(e => have.TryGetValue(e.Id, out var m) && ModPackage.CompareVersions(e.Version, m.Version) > 0
                                       && !ModLibrary.TooNew(e, setup.Mods.AppVersion));
    }

    // --- showing ------------------------------------------------------------------------------------------

    public void Redraw(ModStore.Plan? current)
    {
        plan = current;
        if (Body.IsDisposed) return;
        string where;
        if (listing == null) where = loading ? Tr.T("Reading the mod library…") : Tr.T("The mod library isn't read yet.");
        else if (listing.Source == null) where = Tr.T("No mod library is set yet: these are the online list's mods.");
        else
        {
            var host = Uri.TryCreate(listing.Source, UriKind.Absolute, out var u) ? u.Authority : listing.Source;
            var when = listing.Fetched?.ToString("g") ?? "";
            where = listing.Stale ? Tr.F("The mod library (%s) can't be reached: the list from %s shows.", host, when)
                : listing.Error != null && listing.Mods.Count == 0 ? Tr.F("The mod library (%s) can't be read: %s", host, listing.Error)
                : Tr.F("%d mods from %s · %s", listing.Mods.Count, host, when);
        }
        status.Text = where + (loading && listing != null ? "  ·  " + Tr.T("Refreshing…") : "");
        status.ForeColor = listing != null && (listing.Stale || listing.Error != null) ? Theme.Pending : Theme.Muted;
        var baseTag = plan?.BaseTag ?? "jp";
        baseLine.Text = Tr.F("Your game: %s. \"Fits my game\" shows the mods made for it.", BaseName(plan));
        early.Visible = listing?.Source != null;
        if (early.Visible)
        {
            var member = setup.Early.Code != null || setup.Early.HasMembershipCode;
            var mods = listing!.Mods.Count(e => e.Early);
            earlyLine.Text = !member ? Tr.T("Early access mods are for members. Enter your code to see them.")
                : listing.EarlyError ?? (mods == 0 ? Tr.T("No early access mods right now.") : Tr.F("Early access: %d mods in the list.", mods));
            earlyLine.ForeColor = member && listing.EarlyError != null ? Theme.Pending : Theme.Muted;
            earlyButton.Text = member ? Tr.T("Change the code") : Tr.T("Enter the code");
        }
        var count = Updates(plan);
        updatesLabel.Text = count > 0 ? Tr.F("Updates (%d)", count) : Tr.T("Updates");

        var installed = plan?.Entries.ToDictionary(e => e.Mod.Id, e => e.Mod) ?? new Dictionary<string, ModStore.Installed>();
        var rows = new List<ModRow>();
        var query = search.Text.Trim().ToLowerInvariant();
        var words = query.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        var shown = new List<ModLibrary.Entry>();
        foreach (var e in listing?.Mods ?? new List<ModLibrary.Entry>())
        {
            if (words.Length > 0)
            {
                var hay = e.Haystack();
                if (!words.All(hay.Contains)) continue;
            }
            if (fits.Checked && ModLibrary.Misfit(e, baseTag, setup.Mods.AppVersion) != null) continue;
            var have = installed.GetValueOrDefault(e.Id);
            if (updates.Checked && (have == null || ModPackage.CompareVersions(e.Version, have.Version) <= 0)) continue;
            shown.Add(e);
        }
        bool IsUpdate(ModLibrary.Entry e) => installed.TryGetValue(e.Id, out var m) && ModPackage.CompareVersions(e.Version, m.Version) > 0;
        shown.Sort((a, b) =>
        {
            var ua = IsUpdate(a) ? 0 : 1;
            var ub = IsUpdate(b) ? 0 : 1;
            if (ua != ub) return ua - ub;
            var byDate = string.CompareOrdinal(b.Updated, a.Updated);
            return byDate != 0 ? byDate : string.Compare(a.Name, b.Name, StringComparison.OrdinalIgnoreCase);
        });
        // What isn't open yet, on top: characters that are announced, then early access mods with their day (for who isn't a member).
        var closed = (listing?.Soon ?? new List<ModLibrary.Entry>()).Where(e => !updates.Checked && words.All(e.Haystack().Contains)).ToList();
        foreach (var announced in new[] { true, false })
        {
            var group = closed.Where(e => e.Announced == announced).ToList();
            if (group.Count == 0) continue;
            rows.Add(new ModRow { Kind = ModRow.RowKind.Header, Name = Tr.T(announced ? "Coming soon" : "Early access") });
            rows.AddRange(group.Select(ClosedRow));
        }
        if (closed.Count > 0 && shown.Count > 0) rows.Add(new ModRow { Kind = ModRow.RowKind.Header, Name = Tr.T("Available") });
        foreach (var e in shown.Take(ShownMax)) rows.Add(Row(e, installed.GetValueOrDefault(e.Id), baseTag));
        if (shown.Count == 0 && closed.Count == 0 && listing != null)
        {
            rows.Add(new ModRow { Kind = ModRow.RowKind.Note, Name = listing.Mods.Count == 0 ? Tr.T("The library has no mods yet.") : Tr.T("No mod matches.") });
        }
        if (shown.Count > ShownMax) rows.Add(new ModRow { Kind = ModRow.RowKind.Note, Name = Tr.F("%d of %d shown: search to find the others.", ShownMax, shown.Count) });
        list.SetRows(rows, selectedKey);
        ShowDetails(list.SelectedRow);
        ShowActions(list.SelectedRow);
    }

    /// <summary>A mod of Listing.Soon: when it opens, and nothing to install.</summary>
    private ModRow ClosedRow(ModLibrary.Entry e) => new()
    {
        Kind = ModRow.RowKind.Available, Key = "l:" + e.Id, Name = e.Name, Author = e.Author.Length > 0 ? Tr.T("by ") + e.Author : null,
        About = e.Early ? "EARLY ACCESS" : null, State = ModLibrary.OpensLine(e, listing), StateColor = Theme.Pending, Library = e, Installable = false,
    };

    private ModRow Row(ModLibrary.Entry e, ModStore.Installed? have, string baseTag)
    {
        var misfit = ModLibrary.Misfit(e, baseTag, setup.Mods.AppVersion);
        var tooNew = ModLibrary.TooNew(e, setup.Mods.AppVersion);
        var newer = have == null || ModPackage.CompareVersions(e.Version, have.Version) > 0;
        string state;
        Color color;
        if (!newer)
        {
            state = Tr.T("Installed") + (have!.Version.Length == 0 ? "" : " · v" + have.Version);
            color = Theme.Success;
        }
        else if (tooNew)
        {
            state = misfit!;
            color = Theme.Muted;
        }
        else if (have != null)
        {
            state = Tr.F("Update available: v%s → v%s", have.Version, e.Version);
            color = Theme.Pending;
        }
        else if (misfit != null)
        {
            state = misfit;
            color = Theme.Danger;
        }
        else
        {
            state = Tr.T("Download") + (e.Size > 0 ? " · " + Ui.Mb(e.Size) : "");
            color = Theme.Pending;
        }
        var about = string.Join(" · ", (e.Early ? new[] { "EARLY ACCESS", ModLibrary.OpensLine(e, listing) } : Array.Empty<string>()).Where(t => t.Length > 0).Concat(e.Characters).Concat(e.Tags.Where(t => t != "character").Select(Tr.T)));
        return new ModRow
        {
            Kind = ModRow.RowKind.Available, Key = "l:" + e.Id, Name = e.Name, Version = e.Version,
            Author = e.Author.Length > 0 ? Tr.T("by ") + e.Author : null, About = about.Length > 0 ? about : null,
            State = state, StateColor = color, Online = e.Online(), Installable = newer && !tooNew, Library = e, Mod = have,
        };
    }

    private void ShowDetails(ModRow? row)
    {
        details.SuspendLayout();
        foreach (Control c in details.Controls.Cast<Control>().ToList())
        {
            if (c is TableLayoutPanel t)
            {
                foreach (var p in t.Controls.OfType<PictureBox>()) p.Image?.Dispose();
            }
            c.Dispose();
        }
        details.Controls.Clear();
        var inner = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Dock = DockStyle.Top, Margin = new Padding(0), Padding = new Padding(4, 0, 8, 0), BackColor = Theme.Card };
        var wrap = Math.Max(200, details.ClientSize.Width - 24);
        Label Add(string text, float size, Color color, FontStyle style = FontStyle.Regular, int top = 0)
        {
            var label = NewLabel(size, color, style);
            label.Text = text;
            label.MaximumSize = new Size(wrap, 0);
            label.Margin = new Padding(0, top, 0, 4);
            inner.Controls.Add(label);
            return label;
        }
        var e = row?.Library;
        if (e == null)
        {
            Add(Tr.T("Choose a mod to see what it changes."), 9.5f, Theme.Muted);
        }
        else
        {
            var picture = new PictureBox { SizeMode = PictureBoxSizeMode.Zoom, Margin = new Padding(0, 0, 0, 8), Size = new Size(wrap, wrap * 9 / 16), Visible = e.Preview != null };
            inner.Controls.Add(picture);
            if (e.Preview != null) LoadPreview(picture, e.Preview);
            Add(e.Name + (e.Closed ? "" : " v" + e.Version), 11.5f, Theme.Text, FontStyle.Bold);
            if (e.Early) Add("EARLY ACCESS", 9f, Theme.Pending, FontStyle.Bold);
            if (ModLibrary.OpensLine(e, listing) is { Length: > 0 } opens) Add(opens, 9.5f, Theme.Pending);
            if (e.Author.Length > 0) Add(Tr.T("by ") + e.Author, 9.5f, Theme.Secondary);
            if (e.Description.Length > 0) Add(e.Description, 9.5f, Theme.Secondary, top: 4);
            if (e.Announced)
            {
                Add(Tr.T("The file is still locked"), 9.5f, Theme.Secondary, top: 4);
                if (e.Note.Length > 0) Add(e.Note, 9.5f, Theme.Secondary);
            }
            else if (e.Closed)
            {
                Add(Tr.T("Members can install it earlier. From that day on it is free for everybody."), 9.5f, Theme.Secondary, top: 4);
            }
            var misfit = ModLibrary.Misfit(e, plan?.BaseTag ?? "jp", setup.Mods.AppVersion);
            if (misfit != null)
            {
                Add("⚠ " + misfit + " " + (ModLibrary.TooNew(e, setup.Mods.AppVersion) ? Tr.T("Update SB3Utage to install it.")
                    : Tr.T("It installs, but may not play with the patch in use.")), 9.5f, Theme.Pending, FontStyle.Bold, 4);
            }
            if (ModLibrary.NewestLine(e, setup.Mods.AppVersion) is { } newest) Add(newest, 9.5f, Theme.Muted, top: 4);
            if (e.Characters.Count > 0) Add(Tr.T("Characters: ") + string.Join(", ", e.Characters), 9f, Theme.Secondary, top: 6);
            // The index's kind words (model, motion, …) in the player's language when id.txt has them.
            if (e.Tags.Count > 0) Add(Tr.T("Kind: ") + string.Join(", ", e.Tags.Select(Tr.T)), 9f, Theme.Secondary);
            if (e.Touches.Count > 0) Add(Tr.T("Changes:") + "\n• " + string.Join("\n• ", e.Touches.Select(t => t.StartsWith("rom/", StringComparison.Ordinal) ? t[4..] : t)), 9f, Theme.Secondary, top: 4);
            else if (e.HasTextures) Add(Tr.T("Changes no game file (textures only)."), 9f, Theme.Secondary, top: 4);
            if (e.Requires.Count > 0) Add(Tr.T("Needs: ") + string.Join(", ", e.Requires), 9f, Theme.Muted);
            if (e.Conflicts.Count > 0) Add(Tr.T("Not together with: ") + string.Join(", ", e.Conflicts), 9f, Theme.Muted);
            if (e.AppMin.Length > 0) Add(Tr.F("For SB3Utage %s and newer.", e.AppMin), 9f, Theme.Muted);
            if (e.License.Length > 0) Add(Tr.T("License: ") + e.License, 9f, Theme.Muted);
            if (e.Versions.Count > 1 || (e.Versions.Count == 1 && e.Versions[0].Notes.Length > 0))
            {
                Add(Tr.T("Versions:") + string.Concat(e.Versions.Select(v => "\n• v" + v.Number + (v.Date.Length > 0 ? " · " + v.Date : "") + (v.Notes.Length > 0 ? " · " + v.Notes : ""))), 9f, Theme.Muted, top: 4);
            }
            Add(e.Id + (e.Size > 0 ? " · " + Ui.Mb(e.Size) : "") + (e.Updated.Length > 0 ? " · " + e.Updated : "") + (e.Sha256.Length >= 8 ? " · sha256 " + e.Sha256[..8] : ""), 9f, Theme.Muted, top: 4);
            if (row!.Mod != null) Add(Tr.T("Installed: ") + "v" + row.Mod.Version, 9f, Theme.Muted);
        }
        details.Controls.Add(inner);
        details.ResumeLayout();
    }

    private async void LoadPreview(PictureBox picture, string url)
    {
        var mine = ++previewGeneration;
        var bytes = await ModLibrary.Preview(CacheDir, url);
        if (mine != previewGeneration || picture.IsDisposed || bytes == null) return;
        try
        {
            var image = Image.FromStream(new MemoryStream(bytes));
            picture.Image = image;
            picture.Height = (int)((long)image.Height * picture.Width / Math.Max(1, image.Width));
        }
        catch (Exception e) when (e is ArgumentException or OutOfMemoryException)
        {
            picture.Visible = false;
        }
    }

    private void ShowActions(ModRow? row)
    {
        actions.SuspendLayout();
        foreach (Control c in actions.Controls.Cast<Control>().ToList()) c.Dispose();
        actions.Controls.Clear();
        if (row?.Library is { } e && row.Online != null && row.Installable)
        {
            var label = (row.Mod != null ? Tr.T("Update") : Tr.T("Install")) + (e.Size > 0 ? " (" + Ui.Mb(e.Size) + ")" : "");
            var button = new FlatButton(label, FlatButton.Kind.Primary, Theme.IconDownload) { BackColor = Theme.Card, Tag = true };
            var online = row.Online;
            button.Click += (_, _) =>
            {
                if (!busy) _ = install(online, e.Name);
            };
            actions.Controls.Add(button);
        }
        else if (row?.Library is { Closed: true, Announced: false } && setup.Early.Code == null)
        {
            var button = new FlatButton(Tr.T("Enter the code"), FlatButton.Kind.Plain) { BackColor = Theme.Card, Tag = true };
            button.Click += (_, _) => AskCode();
            actions.Controls.Add(button);
        }
        actions.ResumeLayout();
        SetState(busy, running);
    }

    /// <summary>The code of a member (the library's Membership page), kept until it is changed or removed.</summary>
    private void AskCode()
    {
        var owner = Body.FindForm();
        var member = setup.Early.Code != null || setup.Early.HasMembershipCode;
        using var form = new Form
        {
            Text = Tr.T("Early access"), FormBorderStyle = FormBorderStyle.FixedDialog, StartPosition = FormStartPosition.CenterParent,
            MinimizeBox = false, MaximizeBox = false, ShowInTaskbar = false, BackColor = Theme.Card, Font = Theme.Font(9.5f),
            AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, Padding = new Padding(18), AutoScaleMode = AutoScaleMode.Dpi,
        };
        var inner = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Dock = DockStyle.Fill, BackColor = Theme.Card };
        var text = NewLabel(9.5f, Theme.Secondary);
        text.Text = Tr.T("Members install mods before they open to everybody. Your code is on the Membership page of the website.");
        text.MaximumSize = new Size(form.LogicalToDeviceUnits(440), 0);
        var field = new TextBox { BorderStyle = BorderStyle.FixedSingle, BackColor = Theme.Raised, ForeColor = Theme.Text, Font = Theme.Font(12f), Width = form.LogicalToDeviceUnits(320), Margin = new Padding(0, 8, 0, 4), MaxLength = 40, PlaceholderText = "SB3-XXXXX-XXXXX-XXXXX" };
        var problem = NewLabel(9f, Theme.Pending);
        problem.MaximumSize = text.MaximumSize;
        var buttons = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 10, 0, 0), BackColor = Theme.Card };
        FlatButton Button(string label, FlatButton.Kind kind, Action action)
        {
            var button = new FlatButton(label, kind) { BackColor = Theme.Card };
            button.Click += (_, _) => action();
            buttons.Controls.Add(button);
            return button;
        }
        void Keep(string? code)
        {
            try
            {
                if (!setup.Early.SetCode(code))
                {
                    problem.Text = EarlyAccess.IsMembershipCode(code!) ? EarlyAccess.MembershipCodeHint : Tr.T("That isn't an early access code.");
                    return;
                }
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                problem.Text = e.Message;
                return;
            }
            form.DialogResult = DialogResult.OK;
        }
        form.AcceptButton = Button(Tr.T("Use this code"), FlatButton.Kind.Primary, () => Keep(field.Text.Trim()));
        if (ModLibrary.MembershipPage(listing?.Source) is { } page) Button(Tr.T("Open the Membership page"), FlatButton.Kind.Plain, () => Ui.OpenUrl(page));
        if (member) Button(Tr.T("Remove the code"), FlatButton.Kind.Plain, () => Keep(null));
        form.CancelButton = Button(Tr.T("Cancel"), FlatButton.Kind.Ghost, () => form.DialogResult = DialogResult.Cancel);
        inner.Controls.Add(text);
        inner.Controls.Add(field);
        inner.Controls.Add(problem);
        inner.Controls.Add(buttons);
        form.Controls.Add(inner);
        form.Shown += (_, _) => field.Focus();
        if (form.ShowDialog(owner) == DialogResult.OK) Refresh(force: true);
    }

    private string BaseName(ModStore.Plan? p)
    {
        if (p == null || p.PatchId.Length == 0) return Tr.T("the Japanese game");
        var patch = setup.ActivePatch();
        return patch != null ? patch.Name + " " + patch.Version : p.BaseTag;
    }

    /// <summary>Sizes from the Mods tab's layout: the list's and the details' height and the details' width.</summary>
    public void Layout(int detailsWidth, int height, int labelWidth)
    {
        if (Body.ColumnStyles.Count > 1) Body.ColumnStyles[1].Width = detailsWidth;
        list.Height = details.Height = height;
        status.MaximumSize = baseLine.MaximumSize = new Size(labelWidth, 0);
        earlyLine.MaximumSize = new Size(Math.Max(200, labelWidth - earlyButton.Width - 20), 0);
    }

    /// <summary>The details again at a new width (wrapped texts).</summary>
    public void Relayout() => ShowDetails(list.SelectedRow);
}
