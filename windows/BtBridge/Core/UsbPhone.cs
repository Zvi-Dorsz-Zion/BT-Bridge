using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using ComStream = System.Runtime.InteropServices.ComTypes.IStream;

namespace BtBridge.Core;

/// <summary>
/// The phone on a USB cable, through the interface Windows has for portable devices (the one File Explorer uses), without ADB.
/// Only the contents of files go this way; everything else stays on Bluetooth and Wi-Fi (PROTOCOL.md section 10).
/// The computer does all the work here, in both directions: a phone can't start anything over this kind of cable link.
/// </summary>
public sealed class UsbPhone : IDisposable
{
    /// <summary>A short message for the user (how to turn the cable on). Set by <see cref="Bridge"/>.</summary>
    public static Action<string>? Hint { get; set; }
    /// <summary>The cable failed in the middle and a big file goes on without it: a chance to look for a fast link first.</summary>
    public static Func<Session, Task>? BeforeFallback { get; set; }

    private const long Big = 5 * 1024 * 1024;

    /// <summary>
    /// Below this the few steps that every file costs on the cable take longer than the file itself: a lot less is worth it
    /// when the other way is Bluetooth than when it is Wi-Fi.
    /// </summary>
    private static long MinSize(Session s) => s.HasWifi ? 4 * 1024 * 1024 : 64 * 1024;

    private readonly object _io = new();
    private readonly IPortableDevice _device;
    private readonly IPortableDeviceContent _content;
    private readonly IPortableDeviceProperties _props;
    private readonly IPortableDeviceResources _resources;
    private string _folder = "";
    private bool _closed;

    // ---------------------------------------------------------------- finding the phone

    /// <summary>The cable to this session's phone, or null when the file should go the usual way. Never throws (except on cancel).</summary>
    public static async Task<UsbPhone?> ForAsync(Session s, long size, CancellationToken ct = default)
    {
        if (s.PeerOs != "android" || !s.Has("usb") || size < MinSize(s)) return null;
        await s.UsbGate.WaitAsync(ct);
        try
        {
            if (s.Usb is { } open) return open;
            if (Environment.TickCount64 < s.UsbRetryAt) return null;
            // The phone knows whether a cable is plugged in and what it was set to, so nothing is searched for in vain.
            var res = await s.RequestAsync(new JsonObject { ["op"] = "usb" }, ct, timeoutSec: 15);
            var state = res["state"]?.GetValue<string>();
            if (state == "ready") s.Usb = await FindAsync(res["dir"]!.GetValue<string>(), res["mark"]!.GetValue<string>());
            else if (state == "locked" && size > Big && !s.UsbHinted)
            {
                s.UsbHinted = true;
                Hint?.Invoke("הטלפון מחובר בכבל. כדי להעביר קבצים דרך הכבל, פתח בטלפון את ההתראה על החיבור ובחר \"העברת קבצים\".");
            }
            if (s.Usb == null) s.UsbRetryAt = Environment.TickCount64 + (state == "ready" ? 60_000 : 20_000);
            return s.Usb;
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            Log.Write("usb: " + ex.Message);
            s.UsbRetryAt = Environment.TickCount64 + 60_000;
            return null;
        }
        finally { s.UsbGate.Release(); }
    }

    /// <summary>
    /// The plugged-in device that holds the phone's transfer folder with its mark in it, or null. The mark is random, so
    /// this is surely the phone of this connection and not another one that happens to be plugged in.
    /// </summary>
    public static async Task<UsbPhone?> FindAsync(string dir, string mark)
    {
        var search = Task.Run(() => Find(dir, mark));
        try { return await search.WaitAsync(TimeSpan.FromSeconds(20)); }
        catch (Exception ex)
        {
            Log.Write("usb search: " + ex.Message);
            // Found after we gave up: not left open.
            _ = search.ContinueWith(t => t.Result?.Dispose(), TaskContinuationOptions.OnlyOnRanToCompletion);
            return null;
        }
    }

