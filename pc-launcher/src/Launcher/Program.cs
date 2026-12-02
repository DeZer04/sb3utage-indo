namespace SB3Utage.Launcher;

internal static class Program
{
    /// <summary>
    /// SB3UtageLauncher.exe [--game-exe PATH] [--data-dir PATH]. Without them it uses the game's program beside
    /// itself (SB3Utage.exe, or WiiCompiled.exe) and the data folder that program uses.
    /// </summary>
    [STAThread]
    private static void Main(string[] args)
    {
        string? gameExe = null, dataDir = null;
        for (var i = 0; i < args.Length; ++i)
        {
            if (args[i] == "--game-exe" && i + 1 < args.Length) gameExe = args[++i];
            else if (args[i] == "--data-dir" && i + 1 < args.Length) dataDir = args[++i];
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
        Application.Run(new MainForm(new GameSetup(layout, settings)));
    }
}
