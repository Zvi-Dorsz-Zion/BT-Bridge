namespace BtBridge.Core;

/// <summary>
/// The tabs that each phone has in the separate browser, while nobody there looks at them (PROTOCOL.md section 7, "keep"). The whole
/// <see cref="RemoteBrowser"/> waits, with its connections to the tabs, so whoever comes back finds every page as it was left.
/// They wait for as long as the phone is connected, and a quarter of an hour after it went away.
/// </summary>
internal static class KeptBrowsers
{
    public const long AwayMs = 15 * 60_000;

    /// <summary>By the phone's fingerprint.</summary>
    private static readonly KeptPages<RemoteBrowser> All = new("browser tabs", b => b.Alive, b => b.Dispose(), hereMs: long.MaxValue, awayMs: AwayMs);

    private static readonly object Gate = new();
    /// <summary>How many times all the tabs were closed: of one phone, and of everyone.</summary>
    private static readonly Dictionary<string, int> Closed = new();
    private static int _closedAll;

    public static bool Any => All.Any;

    /// <summary>How many tabs wait for this phone.</summary>
    public static int Count(string fp) => All.Find(fp)?.Count ?? 0;

    /// <summary>Before a browser is opened. When its tabs were closed after this, they aren't kept (<see cref="Join"/>).</summary>
    public static (int One, int Every) Mark(string fp) { lock (Gate) return (Closed.GetValueOrDefault(fp), _closedAll); }

    /// <summary>From now on the tabs of <paramref name="b"/> stay when its viewer leaves.</summary>
    public static void Join(RemoteBrowser b, Bridge bridge, string fp, (int, int) mark) => b.Keep = () =>
    {
        lock (Gate)
        {
            if (Mark(fp) != mark) return false;
            // The browser ends (it moves to a window on the computer, or crashed): there is nothing to come back to.
            b.Ended += () => All.Drop(fp);
            All.Add(fp, b, () => bridge.Sessions.Any(s => s.PeerFp == fp));
            return true;
        }
    };

    /// <summary>
    /// The tabs that wait for this phone, or null. One phone looks at one browser: a stream that it left just now, and that hasn't ended
    /// here yet, ends first.
    /// </summary>
    /// <param name="prefer">The browser of the settings. Tabs of another one aren't given: the logins are elsewhere now.</param>
    public static RemoteBrowser? Take(string fp, string prefer)
    {
        foreach (var old in Viewing(fp)) old.Stop();
        if (All.Take(fp) is not { } b) return null;
        if (BrowserHost.FindBrowser(prefer) is { } exe && BrowserHost.KindOf(exe) == b.Kind) return b;
        b.Dispose();
        return null;
    }

    private static List<ScreenSource> Viewing(string fp) =>
        ScreenSource.All.Where(x => x.Session.PeerFp == fp && x.Owned is RemoteBrowser { Keep: not null }).ToList();

    /// <summary>All the tabs of this phone close now, also those that it looks at.</summary>
    public static void Close(string fp)
    {
        lock (Gate) Closed[fp] = Closed.GetValueOrDefault(fp) + 1;
        All.Drop(fp);
        foreach (var x in Viewing(fp)) x.Stop();
    }

    /// <summary>All that wait, of every phone. What is viewed now goes on, and closes when its viewer leaves.</summary>
    public static void CloseAll()
    {
        lock (Gate) _closedAll++;
        All.Drop();
    }
}
