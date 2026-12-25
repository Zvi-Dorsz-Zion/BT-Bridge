using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using BtBridge.Core;

/// <summary>
/// The separate browser's page as a live copy (PROTOCOL.md section 7, "live"), as a phone gets it: the real program on one side
/// (Bridge, ScreenSource, LiveSender), and a small phone on the other that unpacks the messages and answers them.
/// </summary>
static class LiveTests
{
    /// <summary>What a phone does with the stream, without drawing it.</summary>
    private sealed class Phone : IStreamSink, IRequestHandler
    {
        public Session Session = null!;
        public uint Id;
        /// <summary>Everything of the page since it began, as text; and the number of the message that began it.</summary>
        public string Page = "";
        public long Shot;
        public int Begins, Batches, Pictures;
        public readonly List<JsonObject> News = new();
        public readonly Dictionary<long, (JsonObject Head, byte[] Body)> Files = new();
        private readonly Dictionary<long, MemoryStream> _parts = new();
        private readonly MemoryStream _message = new();
        private MemoryStream _packed = new();
        private int _req;

        public Task<JsonObject?> HandleAsync(Session s, uint id, JsonObject req) => Task.FromResult<JsonObject?>(null);
        public void OnEvent(Session s, JsonObject ev) { if (ev["ev"]?.GetValue<string>() == "screen-info") lock (News) News.Add((JsonObject)ev.DeepClone()); }
        public JsonNode? Last(string what) { lock (News) return News.LastOrDefault(o => o[what] != null)?[what]; }
        public void OnEnd(JsonObject end) { }
        public void OnFail(string why) { }

        public void OnData(ReadOnlySpan<byte> d)
        {
            if ((d[0] & 1) != 0) _message.SetLength(0);
            _message.Write(d[1..]);
            if ((d[0] & 2) == 0) return;
            var m = _message.ToArray();
            long seq = BinaryPrimitives.ReadUInt32BigEndian(m.AsSpan(1));
            lock (News)
                switch (m[0])
                {
                    case 1: Pictures++; break;
                    case 2 when m.Length > 6:
                        if ((m[5] & 1) != 0) { _packed = new MemoryStream(); Shot = seq; Begins++; }
                        _packed.Seek(0, SeekOrigin.End);
                        _packed.Write(m, 6, m.Length - 6);
                        var all = new MemoryStream();
                        using (var z = new DeflateStream(new MemoryStream(_packed.ToArray()), CompressionMode.Decompress)) z.CopyTo(all);
                        Page = Encoding.UTF8.GetString(all.ToArray());
                        Batches++;
                        break;
                    case 3:
                        long req = BinaryPrimitives.ReadUInt32BigEndian(m.AsSpan(5));
                        if (!_parts.TryGetValue(req, out var f)) _parts[req] = f = new MemoryStream();
                        f.Write(m, 10, m.Length - 10);
                        if ((m[9] & 2) == 0) break;
                        var got = f.ToArray();
                        int n = BinaryPrimitives.ReadUInt16BigEndian(got);
                        Files[req] = ((JsonObject)JsonNode.Parse(Encoding.UTF8.GetString(got, 2, n))!, got[(2 + n)..]);
                        break;
                }
            Task.Run(() => Session.SendEvent(new JsonObject { ["ev"] = "screen-ack", ["id"] = Id, ["seq"] = seq }));
        }

        public void Input(string t, Action<JsonObject>? more = null)
        {
            var o = new JsonObject { ["ev"] = "input", ["id"] = Id, ["t"] = t };
            more?.Invoke(o);
            Session.SendEvent(o);
        }

        /// <summary>The number of the element with this id="…" in the page that is shown now, or 0.</summary>
        public long Node(string id)
        {
            string page;
            lock (News) page = Page;
            var m = System.Text.RegularExpressions.Regex.Match(page, "\"attributes\":\\{[^{}]*\"id\":\"" + id + "\"[^{}]*\\}");
            if (!m.Success) return 0;
            // The number stands after the children, at the end of the same element.
            int depth = 0;
            bool text = false;
            for (int i = m.Index + m.Length; i < page.Length; i++)
            {
                char c = page[i];
                if (text) { if (c == '\\') i++; else if (c == '"') text = false; continue; }
                if (depth == 0 && string.CompareOrdinal(page, i, "\"id\":", 0, 5) == 0) return long.Parse(new string(page.Skip(i + 5).TakeWhile(char.IsDigit).ToArray()));
                if (c == '"') text = true;
                else if (c is '[' or '{') depth++;
                else if (c is ']' or '}' && --depth < 0) return 0;
            }
            return 0;
        }

