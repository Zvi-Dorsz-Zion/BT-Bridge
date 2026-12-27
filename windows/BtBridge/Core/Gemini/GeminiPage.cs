using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using BtBridge.Core.GoogleMail;

namespace BtBridge.Core.Gemini;

/// <summary>
/// Gemini through its own site, in the separate browser, with the account that is signed in there.
/// <para>Reading: the site's own requests, sent by us from an almost empty page of the same site. What they have to carry is taken
/// from a request of the whole page.</para>
/// <para>Asking: the whole page does it. We write in its field and press its button, and listen to the answer on its way to it.
/// So the question goes out the way the site and the computer's filter know, and nothing passes around either of them. The whole
/// page takes much memory, and is closed when nobody has written for a while.</para>
/// </summary>
internal sealed class GeminiPage(string browser, string downloads) : IGemini
{
    public const string Host = "gemini.google.com";
    /// <summary>In Hebrew, whatever the account's language is: the buttons are found also by their names.</summary>
    public const string Home = $"https://{Host}/app?hl=iw";
    private const string Light = $"https://{Host}/robots.txt";
    private const string Rpc = "/_/BardChatUi/data/batchexecute";
    private const int RestMs = 4 * 60_000;

    /// <summary>What every request of ours carries, as the page's own did.</summary>
    private sealed record Keys(string Query, JsonObject Headers, string At);

    /// <summary>What the browser told about the question that is on its way now.</summary>
    private sealed class Going
    {
        public readonly object Lock = new();
        public readonly GeminiStream Stream = new();
        public readonly TaskCompletionSource<RemoteException?> Taken = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public string Chat = "", Turn = "", Text = "", Model = "";
        public bool Done;
        public long Heard = Environment.TickCount64;
        public Action<string, string, string>? Said;
    }

    /// <summary>One answer connection. What came before we began to listen arrives after what came later, and is put before it.</summary>
    private sealed class Line { public bool Joined; public readonly List<string> Early = new(); }

    private readonly SemaphoreSlim _gate = new(1), _sending = new(1), _lighting = new(1);
    private readonly Dictionary<string, Line> _lines = new();
    private readonly HashSet<string> _posts = new(), _uploads = new(), _opens = new();
    private BackgroundTab? _full, _light;
    private volatile Keys? _keys;
    private volatile Going? _going;
    private int _uploaded, _count = Random.Shared.Next(100_000, 900_000);
    private volatile int _opened;
    private long _used = Environment.TickCount64;
    private volatile bool _over;

    public bool Alive => !_over && (_light is { Alive: true } || _full is { Alive: true });

    public void Dispose()
    {
        _over = true;
        _full?.Dispose();
        _light?.Dispose();
    }

    public async Task OpenAsync(CancellationToken ct)
    {
        if (_keys == null) await Full(ct);
        await Lit(ct);
    }

    public async Task WarmAsync(CancellationToken ct)
    {
        Use();
        await Full(ct);
    }

    private void Use() => Interlocked.Exchange(ref _used, Environment.TickCount64);

    public void Rest()
    {
        if (_full == null || Environment.TickCount64 - Interlocked.Read(ref _used) < RestMs || !_sending.Wait(0)) return;
        try
        {
            if (!_gate.Wait(0)) return;
            try
            {
                _full?.Dispose();
                _full = null;
            }
            finally { _gate.Release(); }
        }
        finally { _sending.Release(); }
    }

    // ---------------------------------------------------------------- the whole page

    private const string Box = "(document.querySelector('rich-textarea [contenteditable=true]')||document.querySelector('[contenteditable=true][role=textbox]'))";
    // By the name (the page is in Hebrew), and by the picture on it if the name was changed.
    private const string Icons = "[...b.querySelectorAll('mat-icon,gem-icon')].map(i=>[i.getAttribute('fonticon'),i.getAttribute('data-mat-icon-name'),i.getAttribute('icon'),i.textContent].join(' ')).join(' ')";
    private const string SendButton = "[...document.querySelectorAll('button')].find(b=>b.offsetParent&&(b.getAttribute('aria-label')==='שליחת הודעה'||(b.closest('input-container,input-area-v2')&&/arrow_upward/.test(" + Icons + "))))";
    private const string StopButton = "[...document.querySelectorAll('button')].find(b=>b.offsetParent&&(/^(הפסקה|הפסקת|עצירת) /.test(b.getAttribute('aria-label')||'')||(b.closest('input-container,input-area-v2')&&/\\bstop\\b/.test(" + Icons + "))))";
    private const string ModeButton = "document.querySelector('[data-test-id=bard-mode-menu-button]')";

