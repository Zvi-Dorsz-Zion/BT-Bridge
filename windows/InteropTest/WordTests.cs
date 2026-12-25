using System.Text.Json.Nodes;
using BtBridge.Core;

/// <summary>
/// "wordtest": reading Word's XML, without Word (PROTOCOL.md section 7, "word").
/// "wordtest PATH": also on a document that is open in Word now. It is changed there and everything is undone, and nothing is saved. Only
/// for a document that was made for this: with a heading, a bold word in the second paragraph, a link in the third, and a table.
/// </summary>
static class WordTests
{
    private const string Body = """
        <w:p><w:pPr><w:pStyle w:val="1"/><w:bidi/></w:pPr><w:r><w:rPr><w:rtl/></w:rPr><w:t>כותרת</w:t></w:r></w:p>
        <w:p><w:pPr><w:bidi/><w:jc w:val="right"/></w:pPr><w:r><w:rPr><w:b/><w:rtl/></w:rPr><w:t xml:space="preserve">לא מודגש </w:t></w:r><w:r><w:rPr><w:bCs/><w:color w:val="c00000"/><w:rtl/></w:rPr><w:t>מוד</w:t></w:r><w:r><w:rPr><w:bCs/><w:color w:val="C00000"/><w:rtl/></w:rPr><w:t>גש</w:t></w:r><w:r><w:br/><w:t>b</w:t><w:tab/></w:r></w:p>
        <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="3"/></w:numPr></w:pPr><w:hyperlink r:id="rId5"><w:r><w:t>link</w:t></w:r></w:hyperlink><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:t>7</w:t></w:r><w:r><w:rPr><w:vanish/></w:rPr><w:t>hidden</w:t></w:r><w:r><w:drawing><wp:inline xmlns:wp="x"/></w:drawing></w:r></w:p>
        <w:tbl><w:tblPr><w:bidiVisual/></w:tblPr><w:tr><w:tc><w:p/></w:tc><w:tc><w:p><w:r><w:t>x</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p/></w:tc></w:tr></w:tbl><w:p/></w:tc></w:tr></w:tbl>
        <w:sectPr/>
        """;

    private static string Xml(string body) => $"""
        <?xml version="1.0" standalone="yes"?><pkg:package xmlns:pkg="http://schemas.microsoft.com/office/2006/xmlPackage">
        <pkg:part pkg:name="/word/_rels/document.xml.rels"><pkg:xmlData><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId5" Target="https://a.b/" TargetMode="External"/></Relationships></pkg:xmlData></pkg:part>
        <pkg:part pkg:name="/word/document.xml"><pkg:xmlData><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><w:body>{body}</w:body></w:document></pkg:xmlData></pkg:part>
        <pkg:part pkg:name="/word/media/a.png"><pkg:binaryData>AAAA</pkg:binaryData></pkg:part>
        <pkg:part pkg:name="/word/styles.xml"><pkg:xmlData><w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val="22"/><w:szCs w:val="24"/></w:rPr></w:rPrDefault></w:docDefaults>
        <w:style w:type="paragraph" w:default="1" w:styleId="a"><w:name w:val="Normal"/></w:style>
        <w:style w:type="paragraph" w:styleId="1"><w:name w:val="heading 1"/><w:basedOn w:val="a"/><w:rPr><w:b/><w:bCs/><w:szCs w:val="36"/></w:rPr></w:style></w:styles></pkg:xmlData></pkg:part></pkg:package>
        """;