        public void Tap(string id) => Input("node-tap", o => { o["d"] = Shot; o["n"] = Node(id); o["box"] = 0; o["fx"] = .5; o["fy"] = .5; });

        public (int Status, string Text) File(string url)
        {
            long req = Interlocked.Increment(ref _req);
            Input("file", o => { o["d"] = Shot; o["req"] = req; o["url"] = url; });
            for (int i = 0; i < 80; i++)
            {
                lock (News) if (Files.TryGetValue(req, out var f))
                {
                    using var z = f.Head["z"]?.GetValue<bool>() == true ? (Stream)new DeflateStream(new MemoryStream(f.Body), CompressionMode.Decompress) : new MemoryStream(f.Body);
                    return (f.Head["st"]!.GetValue<int>(), new StreamReader(z).ReadToEnd());
                }
                Thread.Sleep(100);
            }
            return (0, "no answer");
        }
    }

    private static HandshakeResult Peer(string name) =>
        new(null!, new byte[32], name, "android", name, new byte[65], "0.8.0", new HashSet<string>(Handshake.Caps));

    /// <summary>Two ends of one connection on this computer, as after a handshake. Returns the computer's.</summary>
    private static async Task<Session> Connect(Phone p, Bridge bridge)
    {
        var l = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        l.Start();
        var mine = new System.Net.Sockets.TcpClient();
        var accept = l.AcceptTcpClientAsync();
        await mine.ConnectAsync(System.Net.IPAddress.Loopback, ((System.Net.IPEndPoint)l.LocalEndpoint).Port);
        var theirs = await accept;
        l.Stop();
        byte[] k1 = RandomNumberGenerator.GetBytes(32), k2 = RandomNumberGenerator.GetBytes(32);
        var pc = new Session(Peer("phone"), "", false, bridge);
        p.Session = new Session(Peer("computer"), "", true, p);
        pc.Attach(new Link(true, theirs.GetStream(), theirs, new RecordCodec(k1, k2)));
        p.Session.Attach(new Link(true, mine.GetStream(), mine, new RecordCodec(k2, k1)));
        return pc;
    }

