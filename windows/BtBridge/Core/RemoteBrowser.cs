using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>What the user chose for whole sites, and where the choice is kept. A site is as in <see cref="RemoteBrowser.SiteOf"/>.</summary>
public sealed record SiteChoices(Func<string, bool> IsMobile, Action<string, bool> SetMobile);

/// <summary>
/// One phone's view of the separate browser, which only it sees and controls (PROTOCOL.md section 7, "browser"), or of the computer's
/// everyday browser (<see cref="EverydayBrowser"/>), with the same engine.
/// The browser itself is shared (<see cref="BrowserHost"/>); the tabs here belong to this viewer alone. It is driven
/// through its built-in remote control interface: it sends the page as pictures and takes taps and typing directly.
/// The user's screen, mouse and own browser are not touched. Browsing uses this computer's internet connection.
/// </summary>
public sealed class RemoteBrowser : IScreenGrabber, IInputSink, IDisposable
{
    private readonly TabHost _host;
    private volatile BrowserConn _active = null!;
    private readonly List<BrowserConn> _tabs = new();
    private readonly HashSet<string> _attaching = new();
    private string _lastTabs = "";
    private readonly string _home;
    private readonly bool _withTabs;
    /// <summary>The page's size. It changes when the viewer's screen turns, or its keyboard opens ("size").</summary>
    private volatile int _vw, _vh;
    private long _sizedAt = -100_000;
    /// <summary>The viewer shows a browser's own screen around the page (PROTOCOL.md section 7, "web").</summary>
    private readonly bool _ui;
    private readonly SiteChoices? _sites;
    /// <summary>The viewer can draw the page itself from what it is made of (PROTOCOL.md section 7, "live").</summary>
    private volatile bool _live;
    /// <summary>The tabs are ready for such a viewer. When they stay after this viewer, the next one may be like that even if this one isn't.</summary>
    private readonly bool _liveReady;
    private string _lastPage = "";
    private byte[]? _frame;
    /// <summary>The page's size in the picture that is shown now.</summary>
    private int _frameW, _frameH;
    private readonly object _frameGate = new();
    private readonly bool _touch;
    /// <summary>The viewer can answer when a page asks for a file or a date.</summary>
    private readonly bool _ask;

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

    /// <summary>News for the browser's screen around the page: {"page":…}, {"edit":…}, {"select":…}, {"pull":…}, {"file":…}, {"date":…}, {"find":…}, {"download":…}, {"stopped":true} or {"untaken":…}.</summary>
    public event Action<JsonObject>? PageNews;

    /// <summary>The browser ended by itself: there is nothing left to view.</summary>
    public event Action? Ended;

    /// <summary>The phone that views it (its fingerprint): what its tabs download is its own (PROTOCOL.md section 7, "dl").</summary>
    public string Phone = "";

    public bool Alive => _host.Alive;

    /// <summary>"edge" or "chrome".</summary>
    public string Kind => _host.Kind;

    public string Url { get; private set; } = "";

    private RemoteBrowser(TabHost host, string home, bool withTabs, int vw, int vh, bool touch, bool ui, SiteChoices? sites, bool live, bool ask, bool keep)
    {
        _ask = ask && ui;
        _host = host;
        _home = home;
        _withTabs = withTabs;
        _vw = _frameW = vw;
        _vh = _frameH = vh;
        _touch = touch;
        _ui = ui;
        _sites = sites;
        _live = live && ui && touch;
        _liveReady = _live || keep && ui && touch;
    }

    /// <summary>
    /// Opens the browser (or joins it, if it is already open) with a page of <paramref name="vw"/>×<paramref name="vh"/>
    /// (in page pixels, like a phone).
    /// <paramref name="touch"/>: the viewer sends touches (a finger drag scrolls the page, as on a phone) instead of mouse events.
    /// <paramref name="withTabs"/>: the viewer can show several tabs; otherwise a link to a new tab opens in the same one.
    /// <paramref name="ui"/>: the viewer has a browser's own screen around the page, and gets <see cref="PageNews"/> for it.
    /// <paramref name="live"/>: it draws a live copy of the page instead of pictures. Only together with touch and ui.
    /// <paramref name="ask"/>: it can answer when a page asks for a file or a date. Only together with ui.
    /// <paramref name="keep"/>: the tabs may stay after it left (<see cref="KeptBrowsers"/>).
    /// </summary>
    public static async Task<RemoteBrowser> StartAsync(string prefer, string downloadDir, string startUrl, int vw, int vh, bool touch = false,
        bool withTabs = false, bool ui = false, SiteChoices? sites = null, bool live = false, bool ask = false, bool keep = false) =>
        await StartIn(await BrowserHost.UseAsync(prefer, downloadDir), startUrl, vw, vh, touch, withTabs, ui, sites, live, ask: ask, keep: keep).ConfigureAwait(false);

