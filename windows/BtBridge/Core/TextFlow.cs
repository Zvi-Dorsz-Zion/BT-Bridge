using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>
/// Writes the words of a page down as lines: paragraphs, headings, lists, tables and code (PROTOCOL.md section 7, "outline" and "chat"). The
/// page doesn't tell where a paragraph ends, and a bold word in the middle of one comes as a thing by itself. So what begins on the line
/// where the last one ended goes on with it. <paramref name="put"/> adds a line of a kind to the list, and gives it back to be filled.
/// </summary>
internal sealed class TextFlow(Func<string, JsonObject> put)
{
    // The words of the page's own roles, in English and in Hebrew.
    private static readonly string[] Strong = { "strong", "חשוב" }, Slanted = { "emphasis", "הדגשה" }, Code = { "code", "קוד" }, Headings = { "heading", "כותרת" };

    public static bool IsStrong(string role) => Strong.Contains(role);
    public static bool IsSlanted(string role) => Slanted.Contains(role);
    public static bool IsCode(string role) => Code.Contains(role);
    public static bool IsHeading(string role) => Headings.Contains(role);

    /// <summary>Windows puts signs of direction around it.</summary>
    public static string Role(string s) => s.Trim('\u200e', '\u200f', '\u202a', '\u202b', '\u202c', ' ').ToLowerInvariant();

    private JsonArray? _runs;
    private JsonObject? _run;
    private double _bottom;
    private string _gap = "", _kind = "p";
    private string? _mark;
    private int _level;
    private bool _table;

    /// <summary>What comes next isn't of the same paragraph.</summary>
    public void Break() { _runs = null; _run = null; _gap = ""; }

    /// <summary>Beside each other, and not one word: the cells of a table, or parts that the page puts in one line.</summary>
    public void Gap() => _gap = _table ? " | " : " ";

    /// <summary>A piece of text and its place on the screen. <paramref name="press"/>: the number of a link that is pressed on the computer.</summary>
    public void Words(string text, double top, double bottom, bool bold, bool slanted, bool code, string? link, int press = -1)
    {
        if (text.Length == 0) return;
        if (_runs == null || top >= _bottom - 4)
        {
            if (text.Trim().Length == 0) return;
            var o = put(_kind);
            if (_mark != null) o["m"] = _mark;
            if (_level > 0) o["in"] = _level;
            // The next lines of the same item of a list have no mark of their own.
            if (_mark != null) _mark = "";
            o["x"] = _runs = new JsonArray();
            _run = null;
            _bottom = bottom;
            text = text.TrimStart();
        }
        else
        {
            if (_gap.Length > 0 && _run?["t"]!.GetValue<string>() is { Length: > 0 } last && !char.IsWhiteSpace(last[^1]) && !char.IsWhiteSpace(text[0])) text = _gap + text;
            _bottom = Math.Max(_bottom, bottom);
        }
        _gap = "";
        if (_run != null && press < 0 && _run["l"] == null && (_run["b"] != null) == bold && (_run["i"] != null) == slanted && (_run["c"] != null) == code && _run["a"]?.GetValue<string>() == link)
        {
            _run["t"] = _run["t"]!.GetValue<string>() + text;
            return;
        }
        _run = new JsonObject { ["t"] = text };
        if (bold) _run["b"] = true;
        if (slanted) _run["i"] = true;
        if (code) _run["c"] = true;
        if (link != null) _run["a"] = link;
        if (press >= 0) _run["l"] = press;
        _runs!.Add(_run);
    }

    public void Heading(Action inside) => Apart("h", _table, inside);

    public void Table(Action inside) => Apart("row", true, inside);

    private void Apart(string kind, bool table, Action inside)
    {
        Break();
        var was = (_kind, _table);
        (_kind, _table) = (kind, table);
        inside();
        (_kind, _table) = was;
        Break();
    }

    public void List(Action inside)
    {
        Break();
        _level++;
        inside();
        _level--;
        Break();
    }

    /// <summary>One item of a list. <paramref name="mark"/>: what stands before it, null when the page doesn't write anything there.</summary>
    public void Item(string? mark, Action inside)
    {
        Break();
        var was = (_kind, _mark);
        (_kind, _mark) = ("li", mark ?? "•");
        inside();
        (_kind, _mark) = was;
        Break();
    }

    /// <summary>What a list writes before its item, or null when it is a part of the text.</summary>
    public static string? Mark(string s)
    {
        if (Regex.IsMatch(s, @"^\s*[•◦▪‣○■]\s*$")) return "•";
        return Regex.Match(s, @"^[\s.)]*(\d{1,4})[\s.)]*$") is { Success: true } m && s.Trim().Length > m.Groups[1].Length ? m.Groups[1].Value + "." : null;
    }

    /// <summary>A word of code inside the text, or a block of lines.</summary>
    public void Block(IEnumerable<(string Text, double Top, double Bottom)> pieces, double top, double bottom, bool bold)
    {
        var text = new System.Text.StringBuilder();
        double end = double.NaN;
        foreach (var k in pieces)
        {
            if (k.Top >= end - 4 && (text.Length == 0 || text[^1] != '\n')) text.Append('\n');
            text.Append(k.Text);
            end = double.IsNaN(end) ? k.Bottom : Math.Max(end, k.Bottom);
        }
        var s = text.ToString().Trim('\n');
        if (!s.Contains('\n')) { Words(s, top, bottom, bold, false, true, null); return; }
        Break();
        put("code")["t"] = s;
    }
}
