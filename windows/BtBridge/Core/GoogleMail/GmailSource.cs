using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core.GoogleMail;

/// <summary>
/// Mail from Gmail's page (<see cref="GmailPage"/>). Its answers are arrays inside arrays without names. The places of things in
/// them were learned from gmail.js by Kartik Talwar (MIT, https://github.com/KartikTalwar/gmail.js) and from what the page itself sends.
/// </summary>
public sealed class GmailSource : IMailSource
{
    private readonly GmailPage _page;
    private MailUser _me = new("", "");

    public GmailSource(string browser, string downloads, int index) => _page = new GmailPage(browser, downloads, index);

    public bool Alive => _page.Alive;
    public void Dispose() => _page.Dispose();
    public async Task<MailUser> OpenAsync(CancellationToken ct) => _me = await _page.OpenAsync(ct);

    // ---------------------------------------------------------------- reading

    /// <summary>The labels that mean something to the user. The rest are Gmail's own notes.</summary>
    private static bool Shown(string l) => l is "^i" or "^u" or "^t" or "^k" or "^s" or "^r" or "^f" or "^io_im" || l.StartsWith("^x_") || l.StartsWith("^sq_ig_i_");

    /// <summary>Gmail's labels for the parts of the inbox. Their names are taken from its own answers.</summary>
    private volatile HashSet<string> _tabs = new();

    private string Tab(string end) => _tabs.FirstOrDefault(t => t.EndsWith(end)) is { } t ? "in:^i in:" + t : "in:^i in:^sq_ig_i_" + end;

    private string Words(string q) => q switch
    {
        "@inbox" => "in:^i", "@primary" => Tab("personal"), "@promo" => Tab("promo"), "@social" => Tab("social"), "@updates" => Tab("notification"), "@forums" => Tab("group"),
        "@starred" => "in:^t", "@important" => "is:important", "@sent" => "in:sent", "@drafts" => "in:^r", "@all" => "in:^all", "@spam" => "in:^s", "@trash" => "in:^k",
        _ => q.StartsWith("@label:^x_") ? "in:" + q[7..] : q,
    };

    public async Task<List<string>> TabsAsync(CancellationToken ct)
    {
        if (_tabs.Count == 0) await ListAsync("@inbox", 1, 0, ct);
        var have = new List<string>();
        foreach (var t in new[] { "@promo", "@social", "@updates", "@forums" })
            if ((await ListAsync(t, 1, 0, ct)).Rows.Count > 0) have.Add(t);
        return have;
    }

    public async Task<MailList> ListAsync(string query, int count, long before, CancellationToken ct)
    {
        query = Words(query);
        // To the second, and one more: another conversation of the same second isn't lost, and what the phone has already it knows.
        if (before > 0) query = $"({query}) before:{before / 1000 + 1}";
        var a = await _page.Post("bv", new JsonArray(new JsonArray(57, count, null, query)), ct);
        var rows = a.At(2).All().Select(x => Row(x.At(0))).Where(x => x != null).Select(x => x!).ToList();
        var labels = a.At(1).All().Select(x => (Id: x.At(0, 0).Str(), Name: x.At(0, 1).Str())).Where(x => x.Id.StartsWith("^x_") && x.Name.Length > 0).ToList();
        var unread = new Dictionary<string, long>();
        foreach (var c in a.At(6, 0).All())
            if (c.At(0).Str() is { Length: > 0 } id && Shown(id)) unread[id] = c.At(1).Long();
        if (_tabs.Count == 0 && unread.Count > 0) _tabs = unread.Keys.Where(k => k.StartsWith("^sq_ig_i_")).ToHashSet();
        return new MailList(rows, labels, unread);
    }

    private static JsonObject? Row(JsonNode? t)
    {
        var id = t.At(3).Str();
        if (id.Length == 0) return null;
        var messages = new JsonArray();
        var files = new JsonArray();
        foreach (var m in t.At(4).All())
        {
            var labels = new JsonArray();
            foreach (var l in m.At(10).All())
                if (Shown(l.Str())) labels.Add(l.Str());
            messages.Add(new JsonObject { ["id"] = m.At(0).Str(), ["f"] = m.At(1, 1).Str(), ["n"] = m.At(1, 2).Str(), ["t"] = m.At(17).Long(), ["l"] = labels });
            foreach (var f in m.At(11).All())
                if (f.At(1).Str() is { Length: > 0 } name) files.Add(new JsonArray(name, f.At(0).Str()));
        }
        if (messages.Count == 0) return null;
        var row = new JsonObject { ["th"] = id, ["s"] = t.At(0).Str(), ["sn"] = t.At(1).Str(), ["t"] = t.At(2).Long(), ["m"] = messages };
        if (files.Count > 0) row["at"] = files;
        return row;
    }

