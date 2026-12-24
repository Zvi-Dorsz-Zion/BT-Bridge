using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core.GoogleMail;

/// <summary>
/// Gmail's own requests, sent from a page of mail.google.com in the separate browser, with the account that is signed in there.
/// <para>Gmail's whole page takes most of a gigabyte. So it is open only for a moment, to see the two headers that its requests
/// carry, and from then on everything is asked from an empty page of the same site (its feed). When Google doesn't take the
/// headers any more, the whole page is opened for a moment again.</para>
/// </summary>
internal sealed class GmailPage : IDisposable
{
    private const string Host = "mail.google.com";

    private sealed record Keys(string Client, string Guard, MailUser User);

    /// <summary>By browser and account, for as long as the program runs: a phone that comes back doesn't wait for the page again.</summary>
    private static readonly Dictionary<(string, int), Keys> Known = new();

    /// <summary>Someone may have signed in, or out: all that is known is learned again.</summary>
    public static void Forget() { lock (Known) Known.Clear(); }

    private readonly string _browser, _downloads;
    private readonly int _index;
    private readonly SemaphoreSlim _gate = new(1);
    private BackgroundTab? _tab;
    private Keys? _keys;
    private int _count;
    private volatile bool _over;

    public GmailPage(string browser, string downloads, int index)
    {
        _browser = browser;
        _downloads = downloads;
        _index = index;
    }

    public static string Home(int index) => $"https://{Host}/mail/u/{index}/";
    /// <summary>A page of the same site and account that has almost nothing in it.</summary>
    public static string Light(int index) => Home(index) + "feed/atom";

    /// <summary>The address of a file as Gmail writes it, made whole and of this account.</summary>
    public string Whole(string url) => Uri.TryCreate(new Uri(Home(_index)), url, out var u)
        ? u.Host == Host && !u.AbsolutePath.StartsWith("/mail/u/") ? Home(_index) + u.Query : u.AbsoluteUri
        : url;

    public bool Alive => !_over && _tab is { Alive: true };

    public void Dispose()
    {
        _over = true;
        _tab?.Dispose();
    }

    public async Task<MailUser> OpenAsync(CancellationToken ct) => (await Ready(ct)).User;

    private async Task<Keys> Ready(CancellationToken ct)
    {
        await _gate.WaitAsync(ct);
        try
        {
            if (_over) throw new RemoteException("io", "החיבור נסגר");
            if (_keys == null) lock (Known) Known.TryGetValue((_browser, _index), out _keys);
            if (_keys == null)
            {
                // When nobody else uses the browser it closes here together with the whole page, and opens again for the light one.
                // It takes some seconds, once, and gives back the memory that the whole page took.
                _keys = await Learn(ct);
                lock (Known) Known[(_browser, _index)] = _keys;
            }
            if (_tab is not { Alive: true })
            {
                _tab?.Dispose();
                _tab = null;
                var tab = await BackgroundTab.OpenAsync(_browser, _downloads, Light(_index));
                try { await SiteTabs.WaitFor(tab, Host, ct); }
                catch
                {
                    tab.Dispose();
                    throw;
                }
                _tab = tab;
                if (_over) tab.Dispose();
            }
            return _keys;
        }
        finally { _gate.Release(); }
    }

    private void Drop(Keys old)
    {
        lock (Known) if (Known.TryGetValue((_browser, _index), out var k) && ReferenceEquals(k, old)) Known.Remove((_browser, _index));
        Interlocked.CompareExchange(ref _keys, null, old);
    }

