using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using BtBridge.Core;

/// <summary>
/// "makertest [address]": what the program finds out about a site before it opens the page that makes an app of it (SiteMaker), on a small
/// site of its own. With an address it also looks at that one.
/// </summary>
static class MakerTests
{
    public static async Task<int> Run(string address)
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-maker-test");
        Directory.CreateDirectory(Log.Dir);

        Check("address", SiteMaker.Address(" example.com ") == "https://example.com/" && SiteMaker.Address("http://a.co.il/x") == "http://a.co.il/x"
            && new[] { "", "a b.com", "javascript:alert(1)", "file:///c:/x.y", "localhost", "https://u:p@a.com" }.All(x => SiteMaker.Address(x) == null));
        Check("name", SiteMaker.Name("<title>\n אתר &amp; עוד </title>") == "אתר & עוד" && SiteMaker.Name("<title>ארוך</title><meta content='קצר' name=application-name>") == "קצר"
            && SiteMaker.Name("<p>") == null && SiteMaker.Name("<title>" + string.Concat(Enumerable.Repeat("מילה ", 30)) + "</title>")!.Length <= 40);
        var pictures = SiteMaker.Pictures("<link rel=icon href=/f.ico><link rel='icon' sizes='512x512' href='a/512.png'><link rel=apple-touch-icon href=t.png><link rel=stylesheet href=x.css><link rel=icon href='data:image/png;base64,AA'>", "https://a.com/b/c");
        Check("pictures", string.Join(" ", pictures) == "https://a.com/b/t.png https://a.com/b/a/512.png https://a.com/f.ico", string.Join(" ", pictures));
        Check("kind", SiteMaker.Kind(Encoding.UTF8.GetBytes("<html>")) == null && SiteMaker.Kind(Encoding.UTF8.GetBytes("<?xml version='1.0'?><svg>")) == "image/svg+xml" && SiteMaker.Kind([]) == null);
        // Whatever a site calls itself, it can't become a part of the page.
        const string start = "<script id=\"start\" type=\"application/json\">";
        var filled = SiteMaker.Fill($"<a>{start}{{}}</script><b>", new SiteMaker.About("https://a.com/", "</script><script>alert(1)</script>", null));
        var inside = filled[(filled.IndexOf(start, StringComparison.Ordinal) + start.Length)..filled.IndexOf("</script>", StringComparison.Ordinal)];
        Check("fill", filled.EndsWith("</script><b>") && JsonDocument.Parse(inside).RootElement.GetProperty("name").GetString() == "</script><script>alert(1)</script>", filled);

        // A site in the old Hebrew letters, that has a picture and also names one that isn't there.
        var png = new byte[] { 0x89, (byte)'P', (byte)'N', (byte)'G', 13, 10, 26, 10, 1, 2, 3 };
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        var page = Encoding.GetEncoding(1255).GetBytes("<html><head><meta charset=windows-1255><title>שלום לכולם</title><link rel=apple-touch-icon href=/gone.png><link rel=icon href=/icon.png>");
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        _ = Task.Run(async () =>
        {
            while (true)
            {
                using var c = await l.AcceptTcpClientAsync();
                var st = c.GetStream();
                var buf = new byte[8192];
                int n = await st.ReadAsync(buf);
                if (n == 0) continue;
                var path = Encoding.ASCII.GetString(buf, 0, n).Split(' ')[1];
                var (code, body) = path switch { "/" => (200, page), "/icon.png" => (200, png), "/gone.png" => (200, Encoding.ASCII.GetBytes("<html>nothing here")), _ => (404, Array.Empty<byte>()) };
                await st.WriteAsync(Encoding.ASCII.GetBytes($"HTTP/1.1 {code} X\r\nContent-Type: text/html\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n"));
                await st.WriteAsync(body);
            }
        });
        var at = $"http://127.0.0.1:{((IPEndPoint)l.LocalEndpoint).Port}/";
        using (var web = new AppWeb(new AppSettings(), _ => true))
        {
            var a = await SiteMaker.LookAsync(web, at, CancellationToken.None);
            Check("look", a.Name == "שלום לכולם" && a.Icon == "data:image/png;base64," + Convert.ToBase64String(png), $"{a.Name} {a.Icon}");
        }
        using (var web = new AppWeb(new AppSettings(), NetAddress.MayReach))
        {
            var a = await SiteMaker.LookAsync(web, at, CancellationToken.None);
            Check("home network is refused", a.Name == null && a.Icon == null);
            if (address.Length > 0)
            {
                a = await SiteMaker.LookAsync(web, SiteMaker.Address(address)!, CancellationToken.None);
                Console.WriteLine($"{a.Url} | {a.Name} | {a.Icon?[..Math.Min(40, a.Icon.Length)]} {a.Icon?.Length}");
            }
        }
        Console.WriteLine("page in the program: " + (SiteMaker.Available ? "yes" : "no") + ", editor: " + (SiteMaker.EditorAvailable ? "yes" : "no"));
        Console.WriteLine(fails == 0 ? "MAKER-OK" : $"MAKER-FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
