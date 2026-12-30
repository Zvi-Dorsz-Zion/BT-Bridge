using System.Collections.Concurrent;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

public interface IRequestHandler
{
    /// <summary>Returns the response, or null when the handler replied itself (streams).</summary>
    Task<JsonObject?> HandleAsync(Session s, uint id, JsonObject req);
    void OnEvent(Session s, JsonObject ev);
}

/// <summary>Consumer of an incoming DATA…END stream.</summary>
public interface IStreamSink
{
    void OnData(ReadOnlySpan<byte> data);
    void OnEnd(JsonObject end);
    void OnFail(string why);
}

/// <summary>One authenticated connection to another device, over one or two links.</summary>
public sealed class Session
{
    public string PeerName { get; }
    public string PeerOs { get; }
    public string PeerFp { get; }
    public string PeerAddress { get; }
    public bool Initiator { get; }
    /// <summary>When the connection was made (Environment.TickCount64).</summary>
    public long CreatedAt { get; } = Environment.TickCount64;
    public byte[] LinkKey { get; }
    public bool Closed { get; private set; }
    /// <summary>The other side's program version ("0.3.0").</summary>
    public string PeerApp { get; }
    public IReadOnlySet<string> PeerCaps { get; }
    public bool Has(string cap) => PeerCaps.Contains(cap);

    /// <summary>Wi-Fi addresses the other side announced (PROTOCOL.md section 5).</summary>
    public string[] PeerIps { get; set; } = Array.Empty<string>();
    public int PeerPort { get; set; }

    /// <summary>The other side's address, when this connection was opened over Wi-Fi without Bluetooth (PROTOCOL.md section 9); otherwise null.</summary>
    public string? WifiAddress { get; init; }

    /// <summary>The phone's battery (PROTOCOL.md section 5, "battery"), or -1 before it reported.</summary>
    public int Battery { get; set; } = -1;
    public bool Charging { get; set; }

    /// <summary>Wi-Fi link ids already accepted on this session: a recorded hello can't be replayed (PROTOCOL.md section 6).</summary>
    public HashSet<string> UsedLinkIds { get; } = new();

    public event Action<Session>? Changed;
    public event Action<Session>? OnClosed;
    /// <summary>The Wi-Fi link dropped while Bluetooth is still up.</summary>
    public event Action<Session>? WifiLost;

    /// <summary>The computer's internet for the phone's own browser screen (PROTOCOL.md section 11). Set before the first link.</summary>
    public NetRelay? Net { get; set; }

    /// <summary>Apps on the phone that work through the bridge (PROTOCOL.md section 12).</summary>
    public AppHub Apps { get; }

    private readonly IRequestHandler _handler;
    private readonly object _gate = new();
    private Link? _bt, _wifi;
    private long _nextId;
    private readonly ConcurrentDictionary<uint, TaskCompletionSource<JsonObject>> _pending = new();
    private readonly ConcurrentDictionary<uint, TaskCompletionSource<JsonObject>> _done = new();
    private readonly ConcurrentDictionary<uint, SinkEntry> _sinks = new();
    private readonly ConcurrentDictionary<uint, CancellationTokenSource> _outgoing = new();
    private readonly Timer _watchdog;

    private readonly ConcurrentDictionary<uint, Action> _cancelHandlers = new();

    /// <summary>Last time a file or screen stream moved data (for closing an idle direct network).</summary>
    public long LastDataActivity => Interlocked.Read(ref _lastData);
    private long _lastData = Environment.TickCount64;
    /// <summary>The cable to this phone (PROTOCOL.md section 10), once found; null when there is none.</summary>
    public UsbPhone? Usb { get; set; }
    /// <summary>One search for the cable at a time, and none before this moment (Environment.TickCount64).</summary>
    public SemaphoreSlim UsbGate { get; } = new(1, 1);
    public long UsbRetryAt { get; set; }
    public bool UsbHinted { get; set; }
    /// <summary>The phone got a new version of the app from here. Installing it will close this connection for a moment.</summary>
    public bool UpdateSent { get; set; }

    /// <summary>The cable didn't work: the next minute goes without it.</summary>
    public void DropUsb()
    {
        var u = Usb;
        Usb = null;
        UsbRetryAt = Environment.TickCount64 + 60_000;
        if (u != null) _ = Task.Run(u.Dispose);
    }

