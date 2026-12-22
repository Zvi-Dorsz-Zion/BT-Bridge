using System.Buffers.Binary;
using System.IO.Compression;
using System.Text;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// Makes the messages of a live copy (PROTOCOL.md section 7, "live"): what happened in the page, as one compressed stream,
/// and the files that the phone asked for, in parts, so that a large picture doesn't hold up what the page does.
/// <see cref="ScreenSource"/> sends them, one after the other, as it does with pictures. All but <see cref="Input"/> is
/// called from its thread.
/// </summary>
internal sealed class LiveSender : IDisposable
{
    public const byte Events = 2, FilePart = 3;
    private const byte Begin = 1, First = 1, Last = 2;
    /// <summary>More than this at once only makes the browser slower.</summary>
    private const int AtOnce = 4;
    /// <summary>A phone that asks for more than this is not one of ours.</summary>
    private const int MostAsked = 3000;

    private readonly RemoteBrowser _browser;
    private readonly AutoResetEvent _wake;
    private readonly object _gate = new();
    private readonly SemaphoreSlim _reading = new(AtOnce);
    private LivePage? _page;
    private MemoryStream _packed = new();
    private DeflateStream? _pack;
    /// <summary>
    /// The first whole picture of the page that the phone has now. What the phone asks for names a picture: from this one on it is
    /// about this page, also when the page was taken again meanwhile. 0: nothing was sent yet.
    /// </summary>
    private long _since;
    private (LivePage? Tab, int Page) _of;
    private volatile bool _disposed;

    /// <summary>A file on its way to the phone.</summary>
    private sealed class Asked(long req)
    {
        public readonly long Req = req;
        /// <summary>Style first, or the page looks broken; then letters, then pictures.</summary>
        public int Rank;
        public byte[]? Bytes;
        public int At;
    }

    private readonly List<Asked> _asked = new();

    /// <param name="wake">Set when there may be something to send.</param>
    public LiveSender(RemoteBrowser browser, AutoResetEvent wake)
    {
        _browser = browser;
        _wake = wake;
        _browser.ShownChanged += Wake;
    }

    private void Wake() => _wake.Set();

    /// <summary>The viewer sees a copy now, and not pictures.</summary>
    public bool Active => _browser.LiveNow != null;

    /// <summary>The next message, or null when there is nothing to send. <paramref name="part"/>: how much of a file goes in one.</summary>
    public byte[]? Next(uint seq, int part)
    {
        if (_browser.LiveNow is not { } page) return null;
        if (page != _page)
        {
            if (_page != null) _page.News -= Wake;
            _page = page;
            page.News += Wake;
        }
        if (page.Take() is { } batch)
        {
            if (batch.Start)
            {
                _pack?.Dispose();
                _packed = new MemoryStream();
                _pack = new DeflateStream(_packed, CompressionLevel.Optimal, true);
            }
            // The first one always begins; without that there is nothing to add to.
            if (_pack == null) { page.Restart(); return null; }
            _packed.SetLength(0);
            _pack.Write(Encoding.UTF8.GetBytes(batch.Json));
            _pack.Flush(); // up to here can be unpacked, and the stream goes on
            var m = new byte[6 + _packed.Length];
            Head(m, Events, seq);
            m[5] = batch.Start ? Begin : (byte)0;
            _packed.GetBuffer().AsSpan(0, (int)_packed.Length).CopyTo(m.AsSpan(6));
            if (batch.Start)
            {
                if (_of != (page, batch.Page))
                {
                    _of = (page, batch.Page);
                    Refuse(seq);
                }
                page.Sent(seq);
            }
            return m;
        }
        lock (_gate)
        {
            if (_asked.Where(a => a.Bytes != null).MinBy(a => (a.Rank, a.Req)) is not { } f) return null;
            int n = Math.Min(part, f.Bytes!.Length - f.At);
            bool last = f.At + n >= f.Bytes.Length;
            var m = new byte[10 + n];
            Head(m, FilePart, seq);
            BinaryPrimitives.WriteUInt32BigEndian(m.AsSpan(5), (uint)f.Req);
            m[9] = (byte)((f.At == 0 ? First : 0) | (last ? Last : 0));
            f.Bytes.AsSpan(f.At, n).CopyTo(m.AsSpan(10));
            f.At += n;
            if (last) _asked.Remove(f);
            return m;
        }
    }

