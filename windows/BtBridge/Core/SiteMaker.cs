using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>
/// "An app from a site": the page that makes it is one file (the folder maker/), which does everything in the user's browser and can also
/// be on a site. This only opens it, and first writes in it what the page can't find out by itself: the site's name and picture.
/// </summary>
public static class SiteMaker
{
    private const string Resource = "maker.html", Editor = "edit.html", Start = "<script id=\"start\" type=\"application/json\">{}</script>";
    private const int MostPage = 1024 * 1024, MostPicture = 2 * 1024 * 1024, Good = 144;

    /// <summary>What the page begins with. <see cref="Icon"/>: the picture itself, as an address.</summary>
    public sealed record About(string? Url, string? Name, string? Icon);

    public static bool Available => typeof(SiteMaker).Assembly.GetManifestResourceInfo(Resource) != null;

    /// <summary>An address that was typed, whole. Null when it isn't one.</summary>
    public static string? Address(string typed)
    {
        var t = typed.Trim();
        if (t.Length == 0 || t.Any(char.IsWhiteSpace)) return null;
        if (!t.Contains("://")) t = "https://" + t;
        return Uri.TryCreate(t, UriKind.Absolute, out var u) && u.Scheme is "http" or "https" && u!.Host.Contains('.') && u.UserInfo.Length == 0 ? u.AbsoluteUri : null;
    }

    /// <summary>The page, ready to be opened in the browser. Returns the file.</summary>
    public static string Prepare(About about) => Write("יצירת אפליקציה מאתר.html", Fill(Read(Resource), about));

    /// <summary>The page that changes an app that is already made, so that its internet comes from here (maker/edit.html). It needs nothing from the program.</summary>
    public static bool EditorAvailable => typeof(SiteMaker).Assembly.GetManifestResourceInfo(Editor) != null;
    public static string PrepareEditor() => Write("אפליקציה דרך המחשב.html", Read(Editor));

    private static string Read(string page)
    {
        using var s = typeof(SiteMaker).Assembly.GetManifestResourceStream(page) ?? throw new IOException("חסר בתוכנה: " + page);
        using var r = new StreamReader(s, Encoding.UTF8);
        return r.ReadToEnd();
    }

    private static string Write(string name, string page)
    {
        var file = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BtBridge", name);
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        File.WriteAllText(file, page, new UTF8Encoding(false));
        return file;
    }

    internal static string Fill(string page, About about)
    {
        if (!page.Contains(Start)) throw new IOException("הדף שבתוכנה לא תקין");
        // Whatever the site calls itself, it stays a text: this way of writing leaves no "<" in it.
        var json = JsonSerializer.Serialize(new { url = about.Url, name = about.Name, icon = about.Icon });
        return page.Replace(Start, Start.Replace("{}", json));
    }

    /// <summary>The name and the picture of a site, by its own page. What isn't found is null. Nobody else is asked.</summary>
    public static async Task<About> LookAsync(AppWeb web, string url, CancellationToken ct)
    {
        string? name = null, icon = null;
        try
        {
            var (bytes, at, type) = await Get(web, url, MostPage, whole: false, ct);
            var html = Decode(bytes, type);
            bool moved = Site(at) != Site(url);
            // Sent on to a page for signing in: its name and its picture belong to someone else.
            if (!moved) name = Name(html);
            foreach (var p in moved ? Usual(url) : Pictures(html, at).Concat(Usual(at)).DistinctBy(p => p).Take(5))
            {
                try
                {
                    var (picture, _, kind) = await Get(web, p, MostPicture, whole: true, ct);
                    if (Kind(picture) is not { } k) continue;
                    icon = $"data:{k};base64,{Convert.ToBase64String(picture)}";
                    break;
                }
                catch (Exception ex) when (ex is IOException or RemoteException) { }
            }
        }
        catch (Exception ex) when (ex is IOException or RemoteException) { Log.Write("site maker: " + ex.Message); }
        return new About(url, name, icon);
    }

    private static string Site(string url) => Regex.Replace(new Uri(url).Host, @"^(www|m|mobile)\.", "");

    private static async Task<(byte[] Bytes, string Url, string Type)> Get(AppWeb web, string url, int most, bool whole, CancellationToken ct)
    {
        var headers = new List<KeyValuePair<string, string>>
        {
            new("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"), new("Accept", "*/*"),
        };
        using var a = await web.AskAsync(new WebAsk(new Uri(url), "GET", headers, null, false, null), ct);
        if (a.Status is < 200 or > 299) throw new IOException($"{url}: {a.Status}");
        var all = new MemoryStream();
        var buf = new byte[32 * 1024];
        int n;
        while (all.Length < most && (n = await a.Body.ReadAsync(buf, ct)) > 0) all.Write(buf, 0, n);
        if (whole && all.Length >= most) throw new IOException(url + ": too long");
        return (all.ToArray(), a.Url, a.Headers["Content-Type"]?.ToString() ?? "");
    }

