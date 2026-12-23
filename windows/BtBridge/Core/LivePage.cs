using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>A file of the page, as it goes to the phone (PROTOCOL.md section 7, "file").</summary>
/// <param name="Status">200, 304 (what the phone has is still right) or 404.</param>
/// <param name="Deflated">The body is compressed (raw deflate).</param>
/// <param name="FullW">When the picture was made smaller: its real size, which the page must still see. Otherwise 0.</param>
internal sealed record LiveFile(int Status, string Mime = "", byte[]? Body = null, bool Deflated = false, int FullW = 0, int FullH = 0, string Tag = "")
{
    public static readonly LiveFile None = new(404);
}

/// <summary>
/// What happened in the page since the last time. <paramref name="Start"/>: from the beginning, with the whole page.
/// <paramref name="Page"/>: another number for another page, and the same one for the same page taken again.
/// </summary>
internal sealed record LiveBatch(string Json, bool Start, int Page);

/// <summary>
/// A live copy of one tab (PROTOCOL.md section 7, "live"): what the page is made of, and then what changes in it, instead
/// of pictures. Live\source.js records it inside the page, once in every frame of another site; here the parts are joined into
/// one page, and the phone's taps, scrolling and requests for files are answered. Sending is not done here: whoever sends
/// takes the news with <see cref="Take"/>.
/// </summary>
internal sealed class LivePage : IDisposable
{
    private const string World = "btbLive", Binding = "btbSend";
    /// <summary>The numbers of a frame's elements begin at a multiple of this, so that they don't meet those of the page.</summary>
    private const long Step = 10_000_000;
    /// <summary>
    /// How deep an event may be nested: two levels for every element inside another. Reading and writing it goes just as deep
    /// into the stack, so a page must not be able to choose this.
    /// </summary>
    private const int MaxDepth = 2000;
    /// <summary>A phone that falls behind by more than this (characters) gets the page anew instead of all the changes.</summary>
    private const int MaxWaiting = 12_000_000;

