#nullable disable
using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace BtBridge.Core.GoogleChat
{
    /// <summary>The page itself is gone, or doesn't answer: it has to be opened again. Anything that the site answered is a <see cref="GChatException"/>.</summary>
    sealed class ChatPageException : Exception { public ChatPageException(string m) : base(m) { } }

    /// <summary>
    /// JSON as plain objects: Dictionary, object[], string, long, double, bool and null. Google's answers are arrays inside arrays
    /// without any names, and the code that reads them (from BTChat) works on these.
    /// </summary>
    static class Json
    {
        static readonly JsonSerializerOptions Plain = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping, MaxDepth = 256 };
        static readonly JsonDocumentOptions Deep = new() { MaxDepth = 256 };

        public static string Ser(object o) => JsonSerializer.Serialize(o, Plain);

        public static object Parse(string s)
        {
            using var d = JsonDocument.Parse(s, Deep);
            return Of(d.RootElement);
        }

        static object Of(JsonElement e)
        {
            switch (e.ValueKind)
            {
                case JsonValueKind.Object:
                    var o = new Dictionary<string, object>();
                    foreach (var p in e.EnumerateObject()) o[p.Name] = Of(p.Value);
                    return o;
                case JsonValueKind.Array:
                    var a = new object[e.GetArrayLength()];
                    int i = 0;
                    foreach (var x in e.EnumerateArray()) a[i++] = Of(x);
                    return a;
                case JsonValueKind.String: return e.GetString();
                case JsonValueKind.Number: return e.TryGetInt64(out var n) ? n : e.GetDouble();
                case JsonValueKind.True: return true;
                case JsonValueKind.False: return false;
                default: return null;
            }
        }

        public static Dictionary<string, object> Obj(object o) => o as Dictionary<string, object>;

        public static Dictionary<string, object> New(params object[] kv)
        {
            var d = new Dictionary<string, object>();
            for (int i = 0; i + 1 < kv.Length; i += 2) d[(string)kv[i]] = kv[i + 1];
            return d;
        }

        public static string Str(Dictionary<string, object> d, string k) =>
            d == null || !d.TryGetValue(k, out var v) || v == null ? "" : Convert.ToString(v, CultureInfo.InvariantCulture);

        public static long Long(Dictionary<string, object> d, string k)
        {
            if (d == null || !d.TryGetValue(k, out var v) || v == null) return 0;
            try { return Convert.ToInt64(v, CultureInfo.InvariantCulture); } catch { return 0; }
        }

        public static bool Bool(Dictionary<string, object> d, string k, bool def)
        {
            if (d == null || !d.TryGetValue(k, out var v) || v == null) return def;
            if (v is bool b) return b;
            try { return Convert.ToInt64(v, CultureInfo.InvariantCulture) != 0; } catch { return def; }
        }
    }

    /// <summary>
    /// Google Chat's page of one account, in a background tab of the separate browser. Used from the service's own threads, so
    /// everything here waits for its answer.
    /// </summary>
    sealed class ChatPage : IDisposable
    {
        // Parts of the page that nobody sees here: video calls, contact cards, the accounts bar, feedback and statistics. Without them
        // the page takes much less memory and internet. The list is BTChat's.
        static readonly string[] Blocked =
        {
            "*://meet.google.com/*", "*://contacts.google.com/*", "*://ogs.google.com/*", "*://play.google.com/log*",
            "*://feedback-pa.clients6.google.com/*",
        };

        readonly BackgroundTab tab;
        /// <summary>"edge" or "chrome", as it was chosen when this opened.</summary>
        public readonly string Browser;
        public readonly int Index;

        ChatPage(BackgroundTab tab, string browser, int index)
        {
            this.tab = tab;
            Browser = browser;
            Index = index;
        }

        public bool Alive => tab.Alive;

        public static string Url(int index) => index > 0 ? "https://chat.google.com/u/" + index + "/" : "https://chat.google.com/";

        public static ChatPage Open(string browser, string downloadDir, int index)
        {
            if (Take(browser, index) is { } kept) return kept;
            var t = Wait(BackgroundTab.OpenAsync(browser, downloadDir, "about:blank"));
            var p = new ChatPage(t, browser, index);
            try
            {
                t.OnEvent = (method, args) =>
                {
                    if (method == "Fetch.requestPaused" && args["requestId"]?.GetValue<string>() is { } id)
                        t.Fire("Fetch.failRequest", new JsonObject { ["requestId"] = id, ["errorReason"] = "BlockedByClient" });
                };
                var patterns = new JsonArray();
                foreach (var u in Blocked) patterns.Add(new JsonObject { ["urlPattern"] = u, ["requestStage"] = "Request" });
                Wait(t.Call("Fetch.enable", new JsonObject { ["patterns"] = patterns }));
                p.Navigate(Url(index));
                return p;
            }
            catch { p.Dispose(); throw; }
        }

        public void Navigate(string url) => tab.Navigate(url);

        /// <summary>Runs a script in the page's own world (it needs a variable of the site), and returns what it gave.</summary>
        public object Eval(string js, int ms)
        {
            var text = Wait(tab.RunAsync(js, Math.Max(1, ms / 1000), apart: false));
            return text.Length == 0 ? null : Json.Parse(text);
        }

        /// <summary>A command of the browser's control interface.</summary>
        public Dictionary<string, object> Send(string method, Dictionary<string, object> args, int ms)
        {
            var o = args == null ? null : JsonNode.Parse(Json.Ser(args)) as JsonObject;
            return Json.Obj(Json.Parse(Wait(tab.Call(method, o, Math.Max(1, ms / 1000))).ToJsonString())) ?? new Dictionary<string, object>();
        }

        static T Wait<T>(Task<T> t)
        {
            try { return t.GetAwaiter().GetResult(); }
            catch (RemoteException) { throw; } // already in words for the user
            catch (TimeoutException) { throw new ChatPageException("הדפדפן שבמחשב לא ענה בזמן"); }
            catch (IOException ex) when (ex.Message.StartsWith("page script:"))
            {
                // The page is fine, and what it was asked to do failed. Mostly there is no internet for a moment.
                Log.Write("chat " + ex.Message);
                throw new GChatException(0, "גוגל צ'אט לא ענה. בדוק שיש אינטרנט במחשב") { Offline = true };
            }
            catch (Exception ex) when (ex is IOException or InvalidOperationException or OperationCanceledException)
            {
                Log.Write("chat page: " + ex.Message);
                throw new ChatPageException("הדפדפן שבמחשב הפסיק לענות. מנסה שוב");
            }
        }

        public void Dispose() => tab.Dispose();

        // ---------------- kept for a moment

        // Bluetooth drops and comes back. The page stays open for a while after the phone left, so it doesn't load again each time.
        const int KeepMs = 2 * 60_000;
        static readonly List<(ChatPage Page, long Until)> Kept = new();
        static readonly Timer Sweep = new(_ => CloseOld(), null, 30_000, 30_000);

        /// <summary>Nobody needs it now, but somebody may soon.</summary>
        public void Leave()
        {
            if (!Alive) { Dispose(); return; }
            lock (Kept) Kept.Add((this, Environment.TickCount64 + KeepMs));
            GC.KeepAlive(Sweep);
        }

        static ChatPage Take(string browser, int index)
        {
            lock (Kept)
            {
                int i = Kept.FindIndex(k => k.Page.Alive && k.Page.Index == index && k.Page.Browser == browser);
                if (i < 0) return null;
                var p = Kept[i].Page;
                Kept.RemoveAt(i);
                return p;
            }
        }

        static void CloseOld()
        {
            List<ChatPage> old;
            lock (Kept)
            {
                old = Kept.Where(k => !k.Page.Alive || Environment.TickCount64 > k.Until).Select(k => k.Page).ToList();
                Kept.RemoveAll(k => old.Contains(k.Page));
            }
            foreach (var p in old)
                try { p.Dispose(); } catch (Exception ex) { Log.Write("chat page: " + ex.Message); }
        }
    }
}
