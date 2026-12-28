using System.Diagnostics;
using System.Text.Json.Nodes;
using BtBridge.Core;

/// <summary>"consoletest": reading and writing in windows of commands that are opened for it (PROTOCOL.md section 7, "console").</summary>
static class ConsoleTests
{
    [System.Runtime.InteropServices.DllImport("kernel32.dll")] private static extern bool SetConsoleCtrlHandler(IntPtr f, bool add);

    public static async Task<int> Run()
    {
        int fails = 0;
        // This test runs in a console itself, and the part that writes leaves it for a while.
        var said = new List<string>();
        var log = Path.Combine(AppContext.BaseDirectory, "consoletest.txt");
        File.Delete(log);
        void Check(string name, bool ok, string more = "") { said.Add($"{name} {(ok ? "ok" : "FAILED " + more)}"); File.AppendAllText(log, said[^1] + "\n"); if (!ok) fails++; }
        Check("CONSOLE-TIDY", ConsoleText.Tidy("\r\na  \r\n\r\nב   \r\n   \r\n") == "a\n\nב", ConsoleText.Tidy("\r\na  \r\n\r\nב   \r\n   \r\n"));

        // A tab where there is only the beginning of a line isn't taken for one that ends with the same.
        Check("CONSOLE-WHICH", ConsoleText.IsEnd("a 1\nb 2\nC:\\>", "b  2\nC:\\>", true) && ConsoleText.IsEnd("C:\\>", "C:\\>\n\n", false) && !ConsoleText.IsEnd("a 1\nC:\\>", "C:\\>", false));

        IntPtr Find(string title)
        {
            var found = IntPtr.Zero;
            for (int i = 0; i < 40 && found == IntPtr.Zero; i++, Thread.Sleep(200))
                Native.EnumWindows((h, _) => { if (ConsoleText.Is(h) && Native.Title(h).Contains(title)) { found = h; return false; } return true; }, IntPtr.Zero);
            return found;
        }
        async Task Window(string name, IntPtr h)
        {
            Check(name + "-FOUND", h != IntPtr.Zero);
            if (h == IntPtr.Zero) return;
            JsonObject now = new();
            async Task<bool> Until(Func<string, bool> what)
            {
                for (int i = 0; i < 30; i++, await Task.Delay(200)) if (what((now = await ConsoleText.ReadAsync(h, null, false))["text"]!.GetValue<string>())) return true;
                return false;
            }
            Check(name + "-READ", await Until(t => t.Contains("row 40") && t.TrimEnd().EndsWith('>')), now["text"]?.GetValue<string>() ?? "");
            Check(name + "-SAME", (await ConsoleText.ReadAsync(h, now["tag"]!.GetValue<string>(), false))["same"] != null);
            var id = now["id"]!.GetValue<string>();
            Task Do(string a, string s = "", string? at = null) => ConsoleText.DoAsync(h, new() { ["a"] = a, ["s"] = s, ["id"] = at ?? id });
            await Do("send", "echo one^two שלום");
            Check(name + "-SEND", await Until(t => t.Split('\n').Any(x => x.StartsWith("onetwo"))), now["text"]!.GetValue<string>());
            Check(name + "-HEBREW", now["text"]!.GetValue<string>().Split('\n').Any(x => x.StartsWith("onetwo") && x.Contains("שלום")));
            await Do("send", "ping -n 60 127.0.0.1");
            await Until(t => t.Split('\n').Count(x => x.Contains("127.0.0.1")) >= 3);
            await Do("stop");
            Check(name + "-STOP", await Until(t => t.TrimEnd().EndsWith('>')), now["text"]!.GetValue<string>());
            string code = "";
            try { await Do("send", "echo no", "other"); code = "sent"; } catch (RemoteException ex) { code = ex.Code; }
            Check(name + "-OTHER", code == "other", code);
            try { await Do("send", "echo a\necho b"); code = ""; } catch (RemoteException ex) { code = ex.Code; }
            Check(name + "-LINES", code == "bad", code);
            await Do("send", "exit 0"); // after Ctrl+C a tab stays open otherwise
        }
        // What is opened from here would otherwise not listen to Ctrl+C, when this test itself was started so.
        SetConsoleCtrlHandler(IntPtr.Zero, false);
        const string rows = "for /l %i in (1,1,40) do @echo row %i";
        Process.Start(new ProcessStartInfo("conhost.exe", $"cmd /k \"title BTTEST-CON & {rows}\"") { UseShellExecute = true });
        await Window("CLASSIC", Find("BTTEST-CON"));
        if (File.Exists(Environment.ExpandEnvironmentVariables(@"%LOCALAPPDATA%\Microsoft\WindowsApps\wt.exe")))
        {
            // Two tabs: the second one is in front, and only it may get what is written.
            Process.Start(new ProcessStartInfo("wt.exe", $"-w new cmd /k \"title BTTEST-A & echo first\" ; new-tab cmd /k \"title BTTEST-WT & {rows}\"") { UseShellExecute = true });
            var h = Find("BTTEST-WT");
            await Window("TERMINAL", h);
            if (h != IntPtr.Zero)
            {
                await Task.Delay(1500);
                var left = await ConsoleText.ReadAsync(h, null, false);
                Check("TERMINAL-FIRST-TAB", left["text"]!.GetValue<string>() is var t && t.Contains("first") && !t.Contains("onetwo"), left.ToJsonString());
                await ConsoleText.DoAsync(h, new() { ["a"] = "send", ["s"] = "exit", ["id"] = left["id"]!.GetValue<string>() });
            }
        }
        var all = string.Join("\n", said) + "\n" + (fails == 0 ? "OK" : "FAIL");
        File.AppendAllText(log, fails == 0 ? "OK" : "FAIL");
        try { Console.WriteLine(all); } catch (IOException) { }
        return fails == 0 ? 0 : 1;
    }
}