    private static readonly JsonDocumentOptions Deep = new() { MaxDepth = MaxDepth };
    // Hebrew as it is, and not as \uXXXX: a third of the size. This is never put into a page as text.
    private static readonly JsonSerializerOptions Write = new() { MaxDepth = MaxDepth, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private readonly BrowserConn _tab;
    private readonly Func<byte[], int, Task<(byte[] Body, int W, int H)?>> _shrink;
    private readonly object _gate = new();
    private volatile bool _on, _disposed;

    /// <param name="shrink">Makes a picture no wider than this (in its own pixels). Null when there is nothing to gain.</param>
    public LivePage(BrowserConn tab, Func<byte[], int, Task<(byte[] Body, int W, int H)?>> shrink)
    {
        _tab = tab;
        _shrink = shrink;
        _tab.OnFrameEvent += OnEvent;
    }

    /// <summary>There is something to <see cref="Take"/>.</summary>
    public event Action? News;

    /// <summary>Why this page can't be copied: "page" (not a web page), "fail", or null when it can.</summary>
    public string? Cant { get; private set; }
    public event Action? CantChanged;

    /// <summary>How much of the screen (0 to 1) shows a film, or a drawing that the page's code makes: that isn't in the copy.</summary>
    public (double Video, double Canvas) Uncopied { get; private set; }
    public event Action? UncopiedChanged;

    // ---------------------------------------------------------------- the script in the page

    private static readonly Lazy<string> Script = new(() =>
        // The page itself, and frames of other sites. A frame of the same site is recorded by the page that holds it.
        "(()=>{if(globalThis.btbLiveOn){btbLive.start();return}"
        + "if(window===top&&location.href==='about:blank')return;"
        + "if(window!==top){try{if(parent.document)return}catch(e){}}"
        + "const hold={};(function(exports,module,define){" + Resource("record.js") + "\n}).call(hold);const RR=hold.rrwebRecord;\n"
        + Resource("source.js") + "\n})()");

    private static string Resource(string name)
    {
        using var s = typeof(LivePage).Assembly.GetManifestResourceStream("live." + name) ?? throw new IOException("חסר בתוכנה: " + name);
        using var r = new StreamReader(s, Encoding.UTF8);
        return r.ReadToEnd();
    }

    private enum State { New, Main, Child, Hidden, Lost }

    /// <summary>One recording: of the page, or of a frame of another site in it.</summary>
    private sealed class Recorder(string? session, int context, string frame, bool top)
    {
        public readonly string? Session = session;
        public readonly int Context = context;
        public readonly string Frame = frame;
        public readonly bool Top = top;
        public State State = State.New;
        /// <summary>Recorded before it was known where the frame is.</summary>
        public readonly List<JsonObject> Waiting = new();
        public readonly Dictionary<int, StringBuilder> Parts = new();
        /// <summary>The recording that has the element which holds this frame, and that element's number there.</summary>
        public Recorder? Holder;
        public long Owner;
        /// <summary>Added to all the numbers. Another one for each whole picture of the frame: with the same ones the phone takes it for one it has.</summary>
        public long Offset;
        public long Root;
        /// <summary>Counts whole pictures: the numbers from before are no longer right.</summary>
        public int Taken;
        public bool Placing;
        /// <summary>What isn't copied, and the whole screen, in pixels of the page.</summary>
        public double Video, Canvas, Screen;
    }

    private readonly Dictionary<(string? Session, int Context), Recorder> _recorders = new();
    private Recorder? _main;
    private int _pages;
    private long _frames;
    /// <summary>Frames of other sites have a "session" each. Known from the start, also while nothing is recorded.</summary>
    private readonly HashSet<string> _sessions = new();

    /// <summary>Listens to the tab from now on. The files are remembered already, for when the tab is shown.</summary>
    public Task StartAsync() => _tab.Call("Network.enable", Buffers());

    private static JsonObject Buffers() => new() { ["maxTotalBufferSize"] = 64_000_000, ["maxResourceBufferSize"] = 20_000_000 };

    /// <summary>Records, from a whole picture of the page on. Also when it already does: then anew.</summary>
    public void Start()
    {
        string[] sessions;
        lock (_gate)
        {
            if (_disposed) return;
            _on = true;
            Clear();
            sessions = _sessions.ToArray();
            foreach (var r in _recorders.Values.ToList()) Loosen(r);
        }
        _ = InstallAll(null);
        foreach (var s in sessions) _ = InstallAll(s);
        _ = LookAtHidden();
    }

    /// <summary>The tab isn't shown any more: the page goes on, and nothing is recorded.</summary>
    public void Stop()
    {
        Recorder[] all;
        lock (_gate)
        {
            if (!_on) return;
            _on = false;
            Clear();
            all = _recorders.Values.ToArray();
            foreach (var r in all) r.Video = r.Canvas = 0;
        }
        foreach (var r in all) _ = Try(r, "btbLive.stop()");
        Measure();
    }

    public void Dispose()
    {
        lock (_gate) { _disposed = true; _on = false; Clear(); _recorders.Clear(); _requests.Clear(); _byUrl.Clear(); }
        _tab.OnFrameEvent -= OnEvent;
    }

    /// <param name="inside">Only the frames in it, and not the page itself.</param>
    private async Task InstallAll(string? session, bool inside = false)
    {
        try
        {
            var r = await _tab.Call("Page.getFrameTree", null, session).ConfigureAwait(false);
            async Task Each(JsonObject t)
            {
                if (t["frame"] is JsonObject f && !(inside && f["parentId"] == null)) await Install(session, f).ConfigureAwait(false);
                foreach (var c in (t["childFrames"] as JsonArray)?.OfType<JsonObject>() ?? Enumerable.Empty<JsonObject>()) await Each(c).ConfigureAwait(false);
            }
            if (r["frameTree"] is JsonObject tree) await Each(tree).ConfigureAwait(false);
        }
        catch { } // the frame is already gone
    }

    private static bool IsWeb(string url) => url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || url.StartsWith("https://", StringComparison.OrdinalIgnoreCase);

    /// <summary>A PDF, a picture or a film that was opened by itself: the browser shows it with a page of its own, which has nothing to copy.</summary>
    private static bool IsText(string mime) => !Regex.IsMatch(mime, "^(image|video|audio)/|pdf", RegexOptions.IgnoreCase);

    /// <summary>Frames may also be empty, or made by the page itself. Never a file of this computer or a page of the browser.</summary>
    private static bool IsFrame(string url) => IsWeb(url) || url.Length == 0 || Regex.IsMatch(url, "^(about|data|blob):", RegexOptions.IgnoreCase);

    private async Task Install(string? session, JsonObject frame)
    {
        if (!_on || frame["id"]?.GetValue<string>() is not { } id) return;
        bool top = session == null && id == _tab.Frame;
        var url = frame["unreachableUrl"] != null ? "chrome-error:" : frame["url"]?.GetValue<string>() ?? "";
        if (top ? !IsWeb(url) : !IsFrame(url)) return;
        bool another = false;
        try
        {
            // The same world, if the frame has it already (the page came back from the browser's memory).
            var r = await _tab.Call("Page.createIsolatedWorld", new JsonObject { ["frameId"] = id, ["worldName"] = World }, session).ConfigureAwait(false);
            int context = r["executionContextId"]!.GetValue<int>();
            lock (_gate)
            {
                if (_disposed) return;
                // Another page may run in another process, where the numbers of the worlds begin again.
                if (!_recorders.TryGetValue((session, context), out var rec) || rec.Frame != id) rec = new Recorder(session, context, id, top);
                if (top && rec != _main)
                {
                    // Another page. What came from the one before is of no use to the phone.
                    another = true;
                    _pages++;
                    _recorders.Clear();
                    _main = rec;
                    rec.State = State.Main;
                    Clear();
                    _ = Task.Run(Measure);
                }
                _recorders[(session, context)] = rec;
            }
            await _tab.Call("Runtime.addBinding", new JsonObject { ["name"] = Binding, ["executionContextId"] = context }, session).ConfigureAwait(false);
            await Run(session, context, Script.Value).ConfigureAwait(false);
            if (!_on) await Run(session, context, "globalThis.btbLive&&btbLive.stop()").ConfigureAwait(false);
            if (another)
            {
                // Frames that were quicker than the page, and those of a page that came back from the browser's memory as it was.
                string[] sessions;
                lock (_gate) sessions = _sessions.ToArray();
                await InstallAll(null, inside: true).ConfigureAwait(false);
                foreach (var s in sessions) await InstallAll(s).ConfigureAwait(false);
            }
        }
        catch (ScriptException ex)
        {
            Log.Write("live page: " + ex.Message);
            if (top) SetCant("fail");
        }
        catch { } // the frame went on to another page meanwhile, and that one gets its own
    }

    private void SetCant(string? why)
    {
        if (Cant == why) return;
        Cant = why;
        CantChanged?.Invoke();
    }

    private sealed class ScriptException(string message) : Exception(message);

    private async Task<JsonNode?> Run(string? session, int context, string expr)
    {
        var r = await _tab.Call("Runtime.evaluate", new JsonObject { ["expression"] = expr, ["contextId"] = context, ["returnByValue"] = true }, session).ConfigureAwait(false);
        if (r["exceptionDetails"] is JsonObject x)
            throw new ScriptException(x["exception"]?["description"]?.GetValue<string>() ?? x["text"]?.GetValue<string>() ?? "script");
        return r["result"]?["value"];
    }

    private Task<JsonNode?> Run(Recorder r, string expr) => Run(r.Session, r.Context, expr);

    private async Task<JsonNode?> Try(Recorder r, string expr)
    {
        try { return await Run(r, expr).ConfigureAwait(false); }
        catch { return null; }
    }

    // ---------------------------------------------------------------- news from the browser

    /// <summary>News from the tab (<paramref name="session"/> is null), or from a frame of another site in it. On the connection's reader: nothing here waits.</summary>
    public void OnEvent(string? session, string method, JsonObject p)
    {
        if (_disposed) return;
        switch (method)
        {
            case "Runtime.bindingCalled":
                if (_on && p["name"]?.GetValue<string>() == Binding && p["executionContextId"]?.GetValue<int>() is { } context)
                    Said(session, context, p["payload"]?.GetValue<string>() ?? "");
                break;
            case "Page.frameNavigated":
                if (p["frame"] is not JsonObject f) return;
                if (session == null && f["parentId"] == null)
                {
                    ForgetFiles(f["loaderId"]?.GetValue<string>() ?? "");
                    var url = f["url"]?.GetValue<string>() ?? "";
                    SetCant(url == "about:blank" || (IsWeb(url) && f["unreachableUrl"] == null && IsText(f["mimeType"]?.GetValue<string>() ?? "")) ? null : "page");
                }
                _ = Install(session, f);
                break;
            case "Page.frameDetached":
                // A film that was closed can't tell that it is gone.
                lock (_gate) foreach (var r in _recorders.Values.Where(r => r.Frame == p["frameId"]?.GetValue<string>())) r.Video = r.Canvas = 0;
                Measure();
                break;
            case "Target.attachedToTarget":
                if (p["targetInfo"]?["type"]?.GetValue<string>() == "iframe" && p["sessionId"]?.GetValue<string>() is { } s) _ = Enter(s);
                break;
            case "Target.detachedFromTarget":
                if (p["sessionId"]?.GetValue<string>() is { } gone)
                    lock (_gate)
                    {
                        _sessions.Remove(gone);
                        foreach (var k in _recorders.Keys.Where(k => k.Session == gone).ToList()) _recorders.Remove(k);
                    }
                break;
            case "Network.requestWillBeSent" or "Network.responseReceived" or "Network.loadingFinished" or "Network.loadingFailed":
                OnNetwork(session, method, p);
                break;
        }
    }

    private async Task Enter(string session)
    {
        lock (_gate) if (!_sessions.Add(session)) return;
        try
        {
            // PageWatch asks for the first one too, and for the frames inside this one. Whoever is second changes nothing.
            await _tab.Call("Page.enable", null, session).ConfigureAwait(false);
            await _tab.Call("Network.enable", Buffers(), session).ConfigureAwait(false);
            if (_on) await InstallAll(session).ConfigureAwait(false);
        }
        catch { } // the frame is already gone
    }

    // ---------------------------------------------------------------- joining the recordings into one page

    private readonly List<string> _out = new();
    private int _outSize;
    /// <summary>What waits begins with a whole picture of the page; and that picture is already there.</summary>
    private bool _start, _whole;
    /// <summary>A picture of the page began since the last <see cref="Clear"/>: changes from before it are about something nobody has.</summary>
    private bool _begun;
    private long _stamp;
    /// <summary>The number the phone knows this picture of the page by. 0: it doesn't have one yet, and nothing it asks for is about it.</summary>
    private long _number;

    private void Clear()
    {
        _out.Clear();
        _outSize = 0;
        _start = _whole = _begun = false;
        _number = 0;
    }

    /// <summary>
    /// The next message for the phone, or null when there is nothing. After one that starts anew, the sender tells its number
    /// with <see cref="Sent"/>: the phone's taps carry it.
    /// </summary>
    public LiveBatch? Take()
    {
        lock (_gate)
        {
            if (_out.Count == 0 || (_start && !_whole)) return null;
            var b = new LiveBatch("[" + string.Join(',', _out) + "]", _start, _pages);
            _out.Clear();
            _outSize = 0;
            _start = false;
            return b;
        }
    }

    public void Sent(long number) { lock (_gate) if (!_start) _number = number; }

    /// <summary>The phone lost something: the whole page again.</summary>
    public void Restart()
    {
        Recorder? m;
        lock (_gate) { m = _main; Clear(); }
        if (m != null) _ = Try(m, "btbLive.full()");
    }

    private void Said(string? session, int context, string text)
    {
        bool news;
        lock (_gate)
        {
            if (!_recorders.TryGetValue((session, context), out var rec)) return;
            JsonObject? e;
            try
            {
                e = JsonNode.Parse(text, null, Deep) as JsonObject;
                if (e?["part"] is JsonArray part)
                {
                    int no = part[0]!.GetValue<int>(), i = part[1]!.GetValue<int>(), n = part[2]!.GetValue<int>();
                    if (!rec.Parts.TryGetValue(no, out var all)) rec.Parts[no] = all = new StringBuilder();
                    all.Append(e["s"]!.GetValue<string>());
                    if (i < n - 1) return;
                    rec.Parts.Remove(no);
                    e = JsonNode.Parse(all.ToString(), null, Deep) as JsonObject;
                }
                if (e == null) return;
                Recorded(rec, e);
            }
            catch (JsonException ex)
            {
                Log.Write("live page: " + ex.Message);
                // A whole page that can't be read (nested too deep) won't get better. A single change that can't: go on without it.
                if (rec != _main || _whole) return;
                _ = Task.Run(() => SetCant("fail"));
                return;
            }
            news = _out.Count > 0 && (!_start || _whole);
        }
        if (news) News?.Invoke();
    }

    private static int Kind(JsonObject e) => e["type"]?.GetValue<int>() ?? -1;
    private static int Source(JsonObject d) => d["source"]?.GetValue<int>() ?? -1;

    private void Recorded(Recorder rec, JsonObject e)
    {
        int kind = Kind(e);
        if (kind == 5 && e["data"]?["tag"]?.GetValue<string>() == "suspects")
        {
            _ = FindClosed(rec);
            return;
        }
        if (kind == 5 && e["data"]?["tag"]?.GetValue<string>() == "uncopied")
        {
            if (e["data"]!["payload"] is not JsonObject u) return;
            // One frame may have had another page before.
            foreach (var r in _recorders.Values.Where(r => r.Frame == rec.Frame)) r.Video = r.Canvas = 0;
            (rec.Video, rec.Canvas, rec.Screen) = (Num(u, "video"), Num(u, "canvas"), Num(u, "screen"));
            _ = Task.Run(Measure);
            return;
        }
        if (kind == 5 && e["data"]?["tag"]?.GetValue<string>() == "failed")
        {
            Log.Write("live page: " + e["data"]?["payload"]?["why"]);
            if (rec == _main) _ = Task.Run(() => SetCant("fail"));
            return;
        }
        if (kind == 2)
        {
            rec.Taken++;
            // The elements have new numbers, so the frames in it have to be found again.
            foreach (var r in _recorders.Values.Where(x => x.Holder == rec).ToList()) Loosen(r);
        }
        switch (rec.State)
        {
            case State.Main:
                if (kind == 4)
                {
                    Clear();
                    _start = _begun = true;
                }
                if (kind == 2) _whole = true;
                Put(e);
                if (kind == 2) PlaceAll();
                break;
            case State.Child:
                PutChild(rec, e);
                break;
            case State.New:
                // The latest whole picture, and what came after it.
                if (kind == 2) rec.Waiting.Clear();
                if (kind == 2 || rec.Waiting.Count > 0) rec.Waiting.Add(e);
                Place(rec);
                break;
            case State.Lost when kind == 2:
                rec.State = State.New;
                rec.Waiting.Add(e);
                Place(rec);
                break;
        }
    }

    /// <summary>It isn't known any more where this frame is (nor the frames in it).</summary>
    private void Loosen(Recorder r)
    {
        if (r.State == State.Main && r == _main) return;
        r.State = State.New;
        r.Holder = null;
        r.Offset = 0;
        r.Waiting.Clear();
        foreach (var c in _recorders.Values.Where(x => x.Holder == r).ToList()) Loosen(c);
    }

    private void PlaceAll()
    {
        foreach (var r in _recorders.Values) if (r.State == State.New) Place(r);
    }

    private void Place(Recorder r)
    {
        if (r.Placing || r.Top) return;
        r.Placing = true;
        _ = Task.Run(() => PlaceAsync(r));
    }

    /// <summary>Finds the element that holds a frame of another site, in the page or in another such frame, and joins it there.</summary>
    private async Task PlaceAsync(Recorder rec)
    {
        try
        {
            for (int i = 0; i < 60; i++)
            {
                Recorder[] holders;
                lock (_gate)
                {
                    if (!_on || rec.State != State.New || !_recorders.ContainsValue(rec)) return;
                    holders = _recorders.Values.Where(x => x != rec && x.Taken > 0 && (x == _main || x.State == State.Child)).ToArray();
                }
                foreach (var h in holders)
                {
                    int taken = h.Taken;
                    long owner = await OwnerIn(h, rec.Frame).ConfigureAwait(false);
                    if (owner <= 0) continue;
                    // A hidden frame (Gmail has several) isn't sent until it can be seen.
                    bool shown = (await Try(h, $"btbLive.shown({owner})").ConfigureAwait(false))?.GetValue<bool>() != false;
                    bool ask;
                    lock (_gate)
                    {
                        if (rec.State != State.New || h.Taken != taken || (h != _main && h.State != State.Child)) break; // changed meanwhile: once more
                        rec.Holder = h;
                        rec.Owner = owner;
                        rec.State = shown ? State.Child : State.Hidden;
                        ask = shown && rec.Waiting.Count == 0;
                        if (shown) foreach (var e in rec.Waiting) PutChild(rec, e);
                        rec.Waiting.Clear();
                    }
                    if (ask) await Try(rec, "btbLive.full()").ConfigureAwait(false);
                    else if (shown) News?.Invoke();
                    return;
                }
                await Task.Delay(100).ConfigureAwait(false);
            }
            // Of a page that was left, most likely. It gets another chance with its next whole picture.
            lock (_gate) if (rec.State == State.New) rec.State = State.Lost;
        }
        catch (Exception ex) { Log.Write("live frame: " + ex.Message); }
        finally
        {
            lock (_gate)
            {
                rec.Placing = false;
                if (rec.State == State.New && _on && _recorders.ContainsValue(rec)) Place(rec);
            }
        }
    }

    private async Task<long> OwnerIn(Recorder h, string frame)
    {
        try
        {
            var o = await _tab.Call("DOM.getFrameOwner", new JsonObject { ["frameId"] = frame }, h.Session).ConfigureAwait(false);
            var n = await _tab.Call("DOM.resolveNode", new JsonObject { ["backendNodeId"] = o["backendNodeId"]!.GetValue<int>(), ["executionContextId"] = h.Context }, h.Session).ConfigureAwait(false);
            var r = await _tab.Call("Runtime.callFunctionOn", new JsonObject
            {
                ["objectId"] = n["object"]!["objectId"]!.GetValue<string>(), ["functionDeclaration"] = "function(){return btbLive.id(this)}", ["returnByValue"] = true,
            }, h.Session).ConfigureAwait(false);
            return r["result"]?["value"]?.GetValue<long>() ?? 0;
        }
        catch { return 0; } // not in this one
    }

    /// <summary>Frames that were hidden, and can be seen now.</summary>
    private async Task LookAtHidden()
    {
        if (Interlocked.Exchange(ref _looking, 1) != 0) return;
        try
        {
            while (_on)
            {
                await Task.Delay(600).ConfigureAwait(false);
                Recorder[] hidden;
                lock (_gate) hidden = _recorders.Values.Where(r => r.State == State.Hidden).ToArray();
                foreach (var r in hidden)
                {
                    if (r.Holder is not { } h || (await Try(h, $"btbLive.shown({r.Owner})").ConfigureAwait(false))?.GetValue<bool>() != true) continue;
                    lock (_gate)
                    {
                        if (r.State != State.Hidden) continue;
                        r.State = State.Child;
                    }
                    await Try(r, "btbLive.full()").ConfigureAwait(false);
                }
            }
        }
        finally { Volatile.Write(ref _looking, 0); }
        if (_on) _ = LookAtHidden(); // turned on again just as this ended
    }

    private int _looking;

    /// <summary>A closed shadow in one of the elements that looked empty: handed to the recording, which takes the page again.</summary>
    private async Task FindClosed(Recorder rec)
    {
        int found = 0;
        try
        {
            int n = (await Run(rec, "btbLive.suspects.length").ConfigureAwait(false))?.GetValue<int>() ?? 0;
            for (int i = 0; i < n; i++)
            {
                var o = await _tab.Call("Runtime.evaluate", new JsonObject { ["expression"] = $"btbLive.suspects[{i}]", ["contextId"] = rec.Context }, rec.Session).ConfigureAwait(false);
                if (o["result"]?["objectId"]?.GetValue<string>() is not { } id) continue;
                var d = await _tab.Call("DOM.describeNode", new JsonObject { ["objectId"] = id, ["depth"] = 1, ["pierce"] = true }, rec.Session).ConfigureAwait(false);
                var shadow = (d["node"]?["shadowRoots"] as JsonArray)?.OfType<JsonObject>().FirstOrDefault(x => x["shadowRootType"]?.GetValue<string>() == "closed");
                if (shadow == null) continue;
                var r = await _tab.Call("DOM.resolveNode", new JsonObject { ["backendNodeId"] = shadow["backendNodeId"]!.GetValue<int>(), ["executionContextId"] = rec.Context }, rec.Session).ConfigureAwait(false);
                await _tab.Call("Runtime.callFunctionOn", new JsonObject
                {
                    ["objectId"] = r["object"]!["objectId"]!.GetValue<string>(), ["functionDeclaration"] = "function(){btbLive.closed(this)}",
                }, rec.Session).ConfigureAwait(false);
                found++;
            }
        }
        catch { } // the page went on
        await Try(rec, $"btbLive.checked({found})").ConfigureAwait(false);
    }

    private void Put(JsonObject e)
    {
        if (!_begun) return;
        // The library drops, without a word, an event that is earlier than the one before it. The page and its frames record
        // at the same time, so the time is given here, always later than the last.
        e["timestamp"] = _stamp = Math.Max(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), _stamp + 1);
        var s = e.ToJsonString(Write);
        _out.Add(s);
        _outSize += s.Length;
        if (_outSize > MaxWaiting && !_start) _ = Task.Run(Restart);
    }

