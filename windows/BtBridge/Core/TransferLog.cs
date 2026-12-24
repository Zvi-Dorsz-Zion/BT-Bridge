using System.Text.Json;

namespace BtBridge.Core;

/// <summary>
/// What it takes to run a transfer again after the program was closed: the path on the other device, and the size and date (ms)
/// of the file it came from. The path here is <see cref="Transfer.LocalPath"/>.
/// </summary>
public sealed record TransferJob(string Remote, long Size, long Mtime, bool Inbox = false);

/// <summary>One line of the list of transfers, as it is kept in the file.</summary>
public sealed class SavedTransfer
{
    public string Name { get; set; } = "";
    public bool Upload { get; set; }
    public string PeerFp { get; set; } = "";
    public string? LocalPath { get; set; }
    public long Total { get; set; }
    public long Done { get; set; }
    public string Status { get; set; } = "";
    public bool Completed { get; set; }
    /// <summary>It was waiting, running or interrupted.</summary>
    public bool Unfinished { get; set; }
    /// <summary>It started, so there may be a partial file to go on from.</summary>
    public bool Started { get; set; }
    public DateTime At { get; set; }
    public TransferJob? Job { get; set; }
    /// <summary>The other device sent it here.</summary>
    public bool Incoming { get; set; }
}

/// <summary>Keeps the list of transfers in a small file, so it is still there after the program was closed.</summary>
public static class TransferLog
{
    /// <summary>How many finished ones are kept, and how many of those that still have to be done.</summary>
    private const int Keep = 200, KeepUnfinished = 1000;
    private static readonly object Gate = new();
    private static string FilePath => Path.Combine(Log.Dir, "transfers.json");

    /// <summary>The newest ones of <paramref name="list"/>, which is in the order of the window: newest first.</summary>
    public static List<SavedTransfer> Snapshot(IEnumerable<Transfer> list)
    {
        var res = new List<SavedTransfer>();
        int finished = 0, waiting = 0;
        foreach (var t in list)
        {
            bool unfinished = t.Active || t.Interrupted;
            if (unfinished ? waiting++ >= KeepUnfinished : finished++ >= Keep) continue;
            res.Add(new SavedTransfer
            {
                Name = t.Name, Upload = t.Upload, PeerFp = t.PeerFp, LocalPath = t.LocalPath, Total = t.Total, Done = t.Done,
                Status = t.Status, Completed = t.Completed, Unfinished = unfinished, Started = t.Attempts > 0, At = t.At, Job = t.Job, Incoming = t.Incoming,
            });
        }
        return res;
    }

    public static void Save(List<SavedTransfer> list)
    {
        try
        {
            lock (Gate)
            {
                Directory.CreateDirectory(Log.Dir);
                // To another file first: closing the computer in the middle must not leave half a list.
                var tmp = FilePath + ".tmp";
                File.WriteAllText(tmp, JsonSerializer.Serialize(list));
                File.Move(tmp, FilePath, true);
            }
        }
        catch (Exception ex) { Log.Write("transfers not saved: " + ex.Message); }
    }

    public static List<SavedTransfer> Load()
    {
        try
        {
            lock (Gate)
                return File.Exists(FilePath) ? JsonSerializer.Deserialize<List<SavedTransfer>>(File.ReadAllText(FilePath)) ?? new() : new();
        }
        catch (Exception ex) { Log.Write("transfers not loaded: " + ex.Message); return new(); }
    }
}
