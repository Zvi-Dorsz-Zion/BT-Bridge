using System.Text.Json.Nodes;
using System.Threading.Channels;

namespace BtBridge.Core.GoogleMail;

/// <summary>
/// "גשר מייל": reads and writes mail for the phone, from the accounts that are signed in in the separate browser. Nothing of it is
/// ever seen on the computer. One for each channel (Apps.cs).
/// <para>From the phone: sync, list, thread, act, up, send, draft, acc-add, acc-del. To it: status, rows (what is new or changed in
/// the inbox), labels, login, and an answer with the same "id" to each request. All of it is in PROTOCOL.md, section 13.</para>
/// </summary>
public sealed class MailService : IAppService
{
    /// <summary>Makes the source of an account, by the browser, the downloads folder and the account's number. Settable for the tests.</summary>
    public static Func<string, string, int, IMailSource> Source { get; set; } = (browser, downloads, index) => new GmailSource(browser, downloads, index);

    /// <summary>What the phone has just left, for when it comes back. By browser and account.</summary>
    private static readonly KeptPages<IMailSource> Kept = new("mail page", s => s.Alive, s => s.Dispose());

    private const string Site = "mail.google.com";
    private const int InboxRows = 25, MaxFile = 25 * 1024 * 1024;

    private sealed class Account(int index)
    {
        public readonly int Index = index;
        public string Browser = "";
        public IMailSource? Source;
        public volatile MailUser? User;
        public volatile bool Ok;
        public bool NeedsLogin;
        public string Status = "מתחבר…";
        public long RetryAt, PolledAt = long.MinValue / 2;
        public int Polling;
        /// <summary>The rows of the inbox as the phone has them, and their order.</summary>
        public Dictionary<string, string> Sent = new();
        public string Top = "", LabelsSent = "";
        public volatile List<string>? Tabs;
        public readonly Dictionary<string, string> Labels = new();
    }

    private readonly AppChannel _channel;
    private readonly Bridge _bridge;
    private readonly AppSettings _settings;
    private readonly Func<bool>? _here;
    private readonly CancellationTokenSource _stop = new();
    private int _over;
    private readonly List<Account> _accounts = new();
    private readonly SemaphoreSlim _wake = new(0, 1), _reading = new(3);
    /// <summary>What changes something is done one after the other, in the order it was asked.</summary>
    private readonly Channel<Func<Task>> _changes = Channel.CreateUnbounded<Func<Task>>();
    private volatile bool _asked;
    private long _active = Environment.TickCount64;
    private string _statusSent = "";

    /// <summary>Files on their way from the phone, and those that Gmail already has.</summary>
    private readonly Dictionary<string, MemoryStream> _coming = new();
    private readonly Dictionary<string, MailFile> _files = new();
    /// <summary>Files that came whole, while Gmail didn't answer: they don't pass from the phone again.</summary>
    private readonly Dictionary<string, byte[]> _whole = new();
    private static SentBook Sent => SentBook.Of("mail");

    public MailService(AppChannel channel, Bridge bridge)
    {
        if (!channel.Sites.Contains(Site)) throw new RemoteException("denied", "האפליקציה לא קיבלה אישור לג'ימייל");
        _channel = channel;
        _bridge = bridge;
        _settings = bridge.Settings;
        _here = Apps.StillHere(channel, bridge);
        _ = Task.Run(Loop);
        _ = Task.Run(Changes);
    }

    public void Dispose()
    {
        // Once: a page that stays may already be in the hands of the next channel.
        if (Interlocked.Exchange(ref _over, 1) != 0) return;
        _stop.Cancel();
        _changes.Writer.TryComplete();
        lock (_accounts)
            foreach (var a in _accounts)
            {
                if (a.Source is not { } s) continue;
                // Who doesn't let the app work in the background wants the browser closed when it isn't seen.
                if (a.Ok && _here != null) Kept.Add(Name(a), s, _here); else s.Dispose();
            }
    }

    private static string Name(Account a) => a.Browser + "/" + a.Index;

    private List<Account> Accounts { get { lock (_accounts) return _accounts.ToList(); } }

    private void Wake() { try { if (_wake.CurrentCount == 0) _wake.Release(); } catch (SemaphoreFullException) { } }

    private void Send(string t, JsonObject o)
    {
        o["t"] = t;
        _channel.Send(o);
    }

    // ---------------------------------------------------------------- accounts