    /// <summary>An event of a frame of another site, as if it happened in the page: with other numbers, and the frame's own page joined to the element that holds it.</summary>
    private void PutChild(Recorder rec, JsonObject e)
    {
        if (!_begun || (_start && !_whole)) return; // its place isn't there yet, and it is found again when it is
        int kind = Kind(e);
        if (e["data"] is not JsonObject d) return;
        if (kind == 2)
        {
            rec.Offset = ++_frames * Step;
            if (d["node"] is not JsonObject top) return;
            Shift(top, "id", rec.Offset);
            rec.Root = top["id"]!.GetValue<long>();
            foreach (var c in Kids(top)) ShiftNode(c, rec);
            d.Remove("node");
            Put(new JsonObject
            {
                ["type"] = 3,
                ["data"] = new JsonObject
                {
                    ["source"] = 0, ["isAttachIframe"] = true, ["removes"] = new JsonArray(), ["texts"] = new JsonArray(), ["attributes"] = new JsonArray(),
                    ["adds"] = new JsonArray(new JsonObject { ["parentId"] = rec.Holder!.Offset + rec.Owner, ["nextId"] = null, ["node"] = top }),
                },
            });
            return;
        }
        if (rec.Offset == 0) return;
        if (kind == 5)
        {
            if (d["payload"] is JsonObject load) Shift(load, "id", rec.Offset);
            Put(e);
            return;
        }
        if (kind != 3 || Source(d) == 4) return; // the frame's size is known from the element that holds it
        foreach (var k in new[] { "id", "styleId", "parentId" }) Shift(d, k, rec.Offset);
        if (d["styleIds"] is JsonArray ids) d["styleIds"] = new JsonArray(ids.Select(x => (JsonNode)(x!.GetValue<long>() + rec.Offset)).ToArray());
        foreach (var s in Items(d, "styles")) Shift(s, "styleId", rec.Offset);
        if (Source(d) == 0)
        {
            foreach (var list in new[] { "removes", "texts", "attributes" })
                foreach (var x in Items(d, list))
                {
                    Shift(x, "id", rec.Offset);
                    Shift(x, "parentId", rec.Offset);
                }
            foreach (var a in Items(d, "adds"))
            {
                foreach (var k in new[] { "parentId", "nextId", "previousId" }) Shift(a, k, rec.Offset);
                if (a["node"] is JsonObject n) ShiftNode(n, rec);
            }
        }
        Put(e);
    }

