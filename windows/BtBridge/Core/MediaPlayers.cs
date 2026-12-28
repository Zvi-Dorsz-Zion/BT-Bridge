using System.Runtime.InteropServices;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// What plays on this computer now, for the phone to see and to control (PROTOCOL.md section 7, "media"): any program that Windows itself
/// shows in its own media panel, and the volume of the computer. It has nothing to do with the program's window, which may also be hidden.
/// The interface of Windows is called directly, by its table of functions: the library for it would make this program twice as big.
/// </summary>
public static class MediaPlayers
{
    private const string NoAnswer = "ווינדוס לא מסר עכשיו מה מתנגן במחשב";

    public static Task<JsonObject> ReadAsync() => Work(() =>
    {
        var items = new JsonArray();
        using (var all = new Held())
            foreach (var (id, s) in Sessions(all)) items.Add(Tell(all, id, s));
        var o = new JsonObject { ["ok"] = true, ["items"] = items };
        if (Sound.Read() is { } v) { o["vol"] = v.Level; o["mute"] = v.Mute; }
        return o;
    });

    public static Task<JsonObject> DoAsync(JsonObject req) => Work(() =>
    {
        var what = req["a"]?.GetValue<string>() ?? "";
        if (what is "vol" or "mute")
        {
            if (what == "vol") Sound.Set(Math.Clamp(req["v"]?.GetValue<int>() ?? 0, 0, 100)); else Sound.Mute(req["v"]?.GetValue<int>() == 1);
            return new JsonObject { ["ok"] = true };
        }
        int slot = what switch { "play" => 10, "pause" => 11, "stop" => 12, "next" => 16, "prev" => 17, "seek" => 24, _ => throw new RemoteException("unsupported", "הפעולה הזו לא מוכרת") };
        var id = req["id"]?.GetValue<string>();
        using var all = new Held();
        var s = Sessions(all).FirstOrDefault(x => x.Id == id).Session;
        if (s == IntPtr.Zero) throw new RemoteException("notfound", "הנגן הזה כבר נסגר במחשב");
        IntPtr op;
        if (slot == 24) Check(Slot<CallLong>(s, slot)(s, Math.Max(0, req["v"]?.GetValue<int>() ?? 0) * TimeSpan.TicksPerSecond, out op));
        else Check(Slot<CallPtr>(s, slot)(s, out op));
        all.Add(op);
        Finish(op);
        Check(Slot<CallByte>(op, 8)(op, out var done));
        if (done == 0) throw new RemoteException("failed", "הנגן לא קיבל את הפעולה");
        return new JsonObject { ["ok"] = true };
    });

    private static async Task<JsonObject> Work(Func<JsonObject> what)
    {
        try { return await Task.Run(what).WaitAsync(TimeSpan.FromSeconds(8)).ConfigureAwait(false); }
        catch (Exception ex) when (ex is TimeoutException or COMException or InvalidCastException or EntryPointNotFoundException or DllNotFoundException)
        {
            Log.Write($"media: {ex.GetType().Name} {ex.Message}");
            throw new RemoteException("busy", NoAnswer);
        }
    }

    // ---------------------------------------------------------------- what plays

    private static List<(string Id, IntPtr Session)> Sessions(Held all)
    {
        const string name = "Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager";
        var statics = new Guid("2050c4ee-11a0-57de-aed7-c97c70338245");
        Check(WindowsCreateString(name, name.Length, out var h));
        IntPtr factory;
        try { Check(RoGetActivationFactory(h, ref statics, out factory)); }
        finally { WindowsDeleteString(h); }
        all.Add(factory);
        var op = all.Get(factory, 6);
        Finish(op);
        var list = all.Get(all.Get(op, 8), 7);
        Check(Slot<CallInt>(list, 7)(list, out int n));
        var found = new List<(string, IntPtr)>();
        for (int i = 0; i < Math.Min(n, 20); i++)
        {
            Check(Slot<CallAt>(list, 6)(list, i, out var s));
            all.Add(s);
            if (s == IntPtr.Zero) continue;
            var id = Text(s, 6);
            // Two windows of one program have the same name.
            found.Add((id + "#" + found.Count(x => x.Item1.StartsWith(id + "#", StringComparison.Ordinal)), s));
        }
        return found;
    }

