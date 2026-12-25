using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;
using System.Xml;
using System.Xml.Linq;

namespace BtBridge.Core;

/// <summary>
/// The paragraphs of a part of a Word document, out of the XML that Word gives for it (Range.WordOpenXML), with how they look. Asking Word
/// for the same things one by one takes seconds; this is one question. Knows nothing of Word itself (WordDoc.cs).
/// </summary>
internal static class WordXml
{
    private static readonly XNamespace W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static readonly XNamespace R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static readonly XNamespace Mc = "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private const string Pkg = "http://schemas.microsoft.com/office/2006/xmlPackage";

    /// <summary>Something that stands in the text and isn't text: a picture, a sign, the number of a note.</summary>
    public const char Thing = '\uFFFC';

    public sealed class Para
    {
        /// <summary>As the phone shows it: a line break is \n. Every sign is one sign of Word's own text.</summary>
        public string Text = "";
        /// <summary>For the phone (PROTOCOL.md section 7, "word"), still without its mark and the sign of its list.</summary>
        public readonly JsonObject Json = new();
        /// <summary>The end of a row of a table. Word counts it as a paragraph too.</summary>
        public bool RowEnd;
        public bool InList;
    }

    /// <summary>How letters look. Hebrew letters have a boldness and a size of their own ("Cs").</summary>
    private struct Looks
    {
        public bool B, BCs, I, ICs, U, S, Rtl, Hidden;
        public string? Color, High;
        public double Size, SizeCs;
    }

    private sealed record Style(string Id, string Type, string Name, string? Base, XElement? Letters, XElement? Paragraph);

    private sealed class Reader
    {
        public readonly Dictionary<string, Style> Styles = new();
        public readonly Dictionary<string, string> Links = new();
        public Looks Plain;
        public string? Usual;
        public readonly List<Para> Out = new();
    }