    private static IEnumerable<JsonObject> Items(JsonObject o, string key) => (o[key] as JsonArray)?.OfType<JsonObject>() ?? Enumerable.Empty<JsonObject>();
    private static IEnumerable<JsonObject> Kids(JsonObject node) => Items(node, "childNodes");

    private static void Shift(JsonObject o, string key, long by)
    {
        if (o[key] is JsonValue v && v.TryGetValue<long>(out var id) && id > 0) o[key] = id + by;
    }

    private static void ShiftNode(JsonObject n, Recorder rec)
    {
        Shift(n, "id", rec.Offset);
        if (n["rootId"] != null) Shift(n, "rootId", rec.Offset);
        else n["rootId"] = rec.Root;
        foreach (var c in Kids(n)) ShiftNode(c, rec);
    }

    // ---------------------------------------------------------------- the phone's finger

    private Task _queue = Task.CompletedTask;

    /// <summary>"node-tap" and "node-scroll" (PROTOCOL.md section 7), one after the other in the order they came.</summary>
    public void Input(JsonObject ev)
    {
        var copy = (JsonObject)ev.DeepClone();
        lock (_gate)
            _queue = _queue.ContinueWith(async _ =>
            {
                try
                {
                    if (copy["t"]?.GetValue<string>() == "node-scroll") await Scroll(copy, copy["d"]?.GetValue<long>() ?? 0).ConfigureAwait(false);
                    else await Tap(copy).ConfigureAwait(false);
                }
                catch (Exception ex) { Log.Write("live tap: " + ex.Message); }
            }, TaskScheduler.Default).Unwrap();
    }

