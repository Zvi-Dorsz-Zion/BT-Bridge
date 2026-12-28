using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Windows.Automation;

namespace BtBridge.Core;

/// <summary>
/// One program's window as a list of what is in it: texts, buttons, fields, lists (PROTOCOL.md section 7, "outline"). For a phone this is
/// easier than a small picture of a wide window. Everything comes from the accessibility interface, so it is as good as what the
/// program tells there; some tell nothing, and for those there is the picture. Neither the mouse nor the focus moves.
/// In a program that is built as a page (as Chrome shows it) the words are put together as paragraphs, by TextFlow.cs.
/// </summary>
public static class Outline
{
    private const int MostItems = 400, MostText = 500, MostValue = 4000, MostAll = 120_000, MostCode = 20_000;

    /// <summary>What was sent, to act on later by its place in the list.</summary>
    private sealed class Shot
    {
        public string Tag = "";
        public readonly List<AutomationElement> Elements = new();
        public readonly JsonArray Items = new();
        public int Size, Actions;
        /// <summary>The bar of buttons that is being read now, or 0, and how many there were.</summary>
        public int Bar, Bars;
        public bool More;
        /// <summary>The phone draws paragraphs, lists and tables ("rich").</summary>
        public bool Rich;
        /// <summary>The page that is being read now.</summary>
        public PageNow? Page;
        /// <summary>The links that are a part of a sentence, by their numbers ("l").</summary>
        public readonly List<AutomationElement> Links = new();
    }

    private sealed class PageNow(TextFlow flow)
    {
        public readonly TextFlow Flow = flow;
        /// <summary>Whose words are being written.</summary>
        public AutomationElement? At;
        /// <summary><see cref="Inline"/>: there is text beside what comes now, so a link is one of its words and not a button.</summary>
        public bool Bold, Slanted, Inline;
        /// <summary>Where the last words were.</summary>
        public System.Windows.Rect Last = System.Windows.Rect.Empty;
    }

    /// <summary>The last lists of each window: the user may press something in a list that was just replaced.</summary>
    private static readonly Dictionary<IntPtr, List<Shot>> Shots = new();
    /// <summary>Windows that are being read. A program that doesn't answer isn't asked again meanwhile.</summary>
    private static readonly HashSet<IntPtr> Reading = new();

    private static readonly JsonSerializerOptions Plain = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    // ---------------------------------------------------------------- reading

    /// <summary>"outline". <paramref name="have"/>: the tag of the list that the phone has; then only what is new is sent.
    /// <paramref name="rich"/>: the phone knows the lines of a page (<see cref="TextFlow"/>).</summary>
    public static async Task<JsonObject> ReadAsync(IntPtr h, string? have, bool first, bool rich = false)
    {
        if (first) AppWindows.Prepare(h); // a minimized window has nothing in it
        if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
        lock (Reading) if (!Reading.Add(h)) throw new RemoteException("busy", "התוכנה במחשב לא עונה כרגע");
        var work = Task.Run(() =>
        {
            try
            {
                var got = Read(h, rich);
                // A page that is wholly behind other windows tells only of the bars around it.
                if (rich && !got.Items.Any(o => o!["k"]!.GetValue<string>() is "p" or "h" or "li" or "row" or "code")
                    && Native.ClassOf(h).StartsWith("Chrome_WidgetWin", StringComparison.Ordinal) && AppWindows.Reveal(h))
                {
                    Thread.Sleep(700);
                    got = Read(h, rich);
                }
                return got;
            }
            finally { lock (Reading) Reading.Remove(h); }
        });
        Shot shot;
        try { shot = await work.WaitAsync(TimeSpan.FromSeconds(10)).ConfigureAwait(false); }
        catch (TimeoutException) { throw new RemoteException("busy", "התוכנה במחשב לא עונה, או שיש בחלון יותר מדי תוכן לרשימה"); }
        catch (Exception ex) when (ex is ElementNotAvailableException or System.Runtime.InteropServices.COMException)
        {
            if (!Native.IsWindow(h)) throw new RemoteException("notfound", "החלון כבר נסגר");
            Log.Write("outline: " + ex.Message);
            throw new RemoteException("busy", "התוכנה במחשב לא עונה כרגע");
        }
        lock (Shots)
        {
            foreach (var gone in Shots.Keys.Where(x => !Native.IsWindow(x)).ToList()) Shots.Remove(gone);
            if (!Shots.TryGetValue(h, out var l)) Shots[h] = l = new List<Shot>();
            l.RemoveAll(x => x.Tag == shot.Tag);
            l.Add(shot);
            if (l.Count > 4) l.RemoveAt(0);
        }
        if (shot.Tag == have) return new JsonObject { ["ok"] = true, ["tag"] = shot.Tag, ["same"] = true };
        var o = new JsonObject
        {
            ["ok"] = true, ["tag"] = shot.Tag, ["title"] = Native.Title(h), ["items"] = shot.Items,
            // Enough to work with. Otherwise the phone shows the picture.
            ["good"] = shot.Actions >= 1 && shot.Items.Count >= 3,
        };
        if (shot.More) o["more"] = true;
        if (Native.IsHigher(h)) o["admin"] = true;
        return o;
    }

