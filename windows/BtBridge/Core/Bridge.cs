using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.Json.Nodes;
using InTheHand.Net;
using InTheHand.Net.Sockets;
using static BtBridge.Core.Crypto;

namespace BtBridge.Core;

/// <summary>A notification from the phone. <see cref="Key"/> lets the computer answer, open or close it there.</summary>
public sealed record PhoneNote(Session S, string Key, string App, string Title, string Text, bool CanReply, DateTime At)
{
    public string Head => string.IsNullOrWhiteSpace(Title) ? App : $"{App} · {Title}";
    public string When => At.ToString("HH:mm");
}

/// <summary>
/// What a message next to the clock is about. The user chooses which kinds are shown; Always is for what went wrong and for what
/// must be known now. The names are kept in the settings file.
/// </summary>
public enum NoticeKind { Always, Connection, Control, Files, Updates, Tips }

/// <summary>The app's core: Bluetooth listener, outgoing connections, sessions.</summary>
public sealed class Bridge : IRequestHandler
{
    public static readonly Guid ServiceUuid = new("7f3c2a10-5b8e-4d21-9c47-2e6b1a9d0f53");

    public AppSettings Settings { get; }
    public Identity Me { get; }
    /// <summary>The list of sites that everyone shares.</summary>
    public SharedSites Shared { get; }
    public News News { get; }
    public FileService Files { get; }
    public WifiLinks Wifi { get; }
    public string ListenStatus { get; private set; } = "מתחיל…";

    /// <summary>Set by the UI. Called on a worker thread.</summary>
    public AskPassword? AskPassword { get; set; }

    public event Action? SessionsChanged;
    public event Action<NoticeKind, string>? Notice;
    /// <summary>A file arrived in the downloads folder through "send to device".</summary>
    public event Action<Session, string>? Received;
    /// <summary>Such a file starts to arrive (or goes on), to this path and of this size: gives its line in the list of transfers. Set by the UI; called on a worker thread.</summary>
    public Func<Session, string, long, Transfer?>? Receiving { get; set; }

    public DirectNetwork Direct { get; } = new();
    /// <summary>Screen capture and input for screen sharing. Tests replace them.</summary>
    public Func<IScreenGrabber> Grabber { get; set; } = () => new GdiGrabber();
    public IInputSink Input { get; set; } = new WinInput();
    public ITileCodec Codec { get; } = new GdiTileCodec();
    /// <summary>Opens a file, a folder or a link on this computer. Tests replace it.</summary>
    public Action<string> Opener { get; set; } = OpenHere.Start;
    /// <summary>The profiles of the everyday browsers, and opening a link in one of them. Tests replace both.</summary>
    public Func<IReadOnlyList<EverydayProfiles.Profile>> Profiles { get; set; } = EverydayProfiles.List;
    public Action<EverydayProfiles.Profile, string> ProfileOpener { get; set; } = EverydayProfiles.Start;
    /// <summary>Which addresses the phone's pages may reach through this computer. Tests replace it, to use a site on this computer.</summary>
    public Func<IPAddress, bool> MayReach { get; set; } = NetAddress.MayReach;
    /// <summary>Requests to sites, for apps on the phone (PROTOCOL.md section 12).</summary>
    public AppWeb Web { get; }

    private readonly Lockout _lockout = new();
    private readonly List<Session> _sessions = new();
    /// <summary>Devices being connected to now: by Bluetooth address, or by fingerprint over Wi-Fi.</summary>
    private readonly HashSet<string> _connecting = new();
    private volatile BluetoothListener? _btListener;
    private volatile bool _acceptNew;

    /// <summary>
    /// The "connect over Wi-Fi" window is open: a device we don't know may connect over the network too (it still needs
    /// this computer's password). Otherwise only known devices can. Takes the place of the Bluetooth pairing.
    /// </summary>
    public bool AcceptNewOverWifi { get => _acceptNew; set => _acceptNew = value; }

    public Bridge()
    {
        Settings = AppSettings.Load();
        Me = Identity.LoadOrCreate();
        Shared = new SharedSites(Settings);
        // The phones ask again, and get the new one.
        Shared.Changed += () =>
        {
            foreach (var s in Sessions)
                try { s.SendEvent(new JsonObject { ["ev"] = "sites" }); } catch { }
        };
        News = new News(Settings);
        News.Found += _ => { foreach (var s in Sessions) TellNews(s); };
        BrowserHost.DownloadNews += TellDownload;
        Files = new FileService(() => Settings.DeviceName, () => Settings.DownloadDir, (s, p) => Received?.Invoke(s, p),
            (s, p, size) => Receiving?.Invoke(s, p, size));
        Wifi = new WifiLinks(this);
        Web = new AppWeb(Settings, a => MayReach(a));
        UsbPhone.Hint = msg => Notice?.Invoke(NoticeKind.Tips, msg);
        UsbPhone.BeforeFallback = EnsureFastLinkAsync;
    }

    public bool IsConnecting(string address)
    {
        lock (_connecting) return _connecting.Contains(address);
    }

    /// <summary>A short message next to the clock, that is always shown.</summary>
    internal void Tell(string msg) => Notice?.Invoke(NoticeKind.Always, msg);

    public string DisplayName(Session s) => Settings.NameFor(s.PeerFp, s.PeerName);

    public IReadOnlyList<Session> Sessions
    {
        get { lock (_sessions) return _sessions.Where(s => !s.Closed).ToList(); }
    }

    public Session? SessionFor(string address) =>
        Sessions.FirstOrDefault(s => s.PeerAddress == address);

    public void Start()
    {
        Wifi.Start();
        new Thread(ListenLoop) { IsBackground = true, Name = "bt-listen" }.Start();
        new Thread(ReconnectLoop) { IsBackground = true, Name = "bt-reconnect" }.Start();
        _cleanup = new Timer(_ => { try { TempFiles.Cleanup(Settings.ViewCleanupHours); } catch { } }, null, 10_000, 15 * 60_000);
    }

    private Timer? _cleanup;

    // ---------------------------------------------------------------- settings

    /// <summary>Whether this program starts with Windows. Set by the UI; null in tests, which must not touch it.</summary>
    public (Func<bool> Get, Action<bool> Set)? StartsWithWindows { get; set; }

    /// <summary>The settings that do something only when they change, as they were before it.</summary>
    public sealed record SettingsWere(bool SendToMenu, string SiteListMode);
    public SettingsWere SettingsNow() => new(Settings.SendToMenu, Settings.SiteListMode);

    /// <summary>For what belongs to the windows: the colors, and the "Send to" menu. May be raised on a worker thread.</summary>
    public event Action<SettingsWere>? SettingsApplied;

