using System.Runtime.InteropServices;

namespace SB3Utage.Launcher;

/// <summary>
/// The Kontrol tab: the game's controller mapping (the same settings as its F9 menu's Controls, ControllerMap): which
/// gamepad plays each player, presets, every Classic button on a gamepad button and on keys (press to bind, clear,
/// default, conflicts), the sticks' deadzone, sensitivity and inversion, and a live test view. Every change is written
/// to Config.toml (and controller_ports.dat, controller_presets.txt) at once; the game reads them at its start.
/// </summary>
internal sealed class ControlsPage : Panel
{
    private const int CaptureSeconds = 5;

    private readonly GameSetup setup;
    private readonly Func<bool> gameRunning;
    private ControllerMap.Settings model = new();
    private ControllerMap.Port[] ports = Enumerable.Range(0, ControllerMap.PortCount).Select(_ => new ControllerMap.Port()).ToArray();
    private List<ControllerMap.Preset> presets = new();
    private List<Sdl.Pad> pads = new();
    private string padsKey = "";
    private bool active, loading;
    private Task saving = Task.CompletedTask;
    private readonly System.Windows.Forms.Timer timer = new() { Interval = 33 };
    private readonly ToolTip tips = new() { InitialDelay = 400 };

    // A press being bound: a gamepad row or a keyboard action, until when, and what was down when it began.
    private int capPad = -1, capKey = -1;
    private long capUntil;
    private HashSet<string> capHeld = new();
    private bool waitRelease;

    // the page
    private readonly TableLayoutPanel column = new();
    private readonly Label intro = Text(9.5f, Theme.Muted), running = Text(9.5f, Theme.Pending, FontStyle.Bold);
    private readonly Card playersCard = new(), presetsCard = new(), buttonsCard = new(), sticksCard = new(), testCard = new();
    private readonly Label playersTitle = Title(), playersHint = Text(9f, Theme.Muted), padsInfo = Text(9f, Theme.Secondary);
    private readonly Label[] playerLabels = { Text(10f, Theme.Text, FontStyle.Bold), Text(10f, Theme.Text, FontStyle.Bold) };
    private readonly Dropdown[] playerChoice = { new(), new() };
    private readonly Label presetsTitle = Title(), presetsHint = Text(9f, Theme.Muted), presetNote = Text(9f, Theme.Success);
    private readonly FlatButton presetXbox = Plain(), presetPs = Plain(), presetNintendo = Plain(), presetKeys = Plain();
    private readonly Label ownTitle = Text(9.5f, Theme.Secondary, FontStyle.Bold);
    private readonly Dropdown ownPresets = new();
    private readonly FlatButton ownLoad = Plain(), ownRemove = new("", FlatButton.Kind.Danger, Theme.IconDelete), ownSave = new("", FlatButton.Kind.Primary, Theme.IconCheck);
    private readonly TextBox ownName = new();
    private readonly Label ownEmpty = Text(9f, Theme.Muted);
    private FlowLayoutPanel ownRow = null!;
    private readonly Label buttonsTitle = Title(), buttonsHint = Text(9f, Theme.Muted), conflicts = Text(9.5f, Theme.Pending, FontStyle.Bold),
        layoutNote = Text(9f, Theme.Muted), captureNote = Text(9.5f, Theme.Pending, FontStyle.Bold);
    private readonly Label[] headers = { Head(), Head(), Head(), Head() };
    private readonly List<Row> rows = new();
    private readonly FlatButton resetPad = Plain(), resetKeys = Plain();
    private readonly Label sticksTitle = Title();
    private readonly StickBox[] sticks = { new(), new() };
    private readonly Label testTitle = Title(), testHint = Text(9f, Theme.Muted);
    private readonly Dropdown testPlayer = new();
    private readonly ClassicView view = new();

    /// <summary>One line of the Buttons table: a Classic input (Input >= 0) or a keyboard-only stick key.</summary>
    private sealed class Row
    {
        public int Input = -1, Action;
        public readonly Label Name = Text(10f, Theme.Text, FontStyle.Bold), What = Text(9f, Theme.Muted),
            Pad = Text(9.5f, Theme.Secondary), Keys = Text(9.5f, Theme.Secondary);
        public FlatButton? PadChange, PadClear, PadReset;
        public FlatButton KeyChange = null!, KeyClear = null!, KeyReset = null!;
    }

    /// <summary>One stick's settings.</summary>
    private sealed class StickBox
    {
        public readonly Label Title = Text(10f, Theme.Text, FontStyle.Bold), SourceLabel = Text(9.5f, Theme.Secondary),
            DeadLabel = Text(9.5f, Theme.Secondary), DeadValue = Text(9.5f, Theme.Text), SensLabel = Text(9.5f, Theme.Secondary),
            SensValue = Text(9.5f, Theme.Text), InvertXLabel = Text(9.5f, Theme.Secondary), InvertYLabel = Text(9.5f, Theme.Secondary);
        public readonly Dropdown Source = new();
        public readonly TrackBar Dead = new(), Sens = new();
        public readonly Toggle InvertX = new(), InvertY = new();
        public readonly FlatButton Default = Plain();
    }

    public ControlsPage(GameSetup setup, Func<bool> gameRunning)
    {
        this.setup = setup;
        this.gameRunning = gameRunning;
        AutoScroll = true;
        BackColor = Theme.Bg;
        Theme.DarkControl(this);
        Build();
        timer.Tick += (_, _) => Tick();
    }

    // --- building -------------------------------------------------------------------------------------------

    private static Label Text(float size, Color color, FontStyle style = FontStyle.Regular) =>
        new() { AutoSize = true, Font = Theme.Font(size, style), ForeColor = color, Margin = new Padding(0, 0, 0, 4) };

    private static Label Title() => new() { AutoSize = true, Font = Theme.Font(13f, FontStyle.Bold), ForeColor = Theme.Text, Margin = new Padding(0, 0, 0, 6) };

    private static Label Head() => new() { AutoSize = true, Font = Theme.Font(9f, FontStyle.Bold), ForeColor = Theme.Muted, Margin = new Padding(0, 6, 12, 4) };

    private static FlatButton Plain() => new("", FlatButton.Kind.Plain);

    private FlatButton Small(string name, string? glyph, EventHandler click)
    {
        var button = new FlatButton("", FlatButton.Kind.Plain, glyph)
        {
            Name = name,
            Padding = new Padding(9, 3, 9, 3),
            Margin = new Padding(0, 0, 4, 0),
            Font = Theme.Font(8.5f, FontStyle.Bold),
            GlyphSize = 8.5f,
        };
        button.Click += click;
        return button;
    }

