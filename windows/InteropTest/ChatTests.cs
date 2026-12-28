using System.Text.Json.Nodes;
using BtBridge.Core;

/// <summary>"chattest": reading the window of the Claude program, on a page that is made up here (PROTOCOL.md section 7, "chat"). Claude itself isn't touched.</summary>
static class ChatTests
{
    private static UiNode N(string type, string name = "", string cls = "", string role = "", double y = 0, double h = 26, string value = "", params UiNode[] kids) =>
        new() { Type = type, Name = name, Class = cls, Role = role, Top = y, Bottom = y + h, Value = value, Kids = kids.ToList() };
    private static UiNode T(string text, double y, double h = 26, string role = "text", params UiNode[] kids) => N("Text", text, role: role, y: y, h: h, kids: kids);

    private static UiNode Page(IEnumerable<UiNode> feed, params UiNode[] below) =>
        N("Window", "x", kids: N("Pane", kids: N("Document", "My talk - Claude Code", value: "https://claude.ai/epitaxy/local_1", kids: new[]
        {
            N("Button", "New", "sb-row-main x"), N("Button", "Recents", "sb-fold y"), N("Hyperlink", "One", "sb-row-main"), N("Hyperlink", "Two", "sb-row-main"),
            N("Group", "Primary pane", "dframe-pane dframe-pane-primary", kids: new[] { N("Button", "Header"), N("Group", kids: N("Group", "Chat messages", kids: feed.ToArray())) }
                .Concat(below).Concat(new[] { N("Edit", "Prompt", "tiptap ProseMirror", value: "\n"), N("Button", "Add"), N("Button", "Model: X"), T("Chat mode", 900) }).ToArray()),
        })));