    /// <summary>After the settings were changed and saved, in the settings window or from a phone: makes them work now.</summary>
    public void ApplySettings(SettingsWere were)
    {
        SettingsApplied?.Invoke(were);
        ApplyWifiOnly();
        if (were.SiteListMode != Settings.SiteListMode) Shared.Refresh();
        if (Settings.AllowControl) return;
        ScreenSource.StopAll();
        foreach (var s in Sessions)
        {
            s.Net?.StopAll(tell: true);
            s.Apps.StopAll("השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
        }
    }

    private readonly object _setting = new();

    /// <summary>"settings-set" (PROTOCOL.md section 4): the other device changes one setting here.</summary>
    private JsonObject ChangeSetting(Session s, JsonObject req)
    {
        lock (_setting)
        {
            var were = SettingsNow();
            // Turning off this very kind of message doesn't hide that it was turned off.
            var kind = Settings.Shows(NoticeKind.Control) ? NoticeKind.Always : NoticeKind.Control;
            var (what, changed) = DeviceSettings.Change(OwnSettings.Of(this), req["id"]?.GetValue<string>() ?? "", req["value"]);
            if (!changed) return new JsonObject { ["ok"] = true };
            Settings.Save();
            ApplySettings(were);
            Log.Write($"settings: {what.Id} was changed from {s.PeerName}");
            Notice?.Invoke(kind, $"{DisplayName(s)} שינה כאן הגדרה: {what.Title}");
            return new JsonObject { ["ok"] = true };
        }
    }

    /// <summary>Devices (by fingerprint) that the user disconnected, here or there: not connected by themselves until the next connection.</summary>
    private readonly ConcurrentDictionary<string, bool> _held = new();
    /// <summary>Phones that are installing an update now, and until when (Environment.TickCount64): tried every few seconds.</summary>
    private readonly ConcurrentDictionary<string, long> _soon = new();
    private readonly AutoResetEvent _tryNow = new(false);

    public bool IsHeld(string fp) => _held.ContainsKey(fp);

    /// <summary>The user pressed "disconnect": closes, and stays closed until someone connects again.</summary>
    public void Disconnect(Session s)
    {
        _held[s.PeerFp] = true;
        _ = Task.Run(() => s.Leave("user"));
    }

    /// <summary>
    /// Keeps known devices connected: tries each one that is paired and not connected, backing off
    /// from 30 seconds to 5 minutes so an absent phone doesn't keep the Bluetooth radio busy.
    /// </summary>
    private void ReconnectLoop()
    {
        var next = new Dictionary<string, (DateTime At, int Delay)>();
        Thread.Sleep(5000);
        while (true)
        {
            try
            {
                foreach (var (fp, until) in _soon)
                    if (Environment.TickCount64 >= until) _soon.TryRemove(fp, out _);
                if (Settings.AutoReconnect)
                {
                    var paired = new List<InTheHand.Net.Sockets.BluetoothDeviceInfo>();
                    if (!Settings.WifiOnly)
                        // No Bluetooth on this computer (or it is off): devices known over Wi-Fi can still be reached.
                        try { using var bc = new BluetoothClient(); paired = bc.PairedDevices.ToList(); }
                        catch (Exception ex) { Log.Write("reconnect: " + ex.Message); }
                    foreach (var t in Settings.Trusted.ToList())
                    {
                        bool connected = Sessions.Any(s => s.PeerFp == t.Fp || (t.Address.Length > 0 && s.PeerAddress == t.Address));
                        if (connected || IsConnecting(t.Address) || IsConnecting(t.Fp)) { next.Remove(t.Fp); continue; }
                        if (_held.ContainsKey(t.Fp)) continue;
                        bool soon = _soon.ContainsKey(t.Fp);
                        var dev = t.Address.Length == 0 ? null : paired.FirstOrDefault(d => KeyOf(d.DeviceAddress) == t.Address);
                        if (dev == null && t.Wifi.Length == 0) continue;
                        if (!soon && next.TryGetValue(t.Fp, out var n) && DateTime.UtcNow < n.At) continue;
                        try
                        {
                            ConnectKnownAsync(dev?.DeviceAddress, t.Fp, interactive: false).GetAwaiter().GetResult();
                            next.Remove(t.Fp);
                        }
                        catch
                        {
                            if (soon) continue;
                            int delay = Math.Min(300, next.TryGetValue(t.Fp, out var p) ? p.Delay * 2 : 30);
                            next[t.Fp] = (DateTime.UtcNow.AddSeconds(delay), delay);
                        }
                    }
                }
            }
            catch (Exception ex) { Log.Write("reconnect: " + ex.Message); }
            _tryNow.WaitOne(_soon.IsEmpty ? 10_000 : 5_000);
        }
    }

    public static string KeyOf(BluetoothAddress a) =>
        new string(a.ToString().Where(Uri.IsHexDigit).ToArray()).ToUpperInvariant();

    // ---------------------------------------------------------------- incoming

    private void ListenLoop()
    {
        while (true)
        {
            if (Settings.WifiOnly)
            {
                SetStatus("מוכן לחיבורים בוויפי");
                Thread.Sleep(1000);
                continue;
            }
            BluetoothListener? listener = null;
            try
            {
                listener = new BluetoothListener(ServiceUuid) { ServiceName = "גשר בלוטוס" };
                listener.Start();
                _btListener = listener;
                if (Settings.WifiOnly) { listener.Stop(); continue; }
                SetStatus("מוכן לחיבורים בבלוטוס");
                while (true)
                {
                    var c = listener.AcceptBluetoothClient();
                    _ = Task.Run(() => Incoming(c));
                }
            }
            catch (Exception ex)
            {
                try { listener?.Stop(); } catch { }
                if (Settings.WifiOnly) continue; // stopped on purpose
                Log.Write("listen: " + ex.Message);
                SetStatus("הבלוטוס לא זמין. מנסה שוב…");
                Thread.Sleep(5000);
            }
        }
    }

    /// <summary>After "Wi-Fi only" was turned on: stops listening on Bluetooth. Open connections stay as they are.</summary>
    public void ApplyWifiOnly()
    {
        if (!Settings.WifiOnly) return; // the listening loop starts again by itself
        try { _btListener?.Stop(); } catch (Exception ex) { Log.Write("stop listening: " + ex.Message); }
    }

    private void SetStatus(string s)
    {
        if (ListenStatus == s) return;
        ListenStatus = s;
        SessionsChanged?.Invoke();
    }

    private void Incoming(BluetoothClient c)
    {
        var addr = AddressOf(c);
        bool done = false;
        using var guard = new Timer(_ => { if (!done) try { c.Close(); } catch { } }, null, 180_000, Timeout.Infinite);
        try
        {
            Serve(c.GetStream(), c, addr, tell: true);
            done = true;
        }
        catch (Exception ex)
        {
            done = true;
            Log.Write($"incoming from {addr} failed: {ex.Message}");
            try { c.Close(); } catch { }
        }
    }

    /// <summary>
    /// A connection opened over Wi-Fi without Bluetooth (PROTOCOL.md section 9). Its first message was already read.
    /// Throws when it fails; the caller closes the socket.
    /// </summary>
    internal void IncomingWifi(TcpClient c, byte[] first)
    {
        bool done = false;
        using var guard = new Timer(_ => { if (!Volatile.Read(ref done)) try { c.Close(); } catch { } }, null, 180_000, Timeout.Infinite);
        var ip = (c.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString();
        var stream = c.GetStream();
        stream.ReadTimeout = Timeout.Infinite;
        var hr = Handshake.Server(stream, Me, Settings, "", _lockout, first, AcceptNewOverWifi);
        Volatile.Write(ref done, true);
        AddSession(hr, KnownAddress(hr.PeerFp), false, new Link(true, stream, c, hr.Codec), ip, tell: true);
    }

    /// <summary>The Bluetooth address of a known device, or "": over Wi-Fi the connection itself doesn't tell it.</summary>
    private string KnownAddress(string fp) => Settings.FindByFp(fp)?.Address ?? "";

    private static string AddressOf(BluetoothClient client)
    {
        try
        {
            // 32feet exposes the underlying socket as "Client" on Windows.
            var socket = client.GetType().GetProperty("Client")?.GetValue(client) as Socket;
            if (socket?.RemoteEndPoint is BluetoothEndPoint ep) return KeyOf(ep.Address);
        }
        catch { }
        try
        {
            var name = client.RemoteMachineName;
            using var bc = new BluetoothClient();
            // By name only when exactly one paired device has it: two phones with the same name would be mixed up.
            var same = bc.PairedDevices.Where(x => x.DeviceName == name).Take(2).ToList();
            if (same.Count == 1) return KeyOf(same[0].DeviceAddress);
        }
        catch { }
        return "";
    }

    // ---------------------------------------------------------------- outgoing

    /// <summary>Connects over Bluetooth. Not interactive: never asks for a password (automatic reconnects).</summary>
    public Task<Session> ConnectAsync(BluetoothAddress address, bool interactive = true)
    {
        var addr = KeyOf(address);
        if (SessionFor(addr) is { } existing) return Task.FromResult(existing);
        lock (_connecting)
            if (!_connecting.Add(addr)) return Task.FromException<Session>(new InvalidOperationException("כבר מתחבר"));
        SessionsChanged?.Invoke();
        return Task.Run(() =>
        {
            var c = new BluetoothClient();
            // A device that accepts the connection but never answers would leave this "connecting" forever
            // (and hold up the automatic reconnects): give up after a while, like incoming connections do.
            bool done = false;
            using var guard = new Timer(_ => { if (!Volatile.Read(ref done)) try { c.Close(); } catch { } },
                null, interactive ? 300_000 : 60_000, Timeout.Infinite);
            try
            {
                c.Connect(address, ServiceUuid);
                var stream = c.GetStream();
                var hr = Handshake.Client(stream, Me, Settings, addr,
                    interactive ? AskPassword ?? throw new InvalidOperationException("no password UI") : (_, _) => null);
                Volatile.Write(ref done, true);
                return AddSession(hr, addr, true, new Link(false, stream, c, hr.Codec));
            }
            catch
            {
                Volatile.Write(ref done, true);
                try { c.Close(); } catch { }
                throw;
            }
            finally
            {
                lock (_connecting) _connecting.Remove(addr);
                SessionsChanged?.Invoke();
            }
        });
    }

    /// <summary>
    /// Connects to a device from the list: over Bluetooth, and when that isn't possible, over Wi-Fi to the place where it was
    /// last reached. <paramref name="fp"/> is empty for a paired device that never connected.
    /// </summary>
    public async Task<Session> ConnectKnownAsync(BluetoothAddress? address, string fp, bool interactive = true)
    {
        if (interactive) _held.TryRemove(fp, out _);
        var at = Settings.FindByFp(fp)?.Wifi ?? "";
        if (address != null && !Settings.WifiOnly)
        {
            try { return await ConnectAsync(address, interactive); }
            // The other side answered and refused, or we are connecting already: Wi-Fi wouldn't change that.
            catch (Exception ex) when (at.Length > 0 && ex is not (AuthException or OperationCanceledException or InvalidOperationException))
            {
                Log.Write("bluetooth connect: " + ex.Message + ", trying Wi-Fi");
                try { return await ConnectWifiAsync(fp, at); }
                catch (Exception wifi) { Log.Write("wifi connect: " + wifi.Message); }
                throw;
            }
        }
        if (at.Length == 0)
            throw new IOException("המכשיר הזה עוד לא התחבר בוויפי. לחץ במחשב \"חיבור בוויפי\" והתחבר פעם אחת מהטלפון.");
        return await ConnectWifiAsync(fp, at);
    }

    /// <summary>Never asks anything: only for a device that knows us, at the place where it was last reached.</summary>
    private Task<Session> ConnectWifiAsync(string fp, string at)
    {
        lock (_connecting)
            if (!_connecting.Add(fp)) return Task.FromException<Session>(new InvalidOperationException("כבר מתחבר"));
        SessionsChanged?.Invoke();
        return Task.Run(async () =>
        {
            TcpClient? c = null;
            try
            {
                int colon = at.LastIndexOf(':');
                var ip = at[..colon];
                c = await WifiLinks.ConnectOne(ip, int.Parse(at[(colon + 1)..]), CancellationToken.None)
                    ?? throw new IOException("המכשיר לא נמצא ברשת. ודא ששני המכשירים באותה רשת וויפי ושגשר בלוטוס פתוח בו, או התחבר מהטלפון.");
                c.NoDelay = true;
                var stream = c.GetStream();
                stream.ReadTimeout = 20_000;
                var hr = Handshake.Client(stream, Me, Settings, "", (_, _) => null,
                    (_, peer) => peer == fp ? true : throw new AuthException("other", "בכתובת הזו נמצא עכשיו מכשיר אחר"));
                stream.ReadTimeout = Timeout.Infinite;
                return AddSession(hr, KnownAddress(fp), true, new Link(true, stream, c, hr.Codec), ip);
            }
            catch
            {
                c?.Dispose();
                throw;
            }
            finally
            {
                lock (_connecting) _connecting.Remove(fp);
                SessionsChanged?.Invoke();
            }
        });
    }

    // ---------------------------------------------------------------- fast link

    /// <summary>
    /// Before a big transfer or screen sharing: when there is no Wi-Fi link to a phone, asks it to open
    /// a direct network (PROTOCOL.md section 8) and waits a little for the link. Never throws.
    /// </summary>
    public async Task EnsureFastLinkAsync(Session s)
    {
        if (s.HasWifi) return;
        // On a shared network the Wi-Fi link may just have dropped: try it again first, it is faster than a hotspot.
        Wifi.Refresh(s);
        for (int i = 0; i < 12 && !s.HasWifi && !s.Closed; i++) await Task.Delay(250);
        if (s.HasWifi || Settings.DirectMode == "off" || s.PeerOs != "android" || BrowsingOverWifi) return;
        if (!DirectNetwork.HasWifiAdapter()) return;
        try
        {
            await s.RequestAsync(new JsonObject { ["op"] = "direct" }, timeoutSec: 45);
            for (int i = 0; i < 50 && !s.HasWifi && !s.Closed; i++) await Task.Delay(500);
        }
        catch (Exception ex)
        {
            Log.Write("direct request: " + ex.Message);
            Notice?.Invoke(NoticeKind.Always, "רשת ישירה לא נפתחה: " + Heb.Of(ex) + "\nממשיך בבלוטוס.");
        }
    }

    /// <summary>
    /// A phone is browsing through this computer, and the internet comes over the Wi-Fi: joining the phone's own network
    /// would leave the computer, and the browsing, without it (PROTOCOL.md section 8).
    /// </summary>
    private bool BrowsingOverWifi => (BrowserHost.AnyUsed || EverydayBrowser.AnyUsed || Sessions.Any(x => x.Net?.Busy == true)) && WifiLinks.InternetOnWifi();

    private async Task JoinDirect(Session s, string ssid, string pass)
    {
        if (Settings.DirectMode == "off") return;
        if (BrowsingOverWifi)
        {
            Log.Write("direct: not joining, a phone is browsing over this computer's Wi-Fi");
            return;
        }
        if (!await Direct.JoinAsync(ssid, pass)) return;
        s.OnClosed += _ => { if (!Sessions.Any(x => x.PeerOs == "android")) Direct.Leave(); };
        Wifi.Kick(s);
    }

    /// <summary>Runs the server handshake on a connected stream (Bluetooth, or TCP in tests).</summary>
    /// <param name="tell">Says next to the clock that the device connected.</param>
    public Session Serve(Stream stream, IDisposable owner, string addr, bool tell = false)
    {
        var hr = Handshake.Server(stream, Me, Settings, addr, _lockout);
        return AddSession(hr, addr, false, new Link(false, stream, owner, hr.Codec), tell: tell);
    }

    /// <summary>Runs the client handshake on a connected stream (Bluetooth, or TCP in tests).</summary>
    public Session Open(Stream stream, IDisposable owner, string addr)
    {
        var hr = Handshake.Client(stream, Me, Settings, addr,
            AskPassword ?? throw new InvalidOperationException("no password UI"));
        return AddSession(hr, addr, true, new Link(false, stream, owner, hr.Codec));
    }

    /// <summary>
    /// Both sides connected to each other at the same moment (two connections a few seconds apart, in opposite directions).
    /// Each side must keep the same one, or each closes the one the other kept: the one opened by the device with the
    /// lower fingerprint stays (the Android side has the same rule). An older connection is always replaced, since it
    /// may be one that died without anyone noticing yet.
    /// </summary>
    internal static bool KeepOlder(bool olderInitiator, long olderAgeMs, bool newInitiator, string myFp, string peerFp)
    {
        if (olderAgeMs > 10_000 || olderInitiator == newInitiator) return false;
        string olderOpener = olderInitiator ? myFp : peerFp;
        string newOpener = newInitiator ? myFp : peerFp;
        return string.CompareOrdinal(olderOpener, newOpener) < 0;
    }

    /// <param name="tell">Says next to the clock that the device connected; not when the connection turned out to be a second one.</param>
    private Session AddSession(HandshakeResult hr, string addr, bool initiator, Link link, string? wifiAddress = null, bool tell = false)
    {
        lock (_sessions)
        {
            var twin = _sessions.FirstOrDefault(x => x.PeerFp == hr.PeerFp && !x.Closed
                && KeepOlder(x.Initiator, Environment.TickCount64 - x.CreatedAt, initiator, Me.Fp, hr.PeerFp));
            if (twin != null)
            {
                Log.Write($"session {hr.PeerName}: both sides connected at once, keeping the earlier connection");
                try { link.Close("כפול"); } catch { }
                return twin;
            }
        }
        var s = new Session(hr, addr, initiator, this) { WifiAddress = wifiAddress };
        s.Net = new NetRelay(s, () => Settings.AllowControl, a => MayReach(a));
        List<Session> older;
        lock (_sessions)
        {
            older = _sessions.Where(x => x.PeerFp == hr.PeerFp).ToList();
            _sessions.RemoveAll(x => x.PeerFp == hr.PeerFp);
            _sessions.Add(s);
        }
        foreach (var o in older) o.Close();
        _held.TryRemove(s.PeerFp, out _);
        _soon.TryRemove(s.PeerFp, out _);
        s.OnClosed += _ =>
        {
            lock (_sessions) _sessions.Remove(s);
            if (s.UpdateSent)
            {
                _soon[s.PeerFp] = Environment.TickCount64 + 180_000;
                _tryNow.Set();
            }
            SessionsChanged?.Invoke();
        };
        s.Changed += _ => SessionsChanged?.Invoke();
        // A dropped Wi-Fi link comes back by itself within seconds, not only on the 30-second announcement.
        s.WifiLost += _ => Task.Run(async () =>
        {
            foreach (var wait in new[] { 2000, 8000 })
            {
                await Task.Delay(wait);
                if (s.Closed || s.HasWifi) return;
                Wifi.Refresh(s);
            }
        });
        s.Attach(link);
        Wifi.Announce(s);
        SessionsChanged?.Invoke();
        if (tell) Notice?.Invoke(NoticeKind.Connection, link.IsWifi ? $"{s.PeerName} התחבר בוויפי" : $"{s.PeerName} התחבר");
        _ = Task.Run(() => TellNews(s));
        return s;
    }

    /// <summary>How a file that this phone downloads in the separate browser goes on, whether or not it looks at the browser now.</summary>
    private void TellDownload(BrowserHost.Download d)
    {
        if (!Settings.AllowControl) return;
        foreach (var s in Sessions.Where(s => s.PeerFp == d.Owner && s.Has("dl")))
        {
            var o = BrowserPages.ToJson(d);
            o["ev"] = "download";
            try { s.SendEvent(o); } catch { } // it asks for the list when it is back
        }
    }

    /// <summary>Which news were seen here, and that a newer version is out (PROTOCOL.md section 5, "news").</summary>
    private void TellNews(Session s)
    {
        if (!s.Has("news")) return;
        try
        {
            if (Settings.NewsSeen.Length > 0) s.SendEvent(new JsonObject { ["ev"] = "news-seen", ["version"] = Settings.NewsSeen });
            if (News.Due is { } r)
                s.SendEvent(new JsonObject { ["ev"] = "news", ["version"] = r.Version, ["key"] = News.Key(r), ["notes"] = new JsonArray(r.Notes.Select(n => (JsonNode?)n).ToArray()) });
        }
        catch (Exception ex) { Log.Write("news: " + ex.Message); }
    }

    /// <summary>"What's new" is shown here now: the phones don't show it too.</summary>
    public void SawNews()
    {
        News.Seen(AppInfo.Version);
        foreach (var s in Sessions) _ = Task.Run(() => TellNews(s));
    }

    // ---------------------------------------------------------------- IRequestHandler

    public async Task<JsonObject?> HandleAsync(Session s, uint id, JsonObject req)
    {
        switch (req["op"]?.GetValue<string>())
        {
            case "screen-open":
            {
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                ScreenSource src;
                string mode = "screen";
                bool cancelled = false, admin = false;
                Action? joined = null;
                int waited = 0;
                if (req["browser"]?.GetValue<bool>() == true)
                {
                    // A separate browser that only the other device sees (PROTOCOL.md section 7).
                    // "ui": the phone shows a browser's own screen around the page, and the page follows its size.
                    bool ui = req["ui"]?.GetValue<bool>() == true;
                    int vw = Math.Clamp(req["vw"]?.GetValue<int>() ?? 412, RemoteBrowser.MinW, RemoteBrowser.MaxW),
                        vh = Math.Clamp(req["vh"]?.GetValue<int>() ?? 860, ui ? RemoteBrowser.MinH : 400, RemoteBrowser.MaxH);
                    // Opening takes seconds. A viewer that gave up meanwhile must not leave the browser open behind it.
                    s.ExpectCancel(id, () => Volatile.Write(ref cancelled, true));
                    bool live = req["live"]?.GetValue<bool>() == true;
                    // "keep": the tabs stay when the viewer leaves, and the next stream goes on with them.
                    bool keep = ui && req["keep"]?.GetValue<bool>() == true && req["pc"] == null
                        && req["touch"]?.GetValue<bool>() == true && req["tabs"]?.GetValue<bool>() == true;
                    var mark = KeptBrowsers.Mark(s.PeerFp);
                    var kept = keep ? KeptBrowsers.Take(s.PeerFp, Settings.Browser) : null;
                    RemoteBrowser b;
                    try
                    {
                        // "pc": the user's everyday browser, through the extension in it, and not the separate one.
                        if (kept != null)
                        {
                            b = kept;
                            b.Rejoin(vw, vh, live);
                            waited = b.Count;
                        }
                        else if (req["pc"]?.GetValue<string>() is { } pc)
                            b = await EverydayBrowser.ViewAsync(pc, req["tab"]?.GetValue<int>(), req["copy"]?.GetValue<bool>() == true, Settings.BrowserHome, vw, vh,
                                touch: req["touch"]?.GetValue<bool>() == true, ui: ui, sites: new SiteChoices(Settings.IsMobileSite, Settings.SetMobileSite),
                                live: live, ask: req["ask"]?.GetValue<bool>() == true);
                        else b = await RemoteBrowser.StartAsync(Settings.Browser, Settings.DownloadDir, Settings.BrowserHome, vw, vh,
                            touch: req["touch"]?.GetValue<bool>() == true, withTabs: req["tabs"]?.GetValue<bool>() == true,
                            ui: ui, sites: new SiteChoices(Settings.IsMobileSite, Settings.SetMobileSite), live: live,
                            ask: req["ask"]?.GetValue<bool>() == true, keep: keep);
                    }
                    catch { s.ForgetCancel(id); throw; }
                    // Tabs that already waited wait again, whatever happens from here. A new browser, that nobody has seen yet, doesn't.
                    if (kept != null) KeptBrowsers.Join(b, this, s.PeerFp, mark);
                    else if (keep) joined = () => KeptBrowsers.Join(b, this, s.PeerFp, mark);
                    src = new ScreenSource(s, id, b, b, Codec, req) { Program = req["pc"] != null ? "הדפדפן הרגיל" : "דפדפן נפרד", Owned = b };
                    b.Phone = s.PeerFp;
                    b.PageChanged += (url, title) => src.Info(new JsonObject { ["url"] = url, ["title"] = title });
                    b.TabsChanged += tabs => src.Info(new JsonObject { ["tabs"] = tabs });
                    b.PageNews += src.Info;
                    mode = "browser";
                }
                else if (req["window"] is JsonNode wn)
                {
                    // One program's window, without the real mouse (PROTOCOL.md section 7).
                    var h = new IntPtr(wn.GetValue<long>());
                    AppWindows.Prepare(h);
                    var grab = new WindowGrabber(h);
                    ScreenSource? holder = null;
                    var input = new WindowInput(grab, m => holder?.Info(new JsonObject { ["mode"] = m }));
                    src = holder = new ScreenSource(s, id, grab, input, Codec, req) { Program = Native.Title(h), Owned = new Closer(input.Close) };
                    mode = AppWindows.GuessMode(h);
                    admin = Native.IsHigher(h);
                }
                else src = new ScreenSource(s, id, Grabber(), Input, Codec, req) { Watch = AppWindows.WatchFront() };
                var mons = new JsonArray();
                foreach (var m in src.Monitors())
                    mons.Add(new JsonObject { ["i"] = m.Index, ["name"] = m.Name, ["w"] = m.W, ["h"] = m.H, ["primary"] = m.Primary });
                var opened = new JsonObject { ["ok"] = true, ["kind"] = "windows", ["monitors"] = mons, ["mode"] = mode };
                if (admin) opened["admin"] = true;
                if (src.Owned is RemoteBrowser { OffersLive: true }) opened["live"] = true;
                if (waited > 0) opened["kept"] = waited;
                src.Listen();
                try { s.Reply(id, opened); }
                catch { src.Stop(); throw; }
                src.Start();
                if (src.Owned is RemoteBrowser rb)
                {
                    rb.Ended += src.Stop;
                    if (Volatile.Read(ref cancelled) || s.Closed || !rb.Alive)
                    {
                        src.Stop();
                        return null;
                    }
                    joined?.Invoke();
                    rb.PushTabs(force: true); // the viewer is listening only now
                    rb.PushAddress();
                    rb.PushPage(force: true);
                    rb.PushLive(force: true);
                }
                Notice?.Invoke(NoticeKind.Control, src.IsFullScreen ? $"{DisplayName(s)} צופה במסך ושולט בו" : $"{DisplayName(s)} שולט ב: {src.Program}");
                return null;
            }
            case "tabs-kept":
                return new JsonObject { ["ok"] = true, ["n"] = KeptBrowsers.Count(s.PeerFp) };
            case "tabs-close":
                KeptBrowsers.Close(s.PeerFp);
                return new JsonObject { ["ok"] = true };
            case "windows":
                return new JsonObject { ["ok"] = true, ["items"] = AppWindows.List(), ["browser"] = BrowserHost.FindBrowser(Settings.Browser) != null };
            case "outline":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return await Outline.ReadAsync(new IntPtr(req["h"]?.GetValue<long>() ?? 0), req["have"]?.GetValue<string>(), req["first"]?.GetValue<bool>() == true,
                    req["rich"]?.GetValue<bool>() == true);
            case "outline-do":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                await Outline.DoAsync(new IntPtr(req["h"]?.GetValue<long>() ?? 0), req["tag"]?.GetValue<string>() ?? "", req["i"]?.GetValue<int>() ?? -1,
                    req["a"]?.GetValue<string>() ?? "", req["s"]?.GetValue<string>(), req["l"]?.GetValue<int>() ?? -1);
                return new JsonObject { ["ok"] = true };
            case "word" or "word-do" or "word-find":
            {
                var op = req["op"]!.GetValue<string>();
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                if (op == "word-find") return await WordDoc.FindAsync(req["path"]?.GetValue<string>() ?? "");
                var h = new IntPtr(req["h"]?.GetValue<long>() ?? 0);
                if (op == "word-do") return await WordDoc.DoAsync(h, req);
                return await WordDoc.ReadAsync(h, req["at"]?.GetValue<int>() ?? 0, req["n"]?.GetValue<int>() ?? 40, req["have"]?.GetValue<string>(), req["first"]?.GetValue<bool>() == true);
            }
            case "chat" or "chat-list" or "chat-do":
            {
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                var h = new IntPtr(req["h"]?.GetValue<long>() ?? 0);
                return req["op"]!.GetValue<string>() switch
                {
                    "chat-list" => await ClaudeChat.ListAsync(h),
                    "chat-do" => await ClaudeChat.DoAsync(h, req),
                    _ => await ClaudeChat.ReadAsync(h, req["have"]?.GetValue<string>(), req["first"]?.GetValue<bool>() == true),
                };
            }
            case "media" or "media-do" or "console" or "console-do":
            {
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                var h = new IntPtr(req["h"]?.GetValue<long>() ?? 0);
                return req["op"]!.GetValue<string>() switch
                {
                    "media" => await MediaPlayers.ReadAsync(),
                    "media-do" => await MediaPlayers.DoAsync(req),
                    "console-do" => await ConsoleText.DoAsync(h, req),
                    _ => await ConsoleText.ReadAsync(h, req["have"]?.GetValue<string>(), req["first"]?.GetValue<bool>() == true),
                };
            }
            case "pc-tabs":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return await EverydayBrowser.TabsAsync();
            case "window-url":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
            {
                // The extension knows the whole address, if it is there. The address field leaves out its beginning.
                var h = new IntPtr(req["h"]?.GetValue<long>() ?? 0);
                return new JsonObject { ["ok"] = true, ["url"] = await EverydayBrowser.AddressIn(Native.Title(h)) ?? AppWindows.AddressOf(h) ?? "" };
            }
            case "pages" or "bookmark":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                // The browser this device is looking at, also when the setting was changed meanwhile.
                return await BrowserPages.HandleAsync(ScreenSource.BrowserOf(s)?.Kind ?? Settings.Browser, Settings.DownloadDir, req);
            case "downloads":
                // What this phone's tabs downloaded since this program started: it asks after it was away.
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return new JsonObject { ["ok"] = true, ["items"] = new JsonArray(BrowserHost.DownloadsOwned(s.PeerFp).Select(d => (JsonNode?)BrowserPages.ToJson(d)).ToArray()) };
            case "download-stop":
                // Only its own, so it needs no other permission.
                return new JsonObject { ["ok"] = true, ["was"] = BrowserHost.StopDownload(s.PeerFp, req["id"]?.GetValue<string>() ?? "") };
            case "net":
                // Asked before the phone opens its own browser screen, to explain a refusal (PROTOCOL.md section 11).
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return new JsonObject { ["ok"] = true };
            case "app-open" or "app-fetch" or "account" or "account-window":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return await Apps.HandleAsync(this, s, id, req);
            case "open":
            {
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                var (target, name) = OpenHere.Check(req);
                if (req["url"] != null && req["profile"]?.GetValue<string>() is { } wanted)
                {
                    var p = Profiles().FirstOrDefault(x => x.Id == wanted) ?? throw new RemoteException("notfound", "הפרופיל הזה כבר לא נמצא במחשב");
                    await OpenHere.StartAsync(url => ProfileOpener(p, url), target);
                    name += $" ({p.Browser}, {p.Name})";
                }
                else await OpenHere.StartAsync(Opener, target);
                Notice?.Invoke(NoticeKind.Control, $"נפתח כאן, לבקשת {DisplayName(s)}: {name}");
                return new JsonObject { ["ok"] = true };
            }
            case "browser-profiles":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return EverydayProfiles.Json(Profiles());
            case "settings-get":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return DeviceSettings.Json(OwnSettings.Of(this));
            case "settings-set":
                if (!Settings.AllowControl)
                    throw new RemoteException("denied", "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב");
                return ChangeSetting(s, req);
            case "sites":
                return SiteWays.Handle(Settings, Shared, s.PeerFp, req);
            case "direct":
                throw new RemoteException("unsupported", "רשת ישירה נפתחת רק בטלפון");
            case "apk":
            {
                // The phone brings it by itself, as any other file, and opens it. Android asks before it installs.
                if (!PhoneUpdate.Available) throw new RemoteException("notfound", "בתוכנה הזו שבמחשב אין אפליקציה לטלפון");
                var f = PhoneUpdate.Ready();
                return new JsonObject { ["ok"] = true, ["path"] = f.FullName, ["size"] = f.Length, ["mtime"] = new DateTimeOffset(f.LastWriteTimeUtc).ToUnixTimeMilliseconds() };
            }
            case "ring":
                throw new RemoteException("unsupported", "צלצול קיים רק בטלפון");
            case "log":
                return new JsonObject { ["ok"] = true, ["text"] = Log.Tail(64 * 1024) };
            default:
                return await Files.HandleAsync(s, id, req);
        }
    }

    private sealed class Closer(Action close) : IDisposable
    {
        public void Dispose() => close();
    }

    /// <summary>Text the other device copied (PROTOCOL.md section 5, "clip"). Raised on a worker thread.</summary>
    public event Action<Session, string>? ClipboardReceived;
    /// <summary>A notification that appeared on the phone.</summary>
    public event Action<PhoneNote>? PhoneNotification;

    /// <summary>The phone's recent notifications, newest first, for the "notifications from the phone" window.</summary>
    public List<PhoneNote> Notes { get; } = new();

    /// <summary>Sends copied text to every connected device that shares the clipboard.</summary>
    public void ShareClipboard(string text)
    {
        if (!Settings.ShareClipboard || text.Length == 0 || text.Length > MaxClip) return;
        foreach (var s in Sessions.Where(x => x.Has("clip")))
            try { s.SendBulkEvent(new JsonObject { ["ev"] = "clip", ["text"] = text }); } catch { }
    }

    public const int MaxClip = 200_000;

    public void OnEvent(Session s, JsonObject ev)
    {
        if (ScreenSource.OnEvent(s, ev)) return;
        switch (ev["ev"]?.GetValue<string>())
        {
            case "direct":
                var ssid = ev["ssid"]?.GetValue<string>();
                var pass = ev["pass"]?.GetValue<string>();
                if (ssid != null && pass != null) _ = JoinDirect(s, ssid, pass);
                break;
            case "direct-end":
                Direct.Leave();
                break;
            case "bye":
                // Closed on purpose there. After "user" it isn't connected again by itself.
                if (ev["why"]?.GetValue<string>() == "user") _held[s.PeerFp] = true;
                s.Close();
                break;
            case "news-seen":
                News.Seen(ev["version"]?.GetValue<string>() ?? "");
                break;
            case "news-answer":
                if (ev["a"]?.GetValue<string>() == "skip") News.Skip(ev["version"]?.GetValue<string>() ?? "");
                else News.Later();
                break;
            case "clip":
                if (Settings.ShareClipboard && ev["text"]?.GetValue<string>() is { Length: > 0 and <= MaxClip } text)
                    ClipboardReceived?.Invoke(s, text);
                break;
            case "notif":
            {
                // "own": sent by an app that works through the bridge, because the user wants its notifications here. "also": the
                // phone sends all of its notifications, this one among them. Only this side knows whether those are shown, so it
                // is here that one of the two copies is left out.
                bool own = ev["own"]?.GetValue<bool>() == true;
                if (own ? ev["also"]?.GetValue<bool>() == true && Settings.ShowPhoneNotifications : !Settings.ShowPhoneNotifications) break;
                var note = new PhoneNote(s, ev["key"]?.GetValue<string>() ?? "", ev["app"]?.GetValue<string>() ?? "",
                    ev["title"]?.GetValue<string>() ?? "", ev["text"]?.GetValue<string>() ?? "", ev["reply"]?.GetValue<bool>() == true, DateTime.Now);
                lock (Notes)
                {
                    // An update of the same notification replaces the older line.
                    if (note.Key.Length > 0) Notes.RemoveAll(n => n.Key == note.Key && n.S.PeerFp == s.PeerFp);
                    Notes.Insert(0, note);
                    if (Notes.Count > 100) Notes.RemoveRange(100, Notes.Count - 100);
                }
                PhoneNotification?.Invoke(note);
                break;
            }
            case "battery":
                s.Battery = ev["level"]?.GetValue<int>() ?? -1;
                s.Charging = ev["charging"]?.GetValue<bool>() == true;
                SessionsChanged?.Invoke();
                break;
            default:
                Wifi.OnEvent(s, ev);
                break;
        }
    }
}

/// <summary>Extra encrypted TCP links over a shared network (PROTOCOL.md section 6).</summary>
public sealed class WifiLinks(Bridge bridge)
{
    private TcpListener? _listener;
    private int _port;
    /// <summary>The port this computer accepts Wi-Fi connections on.</summary>
    public int Port => _port;
    private Timer? _timer;
    private readonly HashSet<Session> _trying = new();

    public void Start()
    {
        try
        {
            _listener = Listen();
            _port = ((IPEndPoint)_listener.LocalEndpoint).Port;
            _ = AcceptLoop(_listener);
        }
        catch (Exception ex) { Log.Write("tcp listen: " + ex.Message); }
        _ = AnswerSearches();
        NetworkChange.NetworkAddressChanged += (_, _) => AnnounceAll();
        _timer = new Timer(_ => AnnounceAll(), null, 30_000, 30_000);
    }

    /// <summary>The known port, so a phone can connect to a typed address; another one when some program already has it.</summary>
    private static TcpListener Listen()
    {
        try
        {
            var l = new TcpListener(IPAddress.Any, WifiConnect.Port);
            l.Start();
            return l;
        }
        catch (SocketException ex) { Log.Write($"port {WifiConnect.Port} is taken, using another one: {ex.Message}"); }
        var other = new TcpListener(IPAddress.Any, 0);
        other.Start();
        return other;
    }

    /// <summary>Answers phones that look for this computer on the network (PROTOCOL.md section 9).</summary>
    private async Task AnswerSearches()
    {
        UdpClient udp;
        try { udp = new UdpClient(WifiConnect.Port, AddressFamily.InterNetwork); }
        catch (Exception ex) { Log.Write("udp listen: " + ex.Message); return; }
        while (true)
        {
            try
            {
                var q = await udp.ReceiveAsync();
                if (!WifiConnect.IsSearch(q.Buffer)) continue;
                // The name only while the user is connecting a new device; a known phone recognizes the fingerprint.
                var a = WifiConnect.Answer(bridge.Me.Fp, _port, bridge.AcceptNewOverWifi ? bridge.Settings.DeviceName : null);
                await udp.SendAsync(a, a.Length, q.RemoteEndPoint);
            }
            catch (ObjectDisposedException) { return; }
            // For example "connection reset", which Windows reports here when a phone went away before the answer.
            catch (Exception ex) { Log.Write("udp: " + ex.Message); await Task.Delay(500); }
        }
    }

    private void AnnounceAll()
    {
        try
        {
            foreach (var s in bridge.Sessions)
                if (!s.HasWifi) Announce(s);
        }
        catch (Exception ex) { Log.Write("announce all: " + ex.Message); }
    }

    public void Announce(Session s)
    {
        // Runs on timer and network-change threads: an exception here (adapters change exactly then) would end the app.
        try
        {
            var ips = new JsonArray();
            foreach (var ip in LocalIps()) ips.Add(ip);
            s.SendEvent(new JsonObject { ["ev"] = "net", ["ips"] = ips, ["port"] = _port, ["wifinet"] = InternetOnWifi() });
        }
        catch (Exception ex) { Log.Write("announce: " + ex.Message); }
    }

    /// <summary>After joining a new network: announce our address and try the other side's right away.</summary>
    public void Kick(Session s)
    {
        Announce(s);
        if (!s.HasWifi) _ = TryConnect(s, notifyFail: true);
    }

    /// <summary>
    /// Brings a dropped Wi-Fi link back. Only the side that opened Bluetooth connects, so the two sides never race
    /// each other into two links; the other side just announces itself, which makes the opener try.
    /// </summary>
    public void Refresh(Session s)
    {
        Announce(s);
        if (s.Initiator && !s.HasWifi) _ = TryConnect(s, notifyFail: true);
    }

    public void OnEvent(Session s, JsonObject ev)
    {
        switch (ev["ev"]?.GetValue<string>())
        {
            case "net":
                s.PeerIps = ev["ips"]?.AsArray().Select(n => n!.GetValue<string>()).ToArray() ?? Array.Empty<string>();
                s.PeerPort = ev["port"]?.GetValue<int>() ?? 0;
                if (s.WifiAddress is { } at && s.PeerPort > 0) bridge.Settings.SetWifi(s.PeerFp, $"{at}:{s.PeerPort}");
                if (s.Initiator && !s.HasWifi) _ = TryConnect(s, notifyFail: true);
                break;
            case "net-fail":
                if (!s.Initiator && !s.HasWifi) _ = TryConnect(s, notifyFail: false);
                break;
        }
    }

    /// <summary>
    /// Leaving the Wi-Fi network would leave this computer without internet. False only when Windows reaches the internet
    /// through a network cable; when it isn't clear, true.
    /// </summary>
    public static bool InternetOnWifi()
    {
        try
        {
            // Nothing is sent: this only asks Windows which way it would go.
            using var ask = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            ask.Connect(IPAddress.Parse("8.8.8.8"), 53);
            var me = ((IPEndPoint)ask.LocalEndPoint!).Address;
            var way = NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(n => n.GetIPProperties().UnicastAddresses.Any(u => u.Address.Equals(me)));
            // A VPN may look like a cable, but what is under it may be the Wi-Fi.
            return way is not { NetworkInterfaceType: NetworkInterfaceType.Ethernet or NetworkInterfaceType.GigabitEthernet }
                || new[] { "Virtual", "Hyper-V", "VPN", "TAP" }.Any(x => way.Description.Contains(x, StringComparison.OrdinalIgnoreCase));
        }
        catch { return true; }
    }

    public static List<string> LocalIps()
    {
        var list = new List<(int, string)>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            int rank = ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 ? 0
                : ni.Description.Contains("Virtual", StringComparison.OrdinalIgnoreCase)
                  || ni.Description.Contains("Hyper-V", StringComparison.OrdinalIgnoreCase) ? 2 : 1;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                    list.Add((rank, ua.Address.ToString()));
        }
        return list.OrderBy(x => x.Item1).Select(x => x.Item2).Distinct().ToList();
    }

    private async Task TryConnect(Session s, bool notifyFail)
    {
        if (s.PeerIps.Length == 0 || s.PeerPort == 0) return;
        lock (_trying) if (!_trying.Add(s)) return;
        try
        {
            using var cts = new CancellationTokenSource();
            var attempts = s.PeerIps.Select(ip => ConnectOne(ip, s.PeerPort, cts.Token)).ToList();
            TcpClient? won = null;
            while (attempts.Count > 0 && won == null)
            {
                var t = await Task.WhenAny(attempts);
                attempts.Remove(t);
                won = await t;
            }
            cts.Cancel();
            foreach (var t in attempts) _ = t.ContinueWith(x => x.Result?.Dispose(), TaskScheduler.Default);

            if (won != null && await LinkHandshake(s, won)) return;
            won?.Dispose();
            if (notifyFail) try { s.SendEvent(new JsonObject { ["ev"] = "net-fail" }); } catch { }
        }
        catch (Exception ex) { Log.Write("wifi connect: " + ex.Message); }
        finally { lock (_trying) _trying.Remove(s); }
    }

    internal static async Task<TcpClient?> ConnectOne(string ip, int port, CancellationToken ct)
    {
        var c = new TcpClient();
        try
        {
            using var t = CancellationTokenSource.CreateLinkedTokenSource(ct);
            t.CancelAfter(2500);
            await c.ConnectAsync(IPAddress.Parse(ip), port, t.Token);
            return c;
        }
        catch
        {
            c.Dispose();
            return null;
        }
    }

    /// <summary>
    /// PROTOCOL.md section 6. Both sides add fresh randomness to the link keys, and the accepting side refuses a link id
    /// it has seen, so a recorded hello can neither take over the link nor make us reuse an AES-GCM nonce.
    /// </summary>
    public static (byte[] Up, byte[] Down) LinkKeys(byte[] linkKey, byte[] linkId, byte[] srvNonce)
    {
        var tag = Convert.ToHexString(linkId).ToLowerInvariant() + Convert.ToHexString(srvNonce).ToLowerInvariant();
        return (Expand(linkKey, "up " + tag), Expand(linkKey, "down " + tag));
    }

    private static async Task<bool> LinkHandshake(Session s, TcpClient c)
    {
        try
        {
            c.NoDelay = true;
            var st = c.GetStream();
            var linkId = Random(16);
            st.ReadTimeout = 5000;
            var srvNonce = await Task.Run(() =>
            {
                Wire.Write(st, Concat(linkId, Hmac(s.LinkKey, Utf8("btb-wifi"), linkId)));
                var r = Wire.Read(st);
                if (r.Length != 48) throw new ProtocolException("wifi ack");
                var nonce = r[..16];
                if (!Same(r[16..], Hmac(s.LinkKey, Utf8("btb-wifi-ok"), linkId, nonce)))
                    throw new ProtocolException("wifi ack");
                return nonce;
            });
            st.ReadTimeout = Timeout.Infinite;
            var (up, down) = LinkKeys(s.LinkKey, linkId, srvNonce);
            s.Attach(new Link(true, st, c, new RecordCodec(up, down)));
            return true;
        }
        catch (Exception ex)
        {
            Log.Write("wifi handshake: " + ex.Message);
            return false;
        }
    }

    private async Task AcceptLoop(TcpListener l)
    {
        while (true)
        {
            TcpClient c;
            try { c = await l.AcceptTcpClientAsync(); }
            catch (Exception ex) { Log.Write("tcp accept: " + ex.Message); return; }
            _ = Task.Run(() => Accept(c));
        }
    }

    private void Accept(TcpClient c)
    {
        try
        {
            c.NoDelay = true;
            var st = c.GetStream();
            st.ReadTimeout = 5000;
            var f = Wire.Read(st);
            if (f.Length != 48)
            {
                // Not an extra link of an open connection, but a whole new connection without Bluetooth.
                bridge.IncomingWifi(c, f);
                return;
            }
            var linkId = f[..16];
            var mac = f[16..];
            var s = bridge.Sessions.FirstOrDefault(x => Same(mac, Hmac(x.LinkKey, Utf8("btb-wifi"), linkId)))
                ?? throw new ProtocolException("unknown wifi link");
            lock (s.UsedLinkIds)
                if (!s.UsedLinkIds.Add(Convert.ToHexString(linkId))) throw new ProtocolException("wifi link id replayed");
            var srvNonce = Random(16);
            Wire.Write(st, Concat(srvNonce, Hmac(s.LinkKey, Utf8("btb-wifi-ok"), linkId, srvNonce)));
            st.ReadTimeout = Timeout.Infinite;
            var (up, down) = LinkKeys(s.LinkKey, linkId, srvNonce);
            s.Attach(new Link(true, st, c, new RecordCodec(down, up)));
        }
        catch (Exception ex)
        {
            Log.Write("wifi accept: " + ex.Message);
            c.Dispose();
        }
    }
}
