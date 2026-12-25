namespace SB3Utage.Launcher;

internal static class Program
{
    /// <summary>
    /// SB3UtageLauncher.exe [--game-exe PATH] [--data-dir PATH] [--tab NAME]. Without them it uses the game's program
    /// beside itself (SB3Utage.exe, or WiiCompiled.exe) and the data folder that program uses; --tab opens a tab first
    /// (patch, mods, game, controls, settings, about).
    /// --live SESSION [--live-parent PID]: the desktop Mod Studio's live preview (LiveSession), with no window.
    /// </summary>
    [STAThread]
    private static void Main(string[] args)
    {
        string? gameExe = null, dataDir = null, live = null;
        var tab = -1;
        var parent = 0;
        for (var i = 0; i < args.Length; ++i)
        {
            if (args[i] == "--game-exe" && i + 1 < args.Length) gameExe = args[++i];
            else if (args[i] == "--data-dir" && i + 1 < args.Length) dataDir = args[++i];
            else if (args[i] == "--tab" && i + 1 < args.Length) tab = Array.IndexOf(MainForm.TabNames, args[++i].ToLowerInvariant());
            else if (args[i] == "--live" && i + 1 < args.Length) live = args[++i];
            else if (args[i] == "--live-parent" && i + 1 < args.Length) int.TryParse(args[++i], out parent);
        }
        if (live != null)
        {
            var dir = Path.GetDirectoryName(Environment.ProcessPath) ?? AppContext.BaseDirectory;
            var liveLayout = RuntimeLayout.Find(dir, gameExe, dataDir);
            var liveSettings = LauncherSettings.Load(liveLayout.SettingsPath);
            Tr.Init(LiveSession.Language(live) ?? (Tr.Language)liveSettings.Language);
            Environment.Exit(LiveSession.Run(new GameSetup(liveLayout, liveSettings), live, parent));
        }
        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
        Application.ThreadException += (_, e) => Ui.Error(null, Tr.T("Something went wrong"), e.Exception.ToString());

        var launcherDir = Path.GetDirectoryName(Environment.ProcessPath) ?? AppContext.BaseDirectory;
        var layout = RuntimeLayout.Find(launcherDir, gameExe, dataDir);
        var settings = LauncherSettings.Load(layout.SettingsPath);
        Tr.Init((Tr.Language)settings.Language);
        Application.Run(new MainForm(new GameSetup(layout, settings), tab));
    }
}
