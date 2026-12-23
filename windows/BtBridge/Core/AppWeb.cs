using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// One request to a site, that an app on the phone asked for (PROTOCOL.md section 12). <see cref="Inside"/>: from inside the
/// site, with the login it has in the separate browser. Otherwise a plain one, with nobody's login.
/// </summary>
public sealed record WebAsk(Uri Url, string Method, IReadOnlyList<KeyValuePair<string, string>> Headers, byte[]? Body, bool Inside, string? Page)
{
    private static readonly string[] Methods = { "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD" };

    /// <param name="sites">What the user approved for the app. Only a request from inside a site needs it.</param>
    public static WebAsk Of(JsonObject o, IReadOnlySet<string> sites)
    {
        if (!Uri.TryCreate(o["url"]?.GetValue<string>(), UriKind.Absolute, out var url) || url.Scheme is not ("http" or "https"))
            throw new RemoteException("bad", "הכתובת לא תקינה");
        var method = (o["method"]?.GetValue<string>() ?? "GET").ToUpperInvariant();
        if (!Methods.Contains(method)) throw new RemoteException("bad", "סוג הבקשה לא נתמך: " + method);
        bool inside = o["inside"]?.GetValue<bool>() == true;
        var page = o["page"]?.GetValue<string>();
        if (inside)
        {
            Check(url, sites);
            if (page != null)
            {
                if (!Uri.TryCreate(page, UriKind.Absolute, out var p) || p.Host != url.Host) throw new RemoteException("bad", "הדף שממנו פונים חייב להיות באותו אתר");
                Check(p, sites);
            }
        }
        var headers = new List<KeyValuePair<string, string>>();
        if (o["headers"] is JsonObject h)
            foreach (var (k, v) in h)
                if (v != null) headers.Add(new(k, v.ToString()));
        byte[]? body = null;
        if (o["body"]?.GetValue<string>() is { } b64)
            try { body = Convert.FromBase64String(b64); } catch (FormatException) { throw new RemoteException("bad", "תוכן הבקשה לא תקין"); }
        return new WebAsk(url, method, headers, body, inside, page);
    }

    private static void Check(Uri url, IReadOnlySet<string> sites)
    {
        if (url.Scheme != "https" || !url.IsDefaultPort || !sites.Contains(url.Host))
            throw new RemoteException("denied", $"האפליקציה לא קיבלה אישור לאתר {url.Host}");
    }

    /// <summary>The approved sites of a request, as the phone sends them ("chat.google.com").</summary>
    public static IReadOnlySet<string> SitesOf(JsonObject req) =>
        (req["sites"] as JsonArray)?.Select(x => x?.ToString().Trim().ToLowerInvariant() ?? "").Where(x => x.Length > 0).ToHashSet() ?? new HashSet<string>();
}

/// <summary>What a site answered. The body is read once.</summary>
public sealed class WebAnswer(int status, string url, JsonObject headers, Stream body, long size, IDisposable? owner = null) : IDisposable
{
    public int Status => status;
    /// <summary>Where it came from in the end, after the site sent it on.</summary>
    public string Url => url;
    public JsonObject Headers => headers;
    public Stream Body => body;
    /// <summary>-1 when the site didn't say.</summary>
    public long Size => size;

    public void Dispose()
    {
        body.Dispose();
        owner?.Dispose();
    }

    /// <summary>The whole body, or an error when it is longer than <paramref name="most"/>.</summary>
    public async Task<byte[]> ReadAll(int most, CancellationToken ct)
    {
        var all = new MemoryStream();
        var buf = new byte[64 * 1024];
        int n;
        while ((n = await body.ReadAsync(buf, ct)) > 0)
        {
            if (all.Length + n > most) throw new RemoteException("big", "התשובה של האתר ארוכה מדי");
            all.Write(buf, 0, n);
        }
        return all.ToArray();
    }
}

/// <summary>Asks sites for the apps on the phone. One for the whole program.</summary>
public sealed class AppWeb : IDisposable
{
    private readonly AppSettings _settings;
    private readonly HttpClient _http;
    private readonly SiteTabs _tabs;