    private async Task Loop()
    {
        var ct = _stop.Token;
        try
        {
            while (true)
            {
                try { Look(ct); }
                catch (Exception ex) when (ex is not OperationCanceledException) { Log.Write("mail: " + ex); }
                await _wake.WaitAsync(1500, ct);
            }
        }
        catch (OperationCanceledException) { }
    }

    /// <summary>Starts whatever is due. None of it is waited for here: one account that is slow doesn't hold up another.</summary>
    private void Look(CancellationToken ct)
    {
        var want = _settings.MailAccountList();
        lock (_accounts)
        {
            foreach (var a in _accounts.Where(a => !want.Contains(a.Index))) a.Source?.Dispose();
            _accounts.RemoveAll(a => !want.Contains(a.Index));
            foreach (int n in want) if (_accounts.All(a => a.Index != n)) _accounts.Add(new Account(n));
            _accounts.Sort((x, y) => x.Index.CompareTo(y.Index));
        }
        long now = Environment.TickCount64;
        // Often while something is going on, and otherwise less.
        long gap = now - Interlocked.Read(ref _active) < 120_000 ? 12_000 : 40_000;
        foreach (var a in Accounts)
        {
            // It ended with the browser (a window for signing in was opened on the computer), or another browser was chosen.
            if (a.Ok && (a.Source is not { Alive: true } || a.Browser != _settings.Browser)) Fall(a, "מתחבר שוב…");
            bool due = a.Ok ? _asked && now - a.PolledAt >= gap : now >= a.RetryAt;
            if (!due || Interlocked.Exchange(ref a.Polling, 1) != 0) continue;
            _ = Task.Run(async () =>
            {
                try { if (a.Ok) await Poll(a, ct); else await Connect(a, ct); }
                catch (Exception ex) when (ct.IsCancellationRequested) { _ = ex; }
                catch (Exception ex) { Failed(a, ex); }
                finally { Volatile.Write(ref a.Polling, 0); }
                Tell();
            }, CancellationToken.None);
        }
        Tell();
    }

    private static void Fall(Account a, string status)
    {
        a.Ok = false;
        a.Status = status;
        a.Source?.Dispose();
        a.Source = null;
    }

    private async Task Connect(Account a, CancellationToken ct)
    {
        var exe = BrowserHost.FindBrowser(_settings.Browser);
        if (exe == null)
        {
            a.Status = "לא נמצא במחשב דפדפן כרום או אדג'";
            a.RetryAt = Environment.TickCount64 + 30_000;
            return;
        }
        if (BrowserHost.IsWindowOpen(exe))
        {
            GmailPage.Forget(); // whoever is signed in may be someone else afterwards
            a.NeedsLogin = false;
            a.Status = "החלון להתחברות פתוח במחשב. אחרי ההתחברות סגור אותו שם";
            a.RetryAt = Environment.TickCount64 + 2_000;
            return;
        }
        if (!a.NeedsLogin) a.Status = "פותח את ג'ימייל…";
        Tell();
        a.Source?.Dispose();
        a.Browser = _settings.Browser;
        ct.ThrowIfCancellationRequested();
        var source = Kept.Take(Name(a)) ?? Source(a.Browser, _settings.DownloadDir, a.Index);
        a.Source = source;
        MailUser user;
        try
        {
            user = await source.OpenAsync(ct);
            ct.ThrowIfCancellationRequested();
        }
        catch when (ct.IsCancellationRequested)
        {
            source.Dispose(); // the phone left just now, and maybe before this one was listed
            throw;
        }
        if (Accounts.Any(o => o != a && o.Ok && o.User?.Email == user.Email)) throw new RemoteException("login", "החשבון הזה כבר ברשימה");
        a.User = user;
        a.Sent = new();
        a.Top = a.LabelsSent = "";
        a.NeedsLogin = false;
        a.Status = "מחובר";
        a.PolledAt = long.MinValue / 2;
        a.Ok = true;
        Log.Write($"mail: account {a.Index} is ready");
        Wake();
    }

    private void Failed(Account a, Exception ex)
    {
        if (_stop.IsCancellationRequested) return;
        a.NeedsLogin = ex is RemoteException { Code: "login" };
        Fall(a, Heb.Of(ex));
        // Whoever signs in from the phone does it in another tab, so this one has to look again.
        a.RetryAt = Environment.TickCount64 + (a.NeedsLogin ? 20_000 : 10_000);
        Log.Write($"mail: account {a.Index}: {a.Status}");
    }