    private static FlowLayoutPanel Flow() =>
        new() { AutoSize = true, WrapContents = true, Margin = new Padding(0, 4, 0, 4), Padding = new Padding(0), Dock = DockStyle.Fill };

    private static TableLayoutPanel Grid(int columns)
    {
        var grid = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = columns, Dock = DockStyle.Fill, Margin = new Padding(0), Padding = new Padding(0) };
        return grid;
    }

    private Card AddCard(Card card, Control body)
    {
        card.AutoSize = true;
        card.AutoSizeMode = AutoSizeMode.GrowAndShrink;
        card.Dock = DockStyle.Fill;
        card.Margin = new Padding(0, 0, 0, 12);
        card.Controls.Add(body);
        column.Controls.Add(card);
        return card;
    }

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
        intro.Margin = new Padding(2, 0, 0, 6);
        running.Margin = new Padding(2, 0, 0, 8);
        running.Visible = false;
        column.Controls.Add(intro);
        column.Controls.Add(running);

        // Players
        var p = Grid(2);
        p.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        p.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        p.Controls.Add(playersTitle, 0, 0);
        p.SetColumnSpan(playersTitle, 2);
        p.Controls.Add(playersHint, 0, 1);
        p.SetColumnSpan(playersHint, 2);
        for (var i = 0; i < 2; ++i)
        {
            var player = i;
            playerLabels[i].Margin = new Padding(0, 8, 18, 4);
            playerChoice[i].Name = "player" + (i + 1);
            playerChoice[i].Width = 360;
            playerChoice[i].Margin = new Padding(0, 4, 0, 4);
            playerChoice[i].SelectedIndexChanged += (_, _) => ChoosePad(player);
            p.Controls.Add(playerLabels[i], 0, 2 + i);
            p.Controls.Add(playerChoice[i], 1, 2 + i);
        }
        padsInfo.Margin = new Padding(0, 6, 0, 0);
        p.Controls.Add(padsInfo, 0, 4);
        p.SetColumnSpan(padsInfo, 2);
        AddCard(playersCard, p);

        // Presets
        var r = Grid(1);
        r.Controls.Add(presetsTitle);
        var builtIn = Flow();
        presetXbox.Name = "presetXbox";
        presetPs.Name = "presetPlayStation";
        presetNintendo.Name = "presetNintendo";
        presetKeys.Name = "presetKeyboard";
        presetXbox.Click += (_, _) => UsePadPreset(ControllerMap.PresetXbox, presetXbox.Text);
        presetPs.Click += (_, _) => UsePadPreset(ControllerMap.PresetPlayStation, presetPs.Text);
        presetNintendo.Click += (_, _) => UsePadPreset(ControllerMap.PresetNintendo, presetNintendo.Text);
        presetKeys.Click += (_, _) =>
        {
            model.Keys.ResetAll();
            Changed(Tr.F("Preset \"%s\" loaded.", presetKeys.Text));
        };
        builtIn.Controls.AddRange(new Control[] { presetXbox, presetPs, presetNintendo, presetKeys });
        r.Controls.Add(builtIn);
        r.Controls.Add(presetsHint);
        ownTitle.Margin = new Padding(0, 10, 0, 2);
        r.Controls.Add(ownTitle);
        ownEmpty.Margin = new Padding(0, 2, 0, 8);
        r.Controls.Add(ownEmpty);
        var own = ownRow = Flow();
        ownPresets.Name = "ownPresets";
        ownPresets.Margin = new Padding(0, 2, 8, 8);
        ownLoad.Name = "presetLoad";
        ownRemove.Name = "presetRemove";
        ownLoad.Click += (_, _) => LoadOwnPreset();
        ownRemove.Click += (_, _) => RemoveOwnPreset();
        own.Controls.AddRange(new Control[] { ownPresets, ownLoad, ownRemove });
        r.Controls.Add(own);
        var save = Flow();
        ownName.Name = "presetName";
        ownName.Width = 240;
        ownName.MaxLength = 47;
        ownName.BackColor = Theme.Raised;
        ownName.ForeColor = Theme.Text;
        ownName.BorderStyle = BorderStyle.FixedSingle;
        ownName.Font = Theme.Font(10f);
        ownName.Margin = new Padding(0, 3, 8, 8);
        ownName.TextChanged += (_, _) => ownSave.Enabled = ControllerMap.CleanPresetName(ownName.Text).Length > 0;
        ownSave.Name = "presetSave";
        ownSave.Enabled = false;
        ownSave.Click += (_, _) => SaveOwnPreset();
        save.Controls.AddRange(new Control[] { ownName, ownSave });
        r.Controls.Add(save);
        r.Controls.Add(presetNote);
        AddCard(presetsCard, r);

        // Buttons
        var b = Grid(1);
        b.Controls.Add(buttonsTitle);
        b.Controls.Add(buttonsHint);
        b.Controls.Add(layoutNote);
        conflicts.Visible = false;
        b.Controls.Add(conflicts);
        var table = Grid(6);
        table.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 55));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 45));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        table.Controls.Add(headers[0], 0, 0);
        table.Controls.Add(headers[1], 1, 0);
        table.Controls.Add(headers[2], 2, 0);
        table.SetColumnSpan(headers[2], 2);
        table.Controls.Add(headers[3], 4, 0);
        table.SetColumnSpan(headers[3], 2);
        var line = 1;
        for (var i = 0; i < ControllerMap.Inputs.Length; ++i) AddRow(table, line++, i, ControllerMap.Inputs[i].KeyAction);
        foreach (var (action, _) in ControllerMap.StickKeys) AddRow(table, line++, -1, action);
        b.Controls.Add(table);
        captureNote.Margin = new Padding(0, 6, 0, 0);
        captureNote.Visible = false;
        b.Controls.Add(captureNote);
        var resets = Flow();
        resets.Margin = new Padding(0, 10, 0, 0);
        resetPad.Name = "resetPad";
        resetKeys.Name = "resetKeys";
        resetPad.Click += (_, _) =>
        {
            CancelCapture(null);
            model.Pad = ControllerMap.Parse("");
            model.PadCustom = false;
            Changed(null);
        };
        resetKeys.Click += (_, _) =>
        {
            CancelCapture(null);
            model.Keys.ResetAll();
            Changed(null);
        };
        resets.Controls.AddRange(new Control[] { resetPad, resetKeys });
        b.Controls.Add(resets);
        AddCard(buttonsCard, b);

        // Sticks
        var s = Grid(2);
        s.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        s.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        s.Controls.Add(sticksTitle, 0, 0);
        s.SetColumnSpan(sticksTitle, 2);
        for (var i = 0; i < 2; ++i) s.Controls.Add(BuildStick(i), i, 1);
        AddCard(sticksCard, s);

        // Test
        var t = Grid(1);
        t.Controls.Add(testTitle);
        testPlayer.Name = "testPlayer";
        testPlayer.Margin = new Padding(0, 2, 0, 8);
        t.Controls.Add(testPlayer);
        view.Name = "testView";
        view.Margin = new Padding(0, 4, 0, 6);
        t.Controls.Add(view);
        t.Controls.Add(testHint);
        AddCard(testCard, t);

        Controls.Add(column);
    }

    private void AddRow(TableLayoutPanel table, int line, int input, int action)
    {
        var row = new Row { Input = input, Action = action };
        var key = input >= 0 ? ControllerMap.Inputs[input].Key : "stick" + action;
        row.Name.Margin = new Padding(0, 7, 12, 3);
        row.What.Margin = new Padding(0, 8, 12, 3);
        row.Pad.Margin = new Padding(0, 7, 8, 3);
        row.Keys.Margin = new Padding(0, 7, 8, 3);
        table.Controls.Add(row.Name, 0, line);
        table.Controls.Add(row.What, 1, line);
        table.Controls.Add(row.Pad, 2, line);
        if (input >= 0)
        {
            var padButtons = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 3, 12, 3), Padding = new Padding(0) };
            row.PadChange = Small("padChange_" + key, null, (_, _) => BeginPadCapture(input));
            row.PadClear = Small("padClear_" + key, Theme.IconCancel, (_, _) => SetPadSource(input, ""));
            row.PadReset = Small("padReset_" + key, Theme.IconUndo, (_, _) => SetPadSource(input, ControllerMap.Parse("").Source[input]));
            padButtons.Controls.AddRange(new Control[] { row.PadChange, row.PadClear, row.PadReset });
            table.Controls.Add(padButtons, 3, line);
        }
        table.Controls.Add(row.Keys, 4, line);
        var keyButtons = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, 3, 0, 3), Padding = new Padding(0) };
        row.KeyChange = Small("keyChange_" + key, null, (_, _) => BeginKeyCapture(action));
        row.KeyClear = Small("keyClear_" + key, Theme.IconCancel, (_, _) =>
        {
            CancelCapture(null);
            model.Keys.Clear(action);
            Changed(null);
        });
        row.KeyReset = Small("keyReset_" + key, Theme.IconUndo, (_, _) =>
        {
            CancelCapture(null);
            model.Keys.Reset(action);
            Changed(null);
        });
        keyButtons.Controls.AddRange(new Control[] { row.KeyChange, row.KeyClear, row.KeyReset });
        table.Controls.Add(keyButtons, 5, line);
        rows.Add(row);
    }

    private Control BuildStick(int index)
    {
        var box = sticks[index];
        var g = Grid(3);
        g.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        g.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        g.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        g.Margin = new Padding(0, 0, index == 0 ? 18 : 0, 0);
        box.Title.Margin = new Padding(0, 4, 0, 6);
        g.Controls.Add(box.Title, 0, 0);
        g.SetColumnSpan(box.Title, 3);
        box.Source.Name = (index == 0 ? "left" : "right") + "StickSource";
        box.Source.Width = 180;
        box.Source.SelectedIndexChanged += (_, _) =>
        {
            if (loading || box.Source.SelectedIndex < 0) return;
            if (!model.PadCustom)
            {
                model.Pad = ControllerMap.Parse(ControllerMap.PresetXbox);
                model.PadCustom = true;
            }
            model.Pad.Stick[index] = box.Source.SelectedIndex - 1;
            Changed(null);
        };
        AddStickRow(g, 1, box.SourceLabel, box.Source, null);
        foreach (var bar in new[] { box.Dead, box.Sens })
        {
            bar.AutoSize = false;
            bar.Height = 30;
            bar.Width = 200;
            bar.TickStyle = TickStyle.None;
            bar.BackColor = Theme.Card;
            bar.Margin = new Padding(0, 2, 6, 2);
            bar.Dock = DockStyle.Fill;
        }
        box.Dead.Name = (index == 0 ? "left" : "right") + "StickDeadzone";
        box.Dead.Minimum = 0;
        box.Dead.Maximum = ControllerMap.MaxDeadzone;
        box.Dead.SmallChange = 1;
        box.Dead.LargeChange = 5;
        box.Sens.Name = (index == 0 ? "left" : "right") + "StickSensitivity";
        box.Sens.Minimum = ControllerMap.MinSensitivity;
        box.Sens.Maximum = ControllerMap.MaxSensitivity;
        box.Sens.SmallChange = 5;
        box.Sens.LargeChange = 25;
        box.Dead.ValueChanged += (_, _) =>
        {
            if (loading) return;
            model.Sticks[index].Deadzone = box.Dead.Value;
            ShowStick(index);
            SaveSoon();
        };
        box.Sens.ValueChanged += (_, _) =>
        {
            if (loading) return;
            model.Sticks[index].Sensitivity = box.Sens.Value;
            ShowStick(index);
            SaveSoon();
        };
        AddStickRow(g, 2, box.DeadLabel, box.Dead, box.DeadValue);
        AddStickRow(g, 3, box.SensLabel, box.Sens, box.SensValue);
        box.InvertX.Name = (index == 0 ? "left" : "right") + "StickInvertX";
        box.InvertY.Name = (index == 0 ? "left" : "right") + "StickInvertY";
        box.InvertX.CheckedChanged += (_, _) =>
        {
            if (loading) return;
            model.Sticks[index].InvertX = box.InvertX.Checked;
            Changed(null);
        };
        box.InvertY.CheckedChanged += (_, _) =>
        {
            if (loading) return;
            model.Sticks[index].InvertY = box.InvertY.Checked;
            Changed(null);
        };
        AddStickRow(g, 4, box.InvertXLabel, box.InvertX, null);
        AddStickRow(g, 5, box.InvertYLabel, box.InvertY, null);
        box.Default.Name = (index == 0 ? "left" : "right") + "StickDefault";
        box.Default.Margin = new Padding(0, 8, 0, 0);
        box.Default.Click += (_, _) =>
        {
            model.Sticks[index] = new ControllerMap.Stick();
            if (model.PadCustom) model.Pad.Stick[index] = index;
            Changed(null);
        };
        g.Controls.Add(box.Default, 0, 6);
        g.SetColumnSpan(box.Default, 3);
        return g;
    }

    private static void AddStickRow(TableLayoutPanel g, int row, Label label, Control control, Label? value)
    {
        label.Margin = new Padding(0, 8, 12, 4);
        control.Margin = new Padding(0, 3, 6, 3);
        if (control is Toggle) control.Anchor = AnchorStyles.Left;
        g.Controls.Add(label, 0, row);
        g.Controls.Add(control, 1, row);
        if (value != null)
        {
            value.Margin = new Padding(0, 8, 0, 4);
            g.Controls.Add(value, 2, row);
        }
    }

    // --- texts ----------------------------------------------------------------------------------------------

    public void ApplyTexts()
    {
        intro.Text = Tr.T("Saved in Config.toml and used at the game's next start. The game's own menu (F9 > Controls) has the same settings and changes them right away.");
        running.Text = Tr.T("The game is running: what you change here is used at its next start.");
        playersTitle.Text = Tr.T("Players");
        playersHint.Text = Tr.T("The keyboard always plays player 1. Choose which gamepad plays each player; the choice is kept.");
        for (var i = 0; i < 2; ++i) playerChoice[i].AccessibleName = playerLabels[i].Text = Tr.F("Player %d", i + 1);
        presetsTitle.Text = Tr.T("Presets");
        presetXbox.Text = Tr.T("Xbox (PC default)");
        presetPs.Text = Tr.T("PlayStation (as on the PS3)");
        presetNintendo.Text = Tr.T("Nintendo style (A/B swapped)");
        presetKeys.Text = Tr.T("Keyboard default");
        presetsHint.Text = Tr.T("Xbox: guard on LT, boost on LB, as the PC game has always played. PlayStation: guard on L1, boost on L2, as SB3 on the PS3 and the Android app. Nintendo: A and B where the labels on an Xbox pad say.");
        ownTitle.Text = Tr.T("Your presets (the gamepad buttons and the keys)");
        ownEmpty.Text = Tr.T("None saved yet: give the buttons as they are now a name below.");
        ownLoad.Text = Tr.T("Load");
        ownRemove.Text = Tr.T("Remove");
        ownSave.Text = Tr.T("Save as Preset");
        ownName.PlaceholderText = ownName.AccessibleName = Tr.T("Name");
        ownPresets.AccessibleName = ownTitle.Text;
        buttonsTitle.Text = Tr.T("Buttons");
        buttonsHint.Text = Tr.T("Change, then press the gamepad button or the key within 5 seconds (Esc cancels a key). The cross clears a button, the arrow puts back its default.");
        headers[0].Text = Tr.T("Classic");
        headers[1].Text = Tr.T("Action");
        headers[2].Text = Tr.T("Gamepad");
        headers[3].Text = Tr.T("Keyboard");
        resetPad.Text = Tr.T("Reset All Gamepad Buttons");
        resetKeys.Text = Tr.T("Reset All Keys");
        foreach (var row in rows)
        {
            if (row.Input >= 0)
            {
                var input = ControllerMap.Inputs[row.Input];
                row.Name.Text = Tr.T(input.Name);
                row.What.Text = input.What.Length > 0 ? Tr.T(input.What) : "";
            }
            else
            {
                var name = ControllerMap.StickKeys.First(k => k.Action == row.Action).Name;
                row.Name.Text = Tr.T(name);
                row.What.Text = "";
            }
            var label = row.Name.Text;
            if (row.PadChange != null)
            {
                row.PadChange.Text = Tr.T("Change");
                row.PadChange.AccessibleName = Tr.F("Change the gamepad button for %s", label);
                row.PadClear!.AccessibleName = Tr.F("Clear the gamepad button for %s", label);
                row.PadReset!.AccessibleName = Tr.F("Default gamepad button for %s", label);
                tips.SetToolTip(row.PadClear, Tr.T("Clear"));
                tips.SetToolTip(row.PadReset, Tr.T("Default"));
            }
            row.KeyChange.Text = Tr.T("Change");
            row.KeyChange.AccessibleName = Tr.F("Change the key for %s", label);
            row.KeyClear.AccessibleName = Tr.F("Clear the keys for %s", label);
            row.KeyReset.AccessibleName = Tr.F("Default keys for %s", label);
            tips.SetToolTip(row.KeyClear, Tr.T("Clear"));
            tips.SetToolTip(row.KeyReset, Tr.T("Default"));
        }
        sticksTitle.Text = Tr.T("Sticks");
        for (var i = 0; i < 2; ++i)
        {
            var box = sticks[i];
            box.Title.Text = i == 0 ? Tr.T("Left stick (move)") : Tr.T("Right stick (camera)");
            box.SourceLabel.Text = Tr.T("Gamepad stick");
            box.DeadLabel.Text = Tr.T("Deadzone");
            box.SensLabel.Text = Tr.T("Sensitivity");
            box.InvertXLabel.Text = Tr.T("Invert X");
            box.InvertYLabel.Text = i == 1 ? Tr.T("Invert Y (camera up/down)") : Tr.T("Invert Y");
            box.Default.Text = Tr.T("Default");
            box.Dead.AccessibleName = box.Title.Text + ": " + box.DeadLabel.Text;
            box.Sens.AccessibleName = box.Title.Text + ": " + box.SensLabel.Text;
            box.InvertX.AccessibleName = box.Title.Text + ": " + box.InvertXLabel.Text;
            box.InvertY.AccessibleName = box.Title.Text + ": " + box.InvertYLabel.Text;
            box.Source.AccessibleName = box.Title.Text + ": " + box.SourceLabel.Text;
            box.Default.AccessibleName = box.Title.Text + ": " + box.Default.Text;
            Fill(box.Source, new[] { Tr.T("None"), Tr.T("Left stick"), Tr.T("Right stick") });
        }
        testTitle.Text = Tr.T("Test");
        testPlayer.AccessibleName = testTitle.Text + ": " + Tr.T("Players");
        view.AccessibleName = Tr.T("Test view");
        testHint.Text = Tr.T("Gamepad and keyboard, as the game reads them (the keyboard while this window is in front).");
        Fill(testPlayer, new[] { Tr.F("Player %d", 1), Tr.F("Player %d", 2) });
        if (testPlayer.SelectedIndex < 0) testPlayer.SelectedIndex = 0;
        padsKey = "";
        ShowAll();
    }

    private void Fill(Dropdown dropdown, string[] items)
    {
        var index = dropdown.SelectedIndex;
        var was = loading;
        loading = true;
        dropdown.BeginUpdate();
        dropdown.Items.Clear();
        dropdown.Items.AddRange(items);
        dropdown.SelectedIndex = index >= 0 && index < items.Length ? index : -1;
        dropdown.EndUpdate();
        var width = items.Length == 0 ? 0 : items.Max(i => TextRenderer.MeasureText(i, dropdown.Font).Width) + (int)(44 * Theme.Scale(this));
        dropdown.Width = Math.Max(dropdown.Width, width);
        loading = was;
    }

    // --- showing --------------------------------------------------------------------------------------------

    /// <summary>The tab shown (reads the files again: the game's F9 menu may have changed them) or hidden.</summary>
    public void SetActive(bool on)
    {
        if (on == active) return;
        active = on;
        if (on)
        {
            Sdl.Start(setup.Layout.DataDir);
            Reload();
            timer.Start();
        }
        else
        {
            CancelCapture(null);
            timer.Stop();
        }
    }

    public void Reload()
    {
        ConfigToml? config = null;
        try
        {
            if (File.Exists(setup.Layout.ConfigPath)) config = ConfigToml.Load(setup.Layout.ConfigPath);
        }
        catch (IOException)
        {
        }
        model = ControllerMap.Settings.Read(config);
        ports = ControllerMap.ReadPorts(ControllerMap.PortsPath(setup.Layout.DataDir));
        try
        {
            presets = ControllerMap.ReadPresets(ControllerMap.PresetsPath(setup.Layout.DataDir));
        }
        catch (IOException)
        {
            presets = new List<ControllerMap.Preset>();
        }
        padsKey = "";
        ShowAll();
    }

    private ControllerMap.PadStyle Style()
    {
        var pad = PadFor(0) ?? pads.FirstOrDefault();
        return pad?.Style ?? ControllerMap.PadStyle.Xbox;
    }

    private void ShowAll()
    {
        loading = true;
        running.Visible = gameRunning();
        ShowPlayers();
        ShowPresets();
        ShowButtons();
        for (var i = 0; i < 2; ++i)
        {
            sticks[i].Source.SelectedIndex = model.Pad.Stick[i] + 1;
            var s = model.Sticks[i];
            sticks[i].Dead.Value = Math.Clamp(s.Deadzone < 0 ? ControllerMap.PadDeadzonePercent : s.Deadzone, 0, ControllerMap.MaxDeadzone);
            sticks[i].Sens.Value = Math.Clamp(s.Sensitivity, ControllerMap.MinSensitivity, ControllerMap.MaxSensitivity);
            sticks[i].InvertX.Checked = s.InvertX;
            sticks[i].InvertY.Checked = s.InvertY;
            ShowStick(i);
        }
        loading = false;
    }

    private void ShowStick(int i)
    {
        var s = model.Sticks[i];
        sticks[i].DeadValue.Text = s.Deadzone < 0 ? Tr.F("%d%% (PAD)", ControllerMap.PadDeadzonePercent) : Tr.Printf("%d%%", s.Deadzone);
        sticks[i].SensValue.Text = Tr.Printf("%d%%", s.Sensitivity);
    }

    private void ShowPlayers()
    {
        var was = loading;
        loading = true;
        for (var player = 0; player < 2; ++player)
        {
            var items = new List<string> { Tr.T("Automatic (connection order)"), Tr.T("None") };
            items.AddRange(pads.Select((pad, i) => Tr.Printf("%d. %s", i + 1, pad.Name) + " (" + ControllerMap.StyleName(pad.Style) + ")"));
            var port = ports[player];
            var index = port.State switch
            {
                ControllerMap.PortState.None => 1,
                ControllerMap.PortState.Controller => 2 + pads.FindIndex(pad => Matches(port, pad)),
                _ => 0,
            };
            if (port.State == ControllerMap.PortState.Controller && index < 2)
            {
                items.Add(Tr.T("Saved gamepad (not connected)"));
                index = items.Count - 1;
            }
            playerChoice[player].Items.Clear();
            playerChoice[player].Items.AddRange(items.ToArray());
            playerChoice[player].SelectedIndex = index;
            var width = items.Max(t => TextRenderer.MeasureText(t, playerChoice[player].Font).Width) + (int)(44 * Theme.Scale(this));
            playerChoice[player].Width = Math.Max((int)(300 * Theme.Scale(this)), width);
        }
        if (!Sdl.Ready) padsInfo.Text = Tr.F("Gamepads can't be read here: %s", Sdl.Problem.Length > 0 ? Sdl.Problem : "SDL3.dll");
        else if (pads.Count == 0) padsInfo.Text = Tr.T("No gamepad connected.");
        else if (PadFor(0) == null) padsInfo.Text = Tr.F("Player 1 has no gamepad now; the button names below are a %s pad's.", ControllerMap.StyleName(Style()));
        else padsInfo.Text = Tr.F("Player 1's gamepad: %s layout (button names below).", ControllerMap.StyleName(Style()));
        loading = was;
    }

    private static bool Matches(ControllerMap.Port port, Sdl.Pad pad) =>
        port.Guid.Length > 0 && port.Guid == pad.Guid && (port.Serial.Length == 0 || port.Serial == pad.Serial);

    /// <summary>The pad playing `player` now, as aurora would give it (claimed pads first, then connection order).</summary>
    private Sdl.Pad? PadFor(int player)
    {
        var port = ports[player];
        if (port.State == ControllerMap.PortState.None) return null;
        if (port.State == ControllerMap.PortState.Controller) return pads.FirstOrDefault(pad => Matches(port, pad));
        var free = pads.Where(pad => !ports.Any(p => p.State == ControllerMap.PortState.Controller && Matches(p, pad))).ToList();
        var order = 0;
        for (var i = 0; i < player; ++i) if (ports[i].State == ControllerMap.PortState.Unset) ++order;
        return order < free.Count ? free[order] : null;
    }

    private void ShowPresets()
    {
        var was = loading;
        loading = true;
        var chosen = ownPresets.SelectedItem as string;
        ownPresets.Items.Clear();
        foreach (var p in presets) ownPresets.Items.Add(p.Name);
        ownPresets.SelectedIndex = chosen != null && ownPresets.Items.Contains(chosen) ? ownPresets.Items.IndexOf(chosen) : presets.Count > 0 ? 0 : -1;
        var width = presets.Count == 0 ? 0 : presets.Max(p => TextRenderer.MeasureText(p.Name, ownPresets.Font).Width) + (int)(44 * Theme.Scale(this));
        ownPresets.Width = Math.Max((int)(220 * Theme.Scale(this)), width);
        ownRow.Visible = presets.Count > 0;
        ownEmpty.Visible = presets.Count == 0;
        loading = was;
    }

    private void ShowButtons()
    {
        var style = Style();
        var defaults = ControllerMap.Parse("");
        foreach (var row in rows)
        {
            if (row.Input >= 0)
            {
                var source = model.Pad.Source[row.Input];
                var waiting = capPad == row.Input;
                row.Pad.Text = waiting ? Tr.T("Press a gamepad button…") : ControllerMap.SourceLabel(source, style);
                row.Pad.ForeColor = waiting ? Theme.Pending : source.Length == 0 ? Theme.Muted : Theme.Secondary;
                row.PadClear!.Enabled = source.Length > 0;
                row.PadReset!.Enabled = source != defaults.Source[row.Input] || !model.PadCustom;
                row.PadChange!.Enabled = Sdl.Ready;
            }
            else
            {
                row.Pad.Text = Tr.T("(stick, below)");
                row.Pad.ForeColor = Theme.Muted;
            }
            var keys = model.Keys.Keys[row.Action];
            var keyWaiting = capKey == row.Action;
            row.Keys.Text = keyWaiting ? Tr.T("Press a key…") : ControllerMap.KeysLabel(keys);
            row.Keys.ForeColor = keyWaiting ? Theme.Pending : keys.Count == 0 ? Theme.Muted : Theme.Secondary;
            row.KeyClear.Enabled = keys.Count > 0;
            row.KeyReset.Enabled = model.Keys.Value(row.Action) != new ControllerMap.Keyboard().Value(row.Action);
        }
        var found = ControllerMap.Conflicts(model.Pad);
        conflicts.Visible = found.Count > 0;
        conflicts.Text = string.Join("\n", found.Select(c => Tr.F("%s and %s both use %s.",
            Tr.T(ControllerMap.Inputs[c.First].Name), Tr.T(ControllerMap.Inputs[c.Second].Name), ControllerMap.SourceLabel(c.Source, style))));
        layoutNote.Text = model.PadCustom ? Tr.T("Gamepad: your own map (gamepad_map in Config.toml).")
            : Tr.T("Gamepad: the PC layout (Xbox). Changing a button saves your own map.");
    }

    // --- changing -------------------------------------------------------------------------------------------

    private void Note(string? text)
    {
        presetNote.Text = text ?? "";
        presetNote.ForeColor = Theme.Success;
    }

    /// <summary>After a change: shown, and written.</summary>
    private void Changed(string? note)
    {
        if (note != null) Note(note);
        var was = loading;
        ShowAll();
        loading = was;
        Save();
    }

    private System.Windows.Forms.Timer? saveSoon;

    /// <summary>A slider being dragged: written once it rests for a moment.</summary>
    private void SaveSoon()
    {
        saveSoon ??= new System.Windows.Forms.Timer { Interval = 300 };
        saveSoon.Stop();
        saveSoon.Tick -= SaveSoonTick;
        saveSoon.Tick += SaveSoonTick;
        saveSoon.Start();
    }

    private void SaveSoonTick(object? sender, EventArgs e)
    {
        saveSoon!.Stop();
        Save();
    }

    /// <summary>Writes the settings in the background, one write after the other (the first may make Config.toml).</summary>
    private void Save()
    {
        var snapshot = model.Clone();
        var layout = setup.Layout;
        saving = saving.ContinueWith(_ =>
        {
            layout.PrepareConfig();
            var config = ConfigToml.Load(layout.ConfigPath);
            if (snapshot.Write(config)) config.Save();
        }, TaskScheduler.Default).ContinueWith(t =>
        {
            var e = t.Exception?.InnerException;
            if (e != null && !IsDisposed) BeginInvoke(() => Ui.Error(FindForm(), Tr.T("Couldn't save the setting"), e.Message, layout.ConfigPath));
        }, TaskScheduler.Default);
    }

    /// <summary>Waits for the writes still going (closing, or before the game starts).</summary>
    public void Flush()
    {
        saveSoon?.Stop();
        try
        {
            saving.Wait(5000);
        }
        catch (AggregateException)
        {
        }
    }

    private void UsePadPreset(string map, string name)
    {
        CancelCapture(null);
        model.Pad = ControllerMap.Parse(map);
        model.PadCustom = true;
        Changed(Tr.F("Preset \"%s\" loaded.", name));
    }

    private void SetPadSource(int input, string source)
    {
        CancelCapture(null);
        if (!model.PadCustom)
        {
            model.Pad = ControllerMap.Parse(ControllerMap.PresetXbox);
            model.PadCustom = true;
        }
        model.Pad.Source[input] = source;
        Changed(null);
    }

    private void ChoosePad(int player)
    {
        if (loading || playerChoice[player].SelectedIndex < 0) return;
        var index = playerChoice[player].SelectedIndex;
        var port = ports[player];
        if (index == 0)
        {
            ports[player] = new ControllerMap.Port();
        }
        else if (index == 1)
        {
            ports[player] = new ControllerMap.Port { State = ControllerMap.PortState.None };
        }
        else if (index - 2 < pads.Count)
        {
            var pad = pads[index - 2];
            // A pad plays one player: the other one loses it.
            for (var other = 0; other < ports.Length; ++other)
            {
                if (other != player && ports[other].State == ControllerMap.PortState.Controller && Matches(ports[other], pad)) ports[other] = new ControllerMap.Port();
            }
            ports[player] = new ControllerMap.Port { State = ControllerMap.PortState.Controller, Guid = pad.Guid, Serial = pad.Serial };
        }
        else
        {
            return;  // the saved one, not connected: stays
        }
        if (port.State == ports[player].State && port.Guid == ports[player].Guid && port.Serial == ports[player].Serial) return;
        try
        {
            Directory.CreateDirectory(setup.Layout.DataDir);
            ControllerMap.WritePorts(ControllerMap.PortsPath(setup.Layout.DataDir), ports);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            Ui.Error(FindForm(), Tr.T("Couldn't save the setting"), e.Message, ControllerMap.PortsPath(setup.Layout.DataDir));
        }
        BeginInvoke(() =>
        {
            ShowPlayers();
            ShowButtons();
        });
    }

    private void SaveOwnPreset()
    {
        var name = ControllerMap.CleanPresetName(ownName.Text);
        if (name.Length == 0) return;
        var preset = new ControllerMap.Preset(name, ControllerMap.Format(model.Pad), model.Keys.Text());
        var at = presets.FindIndex(p => p.Name == name);
        if (at >= 0) presets[at] = preset;
        else presets.Add(preset);
        if (!WritePresets()) return;
        ownName.Text = "";
        ShowPresets();
        ownPresets.SelectedItem = name;
        Note(Tr.F("Preset \"%s\" saved.", name));
    }

    private void LoadOwnPreset()
    {
        if (ownPresets.SelectedIndex < 0 || ownPresets.SelectedIndex >= presets.Count) return;
        CancelCapture(null);
        var preset = presets[ownPresets.SelectedIndex];
        model.Pad = ControllerMap.Parse(preset.Map);
        model.PadCustom = true;
        if (preset.Keys.Length > 0) model.Keys.ApplyText(preset.Keys);
        Changed(Tr.F("Preset \"%s\" loaded.", preset.Name));
    }

    private void RemoveOwnPreset()
    {
        if (ownPresets.SelectedIndex < 0 || ownPresets.SelectedIndex >= presets.Count) return;
        var name = presets[ownPresets.SelectedIndex].Name;
        presets.RemoveAt(ownPresets.SelectedIndex);
        if (!WritePresets()) return;
        ShowPresets();
        Note(Tr.F("Preset \"%s\" removed.", name));
    }

    private bool WritePresets()
    {
        var path = ControllerMap.PresetsPath(setup.Layout.DataDir);
        try
        {
            ControllerMap.WritePresets(path, presets);
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            Ui.Error(FindForm(), Tr.T("Couldn't save the setting"), e.Message, path);
            return false;
        }
    }

    // --- binding a press ------------------------------------------------------------------------------------

    public bool Capturing => capPad >= 0 || capKey >= 0;

    private void BeginPadCapture(int input)
    {
        CancelCapture(null);
        if (!Sdl.Ready) return;
        capPad = input;
        capUntil = Environment.TickCount64 + CaptureSeconds * 1000;
        capHeld = HeldSources();
        captureNote.Visible = false;
        ShowButtons();
    }

    private void BeginKeyCapture(int action)
    {
        CancelCapture(null);
        capKey = action;
        capUntil = Environment.TickCount64 + CaptureSeconds * 1000;
        captureNote.Visible = false;
        ShowButtons();
    }

    private void CancelCapture(string? why)
    {
        if (!Capturing) return;
        capPad = capKey = -1;
        if (why != null)
        {
            captureNote.Text = why;
            captureNote.Visible = true;
        }
        ShowButtons();
    }

    /// <summary>Every gamepad button down now (gamepad_map names), and the triggers past half way.</summary>
    private HashSet<string> HeldSources()
    {
        var held = new HashSet<string>(StringComparer.Ordinal);
        foreach (var pad in pads)
        {
            for (var b = 0; b < Sdl.ButtonCount; ++b)
            {
                if (b != Sdl.ButtonGuide && Sdl.Button(pad, b)) held.Add(Sdl.ButtonName(b));
            }
            if (Sdl.Axis(pad, Sdl.AxisLeftTrigger) >= 20000) held.Add(Sdl.AxisName(Sdl.AxisLeftTrigger));
            if (Sdl.Axis(pad, Sdl.AxisRightTrigger) >= 20000) held.Add(Sdl.AxisName(Sdl.AxisRightTrigger));
        }
        return held;
    }

    /// <summary>
    /// The window's keys while a key is being bound: the pressed key (SDL's name for it, from its scan code) takes the
    /// row, Esc cancels; true when the key was taken.
    /// </summary>
    public bool HandleKey(ref Message msg, Keys keyData)
    {
        if (capKey < 0) return false;
        const int WmKeyDown = 0x0100, WmSysKeyDown = 0x0104;
        if (msg.Msg != WmKeyDown && msg.Msg != WmSysKeyDown) return false;
        var code = KeyNames.FromWindows(msg.LParam.ToInt64(), (int)(keyData & Keys.KeyCode));
        if ((keyData & Keys.KeyCode) == Keys.Escape)
        {
            CancelCapture(null);
            return true;
        }
        var name = KeyNames.Name(code);
        if (name.Length == 0) return true;
        var action = capKey;
        capKey = -1;
        model.Keys.BindOnly(action, name);
        Changed(null);
        return true;
    }

    // --- the timer: pads, captures, the test view ---------------------------------------------------------

    private void Tick()
    {
        if (!active) return;
        pads = Sdl.Poll();
        var key = string.Join("|", pads.Select(p => p.Id + ":" + p.Guid));
        if (key != padsKey)
        {
            padsKey = key;
            ShowPlayers();
            ShowButtons();
        }
        if (running.Visible != gameRunning()) running.Visible = !running.Visible;

        if (capPad >= 0)
        {
            var held = HeldSources();
            var pressed = held.FirstOrDefault(s => !capHeld.Contains(s));
            if (pressed != null)
            {
                var input = capPad;
                capPad = -1;
                SetPadSource(input, pressed);
            }
            capHeld.IntersectWith(held);  // let go: pressing it again counts
        }
        if (Capturing && Environment.TickCount64 > capUntil) CancelCapture(Tr.T("No input in 5 seconds: nothing changed."));

        UpdateView();
    }

    [DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int virtualKey);

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKey(uint code, uint mapType);

    private static bool KeyDown(string name)
    {
        var scan = KeyNames.ToWindows(KeyNames.Code(name));
        if (scan == 0) return false;
        var vk = (int)MapVirtualKey((uint)scan, 3);  // MAPVK_VSC_TO_VK_EX
        return vk != 0 && (GetAsyncKeyState(vk) & 0x8000) != 0;
    }

    private void UpdateView()
    {
        var player = Math.Max(0, testPlayer.SelectedIndex);
        var pad = PadFor(player);
        var pressed = new bool[ControllerMap.Inputs.Length];
        float lx = 0, ly = 0, rx = 0, ry = 0;
        byte tl = 0, tr = 0;
        if (pad != null)
        {
            for (var i = 0; i < pressed.Length; ++i)
            {
                pressed[i] = Sdl.SourceDown(pad, model.Pad.Source[i], out var analog);
                if (ControllerMap.Inputs[i].Key == "l") tl = analog;
                if (ControllerMap.Inputs[i].Key == "r") tr = analog;
            }
            var stickAxes = new[] { (Sdl.AxisLeftX, Sdl.AxisLeftY), (Sdl.AxisRightX, Sdl.AxisRightY) };
            for (var s = 0; s < 2; ++s)
            {
                var source = model.Pad.Stick[s];
                if (source < 0) continue;
                var (ax, ay) = stickAxes[source];
                var (x, y) = ControllerMap.Tune(Sdl.Axis(pad, ax), Sdl.Axis(pad, ay), model.Sticks[s]);
                if (s == 0) (lx, ly) = (x, y);
                else (rx, ry) = (x, y);
            }
        }
        // The keyboard plays player 1, as the game reads it (only while this window is in front: it isn't the game).
        if (player == 0 && Form.ActiveForm == FindForm() && !Capturing)
        {
            for (var i = 0; i < pressed.Length; ++i)
            {
                if (model.Keys.Keys[ControllerMap.Inputs[i].KeyAction].Any(KeyDown))
                {
                    pressed[i] = true;
                    if (ControllerMap.Inputs[i].Key == "l") tl = 255;
                    if (ControllerMap.Inputs[i].Key == "r") tr = 255;
                }
            }
            bool Held(int action) => model.Keys.Keys[action].Any(KeyDown);
            if (Held(15)) ly = 1;
            if (Held(16)) ly = -1;
            if (Held(17)) lx = -1;
            if (Held(18)) lx = 1;
            if (Held(19)) ry = 1;
            if (Held(20)) ry = -1;
            if (Held(21)) rx = -1;
            if (Held(22)) rx = 1;
        }
        view.Set(pressed, lx, ly, rx, ry, tl, tr, pad != null ? null
            : player == 0 ? Tr.T("No gamepad for this player: the keyboard only.") : Tr.T("No gamepad for this player."));
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            timer.Dispose();
            saveSoon?.Dispose();
            tips.Dispose();
        }
        base.Dispose(disposing);
    }

    protected override void OnResize(EventArgs eventargs)
    {
        base.OnResize(eventargs);
        // The column fills the width left of the scroll bar; long texts wrap inside it.
        column.MaximumSize = new Size(ClientSize.Width, 0);
        column.Width = ClientSize.Width;
        var inside = Math.Max(240, ClientSize.Width - (int)(48 * Theme.Scale(this)));
        foreach (var label in new[] { intro, running }) label.MaximumSize = new Size(Math.Max(240, ClientSize.Width - (int)(12 * Theme.Scale(this))), 0);
        foreach (var label in new[] { playersHint, padsInfo, presetsHint, presetNote, ownEmpty, buttonsHint, layoutNote, conflicts, captureNote, testHint })
        {
            label.MaximumSize = new Size(inside, 0);
        }
    }
}

