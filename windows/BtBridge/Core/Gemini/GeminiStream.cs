using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core.Gemini;

/// <summary>What the stream told about the answer that is being written.</summary>
/// <param name="Text">The whole answer so far, as Google writes it, or null when this message has none.</param>
/// <param name="Done">Nothing more of this answer will come.</param>
public sealed record GeminiNews(string Chat, string Turn, string? Text, string Model, bool Done);

/// <summary>
/// The connection on which Gemini's page gets an answer while it is being written. It is a list of numbered messages, [[5,["base64"]]],
/// and each is a protocol buffer without names. Only the few fields here are read. The others hold, among the rest, where the
/// account is, so a message is never written to the log.
/// </summary>
public sealed partial class GeminiStream
{
    [GeneratedRegex("""\[(\d+),\["([A-Za-z0-9+/=_-]*)"\]\]""")]
    private static partial Regex Message();

    private static readonly int[] Part = { 2, 7, 1, 4, 4 };
    private readonly StringBuilder _rest = new();

    /// <summary>The next piece, which may end in the middle of a message.</summary>
    public List<GeminiNews> Add(string piece)
    {
        _rest.Append(piece);
        var all = _rest.ToString();
        var news = new List<GeminiNews>();
        int end = 0;
        foreach (Match m in Message().Matches(all))
        {
            end = m.Index + m.Length;
            if (Read(m.Groups[2].Value) is { } n) news.Add(n);
        }
        if (end > 0) _rest.Remove(0, end);
        return news;
    }

    /// <summary>One message, or null when it says nothing about an answer.</summary>
    public static GeminiNews? Read(string base64)
    {
        try
        {
            base64 = base64.TrimEnd('=').Replace('-', '+').Replace('_', '/');
            ReadOnlyMemory<byte> all = Convert.FromBase64String(base64 + new string('=', (4 - base64.Length % 4) % 4));
            // The last message of all has only this.
            if (Bytes(all, 2) == null) return Bytes(all, 4) != null ? new GeminiNews("", "", null, "", true) : null;
            if (Bytes(all, Part) is not { } p) return null;
            bool done = Bytes(p, 5, 9) is { } state && Number(state, 1) == 2;
            return new GeminiNews(Words(p, 2, 1), Words(p, 2, 2), Bytes(p, 5, 2, 1) is { } t ? Encoding.UTF8.GetString(t.Span) : null, Words(p, 43).Trim('\u200e', '\u200f', ' '), done);
        }
        catch (FormatException) { return null; }
    }

    // ---------------------------------------------------------------- a protocol buffer

    private static string Words(ReadOnlyMemory<byte> b, params int[] path) => Bytes(b, path) is { } x ? Encoding.UTF8.GetString(x.Span) : "";

    /// <summary>What is in a field inside a field, or null.</summary>
    private static ReadOnlyMemory<byte>? Bytes(ReadOnlyMemory<byte> b, params int[] path)
    {
        foreach (int f in path)
        {
            if (Field(b, f, 2) is not { } x) return null;
            b = x.Bytes;
        }
        return b;
    }

    private static long Number(ReadOnlyMemory<byte> b, int field) => Field(b, field, 0)?.Number ?? 0;

    /// <summary>The first field of this number and kind (0 a number, 2 bytes).</summary>
    private static (ReadOnlyMemory<byte> Bytes, long Number)? Field(ReadOnlyMemory<byte> b, int field, int kind)
    {
        int i = 0;
        while (i < b.Length)
        {
            ulong key = Varint(b.Span, ref i);
            int k = (int)(key & 7);
            ulong value = 0;
            int from = i;
            long size = 0;
            switch (k)
            {
                case 0: value = Varint(b.Span, ref i); break;
                case 1: size = 8; break;
                case 5: size = 4; break;
                case 2:
                    size = (long)Math.Min(Varint(b.Span, ref i), int.MaxValue);
                    from = i;
                    break;
                default: throw new FormatException();
            }
            if (size > b.Length - i) throw new FormatException();
            i += (int)size;
            if (key >> 3 == (ulong)field && k == kind) return (kind == 2 ? b.Slice(from, (int)size) : default, (long)value);
        }
        return null;
    }

