using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// Opens a file, a folder or a link on this computer because the other device asked for it (PROTOCOL.md section 4, "open"): in the
/// program that usually opens it, as a double click does.
/// </summary>
public static class OpenHere
{
    /// <summary>Opening one of these runs what is in it, so the user is asked first. What Windows itself lists as programs is added.</summary>
    private static readonly HashSet<string> Programs = new(
        (".exe .com .scr .pif .cpl .bat .cmd .ps1 .psm1 .psd1 .vbs .vbe .vb .js .jse .wsf .wsh .wsc .sct .hta .msi .msp .mst .msix .msixbundle .appx " +
         ".appxbundle .appinstaller .application .appref-ms .gadget .lnk .url .website .reg .inf .scf .msc .jar .jnlp .py .pyw .pyz .chm .hlp .xll " +
         ".settingcontent-ms .library-ms .search-ms .diagcab .diagpkg .rdp .ahk .au3 .sh")
        .Split(' ').Concat((Environment.GetEnvironmentVariable("PATHEXT") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries)),
        StringComparer.OrdinalIgnoreCase);

    public static bool RunsCode(string file)
    {
        var ext = Path.GetExtension(file);
        // Windows may take "name" for the program "name.exe" that stands next to it.
        return ext.Length > 1 ? Programs.Contains(ext) : Programs.Any(p => File.Exists(file + p));
    }

    /// <summary>What to open, and its name for the user. Throws when it can't be, or when the user has to agree first ("runs").</summary>
    public static (string Target, string Name) Check(JsonObject req)
    {
        if (req["url"]?.GetValue<string>() is { } url)
        {
            if (url.Length > 4000 || !Uri.TryCreate(url, UriKind.Absolute, out var u) || u.Scheme is not ("http" or "https"))
                throw new RemoteException("bad", "זה לא קישור לאתר");
            return (u.AbsoluteUri, u.Host);
        }
        var path = req["path"]?.GetValue<string>() ?? "";
        if (!Path.IsPathFullyQualified(path)) throw new RemoteException("bad", "חסר שדה: path");
        // The path as Windows itself sees it: without dots and spaces at its end, that could hide what kind of file it is.
        path = Path.GetFullPath(path);
        if (Directory.Exists(path))
            // With the slash it can only be the folder, and not a program of the same name.
            return (Path.EndsInDirectorySeparator(path) ? path : path + Path.DirectorySeparatorChar, Path.GetFileName(path) is { Length: > 0 } n ? n : path);
        if (!File.Exists(path)) throw new RemoteException("notfound", "הקובץ או התיקייה לא נמצאו");
        if (RunsCode(path) && req["run"]?.GetValue<bool>() != true)
            throw new RemoteException("runs", "הקובץ הזה מפעיל תוכנה במחשב");
        return (path, Path.GetFileName(path));
    }

    public static void Start(string target) =>
        Process.Start(new ProcessStartInfo(target) { UseShellExecute = true, WorkingDirectory = File.Exists(target) ? Path.GetDirectoryName(target) : "" })?.Dispose();

    /// <summary>Windows may ask something on its screen first. The other device doesn't wait for that answer for long.</summary>
    public static async Task StartAsync(Action<string> start, string target)
    {
        var work = Task.Run(() =>
        {
            try { start(target); }
            catch (Exception ex)
            {
                Log.Write("open: " + ex.Message);
                throw (ex as Win32Exception)?.NativeErrorCode switch
                {
                    1223 => new RemoteException("cancelled", "הפתיחה בוטלה במחשב"),
                    1155 => new RemoteException("unsupported", "אין במחשב תוכנה שפותחת קבצים כאלה"),
                    _ => new RemoteException("io", target.StartsWith("http", StringComparison.Ordinal) ? "הקישור לא נפתח במחשב" : "הקובץ לא נפתח במחשב"),
                };
            }
        });
        if (await Task.WhenAny(work, Task.Delay(5000)).ConfigureAwait(false) == work) await work.ConfigureAwait(false);
        else _ = work.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
    }
}
