using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// The computer's everyday browser, for a phone (PROTOCOL.md section 7, "pc"). A browser doesn't let another program control
/// it when it runs on the user's everyday profile, so an extension does that from the inside (Extension\background.js). The user
/// puts it in the browser by hand. It connects to this program, only on this computer, and each side proves to the other that
/// it knows the key that was written into the extension's folder.
/// </summary>
public sealed class EverydayBrowser
{
    /// <summary>The folder that the user loads into the browser. Settable for the tests.</summary>
    public static string Folder { get; set; } =
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BtBridge", "תוסף לדפדפן");

    /// <summary>By the key in its manifest: the same on every computer.</summary>
    public const string ExtensionId = "mmfgcdkpbgaiekbapmnjepmgpjlmnbdg";

    private static readonly object Gate = new();
    private static readonly List<EverydayBrowser> All = new();
    private static TcpListener? _listener;
    private static string _key = "";
    private static readonly JsonSerializerOptions Plain = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>A browser connected, or is gone.</summary>
    public static event Action? Changed;

    /// <summary>The browsers that are open now with the extension in them.</summary>
    public static IReadOnlyList<EverydayBrowser> Connected { get { lock (Gate) return All.ToArray(); } }

    /// <summary>A phone is looking at one of them now.</summary>
    public static bool AnyUsed { get { lock (Gate) return All.Any(b => b._hosts.Count > 0); } }

    public static bool IsPrepared => File.Exists(Config);
    private static string Config => Path.Combine(Folder, "config.json");

    // ---------------------------------------------------------------- the extension's folder, and listening to it

    /// <summary>Writes the extension's folder (also over an older version of it) and listens to it.</summary>
    public static void Prepare()
    {
        lock (Gate)
        {
            int port = 0;
            string key = "";
            try
            {
                if (IsPrepared && JsonNode.Parse(File.ReadAllText(Config)) is JsonObject c)
                {
                    port = c["port"]?.GetValue<int>() ?? 0;
                    key = c["key"]?.GetValue<string>() ?? "";
                }
            }
            catch (Exception ex) { Log.Write("extension config: " + ex.Message); }
            if (key.Length < 32) key = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
            _key = key;
            if (_listener == null)
            {
                TcpListener l;
                try
                {
                    l = new TcpListener(IPAddress.Loopback, port);
                    l.Start();
                }
                catch (SocketException)
                {
                    // Another program has it now. The extension reads the new one from the folder.
                    l = new TcpListener(IPAddress.Loopback, 0);
                    l.Start();
                }
                _listener = l;
                _ = Accept(l);
            }
            port = ((IPEndPoint)_listener.LocalEndpoint).Port;

            var version = AppInfo.Version;
            Directory.CreateDirectory(Folder);
            Put("background.js", Resource("background.js"));
            Put("manifest.json", Resource("manifest.json").Replace("VERSION", version));
            var icon = Path.Combine(Folder, "icon.png");
            if (!File.Exists(icon))
                using (var bmp = AppIcon.Draw(128)) bmp.Save(icon, System.Drawing.Imaging.ImageFormat.Png);
            Put("config.json", new JsonObject { ["port"] = port, ["key"] = key, ["version"] = version }.ToJsonString());
        }
    }

    /// <summary>When this program starts: only if the user has the extension.</summary>
    public static void Resume()
    {
        if (!IsPrepared) return;
        try { Prepare(); } catch (Exception ex) { Log.Write("extension: " + ex.Message); }
    }

    private static void Put(string name, string text)
    {
        var f = Path.Combine(Folder, name);
        if (File.Exists(f) && File.ReadAllText(f) == text) return;
        File.WriteAllText(f, text, new UTF8Encoding(false));
    }

    private static string Resource(string name)
    {
        using var s = typeof(EverydayBrowser).Assembly.GetManifestResourceStream("extension." + name) ?? throw new IOException("חסר בתוכנה: " + name);
        using var r = new StreamReader(s, Encoding.UTF8);
        return r.ReadToEnd();
    }

