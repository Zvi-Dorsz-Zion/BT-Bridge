using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Windows.Automation;
using System.Windows.Automation.Text;

namespace BtBridge.Core;

/// <summary>
/// A window of commands (Windows Terminal, or the older one of Windows) as text, and writing a command in it (PROTOCOL.md section 7,
/// "console"). The text comes from the accessibility interface. What is written goes straight to the input of the program that runs there,
/// so neither the window nor the keyboard is touched.
/// </summary>
public static class ConsoleText
{
    private const int MostLines = 300, MostChars = 30_000, MostWrite = 4000;
    private const string Terminal = "CASCADIA_HOSTING_WINDOW_CLASS", Classic = "ConsoleWindowClass";
    private static readonly SemaphoreSlim Gate = new(1, 1);

    /// <summary>Whether this window is one of those.</summary>
    public static bool Is(IntPtr h) => Native.ClassOf(h) is Terminal or Classic;

    public static Task<JsonObject> ReadAsync(IntPtr h, string? have, bool first)
    {
        if (first) AppWindows.Prepare(h);
        return Work(h, () =>
        {
            var (id, text) = Read(h);
            var tag = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(id + "\n" + text)), 0, 8);
            var o = new JsonObject { ["ok"] = true, ["tag"] = tag };
            if (tag == have) { o["same"] = true; return o; }
            o["id"] = id;
            o["title"] = Native.Title(h);
            o["text"] = text;
            if (Native.IsHigher(h)) o["admin"] = true;
            return o;
        });
    }

    /// <summary>"send" writes <c>s</c> and Enter, "stop" is Ctrl+C. Only in the tab that the phone saw (<c>id</c>).</summary>
    public static Task<JsonObject> DoAsync(IntPtr h, JsonObject req)
    {
        if (Native.IsHigher(h)) throw new RemoteException("denied", "התוכנה הזו רצה כמנהל, ולכן ווינדוס לא מאפשר לשלוט בה מכאן");
        var what = req["a"]?.GetValue<string>();
        var s = req["s"]?.GetValue<string>() ?? "";
        if (what is not ("send" or "stop")) throw new RemoteException("unsupported", "הפעולה הזו לא מוכרת");
        // One line at a time: more would run one after another, before anybody saw what the first one did.
        if (what == "send" && s.Any(char.IsControl)) throw new RemoteException("bad", "אפשר לשלוח רק שורה אחת בכל פעם");
        if (s.Length > MostWrite) throw new RemoteException("bad", "הפקודה ארוכה מדי");
        return Work(h, () =>
        {
            var (id, text) = Read(h);
            if (id != req["id"]?.GetValue<string>()) throw new RemoteException("other", "במחשב פתוחה עכשיו כרטיסייה אחרת. שום דבר לא נשלח.");
            var pid = Inside(h, text);
            Attached(pid, () => { if (what == "send") Write(s + "\r"); else Interrupt(); return true; });
            return new JsonObject { ["ok"] = true };
        });
    }

    private static async Task<JsonObject> Work(IntPtr h, Func<JsonObject> what)
    {
        if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
        if (!Is(h)) throw new RemoteException("noconsole", "זה לא חלון של פקודות");
        const string busy = "החלון במחשב לא עונה כרגע";
        if (!await Gate.WaitAsync(TimeSpan.FromSeconds(5)).ConfigureAwait(false)) throw new RemoteException("busy", busy);
        var work = Task.Run(() =>
        {
            try { return what(); }
            finally { Gate.Release(); }
        });
        try { return await work.WaitAsync(TimeSpan.FromSeconds(10)).ConfigureAwait(false); }
        catch (Exception ex) when (ex is TimeoutException or ElementNotAvailableException or InvalidOperationException or COMException)
        {
            _ = work.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
            if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
            Log.Write($"console: {ex.GetType().Name} {ex.Message}");
            throw new RemoteException("busy", busy);
        }
    }

    // ---------------------------------------------------------------- reading

    /// <summary>The end of what is written there. The id tells one tab from another.</summary>
    private static (string Id, string Text) Read(IntPtr h)
    {
        bool terminal = Native.ClassOf(h) == Terminal;
        var all = AutomationElement.FromHandle(h).FindAll(TreeScope.Subtree, terminal
            ? new PropertyCondition(AutomationElement.ClassNameProperty, "TermControl") : new PropertyCondition(AutomationElement.AutomationIdProperty, "Text Area")).Cast<AutomationElement>().ToList();
        // A tab may be split: the part that is written in.
        var e = all.FirstOrDefault(x => x.Current.HasKeyboardFocus) ?? (all.Count == 1 ? all[0] : null)
            ?? throw new RemoteException("noconsole", all.Count == 0 ? "לא נמצא טקסט בחלון הזה" : "הכרטיסייה במחשב מחולקת לכמה חלקים, ואי אפשר לדעת לאיזה מהם הכוונה");
        if (!e.TryGetCurrentPattern(TextPattern.Pattern, out var p)) throw new RemoteException("noconsole", "לא נמצא טקסט בחלון הזה");
        var end = ((TextPattern)p).DocumentRange;
        var r = end.Clone();
        r.MoveEndpointByRange(TextPatternRangeEndpoint.Start, end, TextPatternRangeEndpoint.End);
        r.MoveEndpointByUnit(TextPatternRangeEndpoint.Start, TextUnit.Line, -MostLines);
        return (string.Join('.', e.GetRuntimeId()), Tidy(r.GetText(400_000)));
    }

    /// <summary>Every line comes as wide as the window, with spaces. Only the end stays when there is too much.</summary>
    internal static string Tidy(string s)
    {
        var rows = s.Replace("\r", "").Split('\n').Select(x => new string(x.Where(c => !char.IsControl(c)).ToArray()).TrimEnd()).ToList();
        while (rows.Count > 0 && rows[^1].Length == 0) rows.RemoveAt(rows.Count - 1);
        int from = rows.Count, size = 0;
        while (from > 0 && size + rows[from - 1].Length + 1 <= MostChars) size += rows[--from].Length + 1;
        while (from < rows.Count && rows[from].Length == 0) from++;
        return string.Join('\n', rows.Skip(from));
    }

    // ---------------------------------------------------------------- writing

    /// <summary>The program that runs in what is shown. In a window with several tabs, the one with the same last lines.</summary>
    private static uint Inside(IntPtr h, string text)
    {
        Native.GetWindowThreadProcessId(h, out var own);
        if (Native.ClassOf(h) == Classic) return own;
        // Each tab has a window that is never seen, of the program that runs in it, and it belongs to the window of the terminal.
        var found = new List<uint>();
        Native.EnumWindows((w, _) =>
        {
            if (Native.ClassOf(w) == "PseudoConsoleWindow" && Native.GetWindow(w, Native.GW_OWNER) == h) { Native.GetWindowThreadProcessId(w, out var pid); found.Add(pid); }
            return true;
        }, IntPtr.Zero);
        if (found.Count > 1)
        {
            found = found.Where(pid =>
            {
                try { var (seen, full) = Attached(pid, Screen); return IsEnd(text, seen, full); }
                catch (RemoteException) { return false; } // closed meanwhile
            }).ToList();
        }
        return found.Count == 1 ? found[0] : throw new RemoteException("unsupported", found.Count == 0
            ? "אי אפשר לכתוב בחלון הזה מכאן. אפשר לנסות בתצוגת התמונה."
            : "יש במחשב כמה כרטיסיות שנראות אותו דבר, ואי אפשר לדעת לאיזו הכוונה. שום דבר לא נשלח.");
    }

    /// <summary>
    /// Whether what a program has on its screen is the end of this text. It has only what is seen, so unless its screen is
    /// <paramref name="full"/> that must be all of it. Without spaces: a long line may be cut in another place.
    /// </summary>
    internal static bool IsEnd(string text, string screen, bool full)
    {
        static string Bare(string s) => new(s.Where(c => !char.IsWhiteSpace(c) && !char.IsControl(c)).ToArray());
        string a = Bare(text), b = Bare(screen);
        return a == b || full && b.Length > 0 && (a.EndsWith(b, StringComparison.Ordinal) || a.Length > 1000 && b.EndsWith(a, StringComparison.Ordinal));
    }

    private static readonly CtrlHandler Ignore = _ => true;

    /// <summary>This program joins the console for a moment, and leaves it. Meanwhile Ctrl+C there isn't for us.</summary>
    private static T Attached<T>(uint pid, Func<T> work)
    {
        FreeConsole();
        if (!AttachConsole(pid)) throw new RemoteException("unsupported", "ווינדוס לא מאפשר לכתוב בחלון הזה מכאן");
        SetConsoleCtrlHandler(Ignore, true);
        try { return work(); }
        finally { FreeConsole(); SetConsoleCtrlHandler(Ignore, false); }
    }

    private static IntPtr Open(string name)
    {
        var f = CreateFile(name, 0xC0000000, 3, IntPtr.Zero, 3, 0, IntPtr.Zero);
        return f != new IntPtr(-1) ? f : throw new RemoteException("unsupported", "ווינדוס לא מאפשר לכתוב בחלון הזה מכאן");
    }

    /// <summary>What is on the screen of the console, and whether it reaches the bottom.</summary>
    private static (string Text, bool Full) Screen()
    {
        var f = Open("CONOUT$");
        try
        {
            if (!GetConsoleScreenBufferInfo(f, out var i)) return ("", false);
            var s = new StringBuilder();
            var row = new char[i.Width];
            for (short y = i.Top; y <= i.Bottom; y++)
                if (ReadConsoleOutputCharacter(f, row, (uint)row.Length, (y << 16), out var n)) s.Append(row, 0, (int)n).Append('\n');
            return (s.ToString(), i.Y >= i.Bottom - 1);
        }
        finally { CloseHandle(f); }
    }

    private static void Write(string s)
    {
        var f = Open("CONIN$");
        try
        {
            var all = s.SelectMany(c => new[] { true, false }.Select(down => new InputRecord { Type = 1, Down = down ? 1 : 0, Repeat = 1, Key = (ushort)(c == '\r' ? 13 : 0), Scan = (ushort)(c == '\r' ? 28 : 0), Char = c })).ToArray();
            for (int at = 0; at < all.Length;)
            {
                var part = all.Skip(at).Take(200).ToArray();
                if (!WriteConsoleInput(f, part, (uint)part.Length, out var n) || n == 0) throw new RemoteException("unclear", "לא ברור אם כל הפקודה נכתבה. כדאי לבדוק בחלון לפני ששולחים שוב.");
                at += (int)n;
            }
        }
        finally { CloseHandle(f); }
    }

    private static void Interrupt()
    {
        if (!GenerateConsoleCtrlEvent(0, 0)) throw new RemoteException("failed", "העצירה לא התקבלה");
        Thread.Sleep(150); // it comes to everybody there, this program too
    }

    private delegate bool CtrlHandler(int what);

    [StructLayout(LayoutKind.Explicit, CharSet = CharSet.Unicode, Size = 20)]
    private struct InputRecord
    {
        [FieldOffset(0)] public ushort Type;
        [FieldOffset(4)] public int Down;
        [FieldOffset(8)] public ushort Repeat;
        [FieldOffset(10)] public ushort Key;
        [FieldOffset(12)] public ushort Scan;
        [FieldOffset(14)] public char Char;
        [FieldOffset(16)] public uint Control;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BufferInfo { public short Width, Height, X, Y; public ushort Look; public short Left, Top, Right, Bottom, MaxWidth, MaxHeight; }

    [DllImport("kernel32.dll", SetLastError = true)] private static extern bool AttachConsole(uint pid);
    [DllImport("kernel32.dll")] private static extern bool FreeConsole();
    [DllImport("kernel32.dll")] private static extern bool SetConsoleCtrlHandler(CtrlHandler f, bool add);
    [DllImport("kernel32.dll")] private static extern bool GenerateConsoleCtrlEvent(uint what, uint group);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)] private static extern IntPtr CreateFile(string name, uint access, uint share, IntPtr sec, uint how, uint flags, IntPtr t);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr h);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, EntryPoint = "WriteConsoleInputW")] private static extern bool WriteConsoleInput(IntPtr h, InputRecord[] r, uint n, out uint done);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, EntryPoint = "ReadConsoleOutputCharacterW")] private static extern bool ReadConsoleOutputCharacter(IntPtr h, [Out] char[] s, uint n, int at, out uint done);
    [DllImport("kernel32.dll")] private static extern bool GetConsoleScreenBufferInfo(IntPtr h, out BufferInfo i);
}
