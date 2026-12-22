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

    /// <summary>The tab is gone without being asked to: the browser ended, or the page closed itself.</summary>
    public event Action? Ended;

    private BackgroundTab(BrowserHost host) => _host = host;

    public static async Task<BackgroundTab> OpenAsync(string prefer, string downloadDir, string url)
    {
        var t = new BackgroundTab(await BrowserHost.UseAsync(prefer, downloadDir).ConfigureAwait(false));
        try
        {
            t._tab = await t._host.CreateTab(1280, 900, t.OnTabEvent).ConfigureAwait(false);
            t._host.Listen(t.OnBrowserEvent);
            t._host.Ended += t.OnEnded;
            await t._tab.Call("Page.navigate", new JsonObject { ["url"] = url }).ConfigureAwait(false);
            return t;
        }
        catch { t.Dispose(); throw; }
    }

    /// <summary>Runs a script in the page and returns its result as text. A promise is waited for (up to 15 seconds).</summary>
    public Task<string> Eval(string expr) => _tab.Eval(expr, wait: true);

    public void Navigate(string url) => _tab.Fire("Page.navigate", new JsonObject { ["url"] = url });

    private void OnTabEvent(BrowserConn c, string method, JsonObject p)
    {
        // A page message ("are you sure?"): nobody sees it here, and the page is stuck until it is answered.
        if (method == "Page.javascriptDialogOpening") c.Fire("Page.handleJavaScriptDialog", new JsonObject { ["accept"] = true });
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
