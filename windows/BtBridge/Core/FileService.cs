using System.Runtime.InteropServices;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// Writes an incoming DATA…END stream into a file on its own thread, so a slow disk never holds up the link
/// (pings, requests and other streams keep flowing). Up to 64 chunks wait in memory; beyond that the link waits.
/// onEnd and onFail run on the writer thread after everything before them was written and the file was closed.
/// </summary>
public sealed class FileSink : IStreamSink
{
    private readonly FileStream _fs;
    private readonly Action<int>? _progress;
    private readonly Action<JsonObject> _onEnd;
    private readonly Action<string> _onFail;
    private readonly System.Collections.Concurrent.BlockingCollection<object> _q = new(64);
    private volatile Exception? _error;

    private sealed record EndMark(JsonObject End);
    private sealed record FailMark(string Why);

    public FileSink(FileStream fs, Action<int>? progress, Action<JsonObject> onEnd, Action<string> onFail)
    {
        _fs = fs;
        _progress = progress;
        _onEnd = onEnd;
        _onFail = onFail;
        new Thread(Run) { IsBackground = true, Name = "file-writer" }.Start();
    }

    public void OnData(ReadOnlySpan<byte> data)
    {
        if (_error is { } e) throw e;
        Put(data.ToArray());
    }

    public void OnEnd(JsonObject end) => Put(new EndMark(end));
    public void OnFail(string why) => Put(new FailMark(why));

    /// <summary>After the end or a failure nothing more is accepted (a late record is dropped instead of waiting forever).</summary>
    private void Put(object item)
    {
        try { _q.Add(item); } catch (InvalidOperationException) { }
    }

    private void Run()
    {
        foreach (var item in _q.GetConsumingEnumerable())
        {
            switch (item)
            {
                case byte[] b:
                    if (_error != null) continue;
                    try { _fs.Write(b); _progress?.Invoke(b.Length); }
                    catch (Exception ex) { _error = ex; }
                    break;
                case EndMark m:
                    _q.CompleteAdding();
                    Finish();
                    try
                    {
                        if (_error != null) _onFail(Heb.Of(_error));
                        else _onEnd(m.End);
                    }
                    catch (Exception ex) { Log.Write("file sink end: " + ex.Message); }
                    return;
                case FailMark f:
                    _q.CompleteAdding();
                    Finish();
                    try { _onFail(f.Why); } catch (Exception ex) { Log.Write("file sink fail: " + ex.Message); }
                    return;
            }
        }
    }

    private void Finish()
    {
        try { _fs.Dispose(); } catch (Exception ex) { _error ??= ex; }
    }

    /// <summary>A failure the user asked for (cancel). Anything else (a dropped connection) keeps the partial file for resuming.</summary>
    public static bool IsCancel(string why) => why.StartsWith("בוטל");
}