    private const string Look = "(async()=>JSON.stringify({h:location.host,p:location.pathname,d:document.readyState,box:!!" + Box +
        ",out:!!document.querySelector('a[href*=\"accounts.google.com/ServiceLogin\"]'),nf:!!document.getElementById('netfree-gemini-consent')}))()";

    private static RemoteException Consent => new("consent", "נטפרי מבקשת אישור לפני השימוש בג'מיני. פתח את החלון במחשב, קרא את הבקשה, ואם היא מקובלת עליך אשר אותה");

    private async Task<BackgroundTab> Full(CancellationToken ct, bool again = false)
    {
        await _gate.WaitAsync(ct);
        try
        {
            if (_over) throw new RemoteException("slow", "החיבור נסגר");
            if (!again && _full is { Alive: true } && _keys != null) return _full;
            _full?.Dispose();
            _full = null;
            _keys = null;
            lock (_lines) { _lines.Clear(); _posts.Clear(); _uploads.Clear(); _opens.Clear(); }
            var tab = await BackgroundTab.OpenAsync(browser, downloads, "about:blank");
            try
            {
                tab.OnEvent = (method, p) => OnEvent(tab, method, p);
                await tab.Call("Network.enable", new JsonObject { ["maxResourceBufferSize"] = 20_000_000, ["maxTotalBufferSize"] = 60_000_000 });
                // The page writes and presses only in a window that is in front, and this one never is.
                await tab.Call("Emulation.setFocusEmulationEnabled", new JsonObject { ["enabled"] = true });
                tab.Navigate(Home);
                await Ready(tab, ct);
            }
            catch { tab.Dispose(); throw; }
            _full = tab;
            Use();
            if (_over) tab.Dispose();
            return tab;
        }
        finally { _gate.Release(); }
    }

    /// <summary>Waits until somebody is signed in, there is where to write, and a request showed what they carry.</summary>
    private async Task Ready(BackgroundTab tab, CancellationToken ct)
    {
        long end = Environment.TickCount64 + 70_000, away = 0, box = 0;
        while (true)
        {
            var at = await See(tab, ct);
            long now = Environment.TickCount64;
            var host = at["h"].Str();
            if (host == Host)
            {
                away = 0;
                if (Is(at["nf"])) throw Consent;
                // Whoever isn't signed in may ask there too, but has no conversations.
                if (Is(at["out"])) throw new RemoteException("login", "צריך להתחבר לחשבון גוגל");
                if (Is(at["box"]))
                {
                    if (_keys != null) return;
                    if (box == 0) box = now;
                    else if (now - box > 30_000) throw new RemoteException("io", "ג'מיני נפתח במחשב, אבל רשימת השיחות לא הגיעה");
                }
            }
            else if (host == "chromewebdata") throw new RemoteException("offline", "ג'מיני לא נפתח. בדוק שיש אינטרנט במחשב");
            else if (host.EndsWith("google.com") && at["d"].Str() == "complete")
            {
                if (away == 0) away = now;
                else if (now - away > 2500) throw new RemoteException("login", "צריך להתחבר לחשבון גוגל");
            }
            if (now > end) throw new RemoteException("slow", "ג'מיני לא נטען בזמן. בדוק שיש אינטרנט במחשב");
            await Task.Delay(300, ct);
        }
    }

    private static bool Is(JsonNode? n) => n is JsonValue v && v.TryGetValue<bool>(out var b) && b;

    private static async Task<JsonObject> See(BackgroundTab tab, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        try { return JsonNode.Parse(await tab.RunAsync(Look, 8)) as JsonObject ?? new JsonObject(); }
        catch (Exception ex) when (ex is IOException or TimeoutException or JsonException)
        {
            if (!tab.Alive) throw new RemoteException("slow", "הדפדפן שבמחשב נסגר");
            return new JsonObject(); // between two pages
        }
    }

    // ---------------------------------------------------------------- what the page sends and gets

