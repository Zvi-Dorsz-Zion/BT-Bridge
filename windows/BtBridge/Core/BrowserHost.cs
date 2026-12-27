using System.Diagnostics;
using System.Net.Http;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>A browser that <see cref="RemoteBrowser"/> has tabs in: the separate one, or the computer's everyday one.</summary>
public abstract class TabHost
{
    /// <summary>"edge" or "chrome".</summary>
    public abstract string Kind { get; }
    public abstract bool Alive { get; }
    /// <summary>The browser ended, or can't be used any more, while it was in use.</summary>
    public abstract event Action? Ended;
    /// <summary>A download began or ended.</summary>
    internal abstract event Action<BrowserHost.Download>? DownloadChanged;

    /// <summary>Opens an empty tab and connects to it. The size is in page pixels.</summary>
    internal abstract Task<BrowserConn> CreateTab(int w, int h, Action<BrowserConn, string, JsonObject> onEvent);
    /// <summary>Connects to a tab that is already open.</summary>
    internal abstract Task<BrowserConn> Attach(string id, Action<BrowserConn, string, JsonObject> onEvent);
    /// <summary>What sites are told from the next page on: that the tab is a phone, or a computer as always.</summary>
    internal abstract void Identify(BrowserConn c, bool phone);
    /// <summary>Shows this tab in its window, so that it is drawn.</summary>
    internal virtual void Front(BrowserConn c) => c.Fire("Page.bringToFront");
    /// <summary>Someone here uses the tab that has this page.</summary>
    internal abstract bool HasTab(string frame);
    /// <summary>A tab of the user's own, that is only shown to the phone: it is given back, and not closed.</summary>
    internal virtual bool IsBorrowed(string id) => false;
    /// <summary>From now on this tab of the user's is one of those. False: there is no such thing in this browser.</summary>
    internal virtual bool Lend(string id) => false;
    internal abstract void CloseTarget(string id);
    /// <summary>From a page where the tab can't be reached the usual way (<see cref="PageState.Away"/>): to this address, or without one back.</summary>
    internal virtual void Steer(string id, string? url) { }
    /// <summary>The tab is gone: closes the connection to it.</summary>
    internal abstract void Forget(BrowserConn c);
    internal abstract void RememberClosed(string url, string title);
    /// <summary>News about every tab in the browser ("Target.…"), other users' tabs included: a listener answers only for its own.</summary>
    internal abstract void Listen(Action<string, JsonObject> on);
    internal abstract void Unlisten(Action<string, JsonObject> on);
    /// <summary>One user less. Returns true when the browser closes now, together with all of its tabs.</summary>
    public abstract bool Leave();
    /// <summary>One of its users only waits for now (<see cref="KeptBrowsers"/>), or is back.</summary>
    internal virtual void Idle(bool on) { }

    /// <summary>For <see cref="Identify"/>: what this browser says of itself, or what Chrome on a phone does.</summary>
    private protected static JsonObject Identity(string userAgent, bool phone)
    {
        var version = System.Text.RegularExpressions.Regex.Match(userAgent, @"Chrome/(\d+)").Groups[1].Value;
        var o = new JsonObject { ["userAgent"] = userAgent };
        if (phone && version.Length > 0)
        {
            // What Chrome on a phone says of itself, in the address of the browser and in its newer, separate form.
            JsonObject Brand(string name, string v) => new() { ["brand"] = name, ["version"] = v };
            o["userAgent"] = $"Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{version}.0.0.0 Mobile Safari/537.36";
            o["platform"] = "Linux armv81";
            o["userAgentMetadata"] = new JsonObject
            {
                ["brands"] = new JsonArray(Brand("Chromium", version), Brand("Google Chrome", version), Brand("Not_A Brand", "99")),
                ["platform"] = "Android", ["platformVersion"] = "15.0.0", ["architecture"] = "", ["model"] = "", ["mobile"] = true,
            };
        }
        return o;
    }
}

/// <summary>
/// The separate browser itself: one running Edge (or Chrome) per profile, without a window, shared by everyone who needs
/// it: the phones that view it (<see cref="RemoteBrowser"/>) and tabs that work in the background
/// (<see cref="BackgroundTab"/>). It opens for the first one and closes after the last one has left, so all of them see
/// the same logins. Each one has tabs of its own and never touches the others'.
/// </summary>
public sealed class BrowserHost : TabHost
{
    /// <summary>Edge's profile; Chrome's is next to it. Settable for the tests, which must never run on the user's profile (the logins live there).</summary>
    public static string ProfileDir { get; set; } =
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BtBridge", "דפדפן");

    /// <summary>Edge and Chrome must not open each other's profile: each has its own way to store logins.</summary>
    public static string ProfileFor(string exe) => KindOf(exe) == "chrome" ? ProfileDir + " כרום" : ProfileDir;

    /// <summary>"edge" or "chrome", as in the settings.</summary>
    public static string KindOf(string exe) =>
        Path.GetFileName(exe).Equals("chrome.exe", StringComparison.OrdinalIgnoreCase) ? "chrome" : "edge";