    /// <summary>By the letters that the page says it uses: old Hebrew sites aren't in UTF-8.</summary>
    private static string Decode(byte[] b, string type)
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        var m = Regex.Match(type + " " + Encoding.Latin1.GetString(b, 0, Math.Min(b.Length, 4096)), @"charset\s*=\s*[""']?([\w-]+)", RegexOptions.IgnoreCase);
        try { return (m.Success ? Encoding.GetEncoding(m.Groups[1].Value) : Encoding.UTF8).GetString(b); }
        catch (ArgumentException) { return Encoding.UTF8.GetString(b); }
    }

    private static readonly RegexOptions Loose = RegexOptions.IgnoreCase | RegexOptions.Singleline;

    internal static string? Name(string html)
    {
        // What the site calls itself as an app is shorter than the title of the page.
        var own = Tags(html, "meta").FirstOrDefault(t => t.GetValueOrDefault("name")?.ToLowerInvariant() is "application-name" or "apple-mobile-web-app-title")?.GetValueOrDefault("content");
        var title = own ?? WebUtility.HtmlDecode(Regex.Match(html, @"<title\b[^>]*>(.*?)</title", Loose).Groups[1].Value);
        title = Regex.Replace(title, @"\s+", " ").Trim();
        if (title.Length > 40) title = title[..(title.LastIndexOf(' ', 40) is > 0 and var at ? at : 40)].TrimEnd(' ', '-', '|', ',', ':');
        return title.Length == 0 ? null : title;
    }

    private static IEnumerable<Dictionary<string, string>> Tags(string html, string name)
    {
        foreach (Match t in Regex.Matches(html, $@"<{name}\b(?>[^<>""']+|""[^""]*""|'[^']*')*>", Loose))
        {
            var o = new Dictionary<string, string>();
            foreach (Match a in Regex.Matches(t.Value, @"([a-zA-Z-]+)\s*=\s*(?:""([^""]*)""|'([^']*)'|([^\s""'>]+))"))
                o[a.Groups[1].Value.ToLowerInvariant()] = WebUtility.HtmlDecode(a.Groups[2].Value + a.Groups[3].Value + a.Groups[4].Value).Trim();
            yield return o;
        }
    }

    /// <summary>The pictures that the page names, the best first: the same order as on the phone (SiteIcon.kt), but here a drawing is good too.</summary>
    internal static List<string> Pictures(string html, string page)
    {
        var all = new List<(string Url, int Size)>();
        foreach (var l in Tags(html, "link"))
        {
            var kinds = l.GetValueOrDefault("rel", "").ToLowerInvariant().Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
            bool touch = kinds.Any(k => k.StartsWith("apple-touch-icon"));
            if (!touch && !kinds.Contains("icon") || l.GetValueOrDefault("href", "") is not { Length: > 0 } href) continue;
            if (!Uri.TryCreate(new Uri(page), href, out var u) || u.Scheme is not ("http" or "https")) continue;
            var sizes = Regex.Matches(l.GetValueOrDefault("sizes", ""), @"(\d{1,5})[xX]\d+").Select(m => int.Parse(m.Groups[1].Value)).DefaultIfEmpty(touch ? 180 : 0).Max();
            if (u.AbsolutePath.EndsWith(".svg", StringComparison.OrdinalIgnoreCase)) sizes = 512;
            all.Add((u.AbsoluteUri, sizes));
        }
        return all.OrderBy(p => p.Size >= Good ? p.Size : 1_000_000 - p.Size).Select(p => p.Url).ToList();
    }

    private static IEnumerable<string> Usual(string page) => new[] { "/apple-touch-icon.png", "/favicon.ico" }.Select(p => new Uri(new Uri(page), p).AbsoluteUri);

    /// <summary>By what is in it: sites also answer with a page where there is no picture.</summary>
    internal static string? Kind(byte[] b)
    {
        bool Has(int at, string text) => b.Length >= at + text.Length && Encoding.Latin1.GetString(b, at, text.Length) == text;
        if (Has(1, "PNG\r\n")) return "image/png";
        if (b.Length > 3 && b[0] == 0xff && b[1] == 0xd8) return "image/jpeg";
        if (Has(0, "GIF8")) return "image/gif";
        if (Has(0, "RIFF") && Has(8, "WEBP")) return "image/webp";
        if (Has(0, "\0\0\x01\0")) return "image/x-icon";
        var text = Encoding.UTF8.GetString(b, 0, Math.Min(b.Length, 1024)).TrimStart('\uFEFF', ' ', '\r', '\n', '\t');
        return text.StartsWith("<svg") || (text.StartsWith("<?xml") || text.StartsWith("<!--")) && text.Contains("<svg") ? "image/svg+xml" : null;
    }
}
