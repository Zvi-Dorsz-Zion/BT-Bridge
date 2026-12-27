using System.Text.Json.Nodes;
using System.Threading.Channels;
using BtBridge.Core.GoogleMail;

namespace BtBridge.Core.Gemini;

/// <summary>
/// Gemini for the phone, with the account that is signed in in the separate browser. Nothing of it is ever seen on the computer.
/// One for each channel (Apps.cs).
/// <para>From the phone: sync, warm, list, chat, modes, up, send, stop, name, del. To it: status, say (the answer while it is
/// being written), and an answer with the same "id" to each request. All of it is in PROTOCOL.md, section 14.</para>
/// </summary>
public sealed class GeminiService : IAppService
{
    /// <summary>Makes the source, by the browser and the downloads folder. Settable for the tests.</summary>
    public static Func<string, string, IGemini> Source { get; set; } = (browser, downloads) => new GeminiPage(browser, downloads);

    /// <summary>What the phone has just left, for when it comes back. By browser.</summary>
    private static readonly KeptPages<IGemini> Kept = new("gemini page", s => s.Alive, s => s.Dispose());

    private const string Site = "gemini.google.com";
    private const int MaxFile = 20 * 1024 * 1024, MaxFiles = 10, MaxText = 100_000;
    /// <summary>How often the phone gets more of an answer. Each time costs a radio message, and only what was added goes in it.</summary>
    private const int SayMs = 350;

    private readonly AppChannel _channel;
    private readonly AppSettings _settings;
    private readonly Func<bool>? _here;
    private readonly CancellationTokenSource _stop = new();
    private readonly SemaphoreSlim _wake = new(0, 1), _reading = new(3);
    /// <summary>Questions one after the other: there is one page. And small changes, which don't wait for an answer that is being written.</summary>
    private readonly Channel<Func<Task>> _asks = Channel.CreateUnbounded<Func<Task>>(), _changes = Channel.CreateUnbounded<Func<Task>>();
    private readonly object _telling = new();
    private int _over;

    private volatile IGemini? _source;
    private string _browser = "", _status = "מתחבר…", _statusSent = "";
    private volatile bool _ok;
    /// <summary>"login" or "consent" when somebody has to do something in the browser's window.</summary>
    private volatile string _needs = "";
    private long _retryAt;

    /// <summary>Files on their way from the phone, and those that came whole.</summary>
    private readonly Dictionary<string, MemoryStream> _coming = new();
    private readonly Dictionary<string, (string Name, string Type, byte[] Data)> _files = new();
    /// <summary>Questions that the phone took back before their turn came.</summary>
    private readonly HashSet<string> _dropped = new();
    private volatile string _now = "";

    private static SentBook Sent => SentBook.Of("gemini");

    public GeminiService(AppChannel channel, Bridge bridge)
    {
        if (!channel.Sites.Contains(Site)) throw new RemoteException("denied", "האפליקציה לא קיבלה אישור לג'מיני");
        _channel = channel;
        _settings = bridge.Settings;
        _here = Apps.StillHere(channel, bridge);
        _ = Task.Run(Loop);
        _ = Task.Run(() => Work(_asks));
        _ = Task.Run(() => Work(_changes));
    }

    public void Dispose()
    {
        // Once: a page that stays may already be in the hands of the next channel.
        if (Interlocked.Exchange(ref _over, 1) != 0) return;
        _stop.Cancel();
        _asks.Writer.TryComplete();
        _changes.Writer.TryComplete();
        if (_source is not { } s) return;
        // Who doesn't let the app work in the background wants the browser closed when it isn't seen.
        if (_ok && _here != null) Kept.Add(_browser, s, _here); else s.Dispose();
    }

    private void Wake() { try { if (_wake.CurrentCount == 0) _wake.Release(); } catch (SemaphoreFullException) { } }

    private void Send(string t, JsonObject o)
    {
        o["t"] = t;
        _channel.Send(o);
    }

    private async Task Work(Channel<Func<Task>> work)
    {
        try { await foreach (var f in work.Reader.ReadAllAsync(_stop.Token)) await f(); }
        catch (OperationCanceledException) { }
    }

    // ---------------------------------------------------------------- the account