    private static UsbPhone? Find(string dir, string mark)
    {
        // Windows needs a few seconds to know a phone that was just plugged in or just set to "file transfer".
        long started = Environment.TickCount64;
        while (true)
        {
            var ids = DeviceIds();
            var hits = new List<UsbPhone>();
            foreach (var id in ids)
            {
                UsbPhone? p = null;
                try
                {
                    p = new UsbPhone(id);
                    if (p.Locate(dir, mark)) { hits.Add(p); p = null; }
                }
                catch (Exception ex) { Log.Write("usb device: " + ex.Message); }
                finally { p?.Dispose(); }
            }
            if (hits.Count == 1) { Log.Write("usb: phone found on the cable"); return hits[0]; }
            if (hits.Count > 1)
            {
                Log.Write("usb: the same mark on more than one device");
                foreach (var h in hits) h.Dispose();
                return null;
            }
            if (Environment.TickCount64 - started > (ids.Count == 0 ? 3000 : 6000)) return null;
            Thread.Sleep(700);
        }
    }

    private static List<string> DeviceIds()
    {
        var m = (IPortableDeviceManager)new PortableDeviceManager();
        try
        {
            m.RefreshDeviceList();
            uint n = 0;
            m.GetDevices(null, ref n);
            var list = new List<string>();
            if (n == 0) return list;
            var ptrs = new IntPtr[n];
            m.GetDevices(ptrs, ref n);
            foreach (var p in ptrs)
                if (TakeString(p) is { Length: > 0 } id) list.Add(id);
            return list;
        }
        finally { Release(m); }
    }

    private UsbPhone(string deviceId)
    {
        _device = (IPortableDevice)new PortableDeviceFTM();
        var info = (IPortableDeviceValues)new PortableDeviceValues();
        try
        {
            info.SetStringValue(ref Key.ClientName, "BtBridge");
            info.SetUnsignedIntegerValue(ref Key.ClientMajor, 1);
            info.SetUnsignedIntegerValue(ref Key.ClientMinor, 0);
            info.SetUnsignedIntegerValue(ref Key.ClientRevision, 0);
            info.SetUnsignedIntegerValue(ref Key.ClientSecurity, 0x20000); // SECURITY_IMPERSONATION
            _device.Open(deviceId, info);
            _device.Content(out _content);
            _content.Properties(out _props);
            _content.Transfer(out _resources);
        }
        catch
        {
            Release(_device);
            throw;
        }
        finally { Release(info); }
    }

    /// <summary>Looks for the folder at the top of each of the device's storages.</summary>
    private bool Locate(string dir, string mark)
    {
        foreach (var storage in Children("DEVICE"))
        {
            if (Child(storage, dir) is not { } folder || Child(folder, mark) == null) continue;
            _folder = folder;
            return true;
        }
        return false;
    }

    private IEnumerable<string> Children(string parent)
    {
        _content.EnumObjects(0, parent, null, out var e);
        try
        {
            var ptrs = new IntPtr[32];
            while (true)
            {
                uint got = 0;
                Marshal.ThrowExceptionForHR(e.Next((uint)ptrs.Length, ptrs, ref got));
                if (got == 0) yield break;
                // All of them first: what the caller doesn't get to must be freed too.
                var ids = ptrs.Take((int)got).Select(TakeString).ToList();
                foreach (var id in ids) if (id != null) yield return id;
            }
        }
        finally { Release(e); }
    }

    /// <summary>The object with this name directly under a folder, or null.</summary>
    private string? Child(string parent, string name)
    {
        var keys = (IPortableDeviceKeyCollection)new PortableDeviceKeyCollection();
        try
        {
            keys.Add(ref Key.FileName);
            keys.Add(ref Key.Name);
            foreach (var id in Children(parent))
            {
                _props.GetValues(id, keys, out var v);
                try
                {
                    if (v.GetStringValue(ref Key.FileName, out var n) < 0 || string.IsNullOrEmpty(n)) v.GetStringValue(ref Key.Name, out n);
                    if (n == name) return id;
                }
                finally { Release(v); }
            }
            return null;
        }
        finally { Release(keys); }
    }

    // ---------------------------------------------------------------- moving a file