    /// <summary>The same in this browser. <paramref name="first"/>: the first page, if not the usual one. <paramref name="tab"/>: a tab that is open there already.</summary>
    internal static async Task<RemoteBrowser> StartIn(TabHost host, string startUrl, int vw, int vh, bool touch, bool withTabs, bool ui,
        SiteChoices? sites, bool live, string? first = null, string? tab = null, bool ask = false, bool keep = false)
    {
        var b = new RemoteBrowser(host, startUrl, withTabs, vw, vh, touch, ui, sites, live, ask, keep);
        try
        {
            b._host.Listen(b.OnBrowserEvent);
            b._host.Ended += b.OnHostEnded;
            if (ui) b._host.DownloadChanged += b.OnDownload;
            if (tab != null) await b.Borrow(tab);
            else await b.NewTab(first);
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
            await Equip(c).ConfigureAwait(false);
            // The viewer left meanwhile: nobody would ever close this tab.
            lock (_tabs)
                if (_disposed) throw new OperationCanceledException("הצפייה נסגרה");
                else _tabs.Add(c);
            return c;
        }
        catch
        {
            _host.CloseTarget(c.Id);
            Forget(c);
            throw;
        }
    }

    /// <summary>All that the browser is told about a tab for this viewer. It forgets this when the connection to the tab ends.</summary>
    private async Task Equip(BrowserConn c)
    {
        await c.Call("Emulation.setDeviceMetricsOverride", Size(c)).ConfigureAwait(false);
        // Pages see a touch screen, as on a phone (some sites only answer touches).
        if (_touch) await c.Call("Emulation.setTouchEmulationEnabled", new JsonObject { ["enabled"] = true, ["maxTouchPoints"] = 1 }).ConfigureAwait(false);
        if (!_ui) return;
        c.Page.Watch = new PageWatch(c, o =>
        {
            // Over a copy the viewer's finger moves the copy, and it knows by itself when that is at its top.
            if (c == _active && !(Copies(c) && o["pull"] != null)) PageNews?.Invoke(o);
        }, shared: _host.IsBorrowed(c.Id), ask: _ask);
        if (_liveReady)
        {
            c.Page.Live = new LivePage(c, Shrink);
            c.Page.Live.CantChanged += () => { if (_live && c == _active) Show(c); };
            c.Page.Live.UncopiedChanged += () => { if (c == _active) PushLive(); };
            await c.Page.Live.StartAsync().ConfigureAwait(false);
        }
        await c.Page.Watch.StartAsync().ConfigureAwait(false);
        c.Fire("Security.enable");
    }

    /// <summary>Shows a tab that the user has open. It goes on from where it is: nothing is loaded again.</summary>
    private async Task Borrow(string id)
    {
        var c = await TakeTab(id).ConfigureAwait(false);
        await ReadPage(c).ConfigureAwait(false);
        Select(c);
        await ReadHistory(c).ConfigureAwait(false);
    }

    /// <summary>One more tab that the user has open, itself, beside those that are shown already ("tab-take").</summary>
    private async Task BorrowToo(string id)
    {
        bool had;
        lock (_tabs)
        {
            had = _tabs.Any(x => x.Id == id);
            if (!had && (_tabs.Count >= MaxTabs || !_attaching.Add(id))) return;
        }
        if (had)
        {
            SelectTab(id);
            return;
        }
        try
        {
            if (_host.Lend(id)) await Borrow(id).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            Log.Write("browser tab: " + ex.Message);
            PageNews?.Invoke(new JsonObject { ["untaken"] = ex is RemoteException ? ex.Message : "הכרטיסייה לא נפתחה" });
        }
        finally { lock (_tabs) _attaching.Remove(id); }
    }

    /// <summary>The page that was in the tab before it was connected to.</summary>
    private static async Task ReadPage(BrowserConn c)
    {
        var r = await c.Call("Page.getFrameTree").ConfigureAwait(false);
        if (r["frameTree"]?["frame"] is JsonObject frame)
        {
            c.Url = frame["url"]?.GetValue<string>() ?? "";
            // As if it had just opened: whether it can be copied is known from that.
            c.Page.Live?.OnEvent(null, "Page.frameNavigated", new JsonObject { ["frame"] = frame.DeepClone() });
        }
        c.Title = await c.Eval("document.title").ConfigureAwait(false);
    }