    private void OnEvent(BackgroundTab tab, string method, JsonObject p)
    {
        if (!method.StartsWith("Network.") || p["requestId"]?.ToString() is not { } id) return;
        switch (method)
        {
            case "Network.requestWillBeSent":
                if (p["request"] is JsonObject r) Asked(id, r);
                break;
            case "Network.responseReceived":
                if (p["response"] is JsonObject a) Answered(tab, id, a);
                break;
            case "Network.dataReceived":
                if (p["data"]?.ToString() is { Length: > 0 } data)
                    lock (_lines)
                    {
                        if (!_lines.TryGetValue(id, out var line)) return;
                        var s = Encoding.ASCII.GetString(Convert.FromBase64String(data));
                        if (line.Joined) Hear(s); else line.Early.Add(s);
                    }
                break;
            case "Network.loadingFinished":
            case "Network.loadingFailed":
                lock (_lines)
                {
                    _lines.Remove(id);
                    _uploads.Remove(id);
                    if (method == "Network.loadingFailed" && _posts.Remove(id)) _going?.Taken.TrySetResult(new RemoteException("lost", "השליחה נקטעה"));
                }
                break;
        }
    }

    private void Asked(string id, JsonObject r)
    {
        if (!Uri.TryCreate(r["url"]?.ToString(), UriKind.Absolute, out var u) || !u.Host.EndsWith(".google.com")) return;
        bool post = r["method"]?.ToString() == "POST";
        if (u.Host == Host && u.AbsolutePath.EndsWith("/data/batchexecute"))
        {
            // Only somebody who is signed in has a list of conversations.
            if (_keys == null && u.Query.Contains("rpcids=MaZiqc") && Form(r["postData"].Str(), "at") is { Length: > 0 } at && r["headers"] is JsonObject h)
            {
                var mine = new JsonObject();
                foreach (var (k, v) in h)
                    if (k.StartsWith("x-", StringComparison.OrdinalIgnoreCase) || k.Equals("content-type", StringComparison.OrdinalIgnoreCase)) mine[k] = v?.ToString();
                _keys = new Keys(u.Query, mine, at);
            }
            if (u.Query.Contains("rpcids=hNvQHb")) lock (_lines) _opens.Add(id);
        }
        else if (u.AbsolutePath.EndsWith("/processSession"))
            lock (_lines) { if (post) _posts.Add(id); else _lines[id] = new Line(); }
        else if (post && u.AbsolutePath.StartsWith("/upload") && r["headers"] is JsonObject h
            && h.Any(x => x.Key.Equals("X-Goog-Upload-Command", StringComparison.OrdinalIgnoreCase) && x.Value.Str().Contains("finalize")))
            lock (_lines) _uploads.Add(id);
    }

    private static string Form(string body, string name)
    {
        foreach (var part in body.Split('&'))
            if (part.StartsWith(name + "=")) return Uri.UnescapeDataString(part[(name.Length + 1)..].Replace('+', ' '));
        return "";
    }

    private void Answered(BackgroundTab tab, string id, JsonObject a)
    {
        int status = (int)a["status"].Long();
        lock (_lines)
        {
            if (_opens.Remove(id)) _opened++;
            if (_uploads.Remove(id) && status == 200) _uploaded++;
            if (_posts.Remove(id)) _going?.Taken.TrySetResult(status == 200 ? null : Refused(status, a["headers"] as JsonObject));
            if (!_lines.ContainsKey(id)) return;
        }
        _ = Join(tab, id);
    }

    /// <summary>What the computer's filter says about a question that it stopped comes in a header, as it does for Gemini's own page.</summary>
    private static RemoteException Refused(int status, JsonObject? headers)
    {
        if (status == 451) return Consent;
        var block = headers?.FirstOrDefault(x => x.Key.Equals("X-Netfree-Block", StringComparison.OrdinalIgnoreCase)).Value.Str() ?? "";
        if (block.Length > 0)
        {
            var why = "";
            try { why = JsonNode.Parse(Encoding.UTF8.GetString(Convert.FromBase64String(block)))?["message"].Str() ?? ""; }
            catch (Exception ex) when (ex is FormatException or JsonException) { }
            return new RemoteException("blocked", why.Length > 0 ? why : "השאלה נחסמה בסינון של המחשב");
        }
        return new RemoteException(status == 403 ? "blocked" : "refused", status == 403 ? "השאלה נחסמה" : $"ג'מיני לא קיבל את השאלה ({status})");
    }

