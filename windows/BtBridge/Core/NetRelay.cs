using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Threading.Channels;

namespace BtBridge.Core;

/// <summary>
/// The computer's internet for the phone's own browser screen (PROTOCOL.md section 11, "net"): opens the connections the
/// phone asks for, and passes their bytes both ways. They leave this computer like those of any program on it, so
/// whatever filters its internet filters these too. One per session.
/// </summary>
public sealed class NetRelay(Session session, Func<bool> allowed, Func<IPAddress, bool> mayReach)
{
    // What a NET record is about. Its id is the number of the connection, chosen by the phone.
    public const byte Open = 1, Opened = 2, Data = 3, More = 4, Fin = 5, Reset = 6;
    // Why a connection was refused or ended.
    public const byte Closed = 0, Blocked = 1, NoName = 2, Unreachable = 3, TimedOut = 4, Denied = 5, TooMany = 6;

    private const int MaxConnections = 256;

    /// <summary>Small records on Bluetooth: a page that downloads a lot must not hold up everything else in the queue.</summary>
    private static int Chunk(Link l) => l.IsWifi ? 64 * 1024 : 4 * 1024;
    /// <summary>How much may be on its way for one connection before the other side has taken it.</summary>
    private static int Window(Link l) => l.IsWifi ? 512 * 1024 : 64 * 1024;

    private readonly ConcurrentDictionary<uint, Conn> _conns = new();
    /// <summary>One data record at a time enters each link's queue, so the connections take turns there (Wi-Fi, Bluetooth).</summary>
    private readonly SemaphoreSlim _wifiTurn = new(1, 1), _btTurn = new(1, 1);

    /// <summary>The phone has connections to sites open now.</summary>
    public bool Busy => !_conns.IsEmpty;

    /// <summary>A NET record arrived. Runs on the link's reading thread: never blocks, and never throws (that would close the link).</summary>
    public void OnRecord(Link link, uint id, ReadOnlyMemory<byte> body)
    {
        if (body.Length == 0) return;
        session.TouchData();
        var rest = body[1..];
        byte kind = body.Span[0];
        if (kind == Open)
        {
            OpenConn(link, id, rest);
            return;
        }
        // Not there any more: the phone hasn't heard yet that it ended.
        if (!_conns.TryGetValue(id, out var c)) return;
        switch (kind)
        {
            case Data: c.FromPhone(rest); break;
            case Fin: c.FromPhone(null); break;
            case More when rest.Length == 4: c.AddCredit(BinaryPrimitives.ReadInt32BigEndian(rest.Span)); break;
            case Reset: c.Stop(); break;
        }
    }

    private void OpenConn(Link link, uint id, ReadOnlyMemory<byte> rest)
    {
        var c = new Conn(this, link, id);
        byte? no = !allowed() ? Denied : _conns.Count >= MaxConnections ? TooMany : null;
        string host = "";
        int port = 0;
        if (no == null && !Target(rest.Span, out host, out port)) no = Unreachable;
        // An id that is still in use is a mistake of the other side; the connection that has it stays as it is.
        if (no == null && !_conns.TryAdd(id, c)) return;
        if (no is { } why)
        {
            SendReset(link, id, why);
            return;
        }
        c.AddCredit(BinaryPrimitives.ReadInt32BigEndian(rest.Span));
        _ = Task.Run(() => c.Run(host, port));
    }

    /// <summary>"host:port" after the four bytes of the window. An IPv6 address comes in brackets.</summary>
    private static bool Target(ReadOnlySpan<byte> rest, out string host, out int port)
    {
        host = "";
        port = 0;
        if (rest.Length is < 7 or > 300) return false;
        var text = System.Text.Encoding.UTF8.GetString(rest[4..]);
        int colon = text.LastIndexOf(':');
        if (colon <= 0) return false;
        host = text[..colon].Trim('[', ']');
        return host.Length > 0 && int.TryParse(text.AsSpan(colon + 1), System.Globalization.NumberStyles.None, null, out port) && port is > 0 and <= 65535;
    }

    /// <summary>A link closed: whatever was on its way there is lost, so the connections that used it can't go on.</summary>
    public void LinkClosed(Link link)
    {
        foreach (var c in _conns.Values) if (c.Link == link) c.Stop();
    }

