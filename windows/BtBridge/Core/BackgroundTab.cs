using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// A tab of the separate browser that works in the background, with the logins made there (for the chat and for other
/// apps that connect through the bridge). No phone sees it: it is not in any viewer's list of tabs. The browser stays
/// open for as long as this tab does, whether or not anyone is viewing.
/// </summary>
public sealed class BackgroundTab : IDisposable
{
    private readonly BrowserHost _host;
    private BrowserConn _tab = null!;
    private int _over;
    /// <summary>Our own world in the page, or null when it has to be made (again): it ends with the page.</summary>
    private int? _world;

    public bool Alive => Volatile.Read(ref _over) == 0 && _host.Alive;

    /// <summary>The tab is gone without being asked to: the browser ended, or the page closed itself.</summary>
    public event Action? Ended;

    /// <summary>What the browser tells about this tab. Must not take long.</summary>
    internal Action<string, JsonObject>? OnEvent;

    private BackgroundTab(BrowserHost host) => _host = host;

    public static async Task<BackgroundTab> OpenAsync(string prefer, string downloadDir, string url)
    {
        var t = new BackgroundTab(await BrowserHost.UseAsync(prefer, downloadDir).ConfigureAwait(false));
        try
        {
            t._tab = await t._host.CreateTab(1280, 900, t.OnTabEvent).ConfigureAwait(false);
            t._host.Listen(t.OnBrowserEvent);
            t._host.Ended += t.OnEnded;
            // A site that answers slowly doesn't fail this: whoever opened the tab waits for the page itself.
            try { await t._tab.Call("Page.navigate", new JsonObject { ["url"] = url }, null, 30).ConfigureAwait(false); }
            catch (TimeoutException) { }
            return t;
        }
        catch { t.Dispose(); throw; }
    }

    /// <summary>Runs a script in the page and returns its result as text. A promise is waited for (up to 15 seconds).</summary>
    public Task<string> Eval(string expr) => _tab.Eval(expr, wait: true);

    /// <summary>
    /// Runs a script that returns a promise of text, and throws when it fails. <paramref name="apart"/>: in a world of our own,
    /// that the site can't see. The page's own world has the site's variables too.
    /// </summary>
    public async Task<string> RunAsync(string script, int seconds = 30, bool apart = true)
    {
        if (!Alive) throw new IOException("הדפדפן שבמחשב נסגר");
        if (!apart) return await _tab.Run(script, null, seconds).ConfigureAwait(false);
        bool known = _world != null;
        int world = _world ??= await _tab.IsolatedWorld("btbridge").ConfigureAwait(false);
        try { return await _tab.Run(script, world, seconds).ConfigureAwait(false); }
        catch (IOException ex) when (known && ex.Message.Contains("Cannot find context", StringComparison.OrdinalIgnoreCase))
        {
            // Another page is open since then. The script didn't run at all.
            _world = null;
            world = (_world = await _tab.IsolatedWorld("btbridge").ConfigureAwait(false)).Value;
            return await _tab.Run(script, world, seconds).ConfigureAwait(false);
        }
    }

    /// <summary>A command of the browser's control interface, on this tab.</summary>
    internal Task<JsonObject> Call(string method, JsonObject? args = null, int seconds = 15) => _tab.Call(method, args, null, seconds);

    /// <summary>The same, without waiting for an answer.</summary>
    internal void Fire(string method, JsonObject args) => _tab.Fire(method, args);

    public void Navigate(string url)
    {
        _world = null;
        _tab.Fire("Page.navigate", new JsonObject { ["url"] = url });
    }

    private void OnTabEvent(BrowserConn c, string method, JsonObject p)
    {
        // A page message ("are you sure?"): nobody sees it here, and the page is stuck until it is answered.
        if (method == "Page.javascriptDialogOpening") c.Fire("Page.handleJavaScriptDialog", new JsonObject { ["accept"] = true });
        else OnEvent?.Invoke(method, p);
    }

    private void OnBrowserEvent(string method, JsonObject p)
    {
        if (method == "Target.targetCreated")
        {
            // A window this page opened: nobody would ever see it or close it.
            if (p["targetInfo"] is JsonObject info && info["type"]?.GetValue<string>() == "page"
                && info["openerId"]?.GetValue<string>() == _tab.Id && info["targetId"]?.GetValue<string>() is { } id) _host.CloseTarget(id);
        }
        else if (method == "Target.targetDestroyed" && p["targetId"]?.GetValue<string>() == _tab.Id) OnEnded();
    }

    private void OnEnded()
    {
        if (!Finish()) return;
        Ended?.Invoke();
    }

    public void Dispose() => Finish();

    /// <summary>Closes the tab and leaves the browser, once. False if that was already done.</summary>
    private bool Finish()
    {
        if (Interlocked.Exchange(ref _over, 1) != 0) return false;
        _host.Ended -= OnEnded;
        _host.Unlisten(OnBrowserEvent);
        if (_host.Leave() || _tab == null) return true; // the last one: the browser closes, with this tab
        _host.CloseTarget(_tab.Id);
        _host.Forget(_tab);
        return true;
    }
}