    public static async Task<int> Run(string prefer)
    {
        const string head = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><style>body{margin:0}</style>";
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        string at = $"http://127.0.0.1:{((System.Net.IPEndPoint)site.LocalEndpoint).Port}";
        _ = AppTests.Serve(site, req => (req.Split(' ').ElementAtOrDefault(1) ?? "/") switch
        {
            "/form" => AppTests.Page(head + "<title>form</title><link rel=stylesheet href=/a.css><button id=b onclick=\"out.textContent='pressed'\">x</button><p id=out>שלום</p>"
                + "<input id=i oninput=\"out.textContent='typed '+this.value\"><input type=password id=pw value=SECRET77><input type=hidden value=SECRET88>"
                + "<a id=l target=_blank href=/film>film</a><div style='height:3000px'></div>"),
            "/film" => AppTests.Page(head + "<title>film</title><video id=v controls style='display:block;width:400px;height:350px'></video><p id=film>x"),
            "/a.css" => "HTTP/1.1 200 OK\r\nContent-Type: text/css\r\nContent-Length: 25\r\nConnection: close\r\n\r\n#out{font-family:my-font}",
            "/a.pdf" => "HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\nContent-Length: 9\r\nConnection: close\r\n\r\n%PDF-1.4\n",
            _ => AppTests.Page(head + "<title>first</title><p id=first>first"),
        });

        // A folder of its own: never the settings of the program that is installed here.
        var was = Log.Dir;
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-live-test");
        Directory.CreateDirectory(Log.Dir);
        var bridge = new Bridge();
        bridge.Settings.Browser = prefer;
        bridge.Settings.BrowserHome = at + "/";
        bridge.Settings.DownloadDir = Path.Combine(Log.Dir, "inbox");

        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static bool Wait(Func<bool> f, int tenths = 100) { for (int i = 0; i < tenths && !f(); i++) Thread.Sleep(100); return f(); }

        var p = new Phone();
        var pc = await Connect(p, bridge);
        async Task<JsonObject> Open(bool live)
        {
            p.Id = p.Session.NewId();
            p.Session.ExpectStream(p.Id, p, sticky: false);
            var req = new JsonObject { ["op"] = "screen-open", ["browser"] = true, ["vw"] = 400, ["vh"] = 700, ["ui"] = true, ["touch"] = true, ["tabs"] = true };
            if (live) req["live"] = true;
            return await p.Session.RequestAsync(req, id: p.Id, timeoutSec: 100);
        }
        string Page() { lock (p.News) return p.Page; }
        JsonNode? Live(string what) => p.Last("live")?[what];
        void Go(string path) => p.Input("navigate", o => o["url"] = at + path);

        try
        {
            var r = await Open(live: true);
            // At once, as when a link from another app opens the browser.
            Go("/form");
            Check("LIVE-OPEN", r["live"]?.GetValue<bool>() == true);
            Check("LIVE-ADDRESS-AT-ONCE", Wait(() => Page().Contains("שלום")), Page()[..Math.Min(200, Page().Length)]);
            var first = (JsonNode.Parse(Page().Split("][")[0].TrimEnd(']') + "]") as JsonArray)!;
            Check("LIVE-BEGINS-WHOLE", first[0]!["type"]!.GetValue<int>() == 4 && first[1]!["type"]!.GetValue<int>() == 2);
            Check("LIVE-NO-PICTURES", p.Pictures == 0, p.Pictures.ToString());
            Check("LIVE-NO-SECRETS", !Page().Contains("SECRET"));

            p.Tap("b");
            Check("LIVE-TAP", Wait(() => Page().Contains("pressed")), "node " + p.Node("b"));
            lock (p.News) p.News.RemoveAll(o => o["edit"] != null);
            p.Tap("i");
            Check("LIVE-FIELD", Wait(() => p.Last("edit")?.GetValue<string>() == "text"));
            p.Input("text", o => o["s"] = "אבג");
            Check("LIVE-TYPE", Wait(() => Page().Contains("typed אבג")));
            var css = p.File(at + "/a.css");
            Check("LIVE-FILE", css == (200, "#out{font-family:my-font}"), css.ToString());
            Check("LIVE-FILE-NOT-OF-THE-PAGE", p.File(at + "/form").Status == 404 && p.File("file:///C:/Windows/win.ini").Status == 404);

            int begins = p.Begins;
            p.Input("live", o => o["on"] = false);
            Check("LIVE-TO-PICTURE", Wait(() => p.Pictures > 0 && Live("on")?.GetValue<bool>() == false));
            p.Input("live", o => o["on"] = true);
            Check("LIVE-BACK", Wait(() => p.Begins > begins && Page().Contains("typed אבג") && Live("on")?.GetValue<bool>() == true));

            // The phone shows a tab of its own meanwhile.
            p.Input("rest", o => o["on"] = true);
            Thread.Sleep(600);
            var (batches, pictures) = (p.Batches, p.Pictures);
            await ScreenSource.BrowserOf(pc)!.Eval("(document.body.append('MEANWHILE'),1)");
            Thread.Sleep(1500);
            Check("LIVE-REST", p.Batches == batches && p.Pictures == pictures);
            p.Input("rest", o => o["on"] = false);
            Check("LIVE-REST-OVER", Wait(() => Page().Contains("MEANWHILE")));

            // A link to a new tab, with a film in it.
            p.Tap("l");
            Check("LIVE-TAB", Wait(() => p.Node("film") > 0 && (p.Last("tabs") as JsonArray)?.Count == 2));
            string Address() { lock (p.News) return p.News.LastOrDefault(o => o["url"] != null)?["url"]!.GetValue<string>() ?? ""; }
            Check("LIVE-TAB-ADDRESS", Wait(() => Address() == at + "/film" && (p.Last("tabs") as JsonArray)!.Any(t => t!["url"]!.GetValue<string>() == at + "/film" && t["active"]!.GetValue<bool>())), Address() + " " + p.Last("tabs")?.ToJsonString());
            Check("LIVE-FILM", Wait(() => Live("video")?.GetValue<double>() is > .4 and < .6), Live("video")?.ToString() ?? "none");
            Go("/a.pdf");
            Check("LIVE-PDF", Wait(() => Live("why")?.GetValue<string>() == "page" && Live("on")?.GetValue<bool>() == false), p.Last("live")?.ToJsonString() ?? "");
            Go("/form");
            Check("LIVE-AFTER-PDF", Wait(() => Live("on")?.GetValue<bool>() == true && Page().Contains("שלום")));
            p.Session.Cancel(p.Id);
            Check("LIVE-CLOSED", Wait(() => ScreenSource.Count == 0));

            // A phone that can't draw it: pictures, as before 0.8.
            (p.Pictures, p.Batches) = (0, 0);
            lock (p.News) p.News.Clear();
            r = await Open(live: false);
            Check("LIVE-NOT-ASKED", r["live"] == null && Wait(() => p.Pictures > 0) && p.Batches == 0 && p.Last("live") == null);
            pictures = -1;
            p.Input("rest", o => o["on"] = true);
            Thread.Sleep(600);
            pictures = p.Pictures;
            await ScreenSource.BrowserOf(pc)!.Eval("(document.body.style.background='red',1)");
            Thread.Sleep(1500);
            Check("LIVE-REST-PICTURE", p.Pictures == pictures, $"{pictures} {p.Pictures}");
            p.Input("rest", o => o["on"] = false);
            Check("LIVE-REST-PICTURE-OVER", Wait(() => p.Pictures > pictures));
        }
        catch (Exception ex) { Check("LIVE", false, ex.ToString()); }
        finally
        {
            p.Session.Close();
            pc.Close();
            site.Stop();
            Log.Dir = was;
        }
        BrowserHost.WaitClosed(TimeSpan.FromSeconds(15));
        return fails;
    }