    /// <summary>The tab went to a page that can't be shown, and the connection to it ended. It stays in the list, and the viewer is told.</summary>
    private void WentAway(BrowserConn c)
    {
        c.Page.Trips++;
        c.Page.Away = true;
        c.Page.Loading = c.Page.Fwd = false;
        c.Page.Secure = "";
        c.Page.Back = true; // to the page that was shown until now
        c.Page.Live?.Stop();
        if (c == _active) PushPage();
    }

    private readonly SemaphoreSlim _returning = new(1);

    /// <summary>The tab is connected again, at another page. As if it had just been taken: nothing is left of what it was told before.</summary>
    private async Task CameBack(BrowserConn c)
    {
        int trip = c.Page.Trips;
        await _returning.WaitAsync().ConfigureAwait(false);
        try
        {
            bool Here() { lock (_tabs) return !_disposed && _tabs.Contains(c) && c.Page.Trips == trip; }
            if (!Here()) return;
            c.Page.Live?.Dispose();
            c.Page.Watch?.DropFiles();
            c.OnFrameEvent = null;
            c.Page.Mobile = false;
            await Equip(c).ConfigureAwait(false);
            // The page may send on to another one at this moment. Then the news of that one tells the rest.
            try { await ReadPage(c).ConfigureAwait(false); }
            catch (Exception ex) when (ex is IOException or TimeoutException) { }
            if (!Here()) return;
            c.Page.Away = false;
            if (c == _active)
            {
                Show(c);
                Url = c.Url;
                PageChanged?.Invoke(c.Url, c.Title);
                PushPage();
            }
            PushTabs();
            // It was asked for as from a computer: the choice for its site was forgotten too.
            if (AskAsChosen(c, c.Url))
            {
                c.Page.SwitchedAt = Environment.TickCount64;
                c.Fire("Page.navigate", new JsonObject { ["url"] = c.Url });
            }
            await ReadHistory(c).ConfigureAwait(false);
        }
        catch (Exception ex) { Log.Write("browser tab: " + ex.Message); } // closed, or went away again, and that is told separately
        finally { _returning.Release(); }
    }

    /// <summary>The user's own tab goes back to how it was before the phone.</summary>
    private void GiveBack(BrowserConn c)
    {
        if (!_host.IsBorrowed(c.Id)) return;
        c.Page.Live?.Stop();
        c.Page.Watch?.Release();
    }

    private JsonObject Size(BrowserConn c) => new()
    {
        ["width"] = c.Page.W = _vw, ["height"] = c.Page.H = _vh, ["deviceScaleFactor"] = Scale, ["mobile"] = true,
    };

    private void Forget(BrowserConn c)
    {
        c.Page.Live?.Dispose();
        c.Page.Watch?.DropFiles();
        _host.Forget(c);
    }

    // ---------------------------------------------------------------- picture or live copy

    /// <summary>This tab is shown as a copy, and not as pictures.</summary>
    private bool Copies(BrowserConn c) => _live && c.Page.Live is { Cant: null } && !c.Page.AsPicture;

    /// <summary>The viewer asked for live copies.</summary>
    internal bool OffersLive => _live;

    /// <summary>The copy that the viewer sees now. Null: it sees pictures.</summary>
    internal LivePage? LiveNow => _active is { } c && Copies(c) ? c.Page.Live : null;

    /// <summary>What is shown changed: another tab, or a picture in place of a copy, or the other way around.</summary>
    internal event Action? ShownChanged;

    /// <summary>The viewer looks at something else for now. Its tabs go on, and nothing of them is sent.</summary>
    private volatile bool _resting;

    private string _lastLive = "";
    private readonly object _showGate = new();

    /// <summary>Starts what the tab is shown with, and stops the other way.</summary>
    private void Show(BrowserConn c)
    {
        lock (_showGate)
        {
            if (c != _active) return;
            if (c.Page.Away) return; // nothing comes from it. When it comes back, this is called again.
            if (_resting)
            {
                c.Fire("Page.stopScreencast");
                c.Page.Live?.Stop();
                return;
            }
            if (Copies(c))
            {
                c.Fire("Page.stopScreencast");
                c.Page.Live!.Start();
            }
            else
            {
                c.Page.Live?.Stop();
                // Not the last picture of whatever was shown before.
                if (_live) lock (_frameGate) _frame = null;
                // The pictures come in the size the page is drawn in, also after it changes.
                c.Fire("Page.startScreencast", new JsonObject { ["format"] = "jpeg", ["quality"] = 85 });
            }
        }
        if (!_live) return;
        ShownChanged?.Invoke();
        PushLive();
    }

