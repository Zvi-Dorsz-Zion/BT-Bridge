using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using BtBridge.Core;

/// <summary>
/// "appstest [edge|chrome]": apps through the bridge (PROTOCOL.md section 12), with a small phone on the other side: the channel,
/// plain requests, following a site, and what is refused. With a browser it also asks from inside a public site (example.com) and
/// opens the chat service without any account, on a test profile.
/// </summary>
static class AppsTests
{
    private sealed class Phone : IRequestHandler
    {
        public Task<JsonObject?> HandleAsync(Session s, uint id, JsonObject req) => Task.FromResult<JsonObject?>(null);
        public void OnEvent(Session s, JsonObject ev) { }
    }

    private sealed class Sink : IStreamSink
    {
        public readonly MemoryStream All = new();
        public readonly TaskCompletionSource<string> Over = new();
        public void OnData(ReadOnlySpan<byte> d) => All.Write(d);
        public void OnEnd(JsonObject end) => Over.TrySetResult("");
        public void OnFail(string why) => Over.TrySetResult("failed: " + why);
    }

    private static HandshakeResult Peer(string name) =>
        new(null!, new byte[32], name, "android", name, new byte[65], "0.10.0", new HashSet<string>(Handshake.Caps));

    /// <summary>One more link between the two ends. Returns the computer's end of it.</summary>
    private static async Task<Link> Join(Session pc, Session phone, bool wifi)
    {
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        var mine = new TcpClient();
        var accept = l.AcceptTcpClientAsync();
        await mine.ConnectAsync(IPAddress.Loopback, ((IPEndPoint)l.LocalEndpoint).Port);
        var theirs = await accept;
        l.Stop();
        byte[] k1 = RandomNumberGenerator.GetBytes(32), k2 = RandomNumberGenerator.GetBytes(32);
        var at = new Link(wifi, theirs.GetStream(), theirs, new RecordCodec(k1, k2));
        pc.Attach(at);
        phone.Attach(new Link(wifi, mine.GetStream(), mine, new RecordCodec(k2, k1)));
        return at;
    }

    /// <summary>A computer and a small phone, joined by one link.</summary>
    internal static async Task<(Session Pc, Session Phone)> Pair(Bridge bridge)
    {
        Session pc = new(Peer("phone"), "", false, bridge), phone = new(Peer("computer"), "", true, new Phone());
        await Join(pc, phone, wifi: false);
        return (pc, phone);
    }

    private static uint _channel = 1000;

    /// <summary>Opens a service from the phone's side. What it sends is added to <paramref name="got"/>.</summary>
    internal static Task<AppChannel> OpenOn(Session phone, string svc, List<JsonObject> got, params string[] sites) => OpenOn(phone, svc, got, false, sites);

    /// <param name="background">The user lets the app work in the background.</param>
    internal static async Task<AppChannel> OpenOn(Session phone, string svc, List<JsonObject> got, bool background, params string[] sites)
    {
        uint ch = ++_channel;
        var c = phone.Apps.Add(ch, "test", "test", new HashSet<string>());
        c.OnMessage = m => { lock (got) got.Add(m); };
        c.Start();
        var list = new JsonArray(sites.Select(s => (JsonNode?)s).ToArray());
        var ask = new JsonObject { ["op"] = "app-open", ["ch"] = ch, ["svc"] = svc, ["app"] = "test", ["name"] = "בדיקה", ["sites"] = list };
        // As a phone before 0.16, which doesn't tell.
        if (background) ask["bg"] = true;
        try { await phone.RequestAsync(ask); }
        catch { c.Finish(); throw; }
        return c;
    }

    public static async Task<int> Run(string browser)
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static async Task<bool> Until(Func<bool> f, int seconds) { for (int i = 0; i < seconds * 10 && !f(); i++) await Task.Delay(100); return f(); }

        // Folders of its own: never the settings or the logins of the program that is installed here.
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-apps-test");
        BrowserHost.ProfileDir = Path.Combine(Path.GetTempPath(), "btb-test-profile");
        Directory.CreateDirectory(Log.Dir);
        var bridge = new Bridge();
        bridge.Settings.AllowControl = true;
        bridge.Settings.DownloadDir = Path.Combine(Log.Dir, "inbox");
        if (browser.Length > 0) bridge.Settings.Browser = browser;

