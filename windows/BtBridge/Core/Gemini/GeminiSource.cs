using System.Text.Json.Nodes;
using BtBridge.Core.GoogleMail;

namespace BtBridge.Core.Gemini;

/// <summary>A question from the phone. <see cref="Chat"/> and <see cref="Mode"/> are empty for a new conversation and for the page's own choice.</summary>
public sealed class GeminiAsk
{
    public string Chat = "", Text = "", Mode = "";
    public readonly List<(string Name, string Type, byte[] Data)> Files = new();
}

/// <summary>A question and its answer. The names of the fields are those of PROTOCOL.md, section 14.</summary>
public sealed record GeminiTurn(string Chat, string Id, string Question, string Answer, string Model, long Time, List<(string Name, string Type)> Files)
{
    public JsonObject ToJson()
    {
        var (text, next) = GeminiWords.Clean(Answer);
        return new JsonObject
        {
            ["id"] = Id, ["q"] = Question, ["a"] = text, ["m"] = Model, ["at"] = Time,
            ["f"] = new JsonArray(Files.Select(f => (JsonNode?)new JsonArray(f.Name, f.Type)).ToArray()),
            ["next"] = new JsonArray(next.Select(n => (JsonNode?)new JsonArray(n.Label, n.Query)).ToArray()),
        };
    }

    /// <summary>From one member of Google's own list.</summary>
    public static GeminiTurn? Of(JsonNode? t)
    {
        string chat = t.At(0, 0).Str(), id = t.At(0, 1).Str();
        if (chat.Length == 0 || id.Length == 0) return null;
        var files = t.At(2, 0, 4, 0, 3).All().Select(f => (f.At(2).Str(), f.At(11).Str())).Where(f => f.Item1.Length > 0).ToList();
        return new GeminiTurn(chat, id, t.At(2, 0, 0).Str(), t.At(3, 0, 0, 1, 0).Str(), t.At(3, 21).Str().Trim('\u200e', '\u200f', ' '), t.At(4, 0).Long() * 1000, files);
    }
}

/// <summary>Where the conversations come from. The service knows only this, so the way of getting them can be changed, and tests have one of their own.</summary>
public interface IGemini : IDisposable
{
    bool Alive { get; }
    /// <summary>Throws a <see cref="RemoteException"/> with "login" when nobody is signed in, and "consent" when the filter asks for something first.</summary>
    Task OpenAsync(CancellationToken ct);
    /// <summary>Opens the whole page, for a question that will come soon.</summary>
    Task WarmAsync(CancellationToken ct);
    /// <summary>Closes the whole page when it wasn't needed for a while.</summary>
    void Rest();

    /// <summary>[id, title, time], the newest first. <paramref name="more"/>: from an earlier list, or empty.</summary>
    Task<(List<(string Id, string Title, long Time)> Chats, string More)> ListAsync(int count, string more, CancellationToken ct);
    /// <summary>The newest first.</summary>
    Task<(List<GeminiTurn> Turns, string More)> ChatAsync(string chat, int count, string more, CancellationToken ct);
    /// <summary>[id, name, what it is for, chosen]. Only what this account may choose.</summary>
    Task<List<(string Id, string Name, string About, bool On)>> ModesAsync(CancellationToken ct);

    /// <param name="going">Called just before it goes out. A failure before that says for certain that it wasn't sent.</param>
    /// <param name="said">The conversation, the answer so far and the model.</param>
    Task<GeminiTurn> SendAsync(GeminiAsk ask, Action going, Action<string, string, string> said, CancellationToken ct);
    Task StopAsync(CancellationToken ct);
    /// <summary>A question that may have gone out since that moment (milliseconds), or null when it didn't.</summary>
    Task<GeminiTurn?> FindAsync(string chat, string text, long since, CancellationToken ct);

    Task RenameAsync(string chat, string title, CancellationToken ct);
    Task DeleteAsync(string chat, CancellationToken ct);
}
