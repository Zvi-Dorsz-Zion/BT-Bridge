using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// An app on the phone may reach only the folders that the user chose for it ("within", PROTOCOL.md section 4). The phone passes on the
/// path that the app gave, and here it is checked where that path really leads: "..", links and junctions included.
/// </summary>
public static class FolderGuard
{
    /// <summary>The path, in its plain form, when it is one of the folders or under one of them. Otherwise "denied".</summary>
    public static string Check(string path, JsonArray folders)
    {
        try
        {
            var full = Plain(path);
            var real = Real(full, 0);
            foreach (var f in folders)
            {
                var root = Real(Plain(f!.GetValue<string>()), 0);
                if (string.Equals(real, root, StringComparison.OrdinalIgnoreCase)
                    || real.StartsWith(root.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase)) return full;
            }
        }
        catch (Exception ex) when (ex is not RemoteException) { Log.Write("folder of an app: " + ex.Message); }
        throw new RemoteException("denied", "לאפליקציה אין גישה למקום הזה במחשב");
    }

    private static string Plain(string path)
    {
        // Not a device, a volume or another stream of a file: those are other names for things that the check wouldn't recognize.
        if (!Path.IsPathFullyQualified(path) || path.StartsWith(@"\\?\") || path.StartsWith(@"\\.\") || path.StartsWith("//") || path.IndexOf(':', 2) >= 0)
            throw new ArgumentException("path");
        var full = Path.GetFullPath(path);
        if (full.StartsWith(@"\\?\") || full.StartsWith(@"\\.\")) throw new ArgumentException("path");
        return Path.TrimEndingDirectorySeparator(full);
    }

    /// <summary>Follows every link on the way. What doesn't exist yet (a file that is about to be written) stays as it is.</summary>
    private static string Real(string full, int depth)
    {
        if (depth > 16) throw new IOException("too many links");
        var at = Path.GetPathRoot(full)!;
        foreach (var part in full[at.Length..].Split('\\', StringSplitOptions.RemoveEmptyEntries))
        {
            at = Path.Combine(at, part);
            FileAttributes a;
            try { a = File.GetAttributes(at); }
            catch (Exception ex) when (ex is FileNotFoundException or DirectoryNotFoundException) { continue; }
            if ((a & FileAttributes.ReparsePoint) == 0) continue;
            FileSystemInfo link = (a & FileAttributes.Directory) != 0 ? new DirectoryInfo(at) : new FileInfo(at);
            // Null: not a link, for example a file that OneDrive keeps in the cloud.
            if (link.ResolveLinkTarget(false) is { } to) at = Real(Path.TrimEndingDirectorySeparator(Path.GetFullPath(to.FullName)), depth + 1);
        }
        return at;
    }
}