    /// <summary>A name for a file in the phone's transfer folder.</summary>
    public static string NewName() => Guid.NewGuid().ToString("N") + ".btusb";

    /// <summary>Writes a file into the phone's transfer folder.</summary>
    public Task PushAsync(Stream src, long size, string name, Action<int> progress, CancellationToken ct) => Task.Run(() =>
    {
        lock (_io)
        {
            CheckOpen();
            var v = (IPortableDeviceValues)new PortableDeviceValues();
            ComStream? to = null;
            var pn = Marshal.AllocCoTaskMem(4);
            try
            {
                v.SetStringValue(ref Key.Parent, _folder);
                v.SetStringValue(ref Key.Name, name);
                v.SetStringValue(ref Key.FileName, name);
                v.SetUnsignedLargeIntegerValue(ref Key.Size, (ulong)size);
                v.SetGuidValue(ref Key.ContentType, ref GenericFile);
                v.SetGuidValue(ref Key.Format, ref UnspecifiedFormat);
                uint best = 0;
                _content.CreateObjectWithPropertiesAndData(v, out to, ref best, IntPtr.Zero);
                var buf = new byte[BufferSize(best)];
                long sent = 0;
                while (true)
                {
                    ct.ThrowIfCancellationRequested();
                    int n = src.ReadAtLeast(buf, buf.Length, throwOnEndOfStream: false);
                    if (n == 0) break;
                    sent += n;
                    if (sent > size) break;
                    to.Write(buf, n, pn);
                    if (Marshal.ReadInt32(pn) != n) throw new IOException("הכתיבה לטלפון דרך הכבל נקטעה");
                    progress(n);
                }
                if (sent != size) throw new IOException("הקובץ השתנה בזמן ההעברה");
                // Without this the phone drops the file, which is what should happen after an error or a cancel.
                to.Commit(0);
            }
            finally
            {
                Marshal.FreeCoTaskMem(pn);
                Release(to);
                Release(v);
            }
        }
    }, CancellationToken.None);

    /// <summary>Reads a file from the phone's transfer folder into <paramref name="local"/>.</summary>
    public Task PullAsync(string name, long size, string local, Action<int> progress, CancellationToken ct) => Task.Run(() =>
    {
        lock (_io)
        {
            CheckOpen();
            // The phone tells Windows about a new file in its own time.
            string? id = null;
            for (int i = 0; i < 20 && id == null; i++)
            {
                ct.ThrowIfCancellationRequested();
                if (i > 0) Thread.Sleep(400);
                id = Child(_folder, name);
            }
            if (id == null) throw new IOException("הקובץ לא נמצא בטלפון דרך הכבל");
            ComStream? from = null;
            var pn = Marshal.AllocCoTaskMem(4);
            try
            {
                uint best = 0;
                _resources.GetStream(id, ref Key.DefaultResource, 0, ref best, out from);
                var buf = new byte[BufferSize(best)];
                long got = 0;
                using (var fs = new FileStream(local, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20))
                    while (true)
                    {
                        ct.ThrowIfCancellationRequested();
                        from.Read(buf, buf.Length, pn);
                        int n = Marshal.ReadInt32(pn);
                        if (n <= 0) break;
                        fs.Write(buf, 0, n);
                        got += n;
                        progress(n);
                    }
                if (got != size) throw new IOException("הקובץ הגיע מהטלפון חתוך");
            }
            finally
            {
                Marshal.FreeCoTaskMem(pn);
                Release(from);
            }
        }
    }, CancellationToken.None);

    private static int BufferSize(uint best) => best is >= 4096 and <= 4 * 1024 * 1024 ? (int)best : 256 * 1024;

    private void CheckOpen()
    {
        if (_closed) throw new IOException("הכבל נותק");
    }

    /// <summary>Waits for a file that is being moved right now.</summary>
    public void Dispose()
    {
        lock (_io)
        {
            if (_closed) return;
            _closed = true;
            try { _device.Close(); } catch { }
            Release(_resources);
            Release(_props);
            Release(_content);
            Release(_device);
        }
    }