    private async Task Join(BackgroundTab tab, string id)
    {
        try
        {
            var r = await tab.Call("Network.streamResourceContent", new JsonObject { ["requestId"] = id });
            var had = Encoding.ASCII.GetString(Convert.FromBase64String(r["bufferedData"].Str()));
            lock (_lines)
            {
                if (!_lines.TryGetValue(id, out var line)) return;
                if (had.Length > 0) Hear(had);
                foreach (var s in line.Early) Hear(s);
                line.Early.Clear();
                line.Joined = true;
            }
        }
        // It was over already. The answer is read from the conversation in the end anyway.
        catch (Exception ex) when (ex is IOException or TimeoutException or FormatException or InvalidOperationException) { }
    }

    private void Hear(string piece)
    {
        if (_going is not { } g) return;
        lock (g.Lock)
            foreach (var n in g.Stream.Add(piece))
            {
                g.Heard = Environment.TickCount64;
                if (n.Chat.Length > 0) g.Chat = n.Chat;
                if (n.Turn.Length > 0) g.Turn = n.Turn;
                if (n.Model.Length > 0) g.Model = n.Model;
                if (n.Text != null) g.Text = n.Text;
                if (n.Done && g.Text.Length > 0) g.Done = true;
                if (n.Text != null || n.Chat.Length > 0) g.Said?.Invoke(g.Chat, g.Text, g.Model);
            }
    }

    // ---------------------------------------------------------------- reading

    private async Task<BackgroundTab> Lit(CancellationToken ct)
    {
        await _lighting.WaitAsync(ct);
        try
        {
            if (_over) throw new RemoteException("slow", "החיבור נסגר");
            if (_light is { Alive: true }) return _light;
            _light?.Dispose();
            _light = null;
            var tab = await BackgroundTab.OpenAsync(browser, downloads, Light);
            try { await SiteTabs.WaitFor(tab, Host, ct); }
            catch { tab.Dispose(); throw; }
            _light = tab;
            if (_over) tab.Dispose();
            return tab;
        }
        finally { _lighting.Release(); }
    }

    private async Task<JsonNode> Ask(string rpc, JsonNode args, CancellationToken ct)
    {
        for (int turn = 0; ; turn++)
        {
            if (_keys == null) await Full(ct);
            var keys = _keys ?? throw new RemoteException("slow", "ג'מיני עוד לא מוכן");
            var tab = await Lit(ct);
            var query = string.Join("&", keys.Query.TrimStart('?').Split('&').Where(x => !x.StartsWith("rpcids=") && !x.StartsWith("_reqid=") && !x.StartsWith("source-path=")));
            var url = $"{Rpc}?rpcids={rpc}&source-path=%2Fapp&{query}&_reqid={Interlocked.Add(ref _count, 100_000) & 0x7fffffff}";
            var inner = new JsonArray(new JsonArray(new JsonArray(rpc, args.ToJsonString(), null, "generic")));
            var body = $"f.req={Uri.EscapeDataString(inner.ToJsonString())}&at={Uri.EscapeDataString(keys.At)}&";
            var (status, text) = await Fetch(tab, url, keys.Headers, body, ct);
            if (status == 200 && GeminiAnswers.Of(text, rpc) is { } a) return a;
            if (text.Contains("netfree", StringComparison.OrdinalIgnoreCase)) throw new RemoteException("io", "נטפרי חסמה את הבקשה לג'מיני");
            long wrong = status == 200 ? GeminiAnswers.Wrong(text, rpc) : 0;
            Log.Write($"gemini: {rpc} answered {status}, {text.Length}, {wrong}");
            if (wrong == 5) throw new RemoteException("notfound", "השיחה לא נמצאה בג'מיני. ייתכן שנמחקה");
            // What it carried is old, or somebody else is signed in now. Once only: a request that is wrong stays wrong.
            if (turn > 0 || status == 200 || _going != null) throw new RemoteException("io", $"ג'מיני לא קיבל את הבקשה ({status})");
            await Full(ct, again: true);
        }
    }

