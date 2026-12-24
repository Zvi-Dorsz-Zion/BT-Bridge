using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>One version, and what is new in it for the user. <paramref name="Notify"/>: users of older ones are told that it is out.</summary>
public sealed record Release(string Version, bool Notify, IReadOnlyList<string> Notes);

/// <summary>
/// What is new (PROTOCOL.md section 5, "news"). The list is news.json: this program and the phone app each carry the one of their own
/// version, for "what's new" after an update. The one on the project's page tells that a newer version is out. What the user answered
/// ("later", "skip") is kept only here, also when the answer came from the phone.
/// </summary>
public sealed class News(AppSettings st)
{
    /// <summary>Where the user downloads a new version by hand.</summary>
    public const string DownloadPage = "https://github.com/Zvi-Dorsz-Zion/BT-Bridge/releases/latest";
    private const string Address = "https://raw.githubusercontent.com/Zvi-Dorsz-Zion/BT-Bridge/main/android/app/src/main/assets/news.json";
    private const int MostBytes = 256 * 1024, MostNotes = 20, LongestNote = 300;
    private static readonly TimeSpan Day = TimeSpan.FromHours(24), Pause = TimeSpan.FromDays(3);

    private static readonly HttpClient Http = NewHttp();
    private readonly object _gate = new();
    private IReadOnlyList<Release>? _came;
    private Timer? _timer;

    /// <summary>A newer version is out, and the user wasn't told yet (or asked to be told again).</summary>
    public event Action<Release>? Found;

    private static HttpClient NewHttp()
    {
        var h = new HttpClient { Timeout = TimeSpan.FromSeconds(30), MaxResponseContentBufferSize = MostBytes };
        h.DefaultRequestHeaders.UserAgent.ParseAdd("BtBridge");
        return h;
    }

    // ---------------------------------------------------------------- the lists

    private static readonly Lazy<IReadOnlyList<Release>> OwnList = new(() =>
    {
        using var s = typeof(News).Assembly.GetManifestResourceStream("news.json");
        return s == null ? Array.Empty<Release>() : Parse(new StreamReader(s, Encoding.UTF8).ReadToEnd()) ?? Array.Empty<Release>();
    });

    /// <summary>What is new in this version and in those before it, the newest first.</summary>
    public static IReadOnlyList<Release> Own => OwnList.Value;

    private static string FilePath => Path.Combine(Log.Dir, "news.json");

    /// <summary>The last list that came from the project's page.</summary>
    private IReadOnlyList<Release> Came
    {
        get
        {
            lock (_gate)
            {
                if (_came != null) return _came;
                try { if (File.Exists(FilePath)) _came = Parse(File.ReadAllText(FilePath)); }
                catch (Exception ex) { Log.Write("news: " + ex.Message); }
                return _came ??= Array.Empty<Release>();
            }
        }
    }

    /// <summary>The newest first. Null: it isn't such a list.</summary>
    internal static IReadOnlyList<Release>? Parse(string text)
    {
        try
        {
            var all = new List<Release>();
            foreach (var o in JsonNode.Parse(text)!["versions"]!.AsArray().OfType<JsonObject>())
            {
                var version = o["version"]!.GetValue<string>();
                if (!Version.TryParse(version, out _)) continue;
                var notes = (o["notes"] as JsonArray ?? new()).Select(n => n!.GetValue<string>().Trim()).Where(n => n.Length is > 0 and <= LongestNote).Take(MostNotes).ToList();
                all.Add(new Release(version, o["notify"]?.GetValue<bool>() == true, notes));
            }
            all.Sort((a, b) => AppInfo.Compare(b.Version, a.Version));
            return all;
        }
        catch (Exception ex) when (ex is JsonException or InvalidOperationException or NullReferenceException or ArgumentException or FormatException)
        {
            Log.Write("news, bad list: " + ex.Message);
            return null;
        }
    }

    // ---------------------------------------------------------------- a newer version

    /// <summary>All the versions that are newer than this one, the newest first.</summary>
    public IReadOnlyList<Release> Newer => Came.Where(r => AppInfo.Compare(r.Version, AppInfo.Version) > 0).ToList();

    /// <summary>The version to tell about now, on both sides. Null: there is none, or the user doesn't want to hear of it.</summary>
    public Release? Due
    {
        get
        {
            if (!st.Shows(NoticeKind.Updates) || DateTime.UtcNow < st.NewsRemindAt) return null;
            return Newer.FirstOrDefault(r => r.Notify && AppInfo.Compare(r.Version, st.NewsSkipped) > 0);
        }
    }

    /// <summary>Another one for each time that the user should be told: a phone shows each only once.</summary>
    public string Key(Release r) => $"{r.Version} {st.NewsRemindAt.Ticks}";

    /// <summary>Asks for the newest list. Throws when there was no answer.</summary>
    public async Task UpdateAsync()
    {
        var text = await Http.GetStringAsync(Address).ConfigureAwait(false);
        var came = Parse(text) ?? throw new IOException("הרשימה שהתקבלה לא תקינה");
        st.NewsChecked = DateTime.UtcNow;
        st.SaveQuietly();
        await File.WriteAllTextAsync(FilePath, text).ConfigureAwait(false);
        lock (_gate) _came = came;
    }

    /// <summary>Looks for a newer version once a day, unless the user turned off messages about updates.</summary>
    public void Start() => _timer = new Timer(async _ =>
    {
        try { if (st.Shows(NoticeKind.Updates) && DateTime.UtcNow - st.NewsChecked > Day) await UpdateAsync(); }
        catch (Exception ex) { Log.Write("news: " + ex.Message); } // no internet, or a filter: the next hour
        try
        {
            if (Due is not { } r || st.NewsTold == Key(r)) return;
            Told(r);
            Found?.Invoke(r);
        }
        catch (Exception ex) { Log.Write("news: " + ex.Message); }
    }, null, TimeSpan.FromMinutes(1), TimeSpan.FromHours(1));

    /// <summary>The user saw that this version is out.</summary>
    public void Told(Release r)
    {
        st.NewsTold = Key(r);
        st.SaveQuietly();
    }

    /// <summary>Tells again in a few days.</summary>
    public void Later()
    {
        st.NewsRemindAt = DateTime.UtcNow + Pause;
        st.SaveQuietly();
    }

    /// <summary>Not a word about this version any more, and not about older ones.</summary>
    public void Skip(string version)
    {
        if (!Version.TryParse(version, out _) || AppInfo.Compare(version, st.NewsSkipped) <= 0) return;
        st.NewsSkipped = version;
        st.SaveQuietly();
    }

    // ---------------------------------------------------------------- what's new in this one

    /// <summary>
    /// What is new since the version whose news the user has seen, here or on a phone. After an update from a version that didn't keep
    /// this, only the last one.
    /// </summary>
    public IReadOnlyList<Release> Unseen()
    {
        var mine = Own.Where(r => AppInfo.Compare(r.Version, AppInfo.Version) <= 0);
        return (st.NewsSeen.Length == 0 ? mine.Take(1) : mine.Where(r => AppInfo.Compare(r.Version, st.NewsSeen) > 0)).ToList();
    }

    /// <summary>The news up to this version were seen, here or on the other side.</summary>
    public void Seen(string version)
    {
        if (!Version.TryParse(version, out _) || AppInfo.Compare(version, st.NewsSeen) <= 0) return;
        st.NewsSeen = version;
        st.SaveQuietly();
    }
}
