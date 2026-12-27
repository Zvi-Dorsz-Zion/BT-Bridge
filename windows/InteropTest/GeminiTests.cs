using System.Text;
using System.Text.Json.Nodes;
using BtBridge.Core;
using BtBridge.Core.Gemini;
using BtBridge.Core.GoogleMail;

/// <summary>
/// "geminitest": reading Gemini's stream and its answers, and the service on a channel to a small phone. No browser and no account:
/// the conversations come from a pretend source.
/// </summary>
static class GeminiTests
{
    private sealed class FakeGemini : IGemini
    {
        public static readonly List<GeminiTurn> Turns = new();
        public static int Sends, Stops;
        /// <summary>What happens to the next question: "" it is answered, "lost" it goes out and nobody knows, "blocked" the filter stops it.</summary>
        public static string Next = "";
        public static TaskCompletionSource Hold = new();

        public bool Alive => true;
        public Task OpenAsync(CancellationToken ct) => Task.CompletedTask;
        public Task WarmAsync(CancellationToken ct) => Task.CompletedTask;
        public void Rest() { }
        public Task<(List<(string Id, string Title, long Time)> Chats, string More)> ListAsync(int count, string more, CancellationToken ct) =>
            Task.FromResult((new List<(string, string, long)> { ("c_1a", more.Length > 0 ? "ישנה" : "שיחה", 5000) }, more.Length > 0 ? "" : "עוד"));
        public Task<(List<GeminiTurn> Turns, string More)> ChatAsync(string chat, int count, string more, CancellationToken ct)
        {
            lock (Turns) return Task.FromResult((Turns.Where(t => t.Chat == chat).Reverse().Take(count).ToList(), ""));
        }
        public Task<List<(string Id, string Name, string About, bool On)>> ModesAsync(CancellationToken ct) => Task.FromResult(new List<(string, string, string, bool)> { ("m1", "מהיר", "לכל דבר", true) });
        public async Task<GeminiTurn> SendAsync(GeminiAsk ask, Action going, Action<string, string, string> said, CancellationToken ct)
        {
            going();
            if (Next == "blocked") throw new RemoteException("blocked", "נחסם");
            Sends++;
            var t = new GeminiTurn("c_1a", "r_" + Sends, ask.Text, "שלום 😀 לכולם<FollowUp label=\"עוד?\" query=\"כן, עוד\"/>", "דגם", 9000, ask.Files.Select(f => (f.Name, f.Type)).ToList());
            lock (Turns) Turns.Add(t);
            if (Next == "lost") throw new RemoteException("slow", "לא ידוע");
            said("c_1a", "שלום", "דגם");
            await Task.Delay(800, ct);
            said("c_1a", "שלום 😀 לכולם<Follow", "דגם");
            await Task.Delay(800, ct);
            if (Next == "hold") await Hold.Task.WaitAsync(ct);
            return t;
        }
        public Task StopAsync(CancellationToken ct) { Stops++; Hold.TrySetResult(); return Task.CompletedTask; }
        public Task<GeminiTurn?> FindAsync(string chat, string text, long since, CancellationToken ct) { lock (Turns) return Task.FromResult(Turns.LastOrDefault(t => t.Question == text)); }
        public Task RenameAsync(string chat, string title, CancellationToken ct) => Task.CompletedTask;
        public Task DeleteAsync(string chat, CancellationToken ct) => Task.CompletedTask;
        public void Dispose() { }
    }

    // A protocol buffer: a field with bytes, and a field with a number.
    private static byte[] Size(int n) { var b = new List<byte>(); for (; n > 127; n >>= 7) b.Add((byte)(n & 127 | 128)); b.Add((byte)n); return b.ToArray(); }
    private static byte[] F(int field, params byte[][] inside) { var all = inside.SelectMany(x => x).ToArray(); return Size(field << 3 | 2).Concat(Size(all.Length)).Concat(all).ToArray(); }
    private static byte[] F(int field, string s) => F(field, Encoding.UTF8.GetBytes(s));
    private static byte[] N(int field, int n) => Size(field << 3).Concat(Size(n)).ToArray();

    private static string Message(int number, string text, int state) => $"[[{number},[\"{Convert.ToBase64String(F(2, N(1, number), F(7, F(1, N(1, 0), F(4, F(4, F(2, F(1, "c_1a"), F(2, "r_7")), F(5, F(1, "rc_1"), F(2, F(1, text)), F(9, N(1, state))), F(43, "\u200e3 דגם")))))))}\"]]]";