    /// <summary>Sends from the light page. A long answer is taken from there in pieces, because one that is too long closes the control connection.</summary>
    private static async Task<(int Status, string Text)> Fetch(BackgroundTab tab, string url, JsonObject headers, string body, CancellationToken ct)
    {
        const int piece = 300_000;
        async Task<string> Run(string js, int seconds)
        {
            try { return await tab.RunAsync(js, seconds).WaitAsync(ct); }
            catch (Exception ex) when (ex is IOException or TimeoutException or InvalidOperationException)
            {
                Log.Write("gemini page: " + ex.GetType().Name);
                throw new RemoteException("slow", "הדפדפן שבמחשב לא ענה. מנסה שוב");
            }
        }
        var o = JsonNode.Parse(await Run($"(async()=>{{try{{const r=await fetch({Js(url)},{{method:'POST',credentials:'include',headers:{headers.ToJsonString()},signal:AbortSignal.timeout(40000),body:{Js(body)}}});const t=await r.text();" +
            $"if(t.length<={piece})return JSON.stringify({{s:r.status,t}});const k=self.btbNext=(self.btbNext||0)+1;(self.btbKept=self.btbKept||{{}})[k]=t;return JSON.stringify({{s:r.status,n:t.length,k}});" +
            "}catch(e){return JSON.stringify({e:String(e&&e.message||e)})}})()", 50)) as JsonObject ?? new JsonObject();
        if (o["e"] != null) throw new RemoteException(o["e"].Str().Contains("timed out", StringComparison.OrdinalIgnoreCase) ? "slow" : "offline", "ג'מיני לא ענה. בדוק שיש אינטרנט במחשב");
        int status = (int)o["s"].Long();
        if (o["t"] is { } whole) return (status, whole.ToString());
        long size = o["n"].Long(), kept = o["k"].Long();
        var all = new StringBuilder((int)size);
        for (long at = 0; at < size; at += piece)
            all.Append(await Run($"(async()=>{{const t=self.btbKept[{kept}];{(at + piece >= size ? $"delete self.btbKept[{kept}];" : "")}return t.slice({at},{at + piece})}})()", 30));
        return (status, all.ToString());
    }

    private static string Js(string s) => JsonSerializer.Serialize(s);

    public async Task<(List<(string Id, string Title, long Time)> Chats, string More)> ListAsync(int count, string more, CancellationToken ct)
    {
        var a = await Ask("MaZiqc", new JsonArray(count, more.Length > 0 ? more : null, new JsonArray(null, null, 1, null, null, null, null, null, null, 1)), ct);
        return (a.At(2).All().Select(x => (x.At(0).Str(), x.At(1).Str(), x.At(5, 0).Long() * 1000)).Where(x => x.Item1.Length > 0).ToList(), a.At(1).Str());
    }

    public async Task<(List<GeminiTurn> Turns, string More)> ChatAsync(string chat, int count, string more, CancellationToken ct)
    {
        var a = await Ask("hNvQHb", new JsonArray(Safe(chat), count, more.Length > 0 ? more : null, 1, new JsonArray(0), new JsonArray(4, 52, 12), null, 1), ct);
        return (a.At(0).All().Select(GeminiTurn.Of).OfType<GeminiTurn>().ToList(), a.At(1).Str());
    }

    public Task RenameAsync(string chat, string title, CancellationToken ct) =>
        Ask("MUAZcd", new JsonArray(null, new JsonArray(new JsonArray("title")), new JsonArray(Safe(chat), title)), ct);

    public Task DeleteAsync(string chat, CancellationToken ct) => Ask("GzXR5e", new JsonArray(Safe(chat)), ct);

    /// <summary>The name of a conversation goes into an address, so it has to look like one.</summary>
    private static string Safe(string chat) => chat.StartsWith("c_") && chat.Length is > 4 and < 80 && chat.Skip(2).All(char.IsAsciiLetterOrDigit) ? chat : throw new RemoteException("bad", "השיחה לא מוכרת");

    // ---------------------------------------------------------------- pressing

    private static async Task<bool> Test(BackgroundTab tab, string js)
    {
        try { return await tab.RunAsync($"(async()=>String(!!({js})))()", 8) == "true"; }
        catch (Exception ex) when (ex is IOException or TimeoutException && tab.Alive) { return false; }
    }

    private static async Task<bool> Until(BackgroundTab tab, string js, int ms, CancellationToken ct)
    {
        for (long end = Environment.TickCount64 + ms; ;)
        {
            if (await Test(tab, js)) return true;
            if (Environment.TickCount64 > end) return false;
            await Task.Delay(200, ct);
        }
    }