        int count = 0;
        var site = new TcpListener(IPAddress.Loopback, 0);
        site.Start();
        string at = $"http://127.0.0.1:{((IPEndPoint)site.LocalEndpoint).Port}";
        _ = AppTests.Serve(site, req =>
        {
            var path = req.Split(' ').ElementAtOrDefault(1) ?? "/";
            if (path == "/count") return AppTests.Page($"noise {Guid.NewGuid()} value={Volatile.Read(ref count)};");
            if (path == "/big") return AppTests.Page(new string('x', 3_000_000));
            if (path == "/away") return $"HTTP/1.1 302 Found\r\nLocation: {at}/count\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            return AppTests.Page(req, "Set-Cookie: a=1\r\nSet-Cookie: b=2\r\n");
        });

        Session pc = new(Peer("phone"), "", false, bridge), phone = new(Peer("computer"), "", true, new Phone());
        await Join(pc, phone, wifi: false);
        var none = new HashSet<string>();
        uint ch = 0;

        async Task<(string Code, JsonObject? Head, string Body)> Fetch(JsonObject req, int seconds = 90)
        {
            req["op"] = "app-fetch";
            uint id = phone.NewId();
            var sink = new Sink();
            phone.ExpectStream(id, sink, sticky: false);
            try
            {
                var head = await phone.RequestAsync(req, id: id, timeoutSec: seconds);
                var how = await sink.Over.Task.WaitAsync(TimeSpan.FromSeconds(30));
                return (how, head, Encoding.UTF8.GetString(sink.All.ToArray()));
            }
            catch (RemoteException ex) { return (ex.Code, null, ex.Message); }
        }
        async Task<(AppChannel Ch, List<JsonObject> Got)> Open(string svc, params string[] sites)
        {
            var c = phone.Apps.Add(++ch, "test", "test", none);
            var got = new List<JsonObject>();
            c.OnMessage = m => { lock (got) got.Add(m); };
            c.Start();
            var list = new JsonArray();
            foreach (var s in sites) list.Add(s);
            try { await phone.RequestAsync(new JsonObject { ["op"] = "app-open", ["ch"] = ch, ["svc"] = svc, ["app"] = "test", ["name"] = "בדיקה", ["sites"] = list }); }
            catch { c.Finish(); throw; }
            return (c, got);
        }
        static JsonObject? Find(List<JsonObject> all, Func<JsonObject, bool> f) { lock (all) return all.LastOrDefault(f); }