    private static JsonObject Tell(Held all, string id, IntPtr s)
    {
        var o = new JsonObject { ["id"] = id, ["app"] = AppName(id[..id.LastIndexOf('#')]) };
        try
        {
            var op = all.Get(s, 7);
            Finish(op);
            var p = all.Get(op, 8);
            if (p != IntPtr.Zero)
            {
                o["title"] = Cut(Text(p, 6));
                if (Text(p, 9) is { Length: > 0 } artist) o["artist"] = Cut(artist);
            }
        }
        catch (Exception ex) when (ex is COMException or TimeoutException) { } // it is just changing to the next one
        var info = all.Get(s, 9);
        Check(Slot<CallInt>(info, 7)(info, out int state));
        o["state"] = state switch { 4 => "play", 5 => "pause", 2 => "wait", _ => "stop" };
        var c = all.Get(info, 6);
        var can = new JsonArray();
        foreach (var (slot, name) in new[] { (6, "play"), (7, "pause"), (8, "stop"), (12, "next"), (13, "prev"), (20, "seek") })
            if (Slot<CallByte>(c, slot)(c, out var yes) >= 0 && yes != 0) can.Add((JsonNode)name);
        o["can"] = can;
        var line = all.Get(s, 8);
        long At(int slot) => Slot<CallTicks>(line, slot)(line, out var v) >= 0 ? v : 0;
        long start = At(6), end = At(7), at = At(10), told = At(11);
        if (end > start)
        {
            // It was told some time ago, and goes on since then.
            if (state == 4 && told > 0) at += Math.Max(0, DateTime.UtcNow.ToFileTimeUtc() - told);
            o["pos"] = (int)((Math.Clamp(at, start, end) - start) / TimeSpan.TicksPerSecond);
            o["len"] = (int)((end - start) / TimeSpan.TicksPerSecond);
        }
        return o;
    }

    private static string Cut(string s) => s.Length > 200 ? s[..200] + "…" : s;