/// <summary>The test view: a Classic Controller drawn with the inputs down now, the sticks' places and values.</summary>
internal sealed class ClassicView : Control
{
    private bool[] pressed = new bool[ControllerMap.Inputs.Length];
    private float lx, ly, rx, ry;
    private byte tl, tr;
    private string? message;

    public ClassicView()
    {
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
        Font = Theme.Font(9f, FontStyle.Bold);
        Size = new Size(560, 230);
    }

    protected override void OnDpiChangedAfterParent(EventArgs e)
    {
        base.OnDpiChangedAfterParent(e);
        var s = Theme.Scale(this);
        Size = new Size((int)(560 * s), (int)(230 * s));
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        var s = Theme.Scale(this);
        Size = new Size((int)(560 * s), (int)(230 * s));
    }

    /// <summary>What is down now; `note` (or null) is said above the sticks (no gamepad for the player).</summary>
    public void Set(bool[] down, float lX, float lY, float rX, float rY, byte trigL, byte trigR, string? note)
    {
        if (down.SequenceEqual(pressed) && lX == lx && lY == ly && rX == rx && rY == ry && trigL == tl && trigR == tr && note == message) return;
        pressed = (bool[])down.Clone();
        (lx, ly, rx, ry, tl, tr, message) = (lX, lY, rX, rY, trigL, trigR, note);
        Invalidate();
    }