        try
        {
            // ---- the channel itself, with a link that drops in the middle
            {
                var a = phone.Apps.Add(++ch, "test", "test", none);
                var b = pc.Apps.Add(ch, "test", "test", none);
                var got = new List<string>();
                b.OnMessage = m => { lock (got) got.Add(m["n"]!.GetValue<int>() + ":" + m["s"]!.GetValue<string>().Length); };
                a.Start(); b.Start();
                var wifi = await Join(pc, phone, wifi: true);
                await Until(() => phone.HasWifi, 3);
                var want = new List<string>();
                for (int i = 0; i < 60; i++)
                {
                    int size = i % 5 == 0 ? 700_000 : i;
                    a.Send(new JsonObject { ["n"] = i, ["s"] = new string('ש', size) });
                    want.Add(i + ":" + size);
                    if (i == 30) { await Until(() => { lock (got) return got.Count > 3; }, 10); wifi.Close(); }
                }
                await Until(() => { lock (got) return got.Count >= want.Count; }, 60);
                lock (got) Check("CHANNEL-ONCE-IN-ORDER-AFTER-WIFI-DROPPED", got.SequenceEqual(want), $"{got.Count} of {want.Count}");
                Check("CHANNEL-WIFI-REALLY-DROPPED", !phone.HasWifi);
                bool ended = false;
                b.Ended += () => ended = true;
                a.Close("די");
                Check("CHANNEL-END", await Until(() => ended && !pc.Apps.Any, 5));
            }

            // ---- plain requests
            var blocked = await Fetch(new JsonObject { ["url"] = at + "/" });
            Check("PLAIN-THIS-COMPUTER-REFUSED", blocked.Head == null && blocked.Code == "io" && blocked.Body.Contains("חסומה"), blocked.Code + " " + blocked.Body);
            var file = await Fetch(new JsonObject { ["url"] = "file:///C:/Windows/win.ini" });
            Check("PLAIN-FILE-REFUSED", file.Code == "bad", file.Code);
            bridge.MayReach = _ => true; // the test's own site
            var r = await Fetch(new JsonObject { ["url"] = at + "/x", ["method"] = "POST", ["headers"] = new JsonObject { ["X-Mine"] = "yes", ["Host"] = "evil.example" }, ["body"] = Convert.ToBase64String("גוף"u8) });
            Check("PLAIN-POST", r.Head?["status"]?.GetValue<int>() == 200 && r.Body.StartsWith("POST /x") && r.Body.Contains("X-Mine: yes") && !r.Body.Contains("evil"), r.Code + r.Body);
            Check("PLAIN-COOKIES-APART", r.Head?["headers"]?["Set-Cookie"]?.GetValue<string>() == "a=1\nb=2");
            var second = await Fetch(new JsonObject { ["url"] = at + "/y" });
            Check("PLAIN-NO-COOKIES-KEPT", !second.Body.Contains("Cookie:", StringComparison.OrdinalIgnoreCase), second.Body);
            var big = await Fetch(new JsonObject { ["url"] = at + "/big" });
            Check("PLAIN-BIG", big.Body.Length == 3_000_000 && big.Head?["size"]?.GetValue<long>() == 3_000_000, big.Body.Length.ToString());
            var away = await Fetch(new JsonObject { ["url"] = at + "/away" });
            Check("PLAIN-SENT-ON", away.Head?["url"]?.GetValue<string>() == at + "/count", away.Code);
            var other = await Fetch(new JsonObject { ["url"] = "https://example.com/", ["inside"] = true, ["sites"] = new JsonArray("example.org") });
            Check("INSIDE-NOT-APPROVED", other.Code == "denied", other.Code);

            // ---- following a site
            var (w, news) = await Open("watch");
            JsonObject Add(string key, string? pick) => new() { ["t"] = "add", ["key"] = key, ["every"] = 1, ["ask"] = new JsonObject { ["url"] = at + "/count" }, ["pick"] = pick };
            w.Send(Add("k", "value=(\\d+)"));
            string Found(string key) => Find(news, m => m["key"]?.GetValue<string>() == key && m["found"] != null)?["found"]?[0]?.GetValue<string>() ?? "";
            Check("WATCH-FIRST", await Until(() => Found("k") == "0", 5));
            int before; lock (news) before = news.Count;
            await Task.Delay(11_500); // one more look (10 seconds is the least), with nothing new but the noise
            lock (news) Check("WATCH-QUIET-WHEN-SAME", news.Count == before, news.Count.ToString());
            Volatile.Write(ref count, 7);
            Check("WATCH-NEWS", await Until(() => Found("k") == "7", 13));
            w.Send(Add("bad", "("));
            Check("WATCH-BAD-PATTERN-TOLD", await Until(() => Find(news, m => m["t"]?.GetValue<string>() == "fail" && m["key"]?.GetValue<string>() == "bad") != null, 5));

            // ---- what isn't there or isn't allowed
            string code = "";
            try { await Open("no-such"); } catch (RemoteException ex) { code = ex.Code; }
            Check("SERVICE-UNKNOWN", code == "unsupported", code);
            code = "";
            try { await Open("gchat"); } catch (RemoteException ex) { code = ex.Code; }
            Check("CHAT-NOT-APPROVED", code == "denied", code);

            if (browser.Length > 0) await InBrowser();

            bridge.Settings.AllowControl = false;
            var off = await Fetch(new JsonObject { ["url"] = at + "/" });
            Check("NOT-ALLOWED-ANY-MORE", off.Head == null && off.Code is not ("" or "io"), off.Code);
        }
        catch (Exception ex) { Check("NO-EXCEPTION", false, ex.ToString()); }
        finally
        {
            bridge.Settings.AllowControl = true;
            phone.Close();
            pc.Close();
            bridge.Web.Dispose();
            site.Stop();
        }