    private static ulong Varint(ReadOnlySpan<byte> b, ref int i)
    {
        ulong n = 0;
        for (int shift = 0; shift < 64; shift += 7)
        {
            if (i >= b.Length) throw new FormatException();
            byte c = b[i++];
            n |= (ulong)(c & 127) << shift;
            if (c < 128) return n;
        }
        throw new FormatException();
    }
}

/// <summary>Gemini's own marks in the words of an answer.</summary>
public static partial class GeminiWords
{
    [GeneratedRegex("""<FollowUp\s+label\s*=\s*"(?<l>(?:[^"\\]|\\.)*)"\s+query\s*=\s*"(?<q>(?:[^"\\]|\\.)*)"\s*/?>""")]
    private static partial Regex FollowUp();

    // [cite: 1, 2], [cite_start] and [cite_end]. Its page makes small numbers of them.
    [GeneratedRegex(@"\s?\[cite(?:_start|_end)?(?::[^\]\n]*)?\]")]
    private static partial Regex Cite();

    /// <summary>The answer without the marks, and what it offers to ask next: [what is written on the button, the question].</summary>
    public static (string Text, List<(string Label, string Query)> Next) Clean(string s)
    {
        var next = new List<(string, string)>();
        foreach (Match m in FollowUp().Matches(s)) next.Add((Plain(m.Groups["l"].Value), Plain(m.Groups["q"].Value)));
        s = FollowUp().Replace(s, "");
        // In the middle of the writing a mark may have only begun.
        int cut = s.LastIndexOf('<');
        if (cut >= 0 && s.IndexOf('>', cut) < 0 && ("<FollowUp".StartsWith(s[cut..]) || s[cut..].StartsWith("<FollowUp"))) s = s[..cut];
        return (Cite().Replace(s, "").TrimEnd(), next);
    }

    private static string Plain(string s) => s.Replace("\\\"", "\"").Replace("\\\\", "\\").Trim();

    /// <summary>For comparing what was asked with what the page or Google has: they write line breaks in ways of their own.</summary>
    public static string Bare(string s) => string.Concat(s.Where(c => !char.IsWhiteSpace(c) && c is not ('\u200b' or '\ufeff')));
}

/// <summary>Google's answers to the page's requests: a list of answers, each with the name of the request, and JSON inside it as text.</summary>
public static class GeminiAnswers
{
    /// <summary>The answer to <paramref name="rpc"/>, or null when there isn't one.</summary>
    public static JsonNode? Of(string text, string rpc)
    {
        foreach (var line in text.Split('\n'))
        {
            if (!line.StartsWith('[')) continue;
            try
            {
                if (JsonNode.Parse(line, null, new JsonDocumentOptions { MaxDepth = 256 }) is not JsonArray all) continue;
                foreach (var x in all)
                {
                    if (x is not JsonArray { Count: > 2 } a || a[0]?.ToString() != "wrb.fr" || a[1]?.ToString() != rpc) continue;
                    if (a[2] is JsonValue inner) return JsonNode.Parse(inner.ToString(), null, new JsonDocumentOptions { MaxDepth = 256 });
                    // Nothing to say, and no number of a mistake beside it: it was done.
                    if (a.Count < 6 || a[5] == null) return new JsonArray();
                }
            }
            catch (JsonException) { }
        }
        return null;
    }

    /// <summary>The number that Google gives for why it didn't answer (5: there is no such thing), or 0.</summary>
    public static long Wrong(string text, string rpc)
    {
        foreach (var line in text.Split('\n'))
        {
            if (!line.StartsWith('[')) continue;
            try
            {
                if (JsonNode.Parse(line, null, new JsonDocumentOptions { MaxDepth = 256 }) is not JsonArray all) continue;
                foreach (var x in all)
                    if (x is JsonArray { Count: > 5 } a && a[0]?.ToString() == "wrb.fr" && a[1]?.ToString() == rpc && a[5] is JsonArray { Count: > 0 } why && why[0] is JsonValue v && v.TryGetValue<long>(out var n)) return n;
            }
            catch (JsonException) { }
        }
        return 0;
    }
}