    /// <summary>A file that the other side is moving to or from the cable now: it reports how much is done.</summary>
    public sealed class UsbWork(Action<long>? progress)
    {
        public long At = Environment.TickCount64;
        public void Report(long done) { Interlocked.Exchange(ref At, Environment.TickCount64); progress?.Invoke(done); }
    }
    private readonly ConcurrentDictionary<uint, UsbWork> _usbWork = new();

    public bool HasActiveStreams => !_sinks.IsEmpty || !_outgoing.IsEmpty || !_cancelHandlers.IsEmpty;

    private sealed class SinkEntry(IStreamSink sink, bool sticky)
    {
        public IStreamSink Sink { get; } = sink;
        /// <summary>Sticky streams (files) fail when their link drops. Screen streams survive a link change.</summary>
        public bool Sticky { get; } = sticky;
        public Link? Link;
        public long LastActivity = Environment.TickCount64;
    }

    public Session(HandshakeResult hr, string peerAddress, bool initiator, IRequestHandler handler)
    {
        PeerName = hr.PeerName;
        PeerOs = hr.PeerOs;
        PeerFp = hr.PeerFp;
        PeerAddress = peerAddress;
        Initiator = initiator;
        LinkKey = hr.LinkKey;
        PeerApp = hr.PeerApp;
        PeerCaps = hr.PeerCaps;
        _handler = handler;
        Apps = new AppHub(this);
        _nextId = initiator ? -1 : 0;
        _watchdog = new Timer(_ => Watchdog(), null, 15_000, 15_000);
    }

    /// <summary>
    /// Nothing can go through any more. True a moment before <see cref="Closed"/>: a link that just died fails the requests
    /// on it before the session has finished closing.
    /// </summary>
    public bool Down { get { lock (_gate) return Closed || (_bt is not { Alive: true } && _wifi is not { Alive: true }); } }

    public bool HasWifi { get { lock (_gate) return _wifi is { Alive: true }; } }
    public string LinkText
    {
        get { lock (_gate) return _wifi is not { Alive: true } ? "בלוטוס" : _bt == null ? "וויפי" : "וויפי + בלוטוס"; }
    }

    private Link Control
    {
        get { lock (_gate) return _bt ?? _wifi ?? throw new IOException("החיבור נסגר"); }
    }

    /// <summary>For short records that must not wait behind data (the acknowledgements of an app's channel).</summary>
    internal Link ControlLink => Control;

    public Link DataLink
    {
        get { lock (_gate) return _wifi is { Alive: true } w ? w : _bt ?? throw new IOException("החיבור נסגר"); }
    }

    /// <summary>From this size a control record is "big" (PROTOCOL.md section 6).</summary>
    public const int BulkRecord = 4096;

    /// <summary>
    /// Big control records (a long folder listing, search results, a long copied text) take the Wi-Fi link when there is
    /// one: they are heavy for Bluetooth. Small ones, among them every request that changes something, stay on Bluetooth,
    /// so a Wi-Fi link that just died can't lose them (PROTOCOL.md section 6, "bulk").
    /// </summary>
    private Link LinkFor(byte[] record)
    {
        if (record.Length >= BulkRecord && Has("bulk"))
            lock (_gate) if (_wifi is { Alive: true } w) return w;
        return Control;
    }

    /// <summary>Seconds to wait before asking again, or 0 for a request that must not be sent twice. A search takes up to 20 by itself.</summary>
    private static int AgainAfter(string? op) => op switch
    {
        "list" or "info" or "windows" or "apps" or "log" or "pages" or "pc-tabs" or "window-url" or "outline" or "word" or "word-find" or "chat" or "chat-list" or "media" or "console" or "settings-get" or "browser-profiles" => 12,
        "search" => 32,
        _ => 0,
    };

    public void Attach(Link link)
    {
        Link? old;
        lock (_gate)
        {
            if (link.IsWifi) { old = _wifi; _wifi = link; }
            else { old = _bt; _bt = link; }
        }
        link.OnRecord = Dispatch;
        link.OnClosed = LinkClosed;
        link.Start();
        old?.Close("הוחלף");
        Log.Write($"session {PeerName}: {link.Kind} link up");
        Changed?.Invoke(this);
    }

