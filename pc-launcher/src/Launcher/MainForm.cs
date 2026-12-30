using System.Diagnostics;

namespace SB3Utage.Launcher;

/// <summary>
/// The launcher's window, laid out as the Android launcher: a title card (the logo, the turning disc, the game's and the
/// patch's state), tabs (Patch, Mods, Game, Kontrol, Settings, About) and Play at the bottom. Patch is HomePage.java's list:
/// No Patch, Full Patch Indo, Full Indo + Sin-Nohara Textures, Descriptions Only and any other the online list or this PC
/// has, to install, update, switch, remove, or a .patch file of the player's own. Mods is ModsPage.java's (.sb3umod),
/// merged before the game starts (PrepareMods); a .sb3umod dropped on the window is installed.
/// </summary>
internal sealed class MainForm : Form
{
    private const int PatchTab = 0, ModsTab = 1, GameTab = 2, ControlsTab = 3, SettingsTab = 4, AboutTab = 5;

    private readonly GameSetup setup;
    private readonly PatchCatalog catalog;

    private List<PatchCatalog.Choice> choices = new();
    /// <summary>The row chosen in the list ("" for No Patch), or null: the one in use.</summary>
    private string? selected;
    /// <summary>The online list's text once read (null: none yet or unreachable).</summary>
    private string? online;
    private bool onlineAsked, onlineDone, onlineFailed;
    private long lastOnlineAsk;
    private bool busy, gameReady, loadingOptions, firstShow = true;
    private Process? game;
    private long gameStarted;
    private CancellationTokenSource? work;
    private UpdateCheck.Release? newer;
    private (string Name, string Path, string Status, bool Ok, bool Chosen) gameInfo;

    // the frame
    private readonly Header header = new();
    private readonly Segments tabs = new();
    private readonly Panel content = new();
    private readonly Panel[] pages = { new(), new(), new(), new(), new(), new() };
    private readonly Panel footer = new();
    private readonly ProgressStrip progress = new();
    private readonly Label status = new(), statusDetail = new();
    private readonly FlatButton play = new("", FlatButton.Kind.Primary, Theme.IconPlay);
    private readonly FlatButton coop = new("", FlatButton.Kind.Plain, Theme.IconGamepad);
    private readonly FlatButton cancel = new("", FlatButton.Kind.Plain, Theme.IconCancel);

    // Patch
    private readonly Card patchCard = new();
    private readonly Label patchTitle = new(), patchHint = new();
    private readonly PatchList list = new();
    private readonly FlowLayoutPanel actions = new();
    private readonly Label note = new();
    private readonly FlatButton refresh = new("", FlatButton.Kind.Ghost, Theme.IconRefresh);

    // Game
    private readonly Card gameCard = new(), folderCard = new();
    private readonly Label gameTitle = new(), gameName = new(), gamePath = new(), gameStatus = new(), gameHint = new();
    private readonly FlatButton chooseFile = new("", FlatButton.Kind.Primary, Theme.IconFile);
    private readonly FlatButton chooseFolder = new("", FlatButton.Kind.Plain, Theme.IconFolder);
    private readonly FlatButton showGame = new("", FlatButton.Kind.Ghost, Theme.IconFolder);
    private readonly Label folderTitle = new(), programLabel = new(), programValue = new(), dataLabel = new(), dataValue = new(),
        patchesLabel = new(), patchesValue = new();
    private readonly FlatButton openData = new("", FlatButton.Kind.Plain, Theme.IconFolder);
    private readonly FlatButton openLogs = new("", FlatButton.Kind.Plain, Theme.IconDocument);
    private readonly FlatButton openPatches = new("", FlatButton.Kind.Plain, Theme.IconPackage);

    // Mods (.sb3umod)
    private ModsPage modsPage = null!;
    /// <summary>A Cancel that stops the work (false: the work can't be stopped, the button stays hidden).</summary>
    private bool workCancellable = true;
    /// <summary>A short note for the line above Play (a mod installed), until `noticeUntil`.</summary>
    private string? notice;
    private long noticeUntil;
    private readonly System.Windows.Forms.Timer noticeTimer = new() { Interval = 8000 };

    // Kontrol (the controller mapping, as the game's F9 menu has it)
    private ControlsPage controlsPage = null!;

    // Settings
    private readonly Card settingsCard = new();
    private readonly Label settingsTitle = new(), settingsHint = new();
    private readonly Dropdown language = new(), displayMode = new(), graphicsApi = new(), resolution = new(), aspect = new();
    private readonly Toggle widerView = new(), unstretchedHud = new(), showFps = new(), vsync = new(), ownOugi = new();
    private readonly List<(Label Title, Label About)> settingLabels = new();

    // About
    private readonly Card aboutCard = new();
    private readonly Label aboutTitle = new(), aboutText = new(), aboutVersion = new();
    private readonly FlatButton updateButton = new("", FlatButton.Kind.Primary, Theme.IconUpdate);
    private readonly FlatButton projectButton = new("", FlatButton.Kind.Plain, Theme.IconGlobe);
    private readonly FlatButton releasesButton = new("", FlatButton.Kind.Plain, Theme.IconDownload);

    /// <summary>The tabs by name, for --tab (patch, mods, game, controls, settings, about).</summary>
    public static readonly string[] TabNames = { "patch", "mods", "game", "controls", "settings", "about" };

    /// <summary>`startTab`: the tab to open first (an index into TabNames), or -1 for the usual one.</summary>
    public MainForm(GameSetup setup, int startTab = -1)
    {
        this.setup = setup;
        catalog = new PatchCatalog(setup.Patches, setup.Layout.DownloadDir);
        BuildWindow();
        ApplyTexts();
        LoadOptions();
        if (startTab >= 0 && startTab < pages.Length)
        {
            ShowTab(startTab);
            firstShow = false;
        }
        Shown += (_, _) =>
        {
            Theme.DarkTitleBar(this);
            ActiveControl = play;
            Reload();
            _ = CheckForUpdate(quiet: true);
        };
        Activated += (_, _) =>
        {
            // After a failed fetch the list is asked again when the window comes back (at most every 5 s).
            if (onlineFailed && !onlineAsked && !busy && Environment.TickCount64 - lastOnlineAsk > 5000) Reload();
        };
        Resize += (_, _) => header.Pause(WindowState == FormWindowState.Minimized || GameIsRunning());
        // Ctrl+1..6: the tabs.
        KeyDown += (_, e) =>
        {
            if (e.Control && e.KeyCode is >= Keys.D1 and <= Keys.D6)
            {
                ShowTab(e.KeyCode - Keys.D1);
                e.Handled = true;
            }
        };
        FormClosing += OnClosing;
        noticeTimer.Tick += (_, _) =>
        {
            noticeTimer.Stop();
            UpdateStatus();
        };
        // A .sb3umod dropped anywhere on the window: the Mods tab installs it.
        EnableDrop(this);
    }

    private void EnableDrop(Control control)
    {
        control.AllowDrop = true;
        control.DragEnter += OnDragEnter;
        control.DragDrop += OnDragDrop;
        foreach (Control child in control.Controls) EnableDrop(child);
        control.ControlAdded += (_, e) =>
        {
            if (e.Control != null) EnableDrop(e.Control);
        };
    }

    private static string[] DroppedMods(DragEventArgs e) =>
        e.Data?.GetData(DataFormats.FileDrop) is string[] files
            ? files.Where(f => f.EndsWith(ModStore.Extension, StringComparison.OrdinalIgnoreCase) && File.Exists(f)).ToArray()
            : Array.Empty<string>();

    private void OnDragEnter(object? sender, DragEventArgs e) =>
        e.Effect = !busy && DroppedMods(e).Length > 0 ? DragDropEffects.Copy : DragDropEffects.None;

