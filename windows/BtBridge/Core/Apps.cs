using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>A service here that an app on the phone talks to, on a channel of its own.</summary>
public interface IAppService : IDisposable
{
    /// <summary>One at a time, in order. Must not take long: the next messages wait for it.</summary>
    void OnMessage(JsonObject m);
}

/// <summary>
/// What apps on the phone may ask of this computer (PROTOCOL.md section 12). Which app may do what was approved by the user on
/// the phone, and the phone is the one that keeps to it. Here all of it needs the same permission as viewing and controlling.
/// </summary>
public static class Apps
{
    /// <summary>The services, by name.</summary>
    private static readonly Dictionary<string, Func<AppChannel, Bridge, IAppService>> Services = new()
    {
        ["watch"] = (c, b) => new WatchService(c, b.Web),
        ["gchat"] = (c, b) => new GoogleChat.ChatService(c, b),
        ["gmail"] = (c, b) => new GoogleMail.MailService(c, b),
        ["gemini"] = (c, b) => new Gemini.GeminiService(c, b),
    };

    public static async Task<JsonObject?> HandleAsync(Bridge b, Session s, uint id, JsonObject req)
    {
        switch (req["op"]?.GetValue<string>())
        {
            case "app-open": return Open(b, s, req);
            case "app-fetch": return await Fetch(b, s, id, req);
            case "account": return Account(b.Settings);
            case "account-window":
            {
                var url = req["url"]?.GetValue<string>();
                if (url != null && !BrowserPages.IsWeb(url)) throw new RemoteException("bad", "הכתובת לא תקינה");
                var exe = BrowserHost.FindBrowser(b.Settings.Browser) ?? throw new RemoteException("notfound", "לא נמצא במחשב דפדפן אדג' או כרום");
                if (!BrowserHost.IsWindowOpen(exe))
                {
                    await BrowserHost.OpenWindowAsync(exe, url);
                    b.Tell($"{b.DisplayName(s)} ביקש לפתוח את החלון של הדפדפן הנפרד, כדי להתחבר בו לחשבון. סגור את החלון כשתסיים.");
                }
                return Account(b.Settings);
            }
            default: return null;
        }
    }

    /// <summary>
    /// For what a service leaves in <see cref="KeptPages{T}"/>: whether the phone is still connected, on this connection or on a newer
    /// one. Null when the user doesn't let the app work in the background: then nothing of it should stay for long.
    /// </summary>
    internal static Func<bool>? StillHere(AppChannel c, Bridge b)
    {
        if (!c.Background) return null;
        var fp = c.Session.PeerFp;
        return () => b.Sessions.Any(s => s.PeerFp == fp);
    }

    /// <summary>The state of the separate browser, without the account's own address: that stays on this computer.</summary>
    private static JsonObject Account(AppSettings st)
    {
        var exe = BrowserHost.FindBrowser(st.Browser);
        return new JsonObject
        {
            ["ok"] = true, ["browser"] = exe == null ? "" : BrowserHost.KindOf(exe),
            ["signed"] = exe != null && BrowserHost.AccountOf(exe) != null, ["window"] = exe != null && BrowserHost.IsWindowOpen(exe),
        };
    }

    private static JsonObject Open(Bridge b, Session s, JsonObject req)
    {
        var name = req["svc"]?.GetValue<string>() ?? "";
        if (!Services.TryGetValue(name, out var make)) throw new RemoteException("unsupported", "גרסת גשר בלוטוס במחשב לא מכירה את השירות הזה. צריך לעדכן אותה");
        var c = s.Apps.Add(req["ch"]!.GetValue<uint>(), req["app"]?.GetValue<string>() ?? "", req["name"]?.GetValue<string>() ?? "", WebAsk.SitesOf(req));
        c.Background = req["bg"]?.GetValue<bool>() == true;
        try
        {
            var service = make(c, b);
            c.OnMessage = service.OnMessage;
            c.Ended += service.Dispose;
            // It ended while the service was being made, and nobody told the service.
            if (!c.Open) service.Dispose();
            c.Start();
        }
        catch { c.Close(); throw; }
        Log.Write($"app {c.App}: {name} opened");
        return new JsonObject { ["ok"] = true };
    }

    private static async Task<JsonObject?> Fetch(Bridge b, Session s, uint id, JsonObject req)
    {
        var ask = WebAsk.Of(req, WebAsk.SitesOf(req));
        WebAnswer a;
        using (var stop = new CancellationTokenSource())
        {
            s.ExpectCancel(id, () => { try { stop.Cancel(); } catch (ObjectDisposedException) { } });
            try { a = await b.Web.AskAsync(ask, stop.Token); }
            finally { s.ForgetCancel(id); }
        }
        using (a)
        {
            var head = new JsonObject { ["ok"] = true, ["status"] = a.Status, ["url"] = a.Url, ["headers"] = a.Headers };
            if (a.Size >= 0) head["size"] = a.Size;
            s.Reply(id, head);
            // From here the phone listens to the stream, which also says how it ended.
            try { await s.StreamOutAsync(id, a.Body, null, CancellationToken.None); }
            catch (Exception ex) { Log.Write("app fetch: " + ex.Message); }
        }
        return null;
    }
}