    private void Tell(bool always = false)
    {
        if (_stop.IsCancellationRequested) return;
        var all = Accounts;
        var ready = new JsonArray();
        var pending = new JsonArray();
        foreach (var a in all)
        {
            if (a.User is { } u) ready.Add(new JsonObject { ["k"] = u.Email, ["i"] = a.Index, ["n"] = u.Name, ["ok"] = a.Ok });
            if (!a.Ok) pending.Add(new JsonObject { ["i"] = a.Index, ["st"] = a.Status, ["login"] = a.NeedsLogin });
        }
        bool ok = all.Any(a => a.Ok);
        var o = new JsonObject
        {
            ["ok"] = ok, ["msg"] = ok ? "מחובר" : all.FirstOrDefault()?.Status ?? "אין חשבונות", ["accounts"] = ready, ["pending"] = pending,
            ["login"] = !ok && all.FirstOrDefault() is { NeedsLogin: true } f ? GmailPage.Home(f.Index) : "",
        };
        var text = o.ToJsonString();
        lock (_changes)
        {
            if (text == _statusSent && !always) return;
            _statusSent = text;
            Send("status", o);
        }
    }

    // ---------------------------------------------------------------- news

    /// <summary>Looks at the top of the inbox, and sends the phone only what isn't as it was.</summary>
    private async Task Poll(Account a, CancellationToken ct)
    {
        a.PolledAt = Environment.TickCount64;
        var source = a.Source;
        if (source == null) return;
        var list = await source.ListAsync("@inbox", InboxRows, 0, ct);
        var changed = new JsonArray();
        var now = new Dictionary<string, string>();
        foreach (var r in list.Rows)
        {
            string id = r["th"]!.ToString(), text = r.ToJsonString();
            now[id] = text;
            if (!a.Sent.TryGetValue(id, out var had) || had != text) changed.Add(r);
        }
        a.Sent = now;
        var top = string.Join(" ", list.Rows.Select(r => r["th"]!.ToString()));
        if (changed.Count > 0 || top != a.Top)
        {
            a.Top = top;
            // "top" is the whole top of the inbox: what the phone has there and isn't in it has left the inbox.
            Send("rows", new JsonObject
            {
                ["acc"] = a.User!.Email, ["items"] = changed, ["all"] = list.Rows.Count < InboxRows,
                ["top"] = new JsonArray(list.Rows.Select(r => (JsonNode?)r["th"]!.ToString()).ToArray()),
            });
        }
        if (a.Tabs == null)
        {
            a.Tabs = await source.TabsAsync(ct);
            a.LabelsSent = "";
        }
        SendLabels(a, list);
    }

    private void SendLabels(Account a, MailList list)
    {
        JsonObject o;
        string text;
        lock (a.Labels)
        {
            foreach (var (id, name) in list.Labels) a.Labels[id] = name;
            var unread = new JsonObject();
            foreach (var (id, n) in list.Unread.OrderBy(x => x.Key, StringComparer.Ordinal)) if (n > 0) unread[id] = n;
            o = new JsonObject
            {
                ["acc"] = a.User!.Email, ["un"] = unread,
                ["tabs"] = a.Tabs is { } tabs ? new JsonArray(tabs.Select(t => (JsonNode?)t).ToArray()) : null,
                ["items"] = new JsonArray(a.Labels.OrderBy(x => x.Value, StringComparer.CurrentCulture).Select(x => (JsonNode?)new JsonArray(x.Key, x.Value)).ToArray()),
            };
            text = o.ToJsonString();
            if (text == a.LabelsSent) return;
            a.LabelsSent = text;
        }
        Send("labels", o);
    }

    // ---------------------------------------------------------------- requests

    public void OnMessage(JsonObject m)
    {
        Interlocked.Exchange(ref _active, Environment.TickCount64);
        switch (m["t"]?.ToString())
        {
            case "sync":
                // The phone begins from the start, and gets the top of the inbox whole.
                foreach (var a in Accounts)
                {
                    a.Sent = new();
                    a.Top = a.LabelsSent = "";
                    a.PolledAt = long.MinValue / 2;
                }
                _asked = true;
                Tell(always: true);
                Wake();
                break;
            case "poll":
                foreach (var a in Accounts) a.PolledAt = long.MinValue / 2;
                Wake();
                break;
            case "acc-add":
                Send("login", new JsonObject { ["url"] = "https://accounts.google.com/AddSession?continue=" + Uri.EscapeDataString(GmailPage.Home(_settings.AddMailAccount())) });
                Wake();
                break;
            case "acc-del":
                // Only from the list here. The browser stays signed in to it.
                _settings.RemoveMailAccount((int)(m["i"]?.GetValue<long>() ?? -1));
                Wake();
                break;
            case "list": Read(m, List); break;
            case "thread": Read(m, Thread); break;
            case "act": Change(m, Act); break;
            case "up": Change(m, Up); break;
            case "send": Change(m, SendMail); break;
            case "draft": Change(m, SendMail); break;
        }
    }

