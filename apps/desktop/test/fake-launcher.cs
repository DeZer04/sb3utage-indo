// A stand-in for SB3UtageLauncher.exe --live <session> (no game is started), for test/e2e.mjs part "live": it answers
// the session folder as the real launcher and game do (../live.js says what is in it), always "in a battle".
//   csc /nologo /out:SB3UtageLauncher.exe fake-launcher.cs
using System;
using System.IO;
using System.Linq;
using System.Threading;

static class FakeLauncher {
    static void Whole(string file, string text) {
        File.WriteAllText(file + ".part", text);
        for (int i = 0; ; i++) {
            try { if (File.Exists(file)) File.Delete(file); File.Move(file + ".part", file); return; }
            catch (IOException) { if (i > 40) throw; Thread.Sleep(25); }     // the app is reading it
        }
    }
    static int Main(string[] a) {
        string dir = a[1], log = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "fake-launcher.log");
        int applied = 0, textures = 0, shown = 0, pid = System.Diagnostics.Process.GetCurrentProcess().Id;
        string request = "", reload = "", detail = "";
        Action<string> say = t => File.AppendAllText(log, t + "\n");
        Action<string> state = s => Whole(Path.Combine(dir, "launcher.json"), "{\"state\":\"" + s + "\",\"launcher_pid\":" + pid + ",\"request\":\"" + request
            + "\",\"applied\":" + applied + ",\"files\":[" + (applied > 0 ? "\"nativeWii/rom/player/x.arc\"" : "") + "],\"failed\":[]}");
        Action game = () => Whole(Path.Combine(dir, "live", "status.txt"), "areas=aMission\ntexture_reloads=" + textures + "\nfiles_shown=" + shown + "\nreload=" + reload + "\nreload_detail=" + detail + "\n");
        say("session " + File.ReadAllText(Path.Combine(dir, "session.json")).Replace("\n", " "));
        state("starting"); Thread.Sleep(600); game(); state("running");
        for (DateTime end = DateTime.Now.AddMinutes(5); DateTime.Now < end; Thread.Sleep(150)) {
            if (File.Exists(Path.Combine(dir, "requests", "stop"))) { say("stop"); state("ended"); return 0; }
            foreach (string f in Directory.GetFiles(Path.Combine(dir, "requests")).Where(f => f.EndsWith(".sb3umod") || f.EndsWith(".none")).OrderBy(f => f)) {
                say("request " + Path.GetFileName(f) + " " + new FileInfo(f).Length);
                request = Path.GetFileNameWithoutExtension(f); state("applying"); Thread.Sleep(500);
                File.Copy(f, Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "last.sb3umod"), true);     // for the test to look into
                File.Delete(f); applied++; state("running");
            }
            foreach (string f in Directory.GetFiles(Path.Combine(dir, "live", "cmd"), "*.cmd").OrderBy(f => f)) {
                string op = File.ReadAllText(f).Trim(); File.Delete(f);
                say(op + " " + Directory.GetFiles(Path.Combine(dir, "textures"), "*.png").Length + " png");
                if (op == "op=textures") { textures++; game(); }
                if (op == "op=reload") { reload = "waiting"; detail = "a scene is playing"; game(); Thread.Sleep(1200); reload = "running"; detail = ""; game(); Thread.Sleep(1200); reload = "done"; detail = "1/1"; shown = 1; game(); }
            }
        }
        return 1;
    }
}
