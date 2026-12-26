using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Text.Json.Nodes;
using System.Threading.Channels;

namespace BtBridge.Core;

/// <summary>
/// Messages both ways between an app on the phone and a service here (PROTOCOL.md section 12). Every message arrives once and
/// in order, also when the Wi-Fi link drops in the middle: whatever wasn't acknowledged is sent again on the link that is left.
/// A long message goes in parts, and only so much of it is on its way at a time, so it doesn't hold up everything else.
/// </summary>
public sealed class AppChannel : IDisposable
{
    // What an APP record is about: [u8 kind][u32 number][body]. The record's id is the number of the channel, chosen by the phone.
    public const byte Whole = 1, Part = 2, Ack = 3, End = 4;

    private const int Head = 5;
    /// <summary>A longer message is a mistake of the other side.</summary>
    private const int MaxMessage = 48 * 1024 * 1024;
    /// <summary>No answer for this long: the record is lost, or its link is dead and nobody has noticed yet.</summary>
    private const int ResendMs = 30_000;

    private static int Chunk(Link l) => l.IsWifi ? 64 * 1024 : 8 * 1024;
    private static int Window(Link l) => l.IsWifi ? 512 * 1024 : 64 * 1024;

    public uint Id { get; }
    /// <summary>The app's package ("com.btbridge.chat") and its name, as the phone gives them.</summary>
    public string App { get; }
    public string AppName { get; }
    /// <summary>The sites the user approved for it. Only the phone knows what was approved, and it is asked there.</summary>
    public IReadOnlySet<string> Sites { get; }
    public Session Session { get; }
    /// <summary>The user lets the app work in the background, as the phone told when the channel was opened. False from a phone before 0.16.</summary>
    public bool Background { get; internal set; }

    /// <summary>A message arrived. One at a time, in order, on a worker thread. Set before <see cref="Start"/>.</summary>
    public Action<JsonObject>? OnMessage;
    /// <summary>Once, however it ended.</summary>
    public event Action? Ended;

    /// <summary>A record that wasn't acknowledged yet. <see cref="On"/>: the link it went out on, or null when it has to be sent.</summary>
    private sealed class Out(uint n, byte[] rec)
    {
        public readonly uint N = n;
        public readonly byte[] Rec = rec;
        public Link? On;
        public long At;
    }

    private readonly CancellationTokenSource _stop = new();
    private readonly object _sending = new(), _receiving = new();
    private readonly List<Out> _out = new();
    private readonly SemaphoreSlim _wake = new(0);
    private uint _lastOut;
    private uint _nextIn = 1;
    private readonly Dictionary<uint, (byte Kind, ReadOnlyMemory<byte> Body)> _early = new();
    private readonly MemoryStream _parts = new();
    private readonly Channel<JsonObject> _ready = Channel.CreateUnbounded<JsonObject>(new() { SingleReader = true });
    private int _over;

    internal AppChannel(Session session, uint id, string app, string appName, IReadOnlySet<string> sites)
    {
        Session = session;
        Id = id;
        App = app;
        AppName = appName;
        Sites = sites;
    }

    public bool Open => Volatile.Read(ref _over) == 0;

    internal void Start()
    {
        _ = Task.Run(Pump);
        _ = Task.Run(Deliver);
    }

    // ---------------------------------------------------------------- out

    /// <summary>Never blocks. A message on a channel that has ended is dropped.</summary>
    public void Send(JsonObject message) => SendText(Rec.Text(message));

    /// <summary>The same, for a message that is already written (JSON in UTF-8).</summary>
    public void SendText(byte[] bytes)
    {
        if (!Open) return;
        int chunk;
        try { chunk = Chunk(Session.DataLink); } catch (IOException) { return; }
        lock (_sending)
        {
            int at = 0;
            do
            {
                int n = Math.Min(chunk, bytes.Length - at);
                var body = new byte[Head + n];
                body[0] = at + n == bytes.Length ? Whole : Part;
                BinaryPrimitives.WriteUInt32BigEndian(body.AsSpan(1), ++_lastOut);
                bytes.AsSpan(at, n).CopyTo(body.AsSpan(Head));
                _out.Add(new Out(_lastOut, Rec.Make(Rec.App, Id, body)));
                at += n;
            } while (at < bytes.Length);
        }
        Wake();
    }

    internal void Wake()
    {
        try { if (_wake.CurrentCount == 0) _wake.Release(); } catch (ObjectDisposedException) { }
    }