    public static List<Para> Read(string xml)
    {
        var r = new Reader { Plain = new Looks { Size = 10, SizeCs = 10 } };
        XElement? body = null;
        using (var x = XmlReader.Create(new StringReader(xml), new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, MaxCharactersInDocument = 0 }))
        {
            // Pictures come along too, and may be most of it: those parts are passed over.
            while (!x.EOF)
            {
                if (x.NodeType != XmlNodeType.Element || x.LocalName != "part" || x.NamespaceURI != Pkg) { x.Read(); continue; }
                var name = x.GetAttribute("name", Pkg) ?? "";
                if (name is not ("/word/document.xml" or "/word/styles.xml" or "/word/_rels/document.xml.rels")) { x.Skip(); continue; }
                var part = (XElement)XNode.ReadFrom(x);
                if (name == "/word/document.xml") body = part.Descendants(W + "body").FirstOrDefault();
                else if (name == "/word/styles.xml") ReadStyles(r, part);
                else
                    foreach (var l in part.Descendants().Where(e => e.Name.LocalName == "Relationship" && (string?)e.Attribute("TargetMode") == "External"))
                        r.Links[(string?)l.Attribute("Id") ?? ""] = (string?)l.Attribute("Target") ?? "";
            }
        }
        if (body != null) Blocks(r, body, -1, 0);
        return r.Out;
    }

    private static string? Val(XElement? e) => (string?)e?.Attribute(W + "val");

    private static bool On(XElement e) => Val(e) is not ("0" or "false" or "off" or "none");

    private static void ReadStyles(Reader r, XElement part)
    {
        if (part.Descendants(W + "rPrDefault").FirstOrDefault()?.Element(W + "rPr") is { } d) Put(ref r.Plain, d);
        foreach (var s in part.Descendants(W + "style"))
        {
            var id = (string?)s.Attribute(W + "styleId") ?? "";
            var type = (string?)s.Attribute(W + "type") ?? "";
            r.Styles[id] = new Style(id, type, Val(s.Element(W + "name")) ?? "", Val(s.Element(W + "basedOn")), s.Element(W + "rPr"), s.Element(W + "pPr"));
            if (type == "paragraph" && (string?)s.Attribute(W + "default") is "1" or "true") r.Usual = id;
        }
    }

    /// <summary>The style and those that it is based on, the farthest first.</summary>
    private static List<Style> Chain(Reader r, string? id)
    {
        var l = new List<Style>();
        while (id != null && l.Count < 12 && r.Styles.TryGetValue(id, out var s)) { l.Insert(0, s); id = s.Base; }
        return l;
    }

    private static void Put(ref Looks k, XElement? rPr)
    {
        if (rPr == null) return;
        foreach (var e in rPr.Elements())
        {
            if (e.Name.Namespace != W) continue;
            switch (e.Name.LocalName)
            {
                case "b": k.B = On(e); break;
                case "bCs": k.BCs = On(e); break;
                case "i": k.I = On(e); break;
                case "iCs": k.ICs = On(e); break;
                case "u": k.U = On(e); break;
                case "strike" or "dstrike": k.S = On(e); break;
                case "rtl" or "cs": k.Rtl = On(e); break;
                case "vanish": k.Hidden = On(e); break;
                case "color": k.Color = Val(e) is { Length: 6 } c ? c.ToUpperInvariant() : null; break;
                case "highlight": k.High = Marker(Val(e)); break;
                case "sz": k.Size = Half(e, k.Size); break;
                case "szCs": k.SizeCs = Half(e, k.SizeCs); break;
            }
        }
    }

    private static double Half(XElement e, double was) => double.TryParse(Val(e), NumberStyles.Float, CultureInfo.InvariantCulture, out var v) && v > 0 ? v / 2 : was;

    private static string? Marker(string? name) => name switch
    {
        "yellow" => "FFFF00", "green" => "00FF00", "cyan" => "00FFFF", "magenta" => "FF00FF", "blue" => "0000FF", "red" => "FF0000",
        "darkBlue" => "000080", "darkCyan" => "008080", "darkGreen" => "008000", "darkMagenta" => "800080", "darkRed" => "800000",
        "darkYellow" => "808000", "darkGray" => "808080", "lightGray" => "C0C0C0", "black" => "000000", "white" => "FFFFFF",
        _ => null,
    };

    /// <param name="cell">The place in the row of the table that all of this is in, or -1.</param>
    private static void Blocks(Reader r, XElement parent, int cell, int depth)
    {
        foreach (var e in parent.Elements())
        {
            if (e.Name == W + "p") r.Out.Add(Paragraph(r, e, cell));
            else if (e.Name == W + "tbl")
            {
                bool rtl = e.Element(W + "tblPr")?.Element(W + "bidiVisual") is { } side && On(side);
                foreach (var row in Rows(e))
                {
                    int i = 0;
                    // A table inside a table: all of it is in the cell of the outer one.
                    foreach (var c in Cells(row)) { Blocks(r, c, depth == 0 ? i : cell, depth + 1); i++; }
                    var end = new Para { RowEnd = true };
                    end.Json["k"] = depth == 0 ? "row" : "none";
                    if (depth > 0) end.Json["c"] = cell;
                    if (rtl) end.Json["rtl"] = true;
                    r.Out.Add(end);
                }
            }
            else if (IsWrap(e)) Blocks(r, e, cell, depth);
        }
    }

    /// <summary>Something around the content, that itself isn't seen.</summary>
    private static bool IsWrap(XElement e) => e.Name.Namespace == W && e.Name.LocalName is "sdt" or "sdtContent" or "customXml" or "smartTag" or "ins" or "moveTo";

    private static IEnumerable<XElement> Rows(XElement t) => t.Elements().SelectMany(e => e.Name == W + "tr" ? new[] { e } : IsWrap(e) ? Rows(e) : Array.Empty<XElement>());

    private static IEnumerable<XElement> Cells(XElement t) => t.Elements().SelectMany(e => e.Name == W + "tc" ? new[] { e } : IsWrap(e) ? Cells(e) : Array.Empty<XElement>());

    private static Para Paragraph(Reader r, XElement p, int cell)
    {
        var para = new Para();
        var pPr = p.Element(W + "pPr");
        var chain = Chain(r, Val(pPr?.Element(W + "pStyle")) ?? r.Usual);
        var looks = r.Plain;
        foreach (var s in chain) Put(ref looks, s.Letters);

        // The nearest one that says something.
        XElement? Said(string what) => pPr?.Element(W + what) ?? chain.AsEnumerable().Reverse().Select(s => s.Paragraph?.Element(W + what)).FirstOrDefault(x => x != null);
        bool rtl = Said("bidi") is { } bidi && On(bidi);
        // In a paragraph from right to left, "left" in the file is the side where it begins.
        var align = Val(Said("jc")) switch
        {
            "center" => "c",
            "both" or "distribute" or "lowKashida" or "mediumKashida" or "highKashida" or "thaiDistribute" => "j",
            "right" or "end" => rtl ? "l" : "r",
            _ => rtl ? "r" : "l",
        };
        para.Json["al"] = align;
        if (rtl) para.Json["rtl"] = true;
        if (cell >= 0) para.Json["c"] = cell;
        if (KindOf(chain) is { } kind) para.Json["st"] = kind;
        if (Said("numPr") is { } num && Val(num.Element(W + "numId")) is { } id && id != "0")
        {
            para.InList = true;
            if (int.TryParse(Val(num.Element(W + "ilvl")), out var level) && level > 0) para.Json["in"] = Math.Min(level, 8);
        }

        var runs = new JsonArray();
        var all = new StringBuilder();
        var last = "";
        void Add(string text, Looks k, string? link)
        {
            if (text.Length == 0 || k.Hidden) return;
            var o = new JsonObject();
            if (k.Rtl ? k.BCs : k.B) o["b"] = true;
            if (k.Rtl ? k.ICs : k.I) o["i"] = true;
            if (k.U) o["u"] = true;
            if (k.S) o["s"] = true;
            if (k.Color != null) o["c"] = k.Color;
            if (k.High != null) o["m"] = k.High;
            o["z"] = k.Rtl ? k.SizeCs : k.Size;
            if (link != null) o["a"] = link;
            all.Append(text);
            // Word cuts a line into many pieces that look the same.
            var same = o.ToJsonString();
            if (same == last && runs[^1] is JsonObject before) before["t"] = before["t"]!.GetValue<string>() + text;
            else { o["t"] = text; runs.Add(o); last = same; }
        }
        Inside(r, p, looks, null, Add);
        para.Text = all.ToString();
        para.Json["x"] = runs;
        return para;
    }

    private static string? KindOf(List<Style> chain)
    {
        foreach (var s in chain.AsEnumerable().Reverse())
        {
            // The names are in English in the file in every language of Word.
            var n = s.Name.ToLowerInvariant();
            if (n.StartsWith("heading ", StringComparison.Ordinal) && n.Length == 9 && n[8] is >= '1' and <= '9') return "h" + n[8];
            if (n is "title" or "subtitle") return n;
        }
        return null;
    }

    private static void Inside(Reader r, XElement parent, Looks looks, string? link, Action<string, Looks, string?> add)
    {
        foreach (var e in parent.Elements())
        {
            if (e.Name == W + "r")
            {
                var k = looks;
                var rPr = e.Element(W + "rPr");
                foreach (var s in Chain(r, Val(rPr?.Element(W + "rStyle")))) Put(ref k, s.Letters);
                Put(ref k, rPr);
                add(string.Concat(e.Elements().Select(Sign)), k, link);
            }
            else if (e.Name == W + "hyperlink")
                Inside(r, e, looks, (string?)e.Attribute(R + "id") is { } id && r.Links.TryGetValue(id, out var to) ? to : link, add);
            else if (e.Name == W + "fldSimple" || IsWrap(e)) Inside(r, e, looks, link, add);
        }
    }

    /// <summary>What one part of a run puts in the text. As many signs as Word's own text has for it.</summary>
    private static string Sign(XElement e)
    {
        if (e.Name == Mc + "AlternateContent") return e.Element(Mc + "Choice")?.Elements().Select(Sign).FirstOrDefault(s => s.Length > 0) ?? "";
        if (e.Name.Namespace != W) return "";
        return e.Name.LocalName switch
        {
            "t" => e.Value,
            "tab" or "ptab" => "\t",
            "cr" => "\n",
            "br" => (string?)e.Attribute(W + "type") is "page" or "column" ? "\f" : "\n",
            "noBreakHyphen" => "\u2011",
            "softHyphen" => "\u00AD",
            "sym" or "footnoteReference" or "endnoteReference" or "object" => Thing.ToString(),
            // One that floats beside the text isn't in it.
            "drawing" => e.Elements().Any(x => x.Name.LocalName == "inline") ? Thing.ToString() : "",
            _ => "",
        };
    }

    /// <summary>Whether this is really what Word has there. When it isn't, a place in one isn't the same place in the other, and nothing is written by it.</summary>
    public static bool Same(string mine, string word)
    {
        if (mine.Length != word.Length) return false;
        for (int i = 0; i < mine.Length; i++)
        {
            char w = word[i] switch { '\v' => '\n', '\u001e' => '\u2011', '\u001f' => '\u00AD', '\u000e' => '\f', var c => c };
            if (mine[i] != Thing && mine[i] != w) return false;
        }
        return true;
    }
}