    private static async Task Accept(TcpListener l)
    {
        while (true)
        {
            TcpClient c;
            try { c = await l.AcceptTcpClientAsync().ConfigureAwait(false); }
            catch (Exception ex) { Log.Write("extension listen: " + ex.Message); return; }
            _ = Task.Run(async () =>
            {
                using (c)
                    try { await Serve(c).ConfigureAwait(false); }
                    catch (Exception ex) { Log.Write("extension: " + ex.Message); }
            });
        }
    }

    private static string Sign(string what) => Convert.ToHexString(HMACSHA256.HashData(Encoding.UTF8.GetBytes(_key), Encoding.UTF8.GetBytes(what))).ToLowerInvariant();

    private static async Task Serve(TcpClient c)
    {
        c.NoDelay = true;
        var net = c.GetStream();
        using var slow = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        var head = await Head(net, slow.Token).ConfigureAwait(false);
        string? Field(string name) => head.Skip(1).Select(x => x.Split(':', 2)).FirstOrDefault(x => x.Length == 2 && x[0].Trim().Equals(name, StringComparison.OrdinalIgnoreCase))?[1].Trim();
        // A page of a site can also connect here, and the browser says that it is one. Only the extension gets an answer.
        if (Field("Origin") != "chrome-extension://" + ExtensionId || Field("Sec-WebSocket-Key") is not { } wsKey) return;
        var accept = Convert.ToBase64String(SHA1.HashData(Encoding.ASCII.GetBytes(wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
        await net.WriteAsync(Encoding.ASCII.GetBytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n"), slow.Token).ConfigureAwait(false);
        using var ws = WebSocket.CreateFromStream(net, true, null, TimeSpan.FromSeconds(30));

        var b = new EverydayBrowser(ws);
        string mine = Convert.ToHexString(RandomNumberGenerator.GetBytes(16));
        await b.Send(new JsonObject { ["a"] = mine }).ConfigureAwait(false);
        var hello = await b.Read(slow.Token).ConfigureAwait(false);
        string theirs = hello?["b"]?.GetValue<string>() ?? "", mac = hello?["mac"]?.GetValue<string>() ?? "";
        if (theirs.Length == 0 || !CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(mac), Encoding.ASCII.GetBytes(Sign($"btb-ext {mine} {theirs}"))))
        {
            Log.Write("extension: wrong key");
            return;
        }
        await b.Send(new JsonObject { ["mac"] = Sign($"btb-app {theirs} {mine}") }).ConfigureAwait(false);
        if ((await b.Read(slow.Token).ConfigureAwait(false))?["ready"] == null) return;
        b.UserAgent = hello!["ua"]?.GetValue<string>() ?? "";
        b.Kind = b.UserAgent.Contains("Edg/") ? "edge" : "chrome";
        lock (Gate)
        {
            // Another profile of the same browser has an extension, and a connection, of its own.
            b.Id = b.Kind;
            for (int i = 2; All.Any(x => x.Id == b.Id); i++) b.Id = b.Kind + " " + i;
            All.Add(b);
        }
        Log.Write("extension: connected (" + b.Id + ")");
        Changed?.Invoke();
        using var alive = new Timer(_ => { _ = b.Send(new JsonObject { ["ping"] = true }); }, null, 20_000, 20_000); // the browser stops an extension that hears nothing
        try
        {
            while (await b.Read(CancellationToken.None).ConfigureAwait(false) is { } o)
                try { b.On(o); }
                catch (Exception ex) { Log.Write("extension news: " + ex.Message); }
        }
        catch (Exception ex) when (ex is WebSocketException or IOException) { }
        finally
        {
            lock (Gate) All.Remove(b);
            b.End();
            Log.Write("extension: gone (" + b.Id + ")");
            Changed?.Invoke();
        }
    }

    private static async Task<List<string>> Head(NetworkStream net, CancellationToken ct)
    {
        var got = new List<byte>();
        var one = new byte[1];
        while (got.Count < 16_384)
        {
            if (await net.ReadAsync(one, ct).ConfigureAwait(false) == 0) break;
            got.Add(one[0]);
            int n = got.Count;
            if (n >= 4 && got[n - 1] == '\n' && got[n - 2] == '\r' && got[n - 3] == '\n')
                return Encoding.ASCII.GetString(got.ToArray()).Split("\r\n").ToList();
        }
        throw new IOException("not a browser");
    }

    // ---------------------------------------------------------------- one connected browser

    /// <summary>"chrome" or "edge", with a number for another one of the same kind.</summary>
    public string Id { get; private set; } = "";
    public string Kind { get; private set; } = "";
    internal string UserAgent { get; private set; } = "";
    /// <summary>For the user.</summary>
    public string Name => (Kind == "edge" ? "אדג'" : "כרום") + Id[Kind.Length..];

    private readonly WebSocket _ws;
    private readonly SemaphoreSlim _sending = new(1);
    private readonly Dictionary<long, TaskCompletionSource<JsonObject>> _asked = new();
    private long _next;
    private readonly Dictionary<int, BrowserConn> _tabs = new();
    private readonly List<EverydayHost> _hosts = new();
    internal bool Alive { get; private set; } = true;

    private EverydayBrowser(WebSocket ws) => _ws = ws;

    private async Task Send(JsonObject o)
    {
        var bytes = Encoding.UTF8.GetBytes(o.ToJsonString(Plain));
        await _sending.WaitAsync().ConfigureAwait(false);
        try { if (_ws.State == WebSocketState.Open) await _ws.SendAsync(bytes, WebSocketMessageType.Text, true, CancellationToken.None).ConfigureAwait(false); }
        catch (Exception ex) { if (Alive) Log.Write("extension send: " + ex.Message); }
        finally { _sending.Release(); }
    }

    private readonly byte[] _buf = new byte[1 << 18];

    private async Task<JsonObject?> Read(CancellationToken ct)
    {
        var msg = new MemoryStream();
        while (true)
        {
            var r = await _ws.ReceiveAsync(_buf, ct).ConfigureAwait(false);
            if (r.MessageType == WebSocketMessageType.Close) return null;
            msg.Write(_buf, 0, r.Count);
            if (msg.Length > 200_000_000) throw new IOException("too long");
            if (r.EndOfMessage) return JsonNode.Parse(msg.GetBuffer().AsSpan(0, (int)msg.Length)) as JsonObject ?? new JsonObject();
        }
    }

    private void On(JsonObject o)
    {
        if (o["cdp"] is JsonObject cdp)
        {
            BrowserConn? c;
            lock (_tabs) _tabs.TryGetValue(o["tab"]!.GetValue<int>(), out c);
            if (c == null) return;
            // The page's own frame may get another number when another page takes its place.
            if (cdp["method"]?.GetValue<string>() == "Page.frameNavigated" && cdp["sessionId"] == null && cdp["params"]?["frame"] is JsonObject f
                && f["parentId"] == null && f["id"]?.GetValue<string>() is { } frame) c.Frame = frame;
            c.Deliver(cdp);
            return;
        }
        if (o["ev"] != null)
        {
            EverydayHost[] all;
            lock (Gate) all = _hosts.ToArray();
            foreach (var h in all) h.On(o);
            return;
        }
        if (o["id"] is JsonNode id)
        {
            TaskCompletionSource<JsonObject>? t;
            lock (_asked) _asked.Remove(id.GetValue<long>(), out t);
            t?.TrySetResult(o);
        }
    }

    private void End()
    {
        Alive = false;
        lock (_asked)
        {
            foreach (var t in _asked.Values) t.TrySetException(new RemoteException("gone", "הדפדפן במחשב נסגר"));
            _asked.Clear();
        }
        EverydayHost[] all;
        lock (Gate) all = _hosts.ToArray();
        foreach (var h in all) h.End();
    }

    internal async Task<JsonNode?> Ask(string what, JsonObject? more = null)
    {
        var o = more ?? new JsonObject();
        var t = new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        long id;
        lock (_asked)
        {
            if (!Alive) throw new RemoteException("gone", "הדפדפן במחשב נסגר");
            _asked[id = ++_next] = t;
        }
        o["id"] = id;
        o["do"] = what;
        await Send(o).ConfigureAwait(false);
        JsonObject r;
        try { r = await t.Task.WaitAsync(TimeSpan.FromSeconds(15)).ConfigureAwait(false); }
        finally { lock (_asked) _asked.Remove(id); }
        if (r["e"]?.GetValue<string>() is { } wrong)
        {
            Log.Write($"extension {what}: {wrong}");
            throw new RemoteException("io", wrong == "taken" ? "הכרטיסייה הזו כבר מוצגת במכשיר אחר" : "הדפדפן במחשב לא פתח את הכרטיסייה הזו");
        }
        return r["r"];
    }

    internal void Tell(string what, int tab, string? url = null)
    {
        var o = new JsonObject { ["id"] = 0, ["do"] = what, ["tab"] = tab };
        if (url != null) o["url"] = url;
        _ = Send(o);
    }

    private readonly SemaphoreSlim _opening = new(1);

    /// <summary>A new tab, in the window that nobody sees.</summary>
    private async Task<JsonNode?> OpenTab()
    {
        await _opening.WaitAsync().ConfigureAwait(false);
        try
        {
            if ((await Ask("box").ConfigureAwait(false))?["mark"]?.GetValue<string>() is { } mark && !await AppWindows.HideAsync(mark).ConfigureAwait(false))
                Log.Write("extension: its window stays minimized");
            return await Ask("open").ConfigureAwait(false);
        }
        finally { _opening.Release(); }
    }

    /// <summary>Opens (without a <paramref name="tab"/>) or takes a tab, and connects to it.</summary>
    internal async Task<BrowserConn> Connect(int? tab, bool own, Action<BrowserConn, string, JsonObject> onEvent)
    {
        var r = tab == null ? await OpenTab().ConfigureAwait(false) : await Ask("attach", new JsonObject { ["tab"] = tab, ["own"] = own }).ConfigureAwait(false);
        int n = r!["tab"]!.GetValue<int>();
        var c = new BrowserConn(n.ToString(), CancellationToken.None, onEvent, via: msg => Send(new JsonObject { ["tab"] = n, ["cdp"] = msg }))
        {
            Frame = r["frame"]?.GetValue<string>() ?? "",
        };
        lock (_tabs) _tabs[n] = c;
        return c;
    }

    internal void Forget(BrowserConn c) { lock (_tabs) if (int.TryParse(c.Id, out var n) && _tabs.TryGetValue(n, out var now) && now == c) _tabs.Remove(n); }

    internal void Join(EverydayHost h) { lock (Gate) _hosts.Add(h); }
    internal void Part(EverydayHost h) { lock (Gate) _hosts.Remove(h); }

    // ---------------------------------------------------------------- for the phone

    private static string Cut(string? s, int most) => s == null ? "" : s.Length > most ? s[..most] : s;

    /// <summary>"pc-tabs": the tabs that are open in each browser, the last used ones first.</summary>
    public static async Task<JsonObject> TabsAsync()
    {
        var browsers = new JsonArray();
        foreach (var b in Connected)
        {
            JsonArray tabs = new();
            try
            {
                foreach (var t in (await b.Ask("tabs").ConfigureAwait(false) as JsonArray ?? new()).OfType<JsonObject>()
                    .OrderByDescending(x => x["at"]?.GetValue<double>() ?? 0).Take(300))
                    tabs.Add(new JsonObject
                    {
                        ["tab"] = t["tab"]!.GetValue<int>(), ["title"] = Cut(t["title"]?.GetValue<string>(), 200),
                        ["url"] = Cut(t["url"]?.GetValue<string>(), 2000), ["active"] = t["active"]?.GetValue<bool>() == true,
                    });
            }
            catch (Exception ex) { Log.Write("extension tabs: " + ex.Message); continue; }
            browsers.Add(new JsonObject { ["id"] = b.Id, ["name"] = b.Name, ["tabs"] = tabs });
        }
        return new JsonObject { ["ok"] = true, ["items"] = browsers, ["ready"] = IsPrepared };
    }

    /// <summary>The address of the tab that is seen in the window with this title, or null when it isn't certain which one it is.</summary>
    public static async Task<string?> AddressIn(string windowTitle)
    {
        var found = new HashSet<string>();
        windowTitle = windowTitle.TrimStart('\u200e', '\u200f', '\u202a', '\u202b', '\u2068', '\u2067'); // a Hebrew browser puts one before the title
        foreach (var b in Connected)
            try
            {
                foreach (var t in (await b.Ask("tabs").ConfigureAwait(false) as JsonArray ?? new()).OfType<JsonObject>())
                    if (t["active"]?.GetValue<bool>() == true && t["title"]?.GetValue<string>() is { Length: > 0 } title
                        && windowTitle.StartsWith(title, StringComparison.Ordinal)) found.Add(t["url"]!.GetValue<string>());
            }
            catch (Exception ex) { Log.Write("extension address: " + ex.Message); }
        return found.Count == 1 ? found.First() : null;
    }

    /// <summary>
    /// A phone's view of this browser. <paramref name="tab"/>: a tab that is open in it, as it is, or (<paramref name="copy"/>) its page
    /// again, in the background. Without one: a new tab.
    /// </summary>
    internal static async Task<RemoteBrowser> ViewAsync(string id, int? tab, bool copy, string home, int vw, int vh, bool touch, bool ui, SiteChoices sites, bool live, bool ask = false)
    {
        var b = Connected.FirstOrDefault(x => x.Id == id) ?? throw new RemoteException("gone", "הדפדפן הזה לא פתוח עכשיו במחשב, או שהתוסף של גשר בלוטוס כבוי בו");
        string? first = null;
        if (tab != null && copy)
        {
            var all = await b.Ask("tabs").ConfigureAwait(false) as JsonArray ?? new();
            first = all.OfType<JsonObject>().FirstOrDefault(x => x["tab"]?.GetValue<int>() == tab)?["url"]?.GetValue<string>()
                ?? throw new RemoteException("notfound", "הכרטיסייה הזו כבר נסגרה במחשב");
        }
        var host = new EverydayHost(b, copy ? null : tab);
        return await RemoteBrowser.StartIn(host, home, vw, vh, touch, withTabs: true, ui, sites, live, first, copy ? null : tab?.ToString(), ask).ConfigureAwait(false);
    }
}

/// <summary>The tabs that one phone has in the everyday browser: new ones, in a window that nobody sees, and ones that it borrowed from the user.</summary>
internal sealed class EverydayHost : TabHost
{
    private readonly EverydayBrowser _b;
    private readonly object _gate = new();
    private readonly Dictionary<string, BrowserConn> _conns = new();
    private readonly HashSet<string> _borrowed = new();
    private readonly List<Action<string, JsonObject>> _listeners = new();
    private volatile bool _over;

    public EverydayHost(EverydayBrowser b, int? borrow)
    {
        _b = b;
        if (borrow != null) _borrowed.Add(borrow.Value.ToString());
        b.Join(this);
    }

    public override string Kind => _b.Kind;
    public override bool Alive => _b.Alive && !_over;
    public override event Action? Ended;
    /// <summary>What is downloaded here is the user's own browser's business, and goes where it always does.</summary>
    internal override event Action<BrowserHost.Download>? DownloadChanged { add { } remove { } }

    internal override Task<BrowserConn> CreateTab(int w, int h, Action<BrowserConn, string, JsonObject> onEvent) => Keep(_b.Connect(null, true, onEvent));
    internal override Task<BrowserConn> Attach(string id, Action<BrowserConn, string, JsonObject> onEvent) => Keep(_b.Connect(int.Parse(id), !IsBorrowed(id), onEvent));

    private async Task<BrowserConn> Keep(Task<BrowserConn> opening)
    {
        var c = await opening.ConfigureAwait(false);
        lock (_gate) _conns[c.Id] = c;
        return c;
    }

    internal override void Identify(BrowserConn c, bool phone) => c.Fire("Emulation.setUserAgentOverride", Identity(_b.UserAgent, phone));

    // Its window is hidden, or it is the user's: nothing comes to the front on the computer. The extension has it drawn anyway.
    internal override void Front(BrowserConn c) { }

    internal override bool HasTab(string frame) { lock (_gate) return _conns.Values.Any(c => c.Frame == frame); }
    internal override bool IsBorrowed(string id) { lock (_gate) return _borrowed.Contains(id); }

    internal override bool Lend(string id)
    {
        if (!int.TryParse(id, out _)) return false;
        // One that was opened for the phone is never the user's: it closes with the phone.
        lock (_gate) if (!_conns.ContainsKey(id)) _borrowed.Add(id);
        return true;
    }

    internal override void CloseTarget(string id)
    {
        bool given = IsBorrowed(id);
        _b.Tell(given ? "detach" : "close", int.Parse(id));
        // The tab stays, but not for the phone.
        if (given) Say("Target.targetDestroyed", new JsonObject { ["targetId"] = id });
    }

    internal override void Steer(string id, string? url)
    {
        // Never a file of this computer.
        if (url == null || Uri.TryCreate(url, UriKind.Absolute, out var u) && u.Scheme is "http" or "https") _b.Tell("go", int.Parse(id), url);
    }

    internal override void Forget(BrowserConn c)
    {
        lock (_gate) _conns.Remove(c.Id);
        _b.Forget(c);
    }

    internal override void RememberClosed(string url, string title) { } // the browser itself does

    internal override void Listen(Action<string, JsonObject> on) { lock (_gate) _listeners.Add(on); }

    internal override void Unlisten(Action<string, JsonObject> on)
    {
        lock (_gate) _listeners.Remove(on);
        _b.Part(this); // nobody is here any more
    }

    /// <summary>The browser itself stays open. Whoever leaves closes its own tabs.</summary>
    public override bool Leave()
    {
        _over = true;
        return false;
    }

    private void Say(string method, JsonObject p)
    {
        Action<string, JsonObject>[] all;
        lock (_gate) all = _listeners.ToArray();
        foreach (var on in all)
            try { on(method, p); }
            catch (Exception ex) { Log.Write("browser event: " + ex.Message); }
    }

    /// <summary>News about a tab, from the extension. Told the way the browser's control interface tells it.</summary>
    internal void On(JsonObject o)
    {
        var id = o["tab"]!.GetValue<int>().ToString();
        bool known;
        lock (_gate) known = _conns.ContainsKey(id);
        var info = new JsonObject
        {
            ["type"] = "page", ["targetId"] = id, ["url"] = o["url"]?.GetValue<string>() ?? "", ["title"] = o["title"]?.GetValue<string>() ?? "",
        };
        switch (o["ev"]?.GetValue<string>())
        {
            case "created":
                var opener = o["opener"]!.GetValue<int>().ToString();
                lock (_gate)
                {
                    if (!_conns.ContainsKey(opener)) return;
                    // Maybe the user opened it, and not the phone: it isn't closed either.
                    if (_borrowed.Contains(opener)) _borrowed.Add(id);
                }
                info["openerId"] = opener;
                Say("Target.targetCreated", new JsonObject { ["targetInfo"] = info });
                break;
            case "updated" when known:
                Say("Target.targetInfoChanged", new JsonObject { ["targetInfo"] = info });
                break;
            case "removed" when known:
                Say("Target.targetDestroyed", new JsonObject { ["targetId"] = id });
                break;
            case "away" when known:
                Log.Write("extension: at a page that can't be shown");
                Say("Tab.away", new JsonObject { ["targetId"] = id });
                break;
            case "home" when known:
                Log.Write("extension: shown again");
                lock (_gate) if (_conns.TryGetValue(id, out var c) && o["frame"]?.GetValue<string>() is { } frame) c.Frame = frame;
                Say("Tab.home", new JsonObject { ["targetId"] = id });
                break;
            case "detached" when known && !_over:
                Log.Write($"extension: stopped in the browser ({o["why"]?.GetValue<string>()})");
                Say("Tab.stopped", new JsonObject());
                End();
                break;
        }
    }

    /// <summary>The browser was closed, or the user stopped it there.</summary>
    internal void End()
    {
        if (_over) return;
        _over = true;
        Ended?.Invoke();
    }
}
