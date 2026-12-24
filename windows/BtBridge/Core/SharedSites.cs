using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// The list of sites that everyone shares: which way each of them opens best on a phone. It is lists/sites.json of the project: the one
/// that this version came with, or a newer one from the project's page. A phone uses it only for sites that its user chose nothing for.
/// What users offer to add goes to a separate place, where a person reads it. Only the name of the site and the way are sent.
/// </summary>
public sealed class SharedSites(AppSettings st)
{
    private const string Address = "https://raw.githubusercontent.com/Zvi-Dorsz-Zion/BT-Bridge/main/lists/sites.json";
    /// <summary>Of a download, in bytes.</summary>
    private const int MostBytes = 1024 * 1024;
    /// <summary>Sites that wait here to be sent.</summary>
    private const int MostWaiting = 200;
    private static readonly TimeSpan Day = TimeSpan.FromHours(24);

    private sealed record Listed(string Date, SortedDictionary<string, string> Sites)
    {
        public string Tag { get; } = Convert.ToHexString(Crypto.Sha256(Crypto.Utf8(Date + "\n" + string.Concat(Sites.Select(x => x.Key + "|" + x.Value + "\n")))).AsSpan(0, 8)).ToLowerInvariant();
    }

    private static readonly HttpClient Http = NewHttp();
    private readonly object _gate = new();
    private Listed? _list;
    /// <summary>Where the offers go, and the key for only that. Null: this program was built without one.</summary>
    private readonly (string Repo, string Key)? _key = ReadKey();
    /// <summary>The key was cancelled, or its place is gone. Nothing is offered any more until the next version.</summary>
    private bool _refused;
    private readonly SemaphoreSlim _sending = new(1);
    private Timer? _timer;

    /// <summary>There is another list than before.</summary>
    public event Action? Changed;

    /// <summary>What users of the phone offer can be sent from here.</summary>
    public bool CanSend => _key != null && !_refused;

    private static HttpClient NewHttp()
    {
        var h = new HttpClient { Timeout = TimeSpan.FromSeconds(30), MaxResponseContentBufferSize = MostBytes };
        h.DefaultRequestHeaders.UserAgent.ParseAdd("BtBridge");
        return h;
    }

    // ---------------------------------------------------------------- the list

    private static string FilePath => Path.Combine(Log.Dir, "sites.json");

    private Listed List
    {
        get
        {
            lock (_gate)
            {
                if (_list != null) return _list;
                var own = Parse(Resource("sites.json")) ?? new Listed("", new SortedDictionary<string, string>(StringComparer.Ordinal));
                string? text = null;
                try { if (File.Exists(FilePath)) text = File.ReadAllText(FilePath); }
                catch (Exception ex) { Log.Write("shared sites: " + ex.Message); }
                // After an update of the program its own list may be the newer one.
                var came = Parse(text);
                return _list = came != null && string.CompareOrdinal(came.Date, own.Date) > 0 ? came : own;
            }
        }
    }

    public int Count => List.Sites.Count;
    /// <summary>The day the list was made ("2026-12-24"), or empty.</summary>
    public string Date => List.Date;

    private static string? Resource(string name)
    {
        using var s = typeof(SharedSites).Assembly.GetManifestResourceStream(name);
        return s == null ? null : new StreamReader(s, Encoding.UTF8).ReadToEnd();
    }