    private void LinkClosed(Link link)
    {
        bool dead, wifiLost = false;
        lock (_gate)
        {
            if (_bt == link) _bt = null;
            if (_wifi == link) { _wifi = null; wifiLost = true; }
            dead = _bt == null && _wifi == null;
        }
        Net?.LinkClosed(link);
        Apps.LinkClosed();
        foreach (var (id, e) in _sinks)
            if (dead || (e.Sticky && e.Link == link))
                if (_sinks.TryRemove(id, out var gone)) gone.Sink.OnFail("החיבור נותק");
        if (dead) Close();
        else
        {
            Changed?.Invoke(this);
            if (wifiLost) WifiLost?.Invoke(this);
        }
    }

    public void Close()
    {
        Link? bt, wifi;
        lock (_gate)
        {
            if (Closed) return;
            Closed = true;
            bt = _bt; wifi = _wifi;
        }
        _watchdog.Dispose();
        bt?.Close();
        wifi?.Close();
        foreach (var t in _pending.Values) t.TrySetException(new IOException("החיבור נסגר"));
        foreach (var t in _done.Values) t.TrySetException(new IOException("החיבור נסגר"));
        foreach (var c in _outgoing.Values) c.Cancel();
        foreach (var e in _sinks.Values) e.Sink.OnFail("החיבור נסגר");
        _sinks.Clear();
        Net?.StopAll();
        Apps.StopAll();
        DropUsb();
        Log.Write($"session {PeerName} closed");
        OnClosed?.Invoke(this);
    }

    /// <summary>
    /// Closes on purpose, and says so first (PROTOCOL.md section 5, "bye"): "user" when the user disconnected, "exit" when
    /// the program closes. Waits up to a second and a half, so not for the window's thread.
    /// </summary>
    public void Leave(string why)
    {
        if (!Closed && Has("bye"))
        {
            try { SendEvent(new JsonObject { ["ev"] = "bye", ["why"] = why }); } catch { }
            // The other side closes when it reads this, and that closes this side too.
            for (int i = 0; i < 30 && !Closed; i++) Thread.Sleep(50);
        }
        Close();
    }

    private void Watchdog()
    {
        try
        {
            var now = Environment.TickCount64;
            foreach (var (id, e) in _sinks)
                if (now - Interlocked.Read(ref e.LastActivity) > 90_000 && _sinks.TryRemove(id, out _))
                    e.Sink.OnFail("ההעברה נתקעה");
        }
        catch (Exception ex) { Log.Write("watchdog: " + ex.Message); }
    }

    // ---------------------------------------------------------------- outgoing

    public uint NewId() => (uint)Interlocked.Add(ref _nextId, 2);

    public async Task<JsonObject> RequestAsync(JsonObject req, CancellationToken ct = default, uint? id = null, int timeoutSec = 60)
    {
        var rid = id ?? NewId();
        var tcs = new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        _pending[rid] = tcs;
        try
        {
            Control.Send(Rec.Json(Rec.Req, rid, req));
            // A big answer comes over Wi-Fi, and is lost when that link is already dead without anyone having noticed.
            // A question that changes nothing is then asked once more, for an answer over Bluetooth.
            int first = Has("bulk") && HasWifi ? AgainAfter(req["op"]?.GetValue<string>()) : 0;
            JsonObject? res = null;
            if (first > 0 && first < timeoutSec)
            {
                try { res = await tcs.Task.WaitAsync(TimeSpan.FromSeconds(first), ct); }
                catch (TimeoutException)
                {
                    Log.Write($"session {PeerName}: no answer to {req["op"]}, asking again");
                    var again = req.DeepClone().AsObject();
                    again["again"] = true;
                    Control.Send(Rec.Json(Rec.Req, rid, again));
                    timeoutSec -= first;
                }
            }
            res ??= await tcs.Task.WaitAsync(TimeSpan.FromSeconds(timeoutSec), ct);
            ThrowIfError(res);
            return res;
        }
        catch (TimeoutException) { throw new IOException("אין תשובה מהמכשיר השני"); }
        finally { _pending.TryRemove(rid, out _); }
    }

    public static void ThrowIfError(JsonObject o)
    {
        if (o["err"] is JsonNode e)
            throw new RemoteException(e.GetValue<string>(), o["msg"]?.GetValue<string>() ?? e.GetValue<string>());
    }

    /// <summary>From this size it is worth the work of making an answer smaller, for a phone that knows how to read it ("zip").</summary>
    private const int ZipFrom = 1500;