    public static async Task<int> Run()
    {
        int fails = 0, next = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static async Task<bool> Until(Func<bool> f, double seconds) { for (int i = 0; i < seconds * 10 && !f(); i++) await Task.Delay(100); return f(); }
        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-gemini-test-" + Environment.ProcessId);
        Directory.CreateDirectory(Log.Dir);

        // ---- the stream, cut in every possible place
        var stream = "14\n[[1,[\"noop\"]]]" + "99\n" + Message(5, "שלום", 1) + "120\n" + Message(6, "שלום לכולם", 2) + "20\n[[7,[\"" + Convert.ToBase64String(F(4, Array.Empty<byte>())) + "\"]]]";
        bool same = true;
        for (int cut = 0; cut <= stream.Length; cut++)
        {
            var s = new GeminiStream();
            var n = s.Add(stream[..cut]).Concat(s.Add(stream[cut..])).ToList();
            same &= n.Count == 3 && n[0] is { Text: "שלום", Done: false, Chat: "c_1a", Turn: "r_7", Model: "3 דגם" } && n[1] is { Text: "שלום לכולם", Done: true } && n[2] is { Text: null, Done: true };
        }
        Check("STREAM-ANY-CUT", same);
        Check("STREAM-JUNK", GeminiStream.Read("noop") == null && GeminiStream.Read("////") == null && GeminiStream.Read("") == null);

        // ---- the words
        var c1 = GeminiWords.Clean("א [cite: 1, 2]ב[cite_start]\n\n<FollowUp label=\"עוד \\\"זה\\\"?\" query=\"כן\"/>");
        Check("WORDS-CLEAN", c1.Text == "אב" || c1.Text == "א ב", c1.Text);
        Check("WORDS-NEXT", c1.Next.Count == 1 && c1.Next[0] == ("עוד \"זה\"?", "כן"));
        Check("WORDS-HALF-MARK", GeminiWords.Clean("טקסט\n<Follow").Text == "טקסט" && GeminiWords.Clean("טקסט\n<FollowUp label=\"א").Text == "טקסט" && GeminiWords.Clean("a < b").Text == "a < b");
        Check("WORDS-BARE", GeminiWords.Bare("א\n\nב") == GeminiWords.Bare("א\r\nב "));

        // ---- an answer of Google
        var inner = "[[[[\"c_1a\",\"r_7\"],null,[[\"שאלה\",null,null,null,[[null,null,null,[[null,3,\"א.txt\",null,null,\"x\",null,[],1,null,null,\"text/plain\"]]]]]],[[[\"rc_1\",[\"תשובה\"]]],null,null,\"rc_1\",null,null,null,null,\"IL\",true,null,null,null,null,null,null,null,null,null,null,null,\"3 דגם\"],[1700000000,5]]],\"עוד\",[]]";
        var text = ")]}'\n\n99\n" + new JsonArray(new JsonArray("wrb.fr", "hNvQHb", inner, null, null, null, "generic")).ToJsonString() + "\n";
        var t1 = GeminiTurn.Of(GeminiAnswers.Of(text, "hNvQHb").At(0, 0));
        Check("TURN", t1 is { Chat: "c_1a", Id: "r_7", Question: "שאלה", Answer: "תשובה", Model: "3 דגם", Time: 1700000000000 } && t1.Files.Count == 1 && t1.Files[0] == ("א.txt", "text/plain"), t1?.ToString() ?? "none");
        Check("ANSWER-EMPTY", GeminiAnswers.Of("[[\"wrb.fr\",\"GzXR5e\",null,null,null,null,\"generic\"]]", "GzXR5e") is JsonArray { Count: 0 });
        Check("ANSWER-REFUSED", GeminiAnswers.Of("[[\"wrb.fr\",\"GzXR5e\",null,null,null,[3],\"generic\"]]", "GzXR5e") == null);
        Check("ANSWER-WHY", GeminiAnswers.Wrong("[[\"wrb.fr\",\"hNvQHb\",null,null,null,[5],\"generic\"]]", "hNvQHb") == 5 && GeminiAnswers.Wrong(text, "hNvQHb") == 0);

        // ---- the service
        // The service looks whether the browser has a window open: never at the user's own.
        BrowserHost.ProfileDir = Path.Combine(Log.Dir, "profile");
        GeminiService.Source = (_, _) => new FakeGemini();
        var bridge = new Bridge();
        bridge.Settings.AllowControl = true;
        bridge.Settings.DownloadDir = Path.Combine(Log.Dir, "inbox");
        var (pc, phone) = await AppsTests.Pair(bridge);
        var got = new List<JsonObject>();
        AppChannel? c = null;
        List<JsonObject> All(string t) { lock (got) return got.Where(m => m["t"].Str() == t).ToList(); }
        async Task<JsonObject> Reply(int id, double seconds = 20)
        {
            JsonObject? a = null;
            await Until(() => (a = All("answer").Find(m => m["id"].Long() == id)) != null, seconds);
            return a ?? new JsonObject { ["ok"] = false, ["err"] = "no answer" };
        }
        int Say(string t, JsonObject o) { o["t"] = t; o["id"] = ++next; c!.Send(o); return next; }
        Task<JsonObject> Ask(string t, JsonObject o) => Reply(Say(t, o));
        static bool Ok(JsonObject a) => a["ok"]?.GetValue<bool>() == true;
        JsonObject Question(string key, string q) => new() { ["key"] = key, ["c"] = "", ["q"] = q };
        try
        {
            string code = "";
            try { await AppsTests.OpenOn(phone, "gemini", got); } catch (RemoteException ex) { code = ex.Code; }
            Check("NOT-APPROVED", code == "denied", code);
            c = await AppsTests.OpenOn(phone, "gemini", got, "gemini.google.com");
            c.Send(new JsonObject { ["t"] = "sync" });
            if (!await Until(() => All("status").Any(Ok), 15))
            {
                Check("READY", false, All("status").LastOrDefault()?.ToJsonString() ?? "no status");
                return fails;
            }
            var list = await Ask("list", new JsonObject { ["n"] = 25 });
            Check("LIST", Ok(list) && list["items"].At(0)?["c"].Str() == "c_1a" && list["more"].Str() == "עוד", list.ToJsonString());

            var data = new byte[1000]; new Random(3).NextBytes(data);
            JsonObject Piece(int at, int n, bool end) => new() { ["key"] = "f1", ["name"] = "א.png", ["ty"] = "image/png", ["off"] = at, ["data"] = Convert.ToBase64String(data, at, n), ["end"] = end };
            Check("FILE", Ok(await Ask("up", Piece(0, 600, false))) && Ok(await Ask("up", Piece(600, 400, true))));
            Check("FILE-HAVE", (await Ask("up", Piece(0, 600, false)))["have"]?.GetValue<bool>() == true);

            var q1 = Question("k1", "שאלה 1"); q1["files"] = new JsonArray("f1");
            var a1 = await Ask("send", (JsonObject)q1.DeepClone());
            Check("SENT", Ok(a1) && a1["c"].Str() == "c_1a" && a1["turn"]?["a"].Str() == "שלום 😀 לכולם" && a1["turn"]?["f"].At(0, 0).Str() == "א.png", a1.ToJsonString());
            Check("NEXT", a1["turn"]?["next"].At(0, 1).Str() == "כן, עוד");
            var built = "";
            foreach (var m in All("say").Where(m => m["key"].Str() == "k1")) built = built[..(int)m["from"].Long()] + m["a"].Str();
            Check("SAID-IN-PARTS", All("say").Count >= 2 && built == "שלום 😀 לכולם", built);
            var again = await Ask("send", (JsonObject)q1.DeepClone());
            Check("ONCE", Ok(again) && again["turn"]?["id"].Str() == a1["turn"]?["id"].Str() && FakeGemini.Sends == 1);

            FakeGemini.Next = "lost";
            var lost = await Ask("send", Question("k2", "שאלה 2"));
            Check("LOST", !Ok(lost) && lost["code"].Str() == "slow" && FakeGemini.Sends == 2);
            FakeGemini.Next = "";
            var found = await Ask("send", Question("k2", "שאלה 2"));
            Check("LOST-WAS-THERE", Ok(found) && found["turn"]?["q"].Str() == "שאלה 2" && FakeGemini.Sends == 2, found.ToJsonString());

            FakeGemini.Next = "blocked";
            var no = await Ask("send", Question("k3", "שאלה 3"));
            Check("BLOCKED", !Ok(no) && no["code"].Str() == "blocked" && no["err"].Str() == "נחסם", no.ToJsonString());

            FakeGemini.Next = "hold";
            int held = Say("send", Question("k4", "שאלה 4")), waits = Say("send", Question("k5", "שאלה 5"));
            await Until(() => FakeGemini.Sends == 3, 5);
            Check("STOP-BEFORE", Ok(await Ask("stop", new JsonObject { ["key"] = "k5" })) && FakeGemini.Stops == 0);
            Check("LIST-MEANWHILE", Ok(await Ask("list", new JsonObject { ["n"] = 25 })));
            await Ask("stop", new JsonObject { ["key"] = "k4" });
            Check("STOP", FakeGemini.Stops == 1 && Ok(await Reply(held)));
            Check("STOPPED-NOT-SENT", (await Reply(waits))["code"].Str() == "stopped" && FakeGemini.Sends == 3);
            Check("NO-WORDS-IN-BOOK", !File.ReadAllText(Path.Combine(Log.Dir, "sent-gemini.txt")).Contains("שאלה"));
        }
        catch (Exception ex) { Check("NO-EXCEPTION", false, ex.ToString()); }
        finally
        {
            c?.Close();
            phone.Close();
            pc.Close();
            await Task.Delay(500);
            bridge.Web.Dispose();
        }
        Console.WriteLine(fails == 0 ? "GEMINI OK" : $"GEMINI FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
