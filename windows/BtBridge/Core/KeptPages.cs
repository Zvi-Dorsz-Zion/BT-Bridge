namespace BtBridge.Core;

/// <summary>
/// Pages of the separate browser that an app on the phone has just left (or all the tabs of its own browser, <see cref="KeptBrowsers"/>). They wait here for a while, so whoever comes back in a moment
/// doesn't wait for the site to load again. Each has a name (the browser and the account), and only one of a name is kept.
/// <para>While the phone is connected they stay longer than after it went away. A page takes memory for as long as it stays.</para>
/// </summary>
public sealed class KeptPages<T> where T : class
{
    public const int HereMs = 10 * 60_000, AwayMs = 2 * 60_000;

    private sealed class Item(string name, T page, Func<bool>? here, long left)
    {
        public readonly string Name = name;
        public readonly T Page = page;
        public readonly Func<bool>? Here = here;
        public readonly long Left = left;
        /// <summary>Since when the phone is away, or -1 while it is connected.</summary>
        public long Away = -1;
    }

    private readonly string _what;
    private readonly Func<T, bool> _alive;
    private readonly Action<T> _close;
    private readonly Func<long> _now;
    private readonly long _hereMs, _awayMs;
    private readonly List<Item> _all = new();
    private readonly Timer _timer;

    /// <param name="what">For the log.</param>
    /// <param name="now">The time in milliseconds. Settable for the tests.</param>
    /// <param name="hereMs">How long a page stays while the phone is connected.</param>
    /// <param name="awayMs">And after it went away.</param>
    public KeptPages(string what, Func<T, bool> alive, Action<T> close, Func<long>? now = null, long hereMs = HereMs, long awayMs = AwayMs)
    {
        _hereMs = hereMs;
        _awayMs = awayMs;
        _what = what;
        _alive = alive;
        _close = close;
        _now = now ?? (() => Environment.TickCount64);
        _timer = new Timer(_ => Sweep(), null, 30_000, 30_000);
    }

    /// <param name="here">Whether the phone is still connected. Null: the page stays for the short time in any case.</param>
    public void Add(string name, T page, Func<bool>? here)
    {
        if (!_alive(page)) { Close(page); return; }
        List<Item> old;
        lock (_all)
        {
            old = _all.Where(i => i.Name == name && i.Page != page).ToList();
            _all.RemoveAll(i => i.Name == name);
            _all.Add(new Item(name, page, here, _now()));
        }
        foreach (var i in old) Close(i.Page);
    }

    /// <summary>The page of this name, which from now on belongs to the caller, or null.</summary>
    public T? Take(string name)
    {
        Item? i;
        lock (_all)
        {
            i = _all.Find(x => x.Name == name);
            if (i != null) _all.Remove(i);
        }
        if (i == null) return null;
        if (_alive(i.Page)) return i.Page;
        Close(i.Page);
        return null;
    }

    /// <summary>The page of this name, which goes on waiting, or null.</summary>
    public T? Find(string name) { lock (_all) return _all.Find(x => x.Name == name)?.Page; }

    public bool Any { get { lock (_all) return _all.Count > 0; } }

    /// <summary>Closes the page of this name now, or (null) all of them.</summary>
    public void Drop(string? name = null)
    {
        List<Item> old;
        lock (_all)
        {
            old = _all.Where(i => name == null || i.Name == name).ToList();
            _all.RemoveAll(old.Contains);
        }
        foreach (var i in old) Close(i.Page);
    }

    /// <summary>Closes whatever has waited long enough. By itself every half a minute.</summary>
    internal void Sweep()
    {
        List<Item> all;
        lock (_all) all = _all.ToList();
        foreach (var i in all)
        {
            // Asked outside the lock: the answers come from other parts of the program.
            if (!Old(i)) continue;
            lock (_all) if (!_all.Remove(i)) continue; // taken meanwhile
            Close(i.Page);
        }
    }

    private bool Old(Item i)
    {
        if (!_alive(i.Page)) return true;
        long now = _now();
        if (i.Here == null) return now - i.Left >= _awayMs;
        if (i.Here()) i.Away = -1;
        else if (i.Away < 0) i.Away = now;
        return now - i.Left >= _hereMs || i.Away >= 0 && now - i.Away >= _awayMs;
    }

    private void Close(T page)
    {
        try { _close(page); } catch (Exception ex) { Log.Write(_what + ": " + ex.Message); }
    }
}
