using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace BtBridge.Core;

/// <summary>One thing in a window, as the accessibility interface tells of it.</summary>
internal sealed class UiNode
{
    /// <summary>The kind of control: "Text", "Button", "Group"…</summary>
    public string Type = "";
    public string Name = "", Class = "", Value = "";
    /// <summary>What it is in the page ("heading", "code"), in the language of Windows.</summary>
    public string Role = "";
    public double Top, Bottom;
    public bool Enabled = true;
    public bool? On;
    /// <summary>The thing itself, for acting on it.</summary>
    public object? Element;
    public List<UiNode> Kids = new();

    public IEnumerable<UiNode> All() => Kids.SelectMany(k => k.All()).Prepend(this);
}

/// <summary>
/// The conversation that the Claude program shows now, out of what is in its window (PROTOCOL.md section 7, "chat"). Knows nothing of the
/// window itself (ClaudeChat.cs). It goes by names and classes that the program uses today; when they aren't found the answer is "not
/// known", and the phone goes back to the plain list of the window.
/// </summary>
internal sealed class ClaudePage
{
    private const int MostAll = 120_000;

    /// <summary>The address of the conversation inside the program: tells one from the other.</summary>
    public string Address = "";
    public string Title = "";
    /// <summary>Claude is answering now.</summary>
    public bool Writing => Stop != null;
    /// <summary>The older part was left out, because there is too much.</summary>
    public bool Cut;
    /// <summary>There are messages in it, and not only a place to write.</summary>
    public bool HasFeed;
    public UiNode? Prompt, Send, Stop;
    /// <summary>For the phone, and what each of them is in the window (null: only to read).</summary>
    public readonly List<JsonObject> Items = new();
    public readonly List<UiNode?> Nodes = new();

    // The words of the page's own roles, in English and in Hebrew.
    private static readonly string[] Strong = { "strong", "חשוב" }, Slanted = { "emphasis", "הדגשה" }, Code = { "code", "קוד" }, Heading = { "heading", "כותרת" };

    /// <summary>Buttons around the place to write, that aren't a question of this moment.</summary>
    private static readonly string[] Around = { "Add", "Dictate", "Talk to Claude", "Send", "Stop", "Copy", "Chat mode" };
    private static readonly string[] AroundBegin = { "Folder:", "Environment:", "Model:", "Context ", "Show message actions" };

    private static bool IsRole(UiNode n, string[] words) => words.Contains(n.Role);
    private static bool Hidden(UiNode n) => n.Class.Contains("sr-only", StringComparison.Ordinal);
    private static bool IsMessage(UiNode n) => n.Type == "Group" && (Regex.IsMatch(n.Name, @"^Message \d+$") || n.Name == "Currently streaming message");
    /// <summary>What the page says only to who listens to it.</summary>
    private const string Hint = "Use the up and down arrow keys";

    private static bool IsAround(string name) => Around.Contains(name) || AroundBegin.Any(b => name.StartsWith(b, StringComparison.Ordinal));

    /// <summary>The page of the program inside its window.</summary>
    private static UiNode? Document(UiNode root) => root.All().FirstOrDefault(n => n.Type == "Document" && n.Value.StartsWith("https://claude.ai/", StringComparison.Ordinal));

    /// <summary>Null: this isn't a window that is known here.</summary>
    public static ClaudePage? Read(UiNode root)
    {
        if (Document(root) is not { } doc) return null;
        var pane = doc.All().FirstOrDefault(n => n.Class.Contains("dframe-pane-primary", StringComparison.Ordinal)) ?? doc.All().FirstOrDefault(n => n.Name == "Primary pane");
        if (pane == null) return null;
        var feed = pane.All().FirstOrDefault(n => n.Name == "Chat messages");
        var page = new ClaudePage
        {
            Address = doc.Value, Title = Regex.Replace(doc.Name, @"\s+[-—]\s+Claude( Code)?$", ""), HasFeed = feed != null,
            Prompt = pane.All().FirstOrDefault(n => n.Type == "Edit" && (n.Name == "Prompt" || n.Class.Contains("ProseMirror", StringComparison.Ordinal))),
            Send = pane.All().FirstOrDefault(n => n.Type == "Button" && n.Name == "Send"),
            Stop = pane.All().FirstOrDefault(n => n.Type == "Button" && n.Name == "Stop"),
        };
        if (feed == null && page.Prompt == null) return null;
        var w = new Writer(page);
        if (feed != null) foreach (var k in feed.Kids) w.Visit(k);
        w.Break();

        // Below the messages: a question that waits for an answer, or a permission.
        int before = page.Items.Count;
        w.Asks = true;
        bool passed = feed == null;
        void After(UiNode n)
        {
            if (n == feed) { passed = true; return; }
            if (passed) w.Visit(n);
            else foreach (var k in n.Kids) After(k);
        }
        After(pane);
        if (!page.Items.Skip(before).Any(o => o["k"]!.GetValue<string>() is "button" or "radio" or "check" or "field"))
        {
            page.Items.RemoveRange(before, page.Items.Count - before);
            page.Nodes.RemoveRange(before, page.Nodes.Count - before);
        }
        page.Shorten();
        return page;
    }