    private bool Down(string key)
    {
        var i = Array.FindIndex(ControllerMap.Inputs, x => x.Key == key);
        return i >= 0 && pressed[i];
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Parent?.BackColor ?? Theme.Card);
        g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
        var u = Theme.Scale(this);
        Theme.FillRound(g, Theme.Raised, Theme.BorderStrong, new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), 18 * u);

        void Key(string key, string text, float x, float y, float w = 34, float h = 24)
        {
            var on = Down(key);
            var r = new RectangleF(x * u, y * u, w * u, h * u);
            Theme.FillRound(g, on ? Theme.Accent : Theme.Card, on ? Color.Empty : Theme.BorderStrong, r, 7 * u);
            TextRenderer.DrawText(g, text, Font, Rectangle.Round(r), on ? Color.White : Theme.Secondary,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
        }

        void Stick(float cx, float cy, float x, float y, string caption)
        {
            var radius = 38 * u;
            using (var ring = new SolidBrush(Theme.Card)) g.FillEllipse(ring, cx * u - radius, cy * u - radius, radius * 2, radius * 2);
            using (var edge = new Pen(Theme.BorderStrong, 1.2f * u)) g.DrawEllipse(edge, cx * u - radius, cy * u - radius, radius * 2, radius * 2);
            var dot = 9 * u;
            using (var brush = new SolidBrush(x != 0 || y != 0 ? Theme.Accent : Theme.Muted))
            {
                g.FillEllipse(brush, cx * u + x * (radius - dot) - dot, cy * u - y * (radius - dot) - dot, dot * 2, dot * 2);
            }
            var text = caption + System.FormattableString.Invariant($" {x:0.00}, {y:0.00}");
            TextRenderer.DrawText(g, text, Font, new Rectangle((int)((cx - 70) * u), (int)((cy + 44) * u), (int)(140 * u), (int)(20 * u)), Theme.Secondary,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.NoPadding);
        }

        Key("zl", "ZL", 20, 14, 40);
        Key("l", tl > 0 && tl < 255 ? "L " + tl * 100 / 255 + "%" : "L", 66, 14, 56);
        Key("r", tr > 0 && tr < 255 ? "R " + tr * 100 / 255 + "%" : "R", 438, 14, 56);
        Key("zr", "ZR", 500, 14, 40);
        Key("up", "▲", 60, 64);
        Key("left", "◀", 24, 92);
        Key("right", "▶", 96, 92);
        Key("down", "▼", 60, 120);
        Key("minus", "−", 236, 70, 34);
        Key("plus", "+", 290, 70, 34);
        Key("x", "X", 446, 60);
        Key("y", "Y", 410, 92);
        Key("a", "A", 482, 92);
        Key("b", "B", 446, 124);
        Stick(196, 150, lx, ly, "L");
        Stick(364, 150, rx, ry, "R");
        if (message != null)
        {
            TextRenderer.DrawText(g, message, Font, new Rectangle((int)(130 * u), (int)(18 * u), (int)(300 * u), (int)(40 * u)), Theme.Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.WordBreak | TextFormatFlags.NoPadding);
        }
    }
}