    private async Task Loop()
    {
        var ct = _stop.Token;
        try
        {
            while (true)
            {
                try
                {
                    // It ended with the browser (a window for signing in was opened on the computer), or another browser was chosen.
                    if (_ok && (_source is not { Alive: true } || _browser != _settings.Browser)) Fall("מתחבר שוב…", "");
                    if (_ok) _source?.Rest();
                    else if (Environment.TickCount64 >= _retryAt) await Connect(ct);
                }
                catch (Exception ex) when (!ct.IsCancellationRequested)
                {
                    var needs = ex is RemoteException { Code: "login" or "consent" } r ? r.Code : "";
                    Fall(Heb.Of(ex), needs);
                    // Whoever signs in from the phone does it in another tab, so this one has to look again.
                    _retryAt = Environment.TickCount64 + (needs.Length > 0 ? 20_000 : 10_000);
                    Log.Write("gemini: " + _status);
                }
                Tell();
                await _wake.WaitAsync(1500, ct);
            }
        }
        catch (OperationCanceledException) { }
    }

    private void Fall(string status, string needs)
    {
        _ok = false;
        _status = status;
        _needs = needs;
        _source?.Dispose();
        _source = null;
    }

    private async Task Connect(CancellationToken ct)
    {
        var exe = BrowserHost.FindBrowser(_settings.Browser);
        if (exe == null)
        {
            _status = "לא נמצא במחשב דפדפן כרום או אדג'";
            _retryAt = Environment.TickCount64 + 30_000;
            return;
        }
        if (BrowserHost.IsWindowOpen(exe))
        {
            _needs = "";
            _status = "החלון של הדפדפן פתוח במחשב. אחרי שתסיים סגור אותו שם";
            _retryAt = Environment.TickCount64 + 2_000;
            return;
        }
        if (_needs.Length == 0) _status = "פותח את ג'מיני…";
        Tell();
        _browser = _settings.Browser;
        var source = Kept.Take(_browser) ?? Source(_browser, _settings.DownloadDir);
        _source = source;
        try
        {
            await source.OpenAsync(ct);
            ct.ThrowIfCancellationRequested();
        }
        catch when (ct.IsCancellationRequested)
        {
            source.Dispose(); // the phone left just now
            throw;
        }
        _needs = "";
        _status = "מחובר";
        _ok = true;
        Log.Write("gemini: ready");
    }

    private void Tell(bool always = false)
    {
        if (_stop.IsCancellationRequested) return;
        lock (_telling)
        {
            var o = new JsonObject { ["ok"] = _ok, ["msg"] = _status, ["needs"] = _needs, ["login"] = _needs.Length > 0 ? GeminiPage.Home : "" };
            var text = o.ToJsonString();
            if (text == _statusSent && !always) return;
            _statusSent = text;
            Send("status", o);
        }
    }

    // ---------------------------------------------------------------- requests

    public void OnMessage(JsonObject m)
    {
        switch (m["t"]?.ToString())
        {
            case "sync":
                Tell(always: true);
                if (!_ok) _retryAt = 0;
                Wake();
                break;
            case "warm":
                if (_ok && _source is { } s)
                    _ = Task.Run(async () =>
                    {
                        // Only so that the question will go out sooner. What is wrong will be told then.
                        try { await s.WarmAsync(_stop.Token); }
                        catch (Exception ex) { if (!_stop.IsCancellationRequested) Log.Write("gemini warm: " + ex.GetType().Name); }
                    });
                break;
            case "list": Read(m, List); break;
            case "chat": Read(m, Chat); break;
            case "modes": Read(m, Modes); break;
            case "up": Up(m); break;
            case "send": _asks.Writer.TryWrite(() => Answer(m, Ask, 20)); break;
            case "stop": Read(m, Stop); break;
            case "name": _changes.Writer.TryWrite(() => Answer(m, Rename)); break;
            case "del": _changes.Writer.TryWrite(() => Answer(m, Delete)); break;
        }
    }

    private void Read(JsonObject m, Func<IGemini, JsonObject, CancellationToken, Task<JsonObject>> f) => _ = Task.Run(async () =>
    {
        try { await _reading.WaitAsync(_stop.Token); } catch (OperationCanceledException) { return; }
        try { await Answer(m, f); }
        finally { _reading.Release(); }
    });

