using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// One phone's view of the separate browser, which only it sees and controls (PROTOCOL.md section 7, "browser").
/// The browser itself is shared (<see cref="BrowserHost"/>); the tabs here belong to this viewer alone. It is driven
/// through its built-in remote control interface: it sends the page as pictures and takes taps and typing directly.
/// The user's screen, mouse and own browser are not touched. Browsing uses this computer's internet connection.
/// </summary>
public sealed class RemoteBrowser : IScreenGrabber, IInputSink, IDisposable
{
    private readonly BrowserHost _host;
    private volatile BrowserConn _active = null!;
    private readonly List<BrowserConn> _tabs = new();
    private readonly HashSet<string> _attaching = new();
    private string _lastTabs = "";
    private readonly string _home;
    private readonly bool _withTabs;
    private readonly int _vw, _vh;
    private byte[]? _frame;
    private readonly object _frameGate = new();
    private readonly bool _touch;

    /// <summary>
    /// The page is drawn at twice its size in page pixels (like a phone's sharp screen), and the picture is sent at
    /// that size: before, it was shrunk to the page size and the phone blew it up again, which made it blurry.
    /// </summary>
    private const int Scale = 2;

    /// <summary>How much the page is shrunk or enlarged in the current picture (1 on a page made for phones).</summary>
    private volatile float _pageScaleF = 1f;
    private double _pageScale { get => _pageScaleF; set => _pageScaleF = (float)value; }

    /// <summary>The page address and title changed (sent to the viewer, to show in its address bar).</summary>
    public event Action<string, string>? PageChanged;

    /// <summary>The list of tabs changed: [{id, title, url, active}] (sent to the viewer).</summary>
    public event Action<JsonArray>? TabsChanged;

    /// <summary>The browser ended by itself: there is nothing left to view.</summary>
    public event Action? Ended;

    public bool Alive => _host.Alive;

    /// <summary>"edge" or "chrome".</summary>
    public string Kind => _host.Kind;

    public string Url { get; private set; } = "";

    private RemoteBrowser(BrowserHost host, string home, bool withTabs, int vw, int vh, bool touch)
    {
        _host = host;
        _home = home;
        _withTabs = withTabs;
        _vw = vw;
        _vh = vh;
        _touch = touch;
    }

    /// <summary>
    /// Opens the browser (or joins it, if it is already open) with a page of <paramref name="vw"/>×<paramref name="vh"/>
    /// (in page pixels, like a phone).
    /// <paramref name="touch"/>: the viewer sends touches (a finger drag scrolls the page, as on a phone) instead of mouse events.
    /// <paramref name="withTabs"/>: the viewer can show several tabs; otherwise a link to a new tab opens in the same one.
    /// </summary>
    public static async Task<RemoteBrowser> StartAsync(string prefer, string downloadDir, string startUrl, int vw, int vh, bool touch = false, bool withTabs = false)
    {
        var b = new RemoteBrowser(await BrowserHost.UseAsync(prefer, downloadDir), startUrl, withTabs, vw, vh, touch);
        try
        {
            b._host.Listen(b.OnBrowserEvent);
            b._host.Ended += b.OnHostEnded;
            await b.NewTab(null);
            return b;
        }
        catch { b.Dispose(); throw; }
    }

    private void OnHostEnded() => Ended?.Invoke();

    private void Fire(string method, JsonObject? args = null) => _active.Fire(method, args);

    // ---------------------------------------------------------------- tabs

    /// <summary>More than this only uses up the computer's memory: every open tab keeps running.</summary>
    private const int MaxTabs = 12;

    /// <summary>Takes a tab for this viewer and gives it the phone's size. Without an <paramref name="id"/>: a new one.</summary>
    private async Task<BrowserConn> TakeTab(string? id)
    {
        var c = id == null ? await _host.CreateTab(_vw, _vh, OnTabEvent).ConfigureAwait(false)
            : await _host.Attach(id, OnTabEvent).ConfigureAwait(false);
        try
        {
            await c.Call("Emulation.setDeviceMetricsOverride", new JsonObject
            {
                ["width"] = _vw, ["height"] = _vh, ["deviceScaleFactor"] = Scale, ["mobile"] = true,
            }).ConfigureAwait(false);
            // Pages see a touch screen, as on a phone (some sites only answer touches).
            if (_touch) await c.Call("Emulation.setTouchEmulationEnabled", new JsonObject { ["enabled"] = true, ["maxTouchPoints"] = 1 }).ConfigureAwait(false);
            // The viewer left meanwhile: nobody would ever close this tab.
            lock (_tabs)
                if (_disposed) throw new OperationCanceledException("הצפייה נסגרה");
                else _tabs.Add(c);
            return c;
        }
        catch
        {
            _host.CloseTarget(c.Id);
            _host.Forget(c);
            throw;
        }
    }

