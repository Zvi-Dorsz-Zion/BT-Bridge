using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using BtBridge.Core;

/// <summary>
/// "outlinetest": a program's window as a list (PROTOCOL.md section 7, "outline"), on small windows of the test, outside the screen.
/// "outlinetest windows": how long it takes on the windows that are open now, and how many lines come. What is in them isn't printed.
/// </summary>
static class OutlineTests
{
    public static async Task<int> Run(bool windows)
    {
        if (windows)
        {
            foreach (var w in AppWindows.List().OfType<JsonObject>())
            {
                // Asking a browser for this turns on its accessibility, which stays on and slows it.
                if (w["app"]!.GetValue<string>() is "chrome" or "msedge" || w["min"]!.GetValue<bool>()) continue;
                var t = System.Diagnostics.Stopwatch.StartNew();
                string got;
                try
                {
                    var r = await Outline.ReadAsync(new IntPtr(w["h"]!.GetValue<long>()), null, false);
                    var kinds = r["items"]!.AsArray().GroupBy(x => x!["k"]!.GetValue<string>()).Select(g => g.Key + " " + g.Count());
                    got = $"good={r["good"]} {r.ToJsonString().Length} chars, {string.Join(", ", kinds)}";
                }
                catch (Exception ex) { got = ex.Message; }
                Console.WriteLine($"{w["app"]}: {t.ElapsedMilliseconds} ms, {got}");
            }
            return 0;
        }

        int fails = 0, clicks = 0, opened = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static bool Wait(Func<bool> f) { for (int i = 0; i < 40 && !f(); i++) Thread.Sleep(50); return f(); }
        JsonObject Item(string kind, string text) => new() { ["k"] = kind, ["t"] = text };
        var extra = Outline.Extra(new[]
        {
            Item("head", "קול"), Item("text", "קול"), Item("text", "קול"), Item("text", "עוצמה"), Item("check", "עוצמה"), Item("text", "0"), Item("text", "0"),
            Item("button", "מזער"), Item("button", "הגדל"), Item("button", "סגור"), Item("button", "סגור"),
        });
        Check("OUT-EXTRA", extra.SequenceEqual(new[] { 1, 2, 3, 7, 8, 9 }), string.Join(",", extra));
        // The lines of a page: what goes on in the same line of the screen is one paragraph.
        var lines = new List<JsonObject>();
        var flow = new TextFlow(kind => { var o = new JsonObject { ["k"] = kind }; lines.Add(o); return o; });
        flow.Heading(() => flow.Words("כותרת", 0, 20, false, false, false, null));
        flow.Words("ראו ", 30, 50, false, false, false, null);
        flow.Words("כאן", 30, 50, false, false, false, null, 0);
        flow.Words(" ושם", 30, 50, false, false, false, null);
        flow.Words("עוד", 30, 50, true, false, false, null);
        flow.Words("שורה חדשה", 52, 72, false, false, false, null);
        flow.Gap();
        flow.Words("לידה", 52, 72, false, false, false, null);
        flow.List(() => { flow.Item(TextFlow.Mark("1. "), () => { flow.Words("א", 80, 100, false, false, false, null); flow.Words("ב", 102, 122, false, false, false, null); flow.List(() => flow.Item(null, () => flow.Words("ג", 124, 144, false, false, false, null))); }); });
        flow.Block(new[] { ("x", 150d, 160d), ("y", 162d, 172d) }, 150, 172, false);
        flow.Words("סוף", 180, 200, false, false, false, null);
        string Of1(JsonObject o) => o["k"] + ":" + o["m"] + o["in"] + (o["x"] is JsonArray x ? string.Join("/", x.Select(r => r!["t"] + (r["l"] != null ? "*" : "") + (r["b"] != null ? "!" : ""))) : o["t"]!.ToString());
        var written = string.Join(";", lines.Select(Of1)).Replace('\n', '~');
        Check("OUT-PAGE", written == "h:כותרת;p:ראו /כאן*/ ושם/עוד!;p:שורה חדשה לידה;li:1.1א;li:1ב;li:•2ג;code:x~y;p:סוף", written);
        Check("OUT-MARKS", TextFlow.Mark("• ") == "•" && TextFlow.Mark(" .3") == "3." && TextFlow.Mark("2026") == null && TextFlow.Mark("א") == null);
        extra = Outline.Extra(new[] { Item("head", "קול"), new JsonObject { ["k"] = "h", ["x"] = new JsonArray(new JsonObject { ["t"] = "קול" }) }, new JsonObject { ["k"] = "p", ["x"] = new JsonArray(new JsonObject { ["t"] = "עוצמה" }) }, Item("check", "עוצמה"),
            new JsonObject { ["k"] = "p", ["x"] = new JsonArray(new JsonObject { ["t"] = "עוצמה", ["l"] = 0 }) } });
        Check("OUT-PAGE-EXTRA", extra.SequenceEqual(new[] { 1, 2 }), string.Join(",", extra));
        var small = Rec.Zip(Rec.Json(Rec.Res, 5, new JsonObject { ["t"] = new string('א', 5000) }));
        Check("OUT-ZIP", small.Length < 1000 && small[5] == 0 && Rec.Parse(small).Id == 5 && Rec.Zip(new byte[8]).Length == 8, small.Length.ToString());
        Window w1 = null!;
        TextBox box = null!;
        CheckBox tick = null!;
        ListBox list = null!;
        ComboBox combo = null!;
        IntPtr h = IntPtr.Zero;
        var ready = new ManualResetEventSlim();
        var ui = new Thread(() =>
        {
            var press = new Button { Content = "שמור" };
            press.Click += (_, _) => clicks++;
            var dialog = new Button { Content = "שאל אותי" };
            // It stays inside until the dialog is closed: the phone must get its answer anyway.
            dialog.Click += (_, _) => { opened++; new Window { Title = "שאלה", Content = new Button { Content = "כן", IsCancel = true }, Owner = w1, Width = 200, Height = 120, Left = -6000, Top = 150, ShowInTaskbar = false }.ShowDialog(); };
            box = new TextBox { Text = "ישן" };
            System.Windows.Automation.AutomationProperties.SetName(box, "שם");
            var pass = new PasswordBox { Password = "SECRET1" };
            tick = new CheckBox { Content = "לזכור" };
            list = new ListBox { Height = 100 };
            for (int i = 1; i <= 200; i++) list.Items.Add("שורה " + i);
            combo = new ComboBox { ItemsSource = new[] { "אדום", "כחול" }, SelectedIndex = 0 };
            var sp = new StackPanel();
            foreach (UIElement e in new UIElement[] { new TextBlock { Text = "ברוך הבא" }, press, dialog, box, pass, tick, list, combo, new Button { Content = "כבוי", IsEnabled = false } }) sp.Children.Add(e);
            w1 = new Window { Title = "בדיקת רשימה", Content = sp, Width = 420, Height = 420, Left = -6000, Top = 100, ShowActivated = false, ShowInTaskbar = false };
            w1.Show();
            h = new WindowInteropHelper(w1).Handle;
            ready.Set();
            System.Windows.Threading.Dispatcher.Run();
        }) { IsBackground = true };
        ui.SetApartmentState(ApartmentState.STA);
        ui.Start();
        ready.Wait();
        Thread.Sleep(800);

        JsonObject now = null!;
        async Task Read() { var r = await Outline.ReadAsync(h, null, false); now = r; }
        int At(string kind, string text) { var a = now["items"]!.AsArray(); for (int i = 0; i < a.Count; i++) if (a[i]!["k"]!.GetValue<string>() == kind && a[i]!["t"]!.GetValue<string>() == text) return i; return -1; }
        JsonNode? Of(string kind, string text) => At(kind, text) is >= 0 and var i ? now["items"]![i] : null;
        Task Do(string kind, string text, string act, string? s = null) => Outline.DoAsync(h, now["tag"]!.GetValue<string>(), At(kind, text), act, s);
        try
        {
            var watch = System.Diagnostics.Stopwatch.StartNew();
            await Read();
            Console.WriteLine($"TIME {watch.ElapsedMilliseconds} ms");
            Check("OUT-READ", now["good"]!.GetValue<bool>() && At("text", "ברוך הבא") == 0 && At("button", "שמור") == 1 && Of("field", "שם")?["v"]?.GetValue<string>() == "ישן"
                && Of("check", "לזכור")?["on"]?.GetValue<bool>() == false && Of("button", "כבוי")?["off"] != null && Of("item", "שורה 1") != null && Of("combo", "")?["v"]?.GetValue<string>() == "אדום", now.ToJsonString(new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping }));
            Check("OUT-NO-SECRET", !now.ToJsonString().Contains("SECRET") && now["items"]!.AsArray().Any(x => x!["secret"] != null));
            Check("OUT-SAME", (await Outline.ReadAsync(h, now["tag"]!.GetValue<string>(), false))["same"]?.GetValue<bool>() == true);
            await Do("button", "שמור", "press");
            Check("OUT-PRESS", Wait(() => clicks == 1));
            await Do("field", "שם", "set", "חדש");
            Check("OUT-SET", Wait(() => w1.Dispatcher.Invoke(() => box.Text) == "חדש"));
            await Do("check", "לזכור", "press");
            Check("OUT-CHECK", Wait(() => w1.Dispatcher.Invoke(() => tick.IsChecked) == true));
            await Do("item", "שורה 2", "press");
            Check("OUT-CHOOSE", Wait(() => w1.Dispatcher.Invoke(() => list.SelectedIndex) == 1));
            await Read();
            Check("OUT-NEWS", Of("item", "שורה 2")?["on"]?.GetValue<bool>() == true && Of("field", "שם")?["v"]?.GetValue<string>() == "חדש");
            await Do("scroll", "", "down");
            await Read();
            Check("OUT-MORE", Of("scroll", "")?["up"]?.GetValue<bool>() == true, Of("scroll", "")?.ToJsonString() ?? "none");
            await Do("combo", "", "press");
            Thread.Sleep(400);
            await Read();
            Check("OUT-COMBO", now["items"]!.AsArray().Count(x => x!["t"]!.GetValue<string>() == "כחול") == 1, now.ToJsonString());
            await Do("item", "כחול", "press");
            Check("OUT-COMBO-CHOSEN", Wait(() => w1.Dispatcher.Invoke(() => combo.SelectedIndex) == 1), w1.Dispatcher.Invoke(() => combo.SelectedIndex + " open=" + combo.IsDropDownOpen) + now.ToJsonString(new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping }));
            await Read();
            if (Of("combo", "")?["x"]?.GetValue<bool>() == true) { await Do("combo", "", "press"); await Read(); }
            watch.Restart();
            await Do("button", "שאל אותי", "press");
            Check("OUT-DIALOG-NOT-WAITED", watch.ElapsedMilliseconds < 5000 && Wait(() => opened == 1));
            Thread.Sleep(300);
            await Read();
            Check("OUT-DIALOG", At("head", "שאלה") == 0 && At("button", "כן") is > 0 and < 4, now.ToJsonString());
            await Do("button", "כן", "press");
            string code = "";
            try { await Outline.DoAsync(h, "nothing", 0, "press", null); } catch (RemoteException ex) { code = ex.Code; }
            Check("OUT-STALE", code == "stale");
        }
        catch (Exception ex) { Check("OUT", false, ex.ToString()); }
        finally { w1.Dispatcher.BeginInvoke(() => w1.Close()); }
        Thread.Sleep(300);
        string gone = "";
        try { await Outline.ReadAsync(h, null, false); } catch (RemoteException ex) { gone = ex.Code; }
        Check("OUT-GONE", gone == "notfound");
        Console.WriteLine(fails == 0 ? "OK" : "FAIL");
        return fails == 0 ? 0 : 1;
    }
}