    public AppWeb(AppSettings settings, Func<IPAddress, bool> mayReach)
    {
        _settings = settings;
        _tabs = new SiteTabs();
        _http = new HttpClient(new SocketsHttpHandler
        {
            // The same as the phone's own browser screen (NetRelay): only the internet, and the address that was checked is the
            // one connected to, also after the site sends us on. No cookies: one app must not get what another one left.
            ConnectCallback = async (c, ct) =>
                new NetworkStream(await NetAddress.ConnectAsync(c.DnsEndPoint.Host, c.DnsEndPoint.Port, mayReach, ct), ownsSocket: true),
            UseProxy = false, UseCookies = false, AutomaticDecompression = DecompressionMethods.All, MaxAutomaticRedirections = 10,
            PooledConnectionLifetime = TimeSpan.FromMinutes(5),
        })
        { Timeout = Timeout.InfiniteTimeSpan };
    }

    public void Dispose()
    {
        _tabs.Dispose();
        _http.Dispose();
    }

    public async Task<WebAnswer> AskAsync(WebAsk ask, CancellationToken ct) =>
        ask.Inside ? await _tabs.AskAsync(_settings.Browser, _settings.DownloadDir, ask, ct) : await Plain(ask, ct);

    /// <summary>Set by the connection itself, and not by whoever asks.</summary>
    private static readonly HashSet<string> Own = new(StringComparer.OrdinalIgnoreCase)
        { "Host", "Content-Length", "Connection", "Transfer-Encoding", "Accept-Encoding", "Upgrade", "Expect", "TE", "Trailer" };

    private async Task<WebAnswer> Plain(WebAsk ask, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(new HttpMethod(ask.Method), ask.Url);
        if (ask.Body != null) req.Content = new ByteArrayContent(ask.Body);
        foreach (var (k, v) in ask.Headers)
            if (!Own.Contains(k) && !req.Headers.TryAddWithoutValidation(k, v)) req.Content?.Headers.TryAddWithoutValidation(k, v);
        using var time = CancellationTokenSource.CreateLinkedTokenSource(ct);
        time.CancelAfter(TimeSpan.FromSeconds(60));
        HttpResponseMessage res;
        try { res = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, time.Token); }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new RemoteException("io", "האתר לא ענה בזמן"); }
        catch (HttpRequestException ex)
        {
            Log.Write("app web: " + ex.Message);
            throw new RemoteException("io", Refused(ex) switch
            {
                NetRelay.Blocked => "הכתובת הזו נמצאת במחשב עצמו או ברשת הביתית, והגישה אליה מהטלפון חסומה",
                NetRelay.NoName => "האתר לא נמצא. בדוק שהכתובת נכונה, ושיש אינטרנט במחשב",
                NetRelay.TimedOut => "האתר לא ענה בזמן",
                _ => "האתר לא מקבל חיבורים, או שאין אינטרנט במחשב",
            });
        }
        try
        {
            var headers = new JsonObject();
            foreach (var h in res.Headers.Concat(res.Content.Headers))
                headers[h.Key] = string.Join(h.Key.Equals("Set-Cookie", StringComparison.OrdinalIgnoreCase) ? "\n" : ", ", h.Value);
            return new WebAnswer((int)res.StatusCode, (res.RequestMessage?.RequestUri ?? ask.Url).AbsoluteUri, headers,
                await res.Content.ReadAsStreamAsync(ct), res.Content.Headers.ContentLength ?? -1, res);
        }
        catch { res.Dispose(); throw; }
    }

    private static byte? Refused(Exception? ex)
    {
        for (; ex != null; ex = ex.InnerException)
            if (ex is NetRefusedException r) return r.Why;
        return null;
    }
}

/// <summary>
/// The tabs from which apps ask inside sites that the user is signed in to: one for each site, in the background of the
/// separate browser. Each closes after a few minutes without use, and the browser with the last of them.
/// </summary>
public sealed class SiteTabs : IDisposable
{
    private const int IdleMs = 5 * 60_000;
    /// <summary>What one answer may weigh. It is kept in memory on its way.</summary>
    private const int MaxAnswer = 60 * 1024 * 1024;