    private async Task Answer(JsonObject m, Func<IGemini, JsonObject, CancellationToken, Task<JsonObject>> f, int minutes = 3)
    {
        JsonObject o;
        try
        {
            if (!_ok || _source is not { } s) throw new RemoteException("busy", _status);
            using var time = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            time.CancelAfter(TimeSpan.FromMinutes(minutes));
            try { o = await f(s, m, time.Token); }
            catch (OperationCanceledException) when (!_stop.IsCancellationRequested) { throw new RemoteException("slow", "ג'מיני לא ענה בזמן"); }
            o["ok"] = true;
        }
        catch (Exception ex)
        {
            if (_stop.IsCancellationRequested) return;
            var code = (ex as RemoteException)?.Code ?? "io";
            // The account was signed out, or the filter asks again: that is a state, and not only of this request.
            if (code is "login" or "consent")
            {
                Fall(ex.Message, code);
                _retryAt = Environment.TickCount64 + 20_000;
                Tell();
            }
            o = new JsonObject { ["ok"] = false, ["code"] = code, ["err"] = Heb.Of(ex) };
        }
        o["id"] = m["id"]?.DeepClone();
        Send("answer", o);
    }

    private static async Task<JsonObject> List(IGemini s, JsonObject m, CancellationToken ct)
    {
        var (chats, more) = await s.ListAsync(Math.Clamp((int)m["n"].Long(), 10, 50), m["more"].Str(), ct);
        return new JsonObject
        {
            ["items"] = new JsonArray(chats.Select(c => (JsonNode?)new JsonObject { ["c"] = c.Id, ["s"] = c.Title, ["at"] = c.Time }).ToArray()), ["more"] = more,
        };
    }

    private static async Task<JsonObject> Chat(IGemini s, JsonObject m, CancellationToken ct)
    {
        var (turns, more) = await s.ChatAsync(m["c"].Str(), Math.Clamp((int)m["n"].Long(), 1, 20), m["more"].Str(), ct);
        return new JsonObject { ["items"] = new JsonArray(turns.Select(t => (JsonNode?)t.ToJson()).ToArray()), ["more"] = more };
    }

    private static async Task<JsonObject> Modes(IGemini s, JsonObject m, CancellationToken ct) => new()
    {
        ["items"] = new JsonArray((await s.ModesAsync(ct)).Select(x => (JsonNode?)new JsonObject { ["k"] = x.Id, ["n"] = x.Name, ["d"] = x.About, ["on"] = x.On }).ToArray()),
    };

    private async Task<JsonObject> Stop(IGemini s, JsonObject m, CancellationToken ct)
    {
        var key = m["key"].Str();
        // It didn't begin yet: then it won't.
        if (_now != key) lock (_dropped) _dropped.Add(key);
        else await s.StopAsync(ct);
        return new JsonObject();
    }

    private static async Task<JsonObject> Rename(IGemini s, JsonObject m, CancellationToken ct)
    {
        var title = m["s"].Str().Trim();
        if (title.Length is 0 or > 200) throw new RemoteException("bad", "השם ריק או ארוך מדי");
        await s.RenameAsync(m["c"].Str(), title, ct);
        return new JsonObject();
    }

    private static async Task<JsonObject> Delete(IGemini s, JsonObject m, CancellationToken ct)
    {
        await s.DeleteAsync(m["c"].Str(), ct);
        return new JsonObject();
    }

    /// <summary>One piece of a file. It stays here until the question that it belongs to goes out.</summary>
    private void Up(JsonObject m)
    {
        var o = new JsonObject { ["ok"] = true, ["id"] = m["id"]?.DeepClone() };
        try
        {
            var key = m["key"].Str();
            bool end = m["end"]?.GetValue<bool>() == true;
            lock (_files)
            {
                if (m["off"].Long() == 0)
                {
                    // It came whole in an earlier try.
                    if (_files.ContainsKey(key)) { o["have"] = true; end = false; }
                    else _coming[key] = new MemoryStream();
                }
                if (o["have"] == null)
                {
                    if (!_coming.TryGetValue(key, out var s) || s.Length != m["off"].Long()) throw new RemoteException("file", "העברת הקובץ נקטעה");
                    s.Write(Convert.FromBase64String(m["data"].Str()));
                    if (s.Length > MaxFile) { _coming.Remove(key); throw new RemoteException("big", "אפשר לצרף קובץ של עד 20 מ״ב"); }
                    if (end)
                    {
                        _coming.Remove(key);
                        _files[key] = (m["name"].Str(), m["ty"].Str(), s.ToArray());
                    }
                }
            }
        }
        catch (Exception ex) when (ex is RemoteException or FormatException or InvalidOperationException)
        {
            o["ok"] = false;
            o["code"] = (ex as RemoteException)?.Code ?? "bad";
            o["err"] = Heb.Of(ex);
        }
        Send("answer", o);
    }