/// <summary>Serves this computer's files to the other device (PROTOCOL.md section 4).</summary>
/// <param name="onReceiving">
/// A file that the other device sends here is starting to arrive, to this path and of this size: gives the line that shows it.
/// The same line again when the rest of an interrupted one comes.
/// </param>
public sealed class FileService(Func<string> deviceName, Func<string> inboxDir, Action<Session, string>? onReceived = null,
    Func<Session, string, long, Transfer?>? onReceiving = null)
{
    // ---------------------------------------------------------------- the lines of files that arrive

    /// <summary>
    /// Files that the user stopped here while they were arriving. The sender takes that for a dropped link and tries again by
    /// itself, so its next try is refused (PROTOCOL.md section 4, "write"). Over the cable that try looks like a new file.
    /// </summary>
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, (long At, bool Cable)> _stopped = new();

    private static string StopKey(Session s, JsonObject req) => $"{s.PeerFp}|{Str(req, "path")}|{req["size"]?.GetValue<long>() ?? -1}";

    private void RefuseStopped(Session s, JsonObject req)
    {
        if (!_stopped.TryRemove(StopKey(s, req), out var st)) return;
        if (req["resume"]?.GetValue<bool>() == true || (st.Cable && Environment.TickCount64 - st.At < 60_000))
            throw new RemoteException("cancelled", "בוטל במכשיר השני");
    }

    private Transfer? BeginLine(Session s, uint id, JsonObject req, string path, long have, bool cable)
    {
        if (req["inbox"]?.GetValue<bool>() != true) return null;
        long size = req["size"]?.GetValue<long>() ?? 0;
        if (onReceiving?.Invoke(s, path, size) is not { } t) return null;
        t.Total = size;
        t.SetDone(have);
        t.LinkKind = cable ? "כבל" : s.DataLink.Kind;
        t.Status = "מעביר…";
        var key = StopKey(s, req);
        t.Cts.Token.Register(() =>
        {
            _stopped[key] = (Environment.TickCount64, cable);
            // Not on the window's thread: it waits for what is still being written.
            _ = Task.Run(() => s.Cancel(id));
        });
        return t;
    }

    private static void EndLine(Transfer? t)
    {
        if (t == null) return;
        t.SetDone(t.Total);
        t.Tick();
        t.Completed = true;
        t.Status = t.DoneStatus;
        t.Active = false;
    }

    private static void FailLine(Transfer? t, string why)
    {
        if (t == null) return;
        t.Status = t.Cts.IsCancellationRequested ? "בוטל"
            : FileSink.IsCancel(why) ? "בוטל במכשיר השני"
            : why is "החיבור נותק" or "החיבור נסגר" or "ההעברה נתקעה" ? "נקטע. ימשיך כשהמכשיר יתחבר שוב."
            : "שגיאה: " + why;
        t.Active = false;
    }

    private const int Page = 1000;

    public async Task<JsonObject?> HandleAsync(Session s, uint id, JsonObject req)
    {
        var op = req["op"]?.GetValue<string>();
        if (req["within"] is JsonArray folders)
        {
            // For an app on the phone, which was given only these folders. It can't delete, rename or replace.
            if (op is not ("list" or "read" or "write") || req["inbox"]?.GetValue<bool>() == true || req["overwrite"]?.GetValue<bool>() == true)
                throw new RemoteException("denied", "אפליקציה לא יכולה לעשות את זה במחשב");
            req["path"] = FolderGuard.Check(Str(req, "path"), folders);
        }
        switch (op)
        {
            case "info":
                return new JsonObject
                {
                    ["name"] = deviceName(),
                    ["os"] = "windows",
                    ["sep"] = "\\",
                    ["home"] = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
                };
            case "list":
                return List(Str(req, "path"), req["offset"]?.GetValue<int>() ?? 0);
            case "mkdir":
            {
                var p = Str(req, "path");
                if (Exists(p)) throw new RemoteException("exists", "כבר קיים: " + p);
                Directory.CreateDirectory(p);
                return Ok();
            }
            case "rename":
            {
                var from = Str(req, "from");
                var to = Str(req, "to");
                // Only capital/small letters change (a.txt → A.txt): Windows sees the same name, so "exists" is wrong.
                bool caseOnly = from != to && string.Equals(from, to, StringComparison.OrdinalIgnoreCase);
                if (!caseOnly && Exists(to)) throw new RemoteException("exists", "כבר קיים: " + to);
                if (Directory.Exists(from))
                {
                    if (caseOnly)
                    {
                        var tmp = from.TrimEnd('\\') + ".btrename";
                        Directory.Move(from, tmp);
                        Directory.Move(tmp, to);
                    }
                    else Directory.Move(from, to);
                }
                else File.Move(from, to);
                return Ok();
            }
            case "delete":
            {
                var paths = req["paths"]!.AsArray().Select(n => n!.GetValue<string>()).Where(Exists).ToList();
                if (req["moved"]?.GetValue<bool>() == true) return DeleteMoved(paths);
                // USB sticks and network drives have no recycle bin: there Windows deletes for good.
                bool recycled = paths.All(HasRecycleBin);
                if (paths.Count > 0) Recycle(paths);
                var left = paths.Where(Exists).ToList();
                if (left.Count > 0) throw new RemoteException("io", "לא נמחק: " + string.Join(", ", left.Select(Path.GetFileName)));
                return new JsonObject { ["ok"] = true, ["recycled"] = recycled };
            }
            case "read":
                return await ReadAsync(s, id, req);
            case "write":
                return Write(s, id, req);
            case "usb":
            {
                // The phone is on a cable and asks whether it is plugged into this computer (PROTOCOL.md section 10).
                await s.UsbGate.WaitAsync();
                try { s.Usb ??= await UsbPhone.FindAsync(Str(req, "dir"), Str(req, "mark")); }
                finally { s.UsbGate.Release(); }
                return new JsonObject { ["ok"] = true, ["found"] = s.Usb != null };
            }
            case "search":
                return await Task.Run(() => Search(Str(req, "path"), Str(req, "q"), req["max"]?.GetValue<int>() ?? 500));
            default:
                throw new RemoteException("unknown", "פעולה לא מוכרת: " + op);
        }
    }

    private static JsonObject Ok() => new() { ["ok"] = true };

    /// <summary>
    /// PROTOCOL.md section 4, "delete" with "moved": the other side copied these and wants them gone from here. Careful on
    /// purpose, since nobody is asked again: only on a drive with a recycle bin, and a folder goes only when no file is
    /// left in it (hidden files aren't listed, so the other side doesn't know that it didn't get them).
    /// </summary>
    private static JsonObject DeleteMoved(List<string> paths)
    {
        if (!paths.All(HasRecycleBin)) throw new RemoteException("norecycle", "בכונן הזה אין סל מיחזור");
        var files = paths.Where(File.Exists).ToList();
        if (files.Count > 0) Recycle(files);
        var stuck = files.Where(File.Exists).ToList();
        if (stuck.Count > 0) throw new RemoteException("io", "הקובץ פתוח או מוגן: " + string.Join(", ", stuck.Take(3).Select(Path.GetFileName)));
        var dirs = paths.Where(Directory.Exists).ToList();
        var empty = dirs.Where(NoFilesIn).ToList();
        if (empty.Count > 0) Recycle(empty);
        return new JsonObject { ["ok"] = true, ["recycled"] = true, ["left"] = dirs.Any(Directory.Exists) };
    }

    private static bool NoFilesIn(string dir)
    {
        try
        {
            // Everything counts, also hidden files and links; a folder that can't be read is not empty.
            foreach (var e in new DirectoryInfo(dir).EnumerateFileSystemInfos("*", new EnumerationOptions { AttributesToSkip = 0, IgnoreInaccessible = false }))
                if (e is not DirectoryInfo || (e.Attributes & FileAttributes.ReparsePoint) != 0 || !NoFilesIn(e.FullName)) return false;
            return true;
        }
        catch (Exception ex) { Log.Write("moved folder: " + ex.Message); return false; }
    }

    private static bool HasRecycleBin(string path)
    {
        try
        {
            var root = Path.GetPathRoot(path);
            return !string.IsNullOrEmpty(root) && !root.StartsWith(@"\\") && new DriveInfo(root).DriveType == DriveType.Fixed;
        }
        catch { return false; }
    }

    /// <summary>Partial uploads being written now, so a resumed upload can take its file from the attempt that was cut off.</summary>
    private static readonly System.Collections.Concurrent.ConcurrentDictionary<string, FileSink> OpenParts =
        new(StringComparer.OrdinalIgnoreCase);

    /// <summary>
    /// Opens the partial file of an upload. When an attempt that was cut off still holds it (this side notices a dead
    /// Wi-Fi link later than the other side), that attempt is ended first and the file is tried again for a few seconds.
    /// </summary>
    private static FileStream OpenPart(string part, bool resume)
    {
        if (OpenParts.TryRemove(part, out var old)) old.OnFail("הועבר להמשך בחיבור חדש");
        for (int i = 0; ; i++)
        {
            try { return new FileStream(part, resume ? FileMode.Append : FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20); }
            catch (IOException) when (i < 30 && File.Exists(part)) { Thread.Sleep(100); }
        }
    }

    private static string Str(JsonObject o, string key) =>
        o[key]?.GetValue<string>() ?? throw new RemoteException("bad", "חסר שדה: " + key);

    private static bool Exists(string p) => File.Exists(p) || Directory.Exists(p);

    private static long Ms(DateTime utc) => new DateTimeOffset(utc, TimeSpan.Zero).ToUnixTimeMilliseconds();

    // ---------------------------------------------------------------- search

    /// <summary>
    /// PROTOCOL.md section 4, "search": names containing <paramref name="q"/> (any case) under a folder and all its subfolders.
    /// Hidden and system folders are skipped. Stops at <paramref name="max"/> results or after 20 seconds ("more": true).
    /// </summary>
    public static JsonObject Search(string path, string q, int max)
    {
        q = q.Trim();
        if (q.Length == 0) throw new RemoteException("bad", "הזן מה לחפש");
        var root = path.Length == 0 ? Environment.GetFolderPath(Environment.SpecialFolder.UserProfile) : path;
        if (!Directory.Exists(root)) throw new RemoteException("notfound", "התיקייה לא קיימת: " + root);
        max = Math.Clamp(max, 1, 2000);
        var st = new SearchState { Until = Environment.TickCount64 + 20_000 };
        st.Dirs.Enqueue(root);
        var opts = new EnumerationOptions
        {
            IgnoreInaccessible = true,
            AttributesToSkip = FileAttributes.Hidden | FileAttributes.System,
        };
        // Several threads read folders at the same time (much faster on a disk with many small folders).
        // Names are compared while a folder is read, and only matches become objects.
        void Worker()
        {
            while (!st.Stop)
            {
                // Counted as busy before taking a folder, so "queue empty and nobody busy" really means done.
                Interlocked.Increment(ref st.Busy);
                if (!st.Dirs.TryDequeue(out var dir))
                {
                    if (Interlocked.Decrement(ref st.Busy) == 0 && st.Dirs.IsEmpty) return;
                    Thread.Sleep(1);
                    continue;
                }
                try
                {
                    var entries = new System.IO.Enumeration.FileSystemEnumerable<bool>(dir,
                        (ref System.IO.Enumeration.FileSystemEntry e) =>
                        {
                            // Junctions and links are not followed: they lead to folders seen elsewhere, or in circles.
                            if (e.IsDirectory && (e.Attributes & FileAttributes.ReparsePoint) == 0) st.Dirs.Enqueue(e.ToFullPath());
                            if (!e.FileName.Contains(q, StringComparison.OrdinalIgnoreCase)) return false;
                            if (Interlocked.Increment(ref st.Count) > max) { st.Stop = st.More = true; return false; }
                            st.Found.Enqueue(new JsonObject
                            {
                                ["n"] = e.FileName.ToString(),
                                ["p"] = e.ToFullPath(),
                                ["d"] = e.IsDirectory,
                                ["s"] = e.IsDirectory ? 0 : e.Length,
                                ["m"] = Ms(e.LastWriteTimeUtc.UtcDateTime),
                            });
                            return true;
                        }, opts);
                    foreach (var _ in entries)
                        if (st.Stop) break;
                    if (Environment.TickCount64 > st.Until) st.Stop = st.More = true;
                }
                catch (Exception) { /* a folder that can't be read is skipped */ }
                finally { Interlocked.Decrement(ref st.Busy); }
            }
        }
        var workers = Enumerable.Range(0, Math.Clamp(Environment.ProcessorCount, 2, 8))
            .Select(_ => Task.Factory.StartNew(Worker, TaskCreationOptions.LongRunning)).ToArray();
        Task.WaitAll(workers);
        // Nearer results first: by how deep they are, then by name.
        var items = new JsonArray();
        foreach (var o in st.Found.OrderBy(o => o["p"]!.GetValue<string>().Count(c => c == '\\'))
                     .ThenBy(o => o["n"]!.GetValue<string>(), StringComparer.CurrentCultureIgnoreCase))
            items.Add(o);
        return new JsonObject { ["items"] = items, ["more"] = st.More, ["root"] = root };
    }

    private sealed class SearchState
    {
        public readonly System.Collections.Concurrent.ConcurrentQueue<string> Dirs = new();
        public readonly System.Collections.Concurrent.ConcurrentQueue<JsonObject> Found = new();
        public volatile bool Stop, More;
        public int Busy, Count;
        public long Until;
    }

    // ---------------------------------------------------------------- list

    private static JsonObject List(string path, int offset)
    {
        var items = new JsonArray();
        if (path.Length == 0)
        {
            var home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            foreach (var (name, dir) in new[]
            {
                ("שולחן העבודה", Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)),
                ("מסמכים", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments)),
                ("הורדות", Path.Combine(home, "Downloads")),
                ("תמונות", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures)),
                ("סרטונים", Environment.GetFolderPath(Environment.SpecialFolder.MyVideos)),
            })
            {
                if (Directory.Exists(dir)) items.Add(new JsonObject { ["n"] = name, ["p"] = dir, ["d"] = true, ["s"] = 0, ["m"] = 0 });
            }
            foreach (var d in DriveInfo.GetDrives())
            {
                try
                {
                    if (!d.IsReady) continue;
                    var label = string.IsNullOrWhiteSpace(d.VolumeLabel) ? "כונן" : d.VolumeLabel;
                    items.Add(new JsonObject
                    {
                        ["n"] = $"{label} ({d.Name.TrimEnd('\\')})",
                        ["p"] = d.RootDirectory.FullName,
                        ["d"] = true,
                        ["s"] = d.TotalSize,
                        ["free"] = d.AvailableFreeSpace,
                        ["m"] = 0,
                    });
                }
                catch { }
            }
            return new JsonObject { ["items"] = items, ["parent"] = null, ["more"] = false };
        }

        var di = new DirectoryInfo(path);
        if (!di.Exists) throw new RemoteException("notfound", "התיקייה לא קיימת: " + path);
        var opts = new EnumerationOptions { IgnoreInaccessible = true, RecurseSubdirectories = false };
        var all = di.EnumerateFileSystemInfos("*", opts)
            .OrderBy(f => f is FileInfo)
            .ThenBy(f => f.Name, StringComparer.CurrentCultureIgnoreCase)
            .Skip(offset).Take(Page + 1).ToList();
        foreach (var f in all.Take(Page))
        {
            items.Add(new JsonObject
            {
                ["n"] = f.Name,
                ["p"] = f.FullName,
                ["d"] = f is DirectoryInfo,
                ["s"] = f is FileInfo fi ? fi.Length : 0,
                ["m"] = Ms(f.LastWriteTimeUtc),
            });
        }
        var parent = di.Parent?.FullName ?? "";
        return new JsonObject { ["items"] = items, ["parent"] = parent, ["more"] = all.Count > Page };
    }

    // ---------------------------------------------------------------- read / write

    private async Task<JsonObject?> ReadAsync(Session s, uint id, JsonObject req)
    {
        var path = Str(req, "path");
        if (Directory.Exists(path)) throw new RemoteException("isdir", "זו תיקייה: " + path);
        var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete, 1 << 16, true);
        await using (fs)
        {
            if (req["usb"]?.GetValue<bool>() == true) { await ReadUsbAsync(s, id, fs, path); return null; }
            var offset = req["offset"]?.GetValue<long>() ?? 0;
            // Only a part of it ("files"): the phone asks for more as an app there reads on. 0: only the size and the date.
            var len = req["len"]?.GetValue<long>() ?? long.MaxValue;
            if (offset < 0 || len < 0) throw new RemoteException("bad", "חלק לא תקין של קובץ");
            if (offset > 0) fs.Seek(offset, SeekOrigin.Begin);
            s.Reply(id, new JsonObject { ["ok"] = true, ["size"] = fs.Length, ["m"] = Ms(File.GetLastWriteTimeUtc(path)) });
            await s.StreamOutAsync(id, fs, null, CancellationToken.None, len);
        }
        return null;
    }

    private static UsbPhone Cable(Session s) => s.Usb ?? throw new RemoteException("usb", "הטלפון לא מחובר למחשב בכבל");

    /// <summary>"read" with "usb" (PROTOCOL.md section 10): the file is written into the phone's transfer folder.</summary>
    private static async Task ReadUsbAsync(Session s, uint id, FileStream fs, string path)
    {
        var phone = Cable(s);
        long size = fs.Length;
        using var stop = new CancellationTokenSource();
        s.ExpectCancel(id, () => { try { stop.Cancel(); } catch (ObjectDisposedException) { } });
        try
        {
            s.Reply(id, new JsonObject { ["ok"] = true, ["size"] = size, ["m"] = Ms(File.GetLastWriteTimeUtc(path)), ["usb"] = true });
            JsonObject end;
            try
            {
                var name = UsbPhone.NewName();
                await phone.PushAsync(fs, size, name, s.UsbReporter(id), stop.Token);
                end = new JsonObject { ["ok"] = true, ["usb"] = name };
            }
            catch (OperationCanceledException) { end = new JsonObject { ["err"] = "cancelled" }; }
            catch (Exception ex)
            {
                Log.Write("usb, to the phone: " + ex.Message);
                s.DropUsb();
                end = new JsonObject { ["err"] = Heb.Of(ex) };
            }
            try { s.SendEnd(id, end); } catch { }
        }
        finally { s.ForgetCancel(id); }
    }

    /// <summary>"write" with "usb": the phone puts the file in its transfer folder, and says when it can be taken from there.</summary>
    private JsonObject WriteUsb(Session s, uint id, JsonObject req, string path, bool overwrite, bool inbox, long size, long mtime, bool resume)
    {
        var phone = Cable(s);
        var line = BeginLine(s, id, req, path, 0, cable: true);
        var stop = new CancellationTokenSource();
        s.ExpectCancel(id, stop.Cancel);
        async Task Take(string name)
        {
            var part = path + ".btusb";
            try
            {
                var tell = s.UsbReporter(id);
                await phone.PullAsync(name, size, part, n => { tell(n); line?.Add(n); }, stop.Token);
                File.Move(part, path, overwrite);
                if (mtime > 0) File.SetLastWriteTimeUtc(path, DateTimeOffset.FromUnixTimeMilliseconds(mtime).UtcDateTime);
                // What an earlier try of the same file brought over the air isn't needed any more.
                if (resume) { TryDelete(path + ".btpart"); TryDelete(path + ".btpart.info"); }
                EndLine(line);
                s.SendDone(id, new JsonObject { ["ok"] = true, ["path"] = path });
                if (inbox) onReceived?.Invoke(s, path);
            }
            catch (Exception ex)
            {
                TryDelete(part);
                if (line is { Completed: false }) FailLine(line, s.Closed ? "החיבור נסגר" : Heb.Of(ex));
                bool cancelled = stop.IsCancellationRequested;
                if (!cancelled) { Log.Write("usb, from the phone: " + ex.Message); s.DropUsb(); }
                try { s.SendDone(id, new JsonObject { ["err"] = cancelled ? "cancelled" : "usb", ["msg"] = cancelled ? "בוטל" : Heb.Of(ex) }); } catch { }
            }
            finally { s.ForgetCancel(id); }
        }
        s.ExpectStream(id, new UsbSink(name => _ = Task.Run(() => Take(name)), why =>
        {
            s.ForgetCancel(id);
            FailLine(line, why);
            try { s.SendDone(id, new JsonObject { ["err"] = "cancelled", ["msg"] = why }); } catch { }
        }));
        return new JsonObject { ["ok"] = true, ["path"] = path, ["have"] = 0, ["usb"] = true };
    }

    private JsonObject Write(Session s, uint id, JsonObject req)
    {
        var path = Str(req, "path");
        bool inbox = req["inbox"]?.GetValue<bool>() == true;
        if (inbox)
        {
            RefuseStopped(s, req);
            // "Send to device": a relative name inside this side's downloads folder, never outside it.
            var parts = path.Split('/', '\\').Where(p => p.Length > 0).ToArray();
            if (parts.Length == 0 || parts.Any(p => p is "." or ".." || p.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0))
                throw new RemoteException("bad", "שם קובץ לא תקין: " + path);
            path = Path.Combine(new[] { inboxDir() }.Concat(parts).ToArray());
        }
        bool overwrite = req["overwrite"]?.GetValue<bool>() == true;
        if (Exists(path) && !overwrite) path = UniquePath(path);
        if (Directory.Exists(path)) throw new RemoteException("exists", "קיימת תיקייה בשם הזה: " + path);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        if (req["usb"]?.GetValue<bool>() == true)
            return WriteUsb(s, id, req, path, overwrite, inbox, req["size"]!.GetValue<long>(), req["mtime"]?.GetValue<long>() ?? 0,
                req["resume"]?.GetValue<bool>() == true);
        var part = path + ".btpart";
        // Resume (PROTOCOL.md section 4): the target name is chosen the same way again, so an interrupted
        // upload finds its own partial file and only the rest is sent.
        long have = 0;
        var mtime = req["mtime"]?.GetValue<long>() ?? 0;
        // Which file the partial one came from (size and date), next to it: a partial file of a different file
        // with the same name is started over instead of being continued with the wrong contents.
        var info = part + ".info";
        var source = $"{req["size"]?.GetValue<long>() ?? -1}|{mtime}";
        bool resume = req["resume"]?.GetValue<bool>() == true && File.Exists(part);
        if (resume && File.Exists(info))
        {
            try { resume = File.ReadAllText(info) == source; } catch { resume = false; }
        }
        var fs = OpenPart(part, resume);
        if (resume) have = fs.Length;
        else
        {
            try
            {
                TryDelete(info); // a hidden file can't be written over
                File.WriteAllText(info, source);
                File.SetAttributes(info, FileAttributes.Hidden);
            }
            catch (Exception ex) { Log.Write("part info: " + ex.Message); }
        }
        var line = BeginLine(s, id, req, path, have, cable: false);
        FileSink sink = null!;
        sink = new FileSink(fs, line == null ? null : line.Add,
            _ =>
            {
                OpenParts.TryRemove(new KeyValuePair<string, FileSink>(part, sink));
                TryDelete(info);
                try
                {
                    File.Move(part, path, overwrite);
                    if (mtime > 0) File.SetLastWriteTimeUtc(path, DateTimeOffset.FromUnixTimeMilliseconds(mtime).UtcDateTime);
                    EndLine(line);
                    s.SendDone(id, new JsonObject { ["ok"] = true, ["path"] = path });
                    if (inbox) onReceived?.Invoke(s, path);
                }
                catch (Exception ex)
                {
                    TryDelete(part);
                    if (line is { Completed: false }) FailLine(line, Heb.Of(ex));
                    try { s.SendDone(id, new JsonObject { ["err"] = "io", ["msg"] = Heb.Of(ex) }); } catch { }
                }
            },
            why =>
            {
                OpenParts.TryRemove(new KeyValuePair<string, FileSink>(part, sink));
                if (FileSink.IsCancel(why)) { TryDelete(part); TryDelete(info); }
                FailLine(line, why);
                try { s.SendDone(id, new JsonObject { ["err"] = "cancelled", ["msg"] = why }); } catch { }
            });
        OpenParts[part] = sink;
        s.ExpectStream(id, sink);
        return new JsonObject { ["ok"] = true, ["path"] = path, ["have"] = have };
    }

    public static string UniquePath(string path)
    {
        if (!Exists(path)) return path;
        var dir = Path.GetDirectoryName(path)!;
        var name = Path.GetFileNameWithoutExtension(path);
        var ext = Path.GetExtension(path);
        for (int i = 1; ; i++)
        {
            var p = Path.Combine(dir, $"{name} ({i}){ext}");
            if (!Exists(p)) return p;
        }
    }

    private static void TryDelete(string p)
    {
        try { File.Delete(p); } catch { }
    }

    // ---------------------------------------------------------------- recycle bin

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct SHFILEOPSTRUCT
    {
        public IntPtr hwnd;
        public uint wFunc;
        public string pFrom;
        public string? pTo;
        public ushort fFlags;
        public bool fAnyOperationsAborted;
        public IntPtr hNameMappings;
        public string? lpszProgressTitle;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHFileOperation(ref SHFILEOPSTRUCT op);

    private static void Recycle(IEnumerable<string> paths)
    {
        const uint FO_DELETE = 3;
        const ushort FOF_SILENT = 0x4, FOF_NOCONFIRMATION = 0x10, FOF_ALLOWUNDO = 0x40, FOF_NOERRORUI = 0x400;
        var op = new SHFILEOPSTRUCT
        {
            wFunc = FO_DELETE,
            pFrom = string.Join("\0", paths) + "\0\0",
            fFlags = FOF_SILENT | FOF_NOCONFIRMATION | FOF_ALLOWUNDO | FOF_NOERRORUI,
        };
        SHFileOperation(ref op);
    }
}
