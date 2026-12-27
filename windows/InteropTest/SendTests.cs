using System.Text.Json.Nodes;
using BtBridge.Core;
using BtBridge.Core.GoogleMail;

/// <summary>
/// "sendtest": a message that waited on the phone goes out once and only once, also after a break, after this program starts again
/// and after a time without internet. And a page that the phone left waits for it. No browser and no account: the mail comes from a
/// pretend source.
/// </summary>
static class SendTests
{
    private sealed class FakeMail(int index) : IMailSource
    {
        public static readonly List<OutMail> Sent = new();
        public static int Uploads;
        /// <summary>Of the first account, which is the one that works.</summary>
        public static int Made, Closed;
        public static bool Offline;

        public bool Alive => true;
        public Task<MailUser> OpenAsync(CancellationToken ct) => index == 0 ? Task.FromResult(new MailUser("a@example.com", "א")) : throw new RemoteException("io", "עוד לא");
        public Task<MailList> ListAsync(string query, int count, long before, CancellationToken ct) => Task.FromResult(new MailList(new(), new(), new()));
        public Task<List<string>> TabsAsync(CancellationToken ct) => Task.FromResult(new List<string>());
        public Task<JsonArray> ThreadAsync(string thread, IReadOnlyList<string> messages, CancellationToken ct) => Task.FromResult(new JsonArray());
        public Task ActAsync(string what, string label, IReadOnlyList<(string Thread, IReadOnlyList<string> Messages)> on, CancellationToken ct) => Task.CompletedTask;
        public Task<MailFile> UploadAsync(string name, string type, byte[] data, CancellationToken ct)
        {
            if (Offline) throw new RemoteException("offline", "אין אינטרנט");
            Uploads++;
            return Task.FromResult(new MailFile(name, type, data.Length, "token"));
        }
        public Task<(string Thread, string Id)> SendAsync(OutMail m, bool draft, CancellationToken ct)
        {
            if (Offline) throw new RemoteException("offline", "אין אינטרנט");
            Sent.Add(m);
            return Task.FromResult(("t" + m.Key, "m" + m.Key));
        }
        public void Dispose() { if (index == 0) Interlocked.Increment(ref Closed); }
    }