    /// <summary>Ends all the connections: the session closed, or the computer doesn't allow this any more.</summary>
    public void StopAll(bool tell = false)
    {
        foreach (var c in _conns.Values)
        {
            if (tell) SendReset(c.Link, c.Id, Denied);
            c.Stop();
        }
    }

    private static void SendReset(Link link, uint id, byte why)
    {
        try { link.Send(Rec.Make(Rec.Net, id, new[] { Reset, why })); } catch { }
    }

    private static byte[] WithNumber(uint id, byte kind, int n)
    {
        var b = new byte[5];
        b[0] = kind;
        BinaryPrimitives.WriteInt32BigEndian(b.AsSpan(1), n);
        return Rec.Make(Rec.Net, id, b);
    }

    private async Task SendData(Link link, byte[] rec, CancellationToken ct)
    {
        var turn = link.IsWifi ? _wifiTurn : _btTurn;
        await turn.WaitAsync(ct);
        // Waits for a place in the link's queue, on a thread that may block.
        try { await Task.Run(() => link.SendData(rec, ct), CancellationToken.None); }
        finally { turn.Release(); }
        session.TouchData();
    }

    /// <summary>One connection. It stays on the link it was opened on, both ways, so nothing arrives out of order.</summary>
    private sealed class Conn(NetRelay relay, Link link, uint id)
    {
        public Link Link => link;
        public uint Id => id;

        private readonly CancellationTokenSource _stop = new();
        /// <summary>How many bytes the phone can take now, and a sign that there is room again.</summary>
        private int _credit;
        private readonly SemaphoreSlim _more = new(0);
        /// <summary>What came from the phone and wasn't sent on yet; null = the phone has no more to send.</summary>
        private readonly Channel<ReadOnlyMemory<byte>?> _in = Channel.CreateUnbounded<ReadOnlyMemory<byte>?>(new() { SingleReader = true });
        /// <summary>How much more the phone may send before it is told that there is room.</summary>
        private int _room = Window(link);

        /// <summary>Ended from outside: the phone knows already, or can't be told.</summary>
        private volatile bool _gone;

        public void Stop()
        {
            _gone = true;
            End();
        }

        // Not disposed: other threads may still be about to use it. It holds nothing but memory.
        private void End() { try { _stop.Cancel(); } catch (AggregateException) { } }

        public void AddCredit(int n)
        {
            if (n <= 0 || n > int.MaxValue / 2 - Volatile.Read(ref _credit)) return;
            Interlocked.Add(ref _credit, n);
            _more.Release();
        }

        public void FromPhone(ReadOnlyMemory<byte>? data)
        {
            if (data is { } d && Interlocked.Add(ref _room, -d.Length) < 0)
            {
                // More than it was allowed: without this limit a phone could fill the computer's memory.
                SendReset(link, id, Closed);
                Stop();
                return;
            }
            _in.Writer.TryWrite(data);
        }

        public async Task Run(string host, int port)
        {
            Socket? socket = null;
            byte why = Closed;
            try
            {
                // The link may have closed just before this connection was listed (LinkClosed didn't see it).
                if (!link.Alive) return;
                socket = await NetAddress.ConnectAsync(host, port, relay.MayReach, _stop.Token);
                link.Send(WithNumber(id, Opened, Window(link)));
                await Task.WhenAll(OrStop(ToPhone(socket)), OrStop(ToSite(socket)));
                return; // both sides finished properly
            }
            catch (NetRefusedException ex) { why = ex.Why; }
            catch { } // the site broke the connection, or it was stopped
            finally
            {
                relay._conns.TryRemove(id, out _);
                End();
                socket?.Dispose();
            }
            if (!_gone) SendReset(link, id, why);
        }

        /// <summary>When one direction breaks, the other must not go on waiting.</summary>
        private async Task OrStop(Task way)
        {
            try { await way; }
            catch { End(); throw; }
        }

