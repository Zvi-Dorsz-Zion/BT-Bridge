// הסנכרון עם הטלפון מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
#nullable disable
using System.Collections.Concurrent;
using System.Text;
using System.Text.Json.Nodes;

namespace BtBridge.Core.GoogleChat
{
    /// <summary>One Google account of the separate browser: u/0, u/1 and so on, each in a tab of its own.</summary>
    sealed class Account
    {
        public int Index;
        public ChatPage Page;
        public GChat Gc;
        public volatile bool Ok;
        /// <summary>Someone has to sign in, on the computer or from the phone.</summary>
        public bool NeedsLogin;
        public string Status = "מתחבר…";
        public string Key = "", Name = "", Email = "", Avatar = "";
        /// <summary>When the page last began to load, or was asked to go to the chat again.</summary>
        public DateTime Since = DateTime.MinValue;
        /// <summary>Not before this: opening it failed just now.</summary>
        public DateTime RetryAt = DateTime.MinValue;
        public DateTime LastFullWorld = DateTime.MinValue, LastBigPoll = DateTime.MinValue;
        public readonly Dictionary<string, long> SortSeen = new();
        public readonly Dictionary<string, string> RowSent = new();
        /// <summary>The last message seen in each chat (its id, and whether it was deleted), to notice deletions.</summary>
        public readonly Dictionary<string, string> SnipSeen = new();

        public static string SnipKey(ChatRow r) => r.Snippet == null ? "" : Json.Str(r.Snippet, "id") + (Json.Bool(r.Snippet, "del", false) ? "#del" : "");

        /// <param name="keep">The page is fine, and may be needed again soon.</param>
        /// <param name="here">Whether the phone is still connected (Apps.StillHere). Only a page that works stays for longer because of it.</param>
        public void Drop(bool keep = false, Func<bool> here = null)
        {
            if (!Ok) here = null;
            Ok = false;
            var p = Page;
            Page = null;
            if (p == null) return;
            if (keep) p.Leave(here); else p.Dispose();
        }
    }

    /// <summary>
    /// "גשר צ'אט": reads and writes Google Chat for the phone, from inside its page in the separate browser, with the account that is
    /// signed in there. Nothing of it is ever seen on the computer. One for each channel (Apps.cs). The messages both ways are
    /// those of BTChat, and are written in ChatService.Messages.cs.
    /// </summary>
    sealed partial class ChatService : IAppService
    {
        /// <summary>Work that is done one after the other. After the end more of it is quietly dropped.</summary>
        sealed class JobQueue
        {
            readonly BlockingCollection<Action> all = new();
            public void Add(Action a) { try { all.Add(a); } catch (InvalidOperationException) { } }
            public IEnumerable<Action> GetConsumingEnumerable() => all.GetConsumingEnumerable();
            public void Close() => all.CompleteAdding();
        }

        readonly AppChannel channel;
        readonly AppSettings settings;
        readonly Func<bool> here;
        volatile bool running = true;
        bool Open => running && channel.Open;

        volatile bool GOk;
        string GStatus = "מתחבר לגוגל צ'אט…";
        string lastSig = "";
        readonly List<Account> accounts = new();
        List<Account> Accounts { get { lock (accounts) return new List<Account>(accounts); } }
        readonly AutoResetEvent wake = new(false);

        /// <summary>What is asked of Google, in order. Films have a queue of their own, so a long download doesn't hold up messages.</summary>
        readonly JobQueue jobs = new(), videoQueue = new();
        volatile bool pollQueued;
        DateTime lastPoll = DateTime.MinValue, lastActivity = DateTime.UtcNow;
        readonly HashSet<string> usersSent = new();
        volatile bool syncPending, asked;
        readonly object stLock = new();
        /// <summary>The newest message the phone has in each chat.</summary>
        Dictionary<string, long> phoneKnown = new();

        /// <summary>
        /// What this side knows to do, told to the phone. 2: who has read, files, mentions, presence and status, hiding a chat, a new
        /// chat, members, marking as unread, and a long upload in parts. 3: the same message asked for again (the same "lid") isn't sent
        /// twice, and a failure that will pass is told apart ("wait").
        /// </summary>
        const int Version = 4;

        public ChatService(AppChannel channel, Bridge bridge)
        {
            if (!channel.Sites.Contains("chat.google.com")) throw new RemoteException("denied", "האפליקציה לא קיבלה אישור לצ'אט של גוגל");
            this.channel = channel;
            settings = bridge.Settings;
            here = Apps.StillHere(channel, bridge);
            Spawn(GoogleLoop, "chat-google");
            Spawn(WorkLoop, "chat-work");
            Spawn(VideoLoop, "chat-video");
        }