    public static async Task<int> Run()
    {
        int fails = 0, next = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static async Task<bool> Until(Func<bool> f, double seconds) { for (int i = 0; i < seconds * 10 && !f(); i++) await Task.Delay(100); return f(); }

        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-send-test-" + Environment.ProcessId);
        // The services look whether the browser has a window open: never at the user's own.
        BrowserHost.ProfileDir = Path.Combine(Log.Dir, "profile");
        Directory.CreateDirectory(Log.Dir);
        var file = Path.Combine(Log.Dir, "book.txt");
        SentBook Again() => new(file); // as after the program starts again

        // ---- the book
        int sends = 0, looks = 0;
        string Once(SentBook b, string key, string? there, Exception? fail = null) =>
            b.Once(key, _ => { looks++; return there; }, () => { sends++; return fail != null ? throw fail : "id-" + key; }, e => e is FormatException);
        string Fails(Action f) { try { f(); return ""; } catch (Exception ex) { return ex.GetType().Name; } }

        Check("BOOK-NEW", Again().Done("a") == null && Again().Tried("a") == 0);
        Check("BOOK-SENT", Once(Again(), "a", null) == "id-a" && Again().Done("a") == "id-a" && looks == 0);
        // The answer never came: afterwards it looks first, and what did get there isn't sent again.
        Check("BOOK-LOST", Fails(() => Once(Again(), "b", null, new TimeoutException())) == "TimeoutException" && Again().Done("b") == null && Again().Tried("b") > 0);
        sends = 0;
        Check("BOOK-WAS-THERE", Once(Again(), "b", "id-there") == "id-there" && sends == 0 && looks == 1 && Again().Done("b") == "id-there");
        Fails(() => Once(Again(), "c", null, new TimeoutException())); sends = 0;
        Check("BOOK-WAS-NOT-THERE", Once(Again(), "c", null) == "id-c" && sends == 1 && Again().Done("c") == "id-c");
        looks = 0;
        Fails(() => Once(Again(), "d", null, new FormatException()));
        Check("BOOK-REFUSED-NO-LOOK", Again().Tried("d") == 0 && Once(Again(), "d", null) == "id-d" && looks == 0);
        // Looking failed too (still no internet): nothing goes, and it is still not known.
        Fails(() => Once(Again(), "e", null, new TimeoutException())); sends = 0;
        Check("BOOK-CANT-LOOK", Fails(() => Again().Once("e", _ => throw new TimeoutException(), () => { sends++; return ""; }, _ => false)) == "TimeoutException" && sends == 0 && Again().Tried("e") > 0);
        File.AppendAllText(file, "cut|12");
        Check("BOOK-CUT-LINE", Again().Done("a") == "id-a");
        Check("BOOK-NO-WORDS", !File.ReadAllText(file).Split('\n').Any(l => l.StartsWith("a|") || l.StartsWith("b|")));
        for (int i = 0; i < 300; i++) Again().Begin("many" + i % 5);
        var one = Again();
        for (int i = 0; i < 400; i++) one.End("same", "v" + i);
        Check("BOOK-GETS-SHORT", Again().Done("same") == "v399" && File.ReadAllLines(file).Length < 60, File.ReadAllLines(file).Length.ToString());
        var first = await one.HoldAsync("x");
        var second = one.HoldAsync("x");
        await Task.Delay(100);
        bool waited = !second.IsCompleted;
        first.Dispose();
        Check("BOOK-ONE-AT-A-TIME", waited && await Task.WhenAny(second, Task.Delay(2000)) == second);

        // ---- pages that wait for the phone, by a clock of our own
        const int minute = 60_000;
        long clock = 0;
        bool here = true;
        var closed = new List<string>();
        var pages = new KeptPages<string>("test", p => p != "dead", closed.Add, () => clock);
        void After(int ms) { clock += ms; pages.Sweep(); }
        pages.Add("a", "p1", () => here);
        After(KeptPages<string>.HereMs - 1);
        Check("KEPT-WHILE-CONNECTED", closed.Count == 0 && pages.Take("b") == null && pages.Take("a") == "p1" && pages.Take("a") == null);
        pages.Add("a", "p1", () => here);
        After(KeptPages<string>.HereMs);
        Check("KEPT-NOT-FOR-EVER", string.Join(",", closed) == "p1" && pages.Take("a") == null);
        closed.Clear();
        pages.Add("a", "p2", () => here);
        here = false;
        After(minute); After(KeptPages<string>.AwayMs - 1);
        bool still = closed.Count == 0;
        // It came back, and the time without it is counted from the start.
        here = true; After(minute);
        here = false; After(minute); After(KeptPages<string>.AwayMs - 1);
        still &= closed.Count == 0;
        After(1);
        Check("KEPT-AWAY", still && string.Join(",", closed) == "p2", string.Join(",", closed));
        closed.Clear();
        pages.Add("a", "p3", null);
        After(KeptPages<string>.AwayMs - 1);
        still = closed.Count == 0;
        After(1);
        Check("KEPT-SHORT-WITHOUT-BACKGROUND", still && string.Join(",", closed) == "p3");
        closed.Clear();
        pages.Add("a", "p4", null); pages.Add("a", "p5", null); pages.Add("b", "dead", null);
        Check("KEPT-ONE-OF-A-NAME", string.Join(",", closed) == "p4,dead" && pages.Take("a") == "p5" && pages.Take("b") == null, string.Join(",", closed));

        // The browser's own tabs: no end while the phone is here, and another time after it.
        closed.Clear();
        here = true;
        var tabs = new KeptPages<string>("test", _ => true, closed.Add, () => clock, hereMs: long.MaxValue, awayMs: 15 * minute);
        tabs.Add("a", "t1", () => here); tabs.Add("b", "t2", () => here);
        clock += 48 * 60 * minute; tabs.Sweep();
        still = closed.Count == 0 && tabs.Find("a") == "t1" && tabs.Any;
        here = false; tabs.Sweep(); clock += 15 * minute - 1; tabs.Sweep();
        still &= closed.Count == 0;
        clock += 1; tabs.Sweep();
        Check("KEPT-TABS", still && closed.Count == 2 && !tabs.Any);
        tabs.Add("a", "t3", null); tabs.Add("b", "t4", null);
        tabs.Drop("a");
        still = string.Join(",", closed.Skip(2)) == "t3" && tabs.Find("b") == "t4";
        tabs.Drop();
        Check("KEPT-DROP", still && string.Join(",", closed.Skip(2)) == "t3,t4" && !tabs.Any);

        // ---- the mail, on a real channel
        MailService.Source = (_, _, i) => { if (i == 0) Interlocked.Increment(ref FakeMail.Made); return new FakeMail(i); };
        var bridge = new Bridge();
        bridge.Settings.AllowControl = true;
        bridge.Settings.MailAccounts = new() { 0, 1 };
        var (pc, phone) = await AppsTests.Pair(bridge);
        var got = new List<JsonObject>();
        AppChannel c = await AppsTests.OpenOn(phone, "gmail", got, "mail.google.com");
        async Task<JsonObject> Ask(string t, JsonObject o)
        {
            int id = ++next;
            o = (JsonObject)o.DeepClone(); o["t"] = t; o["id"] = id;
            c.Send(o);
            JsonObject? a = null;
            await Until(() => { lock (got) return (a = got.FirstOrDefault(m => m["t"].Str() == "answer" && m["id"].Long() == id)) != null; }, 10);
            return a ?? new JsonObject { ["ok"] = false, ["err"] = "no answer" };
        }
        static bool Ok(JsonObject a) => a["ok"]?.GetValue<bool>() == true;
        try
        {
            c.Send(new JsonObject { ["t"] = "sync" });
            JsonObject? Status() { lock (got) return got.LastOrDefault(m => m["t"].Str() == "status"); }
            bool ready = await Until(() => Status()?["ok"]?.GetValue<bool>() == true, 15);
            if (!ready && BrowserHost.FindBrowser(bridge.Settings.Browser) == null) { Console.WriteLine("SEND SKIPPED no browser on this computer"); return fails; }
            Check("MAIL-ONE-OF-TWO", ready && Status()!["pending"].All().Count() == 1, Status()?.ToJsonString() ?? "no status");
            var data = new byte[1000]; new Random(3).NextBytes(data);
            JsonObject Piece(int at, bool end) => new() { ["acc"] = "a@example.com", ["key"] = "f1", ["name"] = "a.bin", ["ty"] = "application/octet-stream", ["off"] = at, ["data"] = Convert.ToBase64String(data, at, 500), ["end"] = end };
            var mail = new JsonObject { ["acc"] = "a@example.com", ["key"] = "k1", ["to"] = new JsonArray(new JsonArray("b@example.com", "")), ["s"] = "ש", ["h"] = "ת", ["files"] = new JsonArray(new JsonObject { ["key"] = "f1" }) };

            FakeMail.Offline = true;
            await Ask("up", Piece(0, false));
            var up = await Ask("up", Piece(500, true));
            Check("MAIL-FILE-OFFLINE", !Ok(up) && up["code"].Str() == "offline", up.ToJsonString());
            var no = await Ask("up", Piece(0, false));
            Check("MAIL-FILE-STILL-OFFLINE", !Ok(no) && no["code"].Str() == "offline", no.ToJsonString());
            FakeMail.Offline = false;
            var have = await Ask("up", Piece(0, false));
            Check("MAIL-FILE-KEPT", Ok(have) && have["have"]?.GetValue<bool>() == true && FakeMail.Uploads == 1, have.ToJsonString());
            Check("MAIL-OLD-PHONE-GOES-ON", Ok(await Ask("up", Piece(500, true))));
            FakeMail.Offline = true;
            var off = await Ask("send", mail);
            Check("MAIL-OFFLINE", !Ok(off) && off["code"].Str() == "offline" && FakeMail.Sent.Count == 0, off.ToJsonString());
            FakeMail.Offline = false;
            var s1 = await Ask("send", mail);
            Check("MAIL-SENT", Ok(s1) && FakeMail.Sent.Count == 1 && FakeMail.Sent[0].Files.Count == 1, s1.ToJsonString());
            // The phone lost the answer, and asks again on a new channel.
            c.Close();
            c = await AppsTests.OpenOn(phone, "gmail", got, "mail.google.com");
            lock (got) got.Clear();
            await Until(() => Status()?["ok"]?.GetValue<bool>() == true, 15);
            var s2 = await Ask("send", mail);
            Check("MAIL-ONCE", Ok(s2) && s2["msg"].Str() == s1["msg"].Str() && FakeMail.Sent.Count == 1, s2.ToJsonString());
            // Without the background nothing stays. With it, the next channel gets the same page.
            async Task Reopen()
            {
                c.Close();
                await Task.Delay(500);
                lock (got) got.Clear();
                c = await AppsTests.OpenOn(phone, "gmail", got, true, "mail.google.com");
                c.Send(new JsonObject { ["t"] = "sync" });
                await Until(() => Status()?["ok"]?.GetValue<bool>() == true, 15);
            }
            await Reopen();
            Check("MAIL-PAGE-CLOSED", FakeMail.Made == 3 && FakeMail.Closed == 2, $"{FakeMail.Made} {FakeMail.Closed}");
            await Reopen();
            Check("MAIL-PAGE-KEPT", FakeMail.Made == 3 && FakeMail.Closed == 2, $"{FakeMail.Made} {FakeMail.Closed}");
            Check("MAIL-PAGE-WORKS", Ok(await Ask("list", new JsonObject { ["acc"] = "a@example.com", ["q"] = "@inbox", ["n"] = 25 })));
            var kept = new SentBook(Path.Combine(Log.Dir, "sent-mail.txt"));
            Check("MAIL-ONCE-AFTER-RESTART", kept.Done("a@example.com\nk1") == "tk1\nmk1");
            Check("MAIL-NO-ADDRESS-IN-BOOK", !File.ReadAllText(Path.Combine(Log.Dir, "sent-mail.txt")).Contains("example"));
        }
        catch (Exception ex) { Check("NO-EXCEPTION", false, ex.ToString()); }
        finally
        {
            c.Close();
            phone.Close();
            pc.Close();
            bridge.Web.Dispose();
            try { Directory.Delete(Log.Dir, true); } catch (IOException) { }
        }
        Console.WriteLine(fails == 0 ? "SEND OK" : $"SEND FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
