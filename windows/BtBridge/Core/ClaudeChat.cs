using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Windows.Automation;

namespace BtBridge.Core;

/// <summary>
/// The conversation in the Claude program on this computer, for the phone to read and to write in (PROTOCOL.md section 7, "chat"). Like the
/// list of any other window (Outline.cs) it is read and pressed through the accessibility interface: neither the mouse nor the focus moves.
/// What the phone sends goes only into the conversation that the phone saw.
/// </summary>
public static class ClaudeChat
{
    private const int MostWrite = 50_000;

    private sealed record Shot(string Tag, string Address, List<string> Items);

    /// <summary>What was sent of each window lately, to send only what is new and to know what was pressed.</summary>
    private static readonly Dictionary<IntPtr, List<Shot>> Shots = new();
    private static readonly SemaphoreSlim Gate = new(1, 1);
    private static readonly JsonSerializerOptions Plain = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private const string NoAnswer = "קלוד לא עונה כרגע", Other = "במחשב פתוחה עכשיו שיחה אחרת. שום דבר לא נשלח.", Changed = "השיחה במחשב השתנתה בינתיים. בדוק ונסה שוב.";

    // ---------------------------------------------------------------- the requests

    public static Task<JsonObject> ReadAsync(IntPtr h, string? have, bool first)
    {
        if (first) AppWindows.Prepare(h);
        return Work(h, 12, () => Read(h, have));
    }

    public static Task<JsonObject> ListAsync(IntPtr h) => Work(h, 12, () =>
    {
        var items = new JsonArray();
        foreach (var (head, n) in ClaudePage.Chats(Tree(h)))
        {
            var o = new JsonObject { ["t"] = n.Name };
            if (head) o["head"] = true;
            items.Add(o);
        }
        return new JsonObject { ["ok"] = true, ["items"] = items };
    });

    public static Task<JsonObject> DoAsync(IntPtr h, JsonObject req)
    {
        if (Native.IsHigher(h)) throw new RemoteException("denied", "התוכנה הזו רצה כמנהל, ולכן ווינדוס לא מאפשר לשלוט בה מכאן");
        return Work(h, 20, () => Told(req["a"]?.GetValue<string>(), () =>
        {
            switch (req["a"]?.GetValue<string>())
            {
                case "send": Send(h, req["chat"]?.GetValue<string>() ?? "", req["s"]?.GetValue<string>() ?? ""); break;
                case "stop": Press(Here(h, req["chat"]?.GetValue<string>() ?? "").Stop ?? throw new RemoteException("stale", "קלוד כבר סיים לענות")); break;
                case "press": Act(h, req); break;
                case "open": Open(h, req["i"]?.GetValue<int>() ?? -1, req["s"]?.GetValue<string>() ?? ""); break;
                case "new": Press(ClaudePage.New(Tree(h)) ?? throw new RemoteException("unsupported", "לא נמצא במחשב הכפתור של שיחה חדשה")); break;
                default: throw new RemoteException("unsupported", "הפעולה הזו לא מוכרת");
            }
            return new JsonObject { ["ok"] = true };
        }));
    }

    /// <summary>The phone says why something wasn't done, and the log keeps it: the kind only, without a word of the conversation.</summary>
    private static JsonObject Told(string? what, Func<JsonObject> work)
    {
        try { return work(); }
        catch (RemoteException ex) { Log.Write($"claude: {what} failed: {ex.Code}"); throw; }
    }

    private static async Task<JsonObject> Work(IntPtr h, int seconds, Func<JsonObject> what)
    {
        if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
        if (!await Gate.WaitAsync(TimeSpan.FromSeconds(8)).ConfigureAwait(false)) throw new RemoteException("busy", NoAnswer);
        var work = Task.Run(() =>
        {
            try { return what(); }
            finally { Gate.Release(); }
        });
        try { return await work.WaitAsync(TimeSpan.FromSeconds(seconds)).ConfigureAwait(false); }
        catch (TimeoutException)
        {
            _ = work.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
            throw new RemoteException("busy", NoAnswer);
        }
        catch (Exception ex) when (ex is ElementNotAvailableException or ElementNotEnabledException or InvalidOperationException or COMException or ArgumentException)
        {
            if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
            Log.Write($"chat: {ex.GetType().Name} {ex.Message}");
            throw new RemoteException("stale", Changed);
        }
    }