    private void OnDragDrop(object? sender, DragEventArgs e)
    {
        var files = DroppedMods(e);
        if (files.Length == 0 || busy) return;
        // After the drop has ended: Explorer is not kept waiting on the questions.
        BeginInvoke(() =>
        {
            ShowTab(ModsTab);
            Activate();
            _ = modsPage.InstallFiles(files);
        });
    }

    // --- building the window -------------------------------------------------------------------------

    private static Label Lbl(Label label, float size, Color color, FontStyle style = FontStyle.Regular, int wrap = 0)
    {
        label.AutoSize = true;
        label.Font = Theme.Font(size, style);
        label.ForeColor = color;
        label.Margin = new Padding(0, 0, 0, 4);
        if (wrap > 0) label.MaximumSize = new Size(wrap, 0);
        return label;
    }

    private static TableLayoutPanel Stack(int columns = 1)
    {
        var panel = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = columns, AutoSize = false, Margin = new Padding(0), Padding = new Padding(0) };
        return panel;
    }

    private static FlowLayoutPanel Row() =>
        new() { AutoSize = true, WrapContents = true, Margin = new Padding(0, 6, 0, 0), Padding = new Padding(0), Dock = DockStyle.Fill };

    private void BuildWindow()
    {
        base.Text = Header.AppName;
        Icon = Ui.AppIcon();
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96f, 96f);
        Font = Theme.Font(9.5f);
        BackColor = Theme.Bg;
        ForeColor = Theme.Text;
        ClientSize = new Size(940, 800);
        MinimumSize = new Size(760, 640);
        KeyPreview = true;
        StartPosition = FormStartPosition.CenterScreen;
        Padding = new Padding(18, 16, 18, 14);

        // Docked in reverse: the content fills what the header, the tabs and the footer leave.
        content.Dock = DockStyle.Fill;
        content.Padding = new Padding(0, 12, 0, 12);
        Controls.Add(content);
        foreach (var page in pages)
        {
            page.Dock = DockStyle.Fill;
            page.Visible = false;
            content.Controls.Add(page);
        }

        BuildFooter();
        Controls.Add(footer);
        tabs.Dock = DockStyle.Top;
        tabs.Height = 44;
        tabs.Name = "tabs";
        tabs.SelectedChanged += (_, _) => ShowTab(tabs.Selected);
        Controls.Add(tabs);
        var gap = new Panel { Dock = DockStyle.Top, Height = 12 };
        Controls.Add(gap);
        header.Dock = DockStyle.Top;
        header.Height = 136;
        Controls.Add(header);

        BuildPatchPage();
        modsPage = new ModsPage(setup, this) { Dock = DockStyle.Fill };
        pages[ModsTab].Controls.Add(modsPage);
        BuildGamePage();
        controlsPage = new ControlsPage(setup, GameIsRunning) { Dock = DockStyle.Fill };
        pages[ControlsTab].Controls.Add(controlsPage);
        BuildSettingsPage();
        BuildAboutPage();
        ShowTab(PatchTab);
    }

    private void BuildFooter()
    {
        footer.Dock = DockStyle.Bottom;
        footer.Height = 64;
        var grid = Stack(4);
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        grid.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        var left = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 3, Margin = new Padding(0, 4, 16, 0) };
        left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        Lbl(status, 10.5f, Theme.Text, FontStyle.Bold);
        status.AutoEllipsis = true;
        status.AutoSize = false;
        status.Dock = DockStyle.Fill;
        status.Height = 24;
        Lbl(statusDetail, 9f, Theme.Muted);
        statusDetail.AutoEllipsis = true;
        statusDetail.AutoSize = false;
        statusDetail.Dock = DockStyle.Fill;
        statusDetail.Height = 20;
        progress.Dock = DockStyle.Fill;
        progress.Margin = new Padding(0, 4, 0, 0);
        progress.Visible = false;
        left.Controls.Add(status, 0, 0);
        left.Controls.Add(statusDetail, 0, 1);
        left.Controls.Add(progress, 0, 2);
        cancel.Visible = false;
        cancel.Margin = new Padding(0, 10, 10, 0);
        cancel.Click += (_, _) =>
        {
            work?.Cancel();
            cancel.Enabled = false;
            ShowProgress(-1, Tr.T("Stopping…"));
        };
        play.AutoSize = false;
        play.Size = new Size(200, 52);
        play.Font = Theme.Display(14f);
        play.GlyphSize = 13f;
        play.Margin = new Padding(0, 4, 0, 0);
        play.Click += (_, _) => Play();
        coop.AutoSize = false;
        coop.Size = new Size(150, 52);
        coop.Margin = new Padding(0, 4, 10, 0);
        coop.Click += (_, _) => Play(coop: true);
        grid.Controls.Add(left, 0, 0);
        grid.Controls.Add(cancel, 1, 0);
        grid.Controls.Add(coop, 2, 0);
        grid.Controls.Add(play, 3, 0);
        footer.Controls.Add(grid);
    }

    private void BuildPatchPage()
    {
        var page = pages[PatchTab];
        patchCard.Dock = DockStyle.Fill;
        var grid = Stack(2);
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        grid.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        Lbl(patchTitle, 13f, Theme.Text, FontStyle.Bold);
        Lbl(patchHint, 9.5f, Theme.Muted, wrap: 640);
        refresh.Margin = new Padding(0);
        refresh.Anchor = AnchorStyles.Top | AnchorStyles.Right;
        refresh.Click += (_, _) =>
        {
            if (busy) return;
            onlineAsked = false;
            Reload();
        };
        list.Dock = DockStyle.Fill;
        list.Margin = new Padding(0, 10, 0, 6);
        list.SelectedIndexChanged += (_, _) =>
        {
            var id = list.SelectedId;
            if (id == null || busy) return;
            if (id != (selected ?? ActiveId()))
            {
                selected = id;
                ShowActions();
            }
        };
        actions.Dock = DockStyle.Fill;
        actions.AutoSize = true;
        actions.WrapContents = true;
        actions.Margin = new Padding(0, 4, 0, 0);
        Lbl(note, 9f, Theme.Muted, wrap: 760);
        grid.Controls.Add(patchTitle, 0, 0);
        grid.Controls.Add(refresh, 1, 0);
        grid.SetRowSpan(refresh, 2);
        grid.Controls.Add(patchHint, 0, 1);
        grid.Controls.Add(list, 0, 2);
        grid.SetColumnSpan(list, 2);
        grid.Controls.Add(actions, 0, 3);
        grid.SetColumnSpan(actions, 2);
        grid.Controls.Add(note, 0, 4);
        grid.SetColumnSpan(note, 2);
        patchCard.Controls.Add(grid);
        page.Controls.Add(patchCard);
    }

    private void BuildGamePage()
    {
        var page = pages[GameTab];
        var column = Stack();
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.RowStyles.Add(new RowStyle(SizeType.Absolute, 12));
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        column.RowCount = 4;
        column.BackColor = Theme.Bg;

        gameCard.Dock = DockStyle.Fill;
        gameCard.AutoSize = true;
        gameCard.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        var g = Stack();
        g.AutoSize = true;
        Lbl(gameTitle, 13f, Theme.Text, FontStyle.Bold);
        Lbl(gameName, 12f, Theme.Text, FontStyle.Bold, wrap: 820);
        gameName.Margin = new Padding(0, 8, 0, 2);
        Lbl(gamePath, 9f, Theme.Muted, wrap: 820);
        Lbl(gameStatus, 9.5f, Theme.Success, FontStyle.Bold, wrap: 820);
        gameStatus.Margin = new Padding(0, 6, 0, 4);
        Lbl(gameHint, 9f, Theme.Muted, wrap: 820);
        var buttons = Row();
        chooseFile.Click += (_, _) => ChooseGameFile();
        chooseFolder.Click += (_, _) => ChooseGameFolder();
        showGame.Click += (_, _) =>
        {
            var (root, _) = setup.EffectiveGame();
            if (root == null) return;
            if (File.Exists(root)) Ui.ShowFile(root);
            else Ui.OpenFolder(root);
        };
        buttons.Controls.AddRange(new Control[] { chooseFile, chooseFolder, showGame });
        foreach (Control c in new Control[] { gameTitle, gameName, gamePath, gameStatus, buttons, gameHint }) g.Controls.Add(c);
        gameCard.Controls.Add(g);

        folderCard.Dock = DockStyle.Fill;
        folderCard.AutoSize = true;
        folderCard.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        var f = Stack(2);
        f.AutoSize = true;
        f.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        f.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        Lbl(folderTitle, 13f, Theme.Text, FontStyle.Bold);
        folderTitle.Margin = new Padding(0, 0, 0, 8);
        f.Controls.Add(folderTitle, 0, 0);
        f.SetColumnSpan(folderTitle, 2);
        var row = 1;
        foreach (var (label, value) in new[] { (programLabel, programValue), (dataLabel, dataValue), (patchesLabel, patchesValue) })
        {
            Lbl(label, 9.5f, Theme.Muted);
            label.Margin = new Padding(0, 3, 18, 5);
            Lbl(value, 9.5f, Theme.Secondary, wrap: 680);
            value.Margin = new Padding(0, 3, 0, 5);
            f.Controls.Add(label, 0, row);
            f.Controls.Add(value, 1, row);
            ++row;
        }
        var folderButtons = Row();
        openData.Click += (_, _) => Ui.OpenFolder(setup.Layout.DataDir);
        openLogs.Click += (_, _) => Ui.OpenFolder(Directory.Exists(setup.Layout.LogsDir) ? setup.Layout.LogsDir : setup.Layout.DataDir);
        openPatches.Click += (_, _) => Ui.OpenFolder(setup.Layout.PatchDir);
        folderButtons.Controls.AddRange(new Control[] { openData, openLogs, openPatches });
        f.Controls.Add(folderButtons, 0, row);
        f.SetColumnSpan(folderButtons, 2);
        folderCard.Controls.Add(f);

        column.Controls.Add(gameCard, 0, 0);
        column.Controls.Add(folderCard, 0, 2);
        page.Controls.Add(column);
    }

    private void BuildSettingsPage()
    {
        var page = pages[SettingsTab];
        settingsCard.Dock = DockStyle.Fill;
        // The grid is as tall as its rows, and a panel around it scrolls: a grid that scrolls by itself gives its last row no room.
        var scroll = new Panel { Dock = DockStyle.Fill, AutoScroll = true, Margin = new Padding(0), BackColor = Theme.Card };
        Theme.DarkControl(scroll);
        var grid = Stack(2);
        grid.AutoSize = true;
        grid.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        grid.Dock = DockStyle.Top;
        scroll.Controls.Add(grid);
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        Lbl(settingsTitle, 13f, Theme.Text, FontStyle.Bold);
        Lbl(settingsHint, 9.5f, Theme.Muted, wrap: 760);
        settingsHint.Margin = new Padding(0, 0, 0, 10);
        grid.Controls.Add(settingsTitle, 0, 0);
        grid.SetColumnSpan(settingsTitle, 2);
        grid.Controls.Add(settingsHint, 0, 1);
        grid.SetColumnSpan(settingsHint, 2);
        var row = 2;
        var settings = new Control[] { language, displayMode, graphicsApi, resolution, aspect, widerView, unstretchedHud, showFps, vsync, ownOugi };
        foreach (var control in settings)
        {
            var text = new TableLayoutPanel { AutoSize = true, ColumnCount = 1, Dock = DockStyle.Fill, Margin = new Padding(0, 8, 16, 8) };
            var title = Lbl(new Label(), 10.5f, Theme.Text, FontStyle.Bold);
            var about = Lbl(new Label(), 9f, Theme.Muted, wrap: 560);
            about.Margin = new Padding(0);
            text.Controls.Add(title, 0, 0);
            text.Controls.Add(about, 0, 1);
            settingLabels.Add((title, about));
            control.Anchor = AnchorStyles.Right;
            control.Margin = new Padding(0, 8, 4, 8);
            grid.Controls.Add(text, 0, row);
            grid.Controls.Add(control, 1, row);
            if (control == settings[^1]) break;
            var line = new Panel { Height = 1, Anchor = AnchorStyles.Left | AnchorStyles.Right, BackColor = Theme.Border, Margin = new Padding(0) };
            grid.Controls.Add(line, 0, row + 1);
            grid.SetColumnSpan(line, 2);
            row += 2;
        }
        grid.RowCount = row + 1;
        for (var i = 0; i < grid.RowCount; ++i) grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        language.SelectedIndexChanged += (_, _) => ChangeLanguage();
        foreach (var dropdown in new[] { displayMode, graphicsApi, resolution, aspect }) dropdown.SelectedIndexChanged += (_, _) => SaveOptions();
        aspect.SelectedIndexChanged += (_, _) => ShowWideRows();
        foreach (var toggle in new[] { widerView, unstretchedHud, showFps, vsync }) toggle.CheckedChanged += (_, _) => SaveOptions();
        ownOugi.CheckedChanged += (_, _) => SaveOwnOugi();
        settingsCard.Controls.Add(scroll);
        page.Controls.Add(settingsCard);
    }

    private void BuildAboutPage()
    {
        var page = pages[AboutTab];
        aboutCard.Dock = DockStyle.Fill;
        var grid = Stack();
        Lbl(aboutTitle, 13f, Theme.Text, FontStyle.Bold);
        Lbl(aboutVersion, 10f, Theme.Secondary, FontStyle.Bold, wrap: 820);
        aboutVersion.Margin = new Padding(0, 6, 0, 10);
        Lbl(aboutText, 9.5f, Theme.Secondary, wrap: 820);
        var buttons = Row();
        buttons.Margin = new Padding(0, 14, 0, 0);
        updateButton.Click += (_, _) =>
        {
            if (newer != null) Ui.OpenUrl(newer.Page);
            else _ = CheckForUpdate(quiet: false);
        };
        projectButton.Click += (_, _) => Ui.OpenUrl("https://github.com/DeZer04/sb3utage-indo");
        releasesButton.Click += (_, _) => Ui.OpenUrl("https://github.com/DeZer04/sb3utage-indo/releases");
        buttons.Controls.AddRange(new Control[] { updateButton, projectButton, releasesButton });
        foreach (Control c in new Control[] { aboutTitle, aboutVersion, aboutText, buttons }) grid.Controls.Add(c);
        aboutCard.Controls.Add(grid);
        page.Controls.Add(aboutCard);
    }

    private void ShowTab(int index)
    {
        for (var i = 0; i < pages.Length; ++i) pages[i].Visible = i == index;
        if (tabs.Selected != index) tabs.Selected = index;
        controlsPage.SetActive(index == ControlsTab);
    }

    /// <summary>Every fixed text in the chosen language (again after a language change).</summary>
    private void ApplyTexts()
    {
        header.Caption = "Sengoku Basara 3 Utage  ·  Wii  ·  S3HJ08 (" + Tr.T("Japan") + ")";
        tabs.AccessibleName = Tr.T("Tabs");
        tabs.SetItems(new[]
        {
            (Theme.IconPackage, Tr.T("Patch")), (Theme.IconPuzzle, Tr.T("Mods")), (Theme.IconPlay, Tr.T("Game")), (Theme.IconGamepad, Tr.T("Controls")),
            (Theme.IconSettings, Tr.T("Settings")), (Theme.IconInfo, Tr.T("About")),
        });
        play.Text = GameIsRunning() ? Tr.T("Playing…") : Tr.T("Play");
        coop.Text = Tr.T("Co-op");
        cancel.Text = Tr.T("Cancel");

        patchTitle.Text = Tr.T("Translation Patch");
        patchHint.Text = Tr.T("Choose one and play: each patch keeps its own folder, so switching is instant. Patches are made from your own game file, which isn't changed.");
        refresh.Text = Tr.T("Refresh");

        gameTitle.Text = Tr.T("Game File");
        chooseFile.Text = Tr.T("Choose ISO / RVZ…");
        chooseFolder.Text = Tr.T("Choose Extracted Folder…");
        showGame.Text = Tr.T("Show in Explorer");
        gameHint.Text = Tr.T("Your own Sengoku Basara 3 Utage (Japan, S3HJ08): an ISO, an RVZ (Dolphin, Zstandard or no compression), or the folder Dolphin's Extract Entire Disc made. It is read where it is, never copied or changed.");
        folderTitle.Text = Tr.T("Folders");
        programLabel.Text = Tr.T("Program");
        dataLabel.Text = Tr.T("Data Folder");
        patchesLabel.Text = Tr.T("Patches");
        programValue.Text = setup.Layout.GameExe ?? Tr.T("SB3Utage.exe isn't in the launcher's folder");
        programValue.ForeColor = setup.Layout.GameExe != null ? Theme.Secondary : Theme.Danger;
        dataValue.Text = setup.Layout.DataDir + "\n" + Tr.T("Settings (Config.toml), saves and logs.");
        patchesValue.Text = setup.Layout.PatchDir;
        openData.Text = Tr.T("Open Data Folder");
        openLogs.Text = Tr.T("Open Logs Folder");
        openPatches.Text = Tr.T("Open Patch Folder");

        settingsTitle.Text = Tr.T("Settings");
        settingsHint.Text = Tr.T("Saved in the game's Config.toml and used at its next start. The game's own menu (F10) has the rest.");
        var texts = new[]
        {
            (Tr.T("Language"), Tr.T("The launcher's language. Auto follows Windows.")),
            (Tr.T("Display Mode"), Tr.T("A window, a borderless window over the whole screen, or exclusive full screen.")),
            (Tr.T("Graphics API"), Tr.T("Automatic picks what suits this PC. Try the other one if the game shows wrong pictures or won't start.")),
            (Tr.T("Resolution"), Tr.T("How sharp the game is drawn. Higher needs a stronger graphics card.")),
            (Tr.T("Aspect Ratio"), Tr.T("Fill uses the whole window; 4:3 is how the Wii showed it.")),
            (Tr.T("Wider View (Hor+)"), ""),  // ShowWideRows
            (Tr.T("Unstretched HUD (Experimental)"), ""),
            (Tr.T("Show FPS"), Tr.T("The frame rate in a corner of the game.")),
            (Tr.T("VSync"), Tr.T("Waits for the display: no tearing, a little more delay.")),
            (Tr.T("All Secret Arts in Battle"),
             Tr.T("On from the start. The game's own characters carry every Secret Art they have learned into "
                  + "battle, as the extra characters do. Hold L1 and press R2 for the next one; the touch button "
                  + "and the D-pad option work too. The battle display shows only the ones already learned. In "
                  + "Tag Mode, the one who is fighting switches. It works for every character with two or three "
                  + "Secret Arts. Tadakatsu switches once the form he is in has ended. Off: L1+R2 uses the "
                  + "Secret Art, as in the original game. In co-op, player 1's choice counts on both phones. "
                  + "Takes effect the next time the game starts.")),
        };
        for (var i = 0; i < settingLabels.Count && i < texts.Length; ++i)
        {
            settingLabels[i].Title.Text = texts[i].Item1;
            settingLabels[i].About.Text = texts[i].Item2;
        }
        Fill(language, new[] { Tr.T("Auto"), "English", "Bahasa Indonesia" });
        Fill(displayMode, new[] { Tr.T("Window"), Tr.T("Borderless Full Screen"), Tr.T("Exclusive Full Screen") });
        Fill(graphicsApi, new[] { Tr.T("Automatic"), "Direct3D 12", "Vulkan" });
        Fill(resolution, GameSetup.ResolutionScales.Select(s => Tr.Printf("%sx", s.ToString(System.Globalization.CultureInfo.InvariantCulture))
            + (s == 1f ? " (" + Tr.T("Wii") + ")" : "")).ToArray());
        Fill(aspect, new[] { Tr.T("4:3 (original)"), "16:9", Tr.T("Fill the window") });
        ShowWideRows();

        aboutTitle.Text = Header.AppName;
        var installed = UpdateCheck.InstalledVersion(setup.Layout);
        base.Text = installed == null || ModSign.Released(installed) ? Header.AppName : Header.AppName + " " + installed;  // a test build says so
        aboutVersion.Text = Tr.T("Version") + " " + Net.Version + (installed != null ? "   ·   SB3Utage " + installed : "");
        aboutText.Text = Tr.T("SB3Utage Launcher sets up and starts SB3Utage, which plays your own Sengoku Basara 3 Utage on this PC, with the Indonesian translation if you want it. It chooses the game file, installs and switches the translation patches as the Android app does, and starts the game.")
                         + "\n\n" + Tr.T("Sengoku Basara belongs to Capcom. Nothing of the game comes with SB3Utage: it needs your own disc image.");
        updateButton.Text = UpdateCheck.ByRecompLauncher ? Tr.T("Updated by RecompLauncher")
            : newer != null ? Tr.F("SB3Utage %s is available", newer.Version) : Tr.T("Check for Updates");
        projectButton.Text = Tr.T("Project Page");
        releasesButton.Text = Tr.T("Releases");
        controlsPage.ApplyTexts();
        modsPage.ApplyTexts();
        if (gameInfo.Name != null) ShowGame(gameInfo);
        UpdateStatus();
    }

    /// <summary>A key being bound on the Kontrol tab takes every key (arrows, Tab, Enter, Esc too).</summary>
    protected override bool ProcessCmdKey(ref Message msg, Keys keyData) =>
        controlsPage.HandleKey(ref msg, keyData) || base.ProcessCmdKey(ref msg, keyData);

    /// <summary>A drop-down's items, keeping which one is chosen.</summary>
    private void Fill(Dropdown dropdown, string[] items)
    {
        var index = dropdown.SelectedIndex;
        loadingOptions = true;
        dropdown.BeginUpdate();
        dropdown.Items.Clear();
        dropdown.Items.AddRange(items);
        dropdown.SelectedIndex = index >= 0 && index < items.Length ? index : -1;
        dropdown.EndUpdate();
        var width = items.Max(i => TextRenderer.MeasureText(i, dropdown.Font).Width) + (int)(44 * Theme.Scale(this));
        dropdown.Width = Math.Max((int)(200 * Theme.Scale(this)), width);
        loadingOptions = false;
    }

    private void ChangeLanguage()
    {
        if (loadingOptions || language.SelectedIndex < 0) return;
        setup.Settings.Language = language.SelectedIndex;
        setup.Settings.Save();
        Tr.Init((Tr.Language)language.SelectedIndex);
        ApplyTexts();
        // The patch names and texts come from the list again in the new language (the online list is not asked again).
        Reload();
    }

    // --- settings ------------------------------------------------------------------------------------

    private void LoadOptions()
    {
        loadingOptions = true;
        language.SelectedIndex = Math.Clamp(setup.Settings.Language, 0, 2);
        var o = setup.ReadDisplayOptions();
        displayMode.SelectedIndex = Array.IndexOf(GameSetup.DisplayModes, o.DisplayMode);
        graphicsApi.SelectedIndex = Array.IndexOf(GameSetup.GraphicsApis, o.GraphicsApi);
        resolution.SelectedIndex = Array.IndexOf(GameSetup.ResolutionScales, o.ResolutionScale);
        aspect.SelectedIndex = o.Aspect;
        widerView.Checked = o.WiderView;
        unstretchedHud.Checked = o.UnstretchedHud;
        showFps.Checked = o.ShowFps;
        vsync.Checked = o.VSync;
        ownOugi.Checked = o.OwnOugi;
        ShowWideRows();
        loadingOptions = false;
    }

    /// <summary>Wider View and Unstretched HUD, which only Fill has, with the app's texts (SettingsMenu.showDisplay).</summary>
    private void ShowWideRows()
    {
        const int First = 5;  // their place in BuildSettingsPage's list
        if (settingLabels.Count < First + 2) return;
        var fill = aspect.SelectedIndex == 2;
        widerView.Enabled = unstretchedHud.Enabled = fill;
        settingLabels[First].About.Text = fill
            ? Tr.T("Fill Screen shows more of the battlefield at the sides instead of stretching the 3D picture, "
                   + "as Dolphin's widescreen does. From the next start of the game.")
            : Tr.T("Choose Fill Screen to use it.");
        settingLabels[First + 1].About.Text = fill
            ? Tr.T("Fill Screen keeps the HUD, text, menus and movies in their own shape instead of stretching "
                   + "them; bars, fades and screen effects still reach the edges. Off: everything 2D stretches "
                   + "to the screen, as in Dolphin. From the next start of the game.")
            : Tr.T("Choose Fill Screen to use it.");
    }

    private void SaveOptions()
    {
        if (loadingOptions) return;
        var o = new GameSetup.DisplayOptions
        {
            DisplayMode = GameSetup.DisplayModes[Math.Max(0, displayMode.SelectedIndex)],
            GraphicsApi = GameSetup.GraphicsApis[Math.Max(0, graphicsApi.SelectedIndex)],
            ResolutionScale = GameSetup.ResolutionScales[Math.Max(0, resolution.SelectedIndex)],
            Aspect = Math.Max(0, aspect.SelectedIndex),
            WiderView = widerView.Checked,
            UnstretchedHud = unstretchedHud.Checked,
            ShowFps = showFps.Checked,
            VSync = vsync.Checked,
        };
        Save(() => setup.WriteDisplayOptions(o));
    }

    /// <summary>The Secret Arts' switch by itself: only the player's hand on it counts as a choice (GameSetup.SetOwnOugi).</summary>
    private void SaveOwnOugi()
    {
        if (loadingOptions) return;
        var on = ownOugi.Checked;
        Save(() => setup.SetOwnOugi(on));
    }

    private void Save(Action write)
    {
        // Off the window's thread: a first Config.toml is written by the game's program (--write-default-config).
        Task.Run(write).ContinueWith(t =>
        {
            var e = t.Exception?.InnerException;
            if (e != null) Ui.Error(this, Tr.T("Couldn't save the setting"), e.Message, setup.Layout.ConfigPath);
        }, TaskScheduler.FromCurrentSynchronizationContext());
    }

    // --- reading the game and the patches ------------------------------------------------------------

    /// <summary>Reads the game and the patches again (this PC first, the online list once it answers), then shows them.</summary>
    private async void Reload()
    {
        var askOnline = !onlineAsked;
        onlineAsked = true;
        if (askOnline) lastOnlineAsk = Environment.TickCount64;
        modsPage.Reload(rescan: askOnline);
        var local = await Task.Run(() => catalog.Local());
        var info = await Task.Run(DescribeGame);
        if (IsDisposed) return;
        ShowGame(info);
        ShowChoices(local);
        // The first start with no game: the Game tab, where it is chosen.
        if (firstShow && !gameInfo.Chosen && choices.All(c => c.Installed == null)) ShowTab(GameTab);
        firstShow = false;
        _ = LoadDiscArt();
        if (!askOnline) return;
        try
        {
            online = await PatchCatalog.FetchOnline();
            onlineFailed = false;
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException or IOException)
        {
            // Asked again with Refresh, and when the window comes back to the front (Activated).
            onlineFailed = true;
            onlineAsked = false;
        }
        onlineDone = true;
        var withOnline = await Task.Run(() => catalog.Local());
        if (!IsDisposed) ShowChoices(withOnline);
    }

    private async Task LoadDiscArt()
    {
        if (header.Disc != null || !gameInfo.Ok) return;
        var file = await DiscArt.Get(setup.Layout);
        if (file == null || IsDisposed || header.Disc != null) return;
        try
        {
            header.Disc = Image.FromStream(new MemoryStream(await File.ReadAllBytesAsync(file)));
            header.Pause(WindowState == FormWindowState.Minimized || GameIsRunning());
        }
        catch (Exception e) when (e is IOException or ArgumentException or OutOfMemoryException)
        {
            // a damaged picture: the plain disc stays
        }
    }

    private void ShowChoices(List<PatchCatalog.Choice> found)
    {
        PatchCatalog.Merge(found, online);
        choices = found;
        ShowPatches();
        // The online list has mods too.
        modsPage.SetOnline(online, onlineFailed, onlineDone);
        UpdateStatus();
        UpdateEnabled();
    }

    // --- what the Mods tab asks of the window ---------------------------------------------------------

    /// <summary>The online list asked again (the Mods tab's Refresh), with everything on this PC.</summary>
    internal void RefreshOnline()
    {
        if (busy) return;
        onlineAsked = false;
        Reload();
    }

    /// <summary>The mods' list changed or was read again: the line above Play says how many are on.</summary>
    internal void ModsChanged() => UpdateStatus();

    /// <summary>Work the Mods tab starts (installing, removing): the window is busy, Play waits. Its token, for Cancel.</summary>
    internal CancellationToken StartWork(string title, bool cancellable)
    {
        work = new CancellationTokenSource();
        workCancellable = cancellable;
        SetBusy(true);
        status.Text = title;
        ShowProgress(-1, "");
        return work.Token;
    }

    /// <summary>The work's progress (0..1000, -1 unknown) and what it is doing now; any thread.</summary>
    internal void WorkProgress(int permille, string text)
    {
        if (InvokeRequired)
        {
            BeginInvoke(() => WorkProgress(permille, text));
            return;
        }
        if (!busy || work == null || work.IsCancellationRequested) return;
        ShowProgress(permille, text);
    }

    internal void EndWork() => SetBusy(false);

    /// <summary>A short note above Play for a few seconds (a mod was installed).</summary>
    internal void Notice(string text)
    {
        notice = text;
        noticeUntil = Environment.TickCount64 + noticeTimer.Interval;
        noticeTimer.Stop();
        noticeTimer.Start();
        UpdateStatus();
    }

    /// <summary>What the Game tab shows: off the UI thread (opening an RVZ to read its header takes a moment).</summary>
    private (string Name, string Path, string Status, bool Ok, bool Chosen) DescribeGame()
    {
        var (root, beside) = setup.EffectiveGame();
        if (root == null) return (Tr.T("Not chosen yet"), "", Tr.T("Choose your own ISO or RVZ of the game (Japan, S3HJ08), or a folder Dolphin extracted it to. The game reads it where it is."), false, false);
        var name = Path.GetFileName(Path.TrimEndingDirectorySeparator(root));
        if (File.Exists(root)) name += "   ·   " + Ui.Gb(new FileInfo(root).Length);
        else if (Directory.Exists(root)) name += "   ·   " + Tr.T("Extracted folder");
        var problem = setup.GameProblem();
        if (problem != null) return (name, root, Tr.T("The game can't be played.") + " " + problem, false, true);
        var text = File.Exists(root) ? Tr.T("Ready: played straight from the file, which must stay where it is.") : Tr.T("Ready.");
        if (beside) text += " " + Tr.T("It is beside the program, so the game uses it whatever is chosen here.");
        return (name, root, text, true, true);
    }

    private void ShowGame((string Name, string Path, string Status, bool Ok, bool Chosen) info)
    {
        gameInfo = info;
        gameReady = info.Ok;
        gameName.Text = info.Name;
        gamePath.Text = info.Path;
        gameStatus.Text = (info.Ok ? "✓  " : "") + info.Status;
        gameStatus.ForeColor = info.Ok ? Theme.Success : info.Chosen ? Theme.Danger : Theme.Pending;
        showGame.Visible = info.Chosen;
        header.GameChip.Text = info.Ok ? Tr.T("Game ready") : info.Chosen ? Tr.T("Game can't be played") : Tr.T("No game chosen");
        header.GameChip.Dot = info.Ok ? Theme.Success : info.Chosen ? Theme.Danger : Theme.Pending;
        header.PerformLayout();
    }

    /// <summary>The line above Play: what Play will do, or why it can't.</summary>
    private void UpdateStatus()
    {
        if (busy) return;
        var active = ActiveChoice();
        header.PatchChip.Text = active != null ? active.Installed!.Label : Tr.T("Original game (no patch)");
        header.PatchChip.Dot = active != null ? Theme.Accent : Theme.Muted;
        header.PerformLayout();
        if (GameIsRunning())
        {
            status.Text = Tr.T("The game is running.");
            statusDetail.Text = Tr.T("Patches and the game file can be changed again once it is closed.");
        }
        else if (setup.Layout.GameExe == null)
        {
            status.Text = Tr.T("SB3Utage.exe isn't in the launcher's folder");
            statusDetail.Text = setup.Layout.InstallDir;
        }
        else if (!gameReady)
        {
            status.Text = gameInfo.Chosen ? Tr.T("The game can't be played.") : Tr.T("Choose your game file first.");
            statusDetail.Text = Tr.T("Game tab: choose your ISO, RVZ or extracted folder.");
        }
        else
        {
            status.Text = Tr.T("Ready to play");
            statusDetail.Text = active != null ? Tr.T("With ") + active.Installed!.Label : Tr.T("The original Japanese game.");
            var mods = modsPage.OnCount;
            if (mods > 0) statusDetail.Text += "  ·  " + Tr.F("%d mods on", mods);
            if (notice != null && Environment.TickCount64 < noticeUntil)
            {
                status.Text = notice;
            }
        }
    }

    // --- the patches ---------------------------------------------------------------------------------

    /// <summary>The patch in use, when it is installed.</summary>
    private PatchCatalog.Choice? ActiveChoice()
    {
        var id = setup.Settings.ActivePatch;
        return choices.FirstOrDefault(c => c.Id == id && c.Installed != null);
    }

    private string ActiveId() => ActiveChoice()?.Id ?? "";

    private PatchCatalog.Choice? SelectedChoice()
    {
        var id = selected ?? ActiveId();
        return choices.FirstOrDefault(c => c.Id == id);
    }

    private void ShowPatches()
    {
        var chosen = selected ?? ActiveId();
        var activeId = ActiveId();
        var rows = new List<PatchRow>
        {
            new()
            {
                Id = "", Name = Tr.T("No Patch"), About = Tr.T("The original Japanese game."),
                State = activeId.Length == 0 ? Tr.T("In use") : null, StateColor = Theme.Success,
            },
        };
        foreach (var c in choices)
        {
            string state;
            Color color;
            if (c.Installed != null && c.Id == activeId)
            {
                state = c.Installable() ? Tr.T("In use · update ") + c.Newest() + Tr.T(" available") : Tr.T("In use");
                color = c.Installable() ? Theme.Pending : Theme.Success;
            }
            else if (c.Installed != null)
            {
                state = c.Installable() ? Tr.T("Installed · update ") + c.Newest() + Tr.T(" available") : Tr.T("Installed");
                color = c.Installable() ? Theme.Pending : Theme.Secondary;
            }
            else if (c.Local != null && (c.Online == null || !Net.IsNewer(c.Online.Version, c.Local.Version)))
            {
                state = Tr.T("On this PC: ") + Path.GetFileName(c.Local.File);
                color = Theme.Pending;
            }
            else if (c.Online != null)
            {
                state = Tr.T("Download") + (c.Online.Size > 0 ? " · " + Ui.Mb(c.Online.Size) : "");
                color = Theme.Pending;
            }
            else
            {
                state = onlineFailed ? Tr.T("Not on this PC; the online list can't be reached")
                    : !onlineDone ? Tr.T("Checking the online list…") : Tr.T("Not available yet");
                color = Theme.Muted;
            }
            rows.Add(new PatchRow
            {
                Id = c.Id, Name = c.Name, Version = c.Installed != null ? c.Installed.Version : c.Newest(),
                About = c.Description, State = state, StateColor = color,
            });
        }
        list.SetRows(rows, chosen);
        ShowActions();
    }

    /// <summary>The buttons under the list, for the chosen row (HomePage.showActions).</summary>
    private void ShowActions()
    {
        actions.SuspendLayout();
        foreach (Control control in actions.Controls.Cast<Control>().ToList()) control.Dispose();
        actions.Controls.Clear();
        note.Text = "";
        var c = SelectedChoice();
        var chosen = selected ?? ActiveId();
        var activeId = ActiveId();
        if (chosen.Length == 0)
        {
            if (activeId.Length != 0) AddAction(Tr.T("Use the Original Game"), FlatButton.Kind.Primary, Theme.IconPlay, () => Use(""));
        }
        else if (c != null)
        {
            if (c.Installable())
            {
                var update = c.Installed != null;
                var download = c.Local == null || (c.Online != null && Net.IsNewer(c.Online.Version, c.Local.Version));
                // The small update when there is one from the installed version, else the whole patch.
                var source = catalog.Source(c);
                var label = (update ? Tr.T("Update") : Tr.T("Install"))
                            + (download && source != null && source.Size > 0 ? " (" + Ui.Mb(source.Size) + ")" : "");
                var install = AddAction(label, FlatButton.Kind.Primary, download ? Theme.IconDownload : Theme.IconCheck, () => _ = Install(c, null));
                install.Tag = "needs-game";
                if (!gameReady) note.Text = Tr.T("Choose your game file first: the patch is made from it.");
                else if (c.Installed == null)
                {
                    note.Text = Tr.F("Made from your own game file and kept in %s; your game file isn't changed.", setup.Layout.PatchDir);
                }
            }
            if (c.Installed != null && c.Id != activeId)
            {
                AddAction(Tr.T("Use This Patch"), c.Installable() ? FlatButton.Kind.Plain : FlatButton.Kind.Primary, Theme.IconPlay, () => Use(c.Id));
            }
            if (c.Installed == null && !c.Installable())
            {
                note.Text = Tr.F("Not released yet. When you have its .patch file, put it in Downloads or %s, or choose it below.",
                    setup.Layout.DownloadDir);
            }
            if (c.Installed != null) AddAction(Tr.T("Remove"), FlatButton.Kind.Danger, Theme.IconDelete, () => Remove(c));
        }
        AddAction(Tr.T("Choose a .patch File…"), FlatButton.Kind.Ghost, Theme.IconFile, ChoosePatchFile);
        actions.ResumeLayout();
        UpdateEnabled();
    }

    private FlatButton AddAction(string text, FlatButton.Kind style, string glyph, Action run)
    {
        var button = new FlatButton(text, style, glyph) { BackColor = Theme.Card };
        button.Click += (_, _) =>
        {
            if (!busy) run();
        };
        actions.Controls.Add(button);
        return button;
    }

    private bool GameIsRunning() => game != null && !game.HasExited;

    /// <summary>Busy (a patch installing) or the game running: nothing that changes its files.</summary>
    private void UpdateEnabled()
    {
        var running = GameIsRunning();
        // An Install button waits for a game it can be made from (Tag "needs-game").
        foreach (Control control in actions.Controls) control.Enabled = !busy && !running && !(Equals(control.Tag, "needs-game") && !gameReady);
        list.Enabled = !busy;
        refresh.Enabled = !busy;
        chooseFile.Enabled = chooseFolder.Enabled = !busy && !running;
        play.Enabled = coop.Enabled = !busy && !running && setup.Layout.GameExe != null;
        play.Text = running ? Tr.T("Playing…") : Tr.T("Play");
        language.Enabled = !busy;
        modsPage.SetState(busy, running);
    }

    // --- actions -------------------------------------------------------------------------------------

    /// <summary>The game's files are in use while it runs: say so instead of changing them.</summary>
    internal bool GameInTheWay()
    {
        if (!GameIsRunning() && !setup.GameRunning()) return false;
        Ui.Message(this, Tr.T("Close the game first"), Tr.T("The game reads these files while it runs."));
        return true;
    }

    /// <summary>Plays with patch `id` ("" none) from the next start.</summary>
    private void Use(string id)
    {
        if (GameInTheWay()) return;
        setup.UsePatch(id);
        selected = null;
        ShowPatches();
        UpdateStatus();
        // The mods' warnings and their textures' base follow the patch in use.
        modsPage.Reload();
    }

    private void Remove(PatchCatalog.Choice c)
    {
        if (GameInTheWay()) return;
        if (!Ui.Confirm(this, Tr.T("Remove ") + c.Name + "?",
                Tr.F("Its files are deleted from %s. You can install it again later.", setup.Layout.PatchDir), Tr.T("Remove"), danger: true))
        {
            return;
        }
        SetBusy(true);
        ShowProgress(-1, Tr.T("Remove ") + c.Name + "…");
        Task.Run(() => setup.Patches.Remove(c.Id)).ContinueWith(t =>
        {
            SetBusy(false);
            if (c.Id == setup.Settings.ActivePatch) setup.UsePatch("");
            selected = null;
            if (t.Exception != null)
            {
                Ui.Error(this, Tr.T("Couldn't remove the patch"), t.Exception.InnerException?.Message ?? t.Exception.Message, setup.Patches.Root(c.Id));
            }
            Reload();
        }, TaskScheduler.FromCurrentSynchronizationContext());
    }

    /// <summary>A .patch from anywhere on this PC.</summary>
    private async void ChoosePatchFile()
    {
        using var dialog = new OpenFileDialog
        {
            Title = Tr.T("Choose a .patch file"),
            Filter = Tr.T("SB3Utage patch") + " (*.patch)|*.patch|" + Tr.T("All files") + " (*.*)|*.*",
            InitialDirectory = PatchCatalog.DownloadsFolder() ?? "",
        };
        if (dialog.ShowDialog(this) != DialogResult.OK) return;
        PatchInfo info;
        try
        {
            info = await Task.Run(() => PatchStore.Read(dialog.FileName));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            Ui.Error(this, Tr.T("Can't use this file"), e.Message, dialog.FileName);
            return;
        }
        var text = (info.Description.Length > 0 ? info.Description + "\n\n" : "") + dialog.FileName;
        if (info.UpdateFrom != null) text = Tr.F("An update from version %s.", info.UpdateFrom) + "\n\n" + text;
        if (Ui.Confirm(this, info.Label, text, Tr.T("Install"))) await Install(null, info);
    }

    /// <summary>
    /// Installs `choice` (from this PC's .patch, downloading it first when the online one is newer) or the chosen file
    /// `file`, then uses it. Shows its progress; Cancel keeps what is done for the next try.
    /// </summary>
    private async Task Install(PatchCatalog.Choice? choice, PatchInfo? file)
    {
        var problem = setup.GameProblem();
        if (problem != null)
        {
            Ui.Message(this, Tr.T("Choose your game file first"), Tr.T("The patch is made from your own game file.") + "\n\n" + problem);
            return;
        }
        if (GameInTheWay()) return;
        var (root, _) = setup.EffectiveGame();
        work = new CancellationTokenSource();
        var token = work.Token;
        var name = choice?.Name ?? file?.Name ?? "";
        SetBusy(true);
        status.Text = Tr.T("Installing ") + name;
        ShowProgress(-1, Tr.T("Starting…"));
        string? failure = null;
        Exception? cause = null;
        var info = file;
        var finished = false;
        try
        {
            if (info == null && choice != null)
            {
                var download = choice.Local == null || (choice.Online != null && Net.IsNewer(choice.Online.Version, choice.Local.Version));
                if (!download && choice.Online != null)
                {
                    ShowProgress(-1, Tr.T("Checking the patch file…"));
                    // The same version as the online list's: downloaded again unless it is that very file.
                    download = !await Task.Run(() => PatchCatalog.MatchesOnline(choice));
                }
                info = download
                    ? await catalog.Download(choice, (done, total) => BeginInvoke(() =>
                    {
                        if (token.IsCancellationRequested) return;
                        ShowProgress(total > 0 ? (int)(done * 1000 / total) : -1,
                            Tr.F("Downloading… %d of %d MB", done >> 20, total >> 20));
                    }), token)
                    : choice.Local;
            }
            if (info != null && !token.IsCancellationRequested)
            {
                ShowProgress(-1, Tr.T("Checking your game file…"));
                var patch = info;
                finished = await Task.Run(() => setup.Patches.Install(patch, () => GameData.OpenFiles(root!), (done, total, files, totalFiles) =>
                    BeginInvoke(() =>
                    {
                        if (token.IsCancellationRequested) return;
                        ShowProgress((int)(done * 1000 / Math.Max(total, 1)), Tr.F("Installing… %d of %d files", files, totalFiles));
                    }), token));
                if (finished)
                {
                    setup.UsePatch(patch.Id);
                    // A download was only the way in: the installed copy is what is played.
                    if (catalog.IsDownload(patch.File)) File.Delete(patch.File!);
                }
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or HttpRequestException or InvalidOperationException)
        {
            failure = e.Message;
            cause = e;
        }
        catch (Exception e) when (e is OperationCanceledException && token.IsCancellationRequested)
        {
            // stopped by the player
        }
        // Which .patch it was, when the player brought it (Downloads, a chosen file): that file may be the fault.
        if (failure != null && info?.File != null && !catalog.IsDownload(info.File))
        {
            failure += "\n\n" + Tr.F("Patch file: %s", info.File);
        }
        var stopped = token.IsCancellationRequested;
        SetBusy(false);
        selected = null;
        Reload();
        if (failure != null)
        {
            Ui.Error(this, Tr.T("The patch couldn't be installed"),
                failure + Tr.T("\n\nWhat was done is kept: Install again carries on from there."), cause?.ToString());
        }
        else if (stopped)
        {
            Ui.Message(this, Tr.T("Stopped"), Tr.T("Stopped. Install again to carry on."));
        }
        else if (finished && info != null)
        {
            Ui.Message(this, info.Label, info.Name + Tr.T(" is installed and in use."));
        }
    }

    private void ShowProgress(int permille, string text)
    {
        progress.Visible = true;
        progress.Value = permille;
        statusDetail.Text = text;
    }

    private void SetBusy(bool value)
    {
        busy = value;
        cancel.Visible = value && work != null && workCancellable;
        cancel.Enabled = value;
        if (!value)
        {
            progress.Visible = false;
            work?.Dispose();
            work = null;
            workCancellable = true;
            cancel.Text = Tr.T("Cancel");
        }
        UpdateEnabled();
        UpdateStatus();
    }

    // --- the game file -------------------------------------------------------------------------------

    private void ChooseGameFile()
    {
        using var dialog = new OpenFileDialog
        {
            Title = Tr.T("Choose your Sengoku Basara 3 Utage game file (.iso or .rvz)"),
            Filter = Tr.T("Wii disc image") + " (*.iso, *.rvz)|*.iso;*.rvz|" + Tr.T("All files") + " (*.*)|*.*",
        };
        var current = setup.ConfiguredGame();
        if (current != null && File.Exists(current)) dialog.InitialDirectory = Path.GetDirectoryName(current);
        if (dialog.ShowDialog(this) == DialogResult.OK) ChooseGame(dialog.FileName);
    }

    private void ChooseGameFolder()
    {
        using var dialog = new FolderBrowserDialog
        {
            Description = Tr.T("Choose the folder Dolphin extracted Sengoku Basara 3 Utage to"),
            UseDescriptionForTitle = true,
        };
        if (dialog.ShowDialog(this) == DialogResult.OK) ChooseGame(dialog.SelectedPath);
    }

    private async void ChooseGame(string path)
    {
        if (GameInTheWay()) return;
        SetBusy(true);
        ShowProgress(-1, Tr.T("Looking at the game file…"));
        try
        {
            await Task.Run(() => setup.ChooseGame(path));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            SetBusy(false);
            Ui.Error(this, Tr.T("Can't use this game"), e.Message, path);
            return;
        }
        SetBusy(false);
        Reload();
    }

    // --- Play ----------------------------------------------------------------------------------------

    /// <summary>Starts the game; `coop`: straight on its co-op screen (F9 > Co-op), to make or join a room.</summary>
    private async void Play(bool coop = false)
    {
        if (busy || GameIsRunning()) return;
        if (!gameReady)
        {
            ShowTab(GameTab);
            Ui.Message(this, Tr.T("Choose your game file first"), gameInfo.Status);
            return;
        }
        Process started;
        controlsPage.Flush();
        // The ticked mods merged first when their layer isn't made yet (the first start after a change).
        if (!await PrepareMods()) return;
        try
        {
            started = await Task.Run(() => setup.Launch(process => BeginInvoke(() => GameExited(process)), coop));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            Ui.Error(this, Tr.T("The game can't start"), e.Message, setup.Layout.GameExe);
            return;
        }
        if (started.HasExited)
        {
            GameExited(started);
            return;
        }
        game = started;
        gameStarted = Environment.TickCount64;
        header.Pause(true);
        UpdateEnabled();
        UpdateStatus();
        WindowState = FormWindowState.Minimized;
    }

    /// <summary>
    /// Merges the ticked mods when their layer isn't made yet (ModsPage.prepare on Android), with progress; Cancel is
    /// Start Without Mods. A failure says why and the game starts with the patch alone: Config.toml then names no
    /// layer (GameSetup lays only a finished one over the patch). False: the player chose to look at the Mods tab.
    /// </summary>
    private async Task<bool> PrepareMods()
    {
        bool needed;
        try
        {
            needed = await Task.Run(setup.Mods.NeedsBuild);
        }
        catch (Exception)
        {
            return true;  // the mods can't even be read: the game starts without them
        }
        if (!needed) return true;
        var token = StartWork(Tr.T("Preparing mods"), cancellable: true);
        cancel.Text = Tr.T("Start Without Mods");
        ShowProgress(-1, Tr.T("Checking your game file…"));
        ModLayer.Result? made = null;
        string? failure = null;
        Exception? cause = null;
        try
        {
            made = await Task.Run(() => setup.Mods.Build((done, total, _) =>
                WorkProgress(done * 1000 / Math.Max(1, total), Tr.F("Merging… %d of %d files", done, total)), token));
        }
        catch (Exception e)
        {
            // Whatever it is (a damaged game file, no space, a bug): never a game that can't start.
            failure = e.Message;
            cause = e;
        }
        var skipped = token.IsCancellationRequested;
        EndWork();
        modsPage.Reload();
        if (skipped) return true;
        if (failure != null)
        {
            Ui.Error(this, Tr.T("Mods are off for this start"), failure + "\n\n" + Tr.T("The game starts with the patch alone."), cause?.ToString());
            return true;
        }
        if (made != null && made.Refused.Count > 0)
        {
            var names = setup.Mods.InstalledAll().ToDictionary(m => m.Id, m => m.Name);
            var why = string.Join("\n", made.RefusedOrder.Select(id => "• " + names.GetValueOrDefault(id, id) + ": " + made.Refused[id]));
            if (!Ui.Confirm(this, Tr.F("%d mods are off: see why in the Mods tab.", made.Refused.Count), why, Tr.T("Play")))
            {
                ShowTab(ModsTab);
                return false;
            }
        }
        return true;
    }

    private void GameExited(Process process)
    {
        var mine = game == null || game == process;
        if (game == process) game = null;
        if (!mine) return;
        // Into or out of a co-op session the game starts itself again: still playing.
        if (setup.Restarted(next => BeginInvoke(() => GameExited(next))) is { } again)
        {
            process.Dispose();
            game = again;
            gameStarted = Environment.TickCount64;
            return;
        }
        controlsPage.Reload();  // the game's F9 menu may have changed the controls
        LoadOptions();  // and the settings
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        header.Pause(false);
        UpdateEnabled();
        UpdateStatus();
        int code;
        try
        {
            code = process.ExitCode;
        }
        catch (InvalidOperationException)
        {
            code = 0;
        }
        process.Dispose();
        // The game stopped on a game file it couldn't read: what to do, and the tab to do it in.
        if (DamagedFile.Take(setup.Layout) is { } damage)
        {
            // The mods' merged files are made again from the packages at the next start.
            if (damage.Where == DamagedFile.Source.Mods)
            {
                setup.Mods.DropLayers();
                modsPage.Reload();
            }
            ShowTab(damage.Where switch
            {
                DamagedFile.Source.Patch => PatchTab,
                DamagedFile.Source.Mods => ModsTab,
                _ => GameTab,
            });
            Ui.Error(this, Tr.T("Damaged game file"), damage.Body(), damage.Host + "\n" + damage.Error);
            return;
        }
        // A start that ends at once with an error (a missing DLL: 0xC0000135) shows nothing of its own.
        if (code != 0 && Environment.TickCount64 - gameStarted < 15000)
        {
            Ui.Error(this, Tr.T("The game closed right after starting"),
                Tr.F("It ended with code 0x%s. Its log is in the Logs folder: send it with a report.", ((uint)code).ToString("X8")),
                setup.Layout.LogsDir);
        }
    }

    // --- updates -------------------------------------------------------------------------------------

    private async Task CheckForUpdate(bool quiet)
    {
        // Under RecompLauncher no check at all, at start or from the button: the launcher brings every release.
        if (UpdateCheck.ByRecompLauncher)
        {
            if (!quiet) Ui.Message(this, Tr.T("Updated by RecompLauncher"), Tr.T("RecompLauncher installs each new SB3Utage release itself. Update the game there."));
            return;
        }
        var installed = UpdateCheck.InstalledVersion(setup.Layout);
        try
        {
            var latest = await UpdateCheck.Latest();
            if (IsDisposed) return;
            if (latest != null && (installed == null || Net.IsNewer(latest.Version, installed)))
            {
                if (installed != null)
                {
                    newer = latest;
                    ApplyTexts();
                }
                if (!quiet)
                {
                    if (Ui.Confirm(this, Tr.F("SB3Utage %s is available", latest.Version),
                            installed != null ? Tr.F("This PC has %s. Download the new version from its release page, then extract it over this folder (your settings and saves stay in the data folder).", installed)
                                : Tr.T("This folder doesn't say its version (build-fingerprint.json). Open the release page to compare."),
                            Tr.T("Open the Release Page")))
                    {
                        Ui.OpenUrl(latest.Page);
                    }
                }
            }
            else if (!quiet)
            {
                Ui.Message(this, Tr.T("No update"), latest == null ? Tr.T("There is no Windows release yet.") : Tr.F("%s is the newest version.", installed ?? latest.Version));
            }
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException or IOException or System.Text.Json.JsonException)
        {
            if (!quiet) Ui.Error(this, Tr.T("Couldn't check for updates"), e.Message);
        }
    }

    private void OnClosing(object? sender, FormClosingEventArgs e)
    {
        controlsPage.Flush();
        if (!busy || work == null) return;
        if (!Ui.Confirm(this, Tr.T("Stop installing?"), Tr.T("What was done is kept: Install again carries on from there."), Tr.T("Stop and Close"), danger: true))
        {
            e.Cancel = true;
            return;
        }
        work.Cancel();
    }
}