    private sealed class Site
    {
        public readonly SemaphoreSlim Gate = new(1);
        public BackgroundTab? Tab;
        public string Browser = "";
        public int Busy;
        public long Used = Environment.TickCount64;
    }

    private readonly Dictionary<string, Site> _sites = new();
    private readonly Timer _idle;

    public SiteTabs() => _idle = new Timer(_ => CloseIdle(), null, 60_000, 60_000);

    public void Dispose()
    {
        _idle.Dispose();
        lock (_sites)
        {
            foreach (var s in _sites.Values) s.Tab?.Dispose();
            _sites.Clear();
        }
    }

    private void CloseIdle()
    {
        lock (_sites)
            foreach (var (host, s) in _sites.ToList())
            {
                if (s.Busy > 0 || Environment.TickCount64 - s.Used < IdleMs) continue;
                try { s.Tab?.Dispose(); } catch (Exception ex) { Log.Write("site tab: " + ex.Message); }
                _sites.Remove(host);
            }
    }

    public async Task<WebAnswer> AskAsync(string browser, string downloadDir, WebAsk ask, CancellationToken ct)
    {
        var host = ask.Url.Host;
        Site s;
        lock (_sites)
        {
            if (!_sites.TryGetValue(host, out s!)) _sites[host] = s = new Site();
            s.Busy++;
        }
        try
        {
            var tab = await TabFor(s, browser, downloadDir, host, ask.Page ?? $"https://{host}/", ct);
            return await Fetch(tab, host, ask, ct);
        }
        finally
        {
            lock (_sites)
            {
                s.Busy--;
                s.Used = Environment.TickCount64;
            }
        }
    }

    private static async Task<BackgroundTab> TabFor(Site s, string browser, string downloadDir, string host, string page, CancellationToken ct)
    {
        await s.Gate.WaitAsync(ct);
        try
        {
            // Another browser was chosen in the settings since then: the logins are there now.
            if (s.Tab is { Alive: true } old && s.Browser == browser && await HostOf(old) == host) return old;
            s.Tab?.Dispose();
            s.Tab = null;
            var tab = await BackgroundTab.OpenAsync(browser, downloadDir, page);
            try { await WaitFor(tab, host, ct); }
            catch { tab.Dispose(); throw; }
            s.Tab = tab;
            s.Browser = browser;
            return tab;
        }
        finally { s.Gate.Release(); }
    }

    private static async Task<string> HostOf(BackgroundTab tab)
    {
        try { return await tab.RunAsync("(async()=>location.host)()", 8); }
        catch (Exception ex) when (ex is IOException or TimeoutException) { return ""; }
    }