    /// <summary>Whose element this is. Null when the phone still shows a page that is gone: the same number may be something else now.</summary>
    private Recorder? Of(long number, long id)
    {
        lock (_gate)
        {
            if (number == 0 || number != _number || id <= 0) return null;
            long offset = id / Step * Step;
            return offset == 0 ? _main : _recorders.Values.FirstOrDefault(r => r.State == State.Child && r.Offset == offset);
        }
    }

    private static double Num(JsonObject o, string key)
    {
        double v = o[key]?.GetValue<double>() ?? 0;
        return double.IsFinite(v) ? v : 0;
    }

    private static string Js(double v) => v.ToString("R", System.Globalization.CultureInfo.InvariantCulture);

    private async Task Scroll(JsonObject o, long number)
    {
        long id = o["n"]?.GetValue<long>() ?? 0;
        if (Of(number, id) is not { } rec) return;
        // Only what belongs in an anchor goes into the script, and not whatever came.
        string anchor = "undefined";
        if (o["a"] is JsonObject a)
            anchor = a["edge"]?.GetValue<string>() switch
            {
                "top" => "{edge:'top'}",
                "end" => "{edge:'end'}",
                _ => $"{{at:{(a["at"]?.GetValue<long>() ?? 0) - rec.Offset},f:{Js(Num(a, "f"))},v:{Js(Num(a, "v"))}}}",
            };
        await Run(rec, $"btbLive.scroll({id - rec.Offset},{Js(Num(o, "x"))},{Js(Num(o, "y"))},{anchor})").ConfigureAwait(false);
    }