    public async Task<JsonArray> ThreadAsync(string thread, IReadOnlyList<string> messages, CancellationToken ct)
    {
        var ids = new JsonArray(messages.Select(m => (JsonNode?)m).ToArray());
        var a = await _page.Post("fd", new JsonArray(new JsonArray(new JsonArray(thread, null, ids)), 2), ct);
        var all = new JsonArray();
        foreach (var t in a.At(1).All())
            foreach (var m in t.At(2).All())
                all.Add(Message(m));
        if (all.Count == 0) throw new RemoteException("notfound", "ההודעה לא נמצאה בג'ימייל");
        return all;
    }

    private static readonly Regex Quoted = new("<div[^>]*class=\"[^\"]*gmail_quote", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex Tags = new("<[^>]*>", RegexOptions.CultureInvariant);

    private JsonObject Message(JsonNode? m)
    {
        var b = m.At(1);
        StringBuilder html = new(), quote = new();
        foreach (var part in b.At(5, 1).All())
            (part.At(0).Long() == 2 ? quote : html).Append(part.At(2, 1).Str());
        // Mostly it comes in one piece. What was written before is where Gmail's mark begins, unless there is nothing new above it (forwarded).
        if (quote.Length == 0 && Quoted.Match(html.ToString()) is { Success: true } mark && Tags.Replace(html.ToString(0, mark.Index), "").Replace("&nbsp;", "").Trim().Length > 0)
        {
            quote.Append(html.ToString(mark.Index, html.Length - mark.Index));
            html.Length = mark.Index;
        }
        var files = new JsonArray();
        foreach (var f in b.At(13).All())
        {
            var d = f.At(0, 3);
            if (d.At(1).Str() is { Length: > 0 } url)
                files.Add(new JsonObject { ["n"] = d.At(2).Str(), ["ty"] = d.At(3).Str(), ["sz"] = d.At(4).Long(), ["u"] = _page.Whole(url) });
        }
        var o = new JsonObject
        {
            ["id"] = m.At(0).Str(), ["f"] = b.At(11, 1).Str() is { Length: > 0 } f1 ? f1 : b.At(10, 16).Str(), ["n"] = b.At(11, 2).Str(),
            ["to"] = People(b.At(0)), ["cc"] = People(b.At(1)), ["bcc"] = People(b.At(2)),
            ["s"] = b.At(4).Str(), ["t"] = b.At(16).Long(), ["h"] = html.ToString(), ["smtp"] = b.At(7).Str(), ["at"] = files,
        };
        if (quote.Length > 0) o["q"] = quote.ToString();
        return o;
    }

    private static JsonArray People(JsonNode? n) =>
        new(n.All().Where(p => p.At(1).Str().Length > 0).Select(p => (JsonNode?)new JsonArray(p.At(1).Str(), p.At(2).Str())).ToArray());

    // ---------------------------------------------------------------- changing

    private static readonly string[] Stars = { "^t", "^ss_sy", "^ss_so", "^ss_sr", "^ss_sp", "^ss_sb", "^ss_sg", "^ss_cr", "^ss_co", "^ss_cy", "^ss_cg", "^ss_cb", "^ss_cp" };

    /// <summary>Everything that can be done to mail is labels that are put on it and taken off it, as Gmail's page does it.</summary>
    private static (string[]? Add, string[]? Del) LabelsOf(string what, string label) => what switch
    {
        "read" => (new[] { "^o" }, new[] { "^u", "^us" }),
        "unread" => (new[] { "^u" }, null),
        "star" => (new[] { "^t", "^ss_sy" }, Stars[2..]),
        "unstar" => (null, Stars),
        "archive" => (new[] { "^a" }, new[] { "^ri_hl", "^i", "^iim", "^t_p", "^t_rd", "^us", "^k", "^s", "^t_z", "^afw" }),
        "inbox" => (new[] { "^i" }, new[] { "^a", "^t_z", "^us", "^k", "^s", "^pr_i_u" }),
        "trash" => (new[] { "^k" }, new[] { "^ri_hl", "^i", "^iim", "^t_p", "^t_rd", "^us", "^s", "^a", "^t_z", "^afw", "^pr_i_u", "^r", "^r_bt" }),
        "spam" => (new[] { "^s" }, new[] { "^ri_hl", "^i", "^iim", "^t_p", "^t_rd", "^us", "^k", "^a", "^t_z", "^afw", "^pr_i_u" }),
        "notspam" => (new[] { "^i" }, new[] { "^s", "^k", "^a", "^us" }),
        "label" when label.StartsWith("^x_") => (new[] { label }, null),
        "unlabel" when label.StartsWith("^x_") => (null, new[] { label }),
        _ => throw new RemoteException("bad", "פעולה לא מוכרת: " + what),
    };

    private static JsonArray? List(IEnumerable<string>? l) => l == null ? null : new JsonArray(l.Select(x => (JsonNode?)x).ToArray());

    public Task ActAsync(string what, string label, IReadOnlyList<(string Thread, IReadOnlyList<string> Messages)> on, CancellationToken ct)
    {
        var (add, del) = LabelsOf(what, label);
        return Change(on.Select(x => (x.Thread, Deep.Sparse((6, new JsonArray(List(add), List(del), List(x.Messages)))))).ToList(), ct);
    }

    private async Task Change(List<(string Thread, JsonArray Op)> ops, CancellationToken ct)
    {
        var list = new JsonArray();
        for (int i = 0; i < ops.Count; i++) list.Add(new JsonArray(i + 1, new JsonArray(ops[i].Thread, ops[i].Op)));
        var body = new JsonArray(new JsonArray(null, null, 2), new JsonArray(list), null, new JsonArray(null, 0, Now(), 0, 162), 2);
        var a = await _page.Post("s", body, ct);
        // Each has an answer of its own: 0 is well.
        var codes = a.At(0, 0).All().Select(x => x.At(1).Long()).ToList();
        if (codes.Count == ops.Count && codes.All(c => c == 0)) return;
        Log.Write("mail: change answered " + string.Join(",", codes));
        throw new RemoteException("io", "ג'ימייל לא ביצע את הפעולה");
    }

    private static long Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    // ---------------------------------------------------------------- sending

    public async Task<MailFile> UploadAsync(string name, string type, byte[] data, CancellationToken ct) =>
        new(name, type, data.Length, await _page.Upload(name, type, data, ct));

    /// <summary>A number of Gmail's kind, always the same one for the same name.</summary>
    private static string Number(string name) =>
        "r" + BinaryPrimitives.ReadInt64BigEndian(SHA256.HashData(Encoding.UTF8.GetBytes(name)));

    public async Task<(string Thread, string Id)> SendAsync(OutMail o, bool draft, CancellationToken ct)
    {
        if (_me.Email.Length == 0) await OpenAsync(ct);
        long now = Now();
        bool kept = o.DraftId.Length > 0;
        string id = kept ? o.DraftId : "msg-a:" + Number("m" + o.Key),
            thread = kept ? o.DraftThread : o.Thread.Length > 0 ? o.Thread : "thread-a:" + Number("t" + o.Key);
        bool toMe = o.To.Concat(o.Cc).Concat(o.Bcc).Any(p => p.Email.Equals(_me.Email, StringComparison.OrdinalIgnoreCase));

        string[] asDraft = { "^all", "^r", "^r_bt", "^io_im", "^io_imc3" };
        var asSent = new List<string> { "^all", "^pfg", "^f_bt", "^f_btns", "^f_cl" };
        // A copy for oneself arrives in the inbox at once, not read.
        if (toMe) asSent.AddRange(new[] { "^i", "^u" });
        asSent.AddRange(new[] { "^io_im", "^io_imc3" });

        JsonArray Message(IEnumerable<string> labels, bool sent)
        {
            var parts = new JsonArray(new JsonArray(0, o.Html));
            if (o.Quote.Length > 0) parts.Add(new JsonArray(2, o.Quote));
            var files = new JsonArray(o.Files.Select((f, i) => (JsonNode?)new JsonArray(f.Type, f.Name, f.Size, null, $"f_{now + i:x}", null, 0, new JsonArray(), null, f.Token)).ToArray());
            var m = new List<(int, JsonNode?)>
            {
                (0, id), (1, Person(_me.Email, _me.Name)), (2, Persons(o.To)), (3, Persons(o.Cc)), (4, Persons(o.Bcc)), (6, now), (7, o.Subject),
                (8, new JsonArray(null, parts, null, null, null, null, 1)), (10, List(labels)), (17, now), (41, 0), (42, new JsonArray(0, 0, 0, null, 0)),
                (51, $"s:{now:x}|#{id}|0"), (77, new JsonArray()),
            };
            if (o.Files.Count > 0) m.Add((11, files));
            if (o.AnswersSmtp.Length > 0) m.Add((15, o.AnswersSmtp));
            if (sent) m.Add((74, o.Kind == "new" ? 1 : 2));
            return Deep.Sparse(m.ToArray());
        }

        var ops = new List<(string, JsonArray)>();
        // A conversation begins as a draft, also when it is sent at once.
        if (!kept && o.Thread.Length == 0)
            ops.Add((thread, Deep.Sparse((2, new JsonArray(new JsonArray(o.Subject, null, now, thread, new JsonArray(Message(asDraft, false))))))));
        if (!draft || ops.Count == 0)
        {
            var with = new JsonArray(Message(draft ? asDraft : asSent, !draft), o.Answers.Length > 0 ? o.Answers : null, 1);
            if (o.Answers.Length > 0) { with.Add((JsonNode?)null); with.Add(new JsonArray(now)); }
            ops.Add((thread, Deep.Sparse((13, with))));
        }
        await Change(ops, ct);
        return (thread, id);
    }

    private static JsonArray Person(string email, string name) => name.Length > 0 ? new JsonArray(1, email, name) : new JsonArray(1, email);

    private static JsonArray? Persons(List<(string Email, string Name)> l) =>
        l.Count == 0 ? null : new JsonArray(l.Select(p => (JsonNode?)Person(p.Email, p.Name)).ToArray());
}
