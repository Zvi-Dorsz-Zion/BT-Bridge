using System.Text.Json.Nodes;

namespace BtBridge.Core;

/// <summary>
/// One setting, as the device that it belongs to describes it (PROTOCOL.md section 4, "settings"). The other device only draws it, so a
/// setting that is added later shows there too, also in an older version. <paramref name="Value"/> is a bool ("switch", "info") or a string.
/// </summary>
/// <param name="Kind">"switch", "choice" (one of <paramref name="Options"/>), "text", or "info": only shown. Others are skipped.</param>
/// <param name="Ask">What the user is asked before turning it on, or empty.</param>
/// <param name="Ltr">A text that is written from left to right (a path).</param>
/// <param name="Set">Only on the device itself. Gets a value that was checked.</param>
public sealed record Setting(string Id, string Title, string Kind, object Value, string Detail = "",
    IReadOnlyList<(string Value, string Label)>? Options = null, string Ask = "", bool Ltr = false, Action<object>? Set = null);

public sealed record SettingGroup(string Title, IReadOnlyList<Setting> Items);

/// <summary>The settings of one device on the screen of the other (PROTOCOL.md section 4). The same rules are in DeviceSettings.kt.</summary>
public static class DeviceSettings
{
    public const string Switch = "switch", Choice = "choice", Text = "text", Info = "info";
    private const int LongestText = 260;

    public static JsonObject Json(IEnumerable<SettingGroup> groups)
    {
        var arr = new JsonArray();
        foreach (var g in groups)
        {
            var items = new JsonArray();
            foreach (var s in g.Items)
            {
                var o = new JsonObject { ["id"] = s.Id, ["title"] = s.Title, ["kind"] = s.Kind, ["value"] = Node(s.Value) };
                if (s.Detail.Length > 0) o["detail"] = s.Detail;
                if (s.Ask.Length > 0) o["ask"] = s.Ask;
                if (s.Ltr) o["ltr"] = true;
                if (s.Options != null) o["options"] = new JsonArray(s.Options.Select(x => (JsonNode?)new JsonObject { ["v"] = x.Value, ["t"] = x.Label }).ToArray());
                items.Add(o);
            }
            arr.Add(new JsonObject { ["title"] = g.Title, ["items"] = items });
        }
        return new JsonObject { ["ok"] = true, ["groups"] = arr };
    }

    public static JsonNode Node(object value) => value is bool b ? JsonValue.Create(b) : JsonValue.Create((string)value)!;

    /// <summary>What the other device sent. Whatever this version doesn't know how to draw is left out.</summary>
    public static List<SettingGroup> Parse(JsonObject res)
    {
        var all = new List<SettingGroup>();
        foreach (var g in (res["groups"] as JsonArray ?? new()).OfType<JsonObject>())
        {
            var items = (g["items"] as JsonArray ?? new()).OfType<JsonObject>().Select(Of).OfType<Setting>().ToList();
            if (items.Count > 0) all.Add(new SettingGroup(Str(g, "title"), items));
        }
        return all;
    }

    private static Setting? Of(JsonObject o)
    {
        var kind = Str(o, "kind");
        object? value = kind switch
        {
            Switch or Info => Bool(o["value"]),
            Choice or Text => o["value"] is JsonValue v && v.TryGetValue<string>(out var s) ? s : null,
            _ => null,
        };
        var id = Str(o, "id");
        if (value == null || (id.Length == 0 && kind != Info)) return null;
        var options = kind != Choice ? null
            : (o["options"] as JsonArray ?? new()).OfType<JsonObject>().Select(x => (Str(x, "v"), Str(x, "t"))).ToList();
        return new Setting(id, Str(o, "title"), kind, value, Str(o, "detail"), options, Str(o, "ask"), Bool(o["ltr"]) == true);
    }

    private static string Str(JsonObject o, string key) => o[key] is JsonValue v && v.TryGetValue<string>(out var s) ? s : "";
    private static bool? Bool(JsonNode? n) => n is JsonValue v && v.TryGetValue<bool>(out var b) ? b : null;