    /// <summary>Waits until the page of <paramref name="host"/> is there. A site that needs a login sends to another address.</summary>
    internal static async Task WaitFor(BackgroundTab tab, string host, CancellationToken ct)
    {
        long end = Environment.TickCount64 + 40_000, away = 0;
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            string[] at = { "", "" };
            try { at = (await tab.RunAsync("(async()=>location.host+'\\n'+document.readyState)()", 8)).Split('\n'); }
            catch (Exception ex) when (ex is IOException or TimeoutException)
            {
                if (!tab.Alive) throw new RemoteException("io", "הדפדפן שבמחשב נסגר");
            } // between two pages
            if (at.Length == 2 && at[1] != "loading")
            {
                if (at[0] == host) return;
                if (at[0] == "chromewebdata") throw new RemoteException("io", "האתר לא נפתח בדפדפן שבמחשב. בדוק שיש בו אינטרנט");
                if (at[0].Length > 0 && at[1] == "complete")
                {
                    // It may still be on its way back (a login that is already known goes through its own site for a moment).
                    if (away == 0) away = Environment.TickCount64;
                    else if (Environment.TickCount64 - away > 2500) throw Elsewhere(at[0]);
                }
                else away = 0;
            }
            if (Environment.TickCount64 > end) throw new RemoteException("io", "האתר לא נטען בזמן בדפדפן שבמחשב");
            await Task.Delay(200, ct);
        }
    }

    /// <summary>Gmail sends on whoever asks for an attached file to Google's own site for files.</summary>
    private static bool IsFileOf(string site, string host) => site == "mail.google.com" && host == "mail-attachment.googleusercontent.com";

    private static RemoteException Elsewhere(string host) =>
        new("login", $"האתר העביר לכתובת אחרת ({host}). כנראה צריך להתחבר אליו בדפדפן הנפרד שבמחשב");

    private static string Js(string s) => JsonSerializer.Serialize(s);

    private static async Task<WebAnswer> Fetch(BackgroundTab tab, string host, WebAsk ask, CancellationToken ct)
    {
        var headers = new JsonObject();
        foreach (var (k, v) in ask.Headers) headers[k] = v;
        var body = ask.Body == null ? "undefined" : $"Uint8Array.from(atob({Js(Convert.ToBase64String(ask.Body))}),c=>c.charCodeAt(0))";
        // The answer stays in our own world of the page, and is taken from there in pieces.
        var script = "(async()=>{const stop=new AbortController(),t=setTimeout(()=>stop.abort(),60000);try{" +
            $"const r=await fetch({Js(ask.Url.AbsoluteUri)},{{method:{Js(ask.Method)},headers:{headers.ToJsonString()},credentials:'include',cache:'no-store',signal:stop.signal,body:{body}}});" +
            "const b=new Uint8Array(await r.arrayBuffer());const n=self.btbNext=(self.btbNext||0)+1;(self.btbKept=self.btbKept||{})[n]=b;" +
            "return JSON.stringify({s:r.status,u:r.url,h:Object.fromEntries(r.headers),n:b.length,k:n});" +
            "}catch(e){return JSON.stringify({e:String(e&&e.message||e)});}finally{clearTimeout(t);}})()";
        JsonObject o;
        try { o = JsonNode.Parse(await tab.RunAsync(script, 75).WaitAsync(ct)) as JsonObject ?? new JsonObject(); }
        catch (TimeoutException) { throw new RemoteException("io", "האתר לא ענה בזמן"); }
        if (o["e"] != null)
        {
            Log.Write($"app site {host}: {o["e"]}");
            throw new RemoteException("io", "הבקשה לאתר נכשלה");
        }
        int kept = o["k"]!.GetValue<int>(), size = o["n"]!.GetValue<int>();
        try
        {
            // Sent on to another site, such as the login page.
            var from = o["u"]?.GetValue<string>() ?? "";
            if (from.Length > 0 && Uri.TryCreate(from, UriKind.Absolute, out var u) && u.Host != host && !IsFileOf(host, u.Host)) throw Elsewhere(u.Host);
            if (size > MaxAnswer) throw new RemoteException("big", "התשובה של האתר ארוכה מדי");
            var all = new byte[size];
            const int piece = 768 * 1024;
            for (int at = 0; at < size; at += piece)
            {
                var part = Convert.FromBase64String(await tab.RunAsync(
                    $"(async()=>{{const a=self.btbKept[{kept}].subarray({at},{at + piece});let s='';" +
                    "for(let i=0;i<a.length;i+=32768)s+=String.fromCharCode.apply(null,a.subarray(i,i+32768));return btoa(s);})()").WaitAsync(ct));
                part.CopyTo(all, at);
            }
            return new WebAnswer(o["s"]!.GetValue<int>(), from.Length > 0 ? from : ask.Url.AbsoluteUri,
                (o["h"] as JsonObject)?.DeepClone().AsObject() ?? new JsonObject(), new MemoryStream(all), size);
        }
        finally
        {
            _ = tab.RunAsync($"(async()=>{{delete self.btbKept[{kept}];return '';}})()").ContinueWith(x => _ = x.Exception, TaskScheduler.Default);
        }
    }
}