    /// <summary>The running browsers, by profile.</summary>
    private static readonly Dictionary<string, BrowserHost> Hosts = new(StringComparer.OrdinalIgnoreCase);
    /// <summary>One start at a time: two phones that open it together must get the same browser.</summary>
    private static readonly SemaphoreSlim StartGate = new(1);
    private static readonly List<Task> Closing = new();

    private readonly string _profile;
    /// <summary>"edge" or "chrome".</summary>
    public override string Kind { get; }
    private readonly Process _proc;
    /// <summary>The browser's real process: Edge hands over to another process right after it starts, and ours ends.</summary>
    private Process? _main;
    private readonly int _port;
    private readonly CancellationTokenSource _cts = new();
    private BrowserConn _browser = null!;
    private string _userAgent = "";
    private volatile string _downloadDir = "";
    private volatile bool _alive;

    private readonly object _gate = new();
    private int _users = 1; // the one it was started for
    private int _idle; // of them
    private Task? _closing;
    private readonly List<BrowserConn> _conns = new();
    private readonly List<Action<string, JsonObject>> _listeners = new();

    /// <summary>The browser ended while it was in use: it crashed, was closed from outside, or moves to a window.</summary>
    public override event Action? Ended;

    public override bool Alive => _alive;

    private BrowserHost(string profile, string exe, Process proc, int port)
    {
        _profile = profile;
        Kind = KindOf(exe);
        _proc = proc;
        _port = port;
    }