    /// <summary>Opens the whole page, waits for the first request that it sends, and closes it.</summary>
    private async Task<Keys> Learn(CancellationToken ct)
    {
        using var tab = await BackgroundTab.OpenAsync(_browser, _downloads, "about:blank");
        string client = "", guard = "";
        tab.OnEvent = (method, p) =>
        {
            if (method != "Network.requestWillBeSent" || p["request"] is not JsonObject r) return;
            if (r["url"]?.ToString().Contains($"{Host}/sync/u/{_index}/i/") != true || r["headers"] is not JsonObject h) return;
            string c = "", g = "";
            foreach (var (k, v) in h)
            {
                if (k.Equals("X-Gmail-BTAI", StringComparison.OrdinalIgnoreCase)) c = v?.ToString() ?? "";
                else if (k.Equals("X-Framework-Xsrf-Token", StringComparison.OrdinalIgnoreCase)) g = v?.ToString() ?? "";
            }
            if (c.Length > 0 && g.Length > 0) (client, guard) = (c, g);
        };
        await tab.Call("Network.enable");
        tab.Navigate(Home(_index));
        long end = Environment.TickCount64 + 70_000, away = 0, named = 0;
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            JsonObject? at = null;
            try { at = JsonNode.Parse(await tab.RunAsync(Look, 8, apart: false)) as JsonObject; }
            catch (Exception ex) when (ex is IOException or TimeoutException or JsonException)
            {
                if (!tab.Alive) throw new RemoteException("io", "הדפדפן שבמחשב נסגר");
            } // between two pages
            var host = at?["h"]?.ToString() ?? "";
            if (host == Host)
            {
                away = 0;
                // Google sent this number on to another account: there is no such one yet.
                if (at!["p"]?.ToString() is { } path && path.StartsWith("/mail/u/") && !path.StartsWith($"/mail/u/{_index}/"))
                    throw new RemoteException("login", "החשבון הנוסף עוד לא מחובר");
                var email = at["e"]?.ToString() ?? "";
                if (guard.Length > 0 && email.Contains('@'))
                {
                    // The name is written on the page a moment later. Without it mail still goes out, only with the address alone.
                    var name = at["n"]?.ToString() ?? "";
                    if (named == 0) named = Environment.TickCount64;
                    if (name.Length > 0 || Environment.TickCount64 - named > 5000) return new Keys(client, guard, new MailUser(email, name));
                }
            }
            else if (host.EndsWith("google.com") && at!["d"]?.ToString() == "complete")
            {
                // It may only be passing there on its way.
                if (away == 0) away = Environment.TickCount64;
                else if (Environment.TickCount64 - away > 2500) throw new RemoteException("login", _index == 0 ? "צריך להתחבר לחשבון גוגל" : "החשבון הנוסף עוד לא מחובר");
            }
            if (Environment.TickCount64 > end) throw new RemoteException("io", "ג'ימייל לא נטען. בדוק שיש אינטרנט במחשב");
            await Task.Delay(300, ct);
        }
    }

    // GLOBALS is Gmail's own list; the address is its 11th. The name is only in the words of the account's button.
    private const string Look =
        "(async()=>{const e=(window.GLOBALS||[])[10]||'';let n='';if(e)for(const a of document.querySelectorAll('a[aria-label*=\"@\"]')){" +
        "const t=a.getAttribute('aria-label');if(!t.includes(e))continue;const m=/:\\s*([^:(]+?)\\s*\\(/.exec(t);if(m){n=m[1].trim();break}}" +
        "return JSON.stringify({h:location.host,p:location.pathname,d:document.readyState,e:typeof e==='string'?e:'',n})})()";

    // ---------------------------------------------------------------- asking

    private static string Js(string s) => JsonSerializer.Serialize(s);

    /// <summary>One of Gmail's own requests: "bv" (a list), "fd" (messages) or "s" (changes).</summary>
    public async Task<JsonNode?> Post(string what, JsonNode body, CancellationToken ct)
    {
        for (int turn = 0; ; turn++)
        {
            var keys = await Ready(ct);
            var headers = new JsonObject { ["Content-Type"] = "application/json", ["X-Gmail-BTAI"] = keys.Client, ["X-Framework-Xsrf-Token"] = keys.Guard };
            var url = $"/sync/u/{_index}/i/{what}?hl=iw&c={Interlocked.Increment(ref _count)}&rt=r&pt=ji";
            var (status, text, _) = await Text($"await fetch({Js(url)},{{method:'POST',credentials:'include',headers:{headers.ToJsonString()},signal:AbortSignal.timeout(40000),body:{Js(body.ToJsonString())}}})", ct);
            if (status == 200)
            {
                try { return JsonNode.Parse(text, null, new JsonDocumentOptions { MaxDepth = 256 }); }
                catch (JsonException) { throw new RemoteException("io", "ג'ימייל ענה בצורה לא מוכרת"); }
            }
            if (text.Contains("netfree", StringComparison.OrdinalIgnoreCase)) throw new RemoteException("io", "נטפרי חסמה את הבקשה לג'ימייל");
            Log.Write($"mail: {what} answered {status}");
            // The headers are old, or whoever is signed in has changed. Once only: a request that is wrong stays wrong.
            if (turn > 0) throw new RemoteException("io", $"ג'ימייל לא קיבל את הבקשה ({status})");
            Drop(keys);
        }
    }

    /// <summary>Runs a request in the page, and takes its answer from there in pieces: a long one would close the control connection.</summary>
    private async Task<(int Status, string Text, string Next)> Text(string fetch, CancellationToken ct)
    {
        const int piece = 300_000;
        var o = JsonNode.Parse(await Run("(async()=>{try{const r=" + fetch + ";const t=await r.text();" +
            $"if(t.length<={piece})return JSON.stringify({{s:r.status,t,g:r.headers.get('x-goog-upload-url')||''}});" +
            "const k=self.btbNext=(self.btbNext||0)+1;(self.btbKept=self.btbKept||{})[k]=t;return JSON.stringify({s:r.status,n:t.length,k});" +
            "}catch(e){return JSON.stringify({e:String(e&&e.message||e)})}})()", 50, ct)) as JsonObject ?? new JsonObject();
        if (o["e"] != null)
        {
            Log.Write("mail: " + o["e"]);
            // The one that took too long may be a file that is too large for a slow connection, so it isn't tried without end.
            throw new RemoteException(o["e"].Str().Contains("timed out", StringComparison.OrdinalIgnoreCase) ? "slow" : "offline", "ג'ימייל לא ענה. בדוק שיש אינטרנט במחשב");
        }
        int status = o["s"]!.GetValue<int>();
        // Next: where the answer says to send a file on to.
        if (o["t"] is { } whole) return (status, whole.ToString(), o["g"]?.ToString() ?? "");
        int size = o["n"]!.GetValue<int>(), kept = o["k"]!.GetValue<int>();
        var all = new System.Text.StringBuilder(size);
        for (int at = 0; at < size; at += piece)
            all.Append(await Run($"(async()=>{{const t=self.btbKept[{kept}];{(at + piece >= size ? $"delete self.btbKept[{kept}];" : "")}return t.slice({at},{at + piece})}})()", 30, ct));
        return (status, all.ToString(), "");
    }

    private async Task<string> Run(string js, int seconds, CancellationToken ct)
    {
        var tab = _tab ?? throw new RemoteException("slow", "הדפדפן שבמחשב נסגר");
        try { return await tab.RunAsync(js, seconds).WaitAsync(ct); }
        catch (TimeoutException) { throw new RemoteException("slow", "הדפדפן שבמחשב לא ענה בזמן"); }
        catch (Exception ex) when (ex is IOException or InvalidOperationException)
        {
            Log.Write("mail page: " + ex.Message);
            throw new RemoteException("slow", "הדפדפן שבמחשב הפסיק לענות. מנסה שוב");
        }
    }

    // ---------------------------------------------------------------- a file

    private readonly SemaphoreSlim _upload = new(1);

    /// <summary>Gives Gmail a file, and returns the word by which a message names it.</summary>
    public async Task<string> Upload(string name, string type, byte[] data, CancellationToken ct)
    {
        await Ready(ct);
        await _upload.WaitAsync(ct);
        try
        {
            var head = new JsonObject { ["X-Goog-Upload-File-Name"] = Uri.EscapeDataString(name), ["X-Goog-Metadata-Proto-Format"] = "b" };
            var start = head.DeepClone().AsObject();
            start["X-Goog-Upload-Protocol"] = "resumable";
            start["X-Goog-Upload-Command"] = "start";
            start["X-Goog-Upload-Header-Content-Length"] = data.Length.ToString();
            start["X-Goog-Upload-Header-Content-Type"] = type;
            start["Content-Type"] = "application/x-www-form-urlencoded;charset=UTF-8";
            var (status, _, to) = await Text($"await fetch('/_/upload?authuser={_index}&dcp=asu-n',{{method:'POST',credentials:'include',headers:{start.ToJsonString()},signal:AbortSignal.timeout(40000),body:''}})", ct);
            if (status != 200 || !Uri.TryCreate(to, UriKind.Absolute, out var u) || u.Host != Host) throw new RemoteException("io", $"ג'ימייל לא קיבל את הקובץ ({status})");
            // Into the page in pieces, for the same reason as above.
            const int piece = 384 * 1024;
            await Run("(async()=>{self.btbUp=[];return ''})()", 10, ct);
            for (int at = 0; at < data.Length; at += piece)
                await Run($"(async()=>{{self.btbUp.push(Uint8Array.from(atob('{Convert.ToBase64String(data, at, Math.Min(piece, data.Length - at))}'),c=>c.charCodeAt(0)));return ''}})()", 30, ct);
            head["X-Goog-Upload-Offset"] = "0";
            head["X-Goog-Upload-Command"] = "upload, finalize";
            head["Content-Type"] = type;
            string text;
            (status, text, _) = await Text($"await fetch({Js(to)},{{method:'POST',credentials:'include',headers:{head.ToJsonString()},signal:AbortSignal.timeout(45000),body:new Blob(self.btbUp)}})", ct);
            await Run("(async()=>{self.btbUp=null;return ''})()", 10, ct);
            if (status != 200 || text.Length is 0 or > 4000) throw new RemoteException("io", $"הקובץ לא עלה לג'ימייל ({status})");
            return text;
        }
        finally { _upload.Release(); }
    }
}