    /// <summary>A name for people, out of what Windows calls the program.</summary>
    internal static string AppName(string id)
    {
        foreach (var (part, name) in new[]
        {
            ("chrome", "כרום"), ("msedge", "אדג'"), ("firefox", "פיירפוקס"), ("308046B0AF4A39CB", "פיירפוקס"), ("ZuneMusic", "נגן המדיה של ווינדוס"),
            ("ZuneVideo", "סרטים"), ("Microsoft.Windows.MediaPlayer", "נגן המדיה הישן"), ("wmplayer", "נגן המדיה הישן"), ("vlc", "VLC"),
        }) if (id.Contains(part, StringComparison.OrdinalIgnoreCase)) return name;
        // "Name.exe", "C:\…\Name.exe", or "Maker.Name_a1b2c3!App".
        var s = id.Split('!')[0].Split('_')[0];
        s = s[(s.LastIndexOf('\\') + 1)..];
        if (s.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)) return s[..^4];
        return s[(s.LastIndexOf('.') + 1)..];
    }

    // ---------------------------------------------------------------- the interface of Windows, by the places in its tables

    private delegate int CallPtr(IntPtr self, out IntPtr v);
    private delegate int CallInt(IntPtr self, out int v);
    private delegate int CallByte(IntPtr self, out byte v);
    private delegate int CallTicks(IntPtr self, out long v);
    private delegate int CallAt(IntPtr self, int i, out IntPtr v);
    private delegate int CallLong(IntPtr self, long x, out IntPtr v);

    private static T Slot<T>(IntPtr o, int i) where T : Delegate =>
        o == IntPtr.Zero ? throw new COMException("nothing there") : Marshal.GetDelegateForFunctionPointer<T>(Marshal.ReadIntPtr(Marshal.ReadIntPtr(o), i * IntPtr.Size));

    private static void Check(int hr) { if (hr < 0) throw new COMException("media", hr); }

    private static string Text(IntPtr o, int slot)
    {
        Check(Slot<CallPtr>(o, slot)(o, out var h));
        try { var p = WindowsGetStringRawBuffer(h, out int n); return Marshal.PtrToStringUni(p, n); }
        finally { WindowsDeleteString(h); }
    }

    /// <summary>Waits until what was asked is ready.</summary>
    private static void Finish(IntPtr op)
    {
        var id = new Guid("00000036-0000-0000-C000-000000000046"); // IAsyncInfo
        Check(Marshal.QueryInterface(op, ref id, out var info));
        try
        {
            for (int i = 0; ; i++)
            {
                Check(Slot<CallInt>(info, 7)(info, out int state));
                if (state == 1) return;
                if (state != 0) throw new COMException("media: didn't finish");
                if (i == 300) throw new TimeoutException();
                Thread.Sleep(10);
            }
        }
        finally { Marshal.Release(info); }
    }

    /// <summary>What was received, to be given back at the end.</summary>
    private sealed class Held : IDisposable
    {
        private readonly List<IntPtr> _all = new();
        public void Add(IntPtr p) { if (p != IntPtr.Zero) _all.Add(p); }
        public IntPtr Get(IntPtr o, int slot) { Check(Slot<CallPtr>(o, slot)(o, out var p)); Add(p); return p; }
        public void Dispose() { foreach (var p in _all) Marshal.Release(p); _all.Clear(); }
    }

    [DllImport("combase.dll")] private static extern int RoGetActivationFactory(IntPtr name, ref Guid iid, out IntPtr factory);
    [DllImport("combase.dll", CharSet = CharSet.Unicode)] private static extern int WindowsCreateString(string s, int n, out IntPtr h);
    [DllImport("combase.dll")] private static extern int WindowsDeleteString(IntPtr h);
    [DllImport("combase.dll")] private static extern IntPtr WindowsGetStringRawBuffer(IntPtr h, out int n);

    // ---------------------------------------------------------------- the volume

    private static class Sound
    {
        public static (int Level, bool Mute)? Read()
        {
            try
            {
                var v = Volume();
                v.GetMasterVolumeLevelScalar(out float x);
                v.GetMute(out bool m);
                return ((int)Math.Round(x * 100), m);
            }
            catch (Exception ex) when (ex is COMException or InvalidCastException) { return null; } // a computer without sound
        }

        public static void Set(int level)
        {
            var none = Guid.Empty;
            var v = Volume();
            v.SetMasterVolumeLevelScalar(level / 100f, ref none);
            if (level > 0) v.SetMute(false, ref none);
        }

        public static void Mute(bool on) { var none = Guid.Empty; Volume().SetMute(on, ref none); }

        private static IAudioEndpointVolume Volume()
        {
            var all = (IMMDeviceEnumerator)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E"))!)!;
            all.GetDefaultAudioEndpoint(0, 1, out var device);
            var id = typeof(IAudioEndpointVolume).GUID;
            device.Activate(ref id, 1, IntPtr.Zero, out var v);
            return (IAudioEndpointVolume)v;
        }

        [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDeviceEnumerator
        {
            void EnumAudioEndpoints(int flow, int state, out IntPtr all);
            void GetDefaultAudioEndpoint(int flow, int role, out IMMDevice device);
        }

        [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDevice { void Activate(ref Guid iid, int context, IntPtr with, [MarshalAs(UnmanagedType.IUnknown)] out object o); }

        [ComImport, Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IAudioEndpointVolume
        {
            void RegisterControlChangeNotify(IntPtr p);
            void UnregisterControlChangeNotify(IntPtr p);
            void GetChannelCount(out int n);
            void SetMasterVolumeLevel(float db, ref Guid from);
            void SetMasterVolumeLevelScalar(float level, ref Guid from);
            void GetMasterVolumeLevel(out float db);
            void GetMasterVolumeLevelScalar(out float level);
            void SetChannelVolumeLevel(int channel, float db, ref Guid from);
            void SetChannelVolumeLevelScalar(int channel, float level, ref Guid from);
            void GetChannelVolumeLevel(int channel, out float db);
            void GetChannelVolumeLevelScalar(int channel, out float level);
            void SetMute([MarshalAs(UnmanagedType.Bool)] bool mute, ref Guid from);
            void GetMute([MarshalAs(UnmanagedType.Bool)] out bool mute);
        }
    }
}