    /// <summary>Tells the viewer whether it gets a copy or pictures now (only when that changed).</summary>
    public void PushLive(bool force = false)
    {
        if (!_live) return;
        var c = _active;
        var o = new JsonObject { ["on"] = Copies(c) };
        if (c.Page.Live?.Cant is { } why) o["why"] = why;
        if (Copies(c) && c.Page.Live!.Uncopied is var (video, canvas))
        {
            if (video > 0) o["video"] = video;
            if (canvas > 0) o["canvas"] = canvas;
        }
        var text = o.ToJsonString();
        lock (_showGate)
        {
            if (!force && text == _lastLive) return;
            _lastLive = text;
        }
        PageNews?.Invoke(new JsonObject { ["live"] = o });
    }

    // Pictures are made smaller in an empty tab of the browser: it knows every kind of picture that a page can have.
    private BrowserConn? _lab;
    private readonly SemaphoreSlim _labGate = new(1);

    private async Task<(byte[] Body, int W, int H)?> Shrink(byte[] picture, int width)
    {
        await _labGate.WaitAsync().ConfigureAwait(false);
        try
        {
            if (_disposed) return null;
            _lab ??= await _host.CreateTab(100, 100, (_, _, _) => { }).ConfigureAwait(false);
            var r = await _lab.Eval("(async()=>{const b=await createImageBitmap(new Blob([Uint8Array.from(atob('" + Convert.ToBase64String(picture) + "'),c=>c.charCodeAt(0))]));"
                + $"const w=Math.max(1,Math.min(b.width,{width})),h=Math.max(1,Math.round(b.height*w/b.width)),c=new OffscreenCanvas(w,h),x=c.getContext('2d');"
                + "x.imageSmoothingQuality='high';x.drawImage(b,0,0,w,h);const u=new Uint8Array(await(await c.convertToBlob({type:'image/webp',quality:.72})).arrayBuffer());"
                + "let s='';for(let i=0;i<u.length;i+=8192)s+=String.fromCharCode(...u.subarray(i,i+8192));return b.width+' '+b.height+' '+btoa(s)})()", wait: true).ConfigureAwait(false);
            var p = r.Split(' ');
            return p.Length == 3 ? (Convert.FromBase64String(p[2]), int.Parse(p[0]), int.Parse(p[1])) : null;
        }
        catch (Exception ex)
        {
            Log.Write("browser picture: " + ex.Message); // it goes as it is
            return null;
        }
        finally { _labGate.Release(); }
    }

    /// <summary>Shows this tab. Only the shown tab sends pictures; the others keep running without using the link.</summary>
    private void Select(BrowserConn c)
    {
        var old = _active;
        if (old != null && old != c)
        {
            old.Fire("Page.stopScreencast");
            old.Page.Live?.Stop();
        }
        _active = c;
        if (c.Page.W != _vw || c.Page.H != _vh) c.Fire("Emulation.setDeviceMetricsOverride", Size(c));
        _host.Front(c);
        Show(c);
        Url = c.Url;
        PageChanged?.Invoke(c.Url, c.Title);
        PushTabs();
        PushPage();
    }

    /// <summary>A new tab, shown at once, with an address or the browser's first page.</summary>
    private async Task NewTab(string? url)
    {
        lock (_tabs) if (_tabs.Count >= MaxTabs) return;
        var c = await TakeTab(null).ConfigureAwait(false);
        Select(c);
        Go(c, ToAddress(string.IsNullOrWhiteSpace(url) ? _home : url));
    }