    /// <summary>Changes one setting of this device. Returns it as it was before, and whether it is another value now.</summary>
    public static (Setting Setting, bool Changed) Change(IEnumerable<SettingGroup> groups, string id, JsonNode? value)
    {
        var s = groups.SelectMany(g => g.Items).FirstOrDefault(x => x.Id == id && x.Set != null)
            ?? throw new RemoteException("unsupported", "ההגדרה הזו לא קיימת במכשיר השני, או שאפשר לשנות אותה רק שם");
        object? v = null;
        if (s.Kind == Switch) v = Bool(value);
        else if (value is JsonValue j && j.TryGetValue<string>(out var str))
        {
            if (s.Kind == Choice) v = s.Options!.Any(x => x.Value == str) ? str : null;
            else
            {
                str = new string(str.Where(c => !char.IsControl(c)).ToArray()).Trim();
                if (str.Length == 0) throw new RemoteException("bad", "אי אפשר להשאיר את השדה הזה ריק");
                if (str.Length > LongestText) throw new RemoteException("bad", "הטקסט ארוך מדי");
                v = str;
            }
        }
        if (v == null) throw new RemoteException("bad", "הערך הזה לא מתאים להגדרה");
        if (v.Equals(s.Value)) return (s, false);
        s.Set!(v);
        return (s, true);
    }
}

/// <summary>
/// The settings of this computer that a phone may see and change. Not among them, on purpose: the password, the known devices, and "let
/// known devices control this computer". The texts of the choices are also those of the settings window.
/// </summary>
public static class OwnSettings
{
    public static readonly (int Hours, string Label)[] Cleanup = { (1, "שעה"), (6, "6 שעות"), (24, "יום"), (24 * 7, "שבוע") };

    public static readonly (string Value, string Label)[] Looks = { ("auto", "כמו בווינדוס"), ("light", "בהיר"), ("dark", "כהה") };

    public static readonly (string Value, string Label)[] SiteList =
        { ("auto", "להתעדכן לבד, פעם ביום"), ("manual", "להתעדכן רק כשלוחצים כאן"), ("off", "לא להשתמש ברשימה") };

    /// <summary>The kinds of messages that can be turned off.</summary>
    public static readonly (NoticeKind Kind, string Label, string Detail)[] Notices =
    {
        (NoticeKind.Connection, "חיבור", "כשמכשיר התחבר למחשב."),
        (NoticeKind.Control, "שליטה במחשב", "כשהטלפון מתחיל לצפות במסך או לשלוט בתוכנה, וכשהוא משנה כאן הגדרה. גם בלי ההודעה, אפשר לעצור מהתפריט של הסמל ליד השעון."),
        (NoticeKind.Files, "קבצים", "קבצים שהתקבלו, נשלחים או הועתקו."),
        (NoticeKind.Updates, "עדכונים", "כשיוצאת גרסה חדשה של גשר בלוטוס, וכשהעדכון של הטלפון נשלח. כשזה כבוי, גם לא נבדק אם יצאה גרסה."),
        (NoticeKind.Tips, "טיפים והסברים", "למשל איך להעביר קבצים בכבל, או שהתוכנה ממשיכה לפעול ליד השעון."),
    };