    /// <summary>
    /// The user's everyday browser, with the extension: a real one with a window, on a profile of the test. Only when it is asked for
    /// by name, because a window opens on the computer (outside the screen).
    /// </summary>
    public static async Task<int> Everyday(string prefer)
    {
        const string head = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><script>document.title='t'+String(Math.random()).slice(2,12)</script>";
        var site = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        site.Start();
        string at = $"http://127.0.0.1:{((System.Net.IPEndPoint)site.LocalEndpoint).Port}";
        _ = AppTests.Serve(site, req => (req.Split(' ').ElementAtOrDefault(1) ?? "/") switch
        {
            "/form" => AppTests.Page(head + "<button id=b onclick=\"out.textContent='pressed '+event.isTrusted\">x</button><p id=out>שלום</p>"
                + "<input id=i oninput=\"out.textContent='typed '+this.value\"><p id=n></p><script>let k=0;const f=()=>{if(++k%30==0)n.textContent='frame'+k;requestAnimationFrame(f)};f()</script>"
                + "<a id=l target=_blank href=/second>second</a>"),
            _ => AppTests.Page(head + "<p id=second>second page"),
        });
        var (wasLog, wasFolder) = (Log.Dir, EverydayBrowser.Folder);
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-live-test");
        EverydayBrowser.Folder = Path.Combine(Log.Dir, "extension");
        var bridge = new Bridge();
        bridge.Settings.BrowserHome = at + "/";

        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static bool Wait(Func<bool> f, int tenths = 80) { for (int i = 0; i < tenths && !f(); i++) Thread.Sleep(100); return f(); }

        EverydayBrowser.Prepare();
        var toBrowser = new System.IO.Pipes.AnonymousPipeServerStream(System.IO.Pipes.PipeDirection.Out, HandleInheritability.Inheritable);
        var fromBrowser = new System.IO.Pipes.AnonymousPipeServerStream(System.IO.Pipes.PipeDirection.In, HandleInheritability.Inheritable);
        // A new one each time: a browser keeps running the extension that it knows for as long as the version is the same.
        var profile = Path.Combine(Path.GetTempPath(), "btb-test-profile everyday " + prefer);
        if (Directory.Exists(profile)) Directory.Delete(profile, true);
        var psi = new System.Diagnostics.ProcessStartInfo(BrowserHost.FindBrowser(prefer)!) { UseShellExecute = false };
        foreach (var x in new[] { "--user-data-dir=" + profile, "--no-first-run", "--no-default-browser-check",
            "--window-position=-3000,-3000", "--window-size=900,700", "--enable-unsafe-extension-debugging", "--remote-debugging-pipe",
            $"--remote-debugging-io-pipes={toBrowser.GetClientHandleAsString()},{fromBrowser.GetClientHandleAsString()}", at + "/form" }) psi.ArgumentList.Add(x);
        var proc = System.Diagnostics.Process.Start(psi)!;
        void Say(string json) { toBrowser.Write(Encoding.UTF8.GetBytes(json + "\0")); toBrowser.Flush(); }
        var answers = new StringBuilder();
        _ = Task.Run(() => { var b = new byte[65536]; try { for (int n; (n = fromBrowser.Read(b)) > 0;) lock (answers) answers.Append(Encoding.UTF8.GetString(b, 0, n)); } catch { } });

        // What the user does in the browser itself: not through the extension.
        int asked = 100;
        JsonObject? Browser(string method, JsonObject args, string? session = null)
        {
            int id = ++asked;
            var o = new JsonObject { ["id"] = id, ["method"] = method, ["params"] = args };
            if (session != null) o["sessionId"] = session;
            Say(o.ToJsonString());
            JsonObject? Answer()
            {
                string all;
                lock (answers) all = answers.ToString();
                return all.Split('\0').SkipLast(1).Where(x => x.StartsWith($"{{\"id\":{id},")).Select(x => JsonNode.Parse(x) as JsonObject).FirstOrDefault();
            }
            Wait(() => Answer() != null);
            return Answer()?["result"] as JsonObject;
        }

        var p = new Phone();
        var pc = await Connect(p, bridge);
        string Page() { lock (p.News) return p.Page; }
        bool Away() => p.Last("page")?["away"]?.GetValue<bool>() == true;
        async Task<JsonArray> Tabs() => (await p.Session.RequestAsync(new JsonObject { ["op"] = "pc-tabs" }))["items"]!.AsArray();
        async Task<JsonObject> Open(int tab, bool copy)
        {
            lock (p.News) { p.News.Clear(); p.Page = ""; }
            p.Id = p.Session.NewId();
            p.Session.ExpectStream(p.Id, p, sticky: false);
            return await p.Session.RequestAsync(new JsonObject { ["op"] = "screen-open", ["browser"] = true, ["vw"] = 400, ["vh"] = 700, ["ui"] = true, ["touch"] = true,
                ["tabs"] = true, ["live"] = true, ["pc"] = prefer, ["tab"] = tab, ["copy"] = copy }, id: p.Id, timeoutSec: 40);
        }
        bool Typed(string s) { p.Tap("i"); Wait(() => p.Last("edit")?.GetValue<string>() == "text"); p.Input("text", o => o["s"] = s); return Wait(() => Page().Contains("typed " + s)); }
        bool Moves() { int Frames() => System.Text.RegularExpressions.Regex.Matches(Page(), "frame").Count; int n = Frames(); return Wait(() => Frames() > n + 2, 50); }
        try
        {
            // A page of a site can't get in.
            using (var stranger = new System.Net.WebSockets.ClientWebSocket())
            {
                stranger.Options.SetRequestHeader("Origin", "https://example.com");
                int port = JsonNode.Parse(File.ReadAllText(Path.Combine(EverydayBrowser.Folder, "config.json")))!["port"]!.GetValue<int>();
                bool inside = false;
                try { await stranger.ConnectAsync(new Uri($"ws://127.0.0.1:{port}/"), new CancellationTokenSource(3000).Token); inside = true; } catch { }
                Check("PC-STRANGER", !inside);
            }
            Thread.Sleep(1500);
            Say(new JsonObject { ["id"] = 1, ["method"] = "Extensions.loadUnpacked", ["params"] = new JsonObject { ["path"] = EverydayBrowser.Folder } }.ToJsonString());
            bool connected = Wait(() => EverydayBrowser.Connected.Count > 0, 200);
            lock (answers) Check("PC-CONNECTED", connected, answers.ToString());
            if (!connected) return fails;

            var tabs = (await Tabs())[0]!["tabs"]!.AsArray();
            var mine = tabs.First(t => t!["url"]!.GetValue<string>() == at + "/form")!;
            int tab = mine["tab"]!.GetValue<int>();
            string title = mine["title"]!.GetValue<string>();

            // The tab itself, as it is.
            var r = await Open(tab, copy: false);
            Check("PC-SAME", r["live"]?.GetValue<bool>() == true && Wait(() => Page().Contains("שלום") && p.Last("title")?.GetValue<string>() == title), p.Last("title") + " " + title);
            p.Tap("b");
            Check("PC-SAME-TAP", Wait(() => Page().Contains("pressed true")));
            Check("PC-SAME-TYPE", Typed("אבג"));
            p.Session.Cancel(p.Id);
            Check("PC-SAME-CLOSED", Wait(() => ScreenSource.Count == 0));
            Thread.Sleep(1000);
            tabs = (await Tabs())[0]!["tabs"]!.AsArray();
            Check("PC-SAME-STAYS", tabs.Any(t => t!["tab"]!.GetValue<int>() == tab && t["title"]!.GetValue<string>() == title), tabs.ToJsonString());
            await Open(tab, copy: false);
            Check("PC-SAME-AGAIN", Wait(() => Page().Contains("typed אבג")));

            // The user goes on to other pages on the computer, and the phone follows.
            var target = (Browser("Target.getTargets", new JsonObject())?["targetInfos"] as JsonArray)?.OfType<JsonObject>()
                .FirstOrDefault(x => x["type"]?.GetValue<string>() == "page" && x["url"]?.GetValue<string>() == at + "/form")?["targetId"]?.GetValue<string>();
            var user = Browser("Target.attachToTarget", new JsonObject { ["targetId"] = target, ["flatten"] = true })?["sessionId"]?.GetValue<string>();
            Check("PC-USER", user != null);
            void Go(string url) => Browser("Page.navigate", new JsonObject { ["url"] = url }, user);
            Go(at.Replace("127.0.0.1", "localhost") + "/second");
            Check("PC-SAME-GO", Wait(() => p.Node("second") > 0) && !Away());
            // A page that an extension may not touch, and an ordinary one after it.
            Go("chrome://version/");
            Check("PC-AWAY", Wait(Away), p.Last("page")?.ToJsonString() ?? "");
            Go(at + "/form");
            Check("PC-HOME", Wait(() => !Away() && Page().Contains("שלום") && p.Node("b") > 0), p.Last("page")?.ToJsonString() ?? "");
            p.Tap("b");
            Check("PC-HOME-TAP", Wait(() => Page().Contains("pressed true")));
            Check("PC-HOME-TYPE", Typed("זחט"));
            // From the phone, both ways out of such a page.
            Go("chrome://version/");
            Wait(Away);
            int shots = p.Begins;
            p.Input("back");
            Check("PC-AWAY-BACK", Wait(() => !Away() && p.Begins > shots && p.Node("b") > 0), p.Last("page")?.ToJsonString() ?? "");
            Go("chrome://version/");
            Wait(Away);
            shots = p.Begins;
            p.Input("navigate", o => o["url"] = at + "/form");
            Check("PC-AWAY-ADDRESS", Wait(() => !Away() && p.Begins > shots && Page().Contains("שלום") && p.Node("b") > 0), p.Last("page")?.ToJsonString() ?? "");
            // Left while it is away: it isn't closed either, and can be opened again.
            Go("chrome://version/");
            Wait(Away);
            p.Session.Cancel(p.Id);
            Wait(() => ScreenSource.Count == 0);
            Go(at + "/form");
            Thread.Sleep(1500);
            title = (await Tabs())[0]!["tabs"]!.AsArray().FirstOrDefault(t => t!["tab"]!.GetValue<int>() == tab)?["title"]?.GetValue<string>() ?? "";
            Check("PC-AWAY-LEFT", title.Length > 1);
            await Open(tab, copy: false);
            Check("PC-AWAY-AGAIN", Wait(() => Page().Contains("שלום") && p.Last("title")?.GetValue<string>() == title));

            // Another tab of the user's, beside this one, in the same view.
            var made = Browser("Target.createTarget", new JsonObject { ["url"] = at + "/second" })?["targetId"]?.GetValue<string>();
            int other = 0;
            for (int i = 0; i < 30 && other == 0; i++, Thread.Sleep(200))
                other = (await Tabs())[0]!["tabs"]!.AsArray().FirstOrDefault(t => t!["url"]!.GetValue<string>() == at + "/second")?["tab"]?.GetValue<int>() ?? 0;
            string Shown() => (p.Last("tabs") as JsonArray)?.FirstOrDefault(t => t!["active"]!.GetValue<bool>())?["id"]?.GetValue<string>() ?? "";
            p.Input("tab-take", o => o["tab"] = other.ToString());
            Check("PC-TAKE", Wait(() => Shown() == other.ToString() && (p.Last("tabs") as JsonArray)?.Count == 2 && p.Node("second") > 0), p.Last("tabs")?.ToJsonString() ?? "");
            p.Input("tab-take", o => o["tab"] = tab.ToString());
            Check("PC-TAKE-BACK", Wait(() => Shown() == tab.ToString() && p.Node("b") > 0) && (p.Last("tabs") as JsonArray)?.Count == 2);
            p.Input("tab-close", o => o["tab"] = other.ToString());
            Wait(() => (p.Last("tabs") as JsonArray)?.Count == 1);
            Thread.Sleep(500);
            Check("PC-TAKE-STAYS", (await Tabs())[0]!["tabs"]!.AsArray().Any(t => t!["tab"]!.GetValue<int>() == other));
            p.Input("tab-take", o => o["tab"] = other.ToString());
            Check("PC-TAKE-AGAIN", Wait(() => Shown() == other.ToString()));
            p.Input("tab-close", o => o["tab"] = other.ToString());
            Wait(() => (p.Last("tabs") as JsonArray)?.Count == 1);
            Browser("Target.closeTarget", new JsonObject { ["targetId"] = made });
            Thread.Sleep(500);
            p.Input("tab-take", o => o["tab"] = other.ToString());
            Check("PC-TAKE-GONE", Wait(() => p.Last("untaken") != null) && Shown() == tab.ToString());
            p.Session.Cancel(p.Id);
            Wait(() => ScreenSource.Count == 0);

            // Its page again, in the background.
            await Open(tab, copy: true);
            Check("PC-COPY", Wait(() => Page().Contains("שלום") && p.Last("title")?.GetValue<string>() is { Length: > 1 } x && x != title && x[0] == 't'), p.Last("title")?.ToString() ?? "");
            Check("PC-COPY-DRAWN", Moves());
            p.Tap("b");
            Check("PC-COPY-TAP", Wait(() => Page().Contains("pressed true")));
            Check("PC-COPY-TYPE", Typed("דהו"));
            var hidden = p.Last("title")!.GetValue<string>();
            // Open, but nobody sees it: not on the screen, and not in the list of programs.
            var where = new List<string>();
            Native.EnumWindows((h, _) => { if (Native.Title(h).Contains(hidden)) { Native.GetWindowRect(h, out var a); where.Add($"{a.Left},{a.Top} min={Native.IsIconic(h)}"); } return true; }, IntPtr.Zero);
            Check("PC-COPY-UNSEEN", where.Count == 1 && where[0] == "-20000,-20000 min=False" && !AppWindows.List().Any(w => w!["title"]!.GetValue<string>().Contains(hidden)), string.Join(" ", where));
            p.Input("live", o => o["on"] = false);
            Check("PC-COPY-PICTURE", Wait(() => p.Pictures > 0));
            int begins = p.Begins;
            p.Input("live", o => o["on"] = true);
            Wait(() => p.Begins > begins && Page().Contains("typed דהו"));
            p.Tap("l");
            Check("PC-COPY-LINK", Wait(() => p.Node("second") > 0 && (p.Last("tabs") as JsonArray)?.Count == 2), p.Last("tabs")?.ToJsonString() ?? "");
            p.Session.Cancel(p.Id);
            Thread.Sleep(2500);
            tabs = (await Tabs())[0]!["tabs"]!.AsArray();
            Check("PC-COPY-CLOSED", ScreenSource.Count == 0 && tabs.Count == 1 && !AppWindows.List().OfType<JsonObject>().Any(w => w["title"]!.GetValue<string>().Contains(hidden)), tabs.ToJsonString());
        }
        catch (Exception ex) { Check("PC", false, ex.ToString()); }
        finally
        {
            p.Session.Close();
            pc.Close();
            Say("{\"id\":9,\"method\":\"Browser.close\"}");
            if (!proc.WaitForExit(6000)) try { proc.Kill(true); } catch { }
            site.Stop();
            (Log.Dir, EverydayBrowser.Folder) = (wasLog, wasFolder);
        }
        return fails;
    }
}
