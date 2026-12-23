using System.Text.Json.Nodes;
using BtBridge.Core;
using BtBridge.Core.GoogleMail;

/// <summary>
/// "mailtest [folder]": the mail service, on a channel to a small phone. Without a folder: refused without approval, and asks for a
/// login on an empty profile. With one (a browser profile where someone is signed in to an account for tests; "… כרום" is added for
/// Chrome): reads, and changes and sends only mail whose subject begins with "ניסיון גשר", and only to the account itself. Prints
/// numbers only, never what is written in the mail.
/// </summary>
static class MailTests
{
    private const string Mark = "ניסיון גשר";

    public static async Task<int> Run(string profile)
    {
        int fails = 0, next = 0;
        void Check(string name, bool ok, string more = "") { Console.WriteLine($"{name} {(ok ? "ok" : "FAILED " + more)}"); if (!ok) fails++; }
        static async Task<bool> Until(Func<bool> f, double seconds) { for (int i = 0; i < seconds * 10 && !f(); i++) await Task.Delay(100); return f(); }

        Log.Dir = Path.Combine(Path.GetTempPath(), "btb-mail-test");
        Directory.CreateDirectory(Log.Dir);
        BrowserHost.ProfileDir = profile.Length > 0 ? profile : Path.Combine(Path.GetTempPath(), "btb-test-profile");
        var bridge = new Bridge();
        bridge.Settings.AllowControl = true;
        bridge.Settings.DownloadDir = Path.Combine(Log.Dir, "inbox");
        bridge.Settings.Browser = "chrome";
        bridge.Settings.MailAccounts = new() { 0 };
        var (pc, phone) = await AppsTests.Pair(bridge);
        AppChannel? c = null;
        var got = new List<JsonObject>();
        JsonObject? Last(string t) { lock (got) return got.LastOrDefault(m => m["t"].Str() == t); }
        async Task<JsonObject> Ask(string t, JsonObject o, int seconds = 60)
        {
            int id = ++next;
            o["t"] = t; o["id"] = id;
            c!.Send(o);
            JsonObject? a = null;
            await Until(() => { lock (got) return (a = got.FirstOrDefault(m => m["t"].Str() == "answer" && m["id"].Long() == id)) != null; }, seconds);
            return a ?? new JsonObject { ["ok"] = false, ["err"] = "no answer" };
        }
        static bool Ok(JsonObject a) => a["ok"]?.GetValue<bool>() == true;
        try
        {
            string code = "";
            try { await AppsTests.OpenOn(phone, "gmail", got); } catch (RemoteException ex) { code = ex.Code; }
            Check("NOT-APPROVED", code == "denied", code);
            var clock = System.Diagnostics.Stopwatch.StartNew();
            c = await AppsTests.OpenOn(phone, "gmail", got, "mail.google.com");
            c.Send(new JsonObject { ["t"] = "sync" });
            if (profile.Length == 0)
            {
                Check("ASKS-FOR-LOGIN", await Until(() => Last("status")?["login"].Str().StartsWith("https://mail.google.com/") == true, 60), Last("status")?.ToJsonString() ?? "no status");
                return fails;
            }
            Check("READY", await Until(() => Last("status")?["ok"]?.GetValue<bool>() == true, 60), Last("status")?["msg"].Str() ?? "no status");
            var me = Last("status")!["accounts"].At(0)!["k"].Str();
            Console.WriteLine($"INFO ready after {clock.ElapsedMilliseconds} ms, name known: {Last("status")!["accounts"].At(0)!["n"].Str().Length > 0}");
            Check("INBOX", await Until(() => Last("rows") != null, 20));
            Console.WriteLine($"INFO inbox rows {Last("rows")?["items"].All().Count()}, bytes {Last("rows")?.ToJsonString().Length}, labels {Last("labels")?["items"].All().Count()}");

            JsonObject L(string q, int n = 25) => new() { ["acc"] = me, ["q"] = q, ["n"] = n };
            foreach (var q in new[] { "@primary", "@promo", "@social", "@updates", "@forums", "@sent", "@drafts", "@starred", "@important", "@all", "@spam", "@trash", "has:attachment" })
            {
                var a = await Ask("list", L(q, 10));
                Console.WriteLine($"INFO {q}: {a["items"].All().Count()} more={a["more"]}");
                if (!Ok(a)) Check("LIST " + q, false, a["err"].Str());
            }
            await Until(() => Last("labels")?["tabs"] != null, 20);
            Console.WriteLine($"INFO tabs {Last("labels")?["tabs"]?.ToJsonString()} {string.Join(" ", Last("rows")!["items"].All().SelectMany(r => r!["m"].All()).SelectMany(m => m!["l"].All()).Select(l => l.Str()).Where(l => l.StartsWith("^sq_")).Distinct())}");
            var p1 = await Ask("list", L("@inbox", 10));
            var ids = p1["items"].All().Select(r => r!["th"].Str()).ToHashSet();
            var older = L("@inbox", 10); older["before"] = p1["items"].All().Min(r => r!["t"].Long());
            var p2 = await Ask("list", older);
            Check("NEXT-PAGE", p2["items"].All().Count(r => !ids.Contains(r!["th"].Str())) >= 8, p2["items"].All().Count().ToString());

            var S = $"{Mark} שירות {DateTime.Now:HHmmss}";
            async Task<JsonObject?> Find(string subject) => (await Ask("list", L($"in:anywhere subject:\"{Mark}\"", 30)))["items"].All().OfType<JsonObject>().FirstOrDefault(r => r["s"].Str() == subject);
            JsonObject On(JsonObject row, string what, string label = "")
            {
                if (!row["s"].Str().StartsWith(Mark)) throw new InvalidOperationException("not a test message");
                return new JsonObject { ["acc"] = me, ["what"] = what, ["label"] = label, ["on"] = new JsonArray(new JsonObject { ["th"] = row["th"].Str(), ["msgs"] = new JsonArray(row["m"].All().Select(m => (JsonNode?)m!["id"].Str()).ToArray()) }) };
            }
            static bool Has(JsonObject? row, string l) => row?["m"].All().Any(m => m!["l"].All().Any(x => x.Str() == l)) == true;

            // A file in two pieces, then a message with it.
            var data = new byte[300_000]; new Random(5).NextBytes(data);
            JsonObject Piece(int at, int n, bool end) => new() { ["acc"] = me, ["key"] = "f" + S, ["name"] = "קובץ ניסיון.bin", ["ty"] = "application/octet-stream", ["off"] = at, ["data"] = Convert.ToBase64String(data, at, n), ["end"] = end };
            Check("UPLOAD", Ok(await Ask("up", Piece(0, 200_000, false))) && Ok(await Ask("up", Piece(200_000, 100_000, true))));
            JsonObject Mail(string key) => new() { ["acc"] = me, ["key"] = key, ["to"] = new JsonArray(new JsonArray(me, "")), ["s"] = S, ["h"] = "<div dir=\"rtl\">שלום <b>לך</b></div>" };
            var m1 = Mail("1" + S); m1["files"] = new JsonArray(new JsonObject { ["key"] = "f" + S });
            var s1 = await Ask("send", m1);
            Check("SEND", Ok(s1), s1["err"].Str());
            var again = await Ask("send", (JsonObject)m1.DeepClone());
            Check("SEND-TWICE-IS-ONCE", again["msg"].Str() == s1["msg"].Str());
            JsonObject? row = null;
            for (int i = 0; i < 12 && !Has(row, "^i"); i++) { await Task.Delay(1500); row = await Find(S); }
            Check("ARRIVED", Has(row, "^i") && row!["m"].All().Count() == 1);
            if (row == null) return fails;
            Check("PUSHED", await Until(() => { lock (got) return got.Any(m => m["t"].Str() == "rows" && m["items"].All().Any(r => r!["s"].Str() == S)); }, 20));
            JsonObject T(JsonObject r) => new() { ["acc"] = me, ["th"] = r["th"].Str(), ["msgs"] = new JsonArray(r["m"].All().Select(m => (JsonNode?)m!["id"].Str()).ToArray()) };
            var t = await Ask("thread", T(row));
            var msg = t["items"].At(0) as JsonObject;
            Check("THREAD", msg != null && msg["h"].Str().Contains("<b>לך</b>") && msg["f"].Str() == me && msg["to"].At(0, 0).Str() == me, t["err"].Str());
            var file = msg?["at"].At(0);
            Check("FILE-LISTED", file?["n"].Str() == "קובץ ניסיון.bin" && file["sz"].Long() == data.Length, file?.ToJsonString().Length.ToString() ?? "none");
            // The way that the phone takes a file: from inside the site, from its light page.
            var ask = new WebAsk(new Uri(new Uri("https://mail.google.com/"), file!["u"].Str()), "GET", Array.Empty<KeyValuePair<string, string>>(), null, true, "https://mail.google.com/mail/u/0/feed/atom");
            using (var res = await bridge.Web.AskAsync(ask, CancellationToken.None)) Check("FILE-SAME", (await res.ReadAll(1_000_000, default)).AsSpan().SequenceEqual(data), res.Status.ToString());

            foreach (var (what, label, want) in new[] { ("read", "^u", false), ("unread", "^u", true), ("star", "^t", true), ("unstar", "^t", false), ("archive", "^i", false), ("inbox", "^i", true), ("spam", "^s", true), ("notspam", "^s", false), ("trash", "^k", true), ("inbox", "^k", false), ("read", "^u", false) })
            {
                var a = await Ask("act", On(row, what));
                bool well = false;
                for (int i = 0; i < 4 && !well; i++) { await Task.Delay(700); well = await Find(S) is { } r && Has(r, label) == want; }
                Check("ACT-" + what, Ok(a) && well, a["err"].Str());
            }
            if (Last("labels")?["items"].At(0, 0).Str() is { Length: > 0 } own)
            {
                await Ask("act", On(row, "label", own)); await Task.Delay(1200); bool on = Has(await Find(S), own);
                await Ask("act", On(row, "unlabel", own)); await Task.Delay(1200); Check("ACT-label", on && !Has(await Find(S), own));
            }

            var re = Mail("2" + S); re["s"] = "Re: " + S; re["kind"] = "reply"; re["th"] = row["th"].Str(); re["re"] = msg!["id"].Str(); re["smtp"] = msg["smtp"].Str(); re["q"] = "<br><div class=\"gmail_quote\"><blockquote class=\"gmail_quote\">שלום</blockquote></div>";
            var s2 = await Ask("send", re);
            for (int i = 0; i < 8 && row?["m"].All().Count() != 2; i++) { await Task.Delay(1500); row = await Find(S); }
            Check("REPLY-IN-THREAD", Ok(s2) && row?["m"].All().Count() == 2, s2["err"].Str());
            var full = await Ask("thread", T(row!));
            Check("REPLY-QUOTE", full["items"].At(1)?["q"].Str().Contains("blockquote") == true || full["items"].At(1)?["h"].Str().Contains("blockquote") == true);
            Check("QUOTE-APART", full["items"].At(1)?["q"].Str().Length > 0 && full["items"].At(1)?["h"].Str().Contains("<b>לך</b>") == true);

            var fw = Mail("3" + S); fw["s"] = "Fwd: " + S; fw["kind"] = "forward"; fw["th"] = row!["th"].Str(); fw["re"] = msg["id"].Str(); fw["smtp"] = msg["smtp"].Str(); fw["files"] = new JsonArray(new JsonObject { ["u"] = file["u"].Str(), ["n"] = file["n"].Str(), ["ty"] = file["ty"].Str() });
            var s3 = await Ask("send", fw);
            for (int i = 0; i < 8 && row?["m"].All().Count() != 3; i++) { await Task.Delay(1500); row = await Find(S); }
            var whole = await Ask("thread", T(row!));
            Check("FORWARD-WITH-FILE", Ok(s3) && row!["m"].All().Count() == 3 && whole["items"].At(2)?["at"].At(0)?["sz"].Long() == data.Length, s3["err"].Str());

            var S2 = S + " טיוטה";
            var d = Mail("4" + S); d["s"] = S2;
            var d1 = await Ask("draft", d);
            await Task.Delay(1500);
            Check("DRAFT", Ok(d1) && Has(await Find(S2), "^r"), d1["err"].Str());
            var d2 = Mail("5" + S); d2["s"] = S2; d2["dth"] = d1["th"].Str(); d2["did"] = d1["msg"].Str(); d2["h"] = "<div>אחרי שינוי</div>";
            Check("DRAFT-AGAIN", Ok(await Ask("draft", (JsonObject)d2.DeepClone())));
            var s4 = await Ask("send", (JsonObject)d2.DeepClone());
            JsonObject? sent = null;
            for (int i = 0; i < 8 && (sent == null || Has(sent, "^r")); i++) { await Task.Delay(1500); sent = await Find(S2); }
            Check("DRAFT-SENT", Ok(s4) && sent != null && !Has(sent, "^r") && Has(sent, "^f"), s4["err"].Str());
            var bad = Mail("6" + S); bad["to"] = new JsonArray(new JsonArray("לא כתובת", ""));
            Check("BAD-ADDRESS", !Ok(await Ask("send", bad)));
        }
        catch (Exception ex) { Check("NO-EXCEPTION", false, ex.ToString()); }
        finally
        {
            c?.Close();
            phone.Close();
            pc.Close();
            await Task.Delay(500);
            bridge.Web.Dispose();
            await Task.Delay(2500);
        }
        Console.WriteLine(fails == 0 ? "MAIL OK" : $"MAIL FAILED {fails}");
        return fails == 0 ? 0 : 1;
    }
}