    private static string? TakeString(IntPtr p)
    {
        if (p == IntPtr.Zero) return null;
        var s = Marshal.PtrToStringUni(p);
        Marshal.FreeCoTaskMem(p);
        return s;
    }

    private static void Release(object? o)
    {
        if (o != null) try { Marshal.FinalReleaseComObject(o); } catch { }
    }

    // ---------------------------------------------------------------- Windows Portable Devices (PortableDeviceApi.dll)

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct PropertyKey(string fmt, uint pid)
    {
        public Guid Fmt = new(fmt);
        public uint Pid = pid;
    }

    /// <summary>Not readonly only because they are passed by reference; nothing changes them.</summary>
    private static class Key
    {
        private const string Client = "204D9F0C-2292-4080-9F42-40664E70F859", Object = "EF6B490D-5CD8-437A-AFFC-DA8B60EE4A3C";
        public static PropertyKey ClientName = new(Client, 2), ClientMajor = new(Client, 3), ClientMinor = new(Client, 4),
            ClientRevision = new(Client, 5), ClientSecurity = new(Client, 8);
        public static PropertyKey Parent = new(Object, 3), Name = new(Object, 4), Format = new(Object, 6),
            ContentType = new(Object, 7), Size = new(Object, 11), FileName = new(Object, 12);
        public static PropertyKey DefaultResource = new("E81E79BE-34F0-41BF-B53F-F1A06AE87842", 0);
    }

    private static Guid GenericFile = new("0085E0A6-8D34-45D7-BC5C-447E59C73D48");
    private static Guid UnspecifiedFormat = new("30000000-AE6C-4804-98BA-C57B46965FE7");

    [ComImport, Guid("0AF10CEC-2ECD-4B92-9581-34F6AE0637F3")]
    private class PortableDeviceManager { }
    [ComImport, Guid("F7C0039A-4762-488A-B4B3-760EF9A1BA9B")]
    private class PortableDeviceFTM { }
    [ComImport, Guid("0C15D503-D017-47CE-9016-7B3F978721CC")]
    private class PortableDeviceValues { }
    [ComImport, Guid("DE2D022D-2480-43BE-97F0-D1FA2CF98F4F")]
    private class PortableDeviceKeyCollection { }

    // Methods that aren't used are here only to keep the order, which is what counts; the last ones of an interface may be left out.