/// <summary>
/// "Tell me when this changes", for apps that have no service of their own here: asks a site again and again, and sends the
/// answer to the phone only when it isn't the same as before. So the phone rests, and Bluetooth carries only news.
/// </summary>
public sealed class WatchService(AppChannel channel, AppWeb web) : IAppService
{
    private const int MaxWatches = 20, MaxBody = 2 * 1024 * 1024, MinSeconds = 10;

    private readonly Dictionary<string, CancellationTokenSource> _all = new();
    private bool _over;

    public void OnMessage(JsonObject m)
    {
        var key = m["key"]?.GetValue<string>() ?? "";
        if (key.Length == 0) return;
        switch (m["t"]?.GetValue<string>())
        {
            case "add":
                try { Add(key, m); }
                catch (Exception ex) when (ex is RemoteException or ArgumentException) { Fail(key, ex); }
                break;
            case "remove":
                Remove(key);
                break;
        }
    }

    private void Add(string key, JsonObject m)
    {
        var ask = WebAsk.Of(m["ask"] as JsonObject ?? new JsonObject(), channel.Sites);
        if (ask.Method is not ("GET" or "POST")) throw new RemoteException("bad", "מעקב אפשרי רק בבקשת GET או POST");
        var pick = m["pick"]?.GetValue<string>() is { Length: > 0 } p ? new Regex(p, RegexOptions.CultureInvariant, TimeSpan.FromSeconds(2)) : null;
        int every = Math.Max(MinSeconds, m["every"]?.GetValue<int>() ?? 60);
        var had = m["hash"]?.GetValue<string>() ?? "";
        Remove(key);
        var stop = new CancellationTokenSource();
        lock (_all)
        {
            if (_over) return;
            if (_all.Count >= MaxWatches) throw new RemoteException("busy", "יותר מדי מעקבים באפליקציה אחת");
            _all[key] = stop;
        }
        _ = Task.Run(() => Follow(key, ask, pick, every, had, stop.Token));
    }

    private void Remove(string key)
    {
        CancellationTokenSource? old;
        lock (_all) _all.Remove(key, out old);
        old?.Cancel();
    }

    private async Task Follow(string key, WebAsk ask, Regex? pick, int every, string had, CancellationToken ct)
    {
        string failed = "";
        int wait = every;
        try
        {
            while (true)
            {
                try
                {
                    var news = new JsonObject { ["t"] = "news", ["key"] = key };
                    byte[] body;
                    using (var a = await web.AskAsync(ask, ct))
                    {
                        body = await a.ReadAll(MaxBody, ct);
                        news["status"] = a.Status;
                        // A site that is in trouble for a moment isn't news.
                        if (a.Status is 429 or >= 500) throw new RemoteException("status", $"האתר ענה בשגיאה {a.Status}");
                    }
                    if (pick != null)
                    {
                        var found = new JsonArray();
                        foreach (Match x in pick.Matches(Encoding.UTF8.GetString(body)))
                            found.Add(x.Groups.Count > 1 ? x.Groups[1].Value : x.Value);
                        body = Rec.Text(new JsonObject { ["f"] = found.DeepClone() });
                        news["found"] = found;
                    }
                    else news["body"] = Convert.ToBase64String(body);
                    var hash = Convert.ToHexString(SHA256.HashData(body), 0, 8);
                    if (hash != had || failed.Length > 0)
                    {
                        had = hash;
                        news["hash"] = hash;
                        channel.Send(news);
                    }
                    failed = "";
                    wait = every;
                }
                catch (OperationCanceledException) { throw; }
                catch (Exception ex)
                {
                    // Told once, and tried again at longer and longer times.
                    var why = Heb.Of(ex);
                    if (why != failed) Fail(key, ex);
                    failed = why;
                    wait = Math.Min(Math.Max(wait * 2, 30), Math.Max(every, 600));
                }
                await Task.Delay(TimeSpan.FromSeconds(wait), ct);
            }
        }
        catch (OperationCanceledException) { }
    }

    private void Fail(string key, Exception ex) => channel.Send(new JsonObject
    {
        ["t"] = "fail", ["key"] = key, ["code"] = (ex as RemoteException)?.Code ?? "io", ["msg"] = Heb.Of(ex),
    });

    public void Dispose()
    {
        CancellationTokenSource[] all;
        lock (_all)
        {
            _over = true;
            all = _all.Values.ToArray();
            _all.Clear();
        }
        foreach (var c in all) c.Cancel();
    }
}