    /// <summary>Shows this tab. Only the shown tab sends pictures; the others keep running without using the link.</summary>
    private void Select(BrowserConn c)
    {
        var old = _active;
        if (old != null && old != c) old.Fire("Page.stopScreencast");
        _active = c;
        c.Fire("Page.bringToFront");
        c.Fire("Page.startScreencast", new JsonObject
        {
            ["format"] = "jpeg", ["quality"] = 85, ["maxWidth"] = _vw * Scale, ["maxHeight"] = _vh * Scale,
        });
        Url = c.Url;
        PageChanged?.Invoke(c.Url, c.Title);
        PushTabs();
    }

    /// <summary>A new tab, shown at once, with an address or the browser's first page.</summary>
    private async Task NewTab(string? url)
    {
        lock (_tabs) if (_tabs.Count >= MaxTabs) return;
        var c = await TakeTab(null).ConfigureAwait(false);
        Select(c);
        c.Fire("Page.navigate", new JsonObject { ["url"] = ToAddress(string.IsNullOrWhiteSpace(url) ? _home : url) });
    }

    private async Task CloseTab(string id)
    {
        bool last;
        lock (_tabs) last = _tabs.Count == 1 && _tabs[0].Id == id;
        // The viewer always has a tab to show: a fresh one comes first.
        if (last) await NewTab(null).ConfigureAwait(false);
        _host.CloseTarget(id);
    }

    /// <summary>For "recent tabs". The first page isn't worth going back to.</summary>
    private void RememberClosed(BrowserConn c)
    {
        if (c.Url.TrimEnd('/') != ToAddress(_home).TrimEnd('/')) _host.RememberClosed(c.Url, c.Title);
    }

    private void SelectTab(string id)
    {
        BrowserConn? c;
        lock (_tabs) c = _tabs.FirstOrDefault(x => x.Id == id);
        if (c != null && c != _active) Select(c);
    }

    /// <summary>Tells the viewer the list of tabs (only when something in it changed).</summary>
    public void PushTabs(bool force = false)
    {
        var arr = new JsonArray();
        lock (_tabs)
            foreach (var c in _tabs)
                arr.Add(new JsonObject
                {
                    ["id"] = c.Id,
                    ["title"] = c.Title.Length > 60 ? c.Title[..60] : c.Title,
                    ["url"] = c.Url.Length > 120 ? c.Url[..120] : c.Url,
                    ["active"] = c == _active,
                });
        var text = arr.ToJsonString();
        lock (_tabs)
        {
            if (!force && text == _lastTabs) return;
            _lastTabs = text;
        }
        TabsChanged?.Invoke(arr);
    }