    private async Task Tap(JsonObject o)
    {
        long number = o["d"]?.GetValue<long>() ?? 0, id = o["n"]?.GetValue<long>() ?? 0;
        // First the place, and then the tap in it.
        foreach (var s in Items(o, "s")) await Scroll(s, number).ConfigureAwait(false);
        if (Of(number, id) is not { } rec) return;
        var at = await Run(rec, $"btbLive.where({id - rec.Offset},{Math.Max(0, (int)Num(o, "box"))},{Js(Num(o, "fx"))},{Js(Num(o, "fy"))})").ConfigureAwait(false) as JsonObject;
        // From the frame out to the page.
        for (var r = rec; at != null && r.Holder is { } h; r = h)
            at = await Run(h, $"btbLive.box({r.Owner},{Js(Num(at, "x"))},{Js(Num(at, "y"))})").ConfigureAwait(false) as JsonObject;
        if (at == null) return;
        await _tab.Call("Input.dispatchTouchEvent", new JsonObject
        {
            ["type"] = "touchStart", ["touchPoints"] = new JsonArray(new JsonObject { ["x"] = Num(at, "x"), ["y"] = Num(at, "y") }),
        }).ConfigureAwait(false);
        await _tab.Call("Input.dispatchTouchEvent", new JsonObject { ["type"] = "touchEnd", ["touchPoints"] = new JsonArray() }).ConfigureAwait(false);
    }

    /// <summary>Something changed that the page doesn't know of (the marks of a search): looked at now, and not at the next regular check.</summary>
    public void Look()
    {
        if (_on && _main is { } m) _ = Try(m, "btbLive.poll()");
    }

    /// <summary>For the tests and the log.</summary>
    public override string ToString()
    {
        lock (_gate) return $"on={_on} cant={Cant} begun={_begun} start={_start} whole={_whole} number={_number} out={_out.Count} main={_main?.Context} [" + string.Join(' ', _recorders.Values.Select(r => $"{r.Context}:{r.State}:{r.Taken}")) + "]";
    }