    private async Task Pump()
    {
        var ct = _stop.Token;
        try
        {
            while (true)
            {
                Link link;
                try { link = Session.DataLink; }
                catch (IOException) { await Task.Delay(300, ct); continue; } // the session is just closing, and ends this too
                Out? next = null;
                bool waiting;
                lock (_sending)
                {
                    long flying = 0, now = Environment.TickCount64;
                    foreach (var o in _out)
                    {
                        if (o.On != null && (!o.On.Alive || now - o.At > ResendMs)) o.On = null;
                        if (o.On != null) flying += o.Rec.Length;
                        else next ??= o;
                    }
                    if (next != null && flying > 0 && flying + next.Rec.Length > Window(link)) next = null;
                    if (next != null) { next.On = link; next.At = now; }
                    waiting = _out.Count > 0;
                }
                if (next == null)
                {
                    // While something is on its way: looks again now and then, for a link that died.
                    await _wake.WaitAsync(waiting ? 2000 : Timeout.Infinite, ct);
                    continue;
                }
                try
                {
                    if (next.Rec.Length <= Session.BulkRecord) link.Send(next.Rec);
                    else await Task.Run(() => link.SendData(next.Rec, ct), CancellationToken.None);
                    Session.TouchData();
                }
                catch (IOException)
                {
                    lock (_sending) next.On = null;
                    await Task.Delay(300, ct);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { Log.Write("app channel: " + ex); Close("שגיאה"); }
    }

    // ---------------------------------------------------------------- in

    /// <summary>Runs on the link's reading thread: never blocks, and never throws (that would close the link).</summary>
    internal void OnRecord(ReadOnlyMemory<byte> body)
    {
        if (body.Length < Head) return;
        byte kind = body.Span[0];
        uint n = BinaryPrimitives.ReadUInt32BigEndian(body.Span[1..]);
        switch (kind)
        {
            case Ack:
                lock (_sending) _out.RemoveAll(o => o.N <= n);
                Wake();
                break;
            case End:
                Finish();
                break;
            case Whole or Part:
                Session.TouchData();
                uint have;
                lock (_receiving)
                {
                    // Far ahead of what is missing: not something the other side may send.
                    if (n >= _nextIn && n - _nextIn < 10_000) _early[n] = (kind, body[Head..]);
                    while (_early.Remove(_nextIn, out var r))
                    {
                        _nextIn++;
                        Take(r.Kind, r.Body);
                    }
                    have = _nextIn - 1;
                }
                SendAck(have);
                break;
        }
    }

    private void Take(byte kind, ReadOnlyMemory<byte> body)
    {
        ReadOnlyMemory<byte> all = body;
        if (kind == Part || _parts.Length > 0)
        {
            if (_parts.Length + body.Length > MaxMessage)
            {
                Close("הודעה ארוכה מדי");
                return;
            }
            _parts.Write(body.Span);
            if (kind == Part) return;
            all = _parts.ToArray();
            _parts.SetLength(0);
            if (_parts.Capacity > 1 << 20) _parts.Capacity = 0;
        }
        try { _ready.Writer.TryWrite(Rec.ParseJson(all)); }
        catch (Exception ex) { Log.Write("app message: " + ex.Message); }
    }

    private void SendAck(uint have)
    {
        var b = new byte[Head];
        b[0] = Ack;
        BinaryPrimitives.WriteUInt32BigEndian(b.AsSpan(1), have);
        // Lost with its link: what it was about is sent again, and is then acknowledged again.
        try { Session.ControlLink.Send(Rec.Make(Rec.App, Id, b)); } catch { }
    }

    private async Task Deliver()
    {
        try
        {
            await foreach (var m in _ready.Reader.ReadAllAsync(_stop.Token))
                try { OnMessage?.Invoke(m); }
                catch (Exception ex) { Log.Write($"app {App}: {ex}"); }
        }
        catch (OperationCanceledException) { }
    }

    // ---------------------------------------------------------------- end

    /// <summary>Ends it from this side, and says why.</summary>
    public void Close(string why = "")
    {
        if (!Open) return;
        SendEnd(Session, Id, why);
        Finish();
    }

    internal static void SendEnd(Session s, uint id, string why)
    {
        var text = Crypto.Utf8(why);
        var b = new byte[Head + text.Length];
        b[0] = End;
        text.CopyTo(b, Head);
        try { s.ControlLink.Send(Rec.Make(Rec.App, id, b)); } catch { }
    }

    /// <summary>Without a word to the other side: it ended it, or the connection to it is gone.</summary>
    internal void Finish()
    {
        if (Interlocked.Exchange(ref _over, 1) != 0) return;
        _stop.Cancel();
        // Not on this thread: it may be the one that reads the link, and a service may take its time.
        _ = Task.Run(() =>
        {
            foreach (var on in Ended?.GetInvocationList() ?? Array.Empty<Delegate>())
                try { ((Action)on)(); }
                catch (Exception ex) { Log.Write("app channel end: " + ex.Message); }
        });
    }

    public void Dispose() => Close();
}

/// <summary>The channels of one session (PROTOCOL.md section 12).</summary>
public sealed class AppHub(Session session)
{
    private const int MaxChannels = 32;
    private readonly ConcurrentDictionary<uint, AppChannel> _all = new();

    public bool Any => !_all.IsEmpty;

    /// <summary>The caller sets <see cref="AppChannel.OnMessage"/>, and then starts it.</summary>
    internal AppChannel Add(uint id, string app, string appName, IReadOnlySet<string> sites)
    {
        if (_all.Count >= MaxChannels) throw new RemoteException("busy", "יותר מדי אפליקציות מחוברות דרך הגשר בבת אחת");
        var c = new AppChannel(session, id, app, appName, sites);
        if (!_all.TryAdd(id, c)) throw new RemoteException("exists", "הערוץ כבר פתוח");
        c.Ended += () => _all.TryRemove(id, out _);
        // The session closed while this one was being added, and didn't see it.
        if (session.Closed) { c.Finish(); throw new IOException("החיבור נסגר"); }
        return c;
    }

    internal void OnRecord(uint id, ReadOnlyMemory<byte> body)
    {
        if (_all.TryGetValue(id, out var c)) c.OnRecord(body);
        // The phone still talks to one that has ended here.
        else if (body.Length > 0 && body.Span[0] is AppChannel.Whole or AppChannel.Part) AppChannel.SendEnd(session, id, "");
    }

    /// <summary>A link went away: what was on its way there has to go on the other one.</summary>
    internal void LinkClosed() { foreach (var c in _all.Values) c.Wake(); }

    /// <summary><paramref name="why"/>: tells the phone (this computer doesn't allow it any more). Null: the connection is gone.</summary>
    public void StopAll(string? why = null)
    {
        foreach (var c in _all.Values)
            if (why == null) c.Finish();
            else c.Close(why);
    }
}