    private static Listed? Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        try
        {
            var o = JsonNode.Parse(text)!.AsObject();
            var date = o["date"]!.GetValue<string>();
            if (!DateTime.TryParseExact(date, "yyyy-MM-dd", null, System.Globalization.DateTimeStyles.None, out _)) return null;
            var sites = new SortedDictionary<string, string>(StringComparer.Ordinal);
            foreach (var (site, way) in o["sites"]!.AsObject())
                if (SiteWays.Valid(site) && way?.GetValue<string>() is "live" or "picture" or "fast") sites[site] = way!.GetValue<string>();
            return new Listed(date, sites);
        }
        catch (Exception ex) when (ex is JsonException or InvalidOperationException or NullReferenceException or ArgumentException)
        {
            Log.Write("shared sites, bad list: " + ex.Message);
            return null;
        }
    }

    /// <summary>Asks for the newest list. False: the one that is here is the newest. Throws when there was no answer.</summary>
    public async Task<bool> UpdateAsync()
    {
        var text = await Http.GetStringAsync(Address).ConfigureAwait(false);
        var came = Parse(text) ?? throw new IOException("הרשימה שהתקבלה לא תקינה");
        st.SiteListChecked = DateTime.UtcNow;
        st.SaveQuietly();
        if (string.CompareOrdinal(came.Date, List.Date) < 0 || came.Tag == List.Tag) return false;
        await File.WriteAllTextAsync(FilePath, text).ConfigureAwait(false);
        lock (_gate) _list = came;
        Changed?.Invoke();
        return true;
    }

    /// <summary>The setting was changed: phones get the list, or an empty one.</summary>
    public void Refresh() => Changed?.Invoke();

    /// <summary>For the answer to "sites": the list, if the phone has another one, and whether offers can be sent.</summary>
    public void Tell(JsonObject res, string have)
    {
        bool off = st.SiteListMode == "off";
        var list = List;
        var tag = off ? "" : list.Tag;
        if (tag != have)
        {
            var sites = new JsonObject();
            if (!off) foreach (var (site, way) in list.Sites) sites[site] = way;
            res["list"] = new JsonObject { ["tag"] = tag, ["sites"] = sites };
        }
        if (CanSend) res["send"] = true;
    }

    /// <summary>Looks for a newer list once a day, if the settings say so, and sends what waits.</summary>
    public void Start() => _timer = new Timer(async _ =>
    {
        try { if (st.SiteListMode == "auto" && DateTime.UtcNow - st.SiteListChecked > Day) await UpdateAsync(); }
        catch (Exception ex) { Log.Write("shared sites: " + ex.Message); } // no internet, or a filter: the next hour
        await SendAsync();
    }, null, TimeSpan.FromMinutes(1), TimeSpan.FromHours(1));

    // ---------------------------------------------------------------- offers

    /// <summary>
    /// The first line is the place ("owner/name"), and the second a key of GitHub that may only read and write the issues there.
    /// It is put in when the program is built, from a file that is never in the project (android/signing/sites.key).
    /// </summary>
    private static (string, string)? ReadKey()
    {
        var lines = (Resource("sites.key") ?? "").Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);
        return lines.Length >= 2 && lines[0].Count(c => c == '/') == 1 ? (lines[0], lines[1]) : null;
    }

    private static readonly string[] Inside = { "local", "localhost", "localdomain", "lan", "internal", "intranet", "home", "corp", "private", "arpa", "test", "example", "invalid", "onion" };

    /// <summary>A site on the internet, and not an address inside someone's network. The phone checks the same (SiteWays.kt).</summary>
    public static bool IsPublic(string site)
    {
        if (!SiteWays.Valid(site) || site.Contains(':')) return false;
        var parts = site.Split('.');
        return parts.Length >= 2 && parts.All(p => p.Length > 0) && !parts[^1].All(char.IsAsciiDigit) && !Inside.Contains(parts[^1]);
    }

    /// <summary>The user of a phone agreed to send these. One without a way: it was changed back before it was sent.</summary>
    public void Offer(JsonArray items)
    {
        if (!CanSend) return;
        bool changed = false;
        foreach (var o in items.OfType<JsonObject>().Take(MostWaiting))
        {
            if (o["s"] is not JsonValue sv || !sv.TryGetValue<string>(out var site) || !IsPublic(site)) continue;
            var way = o["w"] is JsonValue wv && wv.TryGetValue<string>(out var w) ? w : "";
            changed |= st.SetSiteOffer(site, way is "live" or "picture" or "fast" ? way : null, MostWaiting);
        }
        if (changed) st.SaveQuietly();
    }

    /// <summary>Everything that waits, together, once a day at most. Quiet when it fails.</summary>
    private async Task SendAsync()
    {
        if (!CanSend || DateTime.UtcNow - st.SiteOffersSent < Day || !await _sending.WaitAsync(0).ConfigureAwait(false)) return;
        try
        {
            var all = st.SiteOffersNow();
            if (all.Count == 0) return;
            var (repo, key) = _key!.Value;
            var body = new JsonObject { ["title"] = $"אתרים: {all.Count}", ["body"] = string.Join("\n", all.Select(x => x.Key + " " + x.Value)) };
            using var req = new HttpRequestMessage(HttpMethod.Post, $"https://api.github.com/repos/{repo}/issues")
            {
                Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json"),
            };
            req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
            req.Headers.Accept.ParseAdd("application/vnd.github+json");
            using var res = await Http.SendAsync(req).ConfigureAwait(false);
            if (res.StatusCode == HttpStatusCode.Created) st.SiteOffersDone(all);
            else
            {
                // 403 is also "too many at once", which passes.
                if (res.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.NotFound or HttpStatusCode.Gone) _refused = true;
                Log.Write($"shared sites: offers were not sent ({(int)res.StatusCode})");
            }
        }
        catch (Exception ex) { Log.Write("shared sites, offers: " + ex.Message); }
        finally { _sending.Release(); }
    }
}