    /// <summary>The conversations at the side: their names, with the headings that they stand under. Empty when the side is closed.</summary>
    public static List<(bool Head, UiNode Node)> Chats(UiNode root)
    {
        var l = new List<(bool, UiNode)>();
        if (Document(root) is not { } doc) return l;
        foreach (var n in doc.All())
        {
            if (n.Name.Length == 0) continue;
            if (n.Type == "Hyperlink" && n.Class.Contains("sb-row-main", StringComparison.Ordinal)) l.Add((false, n));
            else if (n.Type == "Button" && n.Class.Contains("sb-fold", StringComparison.Ordinal)) l.Add((true, n));
        }
        return l;
    }

    /// <summary>The button of a new conversation.</summary>
    public static UiNode? New(UiNode root) => Document(root)?.All().FirstOrDefault(n => n.Type == "Button" && n.Name == "New" && n.Class.Contains("sb-row-main", StringComparison.Ordinal));

    private void Shorten()
    {
        int size = 0, from = Items.Count;
        while (from > 0 && (size += 40 + Items[from - 1].ToJsonString().Length) < MostAll) from--;
        if (from == 0) return;
        Items.RemoveRange(0, from);
        Nodes.RemoveRange(0, from);
        Cut = true;
    }

    /// <summary>
    /// Goes over the page and writes it down as lines. The page doesn't tell where a paragraph ends, and a bold word in the middle of one
    /// comes as a thing by itself. So what begins on the line where the last one ended goes on with it.
    /// </summary>
    private sealed class Writer(ClaudePage page)
    {
        /// <summary>Now comes what waits for an answer.</summary>
        public bool Asks;
        private JsonArray? _runs;
        private JsonObject? _run;
        private double _bottom;
        private bool _mine, _fresh = true;
        private string _gap = "", _step = "";
        private string _kind = "p";
        private string? _mark;
        private int _level;
        private bool _table;

        /// <summary>What comes next isn't of the same paragraph.</summary>
        public void Break() { _runs = null; _run = null; _gap = ""; }

        private JsonObject Put(string kind, UiNode? node)
        {
            var o = new JsonObject { ["k"] = kind };
            if (_mine) o["me"] = true;
            if (_fresh) o["new"] = true;
            if (Asks) o["ask"] = true;
            _fresh = false;
            page.Items.Add(o);
            page.Nodes.Add(node);
            return o;
        }

        private void Control(string kind, UiNode n, string text)
        {
            Break();
            var o = Put(kind, n);
            o["t"] = text;
            if (!n.Enabled) o["off"] = true;
            if (n.On is { } on) o["on"] = on;
        }

        private void Words(string text, double top, double bottom, bool bold, bool slanted, bool code, string? link)
        {
            if (text.Length == 0) return;
            if (_runs == null || top >= _bottom - 4)
            {
                if (text.Trim().Length == 0) return;
                var o = Put(_kind, null);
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
                if (_gap.Length > 0 && _run?["t"]!.GetValue<string>() is { Length: > 0 } last && !char.IsWhiteSpace(last[^1])) text = _gap + text;
                _bottom = Math.Max(_bottom, bottom);
            }
            _gap = "";
            if (_run != null && (_run["b"] != null) == bold && (_run["i"] != null) == slanted && (_run["c"] != null) == code && _run["a"]?.GetValue<string>() == link)
            {
                _run["t"] = _run["t"]!.GetValue<string>() + text;
                return;
            }
            _run = new JsonObject { ["t"] = text };
            if (bold) _run["b"] = true;
            if (slanted) _run["i"] = true;
            if (code) _run["c"] = true;
            if (link != null) _run["a"] = link;
            _runs!.Add(_run);
        }

        public void Visit(UiNode n) => Visit(n, false, false, null);