    /// <summary>News about all the tabs in the browser. Those of other viewers, and background ones, are passed over.</summary>
    private void OnBrowserEvent(string method, JsonObject p)
    {
        switch (method)
        {
            case "Target.targetCreated" or "Target.targetInfoChanged":
            {
                if (p["targetInfo"] is not JsonObject info || info["type"]?.GetValue<string>() != "page") return;
                var id = info["targetId"]?.GetValue<string>() ?? "";
                var url = info["url"]?.GetValue<string>() ?? "";
                var title = info["title"]?.GetValue<string>() ?? "";
                BrowserConn? known;
                lock (_tabs) known = _tabs.FirstOrDefault(x => x.Id == id);
                if (known != null)
                {
                    known.Url = url;
                    known.Title = title;
                    if (known == _active)
                    {
                        Url = url;
                        PageChanged?.Invoke(url, title);
                    }
                    PushTabs();
                    return;
                }
                // Opened by a page we control: a link to a new tab.
                var opener = info["openerId"]?.GetValue<string>();
                bool ours, leaving;
                lock (_tabs)
                {
                    ours = opener != null && _tabs.Any(x => x.Id == opener);
                    leaving = _disposed;
                }
                if (!ours || info["subtype"] != null) return;
                if (leaving)
                {
                    _host.CloseTarget(id);
                    return;
                }
                if (!_withTabs)
                {
                    // The viewer shows one page only: it opens here instead.
                    if (url.Length == 0 || url == "about:blank") return;
                    _host.CloseTarget(id);
                    Fire("Page.navigate", new JsonObject { ["url"] = url });
                    return;
                }
                lock (_tabs)
                {
                    if (!_attaching.Add(id)) return;
                    if (_tabs.Count >= MaxTabs)
                    {
                        // Too many tabs: this link opens in the tab being shown.
                        if (url.Length == 0 || url == "about:blank") { _attaching.Remove(id); return; }
                        _host.CloseTarget(id);
                        Fire("Page.navigate", new JsonObject { ["url"] = url });
                        return;
                    }
                }
                _ = Task.Run(async () =>
                {
                    try
                    {
                        var c = await TakeTab(id).ConfigureAwait(false);
                        c.Url = url;
                        Select(c);
                        // It started loading before it got the phone's size and identity.
                        if (url.Length > 0 && url != "about:blank") c.Fire("Page.reload");
                    }
                    catch (Exception ex) { Log.Write("browser tab: " + ex.Message); }
                    finally { lock (_tabs) _attaching.Remove(id); }
                });
                break;
            }
            case "Target.targetDestroyed":
            {
                var id = p["targetId"]?.GetValue<string>() ?? "";
                BrowserConn? gone, next = null;
                bool none;
                lock (_tabs)
                {
                    gone = _tabs.FirstOrDefault(x => x.Id == id);
                    if (gone == null) return;
                    int at = _tabs.IndexOf(gone);
                    _tabs.RemoveAt(at);
                    none = _tabs.Count == 0 && !_disposed && _host.Alive;
                    if (gone == _active && _tabs.Count > 0 && !_disposed) next = _tabs[Math.Min(at, _tabs.Count - 1)];
                }
                _host.Forget(gone);
                if (!_disposed) RememberClosed(gone); // when the viewer leaves, Dispose does it
                if (next != null) Select(next);
                else if (none)
                {
                    // The page closed its own tab, the only one: a fresh one, or the viewer would stay with a dead picture.
                    _ = Task.Run(async () =>
                    {
                        try { await NewTab(null).ConfigureAwait(false); }
                        catch (Exception ex) { Log.Write("browser tab: " + ex.Message); }
                    });
                }
                else PushTabs();
                break;
            }
        }
    }

    private void OnTabEvent(BrowserConn c, string method, JsonObject p)
    {
        switch (method)
        {
            case "Page.screencastFrame":
                c.Fire("Page.screencastFrameAck", new JsonObject { ["sessionId"] = p["sessionId"]!.GetValue<int>() });
                if (c != _active) return;
                lock (_frameGate) _frame = Convert.FromBase64String(p["data"]!.GetValue<string>());
                // How much the page is shrunk in this picture (a site without a phone layout: for example 0.3).
                if (p["metadata"]?["pageScaleFactor"] is JsonNode psf && psf.GetValue<double>() is > 0 and var k) _pageScale = k;
                break;
            case "Page.javascriptDialogOpening":
                // A page message ("are you sure?"): accepted, so the page doesn't stay stuck where nobody can answer it.
                c.Fire("Page.handleJavaScriptDialog", new JsonObject { ["accept"] = true });
                break;
            case "Page.loadEventFired" or "Page.navigatedWithinDocument":
                // The address bar on the phone: the page's current address and title.
                _ = Task.Run(async () =>
                {
                    try
                    {
                        c.Url = await c.Eval("location.href").ConfigureAwait(false);
                        c.Title = await c.Eval("document.title").ConfigureAwait(false);
                        if (c == _active)
                        {
                            Url = c.Url;
                            PageChanged?.Invoke(c.Url, c.Title);
                        }
                        PushTabs();
                    }
                    catch { }
                });
                break;
        }
    }

    /// <summary>Runs a short script in the page and returns its result as text.</summary>
    public Task<string> Eval(string expr) => _active.Eval(expr);

    // ---------------------------------------------------------------- picture (IScreenGrabber)

    // In picture pixels (twice the page size). Taps come back in the same pixels and are turned into page pixels in Input.
    public IReadOnlyList<MonitorInfo> Monitors() => new[] { new MonitorInfo(0, "דפדפן", 0, 0, _vw * Scale, _vh * Scale, true) };