    /// <param name="again">The first answer got lost on Wi-Fi, so this one goes over Bluetooth whatever its size.</param>
    public void Reply(uint id, JsonObject o, bool again = false)
    {
        var r = Rec.Json(Rec.Res, id, o);
        if (r.Length >= ZipFrom && Has("zip")) r = Rec.Zip(r);
        (again ? Control : LinkFor(r)).Send(r);
    }

    /// <summary>An event that may be long (copied text).</summary>
    public void SendBulkEvent(JsonObject o)
    {
        var r = Rec.Json(Rec.Evt, 0, o);
        LinkFor(r).Send(r);
    }

    public void SendEvent(JsonObject o) => Control.Send(Rec.Json(Rec.Evt, 0, o));
    public void SendDone(uint id, JsonObject o) => Control.Send(Rec.Json(Rec.Done, id, o));

    public void Cancel(uint id)
    {
        if (_outgoing.TryGetValue(id, out var c)) c.Cancel();
        if (_sinks.TryRemove(id, out var e)) e.Sink.OnFail("בוטל");
        if (_cancelHandlers.TryRemove(id, out var h)) h();
        try { Control.Send(Rec.Make(Rec.Cancel, id, default)); } catch { }
    }

    public void ExpectStream(uint id, IStreamSink sink, bool sticky = true) => _sinks[id] = new SinkEntry(sink, sticky);
    public void ForgetStream(uint id) => _sinks.TryRemove(id, out _);

    /// <summary>Runs when the other side cancels stream id (used by long-running sources such as screen sharing).</summary>
    public void ExpectCancel(uint id, Action onCancel) => _cancelHandlers[id] = onCancel;
    public void ForgetCancel(uint id) => _cancelHandlers.TryRemove(id, out _);
    public void TouchData() => Interlocked.Exchange(ref _lastData, Environment.TickCount64);

    public Task<JsonObject> ExpectDone(uint id)
    {
        var tcs = new TaskCompletionSource<JsonObject>(TaskCreationOptions.RunContinuationsAsynchronously);
        _done[id] = tcs;
        return tcs.Task;
    }

    public void ForgetDone(uint id) => _done.TryRemove(id, out _);

    public UsbWork ExpectUsb(uint id, Action<long>? progress = null) => _usbWork[id] = new UsbWork(progress);
    public void ForgetUsb(uint id) => _usbWork.TryRemove(id, out _);

    /// <summary>Tells the other side how much of a cable transfer is done, about twice a second (PROTOCOL.md section 10).</summary>
    public Action<int> UsbReporter(uint id)
    {
        long sum = 0, told = Environment.TickCount64;
        return n =>
        {
            sum += n;
            TouchData();
            if (Environment.TickCount64 - told < 500) return;
            told = Environment.TickCount64;
            SendEvent(new JsonObject { ["ev"] = "usb", ["id"] = id, ["done"] = sum });
        };
    }

    /// <summary>The end of a stream whose contents went over the cable (or why they didn't).</summary>
    public void SendEnd(uint id, JsonObject o) => Control.Send(Rec.Json(Rec.End, id, o));

    /// <summary>Waits for the other side to finish with a file from the cable, as long as it keeps reporting.</summary>
    public static async Task<JsonObject> WaitUsbDone(Task<JsonObject> done, UsbWork work, CancellationToken ct)
    {
        while (true)
        {
            try { return await done.WaitAsync(TimeSpan.FromSeconds(30), ct); }
            catch (TimeoutException) when (Environment.TickCount64 - Interlocked.Read(ref work.At) < 120_000) { }
        }
    }

    /// <summary>Sends src as DATA records on the data link, then END on the same link.</summary>
    public async Task StreamOutAsync(uint id, Stream src, Action<int>? progress, CancellationToken ct, long max = long.MaxValue)
    {
        var link = DataLink;
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        _outgoing[id] = cts;
        try
        {
            var buf = new byte[link.ChunkSize];
            int n;
            while (max > 0 && (n = await src.ReadAsync(buf.AsMemory(0, (int)Math.Min(buf.Length, max)), cts.Token)) > 0)
            {
                max -= n;
                var rec = Rec.Make(Rec.Data, id, buf.AsSpan(0, n));
                await Task.Run(() => link.SendData(rec, cts.Token), CancellationToken.None);
                progress?.Invoke(n);
                TouchData();
            }
            link.SendData(Rec.Json(Rec.End, id, new JsonObject { ["ok"] = true }), CancellationToken.None);
        }
        catch (OperationCanceledException)
        {
            try { link.SendData(Rec.Json(Rec.End, id, new JsonObject { ["err"] = "cancelled" }), CancellationToken.None); } catch { }
            throw;
        }
        catch (Exception ex) when (ex is not IOException || link.Alive)
        {
            // A local read error: tell the other side, so it doesn't wait for the rest.
            try { link.SendData(Rec.Json(Rec.End, id, new JsonObject { ["err"] = Heb.Of(ex) }), CancellationToken.None); } catch { }
            throw;
        }
        finally { _outgoing.TryRemove(id, out _); }
    }