    // ---------------------------------------------------------------- a question

    private async Task<JsonObject> Ask(IGemini s, JsonObject m, CancellationToken ct)
    {
        string key = m["key"].Str(), chat = m["c"].Str(), text = m["q"].Str().Trim();
        if (key.Length == 0) throw new RemoteException("bad", "שאלה בלי מזהה");
        if (text.Length is 0 or > MaxText) throw new RemoteException("bad", text.Length == 0 ? "השאלה ריקה" : "השאלה ארוכה מדי");
        // An older connection of the same phone may still be in the middle of the same question.
        using var held = await Sent.HoldAsync(key, ct);
        if (Sent.Done(key)?.Split('\n') is { Length: 2 } was)
        {
            var (turns, _) = await s.ChatAsync(was[0], 20, "", ct);
            return Result(turns.Find(t => t.Id == was[1]) ?? throw new RemoteException("notfound", "השאלה כבר נשלחה, אבל לא נמצאה בשיחה"));
        }
        if (Sent.Tried(key) is > 0 and var since)
        {
            // It isn't known how that ended: first a look whether it is there.
            if (await s.FindAsync(chat, text, since, ct) is { } there)
            {
                Sent.End(key, there.Chat + "\n" + there.Id);
                Forget(m);
                return Result(there);
            }
            Sent.Drop(key);
        }
        lock (_dropped) if (_dropped.Remove(key)) throw new RemoteException("stopped", "השאלה בוטלה לפני שנשלחה");
        var ask = new GeminiAsk { Chat = chat, Text = text, Mode = m["mode"].Str() };
        var files = m["files"].All().Select(f => f.Str()).ToList();
        if (files.Count > MaxFiles) throw new RemoteException("bad", $"אפשר לצרף עד {MaxFiles} קבצים");
        lock (_files)
            foreach (var f in files) ask.Files.Add(_files.TryGetValue(f, out var x) ? x : throw new RemoteException("file", "הקובץ המצורף צריך לעלות שוב"));
        _now = key;
        var say = new Teller(this, key);
        try
        {
            var t = await s.SendAsync(ask, () => Sent.Begin(key), say.Say, ct);
            Sent.End(key, t.Chat + "\n" + t.Id);
            Forget(m);
            return Result(t);
        }
        // It is certain that Google didn't take it, so another try may send it.
        catch (RemoteException ex) when (ex.Code is "blocked" or "consent" or "refused") { Sent.Drop(key); throw; }
        finally
        {
            say.Dispose();
            _now = "";
        }
    }

    private static JsonObject Result(GeminiTurn t) => new() { ["c"] = t.Chat, ["turn"] = t.ToJson() };

    private void Forget(JsonObject m) { lock (_files) foreach (var f in m["files"].All()) _files.Remove(f.Str()); }

    /// <summary>Passes on an answer that is being written, a few times a second, and only what isn't on the phone yet.</summary>
    private sealed class Teller : IDisposable
    {
        private readonly GeminiService _to;
        private readonly string _key;
        private readonly Timer _timer;
        private readonly object _lock = new();
        private string _chat = "", _text = "", _model = "", _had = "", _hadChat = "", _hadModel = "";
        private bool _over;

        public Teller(GeminiService to, string key)
        {
            _to = to;
            _key = key;
            _timer = new Timer(_ => Pass(), null, SayMs, SayMs);
        }

        public void Say(string chat, string text, string model) { lock (_lock) (_chat, _text, _model) = (chat, text, model); }

        private void Pass()
        {
            lock (_lock)
            {
                if (_over) return;
                var text = GeminiWords.Clean(_text).Text;
                if (text == _had && _chat == _hadChat && _model == _hadModel) return;
                // Google sometimes changes also what it already wrote.
                int same = 0;
                while (same < text.Length && same < _had.Length && text[same] == _had[same]) same++;
                // Not in the middle of one sign that takes two places.
                if (same > 0 && char.IsHighSurrogate(text[same - 1])) same--;
                _to.Send("say", new JsonObject { ["key"] = _key, ["c"] = _chat, ["m"] = _model, ["from"] = same, ["a"] = text[same..] });
                (_had, _hadChat, _hadModel) = (text, _chat, _model);
            }
        }

        public void Dispose()
        {
            _timer.Dispose();
            lock (_lock) _over = true;
        }
    }
}
