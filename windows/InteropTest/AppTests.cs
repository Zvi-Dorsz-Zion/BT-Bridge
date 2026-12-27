using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using BtBridge.Core;

/// <summary>
/// Real checks of controlling one program and the separate browser, on this computer, without a phone.
/// "apptest": a small window placed off the screen (so it never gets in the way), with a button, a text field
/// and an area that knows nothing about accessibility. "browsertest": the separate browser on a test page.
/// </summary>
static class AppTests
{
    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr value);

    public static int RunWindow()
    {
        // Like the app itself: real pixels on every screen, whatever the Windows scaling.
        SetProcessDpiAwarenessContext(new IntPtr(-4));
        int clicks = 0, plainClicks = 0;
        Window? w = null;
        Button? btn = null;
        TextBox? tb = null;
        Border? plain = null;
        IntPtr hwnd = IntPtr.Zero;
        var ready = new ManualResetEventSlim();
        var ui = new Thread(() =>
        {
            btn = new Button { Content = "לחץ", Width = 120, Height = 40, Margin = new Thickness(10) };
            btn.Click += (_, _) => clicks++;
            tb = new TextBox { Width = 220, Height = 30, Margin = new Thickness(10) };
            plain = new Border { Width = 160, Height = 60, Margin = new Thickness(10), Background = Brushes.LightBlue };
            plain.MouseLeftButtonDown += (_, _) => plainClicks++;
            var sp = new StackPanel();
            sp.Children.Add(btn);
            sp.Children.Add(tb);
            sp.Children.Add(plain);
            w = new Window
            {
                Title = "בדיקת גשר בלוטוס", Content = sp, Width = 420, Height = 320, Left = -6000, Top = 100,
                WindowStartupLocation = WindowStartupLocation.Manual, ShowActivated = false, ShowInTaskbar = false,
            };
            w.Show();
            hwnd = new WindowInteropHelper(w).Handle;
            ready.Set();
            System.Windows.Threading.Dispatcher.Run();
        });
        ui.SetApartmentState(ApartmentState.STA);
        ui.IsBackground = true;
        ui.Start();
        ready.Wait();
        Thread.Sleep(800);
        int fails = 0;
        try
        {
            var listed = AppWindows.List().OfType<JsonObject>().Any(o => o["h"]!.GetValue<long>() == hwnd.ToInt64());
            Console.WriteLine($"LIST {(listed ? "has" : "lacks")} the test window (it is off the taskbar, so lacking is fine)");
            Console.WriteLine("GUESS " + AppWindows.GuessMode(hwnd));
            // Process 4 is Windows itself. When the test itself runs as administrator, that one is still above it.
            bool levels = !Native.IsHigher(hwnd) && Native.RunsHigher(4);
            Console.WriteLine($"ADMIN {(levels ? "ok" : "FAILED")}");
            if (!levels) fails++;

            var g = new WindowGrabber(hwnd);
            var mon = g.Monitors()[0];
            var px = g.Grab(0, mon.W, mon.H);
            bool captured = px != null && px.Distinct().Take(10).Count() > 3;
            Console.WriteLine($"CAPTURE {(captured ? "ok" : "FAILED")} {mon.W}x{mon.H} (the window is off the screen)");
            if (!captured) fails++;

            string mode = "";
            var input = new WindowInput(g, m => mode = m);
            Point Center(FrameworkElement e) => w!.Dispatcher.Invoke(() => e.PointToScreen(new Point(e.ActualWidth / 2, e.ActualHeight / 2)));
            void Tap(Point p) => input.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, (int)p.X, (int)p.Y, false);
            bool Wait(Func<bool> f) { for (int i = 0; i < 40 && !f(); i++) Thread.Sleep(50); return f(); }

            Tap(Center(btn!));
            bool ok = Wait(() => clicks == 1);
            Console.WriteLine($"BUTTON {(ok ? "ok" : "FAILED")} by {mode}");
            if (!ok) fails++;

            Tap(Center(tb!));
            Thread.Sleep(200);
            input.Input(new JsonObject { ["t"] = "text", ["s"] = "שלום" }, mon, 0, 0, false);
            ok = Wait(() => w!.Dispatcher.Invoke(() => tb!.Text) == "שלום");
            Console.WriteLine($"TEXT {(ok ? "ok" : "FAILED: " + w!.Dispatcher.Invoke(() => tb!.Text))} by {mode}");
            if (!ok) fails++;

            Tap(Center(plain!));
            ok = Wait(() => plainClicks == 1);
            Console.WriteLine($"PLAIN-AREA {(ok ? "ok" : "not reached")} by {mode} (no accessibility there: messages to the window)");
            input.Close();
        }
        finally { w?.Dispatcher.Invoke(() => w.Close()); }
        Console.WriteLine(fails == 0 ? "OK" : "FAIL");
        return fails == 0 ? 0 : 1;
    }

    /// <summary>A classic window (like most older programs): an area without accessibility, reached by messages, and typing.</summary>
    public static int RunClassic(bool rtl = false)
    {
        SetProcessDpiAwarenessContext(new IntPtr(-4));
        string tag = rtl ? "RTL" : "CLASSIC";
        int clicks = 0;
        System.Windows.Forms.Form? f = null;
        System.Windows.Forms.Panel? panel = null;
        System.Windows.Forms.TextBox? box = null;
        var ready = new ManualResetEventSlim();
        var ui = new Thread(() =>
        {
            f = new System.Windows.Forms.Form
            {
                Text = "בדיקת גשר בלוטוס", StartPosition = System.Windows.Forms.FormStartPosition.Manual,
                Location = new System.Drawing.Point(-6000, 100), Size = new System.Drawing.Size(420, 300), ShowInTaskbar = false,
            };
            // Like File Explorer in Hebrew Windows: the window is laid out right to left (WS_EX_LAYOUTRTL).
            if (rtl) { f.RightToLeft = System.Windows.Forms.RightToLeft.Yes; f.RightToLeftLayout = true; }
            panel = new System.Windows.Forms.Panel { Location = new System.Drawing.Point(10, 10), Size = new System.Drawing.Size(160, 60), BackColor = System.Drawing.Color.LightBlue };
            panel.MouseClick += (_, _) => clicks++;
            box = new System.Windows.Forms.TextBox { Location = new System.Drawing.Point(10, 90), Width = 220 };
            f.Controls.Add(panel);
            f.Controls.Add(box);
            f.Shown += (_, _) => ready.Set();
            System.Windows.Forms.Application.Run(f);
        });
        ui.SetApartmentState(ApartmentState.STA);
        ui.IsBackground = true;
        ui.Start();
        ready.Wait();
        Thread.Sleep(500);
        int fails = 0;
        try
        {
            var hwnd = (IntPtr)f!.Invoke(() => f.Handle);
            var g = new WindowGrabber(hwnd);
            var mon = g.Monitors()[0];
            string mode = "";
            var input = new WindowInput(g, m => mode = m);
            System.Drawing.Point Center(System.Windows.Forms.Control c) =>
                (System.Drawing.Point)f.Invoke(() => c.PointToScreen(new System.Drawing.Point(c.Width / 2, c.Height / 2)));
            bool Wait(Func<bool> cond) { for (int i = 0; i < 40 && !cond(); i++) Thread.Sleep(50); return cond(); }

            var p = Center(panel!);
            if (rtl) Console.WriteLine($"RTL-STYLE {(WindowGrabber.IsMirrored(hwnd) ? "ok" : "FAILED (window not mirrored)")}");
            // The picture: the light blue area must be where it really is on the screen (not mirrored, not shifted).
            var px = g.Grab(0, mon.W, mon.H);
            int at = (p.Y - mon.Y) * mon.W + (p.X - mon.X);
            var c = px == null || at < 0 || at >= px.Length ? -1 : px[at] & 0xFFFFFF;
            bool picOk = c == (System.Drawing.Color.LightBlue.ToArgb() & 0xFFFFFF);
            Console.WriteLine($"{tag}-PICTURE {(picOk ? "ok" : $"FAILED (color {c:X6} at the area's place)")}");
            if (!picOk) fails++;
            input.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, p.X, p.Y, false);
            bool ok = Wait(() => clicks == 1);
            Console.WriteLine($"{tag}-AREA {(ok ? "ok" : "FAILED")} by {mode}");
            if (!ok) fails++;

            p = Center(box!);
            input.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, p.X, p.Y, false);
            Thread.Sleep(200);
            input.Input(new JsonObject { ["t"] = "text", ["s"] = "abc" }, mon, 0, 0, false);
            ok = Wait(() => (string)f.Invoke(() => box!.Text) == "abc");
            Console.WriteLine($"{tag}-TEXT {(ok ? "ok" : "FAILED: " + f.Invoke(() => box!.Text))} by {mode}");
            if (!ok) fails++;
            input.Close();
        }
        finally { f?.Invoke(() => f.Close()); }
        Console.WriteLine(fails == 0 ? "OK" : "FAIL");
        return fails == 0 ? 0 : 1;
    }

    /// <param name="part">One part of the test ("first", "login", "tabs", "keep", "shared", "pages", "web", "live", "touch"), or "" for all of it.</param>
    public static async Task<int> RunBrowser(string prefer, string part = "")
    {
        // Never the real profile: the user's logins live there.
        BrowserHost.ProfileDir = Path.Combine(Path.GetTempPath(), "btb-test-profile");
        int bad = 0;
        foreach (var (name, run) in new (string, Func<Task<int>>)[]
        {
            ("first", () => RunBrowserFirst(prefer)), ("login", () => RunBrowserKeepsLogin(prefer)), ("tabs", () => RunBrowserTabs(prefer)),
            ("keep", () => RunBrowserKeep(prefer)),
            ("shared", () => RunBrowserShared(prefer)), ("pages", () => RunBrowserPages(prefer)), ("web", () => RunBrowserWeb(prefer)), ("live", () => LiveTests.Run(prefer)),
            ("touch", async () => await RunBrowserTouch(prefer) + await RunBrowserShrunk(prefer, touch: true) + await RunBrowserShrunk(prefer, touch: false)),
        })
            if (part.Length == 0 || part == name) bad += await run();
        // Only by its name: a window of the browser opens.
        if (part == "everyday") bad += await LiveTests.Everyday(prefer);
        Console.WriteLine(bad == 0 ? "OK" : "FAIL");
        return bad == 0 ? 0 : 1;
    }

    /// <summary>
    /// A small site for the tests, until its listener stops. Each connection by itself: browsers also open some ahead of time and
    /// close them without asking for anything, and these must not end the site.
    /// </summary>
    internal static Task Serve(System.Net.Sockets.TcpListener site, Func<string, string> answer) => Task.Run(async () =>
    {
        async Task One(System.Net.Sockets.TcpClient c)
        {
            using (c)
                try
                {
                    var buf = new byte[8192];
                    int n = await c.GetStream().ReadAsync(buf);
                    if (n > 0) await c.GetStream().WriteAsync(System.Text.Encoding.UTF8.GetBytes(answer(System.Text.Encoding.ASCII.GetString(buf, 0, n))));
                }
                catch { }
        }
        try { while (true) _ = One(await site.AcceptTcpClientAsync()); }
        catch { }
    });

    internal static string Page(string html, string headers = "") =>
        $"HTTP/1.1 200 OK\r\n{headers}Content-Type: text/html\r\nContent-Length: {System.Text.Encoding.UTF8.GetByteCount(html)}\r\nConnection: close\r\n\r\n{html}";

    private static async Task<int> RunBrowserFirst(string prefer)
    {
        const string html = "<meta name=viewport content='width=device-width,initial-scale=1'><body style='margin:0'>"
            + "<button style='position:absolute;left:10px;top:10px;width:200px;height:60px' onclick=\"document.title='clicked'\">x</button>"
            + "<input style='position:absolute;left:10px;top:100px;width:200px;height:40px' oninput=\"document.title='typed:'+this.value\">"
            + "</body>";
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        RemoteBrowser b;
        try { b = await RemoteBrowser.StartAsync(prefer, dir, "data:text/html," + Uri.EscapeDataString(html), 400, 700); }
        catch (Exception ex) { Console.WriteLine("START FAILED " + ex.Message); return 1; }
        int fails = 0;
        try
        {
            // The page's own title, read straight from it.
            string title = "";
            bool Wait(Func<bool> f) { for (int i = 0; i < 100 && !f(); i++) { Thread.Sleep(100); try { title = b.Eval("document.title").Result; } catch { } } return f(); }
            string? bar = null;
            b.PageChanged += (u, _) => bar = u;
            var mon = b.Monitors()[0];

            bool ok = Wait(() => b.Grab(0, 200, 350) != null);
            Console.WriteLine($"FRAME {(ok ? "ok" : "FAILED")}");
            if (!ok) fails++;

            // The picture is twice the page size, so it is sharp on the phone; taps come in picture pixels.
            Console.WriteLine($"SHARP {(mon.W == 800 && mon.H == 1400 ? "ok" : $"FAILED ({mon.W}x{mon.H})")}");
            if (mon.W != 800) fails++;

            // On a busy computer the browser may drop a click that comes milliseconds after the first picture. No finger is that fast.
            Thread.Sleep(500);
            b.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, 200, 80, false);
            ok = Wait(() => title == "clicked");
            Console.WriteLine($"CLICK {(ok ? "ok" : "FAILED, title=" + title)}");
            if (!ok) fails++;

            b.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, 200, 240, false);
            Thread.Sleep(300);
            b.Input(new JsonObject { ["t"] = "text", ["s"] = "שלום" }, mon, 0, 0, false);
            ok = Wait(() => title == "typed:שלום");
            Console.WriteLine($"TYPE {(ok ? "ok" : "FAILED, title=" + title)}");
            if (!ok) fails++;

            b.Input(new JsonObject { ["t"] = "navigate", ["url"] = "data:text/html,<title>second</title>" }, mon, 0, 0, false);
            ok = Wait(() => title == "second");
            Console.WriteLine($"NAVIGATE {(ok ? "ok" : "FAILED, title=" + title)}");
            if (!ok) fails++;
            Console.WriteLine($"ADDRESS-BAR {(bar?.StartsWith("data:") == true ? "ok" : "not reported: " + bar)}");

            // Searching from the address bar (a real site): the result page must not be the "unusual traffic" block.
            b.Input(new JsonObject { ["t"] = "navigate", ["url"] = "גשר בלוטוס" }, mon, 0, 0, false);
            Wait(() => title.Contains("Google") || title.Contains("גשר"));
            var href = b.Eval("location.href").Result;
            Console.WriteLine($"SEARCH {(href.Contains("/sorry/") ? "BLOCKED by Google" : "ok")} title={title}");
        }
        finally { b.Dispose(); }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>
    /// A real File Explorer window (mirrored in Hebrew Windows): the picture must be the window itself, not the desktop
    /// or the taskbar painted over it. Prints what it found and saves a small picture to <paramref name="png"/>.
    /// </summary>
    public static int RunExplorer(string png)
    {
        SetProcessDpiAwarenessContext(new IntPtr(-4));
        var items = AppWindows.List().Select(n => n!.AsObject()).Where(o => o["app"]?.GetValue<string>() == "explorer").ToList();
        if (items.Count == 0)
        {
            System.Diagnostics.Process.Start("explorer.exe", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments));
            for (int i = 0; i < 40 && items.Count == 0; i++)
            {
                Thread.Sleep(250);
                items = AppWindows.List().Select(n => n!.AsObject()).Where(o => o["app"]?.GetValue<string>() == "explorer").ToList();
            }
        }
        if (items.Count == 0) { Console.WriteLine("NO EXPLORER WINDOW"); return 1; }
        var hwnd = new IntPtr(items[0]["h"]!.GetValue<long>());
        AppWindows.Prepare(hwnd);
        Thread.Sleep(400);
        var g = new WindowGrabber(hwnd);
        var mon = g.Monitors()[0];
        Console.WriteLine($"WINDOW mirrored={WindowGrabber.IsMirrored(hwnd)} {mon.W}x{mon.H} at {mon.X},{mon.Y} min={items[0]["min"]}");
        var c = g.Client();
        foreach (var p in g.Popups(c)) Console.WriteLine("POPUP " + Native.ClassOf(p));
        var (w, h) = (mon.W / 2, mon.H / 2);
        var px = g.Grab(0, w, h);
        if (px == null) { Console.WriteLine("NO PICTURE"); return 1; }
        // Mostly one color and dark = what the phone showed.
        int dark = px.Count(v => ((v >> 16) & 255) + ((v >> 8) & 255) + (v & 255) < 30);
        double pct = dark * 100.0 / px.Length;
        Console.WriteLine($"DARK {pct:0.0}%  COLORS {px.Select(v => v & 0xF0F0F0).Distinct().Count()}");
        using (var bmp = new System.Drawing.Bitmap(w, h, System.Drawing.Imaging.PixelFormat.Format32bppRgb))
        {
            var d = bmp.LockBits(new System.Drawing.Rectangle(0, 0, w, h), System.Drawing.Imaging.ImageLockMode.WriteOnly, bmp.PixelFormat);
            System.Runtime.InteropServices.Marshal.Copy(px, 0, d.Scan0, px.Length);
            bmp.UnlockBits(d);
            bmp.Save(png, System.Drawing.Imaging.ImageFormat.Png);
        }
        return 0;
    }

    /// <summary>
    /// A wide page without a phone layout: the browser shows it shrunk (page scale below 1). A tap at the place where the
    /// button is seen in the picture must press it.
    /// </summary>
    private static async Task<int> RunBrowserShrunk(string prefer, bool touch)
    {
        const string html = "<html><body style='margin:0;width:1200px;height:1600px'>"
            + "<button id='b' style='position:absolute;left:600px;top:500px;width:300px;height:150px' onclick=\"document.title='hit'\">x</button>"
            + "</body></html>";
        var page = html;
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        RemoteBrowser b;
        try { b = await RemoteBrowser.StartAsync(prefer, dir, "data:text/html," + Uri.EscapeDataString(page), 360, 640, touch: touch); }
        catch (Exception ex) { Console.WriteLine("SHRUNK START FAILED " + ex.Message); return 1; }
        int fails = 0;
        try
        {
            string title = "";
            bool Wait(Func<bool> f) { for (int i = 0; i < 50 && !f(); i++) { Thread.Sleep(100); try { title = b.Eval("document.title").Result; } catch { } } return f(); }
            var mon = b.Monitors()[0];
            Wait(() => b.Grab(0, 200, 350) != null);
            Thread.Sleep(800);
            double sc = double.Parse(b.Eval("String(window.visualViewport.scale)").Result, System.Globalization.CultureInfo.InvariantCulture);
            // Where the middle of the button is seen in the picture (picture pixels = twice the screen's).
            int x = (int)Math.Round((600 + 150) * sc * 2), y = (int)Math.Round((500 + 75) * sc * 2);
            Console.WriteLine($"SHRUNK page scale {sc:0.###}, button seen at {x},{y} of {mon.W}x{mon.H}");
            var ev = new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 };
            if (touch) ev["touch"] = true;
            b.Input(ev, mon, x, y, false);
            bool ok = Wait(() => title == "hit");
            Console.WriteLine($"SHRUNK-{(touch ? "TOUCH" : "MOUSE")} {(ok ? "ok" : "FAILED, title=" + title)}");
            if (!ok) fails++;
        }
        finally { b.Dispose(); }
        return fails;
    }

    /// <summary>
    /// What a browser's own screen needs (0.7, "web"): sharp pictures, text fields and lists that are tapped (also in frames
    /// of other sites), pulling to refresh, search in the page, the page's size, back and forward, the site for phones,
    /// and downloads.
    /// </summary>
    private static async Task<int> RunBrowserWeb(string prefer)
    {
        const string head = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>";
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        int port = ((System.Net.IPEndPoint)site.LocalEndpoint).Port;
        // The same server under two names: a frame that is another site.
        string at = $"http://127.0.0.1:{port}", other = $"http://localhost:{port}";
        var slow = new TaskCompletionSource();
        async Task Answer(System.Net.Sockets.TcpClient c)
        {
            using var _ = c;
            var st = c.GetStream();
            var buf = new byte[16384];
            int n = await st.ReadAsync(buf);
            var req = System.Text.Encoding.ASCII.GetString(buf, 0, n);
            var path = req.Split(' ').ElementAtOrDefault(1) ?? "/";
            string type = "text/html; charset=utf-8", body;
            switch (path)
            {
                case "/form":
                    body = head + "<title>form</title><style>body{margin:0}input,select,iframe{position:absolute;left:10px;width:300px;height:40px}</style>"
                        + "<input id=a autofocus style='top:10px'><input id=p type=password style='top:60px'>"
                        + "<select id=s style='top:110px' onchange=\"document.title='chose '+s.value\"><option>one<option>two<option disabled>three</select>"
                        + $"<iframe src='{other}/frame' style='top:160px;height:80px'></iframe><div style='height:2500px'></div><input id=low style='top:600px'>";
                    break;
                case "/ask":
                    body = head + "<title>ask</title><style>body{margin:0}input{position:absolute;left:10px;width:300px;height:40px}</style>"
                        + "<input type=file id=f multiple accept='image/*,.txt' style='top:10px' onchange=\"document.title='files '+[...f.files].map(x=>x.name+x.size)\" oncancel=\"document.title='gave up'\">"
                        + "<input type=date id=d min=2026-01-01 style='top:60px' onchange=\"document.title='date '+d.value\">"
                        + "<input type=time id=t required style='top:110px' onchange=\"document.title='time '+t.value\">";
                    break;
                case "/frame": body = head + "<body style='margin:0'><input style='width:200px;height:40px'>"; break;
                case "/draw": body = head + "<title>draw</title><div id=d style='height:600px'></div><script>d.addEventListener('touchmove',function(e){e.preventDefault()},{passive:false})</script>"; break;
                case "/find": body = head + "<title>find</title><p>ש<b>לו</b>ם עולם<p>שָׁלוֹם רב<p hidden>שלום<div style='height:3000px'></div><p>סוף  שלום"; break;
                case "/link": body = head + "<title>link</title><a target=_blank href=/form style='position:absolute;left:0;top:0;width:300px;height:200px'>x</a>"; break;
                case "/file": type = "application/octet-stream\r\nContent-Disposition: attachment; filename=btb-test.bin"; body = new string('x', 50_000); break;
                case "/slowfile":
                    // Large: the browser calls it a download only once enough of it has come.
                    await st.WriteAsync(System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n"
                        + "Content-Disposition: attachment; filename=btb-slow.bin\r\nContent-Length: 6000000\r\nConnection: close\r\n\r\n" + new string('y', 3_000_000)));
                    await slow.Task;
                    await st.WriteAsync(System.Text.Encoding.ASCII.GetBytes(new string('y', 3_000_000)));
                    return;
                case "/stopfile":
                    await st.WriteAsync(System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n"
                        + "Content-Disposition: attachment; filename=btb-stop.bin\r\nContent-Length: 9000000\r\nConnection: close\r\n\r\n"));
                    for (int part = 0; part < 6; part++)
                    {
                        await st.WriteAsync(System.Text.Encoding.ASCII.GetBytes(new string('z', 1_000_000)));
                        await Task.Delay(700);
                    }
                    await Task.Delay(20_000);
                    return;
                case "/never": await Task.Delay(30_000); return;
                default: body = head + "<title>ua</title>" + (req.Contains("Mobile Safari") && req.Contains("sec-ch-ua-mobile: ?1", StringComparison.OrdinalIgnoreCase) ? "phone" : "computer"); break;
            }
            var bytes = System.Text.Encoding.UTF8.GetBytes(body);
            await st.WriteAsync(System.Text.Encoding.ASCII.GetBytes($"HTTP/1.1 200 OK\r\nContent-Type: {type}\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n"));
            await st.WriteAsync(bytes);
        }
        _ = Task.Run(async () =>
        {
            try { while (true) { var c = await site.AcceptTcpClientAsync(); _ = Task.Run(async () => { try { await Answer(c); } catch { } }); } }
            catch { }
        });
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        foreach (var f in Directory.Exists(dir) ? Directory.GetFiles(dir, "btb-*.bin*") : Array.Empty<string>()) File.Delete(f);
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        bool Wait(Func<bool> f, int tenths = 80) { for (int i = 0; i < tenths && !f(); i++) Thread.Sleep(100); return f(); }
        static string Read(Func<Task<string>> f) { try { return f().Result; } catch { return ""; } }

        Check("WEB-SITE-OF", RemoteBrowser.SiteOf("https://www.example.com/a") == "example.com" && RemoteBrowser.SiteOf("http://m.example.co.il") == "example.co.il"
            && RemoteBrowser.SiteOf("https://he.m.wikipedia.org/x") == "he.wikipedia.org" && RemoteBrowser.SiteOf("https://m.co.il/") == "m.co.il"
            && RemoteBrowser.SiteOf("https://mail.example.com") == "mail.example.com" && RemoteBrowser.SiteOf("about:blank") == "");

        var phones = new HashSet<string>();
        var news = new List<JsonObject>();
        RemoteBrowser? b = null;
        try
        {
            b = await RemoteBrowser.StartAsync(prefer, dir, at + "/form", 400, 700, touch: true, withTabs: true, ui: true,
                sites: new SiteChoices(phones.Contains, (s, on) => { if (on) phones.Add(s); else phones.Remove(s); }), ask: true);
            JsonArray tabs = new();
            b.TabsChanged += t => tabs = t;
            b.PageNews += o => { lock (news) news.Add(o); };
            var mon = b.Monitors()[0];
            JsonObject? Last(string what) { lock (news) return news.LastOrDefault(o => o[what] != null); }
            string Edit() => Last("edit")?["edit"]!.GetValue<string>() ?? "none";
            JsonNode? Page(string what) => Last("page")?["page"]?[what];
            void Forget() { lock (news) news.RemoveAll(o => o["page"] == null); }
            void Send(string t, Action<JsonObject>? more = null) { var o = new JsonObject { ["t"] = t }; more?.Invoke(o); b!.Input(o, b.Monitors()[0], 0, 0, false); }
            void Touch(string t, int x, int y) => b!.Input(new JsonObject { ["t"] = t, ["touch"] = true, ["n"] = 1 }, mon, x * 2, y * 2, false);
            void Drag(int x, int y, int toY) { Touch("down", x, y); for (int i = 1; i <= 6; i++) { Thread.Sleep(30); Touch("move", x, y + (toY - y) * i / 6); } }
            string Title() => Read(() => b!.Eval("document.title"));
            void Open(string path) { Send("navigate", o => o["url"] = at + path); Wait(() => Read(() => b!.Eval("location.pathname+document.readyState")) == path + "complete"); Thread.Sleep(300); }

            Check("WEB-OPEN", Wait(() => Title() == "form" && Page("load")?.GetValue<bool>() == false));
            Thread.Sleep(500);
            Check("WEB-NO-KEYBOARD-BY-ITSELF", Edit() == "none");
            // The picture itself, as it came from the browser: as sharp as it is said to be.
            var frame = typeof(RemoteBrowser).GetField("_frame", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance)!;
            (int W, int H) Picture() { if (frame.GetValue(b) is not byte[] j) return (0, 0); using var bmp = new System.Drawing.Bitmap(new MemoryStream(j)); return (bmp.Width, bmp.Height); }
            Check("WEB-SHARP", Wait(() => Picture() == (800, 1400)), Picture().ToString());

            Touch("click", 50, 30);
            Check("WEB-FIELD", Wait(() => Edit() == "text"));
            Touch("click", 50, 80);
            Check("WEB-PASSWORD", Wait(() => Edit() == "password"));
            Touch("click", 50, 180);
            Check("WEB-FIELD-IN-FRAME", Wait(() => Edit() == "text"));
            Touch("click", 50, 30);
            Thread.Sleep(800);
            Check("WEB-FIELD-AFTER-FRAME", Edit() == "text", Edit());
            Touch("click", 50, 400);
            Check("WEB-FIELD-LEFT", Wait(() => Edit() == ""));

            Touch("click", 50, 130);
            Wait(() => Last("select") != null);
            var items = Last("select")?["select"]?["items"] as JsonArray;
            Check("WEB-LIST", items?.Count == 3 && items[1]!["t"]!.GetValue<string>() == "two" && items[2]!["off"]!.GetValue<bool>());
            Send("pick", o => o["i"] = 1);
            Check("WEB-LIST-PICK", Wait(() => Title() == "chose two"));

            // The page asks for a file, and for a date.
            Open("/ask");
            Forget();
            Touch("click", 50, 30);
            Wait(() => Last("file") != null);
            var asked = Last("file")?["file"];
            var to = asked?["to"]?.GetValue<string>() ?? "";
            Check("WEB-FILE", asked?["many"]!.GetValue<bool>() == true && asked["accept"]!.GetValue<string>() == "image/*,.txt" && Directory.Exists(to), asked?.ToJsonString() ?? "");
            if (to.Length > 0)
            {
                File.WriteAllText(Path.Combine(to, "קובץ.txt"), "12345");
                Send("file-pick", o => { o["ask"] = asked!["id"]!.GetValue<int>(); o["files"] = new JsonArray(Path.Combine(to, "קובץ.txt")); });
            }
            Check("WEB-FILE-GIVEN", Wait(() => Title() == "files קובץ.txt5"), Title());
            Forget();
            Touch("click", 50, 30);
            Wait(() => Last("file") != null);
            Send("file-pick", o => o["ask"] = Last("file")?["file"]?["id"]?.GetValue<int>() ?? 0);
            Check("WEB-FILE-CANCELLED", Wait(() => Title() == "gave up"), Title());
            Touch("click", 50, 80);
            Wait(() => Last("date") != null);
            Check("WEB-DATE", Last("date")?["date"] is JsonObject day && day["k"]!.GetValue<string>() == "date" && day["min"]!.GetValue<string>() == "2026-01-01" && !day["need"]!.GetValue<bool>());
            Send("date", o => o["v"] = "2026-12-24");
            Check("WEB-DATE-GIVEN", Wait(() => Title() == "date 2026-12-24"), Title());
            Forget();
            Touch("click", 50, 130);
            Check("WEB-TIME", Wait(() => Last("date")?["date"]?["k"]?.GetValue<string>() == "time" && Last("date")!["date"]!["need"]!.GetValue<bool>()));
            Send("date", o => o["v"] = "13:05");
            Check("WEB-TIME-GIVEN", Wait(() => Title() == "time 13:05"), Title());
            Open("/form");

            // The phone's keyboard opened: the page gets shorter, and the field stays in view.
            Touch("click", 50, 620);
            Wait(() => Edit() == "text");
            Send("size", o => { o["vw"] = 400; o["vh"] = 300; });
            Check("WEB-SIZE", Wait(() => Read(() => b!.Eval("innerWidth+'x'+innerHeight")) == "400x300" && b!.Monitors()[0].H == 600 && Picture() == (800, 600)), Picture().ToString());
            Check("WEB-SIZE-FIELD-IN-VIEW", Wait(() => Read(() => b!.Eval("String(low.getBoundingClientRect().bottom<=300&&low.getBoundingClientRect().top>=0)")).ToLowerInvariant() == "true"));
            Send("size", o => { o["vw"] = 400; o["vh"] = 700; });
            Check("WEB-SIZE-BACK", Wait(() => Picture() == (800, 1400)));

            Open("/form");
            Forget();
            Drag(200, 300, 450);
            Check("WEB-PULL", Wait(() => Last("pull")?["pull"]!.GetValue<bool>() == true, 20));
            Touch("up", 200, 450);
            Drag(200, 600, 300);
            Touch("up", 200, 300);
            Thread.Sleep(600);
            Forget();
            Drag(200, 300, 350);
            Check("WEB-PULL-NOT-FROM-THE-MIDDLE", Last("pull")?["pull"]!.GetValue<bool>() != true);
            Touch("up", 200, 350);
            Open("/draw");
            Forget();
            Drag(200, 200, 350);
            Check("WEB-PULL-NOT-ON-A-DRAWING", Wait(() => Last("pull")?["pull"]!.GetValue<bool>() == false, 20));
            Touch("up", 200, 350);

            Open("/find");
            JsonNode? Found(string q) => Wait(() => Last("find")?["find"]?["q"]?.GetValue<string>() == q) ? Last("find")!["find"] : null;
            Send("find", o => { o["s"] = "שלום"; o["step"] = 0; });
            var hit = Found("שלום");
            Check("WEB-FIND", hit?["n"]!.GetValue<int>() == 3 && hit["i"]!.GetValue<int>() == 1, hit?.ToJsonString() ?? "");
            Forget();
            Send("find", o => { o["s"] = "שלום"; o["step"] = -1; });
            Check("WEB-FIND-LAST", Found("שלום")?["i"]!.GetValue<int>() == 3 && Wait(() => Read(() => b!.Eval("String(scrollY>1000)")).ToLowerInvariant() == "true"));
            Send("find", o => o["s"] = "");
            Check("WEB-FIND-END", Found("")?["n"]!.GetValue<int>() == 0);

            Check("WEB-BACK-KNOWN", Wait(() => Page("back")?.GetValue<bool>() == true && Page("fwd")?.GetValue<bool>() == false));
            Send("back");
            Check("WEB-BACK", Wait(() => Title() == "draw" && Page("fwd")?.GetValue<bool>() == true));
            Send("forward");
            Check("WEB-FORWARD", Wait(() => Title() == "find" && Page("fwd")?.GetValue<bool>() == false));

            Send("navigate", o => o["url"] = at + "/never");
            Wait(() => Page("load")?.GetValue<bool>() == true);
            Send("stop");
            Check("WEB-STOP", Wait(() => Page("load")?.GetValue<bool>() == false, 40) && Title() == "find");

            // The site for phones: chosen for this one, also when a link leads to it from another.
            string Who() => Read(() => b!.Eval("document.body.innerText"));
            Open("/ua");
            Check("WEB-AS-COMPUTER", Who() == "computer", Who());
            Send("mobile", o => o["on"] = true);
            Check("WEB-AS-PHONE", Wait(() => Who() == "phone" && Page("mobile")?.GetValue<bool>() == true) && phones.Contains("127.0.0.1"), Who());
            Send("navigate", o => o["url"] = other + "/ua");
            Check("WEB-OTHER-SITE-AS-COMPUTER", Wait(() => Read(() => b!.Eval("location.hostname")) == "localhost" && Who() == "computer"), Who());
            Thread.Sleep(5200); // a switch by a link is not made twice in a row
            _ = b.Eval($"location.href='{at}/ua'");
            Check("WEB-LINK-AS-PHONE", Wait(() => Read(() => b!.Eval("location.hostname")) == "127.0.0.1" && Who() == "phone"), Who());
            Send("mobile", o => o["on"] = false);
            Check("WEB-AS-COMPUTER-AGAIN", Wait(() => Who() == "computer" && Page("mobile")?.GetValue<bool>() == false) && phones.Count == 0, Who());

            // A tab that a link opened is a child, and closing it shows the one it came from.
            Open("/link");
            Send("tab-new", o => o["url"] = at + "/ua");
            Wait(() => tabs.Count == 2);
            Send("tab-select", o => o["tab"] = tabs[0]!["id"]!.GetValue<string>());
            Wait(() => Title() == "link");
            Thread.Sleep(500);
            Touch("click", 100, 100);
            Check("WEB-CHILD", Wait(() => tabs.Count == 3 && tabs[2]!["active"]!.GetValue<bool>() && tabs[2]!["child"]?.GetValue<bool>() == true && Title() == "form"));
            Send("tab-close", o => o["tab"] = tabs[2]!["id"]!.GetValue<string>());
            Check("WEB-CHILD-CLOSED", Wait(() => tabs.Count == 2 && Title() == "link"));

            Forget();
            // For the phone itself, also when it doesn't look: that it moves on, and stopping it from there ("dl").
            b.Phone = "phone-1";
            var told = new List<string>();
            void OnNews(BrowserHost.Download d) { lock (told) told.Add($"{d.Name} {d.State} {d.Got} {d.Total} {d.Speed > 0}"); }
            BrowserHost.DownloadNews += OnNews;
            Send("navigate", o => o["url"] = at + "/stopfile");
            bool Told(Func<string, bool> f) { lock (told) return told.Any(f); }
            string AllTold() { lock (told) return string.Join(" | ", told); }
            Check("DL-MOVES", Wait(() => Told(t => t.StartsWith("btb-stop") && t.Contains(" run ") && t.EndsWith(" 9000000 True")), 200), AllTold());
            var mine = BrowserHost.DownloadsOwned("phone-1");
            Check("DL-OWNED", mine.Count == 1 && BrowserHost.DownloadsOwned("phone-2").Count == 0, mine.Count.ToString());
            Check("DL-STOP-OTHER", !BrowserHost.StopDownload("phone-2", mine[0].Guid));
            Check("DL-STOP", BrowserHost.StopDownload("phone-1", mine[0].Guid) && Wait(() => Told(t => t.StartsWith("btb-stop") && t.Contains(" fail ")), 100), AllTold());
            Send("navigate", o => o["url"] = at + "/file");
            Check("DL-DONE", Wait(() => Told(t => t.StartsWith("btb-test") && t.Contains(" done ")), 200), AllTold());
            BrowserHost.DownloadNews -= OnNews;
            Check("WEB-DOWNLOAD", Wait(() => Last("download")?["download"]?["state"]?.GetValue<string>() == "done", 200), Last("download")?.ToJsonString() ?? "no news");
            var file = Last("download")?["download"];
            Check("WEB-DOWNLOAD-FILE", file?["size"]?.GetValue<long>() == 50_000 && File.Exists(file["path"]!.GetValue<string>()));
            Check("WEB-DOWNLOAD-NOT-LOADING", Wait(() => Page("load")?.GetValue<bool>() == false, 20));
            // Whoever started a download may leave: the file still arrives whole, and only then the browser closes.
            Send("navigate", o => o["url"] = at + "/slowfile");
            Wait(() => Last("download")?["download"]?["name"]?.GetValue<string>().StartsWith("btb-slow") == true);
            b.Dispose();
            Thread.Sleep(1500);
            var exe = BrowserHost.FindBrowser(prefer)!;
            Check("WEB-DOWNLOAD-GOES-ON", BrowserHost.IsUsed(exe));
            slow.SetResult();
            Check("WEB-DOWNLOAD-WHOLE", Wait(() => BrowserHost.DownloadsOf(exe).FirstOrDefault() is { State: "done" } d && new FileInfo(d.Path).Length == 6_000_000, 200));
            Check("WEB-CLOSED-AFTER", Wait(() => !BrowserHost.IsUsed(exe)));
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            var list = (await BrowserPages.HandleAsync(prefer, dir, new JsonObject { ["op"] = "pages", ["what"] = "downloads" }))["items"]!.AsArray();
            Check("WEB-DOWNLOADS", list.Count >= 2 && list[0]!["name"]!.GetValue<string>().StartsWith("btb-slow") && list[1]!["size"]!.GetValue<long>() == 50_000
                && list.Select(x => x!["path"]!.GetValue<string>()).Distinct().Count() == list.Count);
        }
        catch (Exception ex) { Console.WriteLine("WEB FAILED " + ex.Message); fails++; }
        finally
        {
            slow.TrySetResult();
            b?.Dispose();
            site.Stop();
        }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>Tabs (0.5.1): a new tab, a link that opens one, switching between them, and closing.</summary>
    private static async Task<int> RunBrowserTabs(string prefer)
    {
        // A small real site for the link (browsers refuse links that open "data:" pages in a new tab).
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        int sitePort = ((System.Net.IPEndPoint)site.LocalEndpoint).Port;
        _ = Serve(site, _ => Page("<title>linked</title>"));
        string first = $"<title>one</title><a id=a target=_blank style='position:absolute;left:0;top:0;width:300px;height:200px;display:block' href=\"http://127.0.0.1:{sitePort}/\">x</a>";
        const string meta = "<meta name=viewport content='width=device-width,initial-scale=1'>";
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        RemoteBrowser b;
        try { b = await RemoteBrowser.StartAsync(prefer, dir, "data:text/html," + Uri.EscapeDataString(meta + first), 400, 700, withTabs: true); }
        catch (Exception ex) { Console.WriteLine("TABS START FAILED " + ex.Message); return 1; }
        int fails = 0;
        void Check(string name, bool ok) { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED")}"); if (!ok) fails++; }
        JsonArray tabs = new();
        b.TabsChanged += a => tabs = a;
        try
        {
            var mon = b.Monitors()[0];
            bool Wait(Func<bool> f) { for (int i = 0; i < 80 && !f(); i++) Thread.Sleep(100); return f(); }
            string Title() { try { return b.Eval("document.title").Result; } catch { return ""; } }
            string Active() => tabs.OfType<JsonNode>().Where(t => t["active"]!.GetValue<bool>()).Select(t => t["id"]!.GetValue<string>()).FirstOrDefault() ?? "";
            Wait(() => Title() == "one");
            b.PushTabs(force: true);
            Wait(() => tabs.Count == 1);
            var firstId = Active();
            Check("TABS-FIRST", tabs.Count == 1 && firstId.Length > 0);

            b.Input(new JsonObject { ["t"] = "tab-new", ["url"] = "data:text/html,<title>two</title>" }, mon, 0, 0, false);
            Check("TABS-NEW", Wait(() => tabs.Count == 2 && Active() != firstId && Title() == "two"));
            var second = Active();
            Check("TABS-PICTURE", Wait(() => b.Grab(0, 100, 175) != null));

            b.Input(new JsonObject { ["t"] = "tab-select", ["tab"] = firstId }, mon, 0, 0, false);
            Check("TABS-SWITCH", Wait(() => Active() == firstId && Title() == "one"));

            // A link with target=_blank opens a tab of its own, and it is shown.
            Thread.Sleep(500);
            b.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1 }, mon, 200, 200, false);
            Check("TABS-LINK", Wait(() => tabs.Count == 3 && Title() == "linked"));

            b.Input(new JsonObject { ["t"] = "tab-close", ["tab"] = second }, mon, 0, 0, false);
            Check("TABS-CLOSE", Wait(() => tabs.Count == 2 && tabs.OfType<JsonNode>().All(t => t["id"]!.GetValue<string>() != second)));

            // Closing the last one leaves a fresh tab, not a dead browser.
            foreach (var id in tabs.OfType<JsonNode>().Select(t => t["id"]!.GetValue<string>()).ToList())
            {
                b.Input(new JsonObject { ["t"] = "tab-close", ["tab"] = id }, mon, 0, 0, false);
                Thread.Sleep(1200);
            }
            Check("TABS-LAST", Wait(() => tabs.Count == 1 && Active().Length > 0));
        }
        finally { b.Dispose(); }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>
    /// One browser for everyone (0.7): two phones at once and a tab in the background. Each sees only its own tabs, both
    /// pictures move together, the login is shared, and the browser closes only after the last one has left.
    /// </summary>
    /// <summary>The viewer leaves and comes back: every tab is as it was left. And all the ways in which they do close.</summary>
    private static async Task<int> RunBrowserKeep(string prefer)
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        bool Wait(Func<bool> f, int tenths = 80) { for (int i = 0; i < tenths && !f(); i++) Thread.Sleep(100); return f(); }
        static string Read(Func<Task<string>> f) { try { return f().Result; } catch { return ""; } }
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        var at = "http://127.0.0.1:" + ((System.Net.IPEndPoint)site.LocalEndpoint).Port;
        _ = Serve(site, req => Page($"<meta name=viewport content='width=device-width'><title>{req.Split(' ')[1].Trim('/')}</title><input id=i><div style='height:4000px'>x</div>"));
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        var exe = BrowserHost.FindBrowser(prefer)!;
        // Never the settings of the program that is installed here.
        var log = Log.Dir;
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-keep-test");
        Directory.CreateDirectory(Log.Dir);
        var bridge = new Bridge(); // without any phone connected
        RemoteBrowser? b = null;
        async Task<RemoteBrowser> Open()
        {
            var mark = KeptBrowsers.Mark("fp");
            var n = await RemoteBrowser.StartAsync(prefer, dir, at + "/a", 400, 700, touch: true, withTabs: true, ui: true, keep: true);
            KeptBrowsers.Join(n, bridge, "fp", mark);
            Wait(() => Read(() => n.Eval("document.title+document.readyState")) == "acomplete");
            return n;
        }
        try
        {
            b = await Open();
            b.Input(new JsonObject { ["t"] = "tab-new", ["url"] = at + "/b" }, b.Monitors()[0], 0, 0, false);
            Check("KEEP-TWO", Wait(() => b.Count == 2 && Read(() => b.Eval("document.title+document.readyState")) == "bcomplete"));
            Read(() => b.Eval("i.value='typed';scrollTo(0,1500);''"));
            bool told = false;
            b.TabsChanged += _ => told = true;
            Check("KEEP-IN-USE", BrowserHost.AnyUsed);
            b.ViewerLeft();
            Check("KEEP-WAITS", KeptBrowsers.Count("fp") == 2 && KeptBrowsers.Any && b.Alive && KeptBrowsers.Count("other") == 0);
            // The browser runs, but nobody uses it: a big file may go over the phone's own network.
            Check("KEEP-NOT-IN-USE", !BrowserHost.AnyUsed && BrowserHost.IsUsed(exe));
            b.PushTabs(force: true);
            Check("KEEP-NOTHING-TOLD", !told);
            var same = KeptBrowsers.Take("fp", prefer);
            Check("KEEP-SAME", same == b && KeptBrowsers.Count("fp") == 0);
            JsonArray? tabs = null;
            b.TabsChanged += t => tabs = t;
            b.Rejoin(500, 600, live: false);
            b.PushTabs(force: true);
            Check("KEEP-LIST", tabs?.Count == 2 && tabs[1]!["active"]!.GetValue<bool>() && BrowserHost.AnyUsed);
            Check("KEEP-AS-LEFT", Read(() => b.Eval("i.value+' '+scrollY")) == "typed 1500", Read(() => b.Eval("i.value+' '+scrollY")));
            Check("KEEP-NEW-SIZE", Wait(() => Read(() => b.Eval("innerWidth+'x'+innerHeight")) == "500x600"));
            Check("KEEP-PICTURE", Wait(() => b.Grab(0, 100, 120) != null));

            // Closed while it is looked at: it doesn't wait afterwards.
            KeptBrowsers.Close("fp");
            b.ViewerLeft();
            Check("KEEP-CLOSED", KeptBrowsers.Count("fp") == 0 && Wait(() => !BrowserHost.IsUsed(exe)));
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            // And while it waits, by "stop the control".
            b = await Open();
            b.ViewerLeft();
            ScreenSource.StopAll();
            Check("KEEP-STOPPED", !KeptBrowsers.Any && Wait(() => !BrowserHost.IsUsed(exe)));
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            // A viewer that didn't ask for it, as an older phone.
            b = await Open();
            b.Keep = null;
            b.ViewerLeft();
            Check("KEEP-NOT-ASKED", !KeptBrowsers.Any && Wait(() => !BrowserHost.IsUsed(exe)));
        }
        catch (Exception ex) { Console.WriteLine("KEEP FAILED " + ex); fails++; }
        finally
        {
            KeptBrowsers.CloseAll();
            b?.Dispose();
            site.Stop();
            Log.Dir = log;
        }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    private static async Task<int> RunBrowserShared(string prefer)
    {
        // A page that keeps changing (its picture must keep changing too), with a cookie set by its address.
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        int port = ((System.Net.IPEndPoint)site.LocalEndpoint).Port;
        _ = Serve(site, _ => Page("<title>live</title><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<h1 id=n>0</h1><script>var k=0;setInterval(function(){k++;n.textContent=k;document.body.style.background=k%2?'#fff':'#36c'},100)</script>"));
        var url = $"http://127.0.0.1:{port}/";
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        int fails = 0;
        void Check(string name, bool ok) { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED")}"); if (!ok) fails++; }
        bool Wait(Func<bool> f) { for (int i = 0; i < 80 && !f(); i++) Thread.Sleep(100); return f(); }
        static string Read(Func<Task<string>> f) { try { return f().Result; } catch { return ""; } }
        // How many different pictures come in two seconds.
        static int Moves(RemoteBrowser b)
        {
            int n = 0;
            int[]? last = null;
            for (int i = 0; i < 20; i++)
            {
                var px = b.Grab(0, 40, 70);
                if (px != null && (last == null || !px.AsSpan().SequenceEqual(last))) n++;
                last = px;
                Thread.Sleep(100);
            }
            return n;
        }
        RemoteBrowser? a = null, z = null;
        BackgroundTab? back = null;
        try
        {
            // Opened together: both must land in the same browser.
            var both = await Task.WhenAll(RemoteBrowser.StartAsync(prefer, dir, url, 400, 700, withTabs: true),
                RemoteBrowser.StartAsync(prefer, dir, url, 360, 640, withTabs: true));
            a = both[0];
            z = both[1];
            JsonArray tabsA = new(), tabsZ = new();
            a.TabsChanged += t => tabsA = t;
            z.TabsChanged += t => tabsZ = t;
            back = await BackgroundTab.OpenAsync(prefer, dir, url);
            Check("SHARED-OPEN", Wait(() => Read(() => a.Eval("document.title")) == "live" && Read(() => z.Eval("document.title")) == "live"
                && Read(() => back.Eval("document.title")) == "live"));
            Check("SHARED-SIZE", Read(() => a.Eval("String(innerWidth)")) == "400" && Read(() => z.Eval("String(innerWidth)")) == "360");
            Check("SHARED-IDENTITY", !Read(() => back.Eval("navigator.userAgent")).Contains("Headless"));
            Check("SHARED-PROMISE", Read(() => back.Eval("new Promise(function(r){setTimeout(function(){r('later')},300)})")) == "later");

            await a.Eval("document.cookie='who=me; max-age=600'");
            Check("SHARED-LOGIN", Read(() => z.Eval("document.cookie")).Contains("who=me") && Read(() => back.Eval("document.cookie")).Contains("who=me"));

            // A new tab of one phone must not take the other's window.
            a.Input(new JsonObject { ["t"] = "tab-new", ["url"] = url }, a.Monitors()[0], 0, 0, false);
            Wait(() => tabsA.Count == 2);
            z.PushTabs(force: true);
            Check("SHARED-OWN-TABS", tabsA.Count == 2 && tabsZ.Count == 1);
            Wait(() => a.Grab(0, 40, 70) != null && z.Grab(0, 40, 70) != null);
            var moves = await Task.WhenAll(Task.Run(() => Moves(a)), Task.Run(() => Moves(z)));
            Console.WriteLine($"SHARED moves {moves[0]}, {moves[1]}");
            Check("SHARED-PICTURES", moves[0] >= 5 && moves[1] >= 5);

            a.Dispose();
            Thread.Sleep(1500);
            Check("SHARED-ONE-LEFT", z.Alive && Read(() => z.Eval("document.title")) == "live" && Moves(z) >= 5);
            z.Dispose();
            Thread.Sleep(1500);
            var k1 = Read(() => back.Eval("String(k)"));
            Thread.Sleep(1000);
            var k2 = Read(() => back.Eval("String(k)"));
            Check("SHARED-BACKGROUND", int.TryParse(k1, out var n1) && int.TryParse(k2, out var n2) && n2 - n1 >= 5);

            back.Dispose();
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            Check("SHARED-CLOSED", !z.Alive && !File.Exists(Path.Combine(BrowserHost.ProfileFor(BrowserHost.FindBrowser(prefer)!), "lockfile")));

            // Opened again while the last one is still closing: waits for it, and gets the same logins.
            var c1 = await RemoteBrowser.StartAsync(prefer, dir, url, 400, 700);
            c1.Dispose();
            var c2 = await RemoteBrowser.StartAsync(prefer, dir, url, 400, 700);
            Check("SHARED-REOPEN", Wait(() => Read(() => c2.Eval("document.cookie")).Contains("who=me")));
            c2.Dispose();
        }
        catch (Exception ex) { Console.WriteLine("SHARED FAILED " + ex.Message); fails++; }
        finally
        {
            a?.Dispose();
            z?.Dispose();
            back?.Dispose();
            site.Stop();
        }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>
    /// Bookmarks, history and recent tabs (0.7), tabs restored from the last time, and a profile that a window holds.
    /// </summary>
    private static async Task<int> RunBrowserPages(string prefer)
    {
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        int port = ((System.Net.IPEndPoint)site.LocalEndpoint).Port;
        _ = Serve(site, _ => Page("<meta charset=utf-8><title>דף ניסיון</title>x"));
        var home = $"http://127.0.0.1:{port}/";
        // The mark is new in every run: the test profile stays from one run to the next.
        var mark = "m" + DateTime.Now.Ticks;
        var url = home + mark + "?a=1&b='\"100%_";
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        var exe = BrowserHost.FindBrowser(prefer)!;
        int fails = 0;
        void Check(string name, bool ok) { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED")}"); if (!ok) fails++; }
        bool Wait(Func<bool> f, int tenths = 80) { for (int i = 0; i < tenths && !f(); i++) Thread.Sleep(100); return f(); }
        static string Read(Func<Task<string>> f) { try { return f().Result; } catch { return ""; } }
        Task<JsonObject> Ask(JsonObject q) => BrowserPages.HandleAsync(prefer, dir, q);
        static IEnumerable<JsonObject> All(JsonNode? items) => (items as JsonArray ?? new()).OfType<JsonObject>()
            .SelectMany(x => x["items"] is JsonNode inner ? All(inner) : new[] { x });
        RemoteBrowser? b = null;
        try
        {
            b = await RemoteBrowser.StartAsync(prefer, dir, home, 400, 700, withTabs: true);
            JsonArray tabs = new();
            b.TabsChanged += t => tabs = t;
            var mon = b.Monitors()[0];
            b.Input(new JsonObject { ["t"] = "tab-new", ["url"] = url }, mon, 0, 0, false);
            Wait(() => Read(() => b.Eval("location.href")).Contains(mark) && tabs.Count == 2);
            var full = Read(() => b.Eval("location.href"));

            var add = new JsonObject { ["op"] = "bookmark", ["url"] = full, ["title"] = "סימנייה \"עם\" 'גרשיים' " + mark };
            var one = await Ask(add);
            var two = await Ask(add);
            Check("PAGES-ADD", one["had"]!.GetValue<bool>() == false && two["had"]!.GetValue<bool>());
            var tree = await Ask(new JsonObject { ["op"] = "pages", ["what"] = "bookmarks" });
            var found = All(tree["items"]).Where(x => x["url"]?.GetValue<string>() == full).ToList();
            Check("PAGES-BOOKMARKS", found.Count == 1 && found[0]["title"]!.GetValue<string>().EndsWith("'גרשיים' " + mark));
            string id = found[0]["id"]!.GetValue<string>();
            bool refused = false;
            try { await Ask(new JsonObject { ["op"] = "bookmark", ["remove"] = id, ["url"] = home }); } catch (RemoteException) { refused = true; }
            await Ask(new JsonObject { ["op"] = "bookmark", ["remove"] = id, ["url"] = full });
            tree = await Ask(new JsonObject { ["op"] = "pages", ["what"] = "bookmarks" });
            Check("PAGES-REMOVE", refused && !All(tree["items"]).Any(x => x["url"]?.GetValue<string>() == full));
            refused = false;
            try { await Ask(new JsonObject { ["op"] = "bookmark", ["url"] = "file:///C:/Windows/win.ini", ["title"] = "x" }); } catch (RemoteException) { refused = true; }
            Check("PAGES-WEB-ONLY", refused);
            b.PushTabs(force: true);
            Check("PAGES-VIEWER-UNTOUCHED", Wait(() => tabs.Count == 2) && Read(() => b.Eval("location.href")) == full);

            // The browser writes a visit to its file within some seconds.
            JsonObject Visits(string q) => Ask(new JsonObject { ["op"] = "pages", ["what"] = "history", ["q"] = q }).Result;
            Check("PAGES-HISTORY", Wait(() => Visits(mark)["items"]!.AsArray().Count == 1, 200));
            var visit = Visits(mark + " ניסיון")["items"]!.AsArray().FirstOrDefault();
            Check("PAGES-HISTORY-ITEM", visit?["title"]?.GetValue<string>() == "דף ניסיון" && visit["url"]!.GetValue<string>() == full
                && Math.Abs(visit["at"]!.GetValue<long>() - DateTimeOffset.Now.ToUnixTimeMilliseconds()) < 120_000);
            // "%" and "_" are letters to look for, not wildcards.
            Check("PAGES-HISTORY-WILD", Visits(mark + " a%b")["items"]!.AsArray().Count == 0 && Visits(mark.Replace('m', '_'))["items"]!.AsArray().Count == 0);
            Check("PAGES-HISTORY-WEB", Visits("")["items"]!.AsArray().All(x => BrowserPages.IsWeb(x!["url"]!.GetValue<string>())));

            var active = tabs.OfType<JsonNode>().First(t => t["active"]!.GetValue<bool>())["id"]!.GetValue<string>();
            b.Input(new JsonObject { ["t"] = "tab-close", ["tab"] = active }, mon, 0, 0, false);
            Wait(() => tabs.Count == 1);
            var recent = await Ask(new JsonObject { ["op"] = "pages", ["what"] = "recent" });
            Check("PAGES-RECENT", recent["closed"]!.AsArray().FirstOrDefault()?["url"]?.GetValue<string>() == full && recent["devices"] is JsonArray);

            // "Continue where you left off": the tabs of the last time must not come back to run with nobody to see them.
            string pref(int v) => $"new Promise(function(r){{chrome.settingsPrivate.setPref('session.restore_on_startup',{v},'',function(x){{r(String(x))}})}})";
            using (var set = await BackgroundTab.OpenAsync(prefer, dir, "chrome://settings/")) Check("PAGES-RESTORE-SET", await set.Eval(pref(1)) == "true");
            b.Input(new JsonObject { ["t"] = "navigate", ["url"] = full }, mon, 0, 0, false);
            Wait(() => Read(() => b.Eval("location.href")) == full);
            b.Dispose();
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            using (var again = await BackgroundTab.OpenAsync(prefer, dir, "about:blank"))
            {
                Thread.Sleep(3000);
                int devPort = int.Parse(File.ReadLines(Path.Combine(BrowserHost.ProfileFor(exe), "DevToolsActivePort")).First());
                using var http = new HttpClient();
                var open = JsonNode.Parse(await http.GetStringAsync($"http://127.0.0.1:{devPort}/json/list"))!.AsArray()
                    .Where(x => x!["type"]!.GetValue<string>() == "page").Select(x => x!["url"]!.GetValue<string>()).ToList();
                Check("PAGES-NOT-RESTORED", open.All(x => !BrowserPages.IsWeb(x)));
            }
            using (var set = await BackgroundTab.OpenAsync(prefer, dir, "chrome://settings/")) await set.Eval(pref(5));
            BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));

            // A window holds the profile (here: only its file, opened the way the browser does): refused, with an explanation.
            var lockFile = Path.Combine(BrowserHost.ProfileFor(exe), "lockfile");
            using (new FileStream(lockFile, FileMode.Create, FileAccess.Write, FileShare.Read, 1, FileOptions.DeleteOnClose))
            {
                string code = "";
                try { (await RemoteBrowser.StartAsync(prefer, dir, home, 400, 700)).Dispose(); } catch (RemoteException ex) { code = ex.Code; }
                Check("PAGES-WINDOW-BUSY", code == "busy" && BrowserHost.IsWindowOpen(exe));
                // The history needs only the file.
                Check("PAGES-HISTORY-ALONE", Visits(mark)["items"]!.AsArray().Count == 1);
            }
            Check("PAGES-WINDOW-CLOSED", !BrowserHost.IsWindowOpen(exe));
        }
        catch (Exception ex) { Console.WriteLine("PAGES FAILED " + ex.Message); fails++; }
        finally
        {
            b?.Dispose();
            site.Stop();
        }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>A login cookie that was just set must still be there after the browser closes and opens again.</summary>
    private static async Task<int> RunBrowserKeepsLogin(string prefer)
    {
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        var server = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        server.Start();
        int port = ((System.Net.IPEndPoint)server.LocalEndpoint).Port;
        string lastCookie = "";
        var loop = Serve(server, req =>
        {
            if (!req.StartsWith("GET / ")) return "HTTP/1.1 404 x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            foreach (var line in req.Split("\r\n")) if (line.StartsWith("Cookie:")) lastCookie = line;
            return Page("<title>ok</title>", "Set-Cookie: stay=1; Max-Age=86400; Path=/\r\n");
        });
        int fails = 0;
        try
        {
            var url = $"http://127.0.0.1:{port}/";
            for (int round = 1; round <= 2; round++)
            {
                var b = await RemoteBrowser.StartAsync(prefer, dir, url, 400, 700);
                for (int i = 0; i < 50 && b.Eval("document.title").Result != "ok"; i++) Thread.Sleep(100);
                b.Dispose();
                BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
            }
            bool ok = lastCookie.Contains("stay=1");
            Console.WriteLine($"KEEPS-LOGIN {(ok ? "ok" : "FAILED, sent: " + lastCookie)}");
            if (!ok) fails++;
        }
        catch (Exception ex) { Console.WriteLine("KEEPS-LOGIN FAILED " + ex.Message); fails++; }
        finally { server.Stop(); }
        return fails;
    }

    /// <summary>A viewer that sends touches (0.5): a tap presses a button, a finger drag scrolls the page.</summary>
    private static async Task<int> RunBrowserTouch(string prefer)
    {
        const string html = "<meta name=viewport content='width=device-width,initial-scale=1'><body style='margin:0;height:5000px'>"
            + "<button style='position:absolute;left:10px;top:10px;width:200px;height:60px' onclick=\"document.title='tapped'\">x</button>"
            + "</body>";
        var dir = Path.Combine(Path.GetTempPath(), "btb-browser-test");
        RemoteBrowser b;
        try { b = await RemoteBrowser.StartAsync(prefer, dir, "data:text/html," + Uri.EscapeDataString(html), 400, 700, touch: true); }
        catch (Exception ex) { Console.WriteLine("TOUCH START FAILED " + ex.Message); return 1; }
        int fails = 0;
        try
        {
            string title = "";
            bool Wait(Func<bool> f) { for (int i = 0; i < 60 && !f(); i++) { Thread.Sleep(100); try { title = b.Eval("document.title").Result; } catch { } } return f(); }
            var mon = b.Monitors()[0];
            Wait(() => b.Grab(0, 200, 350) != null);
            b.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = 1, ["touch"] = true }, mon, 200, 80, false);
            bool ok = Wait(() => title == "tapped");
            Console.WriteLine($"TOUCH-TAP {(ok ? "ok" : "FAILED, title=" + title)}");
            if (!ok) fails++;

            // Finger from the bottom up: the page moves down (as on a phone).
            b.Input(new JsonObject { ["t"] = "down", ["touch"] = true }, mon, 400, 1200, false);
            for (int y = 1150; y >= 400; y -= 50)
            {
                Thread.Sleep(20);
                b.Input(new JsonObject { ["t"] = "move", ["touch"] = true }, mon, 400, y, false);
            }
            b.Input(new JsonObject { ["t"] = "up", ["touch"] = true }, mon, 400, 400, false);
            string sy = "0";
            for (int i = 0; i < 30 && sy == "0"; i++) { Thread.Sleep(100); sy = b.Eval("String(Math.round(window.scrollY))").Result; }
            ok = sy != "0";
            Console.WriteLine($"TOUCH-SCROLL {(ok ? "ok" : "FAILED")} scrollY={sy}");
            if (!ok) fails++;
        }
        finally { b.Dispose(); }
        return fails;
    }
}