    /// <summary>Runs a script next to ours, in the page itself. For the tests.</summary>
    internal Task<JsonNode?> InPage(string expr) => _main is { } m ? Run(m, expr) : Task.FromResult<JsonNode?>(null);

    /// <summary>Adds up what the page and its frames said. In steps, so that scrolling doesn't bring news without end.</summary>
    private void Measure()
    {
        lock (_gate)
        {
            // Only the page itself knows how large the screen is.
            double all = _tab.Page.W * (double)_tab.Page.H, video = 0, canvas = 0;
            if (_main is { Screen: > 0 } m) all = m.Screen;
            if (_on && all > 0)
                foreach (var r in _recorders.Values.Where(r => r == _main || r.State != State.Hidden))
                {
                    video += r.Video;
                    canvas += r.Canvas;
                }
            static double Step(double v) => Math.Round(Math.Clamp(v, 0, 1) * 20) / 20;
            var now = (Step(video / Math.Max(1, all)), Step(canvas / Math.Max(1, all)));
            if (now == Uncopied) return;
            Uncopied = now;
        }
        UncopiedChanged?.Invoke();
    }

    // ---------------------------------------------------------------- files

    /// <summary>One file that the page asked for.</summary>
    private sealed class Request(string? session, string id)
    {
        public readonly string? Session = session;
        public readonly string Id = id;
        public string Type = "", Mime = "", Frame = "", Loader = "";
        public readonly TaskCompletionSource<bool> Done = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public readonly List<string> Urls = new();
    }

    private readonly Dictionary<(string? Session, string Id), Request> _requests = new();
    private readonly Dictionary<string, Request> _byUrl = new();

    /// <summary>Only what is needed to draw the page. Not the page's own text (it has more in it than what is shown), its scripts, or its data.</summary>
    private static bool IsPart(string type) => type is "Stylesheet" or "Image" or "Font" or "Other";

    private static string Bare(string url) => url.Split('#')[0];

    private void OnNetwork(string? session, string method, JsonObject p)
    {
        var id = p["requestId"]?.GetValue<string>() ?? "";
        lock (_gate)
        {
            if (method == "Network.requestWillBeSent")
            {
                var url = Bare(p["request"]?["url"]?.GetValue<string>() ?? "");
                var type = p["type"]?.GetValue<string>() ?? "";
                if (!IsWeb(url) || !IsPart(type)) return;
                if (!_requests.TryGetValue((session, id), out var q)) _requests[(session, id)] = q = new Request(session, id);
                q.Type = type;
                q.Frame = p["frameId"]?.GetValue<string>() ?? "";
                q.Loader = p["loaderId"]?.GetValue<string>() ?? "";
                q.Urls.Add(url); // more than one when the site sent it on to another address
                _byUrl[url] = q;
                return;
            }
            if (!_requests.TryGetValue((session, id), out var r)) return;
            if (method == "Network.responseReceived") r.Mime = p["response"]?["mimeType"]?.GetValue<string>() ?? "";
            else r.Done.TrySetResult(method == "Network.loadingFinished");
        }
    }

    /// <summary>Another page: the files of the one before are not its files.</summary>
    private void ForgetFiles(string loader)
    {
        lock (_gate)
            foreach (var (k, r) in _requests.Where(x => x.Value.Loader != loader).ToList())
            {
                _requests.Remove(k);
                r.Done.TrySetResult(false);
                foreach (var u in r.Urls) if (_byUrl.TryGetValue(u, out var now) && now == r) _byUrl.Remove(u);
            }
    }

    /// <summary>
    /// A file for the phone: only one that this page itself loaded. Nothing is brought from the internet for the phone's request.
    /// </summary>
    /// <param name="width">How wide a picture is shown, in the phone's pixels. 0: not known (a background), and then as the page.</param>
    /// <param name="have">The tag of what the phone has already.</param>
    public async Task<LiveFile> File(string url, int width, string? have)
    {
        try
        {
            url = Bare(url);
            if (url.StartsWith("https://btb.local/r/", StringComparison.Ordinal)) url = Bare(Uri.UnescapeDataString(url[20..]));
            (byte[] Body, string Mime, string Type)? got =
                url.StartsWith("https://btb.local/c/", StringComparison.Ordinal) ? await Sheet(url[20..]).ConfigureAwait(false)
                : url.StartsWith("https://btb.local/d/", StringComparison.Ordinal) ? await Embedded(url[20..]).ConfigureAwait(false)
                : IsWeb(url) ? await Loaded(url).ConfigureAwait(false) : null;
            if (got is not { } f) return LiveFile.None;
            var body = f.Body;
            string mime = f.Mime.Length > 0 ? f.Mime : "application/octet-stream";
            int fw = 0, fh = 0;
            if (f.Type == "Stylesheet" || mime == "text/css")
            {
                mime = "text/css; charset=utf-8";
                body = Encoding.UTF8.GetBytes(Named(Encoding.UTF8.GetString(body)));
            }
            else if (mime.StartsWith("image/", StringComparison.Ordinal) && !mime.Contains("svg") && !mime.Contains("gif") && body.Length >= 6000)
            {
                int most = Math.Clamp(width > 0 ? width : _tab.Page.W * 2, 16, 4096);
                if (await _shrink(body, most).ConfigureAwait(false) is { } s && s.Body.Length < body.Length * 9L / 10)
                {
                    (body, fw, fh) = s;
                    mime = "image/webp";
                }
            }
            var tag = Convert.ToHexString(SHA256.HashData(body), 0, 8);
            if (tag == have) return new LiveFile(304, mime, Tag: tag);
            bool text = mime.StartsWith("text/", StringComparison.Ordinal) || mime.Contains("svg") || mime.Contains("json") || mime.Contains("xml");
            if (!text || body.Length < 200) return new LiveFile(200, mime, body, false, fw, fh, tag);
            var small = new MemoryStream();
            using (var z = new DeflateStream(small, CompressionLevel.Optimal, true)) z.Write(body);
            return new LiveFile(200, mime, small.ToArray(), true, fw, fh, tag);
        }
        catch (Exception ex)
        {
            Log.Write("live file: " + ex.Message);
            return LiveFile.None;
        }
    }