        private async Task ToPhone(Socket socket)
        {
            var buf = new byte[1 + Chunk(link)];
            buf[0] = Data;
            while (true)
            {
                int room;
                while ((room = Volatile.Read(ref _credit)) <= 0) await _more.WaitAsync(_stop.Token);
                int n = await socket.ReceiveAsync(buf.AsMemory(1, Math.Min(room, buf.Length - 1)), SocketFlags.None, _stop.Token);
                if (n == 0) break;
                Interlocked.Add(ref _credit, -n);
                await relay.SendData(link, Rec.Make(Rec.Net, id, buf.AsSpan(0, 1 + n)), _stop.Token);
            }
            // In the same queue as the data, so it can't get there before it.
            await relay.SendData(link, Rec.Make(Rec.Net, id, new[] { Fin }), _stop.Token);
        }

        private async Task ToSite(Socket socket)
        {
            int taken = 0;
            while (await _in.Reader.ReadAsync(_stop.Token) is { } d)
            {
                for (int sent = 0; sent < d.Length;) sent += await socket.SendAsync(d[sent..], SocketFlags.None, _stop.Token);
                taken += d.Length;
                if (taken < Window(link) / 4) continue;
                Interlocked.Add(ref _room, taken);
                link.Send(WithNumber(id, More, taken));
                taken = 0;
            }
            socket.Shutdown(SocketShutdown.Send);
        }
    }

    private Func<IPAddress, bool> MayReach => mayReach;
}

/// <summary>A connection that wasn't opened, and why (one of the reasons in <see cref="NetRelay"/>).</summary>
public sealed class NetRefusedException(byte why) : IOException("net refused " + why)
{
    public byte Why => why;
}

/// <summary>
/// Finds the address of a site and connects to it. Only the internet: this computer itself and the home network are closed
/// to the phone's pages. The address that was checked is the one connected to, so a name that changes its address in the
/// middle doesn't help.
/// </summary>
public static class NetAddress
{
    public static async Task<Socket> ConnectAsync(string host, int port, Func<IPAddress, bool> mayReach, CancellationToken ct)
    {
        using var time = CancellationTokenSource.CreateLinkedTokenSource(ct);
        time.CancelAfter(TimeSpan.FromSeconds(25));
        try
        {
            IPAddress[] all;
            // Through Windows, like any other program: the computer's own name servers and rules apply.
            try { all = await Dns.GetHostAddressesAsync(host, time.Token); }
            catch (Exception ex) when (ex is SocketException or ArgumentException) { throw new NetRefusedException(NetRelay.NoName); }
            if (all.Length == 0) throw new NetRefusedException(NetRelay.NoName);
            var open = all.Where(mayReach).Take(6).ToArray();
            if (open.Length == 0) throw new NetRefusedException(NetRelay.Blocked);
            return await FirstOf(open, port, time.Token);
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new NetRefusedException(NetRelay.TimedOut); }
    }

    /// <summary>Tries the addresses in their order, each a moment after the one before, and keeps the first that answers.</summary>
    private static async Task<Socket> FirstOf(IPAddress[] addresses, int port, CancellationToken ct)
    {
        using var rest = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var trying = new List<Task<Socket?>>();
        int next = 0;
        try
        {
            while (true)
            {
                if (next < addresses.Length) trying.Add(Try(addresses[next++], port, rest.Token));
                if (trying.Count == 0) break;
                // Waits for an answer, but not long before the next address gets its turn too.
                var any = Task.WhenAny(trying);
                if (next < addresses.Length) await Task.WhenAny(any, Task.Delay(300, ct));
                else await any;
                foreach (var t in trying.Where(t => t.IsCompleted).ToList())
                {
                    trying.Remove(t);
                    if (await t is { } won) return won;
                }
            }
            ct.ThrowIfCancellationRequested();
            throw new NetRefusedException(NetRelay.Unreachable);
        }
        finally
        {
            rest.Cancel();
            foreach (var t in trying) _ = t.ContinueWith(x => x.Result?.Dispose(), TaskScheduler.Default);
        }
    }