        static void Spawn(ThreadStart f, string name) => new Thread(f) { IsBackground = true, Name = name }.Start();

        public void Dispose()
        {
            running = false;
            jobs.Close();
            videoQueue.Close();
            wake.Set();
        }

        public void OnMessage(JsonObject m) => HandleLine(m.ToJsonString());

        void SendLine(string json) { if (Open) channel.SendText(Encoding.UTF8.GetBytes(json)); }

        /// <summary>Never what is written in a chat, nor whose account it is.</summary>
        static void Log(string s) => Core.Log.Write("chat: " + s);

        // ---------------- accounts

        void GoogleLoop()
        {
            while (running)
            {
                try { EnsureAccounts(); }
                catch (Exception e) { Log(e.ToString()); }
                // Every 4 seconds while something is going on (a new message, or the phone did something in the last two minutes), else every 8.
                double gap = (DateTime.UtcNow - lastActivity).TotalSeconds < 120 ? 4 : 8;
                if (GOk && asked && !pollQueued && (DateTime.UtcNow - lastPoll).TotalSeconds >= gap)
                {
                    pollQueued = true;
                    jobs.Add(() => { pollQueued = false; Poll(); });
                }
                wake.WaitOne(GOk ? 1000 : 2000);
            }
            // The phone left. The pages wait a little, in case it is back in a moment.
            foreach (var a in Accounts) a.Drop(keep: true, here);
        }

        void EnsureAccounts()
        {
            var idx = settings.ChatAccountList();
            lock (accounts)
            {
                foreach (var a in accounts.FindAll(x => !idx.Contains(x.Index))) a.Drop();
                accounts.RemoveAll(x => !idx.Contains(x.Index));
                foreach (int n in idx) if (!accounts.Exists(x => x.Index == n)) accounts.Add(new Account { Index = n });
                accounts.Sort((x, y) => x.Index.CompareTo(y.Index));
            }
            foreach (var a in Accounts)
            {
                try { EnsureAccount(a); }
                catch (Exception e)
                {
                    a.Drop();
                    a.RetryAt = DateTime.UtcNow.AddSeconds(5);
                    a.Status = Heb.Of(e);
                }
            }
            UpdateSummary();
        }

        void EnsureAccount(Account a)
        {
            // It ended with the browser (a window for signing in was opened on the computer), or another browser was chosen.
            if (a.Page != null && (!a.Page.Alive || a.Page.Browser != settings.Browser)) a.Drop();
            if (a.Page == null)
            {
                if (DateTime.UtcNow < a.RetryAt) return;
                var exe = BrowserHost.FindBrowser(settings.Browser);
                if (exe == null) { a.Status = "לא נמצא במחשב דפדפן כרום או אדג'"; return; }
                if (BrowserHost.IsWindowOpen(exe))
                {
                    a.NeedsLogin = false;
                    a.Status = "החלון להתחברות פתוח במחשב. אחרי ההתחברות סגור אותו שם";
                    return;
                }
                if (a.Status.Length == 0 || !a.NeedsLogin) a.Status = "פותח את גוגל צ'אט…";
                a.Page = ChatPage.Open(settings.Browser, settings.DownloadDir, a.Index);
                a.Gc = new GChat(a.Page, a.Index);
                a.Since = DateTime.UtcNow;
            }
            if (a.Ok) return;
            double waited = (DateTime.UtcNow - a.Since).TotalSeconds;
            switch (a.Gc.LoginState(out _))
            {
                case 0:
                    // While it only looks again whether someone has signed in meanwhile, what is told stays as it is.
                    if (a.NeedsLogin && waited < 15) return;
                    a.NeedsLogin = false;
                    a.Status = waited > 40 ? "גוגל צ'אט לא נטען. בדוק שיש אינטרנט במחשב" : "טוען את גוגל צ'אט…";
                    if (waited > 60) Again(a);
                    return;
                case 2:
                    a.NeedsLogin = true;
                    a.Status = a.Index == 0 ? "צריך להתחבר לחשבון גוגל" : "החשבון הנוסף עוד לא מחובר";
                    // Whoever signs in from the phone does it in another tab, so this one has to look again.
                    if (waited > 20) Again(a);
                    return;
                case 3:
                    // Google sent this number on to another account: there is no such one yet.
                    a.NeedsLogin = true;
                    a.Status = "החשבון הנוסף עוד לא מחובר";
                    if (waited > 20) Again(a);
                    return;
            }
            a.Gc.LoadSelf();
            foreach (var o in Accounts)
                if (o != a && o.Ok && o.Key == a.Gc.SelfId) { a.NeedsLogin = true; a.Status = "החשבון הזה כבר ברשימה"; if (waited > 20) Again(a); return; }
            a.Key = a.Gc.SelfId;
            try
            {
                a.Gc.ResolveUsers(new[] { a.Key });
                lock (a.Gc.Users)
                    if (a.Gc.Users.TryGetValue(a.Key, out var me)) { a.Name = me.Name ?? ""; a.Email = me.Email ?? ""; a.Avatar = me.Avatar ?? ""; }
            }
            catch (GChatException) { } // only the name is missing
            lock (a.SortSeen) a.SortSeen.Clear();
            a.LastFullWorld = DateTime.MinValue;
            a.NeedsLogin = false;
            a.Ok = true;
            a.Status = "מחובר";
            Log("account " + a.Index + " is ready");
            if (asked) QueueSync();
        }