    /// <summary>Nothing happened: only so that the stream doesn't look dead.</summary>
    public static byte[] Nothing(uint seq)
    {
        var m = new byte[6];
        Head(m, Events, seq);
        return m;
    }

    private static void Head(byte[] m, byte kind, uint seq)
    {
        m[0] = kind;
        BinaryPrimitives.WriteUInt32BigEndian(m.AsSpan(1), seq);
    }

    /// <summary>
    /// Something may not have arrived, or the viewer asked for it: from the beginning. A file that was on its way is cut, and
    /// the phone sees that by its size.
    /// </summary>
    public void Restart()
    {
        lock (_gate) foreach (var f in _asked) if (f.At > 0) f.Bytes = f.Bytes![..f.At];
        (_browser.LiveNow ?? _page)?.Restart();
    }

    private static readonly byte[] NotHere = Pack(new JsonObject { ["st"] = 404, ["size"] = 0 }, Array.Empty<byte>());

    /// <summary>
    /// Another page: the files of the one before aren't sent any more. But every request is answered: the phone's browser waits
    /// for the answer, and joins to it whatever the next page asks for at the same address.
    /// </summary>
    private void Refuse(long since)
    {
        lock (_gate)
        {
            _since = since;
            foreach (var f in _asked)
            {
                f.Bytes = f.At > 0 ? f.Bytes![..f.At] : NotHere;
                f.Rank = 0;
            }
        }
    }

    /// <summary>"file" and "file-stop". False: it is for the browser.</summary>
    public bool Input(JsonObject ev)
    {
        var t = ev["t"]?.GetValue<string>();
        if (t is not ("file" or "file-stop")) return false;
        long req = ev["req"]?.GetValue<long>() ?? -1;
        if (req is < 0 or > uint.MaxValue) return true;
        if (t == "file-stop")
        {
            lock (_gate) _asked.RemoveAll(a => a.Req == req);
            return true;
        }
        var url = ev["url"]?.GetValue<string>() ?? "";
        var have = ev["have"]?.GetValue<string>();
        int width = ev["w"]?.GetValue<int>() ?? 0;
        Asked f;
        lock (_gate)
        {
            if (_disposed || _asked.Count >= MostAsked || _asked.Any(a => a.Req == req)) return true;
            _asked.Add(f = new Asked(req));
            // Of a page that is gone.
            if (_since == 0 || !(ev["d"]?.GetValue<long>() >= _since) || _of.Tab != _browser.LiveNow) f.Bytes = NotHere;
        }
        if (f.Bytes == null) _ = Read(_of.Tab!, f, url, width, have);
        else Wake();
        return true;
    }

    private async Task Read(LivePage page, Asked f, string url, int width, string? have)
    {
        await _reading.WaitAsync().ConfigureAwait(false);
        try
        {
            lock (_gate) if (!_asked.Contains(f)) return;
            var file = await page.File(url, width, have).ConfigureAwait(false);
            var head = new JsonObject { ["st"] = file.Status };
            if (file.Status != 404)
            {
                head["mime"] = file.Mime;
                head["tag"] = file.Tag;
            }
            var body = file.Body ?? Array.Empty<byte>();
            head["size"] = body.Length;
            if (file.Deflated) head["z"] = true;
            if (file.FullW > 0)
            {
                head["iw"] = file.FullW;
                head["ih"] = file.FullH;
            }
            var all = Pack(head, body);
            lock (_gate)
            {
                if (f.Bytes != null) return; // refused meanwhile
                f.Rank = file.Mime.StartsWith("text/css", StringComparison.Ordinal) ? 0 : file.Mime.StartsWith("image/", StringComparison.Ordinal) ? 2 : 1;
                f.Bytes = all;
            }
            Wake();
        }
        catch (Exception ex) { Log.Write("live file: " + ex.Message); }
        finally { _reading.Release(); }
    }

    private static byte[] Pack(JsonObject head, byte[] body)
    {
        var h = Encoding.UTF8.GetBytes(head.ToJsonString());
        var all = new byte[2 + h.Length + body.Length];
        BinaryPrimitives.WriteUInt16BigEndian(all, (ushort)h.Length);
        h.CopyTo(all, 2);
        body.CopyTo(all, 2 + h.Length);
        return all;
    }

    public void Dispose()
    {
        _disposed = true;
        _browser.ShownChanged -= Wake;
        if (_page != null) _page.News -= Wake;
        lock (_gate) _asked.Clear();
    }
}