    /// <summary>Presses the middle of it, as a mouse does. False when it isn't there.</summary>
    private static async Task<bool> Press(BackgroundTab tab, string js)
    {
        var at = JsonNode.Parse(await tab.RunAsync($"(async()=>{{const e={js};if(!e)return '[]';const r=e.getBoundingClientRect();return JSON.stringify(r.width?[r.x+r.width/2,r.y+r.height/2]:[])}})()", 8));
        if (at is not JsonArray { Count: 2 } a) return false;
        foreach (var type in new[] { "mouseMoved", "mousePressed", "mouseReleased" })
        {
            var o = new JsonObject { ["type"] = type, ["x"] = a[0]!.DeepClone(), ["y"] = a[1]!.DeepClone() };
            if (type != "mouseMoved") { o["button"] = "left"; o["clickCount"] = 1; }
            await tab.Call("Input.dispatchMouseEvent", o);
        }
        return true;
    }

    private static async Task Escape(BackgroundTab tab)
    {
        foreach (var type in new[] { "keyDown", "keyUp" })
            await tab.Call("Input.dispatchKeyEvent", new JsonObject { ["type"] = type, ["key"] = "Escape", ["code"] = "Escape", ["windowsVirtualKeyCode"] = 27 });
    }

    // ---------------------------------------------------------------- the model

    // Those that begin with "upsell" are an offer to pay for them, and not a choice.
    private const string Modes = "[...document.querySelectorAll('[data-test-id^=bard-mode-option-]')].filter(e=>e.offsetParent&&!/option-upsell/.test(e.getAttribute('data-test-id'))&&e.getAttribute('aria-disabled')!=='true')";

    private static async Task OpenModes(BackgroundTab tab, CancellationToken ct)
    {
        // It comes some seconds after the rest of the page.
        if (!await Until(tab, ModeButton + "?.offsetParent", 25_000, ct) || !await Press(tab, ModeButton) || !await Until(tab, Modes + ".length", 4_000, ct))
            throw new RemoteException("mode", "בחירת המודל לא זמינה כרגע בדף של ג'מיני");
        await Task.Delay(300, ct);
    }