    public static List<SettingGroup> Of(Bridge b)
    {
        var st = b.Settings;
        static Setting Toggle(string id, string title, string detail, bool now, Action<bool> set, string ask = "") =>
            new(id, title, DeviceSettings.Switch, now, detail, Ask: ask, Set: v => set((bool)v));
        static Setting Pick(string id, string title, string detail, IEnumerable<(string, string)> options, string now, Action<string> set)
        {
            var all = options.ToList();
            // As the settings window shows a value that isn't one of the choices.
            return new(id, title, DeviceSettings.Choice, all.Any(o => o.Item1 == now) ? now : all[0].Item1, detail, all, Set: v => set((string)v));
        }

        var general = new List<Setting>
        {
            new("name", "שם המחשב", DeviceSettings.Text, st.DeviceName, "השם החדש יופיע במכשירים האחרים מהחיבור הבא.", Set: v => st.DeviceName = (string)v),
            new("downloads", "תיקיית ההורדות במחשב", DeviceSettings.Text, st.DownloadDir, "נתיב מלא של תיקייה שכבר קיימת במחשב.", Ltr: true, Set: v => st.DownloadDir = Folder((string)v)),
            Pick("cleanup", "מחיקת קבצים שנפתחו במחשב רק לצפייה", "קבצים שהורדו למחשב נשמרים ולא נמחקים.",
                Cleanup.Select(c => (c.Hours.ToString(), "אחרי " + c.Label)), st.ViewCleanupHours.ToString(), v => st.ViewCleanupHours = int.Parse(v)),
            Pick("theme", "צבעי התוכנה במחשב", "", Looks, st.Theme, v => st.Theme = v),
            Toggle("tray", "להמשיך לפעול ליד השעון", "כשסוגרים את החלון של התוכנה במחשב. כשזה כבוי, סגירת החלון מנתקת.", st.CloseToTray, v => st.CloseToTray = v),
        };
        if (b.StartsWithWindows is { } start)
            general.Add(Toggle("startup", "להפעיל יחד עם המחשב", "התוכנה נפתחת מוסתרת, ליד השעון.", start.Get(), start.Set));
        general.Add(Toggle("sendto", "\"גשר בלוטוס\" בתפריט \"שלח אל\" של ווינדוס", "קליק ימני על קובץ במחשב שולח אותו לטלפון.", st.SendToMenu, v => st.SendToMenu = v));

        var notices = Notices.Select(n => Toggle("notice-" + n.Kind.ToString().ToLowerInvariant(), n.Label, n.Detail, st.Shows(n.Kind), v => st.SetShows(n.Kind, v))).ToList();
        notices.Add(Toggle("notifications", "התראות שמופיעות בטלפון", "כשזה כבוי, הן גם לא נשמרות במחשב.", st.ShowPhoneNotifications, v => st.ShowPhoneNotifications = v));

        return new List<SettingGroup>
        {
            new("כללי", general),
            new("חיבור", new[]
            {
                Toggle("reconnect", "להתחבר לבד למכשירים מוכרים", "כשהם בטווח.", st.AutoReconnect, v => st.AutoReconnect = v),
                Toggle("direct", "רשת ישירה, כשאין רשת משותפת", "המחשב מתחבר לנקודה חמה זמנית של הטלפון, להעברות גדולות ולשליטה.", st.DirectMode != "off", v => st.DirectMode = v ? "auto" : "off"),
                Toggle("wifionly", "וויפי בלבד: לא להשתמש בבלוטוס", "שני המכשירים צריכים להיות באותה רשת.", st.WifiOnly, v => st.WifiOnly = v,
                    ask: "המחשב יפסיק לקבל חיבורים בבלוטוס. אם המכשירים לא באותה רשת וויפי, החיבור עלול להתנתק, ואז אפשר יהיה להחזיר את ההגדרה רק במחשב עצמו."),
            }),
            new("שיתוף", new[]
            {
                Toggle("clipboard", "לוח הדבקה משותף", "טקסט שמעתיקים באחד המכשירים אפשר להדביק בשני. צריך שיהיה דלוק בשניהם.", st.ShareClipboard, v => st.ShareClipboard = v),
            }),
            new("הודעות ליד השעון במחשב", notices),
            new("דפדפן", new[]
            {
                Pick("sitelist", "רשימת האתרים המשותפת", "איך כדאי לפתוח אתרים מסוימים בטלפון, לפי מה שמשתמשים אחרים בחרו.",
                    SiteList.Select(x => x.Value == "manual" ? (x.Value, "להתעדכן רק כשלוחצים על זה במחשב") : x), st.SiteListMode, v => st.SiteListMode = v),
            }),
        };
    }

    /// <summary>Unlike in the settings window, whoever writes it can't see the computer: a typing mistake would send files to a new, unknown folder.</summary>
    private static string Folder(string path)
    {
        bool ok;
        try { ok = Path.IsPathFullyQualified(path) && Directory.Exists(path); }
        catch { ok = false; }
        return ok ? path : throw new RemoteException("bad", "התיקייה הזו לא קיימת במחשב. צריך לכתוב נתיב מלא, שמתחיל באות של כונן.");
    }
}