    /// <summary>Null when this address doesn't answer. Never throws.</summary>
    private static async Task<Socket?> Try(IPAddress ip, int port, CancellationToken ct)
    {
        Socket? s = null;
        try
        {
            s = new Socket(ip.AddressFamily, SocketType.Stream, ProtocolType.Tcp) { NoDelay = true };
            // Browsers keep connections open for a long time: notices a site that went away without a word.
            s.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.KeepAlive, true);
            await s.ConnectAsync(new IPEndPoint(ip, port), ct);
            return s;
        }
        catch
        {
            s?.Dispose();
            return null;
        }
    }

    /// <summary>An address on the internet, and not on a network this computer is connected to directly.</summary>
    public static bool MayReach(IPAddress a) => IsPublic(a) && !IsNearby(a);

    /// <summary>
    /// Not one of the addresses that are set aside for a computer itself, for private networks and for special uses
    /// (the registries of IANA for IPv4 and IPv6). IPv4 addresses that are wrapped in IPv6 are checked as what they are.
    /// </summary>
    public static bool IsPublic(IPAddress a)
    {
        var b = a.GetAddressBytes();
        if (b.Length == 4)
            return !(b[0] is 0 or 10 or 127 or >= 224
                || (b[0] == 100 && (b[1] is >= 64 and <= 127))
                || (b[0] == 169 && b[1] == 254)
                || (b[0] == 172 && (b[1] is >= 16 and <= 31))
                || (b[0] == 192 && b[1] == 0 && (b[2] is 0 or 2))
                || (b[0] == 192 && b[1] == 88 && b[2] == 99)
                || (b[0] == 192 && b[1] == 168)
                || (b[0] == 198 && (b[1] is 18 or 19))
                || (b[0] == 198 && b[1] == 51 && b[2] == 100)
                || (b[0] == 203 && b[1] == 0 && b[2] == 113));
        if (a.IsIPv4MappedToIPv6) return IsPublic(a.MapToIPv4());
        // 64:ff9b::/96, IPv4 through a translator of the network.
        if (b.AsSpan(0, 12).SequenceEqual(new byte[] { 0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0 })) return IsPublic(new IPAddress(b.AsSpan(12)));
        // Only 2000::/3 is given out for the internet. That leaves out ::1, fe80::, fc00:: and ff00:: too.
        if ((b[0] & 0xe0) != 0x20) return false;
        // 2002::/16 holds an IPv4 address. 2001::/23 (Teredo and other special uses) and 2001:db8::/32 (examples) aren't sites.
        if (b[0] == 0x20 && b[1] == 0x02) return IsPublic(new IPAddress(b.AsSpan(2, 4)));
        return !(b[0] == 0x20 && b[1] == 0x01 && (b[2] < 2 || (b[2] == 0x0d && b[3] == 0xb8)));
    }

    private static readonly object Gate = new();
    private static List<(byte[] Address, int Bits)> _near = new();
    private static long _nearAt = long.MinValue;

    /// <summary>
    /// On a network this computer is part of. With IPv6 the devices at home have ordinary internet addresses, so the kind of
    /// address alone doesn't tell.
    /// </summary>
    private static bool IsNearby(IPAddress a)
    {
        List<(byte[] Address, int Bits)> near;
        lock (Gate)
        {
            if (_nearAt == long.MinValue || Environment.TickCount64 - _nearAt > 10_000)
            {
                _near = NetworkInterface.GetAllNetworkInterfaces().Where(n => n.OperationalStatus == OperationalStatus.Up)
                    .SelectMany(n => n.GetIPProperties().UnicastAddresses)
                    .Where(u => u.PrefixLength > 0).Select(u => (u.Address.GetAddressBytes(), u.PrefixLength)).ToList();
                _nearAt = Environment.TickCount64;
            }
            near = _near;
        }
        var b = (a.IsIPv4MappedToIPv6 ? a.MapToIPv4() : a).GetAddressBytes();
        return near.Any(n => SamePrefix(n.Address, b, n.Bits));
    }

    private static bool SamePrefix(byte[] x, byte[] y, int bits)
    {
        if (x.Length != y.Length) return false;
        for (int i = 0; i < x.Length && bits > 0; i++, bits -= 8)
        {
            int mask = bits >= 8 ? 0xff : 0xff << (8 - bits) & 0xff;
            if ((x[i] & mask) != (y[i] & mask)) return false;
        }
        return true;
    }
}