    private void Read(JsonObject m, Func<Account, JsonObject, CancellationToken, Task<JsonObject>> f) => _ = Task.Run(async () =>
    {
        try { await _reading.WaitAsync(_stop.Token); } catch (OperationCanceledException) { return; }
        try { await Answer(m, f); }
        finally { _reading.Release(); }
    });

    private void Change(JsonObject m, Func<Account, JsonObject, CancellationToken, Task<JsonObject>> f) => _changes.Writer.TryWrite(() => Answer(m, f));

    private async Task Changes()
    {
        try { await foreach (var f in _changes.Reader.ReadAllAsync(_stop.Token)) await f(); }
        catch (OperationCanceledException) { }
    }

    private async Task Answer(JsonObject m, Func<Account, JsonObject, CancellationToken, Task<JsonObject>> f)
    {
        JsonObject o;
        try
        {
            var key = m["acc"]?.ToString();
            var a = Accounts.FirstOrDefault(x => x.User?.Email == key) ?? throw new RemoteException("notfound", "החשבון לא מחובר במחשב");
            if (!a.Ok) throw new RemoteException("busy", a.Status);
            using var time = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            time.CancelAfter(TimeSpan.FromMinutes(4));
            o = await f(a, m, time.Token);
            o["ok"] = true;
        }
        catch (Exception ex)
        {
            if (_stop.IsCancellationRequested) return;
            o = new JsonObject { ["ok"] = false, ["code"] = (ex as RemoteException)?.Code ?? "io", ["err"] = Heb.Of(ex) };
        }
        o["id"] = m["id"]?.DeepClone();
        Send("answer", o);
    }

    private static List<string> Texts(JsonNode? n) => n.All().Select(x => x.Str()).Where(x => x.Length > 0).ToList();

    private async Task<JsonObject> List(Account a, JsonObject m, CancellationToken ct)
    {
        var q = m["q"]?.ToString() ?? "@inbox";
        int n = Math.Clamp((int)m["n"].Long(), 10, 50);
        // The next page: what is older than the last one that the phone has.
        var list = await a.Source!.ListAsync(q, n, m["before"].Long(), ct);
        SendLabels(a, list);
        return new JsonObject { ["items"] = new JsonArray(list.Rows.Select(r => (JsonNode?)r).ToArray()), ["more"] = list.Rows.Count >= n };
    }

    private static async Task<JsonObject> Thread(Account a, JsonObject m, CancellationToken ct) =>
        new() { ["items"] = await a.Source!.ThreadAsync(m["th"]!.ToString(), Texts(m["msgs"]), ct) };

    private async Task<JsonObject> Act(Account a, JsonObject m, CancellationToken ct)
    {
        var on = m["on"].All().OfType<JsonObject>().Select(x => (x["th"].Str(), (IReadOnlyList<string>)Texts(x["msgs"]))).Where(x => x.Item2.Count > 0).ToList();
        if (on.Count == 0) throw new RemoteException("bad", "אין על מה לפעול");
        await a.Source!.ActAsync(m["what"].Str(), m["label"].Str(), on, ct);
        a.PolledAt = long.MinValue / 2;
        Wake();
        return new JsonObject();
    }

    /// <summary>One piece of a file. The last one also gives the file to Gmail.</summary>
    private async Task<JsonObject> Up(Account a, JsonObject m, CancellationToken ct)
    {
        var key = m["key"].Str();
        if (m["off"].Long() == 0)
        {
            // "have": a phone that knows it stops here. An older one goes on sending, and that is fine too.
            if (_whole.TryGetValue(key, out var whole))
            {
                _files[key] = await a.Source!.UploadAsync(m["name"].Str(), TypeOf(m["ty"].Str()), whole, ct);
                _whole.Remove(key);
            }
            if (_files.ContainsKey(key) && m["end"]?.GetValue<bool>() != true)
            {
                _coming[key] = new MemoryStream();
                _coming[key].Write(Convert.FromBase64String(m["data"].Str()));
                return new JsonObject { ["have"] = true };
            }
            _coming[key] = new MemoryStream();
        }
        if (!_coming.TryGetValue(key, out var s) || s.Length != m["off"].Long()) throw new RemoteException("bad", "העברת הקובץ נקטעה");
        s.Write(Convert.FromBase64String(m["data"].Str()));
        if (s.Length > MaxFile) { _coming.Remove(key); throw new RemoteException("big", "אפשר לצרף עד 25 מ״ב"); }
        if (m["end"]?.GetValue<bool>() == true)
        {
            _coming.Remove(key);
            try { _files[key] = await a.Source!.UploadAsync(m["name"].Str(), TypeOf(m["ty"].Str()), s.ToArray(), ct); }
            catch (RemoteException ex) when (ex.Code is "offline" or "slow") { _whole[key] = s.ToArray(); throw; }
        }
        return new JsonObject();
    }

