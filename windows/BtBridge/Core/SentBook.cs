using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;

namespace BtBridge.Core;

/// <summary>
/// What already went out for the phone's apps (the chat and the mail), by the phone's own name for each message. When the answer got
/// lost, or this program was closed in the middle, the phone asks again, and nothing is sent twice. Kept in a file, without the
/// words of a message, to whom it went or whose account it is.
/// </summary>
public sealed class SentBook
{
    private const int Most = 4000;
    private static readonly TimeSpan Keep = TimeSpan.FromDays(60);
    private static readonly ConcurrentDictionary<string, SentBook> Books = new();

    /// <summary>The book of one service.</summary>
    public static SentBook Of(string service) => Books.GetOrAdd(Path.Combine(Log.Dir, "sent-" + service + ".txt"), f => new SentBook(f));

    private readonly record struct Line(long At, bool Done, string Value);

    private readonly string _file;
    private readonly Dictionary<string, Line> _all = new();
    private readonly ConcurrentDictionary<string, SemaphoreSlim> _busy = new();

    /// <summary>For the tests: a book of its own, read from the file as after the program starts again.</summary>
    public SentBook(string file)
    {
        _file = file;
        int lines = 0;
        try
        {
            if (!File.Exists(file)) return;
            foreach (var s in File.ReadLines(file))
            {
                lines++;
                // The last line may be cut, if the computer went off in the middle.
                var p = s.Split('|');
                if (p.Length != 4 || !long.TryParse(p[1], out var at)) continue;
                if (p[2] == "drop") _all.Remove(p[0]);
                else _all[p[0]] = new Line(at, p[2] == "done", Uri.UnescapeDataString(p[3]));
            }
            long old = Now() - (long)Keep.TotalMilliseconds;
            var stay = _all.Where(x => x.Value.At > old).OrderByDescending(x => x.Value.At).Take(Most).ToList();
            if (lines <= stay.Count * 2 + 100 && stay.Count == _all.Count) return;
            _all = stay.ToDictionary(x => x.Key, x => x.Value);
            File.WriteAllLines(file + ".new", _all.Select(x => Text(x.Key, x.Value.At, x.Value.Done ? "done" : "try", x.Value.Value)));
            File.Move(file + ".new", file, true);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { Log.Write("sent book: " + ex.Message); }
    }

    private static long Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    private static string Text(string k, long at, string what, string value) => $"{k}|{at}|{what}|{Uri.EscapeDataString(value)}";
    private static string Hash(string key) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(key)), 0, 16);

    /// <summary>What was kept with a message that went out, or null when it isn't known to have gone.</summary>
    public string? Done(string key)
    {
        lock (_all) return _all.TryGetValue(Hash(key), out var l) && l.Done ? l.Value : null;
    }

    /// <summary>When sending it began (milliseconds), if it isn't known how that ended. Otherwise 0.</summary>
    public long Tried(string key)
    {
        lock (_all) return _all.TryGetValue(Hash(key), out var l) && !l.Done ? l.At : 0;
    }

    /// <summary>Just before it goes out. The time of the first try stays.</summary>
    public void Begin(string key) { if (Tried(key) == 0) Write(key, "try", ""); }
    public void End(string key, string value) => Write(key, "done", value);
    /// <summary>It is certain that it didn't go.</summary>
    public void Drop(string key) { if (Tried(key) != 0) Write(key, "drop", ""); }

    private void Write(string key, string what, string value)
    {
        lock (_all)
        {
            var k = Hash(key);
            long at = Now();
            if (what == "drop") _all.Remove(k); else _all[k] = new Line(at, what == "done", value);
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(_file)!);
                File.AppendAllText(_file, Text(k, at, what, value) + "\n");
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { Log.Write("sent book: " + ex.Message); }
        }
    }

    /// <summary>
    /// Sends, unless an earlier try did it already. Call it while holding the message (<see cref="HoldAsync"/>), and after
    /// <see cref="Done"/>. All of the functions return the message's own number at Google.
    /// </summary>
    /// <param name="find">Looks whether it did get there, when an earlier try ended without an answer. It gets the time of that try (milliseconds).</param>
    /// <param name="refused">This failure says for certain that the message wasn't taken.</param>
    public string Once(string key, Func<long, string?> find, Func<string> send, Func<Exception, bool> refused)
    {
        if (Tried(key) is > 0 and var since)
        {
            if (find(since) is { } there) { End(key, there); return there; }
            Drop(key);
        }
        Begin(key);
        string id;
        try { id = send(); }
        catch (Exception ex) when (refused(ex)) { Drop(key); throw; }
        End(key, id);
        return id;
    }

    /// <summary>
    /// One at a time for each message: after a break the phone asks again on a new connection, while the old one may still be
    /// waiting for Google. Dispose what is returned.
    /// </summary>
    public async Task<IDisposable> HoldAsync(string key, CancellationToken ct = default)
    {
        var s = _busy.GetOrAdd(Hash(key), _ => new SemaphoreSlim(1));
        await s.WaitAsync(ct).ConfigureAwait(false);
        return new Held(s);
    }

    private sealed class Held(SemaphoreSlim s) : IDisposable
    {
        private SemaphoreSlim? _s = s;
        public void Dispose() => Interlocked.Exchange(ref _s, null)?.Release();
    }
}