    [ComImport, Guid("A1567595-4C2F-4574-A6FA-ECEF917B9A40"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceManager
    {
        void GetDevices([In, Out, MarshalAs(UnmanagedType.LPArray)] IntPtr[]? ids, ref uint count);
        void RefreshDeviceList();
    }

    [ComImport, Guid("625E2DF8-6392-4CF0-9AD1-3CFA5F17775C"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDevice
    {
        void Open([MarshalAs(UnmanagedType.LPWStr)] string id, IPortableDeviceValues client);
        void SendCommand(uint flags, IPortableDeviceValues parameters, out IPortableDeviceValues results);
        void Content(out IPortableDeviceContent content);
        void Capabilities(out IntPtr capabilities);
        void Cancel();
        void Close();
    }

    [ComImport, Guid("6A96ED84-7C73-4480-9938-BF5AF477D426"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceContent
    {
        void EnumObjects(uint flags, [MarshalAs(UnmanagedType.LPWStr)] string parent, IPortableDeviceValues? filter, out IEnumPortableDeviceObjectIDs e);
        void Properties(out IPortableDeviceProperties properties);
        void Transfer(out IPortableDeviceResources resources);
        void CreateObjectWithPropertiesOnly(IPortableDeviceValues values, IntPtr objectId);
        void CreateObjectWithPropertiesAndData(IPortableDeviceValues values, out ComStream data, ref uint bufferSize, IntPtr cookie);
    }

    [ComImport, Guid("10ECE955-CF41-4728-BFA0-41EEDF1BBF19"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IEnumPortableDeviceObjectIDs
    {
        [PreserveSig] int Next(uint count, [In, Out, MarshalAs(UnmanagedType.LPArray)] IntPtr[] ids, ref uint fetched);
    }

    [ComImport, Guid("7F6D695C-03DF-4439-A809-59266BEEE3A6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceProperties
    {
        void GetSupportedProperties([MarshalAs(UnmanagedType.LPWStr)] string id, out IPortableDeviceKeyCollection keys);
        void GetPropertyAttributes([MarshalAs(UnmanagedType.LPWStr)] string id, ref PropertyKey key, out IPortableDeviceValues attributes);
        void GetValues([MarshalAs(UnmanagedType.LPWStr)] string id, IPortableDeviceKeyCollection keys, out IPortableDeviceValues values);
    }

    [ComImport, Guid("FD8878AC-D841-4D17-891C-E6829CDB6934"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceResources
    {
        void GetSupportedResources([MarshalAs(UnmanagedType.LPWStr)] string id, out IPortableDeviceKeyCollection keys);
        void GetResourceAttributes([MarshalAs(UnmanagedType.LPWStr)] string id, ref PropertyKey key, out IPortableDeviceValues attributes);
        void GetStream([MarshalAs(UnmanagedType.LPWStr)] string id, ref PropertyKey key, uint mode, ref uint bufferSize, out ComStream stream);
    }

    [ComImport, Guid("DADA2357-E0AD-492E-98DB-DD61C53BA353"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceKeyCollection
    {
        void GetCount(ref uint count);
        void GetAt(uint index, ref PropertyKey key);
        void Add(ref PropertyKey key);
    }

    [ComImport, Guid("6848F6F2-3155-4F86-B6F5-263EEEAB3143"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPortableDeviceValues
    {
        void GetCount(ref uint count);
        void GetAt(uint index, ref PropertyKey key, IntPtr value);
        void SetValue(ref PropertyKey key, IntPtr value);
        void GetValue(ref PropertyKey key, IntPtr value);
        void SetStringValue(ref PropertyKey key, [MarshalAs(UnmanagedType.LPWStr)] string value);
        [PreserveSig] int GetStringValue(ref PropertyKey key, [MarshalAs(UnmanagedType.LPWStr)] out string? value);
        void SetUnsignedIntegerValue(ref PropertyKey key, uint value);
        void GetUnsignedIntegerValue(ref PropertyKey key, out uint value);
        void SetSignedIntegerValue(ref PropertyKey key, int value);
        void GetSignedIntegerValue(ref PropertyKey key, out int value);
        void SetUnsignedLargeIntegerValue(ref PropertyKey key, ulong value);
        void GetUnsignedLargeIntegerValue(ref PropertyKey key, out ulong value);
        void SetSignedLargeIntegerValue(ref PropertyKey key, long value);
        void GetSignedLargeIntegerValue(ref PropertyKey key, out long value);
        void SetFloatValue(ref PropertyKey key, float value);
        void GetFloatValue(ref PropertyKey key, out float value);
        void SetErrorValue(ref PropertyKey key, int value);
        void GetErrorValue(ref PropertyKey key, out int value);
        void SetKeyValue(ref PropertyKey key, ref PropertyKey value);
        void GetKeyValue(ref PropertyKey key, out PropertyKey value);
        void SetBoolValue(ref PropertyKey key, int value);
        void GetBoolValue(ref PropertyKey key, out int value);
        void SetIUnknownValue(ref PropertyKey key, IntPtr value);
        void GetIUnknownValue(ref PropertyKey key, out IntPtr value);
        void SetGuidValue(ref PropertyKey key, ref Guid value);
    }
}

/// <summary>The end of a stream whose contents went over the cable: only the name of the file in the phone's transfer folder.</summary>
public sealed class UsbSink(Action<string> onReady, Action<string> onFail) : IStreamSink
{
    public void OnData(ReadOnlySpan<byte> data) => throw new ProtocolException("מידע לא צפוי בהעברה בכבל");

    public void OnEnd(JsonObject end)
    {
        if (end["usb"]?.GetValue<string>() is { Length: > 0 } name) onReady(name);
        else onFail("ההעברה בכבל נכשלה");
    }

    public void OnFail(string why) => onFail(why);
}