    public async Task<List<(string Id, string Name, string About, bool On)>> ModesAsync(CancellationToken ct)
    {
        await _sending.WaitAsync(ct);
        try
        {
            var tab = await Full(ct);
            await OpenModes(tab, ct);
            var all = JsonNode.Parse(await tab.RunAsync($"(async()=>JSON.stringify({Modes}.map(e=>[e.getAttribute('data-test-id').slice(17),e.innerText.trim(),e.getAttribute('aria-checked')==='true'])))()", 8));
            await Escape(tab);
            var list = new List<(string, string, string, bool)>();
            foreach (var m in all.All())
            {
                var words = m.At(1).Str().Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);
                if (words.Length > 0) list.Add((m.At(0).Str(), words[0], words.Length > 1 ? words[1] : "", Is(m.At(2))));
            }
            return list;
        }
        finally { _sending.Release(); }
    }

    private static async Task Choose(BackgroundTab tab, string mode, CancellationToken ct)
    {
        await OpenModes(tab, ct);
        var item = $"{Modes}.find(e=>e.getAttribute('data-test-id')==='bard-mode-option-'+{Js(mode)})";
        bool on = await Test(tab, item + "?.getAttribute('aria-checked')==='true'");
        if (!on && !await Press(tab, item))
        {
            await Escape(tab);
            throw new RemoteException("mode", "המודל שנבחר לא זמין עכשיו. בחר מודל אחר");
        }
        if (on) await Escape(tab);
        await Task.Delay(500, ct);
    }

    // ---------------------------------------------------------------- asking

    public async Task<GeminiTurn> SendAsync(GeminiAsk ask, Action going, Action<string, string, string> said, CancellationToken ct)
    {
        await _sending.WaitAsync(ct);
        var g = new Going { Said = said };
        string? dir = null;
        try
        {
            Use();
            var tab = await Full(ct);
            await GoTo(tab, ask.Chat, ct);
            if (ask.Mode.Length > 0) await Choose(tab, ask.Mode, ct);
            if (ask.Files.Count > 0)
            {
                dir = TempFiles.NewDir("גמיני");
                await Attach(tab, ask, dir, ct);
            }
            await Write(tab, ask.Text, ct);
            if (!await Until(tab, $"(b=>b&&!b.disabled&&b.getAttribute('aria-disabled')!=='true')({SendButton})", 10_000, ct))
                throw new RemoteException("io", "כפתור השליחה של ג'מיני לא נמצא");
            _going = g;
            going();
            if (!await Press(tab, SendButton)) throw new RemoteException("refused", "כפתור השליחה של ג'מיני לא נמצא");
            await Taken(tab, g, ct);
            await Answer(tab, g, ct);
            string chat = g.Chat.Length > 0 ? g.Chat : ask.Chat.Length > 0 ? ask.Chat : await Here(tab);
            return await Last(chat, g, ask.Text, ct);
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or InvalidOperationException or JsonException)
        {
            Log.Write("gemini send: " + ex.GetType().Name + " " + ex.Message.Split('\n')[0]);
            throw new RemoteException("slow", "הדפדפן שבמחשב הפסיק לענות. מנסה שוב");
        }
        finally
        {
            _going = null;
            Use();
            if (dir != null) try { Directory.Delete(dir, true); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
            _sending.Release();
        }
    }

    private static async Task<string> Here(BackgroundTab tab)
    {
        var last = (await tab.RunAsync("(async()=>location.pathname)()", 8)).Split('/')[^1];
        return last is "app" or "" ? "" : "c_" + last;
    }

    /// <summary>Opens the conversation in the whole page, or a new one, with nothing attached.</summary>
    private async Task GoTo(BackgroundTab tab, string chat, CancellationToken ct)
    {
        var want = chat.Length == 0 ? "/app" : "/app/" + Safe(chat)[2..];
        if ((await See(tab, ct))["p"].Str() == want && !await Test(tab, StopButton)) return;
        int opened = _opened;
        tab.Navigate($"https://{Host}{want}?hl=iw");
        long end = Environment.TickCount64 + 45_000;
        while (true)
        {
            await Task.Delay(300, ct);
            var at = await See(tab, ct);
            if (Is(at["nf"])) throw Consent;
            // Before the conversation came, what is written may go to a new one.
            if (at["h"].Str() == Host && at["p"].Str() == want && at["d"].Str() != "loading" && Is(at["box"]) && (chat.Length == 0 || _opened > opened)) break;
            if (Environment.TickCount64 > end)
                throw at["p"].Str() is { Length: > 0 } p && p != want ? new RemoteException("notfound", "השיחה לא נמצאה בג'מיני") : new RemoteException("slow", "ג'מיני לא נטען בזמן");
        }
        await Task.Delay(1500, ct);
    }

    /// <summary>Puts exactly this in the field. The page brings back what was once left there, so it is replaced and then checked.</summary>
    private static async Task Write(BackgroundTab tab, string text, CancellationToken ct)
    {
        for (int turn = 0; ; turn++)
        {
            await tab.RunAsync($"(async()=>{{const e={Box};e.focus();getSelection().selectAllChildren(e);return ''}})()", 8);
            await tab.Call("Input.insertText", new JsonObject { ["text"] = text });
            await Task.Delay(400, ct);
            var there = await tab.RunAsync($"(async()=>{Box}.innerText)()", 8);
            if (GeminiWords.Bare(there) == GeminiWords.Bare(text)) return;
            if (turn >= 2) throw new RemoteException("io", "השאלה לא נכתבה כמו שצריך בדף של ג'מיני, ולכן לא נשלחה");
            await Task.Delay(700, ct);
        }
    }

    private async Task Attach(BackgroundTab tab, GeminiAsk ask, string dir, CancellationToken ct)
    {
        var groups = new Dictionary<bool, JsonArray>();
        for (int i = 0; i < ask.Files.Count; i++)
        {
            var (name, type, data) = ask.Files[i];
            name = string.Concat(Path.GetFileName(name).Split(Path.GetInvalidFileNameChars())).Trim(' ', '.');
            // Each in a folder of its own: two may have the same name.
            var path = Path.Combine(Directory.CreateDirectory(Path.Combine(dir, i.ToString())).FullName, name.Length > 0 ? name : "file");
            await File.WriteAllBytesAsync(path, data, ct);
            bool picture = type.StartsWith("image/") || type.StartsWith("video/");
            if (!groups.TryGetValue(picture, out var g)) groups[picture] = g = new JsonArray();
            g.Add(path);
        }
        int before = _uploaded;
        foreach (var (picture, files) in groups)
        {
            // The page has a field for pictures and videos, and one for everything else.
            var r = await tab.Call("Runtime.evaluate", new JsonObject { ["expression"] = $"[...document.querySelectorAll('input[type=file]')].find(e=>/^(image|video)\\//.test(e.accept)==={(picture ? "true" : "false")})" });
            if (r["result"]?["objectId"]?.ToString() is not { } field) throw new RemoteException("file", "ג'מיני לא מאפשר לצרף קובץ כרגע");
            await tab.Call("DOM.setFileInputFiles", new JsonObject { ["files"] = files, ["objectId"] = field });
        }
        for (long end = Environment.TickCount64 + 120_000; _uploaded - before < ask.Files.Count;)
        {
            if (Environment.TickCount64 > end) throw new RemoteException("file", "הקובץ לא עלה לג'מיני");
            await Task.Delay(300, ct);
        }
        // The page still has to put it beside the question.
        await Task.Delay(1500, ct);
    }

    /// <summary>Waits until Google took the question, or something refused it.</summary>
    private static async Task Taken(BackgroundTab tab, Going g, CancellationToken ct)
    {
        for (long end = Environment.TickCount64 + 40_000; ;)
        {
            if (g.Taken.Task.IsCompleted)
            {
                if (await g.Taken.Task is { } no) throw no;
                return;
            }
            lock (g.Lock) if (g.Turn.Length > 0) return;
            if (Environment.TickCount64 > end)
                throw await Test(tab, $"{Box}?.innerText.trim().length") ? new RemoteException("refused", "ג'מיני לא שלח את השאלה") : new RemoteException("slow", "ג'מיני לא אישר שהשאלה נשלחה");
            await Task.Delay(100, ct);
        }
    }

    /// <summary>Until the answer is whole. When the stream can't be read any more, the page's own button tells.</summary>
    private static async Task Answer(BackgroundTab tab, Going g, CancellationToken ct)
    {
        long looked = Environment.TickCount64;
        for (long end = looked + 15 * 60_000; Environment.TickCount64 < end;)
        {
            lock (g.Lock) if (g.Done) return;
            long now = Environment.TickCount64;
            if (now - Volatile.Read(ref g.Heard) > 6000 && now - looked > 2000)
            {
                looked = now;
                if (!tab.Alive) return;
                if (!await Test(tab, StopButton)) return;
            }
            await Task.Delay(150, ct);
        }
    }

    /// <summary>The question and its answer as Google keeps them. If that can't be read, as they were heard.</summary>
    private async Task<GeminiTurn> Last(string chat, Going g, string text, CancellationToken ct)
    {
        for (int i = 0; i < 6 && chat.Length > 0; i++)
        {
            try
            {
                var (turns, _) = await ChatAsync(chat, 2, "", ct);
                var t = turns.Find(x => g.Turn.Length > 0 ? x.Id == g.Turn : GeminiWords.Bare(x.Question) == GeminiWords.Bare(text));
                if (t is { Answer.Length: > 0 }) return t;
            }
            catch (RemoteException ex) { Log.Write("gemini: after sending: " + ex.Code); }
            await Task.Delay(900, ct);
        }
        lock (g.Lock)
            if (g.Text.Length > 0 && g.Turn.Length > 0 && chat.Length > 0) return new GeminiTurn(chat, g.Turn, text, g.Text, g.Model, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), new());
        throw new RemoteException("empty", "השאלה נשלחה, אבל ג'מיני לא החזיר תשובה");
    }

    public async Task StopAsync(CancellationToken ct)
    {
        if (_going == null || _full is not { Alive: true } tab) return;
        if (!await Until(tab, StopButton, 5_000, ct)) return;
        await Press(tab, StopButton);
    }

    public async Task<GeminiTurn?> FindAsync(string chat, string text, long since, CancellationToken ct)
    {
        since -= 10_000; // the clocks may differ a little
        var bare = GeminiWords.Bare(text);
        for (int i = 0; ; i++)
        {
            GeminiTurn? found = null;
            var chats = chat.Length > 0 ? new List<string> { chat } : (await ListAsync(10, "", ct)).Chats.Where(c => c.Time >= since).Select(c => c.Id).ToList();
            foreach (var c in chats)
                if ((await ChatAsync(c, 3, "", ct)).Turns.Find(t => t.Time >= since && GeminiWords.Bare(t.Question) == bare) is { } t) { found = t; break; }
            // It may still be writing.
            if (found is not { Answer.Length: 0 } || i >= 20) return found;
            await Task.Delay(3000, ct);
        }
    }
}