    // ---------------------------------------------------------------- incoming

    private void Dispatch(Link link, byte[] plain)
    {
        var (type, id, body) = Rec.Parse(plain);
        switch (type)
        {
            case Rec.Req:
                var req = Rec.ParseJson(body);
                _ = Task.Run(() => HandleRequest(id, req));
                break;
            case Rec.Res:
                if (_pending.TryRemove(id, out var p)) p.TrySetResult(Rec.ParseJson(body));
                break;
            case Rec.Done:
                if (_done.TryRemove(id, out var d)) d.TrySetResult(Rec.ParseJson(body));
                break;
            case Rec.Data:
                Interlocked.Exchange(ref _lastData, Environment.TickCount64);
                if (_sinks.TryGetValue(id, out var e))
                {
                    e.Link ??= link;
                    Interlocked.Exchange(ref e.LastActivity, Environment.TickCount64);
                    try { e.Sink.OnData(body.Span); }
                    catch (Exception ex)
                    {
                        _sinks.TryRemove(id, out _);
                        e.Sink.OnFail(Heb.Of(ex));
                        try { Control.Send(Rec.Make(Rec.Cancel, id, default)); } catch { }
                    }
                }
                break;
            case Rec.End:
                if (_sinks.TryRemove(id, out var end))
                {
                    var o = Rec.ParseJson(body);
                    if (o["err"] != null) end.Sink.OnFail(o["err"]!.GetValue<string>() == "cancelled" ? "בוטל" : o["err"]!.GetValue<string>());
                    else end.Sink.OnEnd(o);
                }
                break;
            case Rec.Cancel:
                if (_outgoing.TryGetValue(id, out var c)) c.Cancel();
                if (_sinks.TryRemove(id, out var cs)) cs.Sink.OnFail("בוטל בצד השני");
                if (_cancelHandlers.TryRemove(id, out var ch)) ch();
                break;
            case Rec.Net:
                Net?.OnRecord(link, id, body);
                break;
            case Rec.App:
                Apps.OnRecord(id, body);
                break;
            case Rec.Evt:
                try
                {
                    var ev = Rec.ParseJson(body);
                    if (ev["ev"]?.GetValue<string>() == "usb") UsbProgress(ev["id"]!.GetValue<uint>(), ev["done"]?.GetValue<long>() ?? 0);
                    else _handler.OnEvent(this, ev);
                }
                catch (Exception ex) { Log.Write("event: " + ex.Message); }
                break;
        }
    }

    /// <summary>Nothing moves on the stream itself while its file is on the cable, so this is what keeps it alive.</summary>
    private void UsbProgress(uint id, long done)
    {
        TouchData();
        if (_sinks.TryGetValue(id, out var e)) Interlocked.Exchange(ref e.LastActivity, Environment.TickCount64);
        if (_usbWork.TryGetValue(id, out var w)) w.Report(done);
    }

    private async Task HandleRequest(uint id, JsonObject req)
    {
        JsonObject? res;
        try { res = await _handler.HandleAsync(this, id, req); }
        catch (RemoteException ex) { res = new JsonObject { ["err"] = ex.Code, ["msg"] = Heb.Of(ex) }; }
        catch (FileNotFoundException ex) { res = new JsonObject { ["err"] = "notfound", ["msg"] = Heb.Of(ex) }; }
        catch (DirectoryNotFoundException ex) { res = new JsonObject { ["err"] = "notfound", ["msg"] = Heb.Of(ex) }; }
        catch (UnauthorizedAccessException ex) { res = new JsonObject { ["err"] = "denied", ["msg"] = Heb.Of(ex) }; }
        catch (OperationCanceledException) { res = null; }
        catch (Exception ex) { res = new JsonObject { ["err"] = "io", ["msg"] = Heb.Of(ex) }; }
        if (res != null)
        {
            try { Reply(id, res, again: req["again"]?.GetValue<bool>() == true); } catch { }
        }
    }
}