    private static string TypeOf(string t) => t.Contains('/') && t.All(c => c is > ' ' and < '\x7f') ? t : "application/octet-stream";

    private async Task<JsonObject> SendMail(Account a, JsonObject m, CancellationToken ct)
    {
        bool draft = m["t"].Str() == "draft";
        static List<(string, string)> People(JsonNode? n) => n.All().Select(p => (p.At(0).Str().Trim(), p.At(1).Str())).Where(p => p.Item1.Length > 0).ToList();
        var o = new OutMail
        {
            Key = m["key"].Str(), To = People(m["to"]), Cc = People(m["cc"]), Bcc = People(m["bcc"]), Subject = m["s"].Str(), Html = m["h"].Str(), Quote = m["q"].Str(),
            Kind = m["kind"].Str() is { Length: > 0 } k ? k : "new", Thread = m["th"].Str(), Answers = m["re"].Str(), AnswersSmtp = m["smtp"].Str(),
            DraftThread = m["dth"].Str(), DraftId = m["did"].Str(),
        };
        if (o.Key.Length == 0) throw new RemoteException("bad", "הודעה בלי מזהה");
        var name = a.User!.Email + "\n" + o.Key;
        // An older connection of the same phone may still be in the middle of the same message.
        using var held = await Sent.HoldAsync(name, ct);
        if (!draft && Sent.Done(name)?.Split('\n') is { Length: 2 } was) return new JsonObject { ["th"] = was[0], ["msg"] = was[1] };
        if (!draft)
        {
            if (o.To.Count + o.Cc.Count + o.Bcc.Count == 0) throw new RemoteException("bad", "אין נמענים");
            foreach (var (email, _) in o.To.Concat(o.Cc).Concat(o.Bcc))
                if (!System.Net.Mail.MailAddress.TryCreate(email, out _)) throw new RemoteException("bad", "כתובת לא תקינה: " + email);
        }
        long size = 0;
        foreach (var f in m["files"].All().OfType<JsonObject>())
        {
            if (f["key"].Str() is { Length: > 0 } key)
            {
                if (!_files.TryGetValue(key, out var up)) throw new RemoteException("file", "הקובץ המצורף צריך לעלות שוב");
                o.Files.Add(up);
            }
            else
            {
                // A file of the message that is forwarded: from Gmail and back to it, without passing through the phone.
                var url = f["u"].Str();
                if (!_files.TryGetValue(url, out var up))
                {
                    var bytes = await Fetch(a, url, ct);
                    _files[url] = up = await a.Source!.UploadAsync(f["n"].Str(), TypeOf(f["ty"].Str()), bytes, ct);
                }
                o.Files.Add(up);
            }
            size += o.Files[^1].Size;
        }
        if (size > MaxFile) throw new RemoteException("big", "אפשר לצרף עד 25 מ״ב בהודעה אחת");
        var (thread, id) = await a.Source!.SendAsync(o, draft, ct);
        if (!draft) Sent.End(name, thread + "\n" + id);
        a.PolledAt = long.MinValue / 2;
        Wake();
        return new JsonObject { ["th"] = thread, ["msg"] = id };
    }

    private async Task<byte[]> Fetch(Account a, string url, CancellationToken ct)
    {
        if (!Uri.TryCreate(new Uri($"https://{Site}/"), url, out var u) || u.Host != Site || u.Scheme != "https") throw new RemoteException("bad", "כתובת הקובץ לא תקינה");
        var ask = new WebAsk(u, "GET", Array.Empty<KeyValuePair<string, string>>(), null, true, GmailPage.Light(a.Index));
        using var res = await _bridge.Web.AskAsync(ask, ct);
        if (res.Status != 200) throw new RemoteException("io", $"הקובץ לא התקבל מג'ימייל ({res.Status})");
        return await res.ReadAll(MaxFile, ct);
    }
}
