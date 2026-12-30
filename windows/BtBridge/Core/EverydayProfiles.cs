using System.Diagnostics;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// The profiles of the everyday browsers on this computer (PROTOCOL.md section 4, "browser-profiles"), so that a link from the
/// phone opens in the one the user picks. Not the separate browser: that one has a profile of its own (<see cref="BrowserHost"/>).
/// </summary>
public static class EverydayProfiles
{
    /// <param name="Id">What the phone sends back. It is only looked up in this list, and never becomes a path or a parameter.</param>
    /// <param name="Mail">The account it is signed in to, or empty.</param>
    /// <param name="Dir">The name of its folder, as the browser wants it.</param>
    /// <param name="Used">When it was last used, in the browser's own count (seconds).</param>
    public sealed record Profile(string Id, string Browser, string Name, string Mail, string Exe, string Dir, double Used);

    /// <summary>All of them, the last used first.</summary>
    public static IReadOnlyList<Profile> List()
    {
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var all = new List<Profile>();
        foreach (var (kind, name, data) in new[] { ("chrome", "כרום", @"Google\Chrome\User Data"), ("edge", "אדג'", @"Microsoft\Edge\User Data") })
        {
            // It gives the other one when this one isn't installed.
            if (BrowserHost.FindBrowser(kind) is not { } exe || BrowserHost.KindOf(exe) != kind) continue;
            try { all.AddRange(Read(kind, name, exe, Path.Combine(local, data))); }
            catch (Exception ex) { Log.Write($"profiles of {kind}: {ex.Message}"); }
        }
        return all.OrderByDescending(p => p.Used).ToList();
    }

    /// <summary>The profiles that are listed in the browser's own folder.</summary>
    public static List<Profile> Read(string kind, string browser, string exe, string dataDir)
    {
        var found = new List<Profile>();
        var file = Path.Combine(dataDir, "Local State");
        if (!File.Exists(file)) return found;
        using var s = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        if (JsonNode.Parse(s)?["profile"]?["info_cache"] is not JsonObject cache) return found;
        foreach (var (dir, node) in cache)
        {
            // Guests are gone when their window closes. The folder may have been deleted while the list still has it.
            if (node is not JsonObject o || Flag(o, "is_ephemeral") || !Directory.Exists(Path.Combine(dataDir, dir))) continue;
            var name = Text(o, "name");
            found.Add(new Profile(kind + "|" + dir, browser, name.Length > 0 ? name : dir, Text(o, "user_name"), exe, dir,
                o["active_time"] is JsonValue v && v.TryGetValue<double>(out var t) ? t : 0));
        }
        return found;
    }

    private static string Text(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue<string>(out var s) ? s.Trim() : "";
    private static bool Flag(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue<bool>(out var b) && b;

    public static JsonObject Json(IEnumerable<Profile> list) => new()
    {
        ["ok"] = true,
        ["items"] = new JsonArray(list.Select(p => (JsonNode?)new JsonObject
        {
            ["id"] = p.Id, ["browser"] = p.Browser, ["name"] = p.Name, ["mail"] = p.Mail,
        }).ToArray()),
    };

    /// <summary><paramref name="url"/> was already checked to be of a site (<see cref="OpenHere.Check"/>).</summary>
    public static void Start(Profile p, string url)
    {
        var start = new ProcessStartInfo(p.Exe) { UseShellExecute = false, WorkingDirectory = Path.GetDirectoryName(p.Exe) };
        start.ArgumentList.Add("--profile-directory=" + p.Dir);
        start.ArgumentList.Add(url);
        Process.Start(start)?.Dispose();
    }
}
