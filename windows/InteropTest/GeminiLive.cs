using System.Diagnostics;
using System.Text.Json.Nodes;
using BtBridge.Core;
using BtBridge.Core.Gemini;
using BtBridge.Core.GoogleMail;

/// <summary>
/// "geminitest &lt;profile&gt; &lt;c_...&gt; &lt;parts&gt;": the service on a channel to a small phone, with a browser profile where somebody is
/// signed in for tests ("… כרום" is added for Chrome). Parts, with commas: read, send, long, stop, file, drop, name, del.
/// <para>Asks, renames and deletes only in the conversation that was given, and only while its name begins with "ניסיון גשר". Of
/// the other conversations it prints numbers only.</para>
/// </summary>
static class GeminiLive
{
    private const string Mark = "ניסיון גשר";

    public static async Task<int> Run(string profile, string chat, string parts)
    {
        int fails = 0, next = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static async Task<bool> Until(Func<bool> f, double seconds) { for (int i = 0; i < seconds * 20 && !f(); i++) await Task.Delay(50); return f(); }
        static bool Ok(JsonObject a) => a["ok"]?.GetValue<bool>() == true;
        static string Cut(string s) => s.Length > 160 ? s[..160] + "…" : s;

        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-gemini-live");
        Directory.CreateDirectory(Log.Dir);
        BrowserHost.ProfileDir = profile;
        var bridge = new Bridge();
        bridge.Settings.AllowControl = true;
        bridge.Settings.DownloadDir = Path.Combine(Log.Dir, "inbox");
        bridge.Settings.Browser = "chrome";
        var (pc, phone) = await AppsTests.Pair(bridge);
        var got = new List<JsonObject>();
        AppChannel? c = null;
        List<JsonObject> All(string t) { lock (got) return got.Where(m => m["t"].Str() == t).ToList(); }
        int Say(string t, JsonObject o) { o["t"] = t; o["id"] = ++next; c!.Send(o); return next; }
        async Task<JsonObject> Reply(int id, double seconds)
        {
            JsonObject? a = null;
            await Until(() => (a = All("answer").Find(m => m["id"].Long() == id)) != null, seconds);
            return a ?? new JsonObject { ["ok"] = false, ["err"] = "no answer" };
        }
        Task<JsonObject> Ask(string t, JsonObject o, double seconds = 90) => Reply(Say(t, o), seconds);
        JsonObject Question(string key, string q) => new() { ["key"] = key, ["c"] = chat, ["q"] = q };
        // The answer as the phone builds it from the pieces.
        string Built(string key, out int pieces)
        {
            var s = "";
            pieces = 0;
            foreach (var m in All("say").Where(m => m["key"].Str() == key)) { s = s[..(int)m["from"].Long()] + m["a"].Str(); pieces++; }
            return s;
        }
        async Task<JsonObject> Turns(int n) => await Ask("chat", new JsonObject { ["c"] = chat, ["n"] = n });
        async Task<string> Title() => (await Ask("list", new JsonObject { ["n"] = 50 }))["items"].All().FirstOrDefault(x => x!["c"].Str() == chat)?["s"].Str() ?? "";
        async Task Open()
        {
            lock (got) got.Clear();
            c = await AppsTests.OpenOn(phone, "gemini", got, true, "gemini.google.com");
            c.Send(new JsonObject { ["t"] = "sync" });
            if (!await Until(() => All("status").LastOrDefault() is { } s && Ok(s), 80)) throw new RemoteException("status", All("status").LastOrDefault()?["msg"].Str() ?? "no status");
        }
        try
        {
            var clock = Stopwatch.StartNew();
            await Open();
            Console.WriteLine($"INFO ready after {clock.ElapsedMilliseconds} ms");
            var title = await Title();
            // Nothing is touched if this isn't surely the conversation for tests.
            if (!title.StartsWith(Mark)) { Check("TEST-CONVERSATION", false, "not found or has another name"); return 1; }
            var run = DateTime.Now.ToString("HHmmss");
            foreach (var part in parts.Split(','))
            {
                clock.Restart();
                switch (part)
                {
                    case "read":
                    {
                        var l1 = await Ask("list", new JsonObject { ["n"] = 25 });
                        var ids = l1["items"].All().Select(x => x!["c"].Str()).ToHashSet();
                        var l2 = await Ask("list", new JsonObject { ["n"] = 25, ["more"] = l1["more"].Str() });
                        Check("LIST", Ok(l1) && ids.Count == 25, $"{ids.Count} {l1["err"]}");
                        Check("LIST-NEXT", Ok(l2) && l2["items"].All().Any() && l2["items"].All().All(x => !ids.Contains(x!["c"].Str())), l2["err"].Str());
                        Check("LIST-TIMES", l1["items"].All().All(x => x!["at"].Long() > 1_600_000_000_000));
                        var t1 = await Turns(2);
                        var t2 = await Ask("chat", new JsonObject { ["c"] = chat, ["n"] = 2, ["more"] = t1["more"].Str() });
                        Check("CHAT", Ok(t1) && t1["items"].All().Count() == 2 && t1["items"].All().All(x => x!["q"].Str().Length > 0 && x["at"].Long() > 0), t1["err"].Str());
                        Check("CHAT-NEXT", Ok(t2) && t2["items"].All().Any() && t2["items"].At(0)!["id"].Str() != t1["items"].At(1)!["id"].Str(), t2["err"].Str());
                        var m = await Ask("modes", new JsonObject());
                        Check("MODES", Ok(m) && m["items"].All().Any(x => x!["on"]?.GetValue<bool>() == true), m.ToJsonString());
                        Console.WriteLine($"INFO modes {m["items"]?.ToJsonString()}");
                        var none = await Ask("chat", new JsonObject { ["c"] = "c_0000000000000000", ["n"] = 2 });
                        Console.WriteLine($"INFO a conversation that isn't there: ok={Ok(none)} {none["code"]} {none["err"]}");
                        break;
                    }
                    case "send":
                    {
                        var q = $"{Mark} {run}: ענה במילה אחת בלבד, מהי בירת צרפת?\nשורה שנייה עם \"מרכאות\" ו-<סימן>";
                        int id = Say("send", Question("s" + run, q));
                        await Until(() => All("say").Any(m => m["a"].Str().Length > 0), 60);
                        Console.WriteLine($"INFO first words after {clock.ElapsedMilliseconds} ms");
                        var a = await Reply(id, 90);
                        Check("SEND", Ok(a) && a["c"].Str() == chat && a["turn"]?["a"].Str().Contains("פריז") == true, Cut(a.ToJsonString()));
                        Check("SEND-WORDS", GeminiWords.Bare(a["turn"]?["q"].Str() ?? "") == GeminiWords.Bare(q), a["turn"]?["q"].Str() ?? "");
                        var again = await Ask("send", Question("s" + run, q));
                        Check("SEND-ONCE", again["turn"]?["id"].Str() == a["turn"]?["id"].Str() && (await Turns(5))["items"].All().Count(x => x!["q"].Str().Contains(run)) == 1);
                        Console.WriteLine($"INFO whole {clock.ElapsedMilliseconds} ms, model {a["turn"]?["m"]}");
                        break;
                    }
                    case "long":
                    {
                        var key = "l" + run;
                        var a = await Ask("send", Question(key, $"{Mark} {run}: כתוב את המספרים מ-1 עד 150, כל מספר בשורה נפרדת, בלי שום טקסט נוסף"), 120);
                        var built = Built(key, out int pieces);
                        var whole = a["turn"]?["a"].Str() ?? "";
                        Check("LONG", Ok(a) && whole.Contains("150"), Cut(a.ToJsonString()));
                        // In their order, and nothing is missing.
                        Check("LONG-PIECES", pieces > 1 && whole.StartsWith(built.TrimEnd()) && built.Length > whole.Length / 2, $"{pieces} pieces, {built.Length} of {whole.Length}");
                        Console.WriteLine($"INFO {pieces} pieces, {built.Length} of {whole.Length}, {clock.ElapsedMilliseconds} ms");
                        break;
                    }
                    case "stop":
                    {
                        var key = "p" + run;
                        int id = Say("send", Question(key, $"{Mark} {run}: כתוב חיבור ארוך מאוד, לפחות 2000 מילים, על עצי פרי"));
                        await Until(() => Built(key, out _).Length > 100, 60);
                        var had = Built(key, out _).Length;
                        clock.Restart();
                        await Ask("stop", new JsonObject { ["key"] = key });
                        var a = await Reply(id, 40);
                        Check("STOP", had > 0 && Ok(a) && a["turn"]?["a"].Str() is { Length: > 0 and < 8000 }, Cut(a.ToJsonString()));
                        Console.WriteLine($"INFO stopped {clock.ElapsedMilliseconds} ms after asking, had {had}, kept {a["turn"]?["a"].Str().Length}");
                        break;
                    }
                    case "file":
                    {
                        using var pic = new System.Drawing.Bitmap(400, 200);
                        using (var g = System.Drawing.Graphics.FromImage(pic))
                        using (var font = new System.Drawing.Font("Arial", 70))
                        {
                            g.Clear(System.Drawing.Color.White);
                            g.DrawString("7294", font, System.Drawing.Brushes.Black, 40, 40);
                        }
                        using var png = new MemoryStream();
                        pic.Save(png, System.Drawing.Imaging.ImageFormat.Png);
                        async Task<bool> Up(string key, string name, string type, byte[] data) =>
                            Ok(await Ask("up", new JsonObject { ["key"] = key, ["name"] = name, ["ty"] = type, ["off"] = 0, ["data"] = Convert.ToBase64String(data), ["end"] = true }));
                        Check("UP", await Up("a" + run, "תמונת ניסיון.png", "image/png", png.ToArray()) && await Up("b" + run, "מילה.txt", "text/plain", System.Text.Encoding.UTF8.GetBytes("המילה הסודית היא: אגוז")));
                        var q = Question("f" + run, $"{Mark} {run}: מה המספר שכתוב בתמונה, ומה המילה הסודית שבקובץ? ענה רק את שניהם");
                        q["files"] = new JsonArray("a" + run, "b" + run);
                        var a = await Ask("send", q, 150);
                        var words = a["turn"]?["a"].Str() ?? "";
                        Check("PICTURE", Ok(a) && words.Contains("7294"), Cut(a.ToJsonString()));
                        Check("TEXT-FILE", words.Contains("אגוז"), Cut(words));
                        Check("FILES-LISTED", a["turn"]?["f"].All().Count() == 2, a["turn"]?["f"]?.ToJsonString() ?? "none");
                        Console.WriteLine($"INFO files {a["turn"]?["f"]?.ToJsonString()} {clock.ElapsedMilliseconds} ms");
                        break;
                    }
                    case "drop":
                    {
                        var q = Question("d" + run, $"{Mark} {run}: כתוב שלוש פסקאות על הים");
                        Say("send", (JsonObject)q.DeepClone());
                        await Until(() => All("say").Any(m => m["key"].Str() == "d" + run && m["a"].Str().Length > 0), 60);
                        c!.Close();
                        await Task.Delay(1500);
                        await Open();
                        Console.WriteLine($"INFO back after {clock.ElapsedMilliseconds} ms");
                        var a = await Ask("send", (JsonObject)q.DeepClone(), 120);
                        Check("DROP", Ok(a) && a["turn"]?["a"].Str().Length > 100, Cut(a.ToJsonString()));
                        int times = (await Turns(5))["items"].All().Count(x => x!["q"].Str() == q["q"].Str());
                        Check("DROP-ONCE", times == 1, times.ToString());
                        break;
                    }
                    case "name":
                    {
                        var a = await Ask("name", new JsonObject { ["c"] = chat, ["s"] = Mark + " \"ב\"" });
                        var now = await Title();
                        Check("NAME", Ok(a) && now == Mark + " \"ב\"", a["err"].Str() + " " + (now.StartsWith(Mark) ? now : ""));
                        await Ask("name", new JsonObject { ["c"] = chat, ["s"] = Mark });
                        Check("NAME-BACK", await Title() == Mark);
                        break;
                    }
                    case "del":
                    {
                        async Task<List<string>> Ids() => (await Ask("list", new JsonObject { ["n"] = 50 }))["items"].All().Select(x => x!["c"].Str()).ToList();
                        var before = await Ids();
                        if (!(await Title()).StartsWith(Mark)) { Check("DEL", false, "another name"); break; }
                        var a = await Ask("del", new JsonObject { ["c"] = chat });
                        await Task.Delay(1500);
                        var after = await Ids();
                        Check("DEL", Ok(a) && !after.Contains(chat), a["err"].Str());
                        // The list is of a fixed length, so one older conversation may come in at its end.
                        Check("DEL-ONLY-IT", before.Where(x => x != chat).All(after.Contains), $"{before.Count} {after.Count}");
                        break;
                    }
                }
            }
        }
        catch (Exception ex) { Check("NO-EXCEPTION", false, ex is RemoteException r ? r.Code + " " + r.Message : ex.ToString()); }
        finally
        {
            c?.Close();
            phone.Close();
            pc.Close();
            await Task.Delay(500);
            bridge.Web.Dispose();
            BrowserHost.CloseAll(TimeSpan.FromSeconds(4));
        }
        Console.WriteLine(fails == 0 ? "GEMINI LIVE OK" : $"GEMINI LIVE FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