    public static async Task<int> Run(string? path)
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }

        var p = WordXml.Read(Xml(Body));
        // The rows of the tables are counted: one of the outer table, and one of the table inside of it.
        Check("WORD-COUNT", p.Count == 9, p.Count.ToString());
        Check("WORD-HEAD", p[0].Json["st"]!.GetValue<string>() == "h1" && p[0].Json["x"]![0]!["b"] != null && p[0].Json["x"]![0]!["z"]!.GetValue<double>() == 18 && p[0].Json["al"]!.GetValue<string>() == "r");
        var x = p[1].Json["x"]!.AsArray();
        Check("WORD-HEBREW-BOLD", x.Count == 3 && x[0]!["b"] == null && x[1]!["b"] != null && x[1]!["t"]!.GetValue<string>() == "מודגש" && x[2]!["z"]!.GetValue<double>() == 11, x.ToJsonString());
        Check("WORD-SIDE", p[1].Json["al"]!.GetValue<string>() == "l" && p[1].Text.EndsWith("\nb\t"));
        Check("WORD-LIST", p[2].InList && p[2].Json["in"]!.GetValue<int>() == 1 && p[2].Text == "link7\uFFFC" && p[2].Json["x"]![0]!["a"]!.GetValue<string>() == "https://a.b/", p[2].Text);
        Check("WORD-TABLE", p[3].Json["c"]!.GetValue<int>() == 0 && p[4].Json["c"]!.GetValue<int>() == 1 && p[6].Json["k"]!.GetValue<string>() == "none" && p[7].Json["c"]!.GetValue<int>() == 1 && p[8].Json["k"]!.GetValue<string>() == "row" && p[8].Json["rtl"] != null);
        Check("WORD-SAME", WordXml.Same("a\nb\uFFFC", "a\vb/") && !WordXml.Same("ab", "ac") && !WordXml.Same("ab", "abc"));
        var s = WordDoc.Split("א\rב\r\aג\r\a\r\aד\r");
        Check("WORD-SPLIT", s.SequenceEqual(new[] { "א", "ב", "ג", "", "ד" }), string.Join("|", s));
        bool Stale(string[] t, int at, string of) { try { WordDoc.Place(t, at, WordDoc.Mark(of)); return false; } catch (RemoteException ex) { return ex.Code == "stale"; } }
        Check("WORD-PLACE", WordDoc.Place(s, 1, WordDoc.Mark("ב")) == 1 && WordDoc.Place(s, 0, WordDoc.Mark("ד")) == 4 && Stale(s, 0, "ה") && Stale(new[] { "x", "x", "y" }, 2, "x"));
        if (path == null) return fails == 0 ? 0 : 1;

        // ---- a document that is open in Word
        var h = new IntPtr((await WordDoc.FindAsync(path))["h"]!.GetValue<long>());
        int steps = 0;
        async Task<JsonObject> Page(int at = 0) => await WordDoc.ReadAsync(h, at, 40, null, false);
        async Task<JsonObject> Do(int i, string a, string v, int from = 0, int len = 0)
        {
            var para = (await Page())["items"]![i]!;
            var r = await WordDoc.DoAsync(h, new JsonObject { ["a"] = a, ["p"] = i, ["r"] = para["r"]!.GetValue<string>(), ["from"] = from, ["len"] = len, ["v"] = v });
            steps++;
            return r;
        }
        static string Text(JsonNode page, int i) => string.Concat(page["items"]![i]!["x"]!.AsArray().Select(r => r!["t"]!.GetValue<string>()));
        var clock = System.Diagnostics.Stopwatch.StartNew();
        var before = await Page();
        Console.WriteLine($"one page: {clock.ElapsedMilliseconds} ms, {before.ToJsonString().Length} chars, {before["items"]!.AsArray().Count} of {before["count"]}");
        Check("LIVE-WHOLE", before["items"]!.AsArray().All(i => i!["ro"] == null));
        Check("LIVE-NOTHING-NEW", (await WordDoc.ReadAsync(h, 0, 40, before["tag"]!.GetValue<string>(), false))["same"] != null);

        var old = Text(before, 1);
        await Do(1, "text", "חדש", 0, 5);
        Check("LIVE-TEXT", Text(await Page(), 1) == "חדש" + old[5..]);
        await Do(1, "bold", "1", 0, 3);
        var runs = (await Page())["items"]![1]!["x"]!;
        Check("LIVE-HEBREW-BOLD", runs[0]!["b"] != null && runs[0]!["t"]!.GetValue<string>().StartsWith("חדש"), runs.ToJsonString());
        await Do(1, "color", "1F4E79", 0, 3);
        await Do(1, "size", "20", 0, 3);
        runs = (await Page())["items"]![1]!["x"]!;
        Check("LIVE-COLOR-SIZE", runs[0]!["c"]?.GetValue<string>() == "1F4E79" && runs[0]!["z"]!.GetValue<double>() == 20, runs.ToJsonString());
        foreach (var side in new[] { "l", "r", "c", "j" })
        {
            await Do(1, "align", side);
            Check("LIVE-SIDE-" + side, (await Page())["items"]![1]!["al"]!.GetValue<string>() == side);
        }
        await Do(1, "style", "h2");
        Check("LIVE-STYLE", (await Page())["items"]![1]!["st"]?.GetValue<string>() == "h2");
        await Do(1, "list", "dots");
        Check("LIVE-LIST", (await Page())["items"]![1]!["li"]?.GetValue<string>() == "•");
        int count = before["count"]!.GetValue<int>();
        Check("LIVE-NEW-PARAGRAPH", (await Do(1, "text", "\n", 3))["count"]!.GetValue<int>() == count + 1 && Text(await Page(), 1) == "חדש");

        // After the link, whose address is hidden in the paragraph. It is the fourth now.
        var link = Text(await Page(), 3);
        await Do(3, "text", "ה", link.Length - 1, 1);
        Check("LIVE-AFTER-LINK", Text(await Page(), 3) == link[..^1] + "ה");
        try
        {
            await WordDoc.DoAsync(h, new JsonObject { ["a"] = "text", ["p"] = 1, ["r"] = "000000000000", ["from"] = 0, ["len"] = 0, ["v"] = "x" });
            Check("LIVE-STALE", false);
        }
        catch (RemoteException ex) { Check("LIVE-STALE", ex.Code == "stale"); }

        int undone = 0;
        while (undone < steps * 3 && (await Page())["items"]!.ToJsonString() != before["items"]!.ToJsonString())
        {
            await WordDoc.DoAsync(h, new JsonObject { ["a"] = "undo" });
            undone++;
        }
        Check("LIVE-UNDO", (await Page())["items"]!.ToJsonString() == before["items"]!.ToJsonString(), "not as before");
        // An alignment to the side may need two, when the document isn't in front of Word's others.
        Console.WriteLine($"{steps} changes, {undone} steps back");
        return fails == 0 ? 0 : 1;
    }
}