    // ---------------------------------------------------------------- reading

    private static CacheRequest Everything()
    {
        // The raw view: in the other one the words inside the items of a list are missing.
        var c = new CacheRequest { TreeScope = TreeScope.Subtree, TreeFilter = Automation.RawViewCondition, AutomationElementMode = AutomationElementMode.Full };
        foreach (var p in new[]
        {
            AutomationElement.NameProperty, AutomationElement.ControlTypeProperty, AutomationElement.ClassNameProperty, AutomationElement.LocalizedControlTypeProperty,
            AutomationElement.BoundingRectangleProperty, AutomationElement.IsEnabledProperty, ValuePattern.ValueProperty, TogglePattern.ToggleStateProperty,
            SelectionItemPattern.IsSelectedProperty,
        }) c.Add(p);
        return c;
    }

    private static UiNode Tree(IntPtr h)
    {
        AutomationElement root;
        using (Everything().Activate()) root = AutomationElement.FromHandle(h);
        return Node(root, 0);
    }

    private static UiNode Node(AutomationElement e, int depth)
    {
        T Get<T>(AutomationProperty p, T none) => e.GetCachedPropertyValue(p, true) is T v ? v : none;
        var box = Get(AutomationElement.BoundingRectangleProperty, System.Windows.Rect.Empty);
        var n = new UiNode
        {
            Type = (Get<ControlType?>(AutomationElement.ControlTypeProperty, null)?.ProgrammaticName ?? "").Replace("ControlType.", ""),
            Name = Get(AutomationElement.NameProperty, ""), Class = Get(AutomationElement.ClassNameProperty, ""), Value = Get(ValuePattern.ValueProperty, ""),
            Role = TextFlow.Role(Get(AutomationElement.LocalizedControlTypeProperty, "")),
            Top = box.Top, Bottom = box.Bottom, Enabled = Get(AutomationElement.IsEnabledProperty, true), Element = e,
            On = e.GetCachedPropertyValue(TogglePattern.ToggleStateProperty, true) is ToggleState t ? t == ToggleState.On
                : e.GetCachedPropertyValue(SelectionItemPattern.IsSelectedProperty, true) as bool?,
        };
        if (depth < 120 && e.CachedChildren is { } kids) foreach (AutomationElement k in kids) n.Kids.Add(Node(k, depth + 1));
        return n;
    }

    /// <summary>The program prepares what it tells only after it was asked once, so the first answer may be nothing.</summary>
    private static ClaudePage Page(IntPtr h)
    {
        for (int i = 0; ; i++)
        {
            if (ClaudePage.Read(Tree(h)) is { } p) return p;
            // Behind other windows it tells nothing.
            if (AppWindows.Reveal(h)) i = 0;
            if (i == 3) throw new RemoteException("nochat", "אין בחלון הזה שיחה שאפשר להציג");
            Thread.Sleep(500);
        }
    }

