using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>What was chosen on a phone for one site: which way it always opens. An empty one is a removal, and stays.</summary>
public sealed class SiteWay
{
    public string Site { get; set; } = "";
    /// <summary>"auto", "live", "picture", "fast", or empty: nothing was chosen.</summary>
    public string Way { get; set; } = "";
    /// <summary>Chosen as a rule, and not only by moving the site here once.</summary>
    public bool Own { get; set; }
    /// <summary>Only for its pages with a film or a drawing.</summary>
    public string Film { get; set; } = "";
    /// <summary>When, in the phone's time.</summary>
    public long At { get; set; }

    /// <summary>The same text on both sides (SiteWays.kt): the tag of the list is made of these.</summary>
    internal string Line => $"{Site}|{Way}|{(Own ? 1 : 0)}|{Film}|{At}\n";
}

/// <summary>
/// This computer's copy of each phone's list of sites with a way of their own (PROTOCOL.md section 4, "sites"). Only the phone uses
/// it and changes it; here it is kept so that it isn't lost, and so that it follows the phone's app when that is installed anew.
/// </summary>
public static class SiteWays
{
    /// <summary>More than anyone chooses by hand. A phone can't fill the settings with more.</summary>
    public const int Most = 5000;

    private static readonly Regex Name = new(@"\A[\p{L}\p{N}._:\-]{1,253}\z", RegexOptions.CultureInvariant);
    private static readonly HashSet<string> Ways = new() { "auto", "live", "picture", "fast" };

    public static bool Valid(string? site) => site != null && Name.IsMatch(site);

    public static string Tag(IEnumerable<SiteWay> all) =>
        Convert.ToHexString(Crypto.Sha256(Crypto.Utf8(string.Concat(all.OrderBy(w => w.Site, StringComparer.Ordinal).Select(w => w.Line)))).AsSpan(0, 8)).ToLowerInvariant();

    /// <summary>The last change wins. Two of the same moment: the same one on both sides.</summary>
    private static bool Newer(SiteWay a, SiteWay b) => a.At != b.At ? a.At > b.At : string.CompareOrdinal(a.Line, b.Line) > 0;

    /// <summary>Takes from <paramref name="items"/> what is newer than in <paramref name="mine"/>. Returns whether anything was.</summary>
    public static bool Merge(List<SiteWay> mine, JsonArray items)
    {
        bool changed = false;
        var at = new Dictionary<string, int>(StringComparer.Ordinal);
        for (int i = 0; i < mine.Count; i++) at[mine[i].Site] = i;
        foreach (var o in items.OfType<JsonObject>())
        {
            var w = Of(o);
            if (w == null) continue;
            if (at.TryGetValue(w.Site, out var i))
            {
                if (!Newer(w, mine[i])) continue;
                mine[i] = w;
            }
            else
            {
                if (mine.Count >= Most) continue;
                at[w.Site] = mine.Count;
                mine.Add(w);
            }
            changed = true;
        }
        return changed;
    }

    public static JsonArray Json(IEnumerable<SiteWay> all)
    {
        var arr = new JsonArray();
        foreach (var w in all)
        {
            var o = new JsonObject { ["s"] = w.Site, ["at"] = w.At };
            if (w.Way.Length > 0) o["w"] = w.Way;
            if (w.Own) o["own"] = true;
            if (w.Film.Length > 0) o["f"] = w.Film;
            arr.Add(o);
        }
        return arr;
    }

    private static SiteWay? Of(JsonObject o)
    {
        try
        {
            var site = o["s"]?.GetValue<string>();
            if (!Valid(site)) return null;
            string Way(string key) => o[key]?.GetValue<string>() is { } v && Ways.Contains(v) ? v : "";
            return new SiteWay { Site = site!, Way = Way("w"), Own = o["own"]?.GetValue<bool>() == true, Film = Way("f"), At = o["at"]?.GetValue<long>() ?? 0 };
        }
        catch (Exception ex) when (ex is InvalidOperationException or FormatException) { return null; } // a value of another kind
    }

    /// <summary>
    /// "sites". With "tag": the phone asks whether both copies are the same, and gets all of this one if not. With "items": what it has newer.
    /// With "list": the tag of the shared list that it has. With "offer": what its user agreed to send for that list.
    /// </summary>
    public static JsonObject Handle(AppSettings st, SharedSites shared, string fp, JsonObject req)
    {
        // A device that isn't remembered leaves nothing here.
        if (st.FindByFp(fp) == null) throw new RemoteException("denied", "המכשיר הזה לא שמור במחשב");
        if (req["items"] is JsonArray items) st.MergeSiteWays(fp, items);
        if (req["offer"] is JsonArray offer) shared.Offer(offer);
        var res = new JsonObject { ["ok"] = true };
        if (req["list"]?.GetValue<string>() is { } have) shared.Tell(res, have);
        if (req["tag"]?.GetValue<string>() is { } tag)
        {
            var mine = st.SiteWaysFor(fp);
            if (Tag(mine) == tag) res["same"] = true;
            else res["items"] = Json(mine);
        }
        return res;
    }
}