    public int[]? Grab(int monitor, int w, int h)
    {
        byte[]? jpeg;
        lock (_frameGate) jpeg = _frame;
        if (jpeg == null) return null;
        using var ms = new MemoryStream(jpeg);
        using var src = new System.Drawing.Bitmap(ms);
        using var dst = new System.Drawing.Bitmap(w, h, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
        using (var g = System.Drawing.Graphics.FromImage(dst))
        {
            g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBilinear;
            g.DrawImage(src, 0, 0, w, h);
        }
        var data = dst.LockBits(new System.Drawing.Rectangle(0, 0, w, h), System.Drawing.Imaging.ImageLockMode.ReadOnly,
            System.Drawing.Imaging.PixelFormat.Format32bppRgb);
        try
        {
            var px = new int[w * h];
            for (int r = 0; r < h; r++) System.Runtime.InteropServices.Marshal.Copy(data.Scan0 + r * data.Stride, px, r * w, w);
            return px;
        }
        finally { dst.UnlockBits(data); }
    }

    // ---------------------------------------------------------------- taps and typing (IInputSink)

    public void Input(JsonObject ev, MonitorInfo mon, int x, int y, bool restoreCursor)
    {
        // Tabs (PROTOCOL.md section 7). In the background: this runs on the link's reader, and these wait for the browser.
        if (ev["t"]?.GetValue<string>() is "tab-new" or "tab-select" or "tab-close")
        {
            var what = ev["t"]!.GetValue<string>();
            var tab = ev["tab"]?.GetValue<string>() ?? "";
            var url = ev["url"]?.GetValue<string>();
            _ = Task.Run(async () =>
            {
                try
                {
                    if (what == "tab-new") await NewTab(url);
                    else if (what == "tab-select") SelectTab(tab);
                    else await CloseTab(tab);
                }
                catch (Exception ex) { Log.Write("browser tab: " + ex.Message); }
            });
            return;
        }
        // Picture pixels → page pixels. The browser takes page pixels of the page's own layout, so on a page shown shrunk
        // (page scale below 1) a tap must be divided by that too, or it lands up and to the left of the finger.
        double k = _pageScale;
        x = (int)Math.Round(x / (Scale * k));
        y = (int)Math.Round(y / (Scale * k));
        string button = (ev["b"]?.GetValue<int>() ?? 0) == 1 ? "right" : "left";
        var t = ev["t"]?.GetValue<string>();
        // A viewer that sends touches: a tap is a touch, and a finger drag scrolls the page as on a phone
        // (as mouse events it selected text or dragged links instead).
        if (_touch && ev["touch"]?.GetValue<bool>() == true && t is "click" or "down" or "move" or "up")
        {
            // A double tap whose first tap was already sent: one more tap.
            Touch(t, x, y, ev["after"]?.GetValue<bool>() == true ? 1 : Math.Clamp(ev["n"]?.GetValue<int>() ?? 1, 1, 2));
            return;
        }
        switch (t)
        {
            case "click":
            {
                int n = Math.Clamp(ev["n"]?.GetValue<int>() ?? 1, 1, 3);
                Mouse("mouseMoved", x, y, "none", 0);
                // The first click of this double click was already sent: only the second one, counted as the second.
                int from = ev["after"]?.GetValue<bool>() == true ? n : 1;
                for (int i = from; i <= n; i++)
                {
                    Mouse("mousePressed", x, y, button, i);
                    Mouse("mouseReleased", x, y, button, i);
                }
                break;
            }
            case "down": Mouse("mousePressed", x, y, button, 1); break;
            case "move": Mouse("mouseMoved", x, y, button, 0); break;
            case "up": Mouse("mouseReleased", x, y, button, 1); break;
            case "wheel":
                Fire("Input.dispatchMouseEvent", new JsonObject
                {
                    ["type"] = "mouseWheel", ["x"] = x, ["y"] = y, ["deltaX"] = 0,
                    ["deltaY"] = -(ev["dy"]?.GetValue<double>() ?? 0) * 120,
                });
                break;
            case "text":
                Fire("Input.insertText", new JsonObject { ["text"] = ev["s"]?.GetValue<string>() ?? "" });
                break;
            case "key":
                Key(ev["k"]?.GetValue<string>() ?? "", ev["mods"]?.AsArray().Select(m => m!.GetValue<string>()).ToList() ?? new());
                break;
            case "navigate":
                Navigate(ev["url"]?.GetValue<string>() ?? "");
                break;
            case "back": Fire("Runtime.evaluate", new JsonObject { ["expression"] = "history.back()" }); break;
            case "forward": Fire("Runtime.evaluate", new JsonObject { ["expression"] = "history.forward()" }); break;
            case "reload": Fire("Page.reload"); break;
        }
    }

    /// <summary>An address, or words to search for.</summary>
    public void Navigate(string text)
    {
        text = text.Trim();
        if (text.Length == 0) return;
        Fire("Page.navigate", new JsonObject { ["url"] = ToAddress(text) });
    }

    private static string ToAddress(string text)
    {
        text = text.Trim();
        bool hasScheme = System.Text.RegularExpressions.Regex.IsMatch(text, @"^(https?|ftp|file|data|about|blob):", System.Text.RegularExpressions.RegexOptions.IgnoreCase);
        return hasScheme ? text
            : !text.Contains(' ') && text.Contains('.') ? "https://" + text
            : "https://www.google.com/search?q=" + Uri.EscapeDataString(text);
    }

    private void Touch(string t, int x, int y, int taps)
    {
        JsonArray Point() => new() { new JsonObject { ["x"] = x, ["y"] = y } };
        switch (t)
        {
            case "click":
                for (int i = 0; i < taps; i++)
                {
                    Fire("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchStart", ["touchPoints"] = Point() });
                    Fire("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchEnd", ["touchPoints"] = new JsonArray() });
                }
                break;
            case "down": Fire("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchStart", ["touchPoints"] = Point() }); break;
            case "move": Fire("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchMove", ["touchPoints"] = Point() }); break;
            case "up": Fire("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchEnd", ["touchPoints"] = new JsonArray() }); break;
        }
    }

    private void Mouse(string type, int x, int y, string button, int clicks) =>
        Fire("Input.dispatchMouseEvent", new JsonObject
        {
            ["type"] = type, ["x"] = x, ["y"] = y, ["button"] = button, ["clickCount"] = clicks,
        });

    private void Key(string k, List<string> mods)
    {
        // Ctrl shortcuts become the browser's own editing commands.
        if (mods.Contains("ctrl"))
        {
            var cmd = k.ToLowerInvariant() switch
            {
                "a" => "selectAll", "c" => "copy", "v" => "paste", "x" => "cut", "z" => "undo", _ => null,
            };
            if (cmd != null)
            {
                Fire("Input.dispatchKeyEvent", new JsonObject
                {
                    ["type"] = "keyDown", ["modifiers"] = 2, ["key"] = k, ["commands"] = new JsonArray(cmd),
                });
                Fire("Input.dispatchKeyEvent", new JsonObject { ["type"] = "keyUp", ["modifiers"] = 2, ["key"] = k });
                return;
            }
        }
        (string key, int vk, string? text) = k.ToLowerInvariant() switch
        {
            "enter" => ("Enter", 13, "\r"),
            "back" => ("Backspace", 8, null),
            "tab" => ("Tab", 9, null),
            "esc" => ("Escape", 27, null),
            "del" => ("Delete", 46, null),
            "left" => ("ArrowLeft", 37, null),
            "right" => ("ArrowRight", 39, null),
            "up" => ("ArrowUp", 38, null),
            "down" => ("ArrowDown", 40, null),
            "home" => ("Home", 36, null),
            "end" => ("End", 35, null),
            "pgup" => ("PageUp", 33, null),
            "pgdn" => ("PageDown", 34, null),
            _ => ("", 0, null),
        };
        if (vk == 0) return;
        var down = new JsonObject { ["type"] = text != null ? "keyDown" : "rawKeyDown", ["key"] = key, ["code"] = key, ["windowsVirtualKeyCode"] = vk };
        if (text != null) down["text"] = text;
        Fire("Input.dispatchKeyEvent", down);
        Fire("Input.dispatchKeyEvent", new JsonObject { ["type"] = "keyUp", ["key"] = key, ["code"] = key, ["windowsVirtualKeyCode"] = vk });
    }

    private bool _disposed;

    /// <summary>The viewer left: its tabs close. The browser closes too, unless someone else still uses it.</summary>
    public void Dispose()
    {
        BrowserConn[] mine;
        lock (_tabs)
        {
            if (_disposed) return;
            _disposed = true;
            mine = _tabs.ToArray();
        }
        _host.Ended -= OnHostEnded;
        foreach (var c in mine) RememberClosed(c);
        if (_host.Leave())
        {
            _host.Unlisten(OnBrowserEvent);
            return;
        }
        foreach (var c in mine) _host.CloseTarget(c.Id);
        // Listening goes on until they are gone: a page that asks "leave?" is answered, and a window it opens is closed.
        _ = Task.Run(async () =>
        {
            bool Left() { lock (_tabs) return _tabs.Count > 0 || _attaching.Count > 0; }
            for (int i = 0; i < 50 && Left(); i++) await Task.Delay(100).ConfigureAwait(false);
            _host.Unlisten(OnBrowserEvent);
            lock (_tabs) mine = _tabs.ToArray();
            foreach (var c in mine) _host.Forget(c);
        });
    }
}