    internal static string Mark(string s) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(s)), 0, 8);

    private static JsonObject Read(IntPtr h, string? have)
    {
        var page = Page(h);
        var items = page.Items.Select(o => o.ToJsonString(Plain)).ToList();
        var chat = Mark(page.Address);
        var shot = new Shot(Mark(string.Join("\n", items) + "\n" + chat + page.Title + page.Writing + page.Cut), page.Address, items);
        Shot? old;
        lock (Shots)
        {
            foreach (var gone in Shots.Keys.Where(x => !Native.IsWindow(x)).ToList()) Shots.Remove(gone);
            if (!Shots.TryGetValue(h, out var l)) Shots[h] = l = new List<Shot>();
            old = l.FirstOrDefault(x => x.Tag == have);
            l.RemoveAll(x => x.Tag == shot.Tag);
            l.Add(shot);
            if (l.Count > 6) l.RemoveAt(0);
        }
        if (shot.Tag == have) return new JsonObject { ["ok"] = true, ["tag"] = shot.Tag, ["same"] = true };
        // While an answer is being written only its end is new.
        int from = 0;
        if (old != null) while (from < items.Count && from < old.Items.Count && items[from] == old.Items[from]) from++;
        var o = new JsonObject
        {
            ["ok"] = true, ["tag"] = shot.Tag, ["chat"] = chat, ["title"] = page.Title, ["from"] = from,
            ["items"] = new JsonArray(page.Items.Skip(from).Select(x => (JsonNode)x).ToArray()),
        };
        if (page.Writing) o["writing"] = true;
        if (page.Cut) o["cut"] = true;
        if (page.Prompt == null) o["ro"] = true;
        if (!page.HasFeed) o["empty"] = true;
        return o;
    }

    // ---------------------------------------------------------------- doing

    /// <summary>What is in the window now, when it is still the conversation that the phone means.</summary>
    private static ClaudePage Here(IntPtr h, string chat)
    {
        var page = Page(h);
        return Mark(page.Address) == chat ? page : throw new RemoteException("other", Other);
    }

    private static void Press(UiNode n)
    {
        var e = (AutomationElement)n.Element!;
        if (e.TryGetCurrentPattern(SelectionItemPattern.Pattern, out var s)) ((SelectionItemPattern)s).Select();
        else if (e.TryGetCurrentPattern(InvokePattern.Pattern, out var i)) ((InvokePattern)i).Invoke();
        else if (e.TryGetCurrentPattern(TogglePattern.Pattern, out var t)) ((TogglePattern)t).Toggle();
        else if (e.TryGetCurrentPattern(ExpandCollapsePattern.Pattern, out var x))
        {
            var p = (ExpandCollapsePattern)x;
            if (p.Current.ExpandCollapseState == ExpandCollapseState.Collapsed) p.Expand(); else p.Collapse();
        }
        else throw new RemoteException("unsupported", "אי אפשר ללחוץ על זה מכאן. אפשר לנסות בתצוגת התמונה.");
    }

    private static ValuePattern Field(UiNode n) =>
        ((AutomationElement)n.Element!).TryGetCurrentPattern(ValuePattern.Pattern, out var v) && !((ValuePattern)v).Current.IsReadOnly
            ? (ValuePattern)v : throw new RemoteException("unsupported", "אי אפשר לכתוב כאן מהטלפון");

    /// <summary>Lines and spaces come back a little different from how they were written.</summary>
    internal static string Bare(string s) => new(s.Where(c => !char.IsWhiteSpace(c) && c is not ('\u200b' or '\ufeff' or '\ufffc')).ToArray());

    /// <summary>
    /// Writes in the field and presses "Send". Anything that isn't as expected stops it before that, and then the field is left as it was: empty.
    /// </summary>
    private static void Send(IntPtr h, string chat, string text)
    {
        text = text.Replace("\r\n", "\n").Trim();
        if (text.Length == 0) throw new RemoteException("bad", "אין מה לשלוח");
        if (text.Length > MostWrite) throw new RemoteException("bad", "ההודעה ארוכה מדי");
        var page = Here(h, chat);
        var field = Field(page.Prompt ?? throw new RemoteException("unsupported", "אין עכשיו בחלון של קלוד מקום לכתוב בו"));
        // What the user began to write on the computer isn't lost, and isn't sent.
        if (Bare(field.Current.Value).Length > 0) throw new RemoteException("draft", "בשדה הכתיבה במחשב כבר יש טקסט שלא נשלח. צריך לשלוח או למחוק אותו קודם.");
        bool pressed = false;
        try
        {
            field.SetValue(text);
            UiNode? send = null;
            var seen = "";
            for (int i = 0; i < 12 && send == null; i++)
            {
                Thread.Sleep(150);
                var now = Here(h, chat);
                bool there = now.Prompt != null && Bare(Field(now.Prompt).Current.Value) == Bare(text);
                if (now.Send is { Enabled: true } b && there) send = b;
                else seen = $"button {(now.Send == null ? "not found" : now.Send.Enabled ? "ready" : "disabled")}, text {(there ? "in the field" : "not in the field")}, messages {now.HasFeed}";
            }
            // Never what was written: only why it didn't go.
            if (send == null) Log.Write("claude: not sent: " + seen);
            if (send == null) throw new RemoteException("unsent", "ההודעה לא נשלחה: קלוד לא קיבל אותה, או שכפתור השליחה לא זמין עכשיו.");
            pressed = true;
            Press(send);
        }
        catch when (!pressed)
        {
            // Only what was written here is taken away.
            try { if (Bare(field.Current.Value) == Bare(text)) field.SetValue(""); }
            catch (Exception ex) { Log.Write("chat: the field wasn't emptied: " + ex.Message); }
            throw;
        }
        // The field is emptied when the message went out. A new conversation gets its own address then, so that isn't asked here.
        for (int i = 0; i < 25; i++)
        {
            Thread.Sleep(200);
            try { if (ClaudePage.Read(Tree(h)) is { } p && (p.Prompt == null || Bare(Field(p.Prompt).Current.Value).Length == 0)) return; }
            catch (Exception ex) when (ex is ElementNotAvailableException or InvalidOperationException or COMException) { } // the page is changing
        }
        throw new RemoteException("unclear", "לא ברור אם ההודעה נשלחה: היא עדיין כתובה בשדה במחשב. כדאי לבדוק לפני ששולחים שוב.");
    }

    /// <summary>
    /// Presses something that the phone saw, or writes in it. A button like "allow" belongs to what is written above it: if that isn't the
    /// same any more, nothing is pressed.
    /// </summary>
    private static void Act(IntPtr h, JsonObject req)
    {
        Shot? shot = null;
        var tag = req["tag"]?.GetValue<string>();
        lock (Shots) if (Shots.TryGetValue(h, out var l)) shot = l.FirstOrDefault(x => x.Tag == tag);
        int i = req["i"]?.GetValue<int>() ?? -1;
        if (shot == null || i < 0 || i >= shot.Items.Count) throw new RemoteException("stale", Changed);
        var page = Here(h, Mark(shot.Address));
        var now = page.Items.Select(o => o.ToJsonString(Plain)).ToList();
        if (!SamePlace(shot.Items, now, i) || page.Nodes[i] is not { } n) throw new RemoteException("stale", Changed);
        if (page.Items[i]["k"]!.GetValue<string>() == "field") Field(n).SetValue(req["s"]?.GetValue<string>() ?? "");
        else Press(n);
    }

    /// <summary>The line, and what it is about, are as they were: all of a question, or the last lines before it.</summary>
    internal static bool SamePlace(IReadOnlyList<string> was, IReadOnlyList<string> now, int i)
    {
        const string ask = "\"ask\":true";
        if (i >= now.Count || i >= was.Count) return false;
        if (!was[i].Contains(ask, StringComparison.Ordinal)) return Enumerable.Range(Math.Max(0, i - 6), Math.Min(i, 6) + 1).All(k => was[k] == now[k]);
        return was.Where(x => x.Contains(ask, StringComparison.Ordinal)).SequenceEqual(now.Where(x => x.Contains(ask, StringComparison.Ordinal))) && was[i] == now[i];
    }

    private static void Open(IntPtr h, int i, string name)
    {
        var all = ClaudePage.Chats(Tree(h));
        // The list moves when a conversation goes up in it.
        var at = i >= 0 && i < all.Count && !all[i].Head && all[i].Node.Name == name ? all[i].Node : null;
        if (at == null && all.Where(x => !x.Head && x.Node.Name == name).Take(2).ToList() is { Count: 1 } one) at = one[0].Node;
        Press(at ?? throw new RemoteException("stale", "רשימת השיחות השתנתה בינתיים. נסה שוב."));
    }
}