    private static CacheRequest Everything(bool rich)
    {
        var c = new CacheRequest { TreeScope = TreeScope.Subtree, TreeFilter = Automation.ControlViewCondition, AutomationElementMode = AutomationElementMode.Full };
        foreach (var p in new[]
        {
            AutomationElement.NameProperty, AutomationElement.ControlTypeProperty, AutomationElement.IsEnabledProperty, AutomationElement.IsPasswordProperty,
            AutomationElement.NativeWindowHandleProperty, AutomationElement.RuntimeIdProperty, AutomationElement.HelpTextProperty,
            AutomationElement.AutomationIdProperty, AutomationElement.IsInvokePatternAvailableProperty, AutomationElement.IsTextPatternAvailableProperty,
            ValuePattern.ValueProperty, ValuePattern.IsReadOnlyProperty, TogglePattern.ToggleStateProperty, SelectionItemPattern.IsSelectedProperty,
            ExpandCollapsePattern.ExpandCollapseStateProperty, RangeValuePattern.ValueProperty, ScrollPattern.VerticallyScrollableProperty,
            ScrollPattern.VerticalScrollPercentProperty,
        }) c.Add(p);
        if (!rich) return c;
        c.Add(AutomationElement.BoundingRectangleProperty);
        c.Add(AutomationElement.LocalizedControlTypeProperty);
        c.Add(AutomationElement.FrameworkIdProperty);
        // The words inside the items of a list, and the parts of a heading, aren't in the usual view of a page.
        c.TreeFilter = new OrCondition(Automation.ControlViewCondition,
            new AndCondition(new PropertyCondition(AutomationElement.FrameworkIdProperty, PageMaker), new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Text)));
        return c;
    }

    /// <summary>What Chrome, and the programs that are built on it, call themselves.</summary>
    private const string PageMaker = "Chrome";

    private static Shot Read(IntPtr h, bool rich)
    {
        var shot = new Shot { Rich = rich };
        var grab = new WindowGrabber(h);
        // Menus and dialogs of the program first, the one on top before the others: they wait for an answer.
        var over = grab.Popups(grab.Client());
        over.Reverse();
        var apart = over.Select(x => x.ToInt32()).ToHashSet();
        foreach (var w in over.Append(h))
        {
            AutomationElement root;
            try { using (Everything(rich).Activate()) root = AutomationElement.FromHandle(w); }
            catch (Exception ex) when (w != h && ex is ElementNotAvailableException or System.Runtime.InteropServices.COMException) { continue; }
            if (over.Count > 0)
            {
                int at = shot.Items.Count;
                Walk(root, shot, apart, 0);
                if (shot.Items.Count == at) continue;
                var name = Native.Title(w);
                shot.Items.Insert(at, new JsonObject { ["k"] = "head", ["t"] = Cut(name.Length > 0 ? name : w == h ? "החלון" : "תפריט", MostText) });
                shot.Elements.Insert(at, root);
            }
            else Walk(root, shot, apart, 0);
        }
        Twice(shot);
        foreach (var i in Extra(shot.Items.OfType<JsonObject>().ToList()).OrderDescending())
        {
            if (shot.Items[i]!["k"]!.GetValue<string>() == "button") shot.Actions--;
            Drop(shot, i);
        }
        shot.Tag = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(shot.Items.ToJsonString(Plain))), 0, 8);
        return shot;
    }

    /// <summary>Some programs tell of an open list twice: by itself, and inside the field that it belongs to. The second one is the one that works.</summary>
    private static void Twice(Shot shot)
    {
        var all = shot.Items.OfType<JsonObject>().ToList();
        bool Is(JsonObject o, string kind) => o["k"]!.GetValue<string>() == kind;
        int combo = all.FindIndex(o => Is(o, "combo") && o["x"]?.GetValue<bool>() == true);
        if (combo < 0) return;
        var inside = all.Skip(combo + 1).TakeWhile(o => Is(o, "item")).Select(o => o["t"]!.GetValue<string>()).ToHashSet();
        for (int i = combo - 1; i >= 0; i--)
            if (Is(all[i], "item") && all[i]["on"] == null && inside.Contains(all[i]["t"]!.GetValue<string>()))
                Drop(shot, i);
    }

    private static void Drop(Shot shot, int i)
    {
        // The headings that it stands under have one line less.
        for (int j = 0; j < i; j++)
            if (shot.Items[j]!["n"]?.GetValue<int>() is { } n && j + n >= i) shot.Items[j]!["n"] = n - 1;
        shot.Items.RemoveAt(i);
        shot.Elements.RemoveAt(i);
    }

    private static readonly string[][] Frame = { new[] { "מזער", "Minimize" }, new[] { "הגדל", "שחזר", "שחזר למטה", "Maximize", "Restore", "Restore Down" }, new[] { "סגור", "Close" } };

    /// <summary>
    /// Lines that say nothing new: a text that is also the name of the heading or of the control beside it, and the three buttons of the
    /// window's frame, in programs that draw it by themselves. Two texts that are the same stay: they may be two numbers of a table.
    /// </summary>
    internal static List<int> Extra(IReadOnlyList<JsonObject> all)
    {
        var extra = new List<int>();
        string Kind(int i) => all[i]["k"]!.GetValue<string>();
        string Name(int i) => all[i]["x"] is JsonArray runs ? string.Concat(runs.Select(r => r!["t"]!.GetValue<string>())).Trim() : all[i]["t"]?.GetValue<string>() ?? "";
        bool IsText(int i) => Kind(i) is "text" or "p" && !(all[i]["x"] is JsonArray runs && runs.Any(r => r!["l"] != null));
        int before = -1; // the last one that stays
        for (int i = 0; i < all.Count; i++)
        {
            if (i + 2 < all.Count && Enumerable.Range(0, 3).All(n => Kind(i + n) == "button" && Frame[n].Contains(Name(i + n))))
            {
                extra.AddRange(new[] { i, i + 1, i + 2 });
                i += 2;
                continue;
            }
            bool twice = IsText(i) && all[i]["v"] == null && Name(i).Length > 0 &&
                (before >= 0 && !IsText(before) && Name(before) == Name(i) || i + 1 < all.Count && !IsText(i + 1) && Name(i + 1) == Name(i));
            // A part of a page is often called by the heading that it begins with.
            twice |= Kind(i) == "h" && before == i - 1 && before >= 0 && Kind(before) == "head" && Name(before) == Name(i);
            if (twice) extra.Add(i); else before = i;
        }
        return extra;
    }

    private static T Get<T>(AutomationElement e, AutomationProperty p, T none) => e.GetCachedPropertyValue(p, true) is T v ? v : none;

    private static string Cut(string s, int most) => s.Length > most ? s[..most] + "…" : s;

    /// <summary>One line, without what isn't seen anyway.</summary>
    private static string Line(string? s) => Regex.Replace(s ?? "", @"[\s\u200b\ufeff\ue000-\uf8ff\ufffc]+", " ").Trim();

    private static IEnumerable<AutomationElement> Inside(AutomationElement e)
    {
        AutomationElementCollection? all;
        try { all = e.CachedChildren; } catch (InvalidOperationException) { yield break; }
        if (all == null) yield break;
        foreach (AutomationElement c in all) yield return c;
    }

    private static void Walk(AutomationElement e, Shot shot, HashSet<int> apart, int depth) => Walk(Inside(e), shot, apart, depth);

    private static void Walk(IEnumerable<AutomationElement> all, Shot shot, HashSet<int> apart, int depth)
    {
        foreach (var c in all)
        {
            if (shot.Items.Count >= MostItems || shot.Size > MostAll) { shot.More = true; return; }
            if (depth > 60) return;
            // It is there by itself already.
            if (Get(c, AutomationElement.NativeWindowHandleProperty, 0) is not 0 and var n && apart.Contains(n)) continue;
            Add(c, shot, apart, depth);
        }
    }

    private static void Add(AutomationElement e, Shot shot, HashSet<int> apart, int depth)
    {
        var type = Get<ControlType?>(e, AutomationElement.ControlTypeProperty, null) ?? ControlType.Custom;
        // The window's own frame, and parts that only a mouse needs.
        if (type == ControlType.TitleBar || type == ControlType.ScrollBar || type == ControlType.Thumb || type == ControlType.Separator || type == ControlType.Header) return;
        var name = Line(Get(e, AutomationElement.NameProperty, ""));
        bool press = Get(e, AutomationElement.IsInvokePatternAvailableProperty, false);
        var toggle = e.GetCachedPropertyValue(TogglePattern.ToggleStateProperty, true) as ToggleState?;
        var selected = e.GetCachedPropertyValue(SelectionItemPattern.IsSelectedProperty, true) as bool?;
        var expand = e.GetCachedPropertyValue(ExpandCollapsePattern.ExpandCollapseStateProperty, true) as ExpandCollapseState?;
        if (expand == ExpandCollapseState.LeafNode) expand = null;
        bool secret = Get(e, AutomationElement.IsPasswordProperty, false);
        int under = 0;
        var page = shot.Page;
        // Only to be read: in a page a line of a list, or a row of a table, is mostly just text.
        bool still = page != null && !press && toggle == null && selected == null;

        void Put(string kind, string text, Action<JsonObject>? more = null, bool acts = true)
        {
            page?.Flow.Break();
            var o = new JsonObject { ["k"] = kind, ["t"] = Cut(text, MostText), ["r"] = Key(e) };
            if (acts && !Get(e, AutomationElement.IsEnabledProperty, true)) o["off"] = true;
            if (expand != null) o["x"] = expand != ExpandCollapseState.Collapsed;
            if (shot.Bar > 0 && kind is "button" or "tab" or "menu" or "link") o["g"] = shot.Bar;
            more?.Invoke(o);
            shot.Items.Add(o);
            shot.Elements.Add(e);
            shot.Size += 40 + text.Length + (o["v"]?.GetValue<string>().Length ?? 0);
            if (acts) shot.Actions++;
        }

        if (type == ControlType.Edit || type == ControlType.Document)
        {
            var value = e.GetCachedPropertyValue(ValuePattern.ValueProperty, true) as string;
            // A text that is too long for the phone can't be written there: what was cut would be lost.
            bool fixedText = Get(e, ValuePattern.IsReadOnlyProperty, true) || value?.Length > MostValue;
            if (type == ControlType.Edit || value != null && !fixedText)
            {
                Put("field", name, o =>
                {
                    if (secret) o["secret"] = true;
                    else o["v"] = Cut(value ?? Text(e), MostValue);
                    if (fixedText) o["ro"] = true;
                    if (type == ControlType.Document || (value ?? "").Contains('\n')) o["ml"] = true;
                }, acts: !fixedText);
                return;
            }
            if (!Inside(e).Any())
            {
                var text = Text(e).Trim();
                if (text.Length > 0) Put("text", "", o => o["v"] = Cut(text, MostValue), acts: false);
                return;
            }
        }
        else if (type == ControlType.Text)
        {
            if (page != null) PageText(e, shot, apart, depth);
            else if (name.Length > 0) Put("text", name, acts: false);
            return;
        }
        else if (page is { Inline: true } && type == ControlType.Hyperlink && Get(e, AutomationElement.IsEnabledProperty, true) && (name.Length > 0 ? Soft(e) : Words(e, "")) is { Length: > 0 } link)
        {
            Say(link, e, shot, false, shot.Links.Count);
            shot.Links.Add(e);
            shot.Actions++;
            return;
        }
        else if (still && type == ControlType.ListItem)
        {
            var kids = Inside(e).ToList();
            var mark = kids.Count > 0 && IsWords(kids[0]) && !Inside(kids[0]).Any() ? TextFlow.Mark(Soft(kids[0])) : null;
            if (mark != null) kids.RemoveAt(0);
            bool inline = page!.Inline;
            page.Inline = true;
            page.Flow.Item(mark, () => { if (kids.Count > 0) Walk(kids, shot, apart, depth + 1); else Say(Soft(e), e, shot); });
            page.Inline = inline;
            return;
        }
        else if (still && type == ControlType.DataItem && Cells(e) is { } cells)
        {
            Put("row", cells, acts: false);
            foreach (var cell in Inside(e)) foreach (var c in Inside(cell)) if (!IsWords(c)) Rest(c, shot, apart, depth + 2);
            page!.Flow.Break();
            return;
        }
        else if (type == ControlType.CheckBox || type == ControlType.RadioButton || toggle != null && type == ControlType.Button)
        {
            var label = name.Length > 0 ? name : Words(e, "");
            if (label.Length == 0) label = Line(Get(e, AutomationElement.HelpTextProperty, ""));
            if (label.Length > 0) Put(type == ControlType.RadioButton ? "radio" : "check", label, o => o["on"] = type == ControlType.RadioButton ? selected == true : toggle == ToggleState.On);
            return;
        }
        else if (type == ControlType.Button || type == ControlType.SplitButton || type == ControlType.Hyperlink || type == ControlType.MenuItem || type == ControlType.TabItem)
        {
            var label = name.Length > 0 ? name : Words(e, "");
            if (label.Length == 0) label = Line(Get(e, AutomationElement.HelpTextProperty, ""));
            if (label.Length > 0) Put(type == ControlType.TabItem ? "tab" : type == ControlType.Hyperlink ? "link" : type == ControlType.MenuItem ? "menu" : "button", label, o =>
            {
                if (selected != null) o["on"] = selected;
                else if (toggle != null) o["on"] = toggle == ToggleState.On;
            });
            // An open menu, or the page of a tab, may be inside of it. The words of a button are already its name.
            if (type == ControlType.MenuItem || type == ControlType.TabItem)
            {
                int bar = shot.Bar;
                shot.Bar = 0;
                foreach (var c in Inside(e)) if (!IsWords(c)) Add(c, shot, apart, depth + 1);
                shot.Bar = bar;
            }
            return;
        }
        else if (type == ControlType.ListItem || type == ControlType.TreeItem || type == ControlType.DataItem && !still)
        {
            // A row: what is written in all of its cells. Its own name is sometimes only what the programmer called it.
            var words = Words(e, name);
            var text = Regex.IsMatch(name, @"^[\w]+(\.[\w+`]+)+$") ? words : words.Length > 0 && name.Length > 0 ? name + " · " + words : name + words;
            if (text.Length > 0) Put("item", text, o =>
            {
                if (selected != null) o["on"] = selected;
                if (press) o["open"] = true;
                if (toggle != null) o["check"] = toggle == ToggleState.On;
            });
            foreach (var c in Inside(e)) if (!IsWords(c)) Rest(c, shot, apart, depth + 1);
            return;
        }
        else if (type == ControlType.ComboBox)
        {
            var value = e.GetCachedPropertyValue(ValuePattern.ValueProperty, true) as string ?? Line(Inside(e).Where(c => Get(c, SelectionItemPattern.IsSelectedProperty, false)).Select(c => Get(c, AutomationElement.NameProperty, "")).FirstOrDefault());
            if (value.Length == 0) value = Chosen(e);
            Put("combo", name, o => o["v"] = Cut(value, MostText));
            // Its lines, while it is open, and a field to write in.
            foreach (var c in Inside(e))
                if (expand == ExpandCollapseState.Expanded || Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null) == ControlType.Edit)
                    if (Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null) != ControlType.Button) Add(c, shot, apart, depth + 1);
            return;
        }
        else if (type == ControlType.ProgressBar || type == ControlType.Slider || type == ControlType.Spinner)
        {
            var value = e.GetCachedPropertyValue(ValuePattern.ValueProperty, true) as string;
            if (string.IsNullOrEmpty(value) && e.GetCachedPropertyValue(RangeValuePattern.ValueProperty, true) is double d) value = Math.Round(d, 1).ToString(System.Globalization.CultureInfo.InvariantCulture);
            if (!string.IsNullOrEmpty(value)) Put("text", name, o => o["v"] = Cut(value, MostText), acts: false);
            if (type != ControlType.Spinner) return;
        }
        else if (type == ControlType.Group && name.Length > 0 && Inside(e).Any())
        {
            Put("head", name, acts: false);
            under = shot.Items.Count;
        }
        else if (press && name.Length > 0 && !Inside(e).Any())
        {
            Put("button", name);
            return;
        }

        // What stands side by side there stays so on the phone.
        int outer = shot.Bar;
        if (type == ControlType.ToolBar || type == ControlType.MenuBar) shot.Bar = ++shot.Bars;
        if (shot.Rich && type == ControlType.Document && Get(e, AutomationElement.FrameworkIdProperty, "") == PageMaker) shot.Page = NewPage(shot);
        if (shot.Page is { } now)
        {
            bool inline = now.Inline;
            now.Inline = IsSentence(e);
            void All() => Walk(e, shot, apart, depth + 1);
            if (type == ControlType.List) now.Flow.List(All);
            else if (type == ControlType.Table) now.Flow.Table(All);
            else
            {
                now.Flow.Gap();
                All();
                now.Flow.Gap();
            }
            now.Inline = inline;
        }
        else Walk(e, shot, apart, depth + 1);
        shot.Page = page;
        shot.Bar = outer;
        // There is more of it than what the program has ready now.
        if (Get(e, ScrollPattern.VerticallyScrollableProperty, false) && !shot.More)
        {
            double at = Get(e, ScrollPattern.VerticalScrollPercentProperty, 0d);
            Put("scroll", name, o => { o["up"] = at > .5; o["down"] = at < 99.5; }, acts: false);
        }
        // How much belongs to the heading: the phone can fold it.
        if (under > 0) shot.Items[under - 1]!["n"] = shot.Items.Count - under;
    }

    // ---------------------------------------------------------------- a page

    private static PageNow NewPage(Shot shot)
    {
        PageNow page = null!;
        page = new PageNow(new TextFlow(kind =>
        {
            var o = new JsonObject { ["k"] = kind, ["r"] = Key(page.At!) };
            shot.Items.Add(o);
            shot.Elements.Add(page.At!);
            shot.Size += 40;
            return o;
        }));
        return page;
    }

    /// <summary>The name of a piece of text as it is, with the spaces at its sides: they tell whether it goes on with the word before it.</summary>
    private static string Soft(AutomationElement e) => Regex.Replace(Regex.Replace(Get(e, AutomationElement.NameProperty, ""), @"[\u200b\ufeff\ue000-\uf8ff\ufffc]+", ""), @"\s+", " ");

    private static System.Windows.Rect Place(AutomationElement e) => Get(e, AutomationElement.BoundingRectangleProperty, System.Windows.Rect.Empty);

    private static string Role(AutomationElement e) => TextFlow.Role(Get(e, AutomationElement.LocalizedControlTypeProperty, ""));

    /// <summary>There is text here that isn't inside anything, so a link beside it is a part of a sentence.</summary>
    private static bool IsSentence(AutomationElement e) => Inside(e).Any(c => Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null) == ControlType.Text && !Inside(c).Any()
        && !TextFlow.IsHeading(Role(c)) && Get(c, AutomationElement.NameProperty, "").Any(char.IsLetterOrDigit));

    private static void Say(string text, AutomationElement e, Shot shot, bool code = false, int press = -1)
    {
        var (page, box) = (shot.Page!, Place(e));
        // Written for who listens to the page, and not seen in it.
        if (press < 0 && !box.IsEmpty && box.Height <= 2) return;
        text = Cut(text, MostValue);
        page.At = e;
        // Words with a space between them only on the screen. What touches is one word: a letter before a link, or a part of a word that is bold.
        var last = page.Last;
        if (!last.IsEmpty && !box.IsEmpty && Math.Max(box.Left - last.Right, last.Left - box.Right) >= 2.5) page.Flow.Gap();
        page.Last = box;
        page.Flow.Words(text, box.Top, box.Bottom, page.Bold, page.Slanted, code, null, press);
        shot.Size += text.Length;
    }

    /// <summary>A text of a page: a piece of a paragraph, or a heading, bold words or code, with what is inside of them.</summary>
    private static void PageText(AutomationElement e, Shot shot, HashSet<int> apart, int depth)
    {
        var page = shot.Page!;
        var role = Role(e);
        if (TextFlow.IsCode(role))
        {
            var (pieces, size) = (new List<(string, double, double)>(), 0);
            foreach (var x in Leaves(e, 0))
            {
                if (size > MostCode) { pieces.Add(("…", double.PositiveInfinity, double.PositiveInfinity)); break; }
                // The spaces at the beginning of a line of code are a part of it.
                var (text, box) = (Cut(Get(x, AutomationElement.NameProperty, ""), MostCode), Place(x));
                pieces.Add((text, box.Top, box.Bottom));
                size += text.Length;
            }
            page.At = e;
            page.Flow.Block(pieces, Place(e).Top, Place(e).Bottom, page.Bold);
            shot.Size += size;
            return;
        }
        // A picture alone inside of it says nothing here, and its name does.
        bool inside = Leaves(e, 0).Any(x => !ReferenceEquals(x, e));
        void All() { if (inside) Walk(e, shot, apart, depth + 1); else Say(Soft(e), e, shot); }
        var was = (page.Bold, page.Slanted, page.Inline);
        if (TextFlow.IsHeading(role))
        {
            (page.Bold, page.Inline) = (false, true);
            page.Flow.Heading(All);
        }
        else
        {
            page.Bold |= TextFlow.IsStrong(role);
            page.Slanted |= TextFlow.IsSlanted(role);
            All();
        }
        (page.Bold, page.Slanted, page.Inline) = was;
    }

    /// <summary>The texts inside a text that have nothing more inside of them, or itself.</summary>
    private static IEnumerable<AutomationElement> Leaves(AutomationElement e, int depth)
    {
        bool any = false;
        foreach (var c in Inside(e))
        {
            var type = Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null);
            if (depth > 40 || type == ControlType.Image || type == ControlType.Button) continue;
            foreach (var x in Leaves(c, depth + 1)) { any = true; yield return x; }
        }
        if (!any && Get<ControlType?>(e, AutomationElement.ControlTypeProperty, null) is var t && (t == ControlType.Text || t == ControlType.Hyperlink)) yield return e;
    }

    /// <summary>A row of a table as one line, or null when this isn't one: pages are sometimes arranged by tables, and a cell there is a whole page.</summary>
    private static string? Cells(AutomationElement e)
    {
        var cells = Inside(e).ToList();
        if (cells.Count < 2 || cells.Any(c => Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null) is var t && t != ControlType.DataItem && t != ControlType.HeaderItem)) return null;
        var texts = new List<string>();
        foreach (var c in cells)
        {
            var all = Leaves(c, 0).Take(9).ToList();
            var text = all.Count > 0 ? Line(string.Concat(all.Select(x => Get(x, AutomationElement.NameProperty, "")))) : Line(Get(c, AutomationElement.NameProperty, ""));
            if (all.Count > 8 || text.Length > MostText) return null;
            texts.Add(text);
        }
        var row = string.Join(" | ", texts);
        return row.Length <= MostText && texts.Any(t => t.Length > 0) ? row : null;
    }

    /// <summary>What is inside a row: its words were already taken, and what can be pressed there is a line of its own.</summary>
    private static void Rest(AutomationElement e, Shot shot, HashSet<int> apart, int depth)
    {
        var type = Get<ControlType?>(e, AutomationElement.ControlTypeProperty, null);
        if (type == ControlType.Edit && Get(e, ValuePattern.IsReadOnlyProperty, true)) return;
        // The columns of Windows Explorer say that they can be written in, and they can't: the name of every file came twice.
        if (type == ControlType.Edit && Get(e, AutomationElement.AutomationIdProperty, "").StartsWith("System.", StringComparison.Ordinal)) return;
        if (type == ControlType.Custom || type == ControlType.Pane || type == ControlType.Group || type == ControlType.Image)
        {
            foreach (var c in Inside(e)) if (!IsWords(c)) Rest(c, shot, apart, depth + 1);
            return;
        }
        if (shot.Items.Count < MostItems && depth < 60) Add(e, shot, apart, depth);
    }

    private static bool IsWords(AutomationElement e) => Get<ControlType?>(e, AutomationElement.ControlTypeProperty, null) is var t && (t == ControlType.Text || t == ControlType.Image);

    /// <summary>The texts inside an element, without those that <paramref name="known"/> has.</summary>
    private static string Words(AutomationElement e, string known)
    {
        var found = new List<string>();
        void Look(AutomationElement x, int depth)
        {
            foreach (var c in Inside(x))
            {
                if (found.Count >= 12 || depth > 6) return;
                var type = Get<ControlType?>(c, AutomationElement.ControlTypeProperty, null);
                if (type == ControlType.ListItem || type == ControlType.TreeItem || type == ControlType.DataItem || type == ControlType.Button) continue;
                var s = type == ControlType.Edit ? Line(c.GetCachedPropertyValue(ValuePattern.ValueProperty, true) as string) : type == ControlType.Text ? Line(Get(c, AutomationElement.NameProperty, "")) : "";
                if (Get(c, AutomationElement.IsPasswordProperty, false)) s = "";
                if (s.Length > 0 && !known.Contains(s) && !found.Contains(s)) found.Add(s);
                if (type != ControlType.Text && type != ControlType.Edit) Look(c, depth + 1);
            }
        }
        Look(e, 0);
        return string.Join(" · ", found);
    }

    /// <summary>What is chosen in a closed list: its lines aren't there while it is closed.</summary>
    private static string Chosen(AutomationElement e)
    {
        try { return Has<SelectionPattern>(e, SelectionPattern.Pattern)?.Current.GetSelection().Select(x => Line(x.Current.Name)).FirstOrDefault() ?? ""; }
        catch { return ""; }
    }

    /// <summary>A long text (a document).</summary>
    private static string Text(AutomationElement e)
    {
        if (!Get(e, AutomationElement.IsTextPatternAvailableProperty, false) || Get(e, AutomationElement.IsPasswordProperty, false)) return "";
        try { return ((TextPattern)e.GetCurrentPattern(TextPattern.Pattern)).DocumentRange.GetText(MostValue + 1).Replace("\r\n", "\n").Replace('\r', '\n'); }
        catch { return ""; }
    }

    /// <summary>The same thing has the same one in the next list, so that the phone keeps its place.</summary>
    private static string Key(AutomationElement e) => e.GetCachedPropertyValue(AutomationElement.RuntimeIdProperty, true) is int[] id ? string.Join('.', id.Skip(1).TakeLast(3)) : "";

    // ---------------------------------------------------------------- doing

    /// <summary>
    /// "outline-do": <paramref name="act"/> is "press" (a button, a box, choosing a line, opening a list), "open" (as a double click),
    /// "set" (writes <paramref name="text"/> in a field, in place of what is there), "up" or "down" (more of a list).
    /// <paramref name="link"/>: not a line, but a link inside of one.
    /// </summary>
    public static async Task DoAsync(IntPtr h, string tag, int i, string act, string? text, int link = -1)
    {
        AutomationElement? e = null;
        lock (Shots) if (Shots.TryGetValue(h, out var l) && l.FirstOrDefault(x => x.Tag == tag) is { } shot)
        {
            var from = link >= 0 ? shot.Links : shot.Elements;
            var at = link >= 0 ? link : i;
            if (at >= 0 && at < from.Count) e = from[at];
        }
        if (e == null) throw new RemoteException("stale", "החלון במחשב השתנה בינתיים. נסה שוב.");
        if (Native.IsHigher(h)) throw new RemoteException("denied", "התוכנה הזו רצה כמנהל, ולכן ווינדוס לא מאפשר לשלוט בה מכאן");
        // A program may answer only after the dialog that it opened was closed: it isn't waited for.
        var work = Task.Run(() => Do(h, e, act, text));
        if (await Task.WhenAny(work, Task.Delay(4000)).ConfigureAwait(false) != work) return;
        try { await work.ConfigureAwait(false); }
        catch (ElementNotAvailableException) { throw new RemoteException("stale", "החלון במחשב השתנה בינתיים. נסה שוב."); }
        catch (ElementNotEnabledException) { throw new RemoteException("off", "זה לא פעיל עכשיו בתוכנה"); }
        catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.COMException or ArgumentException)
        {
            Log.Write($"outline {act}: {ex.Message}");
            throw new RemoteException("io", "התוכנה לא קיבלה את הפעולה. אפשר לנסות בתצוגת התמונה.");
        }
    }

    private static T? Has<T>(AutomationElement e, AutomationPattern p) where T : BasePattern => e.TryGetCurrentPattern(p, out var x) ? (T)x : null;

    private static void Do(IntPtr h, AutomationElement e, string act, string? text)
    {
        switch (act)
        {
            case "set":
                (Has<ValuePattern>(e, ValuePattern.Pattern) ?? throw new InvalidOperationException("no value")).SetValue(text ?? "");
                return;
            case "up" or "down":
                Has<ScrollPattern>(e, ScrollPattern.Pattern)?.ScrollVertical(act == "up" ? ScrollAmount.LargeDecrement : ScrollAmount.LargeIncrement);
                return;
            case "open":
                if (Has<InvokePattern>(e, InvokePattern.Pattern) is { } open) open.Invoke();
                else Click(h, e, 2);
                return;
            case "press":
                break;
            default:
                throw new RemoteException("unsupported", "הפעולה הזו לא מוכרת");
        }
        var type = e.Current.ControlType;
        bool line = type == ControlType.ListItem || type == ControlType.TreeItem || type == ControlType.DataItem || type == ControlType.TabItem || type == ControlType.RadioButton;
        // A line is chosen, and not opened: that is "open". What has more inside is opened and closed.
        if (line && Has<SelectionItemPattern>(e, SelectionItemPattern.Pattern) is { } choose)
        {
            bool was = choose.Current.IsSelected;
            choose.Select();
            // One line was chosen in a list that opens: it closes, as by a tap.
            var up = e;
            for (int i = 0; type == ControlType.ListItem && i < 3 && (up = TreeWalker.ControlViewWalker.GetParent(up)) != null; i++)
                if (up.Current.ControlType == ControlType.ComboBox) { Has<ExpandCollapsePattern>(up, ExpandCollapsePattern.Pattern)?.Collapse(); break; }
            if (!was || type != ControlType.TreeItem) return;
        }
        if (type != ControlType.TreeItem && type != ControlType.ComboBox && Has<InvokePattern>(e, InvokePattern.Pattern) is { } invoke) { invoke.Invoke(); return; }
        if (Has<TogglePattern>(e, TogglePattern.Pattern) is { } toggle) { toggle.Toggle(); return; }
        if (Has<ExpandCollapsePattern>(e, ExpandCollapsePattern.Pattern) is { } expand && expand.Current.ExpandCollapseState != ExpandCollapseState.LeafNode)
        {
            if (expand.Current.ExpandCollapseState == ExpandCollapseState.Collapsed) expand.Expand(); else expand.Collapse();
            return;
        }
        Click(h, e, 1);
    }

    /// <summary>Nothing of the interface fits: a click in the middle of it, straight to the window.</summary>
    private static void Click(IntPtr h, AutomationElement e, int times)
    {
        var r = e.Current.BoundingRectangle;
        if (r.IsEmpty || r.Width < 1) throw new InvalidOperationException("not on the screen");
        var grab = new WindowGrabber(h);
        var input = new WindowInput(grab);
        input.Input(new JsonObject { ["t"] = "click", ["b"] = 0, ["n"] = times }, grab.Monitors()[0], (int)(r.X + r.Width / 2), (int)(r.Y + r.Height / 2), false);
        input.Close();
    }
}