        private void Visit(UiNode n, bool bold, bool slanted, string? link)
        {
            if (n.Type == "Button") { Button(n); return; }
            if (Hidden(n) || n.Type is "StatusBar" or "ToolBar" or "Separator" or "ScrollBar" or "Thumb") return;
            if (IsMessage(n))
            {
                Break();
                _fresh = true;
                _mine = n.All().Any(k => Hidden(k) && k.Name.StartsWith("You said:", StringComparison.Ordinal));
                Inside(n, false, false, null);
                Break();
                // What stands by itself after it is the rest of Claude's answer.
                if (_mine) _fresh = true;
                _mine = false;
                return;
            }
            switch (n.Type)
            {
                case "Text":
                    if (IsRole(n, Code)) { Block(n, bold); return; }
                    if (IsRole(n, Heading))
                    {
                        Break();
                        _kind = "h";
                        if (n.Kids.Count > 0) Inside(n, false, slanted, link); else Words(n.Name, n.Top, n.Bottom, false, false, false, null);
                        _kind = "p";
                        Break();
                        return;
                    }
                    if (n.Kids.Count > 0) Inside(n, bold || IsRole(n, Strong), slanted || IsRole(n, Slanted), link);
                    // A step says its name twice, once more for its details.
                    else if (n.Name != _step && !n.Name.StartsWith(Hint, StringComparison.Ordinal) && !(Asks && IsAround(n.Name))) Words(n.Name, n.Top, n.Bottom, bold, slanted, false, link);
                    return;
                case "Hyperlink":
                    var to = n.Value.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? n.Value : null;
                    if (n.Kids.Count > 0) Inside(n, bold, slanted, to ?? link); else Words(n.Name, n.Top, n.Bottom, bold, slanted, false, to);
                    return;
                case "List":
                    Break();
                    _level++;
                    Inside(n, false, false, null);
                    _level--;
                    Break();
                    return;
                case "ListItem":
                    Item(n);
                    return;
                case "CheckBox" or "RadioButton":
                    if (Label(n) is { Length: > 0 } label) Control(n.Type == "CheckBox" ? "check" : "radio", n, label);
                    return;
                case "Edit":
                    if (n == page.Prompt) return;
                    Control("field", n, n.Name);
                    page.Items[^1]["v"] = n.Value.Trim();
                    return;
                case "Image":
                    if (n.Name.Length > 0) { Break(); Put("img", null)["t"] = n.Name; }
                    return;
                case "Table" or "DataGrid":
                    Break();
                    (_table, _kind) = (true, "row");
                    Inside(n, false, false, null);
                    (_table, _kind) = (false, "p");
                    Break();
                    return;
            }
            // Beside each other, and not one word: the cells of a table, or parts that the page puts in one line.
            _gap = _table ? " | " : " ";
            Inside(n, bold, slanted, link);
            _gap = _table ? " | " : " ";
        }

        private void Inside(UiNode n, bool bold, bool slanted, string? link) { foreach (var k in n.Kids) Visit(k, bold, slanted, link); }

        /// <summary>The name of a list item mixes up words and numbers from right to left. What is inside of it is right.</summary>
        private void Item(UiNode n)
        {
            Break();
            var (kind, mark) = (_kind, _mark);
            _kind = "li";
            _mark = "•";
            IEnumerable<UiNode> kids = n.Kids;
            if (n.Kids.FirstOrDefault() is { Type: "Text", Kids.Count: 0 } first && Mark(first.Name) is { } m) { _mark = m; kids = n.Kids.Skip(1); }
            foreach (var k in kids) Visit(k, false, false, null);
            (_kind, _mark) = (kind, mark);
            Break();
        }

        /// <summary>What a list writes before its item, or null when it is a part of the text.</summary>
        private static string? Mark(string s)
        {
            if (Regex.IsMatch(s, @"^\s*[•◦▪‣○■]\s*$")) return "•";
            return Regex.Match(s, @"^[\s.)]*(\d{1,4})[\s.)]*$") is { Success: true } m && s.Trim().Length > m.Groups[1].Length ? m.Groups[1].Value + "." : null;
        }

        /// <summary>A word of code inside the text, or a block of lines.</summary>
        private void Block(UiNode n, bool bold)
        {
            var text = new System.Text.StringBuilder();
            double bottom = double.NaN;
            foreach (var k in n.All().Where(k => k.Type == "Text" && k.Kids.Count == 0 && !Hidden(k)))
            {
                if (k.Top >= bottom - 4 && (text.Length == 0 || text[^1] != '\n')) text.Append('\n');
                text.Append(k.Name);
                bottom = double.IsNaN(bottom) ? k.Bottom : Math.Max(bottom, k.Bottom);
            }
            var s = text.ToString().Trim('\n');
            if (!s.Contains('\n')) { Words(s, n.Top, n.Bottom, bold, false, true, null); return; }
            Break();
            Put("code", null)["t"] = s;
        }

        private static string Label(UiNode n) => n.Name.Length > 0 ? n.Name : string.Join(" ", n.All().Where(k => k.Type == "Text" && k.Kids.Count == 0).Select(k => k.Name)).Trim();

        private void Button(UiNode n)
        {
            var name = Label(n);
            if (name == "Load earlier messages") Control("earlier", n, "");
            else if (name == "Load later messages") Control("later", n, "");
            else if (name.Length == 0 || Hidden(n) || IsAround(name)) return;
            else if (n.Class.Contains("cds-row-control", StringComparison.Ordinal))
            {
                Control("step", n, name);
                _step = name;
            }
            else Control("button", n, name);
        }
    }
}