    private static byte[] Bytes(JsonObject r, string key) =>
        r["base64Encoded"]?.GetValue<bool>() == true ? Convert.FromBase64String(r[key]!.GetValue<string>()) : Encoding.UTF8.GetBytes(r[key]!.GetValue<string>());

    private async Task<(byte[], string, string)?> Loaded(string url)
    {
        Request? q = null;
        for (int i = 0; i < 10; i++)
        {
            // The page asks for it at about the same time as the phone.
            lock (_gate) if (_byUrl.TryGetValue(url, out q)) break;
            await Task.Delay(100).ConfigureAwait(false);
        }
        if (q == null) return await FromTree(url).ConfigureAwait(false);
        try { if (!await q.Done.Task.WaitAsync(TimeSpan.FromSeconds(20)).ConfigureAwait(false)) return null; }
        catch (TimeoutException) { return null; }
        try
        {
            var r = await _tab.Call("Network.getResponseBody", new JsonObject { ["requestId"] = q.Id }, q.Session).ConfigureAwait(false);
            return (Bytes(r, "body"), q.Mime, q.Type);
        }
        catch (IOException) { return await FromTree(url).ConfigureAwait(false); } // no longer kept there
    }

    /// <summary>A file that was loaded before we listened, or whose page came back from the browser's memory: from the page's own list of files.</summary>
    private async Task<(byte[], string, string)?> FromTree(string url)
    {
        string?[] sessions;
        lock (_gate) sessions = _sessions.Prepend(null).ToArray();
        foreach (var s in sessions)
            try
            {
                var r = await _tab.Call("Page.getResourceTree", null, s).ConfigureAwait(false);
                IEnumerable<(string Frame, JsonObject File)> All(JsonObject t) =>
                    Items(t, "resources").Select(x => (t["frame"]!["id"]!.GetValue<string>(), x)).Concat(Items(t, "childFrames").SelectMany(All));
                foreach (var (frame, x) in All(r["frameTree"]!.AsObject()))
                {
                    var type = x["type"]?.GetValue<string>() ?? "";
                    if (x["url"]?.GetValue<string>() is not { } u || Bare(u) != url || !IsPart(type) || x["failed"]?.GetValue<bool>() == true) continue;
                    var c = await _tab.Call("Page.getResourceContent", new JsonObject { ["frameId"] = frame, ["url"] = u }, s).ConfigureAwait(false);
                    return (Bytes(c, "content"), x["mimeType"]?.GetValue<string>() ?? "", type);
                }
            }
            catch { } // that frame is gone, or doesn't have it any more
        return null;
    }

    /// <summary>Asks the recordings, one after the other, for a long text that one of them has.</summary>
    private async Task<string?> Ask(Func<int, string> expr)
    {
        Recorder[] all;
        lock (_gate) all = _recorders.Values.Where(r => r == _main || r.State == State.Child).ToArray();
        foreach (var r in all)
        {
            var text = new StringBuilder();
            while (await Try(r, expr(text.Length)).ConfigureAwait(false) is JsonValue v && v.TryGetValue<string>(out var part))
            {
                text.Append(part);
                if (part.Length < 300_000) return text.ToString();
            }
        }
        return null;
    }

    private async Task<(byte[], string, string)?> Sheet(string name)
    {
        if (!Regex.IsMatch(name, "^[a-z0-9]{1,40}$")) return null;
        return await Ask(from => $"btbLive.sheet('{name}',{from})").ConfigureAwait(false) is { } css ? (Encoding.UTF8.GetBytes(css), "text/css", "") : null;
    }

    private async Task<(byte[], string, string)?> Embedded(string name)
    {
        var at = Regex.Match(name, "^([a-z0-9]{1,20})/([0-9]{1,9})$");
        if (!at.Success || await Ask(from => $"btbLive.embedded('{at.Groups[1].Value}',{at.Groups[2].Value},{from})").ConfigureAwait(false) is not { } url) return null;
        int comma = url.IndexOf(',');
        if (comma < 5) return null;
        var head = url[5..comma].Split(';');
        var body = head.Contains("base64") ? Convert.FromBase64String(Uri.UnescapeDataString(url[(comma + 1)..])) : Encoding.UTF8.GetBytes(Uri.UnescapeDataString(url[(comma + 1)..]));
        return (body, head[0], "Image");
    }

    /// <summary>As in source.js: the font that Windows takes for a general name is written before it, because the phone has one under that name.</summary>
    internal static string Named(string css) => FontRule.Replace(css, m => m.Groups[2].Value is var v && (v.Contains("serif") || v.Contains("system-ui"))
        ? m.Groups[1].Value + General.Replace(v, x => x.Value switch
        {
            "sans-serif" => "Arial,sans-serif",
            "serif" => "\"Times New Roman\",serif",
            "system-ui" => "\"Segoe UI\",system-ui",
            _ => x.Value,
        })
        : m.Value);

    private static readonly Regex FontRule = new(@"((?:font(?:-family)?|--[\w-]+)\s*:)([^;{}]*)", RegexOptions.Compiled);
    private static readonly Regex General = new(@"""[^""]*""|'[^']*'|(?<![\w-])(?:sans-serif|serif|system-ui)(?![\w-])", RegexOptions.Compiled);
}