        static void Again(Account a)
        {
            a.Since = DateTime.UtcNow;
            a.Page.Navigate(ChatPage.Url(a.Index));
        }

        /// <summary>Something that was asked of Google failed. A page that is gone, or a login that ended, is looked at again.</summary>
        void GoogleFailed(Account a, Exception e)
        {
            if (!running) return;
            if (e is ChatPageException)
            {
                Log(e.Message);
                if (a != null) a.Drop();
            }
            else if (a != null && e is GChatException { Status: 401 or 403, Filtered: false })
            {
                a.Ok = false;
                a.Status = "מרענן את גוגל צ'אט…";
                if (a.Page != null) Again(a);
            }
            else
            {
                Log(e is GChatException ? e.Message : e.ToString());
                return;
            }
            UpdateSummary();
            wake.Set();
        }

        void UpdateSummary()
        {
            var list = Accounts;
            bool ok = list.Exists(a => a.Ok);
            // One account that works is enough. What is wrong with another one is told next to it, in the settings.
            string status = ok ? "מחובר לגוגל צ'אט" : list.Count == 0 ? "אין חשבונות" : list[0].Status;
            var sig = new StringBuilder();
            foreach (var a in list) sig.Append(a.Index).Append(':').Append(a.Ok).Append(':').Append(a.Key).Append(':').Append(a.Name).Append(':').Append(a.Status).Append(';');
            bool changed = ok != GOk || status != GStatus || sig.ToString() != lastSig;
            if (status != GStatus) Log(status);
            GOk = ok;
            GStatus = status;
            lastSig = sig.ToString();
            if (changed) SendStatus();
        }

        void SendStatus()
        {
            var accs = new List<object>();
            var pending = new List<object>();
            string self = "";
            foreach (var a in Accounts)
            {
                if (!a.Ok) pending.Add(Json.New("i", a.Index, "st", a.Status, "login", a.NeedsLogin));
                if (a.Key.Length == 0) continue;
                if (self.Length == 0 && a.Ok) self = a.Key;
                accs.Add(Json.New("k", a.Key, "i", a.Index, "n", a.Name, "e", a.Email, "av", a.Avatar, "ok", a.Ok));
            }
            var first = Accounts.FirstOrDefault();
            SendLine(Json.Ser(Json.New("t", "status", "v", Version, "ok", GOk, "msg", GStatus, "self", self, "accounts", accs, "pending", pending,
                "login", !GOk && first is { NeedsLogin: true } ? ChatPage.Url(first.Index) : "")));
        }

        /// <summary>Adding and removing accounts, which in BTChat was done in its window on the computer.</summary>
        bool OnAccountMessage(string t, Dictionary<string, object> d)
        {
            switch (t)
            {
                case "sync":
                    asked = true; // from now on the phone knows what it has, and news may go to it
                    return false;
                case "acc-add":
                {
                    int n = settings.AddChatAccount();
                    SendLine(Json.Ser(Json.New("t", "login", "url", "https://accounts.google.com/AddSession?continue=" + Uri.EscapeDataString(ChatPage.Url(n)))));
                    wake.Set();
                    return true;
                }
                case "acc-del":
                    // Only from the list here. The browser stays signed in to it.
                    settings.RemoveChatAccount((int)Json.Long(d, "i"));
                    wake.Set();
                    return true;
                default:
                    return false;
            }
        }
    }
}
