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

    /// <summary>Buttons around the place to write, that aren't a question of this moment.</summary>
    private static readonly string[] Around = { "Add", "Dictate", "Talk to Claude", "Send", "Stop", "Copy", "Chat mode",
        "Add files, connectors, and more", "Use voice mode", "Project or folder", "Project", SendNew, StopNew };
    private static readonly string[] AroundBegin = { "Folder:", "Environment:", "Model:", "Context ", "Show message actions", "Permission mode:", SendNew + ":" };
    /// <summary>How the two buttons are called where a new conversation begins. While it can't be pressed, "send" says there also why.</summary>
    private const string SendNew = "Send message", StopNew = "Stop response";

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
            Send = pane.All().FirstOrDefault(n => n.Type == "Button" && (n.Name is "Send" or SendNew || n.Name.StartsWith(SendNew + ":", StringComparison.Ordinal))),
            Stop = pane.All().FirstOrDefault(n => n.Type == "Button" && n.Name is "Stop" or StopNew),
        };
        if (feed == null && page.Prompt == null) return null;
        var w = new Writer(page);
        if (feed != null) foreach (var k in feed.Kids) w.Visit(k);
        w.Break();

        // Below the messages: a question that waits for an answer, or a permission.
        int before = page.Items.Count;
        // Without messages nothing is asked yet: this is what the program offers to begin with.
        w.Asks = feed != null;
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

    /// <summary>Goes over the page and writes it down as lines (TextFlow.cs).</summary>
    private sealed class Writer
    {
        private readonly ClaudePage page;
        private readonly TextFlow _flow;
        /// <summary>Now comes what waits for an answer.</summary>
        public bool Asks;
        private bool _mine, _fresh = true;
        private string _step = "";

        public Writer(ClaudePage page)
        {
            this.page = page;
            _flow = new TextFlow(kind => Put(kind, null));
        }

        /// <summary>What comes next isn't of the same paragraph.</summary>
        public void Break() => _flow.Break();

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
                    if (TextFlow.IsCode(n.Role))
                    {
                        _flow.Block(n.All().Where(k => k.Type == "Text" && k.Kids.Count == 0 && !Hidden(k)).Select(k => (k.Name, k.Top, k.Bottom)), n.Top, n.Bottom, bold);
                        return;
                    }
                    if (TextFlow.IsHeading(n.Role))
                    {
                        _flow.Heading(() => { if (n.Kids.Count > 0) Inside(n, false, slanted, link); else _flow.Words(n.Name, n.Top, n.Bottom, false, false, false, null); });
                        return;
                    }
                    if (n.Kids.Count > 0) Inside(n, bold || TextFlow.IsStrong(n.Role), slanted || TextFlow.IsSlanted(n.Role), link);
                    // A step says its name twice, once more for its details.
                    else if (n.Name != _step && !n.Name.StartsWith(Hint, StringComparison.Ordinal) && !(Asks && IsAround(n.Name))) _flow.Words(n.Name, n.Top, n.Bottom, bold, slanted, false, link);
                    return;
                case "Hyperlink":
                    var to = n.Value.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? n.Value : null;
                    if (n.Kids.Count > 0) Inside(n, bold, slanted, to ?? link); else _flow.Words(n.Name, n.Top, n.Bottom, bold, slanted, false, to);
                    return;
                case "List":
                    _flow.List(() => Inside(n, false, false, null));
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
                    _flow.Table(() => Inside(n, false, false, null));
                    return;
            }
            _flow.Gap();
            Inside(n, bold, slanted, link);
            _flow.Gap();
        }

        private void Inside(UiNode n, bool bold, bool slanted, string? link) { foreach (var k in n.Kids) Visit(k, bold, slanted, link); }

        /// <summary>The name of a list item mixes up words and numbers from right to left. What is inside of it is right.</summary>
        private void Item(UiNode n)
        {
            var mark = n.Kids.FirstOrDefault() is { Type: "Text", Kids.Count: 0 } first ? TextFlow.Mark(first.Name) : null;
            _flow.Item(mark, () => { foreach (var k in n.Kids.Skip(mark != null ? 1 : 0)) Visit(k, false, false, null); });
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