    private async Task CloseTab(string id)
    {
        bool last;
        lock (_tabs) last = _tabs.Count == 1 && _tabs[0].Id == id;
        // The viewer always has a tab to show: a fresh one comes first.
        if (last) await NewTab(null).ConfigureAwait(false);
        BrowserConn? c;
        lock (_tabs) c = _tabs.FirstOrDefault(x => x.Id == id);
        if (c != null) GiveBack(c);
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
            {
                var o = new JsonObject
                {
                    ["id"] = c.Id,
                    ["title"] = c.Title.Length > 60 ? c.Title[..60] : c.Title,
                    ["url"] = c.Url.Length > 120 ? c.Url[..120] : c.Url,
                    ["active"] = c == _active,
                };
                if (c.Page.Opener != null) o["child"] = true;
                arr.Add(o);
            }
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
                    if (!IsErrorPage(url)) known.Url = url;
                    known.Title = title;
                    if (known == _active)
                    {
                        Url = known.Url;
                        PageChanged?.Invoke(known.Url, title);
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
                        static bool None(string u) => u.Length == 0 || u == "about:blank";
                        // Often a tab is there before its address is, and that came while we were connecting to it.
                        if (None(c.Url)) c.Url = url;
                        if (None(c.Url)) try { c.Url = await c.Eval("location.href").ConfigureAwait(false); } catch (IOException) { }
                        c.Page.Opener = opener;
                        AskAsChosen(c, c.Url);
                        Select(c);
                        // It started loading before it got the phone's size and identity.
                        if (!None(c.Url)) c.Fire("Page.reload");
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
                    if (gone == _active && _tabs.Count > 0 && !_disposed)
                        next = _tabs.FirstOrDefault(x => x.Id == gone.Page.Opener) ?? _tabs[Math.Min(at, _tabs.Count - 1)];
                }
                Forget(gone);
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
            // These come only from the everyday browser (EverydayHost).
            case "Tab.away" or "Tab.home":
            {
                var id = p["targetId"]?.GetValue<string>() ?? "";
                BrowserConn? c;
                lock (_tabs) c = _disposed ? null : _tabs.FirstOrDefault(x => x.Id == id);
                if (c == null) return;
                if (method == "Tab.away") WentAway(c);
                else _ = CameBack(c);
                break;
            }
            case "Tab.stopped":
                PageNews?.Invoke(new JsonObject { ["stopped"] = true });
                break;
        }
    }

    /// <summary>The browser shows a page of its own in place of one that didn't open. The address stays the one that was asked for.</summary>
    private static bool IsErrorPage(string url) => url.StartsWith("chrome-error:", StringComparison.Ordinal);

    private void OnTabEvent(BrowserConn c, string method, JsonObject p)
    {
        if (_ui) OnUiEvent(c, method, p);
        switch (method)
        {
            case "Page.screencastFrame":
                c.Fire("Page.screencastFrameAck", new JsonObject { ["sessionId"] = p["sessionId"]!.GetValue<int>() });
                if (c != _active) return;
                int vw = _vw, vh = _vh;
                // Right after the size changed, one more picture of the old size may come. Another one follows it.
                if (Environment.TickCount64 - _sizedAt < 1000
                    && (Math.Abs((p["metadata"]?["deviceWidth"]?.GetValue<double>() ?? vw) - vw) > 1
                        || Math.Abs((p["metadata"]?["deviceHeight"]?.GetValue<double>() ?? vh) - vh) > 1)) return;
                lock (_frameGate)
                {
                    _frame = Convert.FromBase64String(p["data"]!.GetValue<string>());
                    _frameW = vw;
                    _frameH = vh;
                }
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
                        var url = await c.Eval("location.href").ConfigureAwait(false);
                        if (!IsErrorPage(url)) c.Url = url;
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

    // ---------------------------------------------------------------- the browser's screen around the page ("web")

    private void OnUiEvent(BrowserConn c, string method, JsonObject p)
    {
        c.Page.Live?.OnEvent(null, method, p);
        c.Page.Watch?.OnEvent(null, method, p);
        bool main = p["frameId"]?.GetValue<string>() == c.Frame;
        switch (method)
        {
            case "Page.frameStartedLoading" when main:
                c.Page.Loading = true;
                break;
            case "Page.frameStoppedLoading" when main:
            case "Page.downloadWillBegin": // no page came: the address gave a file, and nothing else says that the loading ended
                c.Page.Loading = false;
                _ = ReadHistory(c);
                break;
            case "Security.visibleSecurityStateChanged":
                c.Page.Secure = p["visibleSecurityState"]?["securityState"]?.GetValue<string>() ?? "";
                break;
            case "Page.navigatedWithinDocument" when main:
                _ = ReadHistory(c);
                return;
            case "Page.frameNavigated" when p["frame"] is JsonObject f && f["parentId"] == null:
            {
                var url = f["unreachableUrl"]?.GetValue<string>() ?? f["url"]?.GetValue<string>() ?? "";
                c.Url = url;
                if (c == _active) PageChanged?.Invoke(url, c.Title);
                _ = ReadHistory(c);
                // A link led to a site that is asked for differently: once more, the way it was chosen. Not again right
                // after that: two sites that send the browser to each other would go on forever.
                if (Environment.TickCount64 - c.Page.SwitchedAt > 5000 && AskAsChosen(c, url))
                {
                    c.Page.SwitchedAt = Environment.TickCount64;
                    c.Fire("Page.navigate", new JsonObject { ["url"] = url });
                }
                break;
            }
            default:
                return;
        }
        if (c == _active) PushPage();
    }

    /// <summary>Tells the viewer the address again. A tab that was open before it came has no news of its own to tell.</summary>
    public void PushAddress()
    {
        if (Url.Length > 0) PageChanged?.Invoke(Url, _active.Title);
    }

    /// <summary>Tells the viewer about the page it sees (only when something changed).</summary>
    public void PushPage(bool force = false)
    {
        if (!_ui) return;
        var p = _active.Page;
        var o = new JsonObject { ["back"] = p.Back, ["fwd"] = p.Fwd, ["load"] = p.Loading, ["sec"] = p.Secure, ["mobile"] = p.Mobile };
        if (p.Away) o["away"] = true;
        var text = o.ToJsonString();
        lock (_tabs)
        {
            if (!force && text == _lastPage) return;
            _lastPage = text;
        }
        PageNews?.Invoke(new JsonObject { ["page"] = o });
    }

    private static async Task<(int At, List<JsonObject> All)> History(BrowserConn c)
    {
        var h = await c.Call("Page.getNavigationHistory").ConfigureAwait(false);
        return (h["currentIndex"]?.GetValue<int>() ?? 0, (h["entries"] as JsonArray)?.OfType<JsonObject>().ToList() ?? new());
    }

    /// <summary>The page at this place in the tab's history. The empty one that every new tab starts with doesn't count.</summary>
    private static JsonObject? PageAt(List<JsonObject> all, int i) =>
        i >= 0 && i < all.Count && all[i]["url"]?.GetValue<string>() != "about:blank" ? all[i] : null;

    private async Task ReadHistory(BrowserConn c)
    {
        try
        {
            var (at, all) = await History(c).ConfigureAwait(false);
            c.Page.Back = PageAt(all, at - 1) != null;
            c.Page.Fwd = PageAt(all, at + 1) != null;
            if (c == _active) PushPage();
        }
        catch { } // the tab was closed meanwhile
    }

    private async Task Step(BrowserConn c, int by)
    {
        if (c.Page.Away)
        {
            if (by < 0) _host.Steer(c.Id, null);
            return;
        }
        var (at, all) = await History(c).ConfigureAwait(false);
        if (PageAt(all, at + by) is not { } to) return;
        AskAsChosen(c, to["url"]?.GetValue<string>() ?? "");
        c.Fire("Page.navigateToHistoryEntry", new JsonObject { ["entryId"] = to["id"]!.GetValue<int>() });
    }

    /// <summary>
    /// The site of an address, for the choices made for a whole site: "example.com" for www.example.com and also for
    /// m.example.com, where the site itself sends phones. Empty when there is none.
    /// </summary>
    public static string SiteOf(string url)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var u) || u.Scheme is not ("http" or "https")) return "";
        var parts = u.Host.ToLowerInvariant().Split('.').ToList();
        for (int i = parts.Count - 3; i >= 0; i--)
            if (parts[i] is "www" or "m" or "mobile" && !(parts.Count == 3 && parts[1].Length <= 3 && parts[2].Length == 2)) // m.co.il is a site
                parts.RemoveAt(i);
        return string.Join('.', parts);
    }

    /// <summary>Before going to an address: as a phone, if that was chosen for its site. Returns true when this changed.</summary>
    private bool AskAsChosen(BrowserConn c, string url)
    {
        var site = _ui ? SiteOf(url) : "";
        if (site.Length == 0) return false;
        bool phone = _sites?.IsMobile(site) == true;
        if (phone == c.Page.Mobile) return false;
        c.Page.Mobile = phone;
        _host.Identify(c, phone);
        return true;
    }

    private void Go(BrowserConn c, string url)
    {
        if (c.Page.Away)
        {
            _host.Steer(c.Id, url);
            return;
        }
        AskAsChosen(c, url);
        c.Fire("Page.navigate", new JsonObject { ["url"] = url });
    }

    private void OnDownload(BrowserHost.Download d)
    {
        // Of another viewer's tab. One that began in a frame, or in a tab that closed itself, may be anyone's.
        lock (_tabs) if (_disposed || (_tabs.All(t => t.Frame != d.Frame) && _host.HasTab(d.Frame))) return;
        if (d.State == "run" && d.Owner.Length == 0) d.Owner = Phone;
        PageNews?.Invoke(new JsonObject { ["download"] = BrowserPages.ToJson(d) });
    }

    /// <summary>What is different when the viewer draws the page itself. False: it is as always.</summary>
    private bool LiveInput(string? t, JsonObject ev)
    {
        if (!_live) return false;
        var c = _active;
        switch (t)
        {
            case "live":
                bool picture = ev["on"]?.GetValue<bool>() != true;
                if (c.Page.AsPicture == picture) return true;
                c.Page.AsPicture = picture;
                Show(c);
                return true;
            case "node-tap" or "node-scroll":
                LiveNow?.Input(ev);
                return true;
            // Places in a picture mean nothing in a copy. One may still be on its way when the copy came.
            case "click" or "down" or "move" or "up" or "wheel":
                return Copies(c);
            default:
                return false;
        }
    }

    /// <summary>What only the browser's screen sends. False: it is something else.</summary>
    private bool UiInput(string? t, JsonObject ev)
    {
        if (!_ui || t is not ("size" or "rest" or "stop" or "back" or "forward" or "find" or "pick" or "mobile" or "file-pick" or "date")) return false;
        var c = _active;
        if (t == "size")
        {
            int vw = Math.Clamp(ev["vw"]?.GetValue<int>() ?? _vw, MinW, MaxW), vh = Math.Clamp(ev["vh"]?.GetValue<int>() ?? _vh, MinH, MaxH);
            if (vw == _vw && vh == _vh) return true;
            _vw = vw;
            _vh = vh;
            _sizedAt = Environment.TickCount64;
            c.Fire("Emulation.setDeviceMetricsOverride", Size(c));
            return true;
        }
        if (t == "rest")
        {
            bool rest = ev["on"]?.GetValue<bool>() == true;
            if (_resting == rest) return true;
            _resting = rest;
            Show(c);
            return true;
        }
        if (t == "stop")
        {
            c.Fire("Page.stopLoading");
            return true;
        }
        // In the background: this runs on the link's reader, and these wait for the browser.
        _ = Task.Run(async () =>
        {
            try
            {
                switch (t)
                {
                    case "back": await Step(c, -1).ConfigureAwait(false); break;
                    case "forward": await Step(c, 1).ConfigureAwait(false); break;
                    case "find":
                    {
                        var q = ev["s"]?.GetValue<string>() ?? "";
                        if (q.Length > 200) q = q[..200];
                        if (await c.Page.Watch!.Find(q, Math.Clamp(ev["step"]?.GetValue<int>() ?? 0, -1, 1)).ConfigureAwait(false) is not { } r || c != _active) return;
                        // The marks aren't a part of the page: they go to the copy by themselves.
                        LiveNow?.Look();
                        r["q"] = q;
                        PageNews?.Invoke(new JsonObject { ["find"] = r });
                        break;
                    }
                    case "pick": await c.Page.Watch!.Pick(ev["i"]?.GetValue<int>() ?? -1).ConfigureAwait(false); break;
                    case "date": await c.Page.Watch!.SetDate(ev["v"]?.GetValue<string>() ?? "").ConfigureAwait(false); break;
                    case "file-pick":
                    {
                        var files = (ev["files"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0).ToList() ?? new();
                        BrowserConn[] all;
                        lock (_tabs) all = _tabs.ToArray();
                        foreach (var x in all) if (x.Page.Watch is { } w) await w.GiveFiles(ev["ask"]?.GetValue<int>() ?? 0, files).ConfigureAwait(false);
                        break;
                    }
                    case "mobile":
                    {
                        var url = c.Url;
                        var site = SiteOf(url);
                        if (site.Length == 0) return;
                        _sites?.SetMobile(site, ev["on"]?.GetValue<bool>() == true);
                        if (!AskAsChosen(c, url)) return;
                        c.Page.SwitchedAt = Environment.TickCount64;
                        c.Fire("Page.navigate", new JsonObject { ["url"] = url });
                        if (c == _active) PushPage();
                        break;
                    }
                }
            }
            catch (Exception ex) { Log.Write($"browser {t}: {ex.Message}"); }
        });
        return true;
    }

    /// <summary>The page sizes a viewer may ask for. Low ones happen when its keyboard is open.</summary>
    public const int MinW = 320, MaxW = 1600, MinH = 150, MaxH = 2400;

    // ---------------------------------------------------------------- picture (IScreenGrabber)

    // In picture pixels (twice the page size). Taps come back in the same pixels and are turned into page pixels in Input.
    public IReadOnlyList<MonitorInfo> Monitors()
    {
        lock (_frameGate) return new[] { new MonitorInfo(0, "דפדפן", 0, 0, _frameW * Scale, _frameH * Scale, true) };
    }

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
        if (ev["t"]?.GetValue<string>() is "tab-new" or "tab-select" or "tab-close" or "tab-take")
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
                    else if (what == "tab-take") await BorrowToo(tab);
                    else await CloseTab(tab);
                }
                catch (Exception ex) { Log.Write("browser tab: " + ex.Message); }
            });
            return;
        }
        if (LiveInput(ev["t"]?.GetValue<string>(), ev) || UiInput(ev["t"]?.GetValue<string>(), ev)) return;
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
        Go(_active, ToAddress(text));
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

    // ---------------------------------------------------------------- between viewers

    /// <summary>Takes this browser to wait for the next viewer (<see cref="KeptBrowsers"/>). False: its tabs close. Null: they always do.</summary>
    internal Func<bool>? Keep;

    private bool _parked;

    /// <summary>How many tabs there are.</summary>
    internal int Count { get { lock (_tabs) return _tabs.Count; } }

    /// <summary>The viewer left. The tabs stay for the next one, or close.</summary>
    internal void ViewerLeft()
    {
        if (Keep is { } keep && Alive)
        {
            Park();
            if (keep()) return;
        }
        Dispose();
    }

    /// <summary>Nobody looks: the pages go on, and nothing of them is sent or heard.</summary>
    private void Park()
    {
        BrowserConn[] mine;
        lock (_tabs)
        {
            if (_disposed || _parked) return;
            _parked = true;
            mine = _tabs.ToArray();
        }
        PageChanged = null;
        TabsChanged = null;
        PageNews = null;
        Ended = null;
        _resting = true;
        Show(_active);
        lock (_frameGate) _frame = null;
        foreach (var c in mine) c.Page.Watch?.Quiet();
        _host.Idle(true);
    }

    /// <summary>A viewer came back to the tabs. Afterwards it is told everything, as when they had just opened.</summary>
    internal void Rejoin(int vw, int vh, bool live)
    {
        lock (_tabs)
        {
            _parked = false;
            _lastTabs = _lastPage = "";
            // Chosen for the page that was there then. The viewer chooses again when it has to.
            foreach (var x in _tabs) x.Page.AsPicture = false;
        }
        _host.Idle(false);
        Ended = null;
        _live = live && _liveReady;
        lock (_showGate) _lastLive = "";
        lock (_frameGate)
        {
            _frame = null;
            _frameW = vw;
            _frameH = vh;
        }
        _vw = vw;
        _vh = vh;
        _sizedAt = Environment.TickCount64;
        _resting = false;
        var c = _active;
        if (c.Page.W != vw || c.Page.H != vh) c.Fire("Emulation.setDeviceMetricsOverride", Size(c));
        _host.Front(c);
        Show(c);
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
            if (_parked) _host.Idle(false);
        }
        foreach (var c in mine)
        {
            GiveBack(c);
            c.Page.Live?.Dispose();
        }
        // Once the tabs are really closed: until then a page may still be reading them.
        var had = mine;
        _ = Task.Delay(8000).ContinueWith(_ => { foreach (var c in had) c.Page.Watch?.DropFiles(); });
        _host.Ended -= OnHostEnded;
        _host.DownloadChanged -= OnDownload;
        foreach (var c in mine) RememberClosed(c);
        if (_host.Leave())
        {
            _host.Unlisten(OnBrowserEvent);
            return;
        }
        foreach (var c in mine) _host.CloseTarget(c.Id);
        if (_lab is { } lab)
        {
            _host.CloseTarget(lab.Id);
            _host.Forget(lab);
        }
        // Listening goes on until they are gone: a page that asks "leave?" is answered, and a window it opens is closed.
        _ = Task.Run(async () =>
        {
            bool Left() { lock (_tabs) return _tabs.Count > 0 || _attaching.Count > 0; }
            for (int i = 0; i < 50 && Left(); i++) await Task.Delay(100).ConfigureAwait(false);
            _host.Unlisten(OnBrowserEvent);
            lock (_tabs) mine = _tabs.ToArray();
            foreach (var c in mine) Forget(c);
        });
    }
}