    public static int Run()
    {
        int fails = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static string Kinds(ClaudePage p) => string.Join(",", p.Items.Select(o => o["k"]!.GetValue<string>()));
        static string Text(JsonObject o) => o["x"] is JsonArray a ? string.Concat(a.Select(r => r!["t"]!.GetValue<string>())) : o["t"]!.GetValue<string>();

        var feed = new[]
        {
            T("Use the up and down arrow keys to move between messages", 0), N("Button", "Load earlier messages", "sr-only"),
            N("Group", "Message 4", kids: new[]
            {
                N("Text", "You said: שלום", "sr-only", "heading", kids: T("You said: שלום", 0)), T("שלום", 10),
                N("ToolBar", "Message actions", kids: N("Button", "Copy")), N("Button", "Show message actions for You said: שלום"),
            }),
            N("Group", "Message 5", kids: new[] { N("Text", "Claude responded: א", "sr-only"), T("א ", 50), T("", 50, role: "strong", kids: T("ב", 50)), T(" ג, שתי שורות", 50, 52), T("המשך", 78) }),
            T("פסקה חדשה", 120), T("", 150, role: "heading", kids: T("כותרת", 150)),
            N("List", kids: new[]
            {
                N("ListItem", "מבולבל 2 .", kids: new[] { T(". 2", 200), T("עם ", 200), T("", 201, 20, "code", T("קוד", 201, 20)) }),
                N("ListItem", "", kids: new[] { T("• ", 230), T("20", 230), N("List", kids: N("ListItem", kids: new[] { T("• ", 260), T("בפנים", 260) })) }),
            }),
            T("", 300, 60, "code", T("a = 1", 300, 20), T("b", 320, 20), T(" = 2", 320, 20)),
            N("Group", kids: new[] { N("Button", "Ran 2 commands", "cds-row-control x"), T("Ran 2 commands", 400) }),
            N("Table", kids: new[]
            {
                N("Group", kids: new[] { N("DataItem", kids: T("ת1", 430)), N("DataItem", kids: T("ת2", 430)) }),
                N("Group", kids: new[] { N("DataItem", kids: T("ת3", 460)), N("DataItem", kids: T("ת4", 460)) }),
            }),
        };
        var p = ClaudePage.Read(Page(feed))!;
        Check("CHAT-KINDS", Kinds(p) == "earlier,p,p,p,h,li,li,li,code,step,row,row", Kinds(p));
        Check("CHAT-WHO", p.Items[1]["me"] != null && p.Items[1]["new"] != null && p.Items[2]["me"] == null && p.Items[2]["new"] != null && p.Items[3]["new"] == null);
        // A bold word doesn't break the paragraph, and neither does what goes on from its last line.
        Check("CHAT-PARAGRAPH", Text(p.Items[2]) == "א ב ג, שתי שורותהמשך" && p.Items[2]["x"]![1]!["b"] != null && Text(p.Items[3]) == "פסקה חדשה", Text(p.Items[2]));
        Check("CHAT-LIST", p.Items[5]["m"]!.GetValue<string>() == "2." && Text(p.Items[5]) == "עם קוד" && p.Items[5]["x"]![1]!["c"] != null
            && p.Items[6]["m"]!.GetValue<string>() == "•" && Text(p.Items[6]) == "20" && p.Items[7]["in"]!.GetValue<int>() == 2, p.Items[5].ToJsonString());
        Check("CHAT-CODE", Text(p.Items[8]) == "a = 1\nb = 2", Text(p.Items[8]));
        Check("CHAT-TABLE", Text(p.Items[10]) == "ת1 | ת2" && Text(p.Items[11]) == "ת3 | ת4", Text(p.Items[10]));
        Check("CHAT-PAGE", p.Title == "My talk" && !p.Writing && p.Prompt != null && p.Send == null && p.HasFeed);
        Check("CHAT-PRESSABLE", p.Nodes.Count == p.Items.Count && p.Nodes[9]?.Name == "Ran 2 commands" && p.Nodes[3] == null);

        // A question under the messages, and an answer that is being written.
        var asks = ClaudePage.Read(Page(feed, N("Group", kids: new[] { T("Allow this?", 700), N("Button", "Allow once"), N("Button", "Deny") }), N("Button", "Stop")))!;
        Check("CHAT-ASK", asks.Writing && Kinds(asks).EndsWith("row,p,button,button") && asks.Items[^1]["ask"] != null && asks.Items[^4]["ask"] == null, Kinds(asks));
        Check("CHAT-SIDE", string.Join(",", ClaudePage.Chats(Page(feed)).Select(x => (x.Head ? "#" : "") + x.Node.Name)) == "#Recents,One,Two" && ClaudePage.New(Page(feed)) != null);
        // Where a new conversation begins the buttons have other names, and what is offered there isn't a question.
        UiNode Fresh(string send) => N("Window", kids: N("Document", "New session - Claude", value: "https://claude.ai/new", kids: N("Group", "Primary pane", kids: new[]
        {
            N("Button", "Add files, connectors, and more"), N("Edit", "", "tiptap ProseMirror"), N("Button", "Use voice mode"), N("Button", "Permission mode: Auto"), N("Button", send), N("Button", "View all"),
        })));
        var fresh = ClaudePage.Read(Fresh("Send message"))!;
        Check("CHAT-NEW", fresh.Send?.Name == "Send message" && !fresh.HasFeed && Kinds(fresh) == "button" && fresh.Items[0]["ask"] == null, Kinds(fresh));
        Check("CHAT-NEW-WAITS", ClaudePage.Read(Fresh("Send message: Pick a folder"))!.Send != null && ClaudePage.Read(Fresh("Stop response"))!.Writing);
        Check("CHAT-UNKNOWN", ClaudePage.Read(N("Window", kids: N("Document", value: "https://example.com/"))) == null && ClaudePage.Read(N("Window")) == null);

        // "Allow" belongs to what is asked above it.
        const string a = "{\"ask\":true,\"t\":\"rm\"}", b = "{\"ask\":true,\"t\":\"ls\"}", ok = "{\"k\":\"button\",\"ask\":true}";
        Check("CHAT-SAME-PLACE", ClaudeChat.SamePlace(new[] { "x", a, ok }, new[] { "x", a, ok }, 2) && !ClaudeChat.SamePlace(new[] { "x", a, ok }, new[] { "x", b, ok }, 2)
            && !ClaudeChat.SamePlace(new[] { "x", "b" }, new[] { "y", "b" }, 1) && ClaudeChat.SamePlace(new[] { "x", "b" }, new[] { "x", "b", "c" }, 1) && !ClaudeChat.SamePlace(new[] { "x" }, Array.Empty<string>(), 0));
        Check("CHAT-BARE", ClaudeChat.Bare("א\n\nב \u200b") == ClaudeChat.Bare("א\nב"));
        Console.WriteLine(fails == 0 ? "OK" : "FAIL");
        return fails == 0 ? 0 : 1;
    }
}