        async Task InBrowser()
        {
            var approved = new JsonArray("example.com");
            var inside = await Fetch(new JsonObject { ["url"] = "https://example.com/", ["inside"] = true, ["sites"] = approved });
            Check("INSIDE-ANSWER", inside.Head?["status"]?.GetValue<int>() == 200 && inside.Body.Contains("Example Domain"), inside.Code + " " + inside.Body[..Math.Min(150, inside.Body.Length)]);
            var sw = System.Diagnostics.Stopwatch.StartNew();
            var again = await Fetch(new JsonObject { ["url"] = "https://example.com/?2", ["inside"] = true, ["sites"] = new JsonArray("example.com") });
            Check("INSIDE-AGAIN-SAME-TAB", again.Head != null && sw.ElapsedMilliseconds < 4000, sw.ElapsedMilliseconds + "ms " + again.Code);
            var login = await Fetch(new JsonObject { ["url"] = "https://myaccount.google.com/", ["inside"] = true, ["sites"] = new JsonArray("myaccount.google.com") });
            Console.WriteLine($"INFO inside a google page without an account: {login.Code} {login.Head?["url"]}");

            // The chat with nobody signed in: it has to say so, with the address to sign in at.
            var (c, got) = await Open("gchat", "chat.google.com");
            JsonObject? Status() => Find(got, m => m["t"]?.GetValue<string>() == "status");
            bool asks = await Until(() => Status()?["login"]?.GetValue<string>().StartsWith("https://chat.google.com/") == true, 60);
            Check("CHAT-ASKS-FOR-LOGIN", asks, Status()?.ToJsonString() ?? "no status");
            // Without an account: a part of a file is kept, and whoever asks for something gets an answer and doesn't wait.
            c.Send(new JsonObject { ["t"] = "part", ["lid"] = "x1", ["off"] = 0, ["data"] = Convert.ToBase64String(new byte[1000]) });
            c.Send(new JsonObject { ["t"] = "part", ["lid"] = "x1", ["off"] = 1000, ["data"] = Convert.ToBase64String(new byte[500]) });
            c.Send(new JsonObject { ["t"] = "part", ["lid"] = "x1", ["off"] = 9999, ["data"] = Convert.ToBase64String(new byte[5]) });
            Check("CHAT-PARTS", await Until(() => Find(got, m => m["t"]?.GetValue<string>() == "part" && m["got"]?.GetValue<long>() == 1500) != null
                && Find(got, m => m["t"]?.GetValue<string>() == "part" && m["err"] != null) != null, 10));
            c.Send(new JsonObject { ["t"] = "me-set", ["g"] = "nobody|", ["mode"] = "auto" });
            c.Send(new JsonObject { ["t"] = "hide", ["g"] = "nobody|space/x" });
            c.Send(new JsonObject { ["t"] = "open", ["g"] = "nobody|space/x" });
            c.Send(new JsonObject { ["t"] = "sched", ["g"] = "nobody|space/x", ["id"] = "s1", ["text"] = "x", ["at"] = 1 });
            c.Send(new JsonObject { ["t"] = "scheds", ["g"] = "nobody|space/x" });
            foreach (var t in new[] { "me", "hidden", "msgs", "sched", "scheds" })
                Check("CHAT-TOLD-" + t, await Until(() => Find(got, m => m["t"]?.GetValue<string>() == t && m["err"] != null) != null, 10));
            Check("CHAT-VERSION", Status()?["v"]?.GetValue<int>() == 4);
            // Written without a connection to Google: the phone keeps it, and doesn't call it a failure.
            c.Send(new JsonObject { ["t"] = "send", ["g"] = "nobody|space/x", ["lid"] = "w1", ["text"] = "x" });
            Check("CHAT-SEND-WAITS", await Until(() => Find(got, m => m["t"]?.GetValue<string>() == "sent" && m["lid"]?.GetValue<string>() == "w1" && m["wait"]?.GetValue<int>() == 1) != null, 10));
            c.Send(new JsonObject { ["t"] = "acc-add" });
            Check("CHAT-SECOND-ACCOUNT", await Until(() => Find(got, m => m["t"]?.GetValue<string>() == "login") != null && (Status()?["pending"] as JsonArray)?.Count == 2, 60), Status()?.ToJsonString() ?? "");
            c.Send(new JsonObject { ["t"] = "acc-del", ["i"] = 1 });
            Check("CHAT-SECOND-REMOVED", await Until(() => (Status()?["pending"] as JsonArray)?.Count == 1, 15), Status()?.ToJsonString() ?? "");
            c.Close();
        }

        Console.WriteLine(fails == 0 ? "APPS OK" : $"APPS FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
