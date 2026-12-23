using System.Text.Json.Nodes;

namespace BtBridge.Core.GoogleMail;

/// <summary>Whose mail it is.</summary>
public sealed record MailUser(string Email, string Name);

/// <summary>A file that goes out with a message. <see cref="Token"/> is what the source gave for it when it was uploaded.</summary>
public sealed record MailFile(string Name, string Type, long Size, string Token);

/// <summary>A message to send, or to keep as a draft.</summary>
public sealed class OutMail
{
    /// <summary>The phone's own name for it. The same name twice is the same message, so nothing is sent twice when the link drops.</summary>
    public string Key = "";
    public List<(string Email, string Name)> To = new(), Cc = new(), Bcc = new();
    public string Subject = "", Html = "", Quote = "";
    /// <summary>"new", "reply" or "forward".</summary>
    public string Kind = "new";
    /// <summary>The conversation it belongs to, and the message in it that it answers. Empty for a new one.</summary>
    public string Thread = "", Answers = "", AnswersSmtp = "";
    /// <summary>A draft that is already kept, which this one takes the place of.</summary>
    public string DraftThread = "", DraftId = "";
    public List<MailFile> Files = new();
}

/// <summary>
/// Where mail comes from. The phone's app and <see cref="MailService"/> know only this, so another way (Google's official
/// interface) can be added later without changing them. All that it returns is in the words of the phone's messages:
/// <para>a row (a conversation in a list): th id, s subject, sn first words, t time, at files [[name, type]],
/// m messages [{id, f address, n name, t time, l labels}]</para>
/// <para>a message: id, f, n, to/cc/bcc [[address, name]], s, t, h html, q the quoted part, smtp, at files [{n, ty, sz, u address}]</para>
/// Labels: ^i inbox, ^u not read, ^t star, ^r draft, ^f sent, ^k trash, ^s spam, ^x_… the user's own.
/// Fails with a <see cref="RemoteException"/>; its code is "login" when someone has to sign in.
/// </summary>
public interface IMailSource : IDisposable
{
    bool Alive { get; }
    Task<MailUser> OpenAsync(CancellationToken ct);

    /// <summary>
    /// The newest conversations of a folder (@inbox, @primary, @promo, @social, @updates, @forums, @starred, @important, @sent, @drafts,
    /// @all, @spam, @trash or @label:id), or those that fit a search in the words of Gmail's own search box.
    /// </summary>
    /// <param name="before">Only what is older than this moment (milliseconds), or 0.</param>
    Task<MailList> ListAsync(string query, int count, long before, CancellationToken ct);

    /// <summary>The parts of the inbox that this account has beside the first one: @promo and so on.</summary>
    Task<List<string>> TabsAsync(CancellationToken ct);

    Task<JsonArray> ThreadAsync(string thread, IReadOnlyList<string> messages, CancellationToken ct);

    /// <summary>read, unread, star, unstar, archive, inbox, trash, spam, notspam, label or unlabel.</summary>
    Task ActAsync(string what, string label, IReadOnlyList<(string Thread, IReadOnlyList<string> Messages)> on, CancellationToken ct);

    Task<MailFile> UploadAsync(string name, string type, byte[] data, CancellationToken ct);

    /// <summary>Returns the conversation and the message that it became.</summary>
    Task<(string Thread, string Id)> SendAsync(OutMail m, bool draft, CancellationToken ct);
}

/// <param name="Labels">The user's own labels: [[id, name]].</param>
/// <param name="Unread">How many conversations are not read, by label.</param>
public sealed record MailList(List<JsonObject> Rows, List<(string Id, string Name)> Labels, Dictionary<string, long> Unread);

/// <summary>Reading arrays inside arrays without names, where anything may be missing.</summary>
internal static class Deep
{
    public static JsonNode? At(this JsonNode? n, params int[] path)
    {
        foreach (int i in path)
        {
            if (n is not JsonArray a || i >= a.Count) return null;
            n = a[i];
        }
        return n;
    }

    public static IEnumerable<JsonNode?> All(this JsonNode? n) => n as JsonArray ?? Enumerable.Empty<JsonNode?>();

    public static string Str(this JsonNode? n) => n is JsonValue v ? v.TryGetValue<string>(out var s) ? s : v.ToJsonString() : "";

    public static long Long(this JsonNode? n) =>
        n is JsonValue v ? v.TryGetValue<long>(out var l) ? l : v.TryGetValue<double>(out var d) ? (long)d : long.TryParse(v.ToString(), out l) ? l : 0 : 0;

    /// <summary>An array with something in only a few of its places.</summary>
    public static JsonArray Sparse(params (int At, JsonNode? What)[] parts)
    {
        var a = new JsonArray();
        foreach (var (at, what) in parts.OrderBy(p => p.At))
        {
            while (a.Count < at) a.Add((JsonNode?)null);
            a.Add(what);
        }
        return a;
    }
}