    /// <summary>Finds Edge or Chrome. <paramref name="prefer"/> is "edge" or "chrome".</summary>
    public static string? FindBrowser(string prefer)
    {
        string pf = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
        string pf86 = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86);
        string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var edge = new[] { Path.Combine(pf86, @"Microsoft\Edge\Application\msedge.exe"), Path.Combine(pf, @"Microsoft\Edge\Application\msedge.exe") };
        var chrome = new[] { Path.Combine(pf, @"Google\Chrome\Application\chrome.exe"), Path.Combine(pf86, @"Google\Chrome\Application\chrome.exe"),
            Path.Combine(local, @"Google\Chrome\Application\chrome.exe") };
        var order = prefer == "chrome" ? chrome.Concat(edge) : edge.Concat(chrome);
        return order.FirstOrDefault(File.Exists);
    }

    // ---------------------------------------------------------------- who uses it

    /// <summary>
    /// The running browser, or a new one if it isn't open. Everyone who called this calls <see cref="Leave"/> exactly once.
    /// </summary>
    public static async Task<BrowserHost> UseAsync(string prefer, string downloadDir)
    {
        var exe = FindBrowser(prefer) ?? throw new RemoteException("notfound", "לא נמצא במחשב דפדפן אדג' או כרום");
        var profile = ProfileFor(exe);
        // The browser takes only a path in its plain form, and otherwise every download fails.
        downloadDir = Path.GetFullPath(downloadDir);
        Directory.CreateDirectory(downloadDir);
        await StartGate.WaitAsync().ConfigureAwait(false);
        try
        {
            BrowserHost? h;
            lock (Hosts) Hosts.TryGetValue(profile, out h);
            if (h != null && h.TryJoin())
            {
                h._downloadDir = downloadDir;
                h._browser.Fire("Browser.setDownloadBehavior", Downloads(downloadDir));
                return h;
            }
            // It is closing now (or died): it lets go of the profile, with the user's logins, only when it has ended.
            if (h != null) await h.CloseAsync().ConfigureAwait(false);
            // Open in a window (see OpenWindowAsync): a browser without a window can't share the profile with it. A window
            // that was closed just now gets a moment to let go.
            for (int i = 0; IsHeld(profile); i++)
            {
                if (i == 20) throw new RemoteException("busy", "הדפדפן הנפרד פתוח עכשיו בחלון במחשב. סגור את החלון שם ונסה שוב.");
                await Task.Delay(100).ConfigureAwait(false);
            }
            h = await StartIn(profile, exe, downloadDir).ConfigureAwait(false);
            lock (Hosts) Hosts[profile] = h;
            return h;
        }
        finally { StartGate.Release(); }
    }

    private bool TryJoin()
    {
        lock (_gate)
        {
            if (_closing != null || !_alive) return false;
            _users++;
            return true;
        }
    }

    /// <summary>One user less. Returns true when the browser closes now, together with all of its tabs.</summary>
    public override bool Leave()
    {
        lock (_gate)
            if (--_users > 0) return _closing != null;
        CloseAsync();
        return true;
    }

    // ---------------------------------------------------------------- in a window, for the account

    /// <summary>
    /// Opens the separate browser in an ordinary window on this computer, where the user signs in to their account by
    /// themselves (the browser's own sync then brings the bookmarks, history and passwords), or saves a new password.
    /// Without the control interface: sites refuse a sign-in in a browser that a program controls. Whoever is viewing is
    /// disconnected first, since only one browser can use the profile. When it is already open, it gets one more window.
    /// </summary>
    /// <param name="url">The page to open with (a web address), or the browser's usual one.</param>
    public static async Task OpenWindowAsync(string exe, string? url = null)
    {
        var profile = ProfileFor(exe);
        await StartGate.WaitAsync().ConfigureAwait(false);
        try
        {
            BrowserHost? h;
            lock (Hosts) Hosts.TryGetValue(profile, out h);
            if (h != null)
            {
                h.RaiseEnded();
                await h.CloseAsync().ConfigureAwait(false);
            }
            Directory.CreateDirectory(profile);
            // Left behind by a power cut: with it gone, the file's return says that the window is open.
            if (!IsHeld(profile)) try { File.Delete(LockFile(profile)); } catch { }
            // Not tied to this program (unlike StartIn): closing this program must not cut the user off in the middle.
            var start = new ProcessStartInfo(exe)
            {
                UseShellExecute = false,
                ArgumentList =
                {
                    $"--user-data-dir={profile}", "--no-first-run", "--no-default-browser-check",
                    // Closing the window must end the browser, or it would keep holding the profile.
                    "--disable-background-mode",
                },
            };
            if (BrowserPages.IsWeb(url)) start.ArgumentList.Add(new Uri(url!).AbsoluteUri);
            using var p = Process.Start(start) ?? throw new IOException("הדפדפן לא נפתח");
            for (int i = 0; !IsHeld(profile); i++)
            {
                if (i == 150) throw new IOException("הדפדפן לא נפתח");
                await Task.Delay(100).ConfigureAwait(false);
            }
        }
        finally { StartGate.Release(); }
    }

    /// <summary>The window of <see cref="OpenWindowAsync"/> is still open.</summary>
    public static bool IsWindowOpen(string exe)
    {
        var profile = ProfileFor(exe);
        if (StartGate.CurrentCount == 0) return false; // one is just opening, and holds the profile too
        lock (Hosts) if (Hosts.ContainsKey(profile)) return false;
        return IsHeld(profile);
    }

    /// <summary>A separate browser is used now, by a viewer, a tab in the background or a download. Tabs that only wait for their phone don't count.</summary>
    public static bool AnyUsed
    {
        get
        {
            BrowserHost[] all;
            lock (Hosts) all = Hosts.Values.ToArray();
            return all.Any(h => { lock (h._gate) return h._alive && h._users > h._idle; });
        }
    }

    internal override void Idle(bool on) { lock (_gate) _idle += on ? 1 : -1; }

    /// <summary>Someone is using this browser now (without a window).</summary>
    public static bool IsUsed(string exe)
    {
        BrowserHost? h;
        lock (Hosts) Hosts.TryGetValue(ProfileFor(exe), out h);
        if (h == null) return false;
        lock (h._gate) return h._alive && h._closing == null;
    }

    /// <summary>The account this browser is signed in to (its address), or null. Shown only on this computer.</summary>
    public static string? AccountOf(string exe)
    {
        try
        {
            var f = Path.Combine(ProfileFor(exe), "Local State");
            if (!File.Exists(f)) return null;
            using var s = new FileStream(f, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            var name = JsonNode.Parse(s)?["profile"]?["info_cache"]?["Default"]?["user_name"]?.GetValue<string>();
            return string.IsNullOrWhiteSpace(name) ? null : name;
        }
        catch (Exception ex) { Log.Write("browser account: " + ex.Message); return null; }
    }

    /// <summary>The browser holds this file open for as long as it uses the profile, and it is deleted when it ends.</summary>
    private static string LockFile(string profile) => Path.Combine(profile, "lockfile");

    private static bool IsHeld(string profile)
    {
        var f = LockFile(profile);
        if (!File.Exists(f)) return false;
        try
        {
            using var s = new FileStream(f, FileMode.Open, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete);
            return false;
        }
        catch (FileNotFoundException) { return false; } // it ended just now
        catch (DirectoryNotFoundException) { return false; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return true; }
    }

    // ---------------------------------------------------------------- tabs that were closed

    /// <summary>A tab that was closed, for "recent tabs". Kept only until this program ends; the history has the rest.</summary>
    public sealed record ClosedTab(string Url, string Title, DateTimeOffset At);

    private const int MaxClosed = 25;
    private static readonly Dictionary<string, List<ClosedTab>> Closed = new(StringComparer.OrdinalIgnoreCase);

    internal override void RememberClosed(string url, string title)
    {
        if (!BrowserPages.IsWeb(url)) return;
        lock (Closed)
        {
            if (!Closed.TryGetValue(_profile, out var l)) Closed[_profile] = l = new List<ClosedTab>();
            l.RemoveAll(x => x.Url == url);
            l.Insert(0, new ClosedTab(url, title, DateTimeOffset.Now));
            if (l.Count > MaxClosed) l.RemoveRange(MaxClosed, l.Count - MaxClosed);
        }
    }

    /// <summary>The newest first.</summary>
    public static List<ClosedTab> ClosedTabs(string exe)
    {
        lock (Closed) return Closed.TryGetValue(ProfileFor(exe), out var l) ? l.ToList() : new List<ClosedTab>();
    }

    // ---------------------------------------------------------------- downloads

    /// <summary>A file a page gave to download. Kept until this program ends; the browser's own history has the older ones.</summary>
    public sealed class Download
    {
        public string Name = "", Url = "", Path = "";
        public DateTimeOffset At;
        /// <summary>"run", "done" or "fail" (stopped, or the connection broke).</summary>
        public volatile string State = "run";
        public long Got, Total;
        internal string Guid = "", Frame = "";
        internal bool Holds;
        /// <summary>The phone whose tab started it (its fingerprint), also after that tab closed. "" when no phone did.</summary>
        internal volatile string Owner = "";
        /// <summary>Bytes in a second, now.</summary>
        internal long Speed;
        internal BrowserHost? Host;
        private long _toldAt = Environment.TickCount64, _toldGot;

        /// <summary>A second passed since the last time, so it is time to tell again. Sets <see cref="Speed"/>.</summary>
        internal bool Due()
        {
            long now = Environment.TickCount64, dt = now - _toldAt;
            if (dt < 1000) return false;
            Speed = Math.Max(0, Got - _toldGot) * 1000 / dt;
            _toldAt = now;
            _toldGot = Got;
            return true;
        }
    }

    /// <summary>For the phone that owns it: it began, moved on (once a second at most), or ended. Also when nobody views the browser.</summary>
    internal static event Action<Download>? DownloadNews;

    private static void Tell(Download d)
    {
        if (d.Owner.Length == 0) return;
        try { DownloadNews?.Invoke(d); }
        catch (Exception ex) { Log.Write("browser download news: " + ex.Message); }
    }

    /// <summary>What this phone downloaded since this program started, in every browser. The newest first.</summary>
    internal static List<Download> DownloadsOwned(string fp)
    {
        lock (Downloaded) return Downloaded.Values.SelectMany(l => l).Where(d => d.Owner == fp).OrderByDescending(d => d.At).ToList();
    }

    /// <summary>Stops one that this phone started. False when there is none by this number, or it already ended.</summary>
    internal static bool StopDownload(string fp, string guid)
    {
        Download? d;
        lock (Downloaded) d = Downloaded.Values.SelectMany(l => l).FirstOrDefault(x => x.Guid == guid && x.Owner == fp);
        if (d is not { State: "run", Host: { Alive: true } h }) return false;
        h._browser.Fire("Browser.cancelDownload", new JsonObject { ["guid"] = guid });
        return true;
    }

    private const int MaxDownloads = 50;
    private static readonly Dictionary<string, List<Download>> Downloaded = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>A download began or ended.</summary>
    internal override event Action<Download>? DownloadChanged;

    /// <summary>The newest first.</summary>
    public static List<Download> DownloadsOf(string exe)
    {
        lock (Downloaded) return Downloaded.TryGetValue(ProfileFor(exe), out var l) ? l.ToList() : new List<Download>();
    }

    private void OnDownload(JsonObject p)
    {
        if (p["guid"]?.GetValue<string>() is not { } guid) return;
        Download? d;
        var state = p["state"]?.GetValue<string>();
        Download? moved = null;
        lock (Downloaded)
        {
            if (!Downloaded.TryGetValue(_profile, out var l)) Downloaded[_profile] = l = new List<Download>();
            d = l.FirstOrDefault(x => x.Guid == guid);
            if (state == null)
            {
                if (d != null) return;
                var name = Path.GetFileName(p["suggestedFilename"]?.GetValue<string>() ?? "");
                d = new Download
                {
                    Guid = guid, Frame = p["frameId"]?.GetValue<string>() ?? "", Name = name, Url = p["url"]?.GetValue<string>() ?? "",
                    Path = Path.Combine(_downloadDir, name), At = DateTimeOffset.Now, Host = this,
                };
                l.Insert(0, d);
                if (l.Count > MaxDownloads) l.RemoveRange(MaxDownloads, l.Count - MaxDownloads);
            }
            else
            {
                if (d == null || d.State != "run") return;
                d.Got = (long)(p["receivedBytes"]?.GetValue<double>() ?? 0);
                d.Total = (long)(p["totalBytes"]?.GetValue<double>() ?? 0);
                if (state == "inProgress") moved = d.Due() ? d : null;
                else
                {
                    // The name on the disk is another one when there was already a file by that name.
                    if (p["filePath"]?.GetValue<string>() is { Length: > 0 } path)
                    {
                        d.Path = path;
                        d.Name = Path.GetFileName(path);
                    }
                    d.State = state == "completed" ? "done" : "fail";
                }
            }
        }
        if (state == "inProgress")
        {
            if (moved != null) Tell(moved);
            return;
        }
        // Whoever started it may leave the browser meanwhile: it stays open until the file is whole.
        if (state == null)
        {
            lock (_gate)
                if (_closing == null)
                {
                    _users++;
                    d.Holds = true;
                }
        }
        foreach (var on in DownloadChanged?.GetInvocationList() ?? Array.Empty<Delegate>())
            try { ((Action<Download>)on)(d); }
            catch (Exception ex) { Log.Write("browser download: " + ex.Message); }
        Tell(d);
        if (state != null && d.Holds) Leave();
    }

    // ---------------------------------------------------------------- opening

    private static JsonObject Downloads(string dir) => new() { ["behavior"] = "allow", ["downloadPath"] = dir, ["eventsEnabled"] = true };

    private static async Task<BrowserHost> StartIn(string profileDir, string exe, string downloadDir)
    {
        Directory.CreateDirectory(profileDir);
        var portFile = Path.Combine(profileDir, "DevToolsActivePort");
        try { File.Delete(portFile); } catch { }
        // Its own profile: the remote control interface doesn't open on the everyday profile, and this way
        // the user's own browser stays untouched. Logins made here are kept for next time.
        var psi = new ProcessStartInfo(exe)
        {
            UseShellExecute = false,
            ArgumentList =
            {
                "--headless=new", "--remote-debugging-port=0", "--remote-allow-origins=*", $"--user-data-dir={profileDir}",
                "--no-first-run", "--no-default-browser-check", "--window-size=1280,900",
                // Without it the pictures of the page come at half the size it is drawn in, and look blurry on the phone.
                "--force-device-scale-factor=2",
                // Sites (Google search among them) block browsers that announce they are driven by a program.
                "--disable-blink-features=AutomationControlled",
                // An empty page that belongs to nobody: the browser would end with its last tab.
                "about:blank",
            },
        };
        var proc = Process.Start(psi) ?? throw new IOException("הדפדפן לא נפתח");
        // Tied to this program: if it ends (even by crashing), Windows closes the hidden browser too, so it can't
        // stay behind holding its profile (which kept the next start from opening).
        KillWithUs(proc);
        BrowserHost? h = null;
        try
        {
            int port = 0;
            for (int i = 0; i < 100 && port == 0; i++)
            {
                await Task.Delay(100).ConfigureAwait(false);
                try { if (File.Exists(portFile)) int.TryParse(File.ReadLines(portFile).FirstOrDefault(), out port); } catch { }
            }
            if (port == 0) throw new IOException("הדפדפן לא פתח את ממשק השליטה");
            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(5) };
            JsonObject? page = null;
            for (int i = 0; i < 30 && page == null; i++)
            {
                string json;
                try { json = await http.GetStringAsync($"http://127.0.0.1:{port}/json/list").ConfigureAwait(false); }
                catch (HttpRequestException) when (i < 29)
                {
                    // The browser restarted itself right after opening (it does after updating): it writes a new port.
                    await Task.Delay(300).ConfigureAwait(false);
                    try { if (File.Exists(portFile) && int.TryParse(File.ReadLines(portFile).FirstOrDefault(), out var p2)) port = p2; } catch { }
                    continue;
                }
                var list = JsonNode.Parse(json) as JsonArray;
                page = list?.OfType<JsonObject>().FirstOrDefault(o => o["type"]?.GetValue<string>() == "page");
                if (page == null) await Task.Delay(200).ConfigureAwait(false);
            }
            if (page == null) throw new IOException("לא נמצא דף בדפדפן");
            h = new BrowserHost(profileDir, exe, proc, port) { _downloadDir = downloadDir };
            var ver = JsonNode.Parse(await http.GetStringAsync($"http://127.0.0.1:{port}/json/version").ConfigureAwait(false)) as JsonObject
                ?? throw new IOException("הדפדפן לא ענה");
            h._browser = new BrowserConn("", h._cts.Token, h.OnEvent, h.OnConnectionEnd);
            h._alive = true;
            await h._browser.Connect(ver["webSocketDebuggerUrl"]!.GetValue<string>()).ConfigureAwait(false);
            h._userAgent = ver["User-Agent"]?.GetValue<string>()?.Replace("HeadlessChrome", "Chrome") ?? "";
            await h.FindMainProcess().ConfigureAwait(false);
            await h._browser.Call("Target.setDiscoverTargets", new JsonObject { ["discover"] = true }).ConfigureAwait(false);
            await h._browser.Call("Browser.setDownloadBehavior", Downloads(downloadDir)).ConfigureAwait(false);
            await h.CloseRestored().ConfigureAwait(false);
            return h;
        }
        catch
        {
            h?._cts.Cancel();
            try { h?._main?.Kill(true); } catch { }
            try { proc.Kill(true); } catch { }
            throw;
        }
    }

    /// <summary>
    /// "Continue where you left off" (a setting that also arrives with the account) opens the last tabs again. Here they
    /// would keep running with nobody to see or close them. Only the empty page stays: nobody has a tab yet.
    /// </summary>
    private async Task CloseRestored()
    {
        try
        {
            var r = await _browser.Call("Target.getTargets").ConfigureAwait(false);
            var pages = (r["targetInfos"] as JsonArray)?.OfType<JsonObject>()
                .Where(x => x["type"]?.GetValue<string>() == "page" && x["subtype"] == null).ToList() ?? new();
            var keep = pages.FirstOrDefault(x => x["url"]?.GetValue<string>() == "about:blank") ?? pages.FirstOrDefault();
            foreach (var x in pages)
                if (x != keep && x["targetId"]?.GetValue<string>() is { } id) CloseTarget(id);
        }
        catch (Exception ex) { Log.Write("browser restored tabs: " + ex.Message); }
    }

    /// <summary>
    /// A site that opened by itself: a restored tab that came late, or the welcome page of an extension that arrived with
    /// the account. Our own tabs open empty, and a tab opened by a page has an opener, so this one belongs to nobody.
    /// </summary>
    private void CloseOrphan(JsonObject info)
    {
        if (info["type"]?.GetValue<string>() != "page" || info["subtype"] != null || info["openerId"] != null) return;
        if (info["targetId"]?.GetValue<string>() is not { } id || !BrowserPages.IsWeb(info["url"]?.GetValue<string>())) return;
        lock (_conns) if (_conns.Any(c => c.Id == id)) return;
        CloseTarget(id);
    }

    private async Task FindMainProcess()
    {
        try
        {
            var r = await _browser.Call("SystemInfo.getProcessInfo").ConfigureAwait(false);
            var pid = (r["processInfo"] as JsonArray)?.OfType<JsonObject>()
                .FirstOrDefault(x => x["type"]?.GetValue<string>() == "browser")?["id"]?.GetValue<int>();
            if (pid == null) return;
            var p = Process.GetProcessById(pid.Value);
            _ = p.Handle; // holds on to this very process, even if its number is given to another one later
            _main = p;
        }
        catch (Exception ex) { Log.Write("browser process: " + ex.Message); }
    }

    // ---------------------------------------------------------------- tabs, for whoever uses the browser

    /// <summary>Opens an empty tab and connects to it. The size is in page pixels.</summary>
    internal override async Task<BrowserConn> CreateTab(int w, int h, Action<BrowserConn, string, JsonObject> onEvent)
    {
        // Always in a (hidden) window of its own. Only one tab in a window is drawn, and without this a new tab lands in
        // whichever window was opened last: the other phone's, whose picture would freeze.
        var r = await _browser.Call("Target.createTarget", new JsonObject
        {
            ["url"] = "about:blank", ["newWindow"] = true, ["width"] = w, ["height"] = h,
        }).ConfigureAwait(false);
        var id = r["targetId"]!.GetValue<string>();
        try { return await Attach(id, onEvent).ConfigureAwait(false); }
        catch { CloseTarget(id); throw; }
    }

    /// <summary>Connects to a tab that is already open (one that a page opened).</summary>
    internal override async Task<BrowserConn> Attach(string id, Action<BrowserConn, string, JsonObject> onEvent)
    {
        var c = new BrowserConn(id, _cts.Token, onEvent);
        lock (_conns) _conns.Add(c);
        try
        {
            await c.Connect($"ws://127.0.0.1:{_port}/devtools/page/{id}").ConfigureAwait(false);
            await c.Call("Page.enable").ConfigureAwait(false);
            // Without the word "Headless" sites treat it as an ordinary browser.
            if (_userAgent.Length > 0) await c.Call("Emulation.setUserAgentOverride", new JsonObject { ["userAgent"] = _userAgent }).ConfigureAwait(false);
            return c;
        }
        catch { Forget(c); throw; }
    }

    /// <summary>What sites are told from the next page on: that the tab is a phone, or a computer as always.</summary>
    internal override void Identify(BrowserConn c, bool phone) => c.Fire("Emulation.setUserAgentOverride", Identity(_userAgent, phone));

    /// <summary>Someone here uses this tab.</summary>
    internal override bool HasTab(string id) { lock (_conns) return _conns.Any(c => c.Id == id); }

    internal override void CloseTarget(string id) => _browser.Fire("Target.closeTarget", new JsonObject { ["targetId"] = id });

    /// <summary>The tab is gone: closes the connection to it.</summary>
    internal override void Forget(BrowserConn c)
    {
        lock (_conns) _conns.Remove(c);
        c.Close();
    }

    /// <summary>
    /// News about every tab in the browser ("Target.…"), other users' tabs included: a listener answers only for its own.
    /// </summary>
    internal override void Listen(Action<string, JsonObject> on) { lock (_listeners) _listeners.Add(on); }
    internal override void Unlisten(Action<string, JsonObject> on) { lock (_listeners) _listeners.Remove(on); }

    private void OnEvent(BrowserConn self, string method, JsonObject p)
    {
        if (method == "Target.targetCreated" && p["targetInfo"] is JsonObject info) CloseOrphan(info);
        else if (method is "Browser.downloadWillBegin" or "Browser.downloadProgress") OnDownload(p);
        Action<string, JsonObject>[] all;
        lock (_listeners) all = _listeners.ToArray();
        foreach (var on in all)
            try { on(method, p); }
            catch (Exception ex) { Log.Write("browser event: " + ex.Message); }
    }

    private void OnConnectionEnd()
    {
        _alive = false;
        var broken = new List<Download>();
        lock (Downloaded)
            if (Downloaded.TryGetValue(_profile, out var l))
                foreach (var d in l)
                    if (d.State == "run")
                    {
                        d.State = "fail";
                        broken.Add(d);
                    }
        broken.ForEach(Tell);
        lock (_gate) if (_closing != null) return;
        if (_cts.IsCancellationRequested) return;
        Log.Write("browser: ended by itself");
        RaiseEnded();
    }

    private void RaiseEnded()
    {
        foreach (var on in Ended?.GetInvocationList() ?? Array.Empty<Delegate>())
            try { ((Action)on)(); }
            catch (Exception ex) { Log.Write("browser ended: " + ex.Message); }
    }

    // ---------------------------------------------------------------- closing

    /// <summary>
    /// In the background: this is often called from the window's thread (the "stop" button), which must not
    /// freeze for the seconds the browser takes to close.
    /// </summary>
    private Task CloseAsync()
    {
        lock (_gate)
        {
            if (_closing != null) return _closing;
            var t = _closing = Task.Run(Close);
            lock (Closing) Closing.Add(t);
            _ = t.ContinueWith(x => { lock (Closing) Closing.Remove(x); }, TaskScheduler.Default);
            return t;
        }
    }

    private void Close()
    {
        try { _browser.Send(new JsonObject { ["id"] = _browser.NextId(), ["method"] = "Browser.close" }).Wait(1000); } catch { }
        // Let it finish by itself: closing is when it writes its cookies, so forcing it can lose a login.
        if (!WaitGone(10_000))
        {
            Log.Write("browser: did not close in time, forcing");
            try { (_main ?? _proc).Kill(true); } catch { }
            WaitGone(2_000);
        }
        _cts.Cancel();
        BrowserConn[] all;
        lock (_conns) { all = _conns.ToArray(); _conns.Clear(); }
        foreach (var c in all) c.Close();
        _browser.Close();
        lock (Hosts) if (Hosts.TryGetValue(_profile, out var h) && h == this) Hosts.Remove(_profile);
    }

    private bool WaitGone(int ms)
    {
        if (_main != null)
            try { return _main.WaitForExit(ms); } catch { }
        // The real process isn't known: the browser holds this file for as long as it uses the profile.
        var file = LockFile(_profile);
        for (long end = Environment.TickCount64 + ms; File.Exists(file); Thread.Sleep(50))
            if (Environment.TickCount64 > end) return false;
        return true;
    }

    /// <summary>
    /// Waits for browsers that are closing. Before this program ends: when it ends, Windows closes whatever is left of
    /// the browser at once, and what the browser hasn't written yet (a new login) would be lost.
    /// </summary>
    public static void WaitClosed(TimeSpan most)
    {
        Task[] all;
        lock (Closing) all = Closing.ToArray();
        try { if (all.Length > 0) Task.WaitAll(all, most); } catch (Exception ex) { Log.Write("browser close wait: " + ex.Message); }
    }

    /// <summary>This program is ending: closes the browsers even if someone still uses them, and waits for them.</summary>
    public static void CloseAll(TimeSpan most)
    {
        BrowserHost[] all;
        lock (Hosts) all = Hosts.Values.ToArray();
        foreach (var h in all) h.CloseAsync();
        WaitClosed(most);
    }

    // ---------------------------------------------------------------- closing together with this program

    private static readonly object JobGate = new();
    private static IntPtr _job;

    private static void KillWithUs(Process p)
    {
        try
        {
            lock (JobGate)
            {
                if (_job == IntPtr.Zero)
                {
                    var job = CreateJobObject(IntPtr.Zero, null);
                    var info = new JOBOBJECT_EXTENDED_LIMIT_INFORMATION();
                    info.BasicLimitInformation.LimitFlags = 0x2000; // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
                    int size = System.Runtime.InteropServices.Marshal.SizeOf(info);
                    if (!SetInformationJobObject(job, 9 /* JobObjectExtendedLimitInformation */, ref info, (uint)size))
                        throw new IOException("job info " + System.Runtime.InteropServices.Marshal.GetLastWin32Error());
                    _job = job;
                }
            }
            if (!AssignProcessToJobObject(_job, p.Handle)) Log.Write("browser job: " + System.Runtime.InteropServices.Marshal.GetLastWin32Error());
        }
        catch (Exception ex) { Log.Write("browser job: " + ex.Message); }
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct JOBOBJECT_BASIC_LIMIT_INFORMATION
    {
        public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSetSize, MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass, SchedulingClass;
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct IO_COUNTERS
    {
        public ulong ReadOperationCount, WriteOperationCount, OtherOperationCount, ReadTransferCount, WriteTransferCount, OtherTransferCount;
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    private struct JOBOBJECT_EXTENDED_LIMIT_INFORMATION
    {
        public JOBOBJECT_BASIC_LIMIT_INFORMATION BasicLimitInformation;
        public IO_COUNTERS IoInfo;
        public UIntPtr ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed, PeakJobMemoryUsed;
    }

    [System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateJobObject(IntPtr attrs, string? name);

    [System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetInformationJobObject(IntPtr job, int infoClass, ref JOBOBJECT_EXTENDED_LIMIT_INFORMATION info, uint size);

    [System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
}

/// <summary>
/// One connection to the browser's control interface: to the browser itself, or to one tab. With <paramref name="via"/> the
/// messages go that way (through the extension in the everyday browser), and what comes back is given to <see cref="Deliver"/>.
/// </summary>
internal sealed class BrowserConn(string id, CancellationToken stop, Action<BrowserConn, string, JsonObject> onEvent, Action? onEnd = null, Func<JsonObject, Task>? via = null)
{
    public string Id { get; } = id;
    /// <summary>The page's own frame, as the browser numbers frames. In the separate browser it has the tab's number.</summary>
    public string Frame = id;
    public string Url = "", Title = "";
    public PageState Page { get; } = new();
    /// <summary>News from frames of other sites in the page: each has a "session" of its own on this connection.</summary>
    public Action<string, string, JsonObject>? OnFrameEvent;
    private readonly ClientWebSocket _ws = new();
    private readonly SemaphoreSlim _gate = new(1);
    private readonly Dictionary<int, TaskCompletionSource<JsonObject>> _calls = new();
    private int _next;

    public async Task Connect(string url)
    {
        await _ws.ConnectAsync(new Uri(url), CancellationToken.None).ConfigureAwait(false);
        _ = ReadLoop();
    }

    public async Task<JsonObject> Call(string method, JsonObject? args = null, string? session = null, int seconds = 15)
    {
        var tcs = new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        int id;
        lock (_calls) { id = ++_next; _calls[id] = tcs; }
        var msg = new JsonObject { ["id"] = id, ["method"] = method, ["params"] = args ?? new JsonObject() };
        if (session != null) msg["sessionId"] = session;
        await Send(msg).ConfigureAwait(false);
        JsonObject res;
        try { res = await tcs.Task.WaitAsync(TimeSpan.FromSeconds(seconds)).ConfigureAwait(false); }
        catch (TimeoutException)
        {
            lock (_calls) _calls.Remove(id);
            throw;
        }
        if (res["error"] is JsonObject err) throw new IOException("הדפדפן: " + err["message"]?.GetValue<string>());
        return res["result"] as JsonObject ?? new JsonObject();
    }

    public void Fire(string method, JsonObject? args = null) => _ = Send(new JsonObject
    {
        ["id"] = Interlocked.Increment(ref _next), ["method"] = method, ["params"] = args ?? new JsonObject(),
    });

    public async Task Send(JsonObject msg)
    {
        if (via != null)
        {
            await via(msg).ConfigureAwait(false);
            return;
        }
        var bytes = Encoding.UTF8.GetBytes(msg.ToJsonString());
        await _gate.WaitAsync().ConfigureAwait(false);
        try { await _ws.SendAsync(bytes, WebSocketMessageType.Text, true, stop).ConfigureAwait(false); }
        catch (Exception ex) { if (!stop.IsCancellationRequested) Log.Write("browser send: " + ex.Message); }
        finally { _gate.Release(); }
    }

    public int NextId() => Interlocked.Increment(ref _next);

    /// <summary>Runs a short script in the page and returns its result as text. <paramref name="wait"/>: the script returns a promise.</summary>
    public async Task<string> Eval(string expr, bool wait = false)
    {
        var r = await Call("Runtime.evaluate", new JsonObject { ["expression"] = expr, ["returnByValue"] = true, ["awaitPromise"] = wait }).ConfigureAwait(false);
        return r["result"]?["value"]?.ToString() ?? "";
    }

    /// <summary>
    /// Runs a script that returns a promise of text, and throws when it fails. <paramref name="world"/>: a separate world in
    /// the page (<see cref="IsolatedWorld"/>), or null for the page's own.
    /// </summary>
    public async Task<string> Run(string expr, int? world, int seconds)
    {
        var args = new JsonObject { ["expression"] = expr, ["returnByValue"] = true, ["awaitPromise"] = true };
        if (world is { } w) args["contextId"] = w;
        var r = await Call("Runtime.evaluate", args, null, seconds).ConfigureAwait(false);
        if (r["exceptionDetails"] is JsonObject x)
            throw new IOException("page script: " + (x["exception"]?["description"]?.ToString() ?? x["text"]?.ToString()));
        return r["result"]?["value"]?.ToString() ?? "";
    }

    /// <summary>A world of our own in the page that is open now: it has the site's address and logins, and the site can't see it.</summary>
    public async Task<int> IsolatedWorld(string name)
    {
        var r = await Call("Page.createIsolatedWorld", new JsonObject { ["frameId"] = Frame, ["worldName"] = name }).ConfigureAwait(false);
        return r["executionContextId"]!.GetValue<int>();
    }

    /// <summary>An answer, or news, from the browser.</summary>
    public void Deliver(JsonObject o)
    {
        if (o["id"] is JsonNode idNode)
        {
            TaskCompletionSource<JsonObject>? tcs;
            lock (_calls) _calls.Remove(idNode.GetValue<int>(), out tcs);
            tcs?.TrySetResult(o);
        }
        else if (o["method"]?.GetValue<string>() is { } method)
        {
            // One bad event must not end the connection.
            try
            {
                var p = o["params"] as JsonObject ?? new JsonObject();
                if (o["sessionId"]?.GetValue<string>() is { } session) OnFrameEvent?.Invoke(session, method, p);
                else onEvent(this, method, p);
            }
            catch (Exception ex) { Log.Write("browser event: " + ex.Message); }
        }
    }

    private async Task ReadLoop()
    {
        var buf = new byte[1 << 20];
        var msg = new MemoryStream();
        try
        {
            while (_ws.State == WebSocketState.Open && !stop.IsCancellationRequested)
            {
                var r = await _ws.ReceiveAsync(buf, stop).ConfigureAwait(false);
                if (r.MessageType == WebSocketMessageType.Close) break;
                msg.Write(buf, 0, r.Count);
                if (!r.EndOfMessage) continue;
                var o = JsonNode.Parse(msg.GetBuffer().AsSpan(0, (int)msg.Length)) as JsonObject;
                msg.SetLength(0);
                if (o != null) Deliver(o);
            }
        }
        catch (Exception ex) { if (!stop.IsCancellationRequested) Log.Write("browser read: " + ex.Message); }
        onEnd?.Invoke();
    }

    public void Close()
    {
        try { _ws.Dispose(); } catch { }
    }
}
