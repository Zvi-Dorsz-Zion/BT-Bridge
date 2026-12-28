// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
#nullable disable
using System.Diagnostics;
using System.Globalization;
using System.Text;

namespace BtBridge.Core.GoogleChat
{
    sealed partial class ChatService
    {
        void Job(Account a, Action f)
        {
            jobs.Add(() =>
            {
                try { f(); }
                catch (Exception e) { GoogleFailed(a, e); }
            });
        }

        void WorkLoop()
        {
            foreach (var job in jobs.GetConsumingEnumerable())
            {
                if (!running) return;
                try { job(); }
                catch (Exception e) { GoogleFailed(null, e); }
            }
        }

        void VideoLoop()
        {
            try
            {
                foreach (var job in videoQueue.GetConsumingEnumerable())
                {
                    if (!running) return;
                    try { job(); }
                    catch (Exception e) { try { Log("סרטון: " + e.Message); } catch { } }
                }
            }
            catch { }
        }

        // ---------------- סרטונים: המחשב מוריד את הקובץ מגוגל (מהר), והטלפון מבקש ממנו חלקים בבלוטות' לפי הצורך

        const int VideoChunk = 64 * 1024;
        const long VideoMax = 500L * 1024 * 1024;

        static string VideoDir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BtBridge", "צ'אט - סרטונים"); }
        }

        static string VideoPath(string token)
        {
            using (var sha = System.Security.Cryptography.SHA1.Create())
            {
                var h = sha.ComputeHash(Encoding.UTF8.GetBytes(token));
                return Path.Combine(VideoDir, BitConverter.ToString(h).Replace("-", "").ToLowerInvariant() + ".mp4");
            }
        }

        /// <summary>הקובץ של הסרטון במחשב: מוריד אם עוד לא ירד (ושומר רק את האחרונים).</summary>
        string EnsureVideo(Account a, string token, string ct)
        {
            string path = VideoPath(token);
            if (File.Exists(path)) { try { File.SetLastWriteTimeUtc(path, DateTime.UtcNow); } catch { } return path; }
            Directory.CreateDirectory(VideoDir);
            string tmp = path + ".part";
            var sw = Stopwatch.StartNew();
            try
            {
                using (var f = new FileStream(tmp, FileMode.Create, FileAccess.Write)) a.Gc.DownloadTo(token, ct.Length > 0 ? ct : "video/mp4", f, VideoMax);
                File.Move(tmp, path);
            }
            catch { try { File.Delete(tmp); } catch { } throw; }
            Log("סרטון ירד במחשב (" + (new FileInfo(path).Length / 1024) + "KB, " + sw.ElapsedMilliseconds / 1000.0 + " שניות)");
            TrimVideos(path);
            return path;
        }

        /// <summary>במחשב נשמרים עד 15 סרטונים ועד 1.5GB — הישנים נמחקים.</summary>
        static void TrimVideos(string keep)
        {
            try
            {
                var files = new List<FileInfo>(new DirectoryInfo(VideoDir).GetFiles("*.mp4"));
                files.Sort((x, y) => y.LastWriteTimeUtc.CompareTo(x.LastWriteTimeUtc));
                long total = 0;
                for (int i = 0; i < files.Count; i++)
                {
                    total += files[i].Length;
                    if ((i >= 15 || total > 1536L * 1024 * 1024) && !string.Equals(files[i].FullName, keep, StringComparison.OrdinalIgnoreCase))
                        try { files[i].Delete(); } catch { }
                }
            }
            catch { }
        }

        static byte[] ReadAt(string path, long off, int n)
        {
            using (var f = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
            {
                if (off < 0 || off >= f.Length) return new byte[0];
                f.Position = off;
                var b = new byte[(int)Math.Min(n, f.Length - off)];
                int got = 0;
                while (got < b.Length) { int r = f.Read(b, got, b.Length - got); if (r <= 0) break; got += r; }
                if (got < b.Length) Array.Resize(ref b, got);
                return b;
            }
        }

        // ---------------- סנכרון עם הטלפון

        void QueueSync()
        {
            if (syncPending) return;
            syncPending = true;
            jobs.Add(() => { syncPending = false; Sync(); });
        }

        static string Comp(Account a, string gid) { return a.Key + "|" + gid; }

        Dictionary<string, object> RowJson(Account a, ChatRow r)
        {
            var d = r.ToJson();
            d["g"] = Comp(a, r.Gid);
            if (r.Snippet != null)
            {
                var sn = new Dictionary<string, object>(r.Snippet);
                sn["g"] = d["g"];
                d["sn"] = sn;
            }
            return d;
        }

        /// <summary>אחרי חיבור: כל רשימת הצ'אטים (מכל החשבונות), וההודעות שהטלפון פספס.</summary>
        void Sync()
        {
            if (!Open) return;
            var list = new List<object>();
            var all = new List<KeyValuePair<Account, List<ChatRow>>>();
            foreach (var a in Accounts)
            {
                if (!a.Ok) continue;
                try
                {
                    var rows = a.Gc.World(80);
                    a.Gc.ResolveUsers(AllUsers(a, rows));
                    lock (a.RowSent) a.RowSent.Clear();
                    SendUsers(a, rows, null);
                    foreach (var r in rows)
                    {
                        FillName(a, r);
                        var j = RowJson(a, r);
                        list.Add(j);
                        lock (a.RowSent) a.RowSent[r.Gid] = Json.Ser(j);
                    }
                    all.Add(new KeyValuePair<Account, List<ChatRow>>(a, rows));
                }
                catch (Exception e) { GoogleFailed(a, e); }
            }
            SendLine(Json.Ser(Json.New("t", "chats", "full", true, "items", list)));
            Dictionary<string, long> known;
            lock (stLock) known = phoneKnown;
            foreach (var kv in all)
            {
                var a = kv.Key;
                foreach (var r in kv.Value)
                {
                    long k;
                    bool has = known.TryGetValue(Comp(a, r.Gid), out k);
                    bool missed = has ? r.Sort > k : r.Unread > 0;
                    if (missed && Open) try { SendRecent(a, r.Gid, 12, true); } catch (Exception e) { GoogleFailed(a, e); }
                }
                lock (a.SortSeen) { a.SortSeen.Clear(); foreach (var r in kv.Value) a.SortSeen[r.Gid] = r.Sort; }
                lock (a.SnipSeen) { a.SnipSeen.Clear(); foreach (var r in kv.Value) a.SnipSeen[r.Gid] = Account.SnipKey(r); }
                a.LastFullWorld = a.LastBigPoll = DateTime.UtcNow;
            }
            lastPoll = DateTime.UtcNow;
        }

        /// <summary>בדיקה תקופתית: מה השתנה ברשימת הצ'אטים, ולהביא הודעות חדשות (בכל החשבונות).</summary>
        void Poll()
        {
            lastPoll = DateTime.UtcNow;
            if (!Open || syncPending) return;
            foreach (var a in Accounts)
            {
                if (!a.Ok) continue;
                try { PollAccount(a); }
                catch (Exception e) { GoogleFailed(a, e); }
            }
        }

        void PollAccount(Account a)
        {
            // הודעה חדשה תמיד מקפיצה את הצ'אט שלה לראש הרשימה, אז בבדיקה הרגילה מספיקים 10 הראשונים.
            // פעם בשתי דקות רשימה ארוכה, כדי לתפוס שינויים בצ'אטים שלמטה (למשל סימון כנקרא ממכשיר אחר).
            bool big = (DateTime.UtcNow - a.LastBigPoll).TotalSeconds >= 120;
            var rows = a.Gc.World(big ? 40 : 10);
            if (big) a.LastBigPoll = DateTime.UtcNow;
            var changed = new List<ChatRow>();
            var recheck = new List<ChatRow>();
            var upd = new List<object>();
            a.Gc.ResolveUsers(AllUsers(a, rows));
            SendUsers(a, rows, null);
            foreach (var r in rows)
            {
                FillName(a, r);
                var j = RowJson(a, r);
                string js = Json.Ser(j);
                string prev;
                lock (a.RowSent) { a.RowSent.TryGetValue(r.Gid, out prev); a.RowSent[r.Gid] = js; }
                if (prev != js) upd.Add(j);
                long seen;
                bool has;
                lock (a.SortSeen) { has = a.SortSeen.TryGetValue(r.Gid, out seen); a.SortSeen[r.Gid] = r.Sort; }
                string snip = Account.SnipKey(r), prevSnip;
                bool hadSnip;
                lock (a.SnipSeen) { hadSnip = a.SnipSeen.TryGetValue(r.Gid, out prevSnip); a.SnipSeen[r.Gid] = snip; }
                if (has ? r.Sort > seen : (DateTime.UtcNow - a.LastFullWorld).TotalSeconds > 10) changed.Add(r);
                // ההודעה האחרונה התחלפה או סומנה כמחוקה, בלי הודעה חדשה: מישהו מחק הודעה — הטלפון צריך לעדכן
                else if (hadSnip && prevSnip.Length > 0 && prevSnip != snip) recheck.Add(r);
            }
            if (changed.Count > 0) lastActivity = DateTime.UtcNow;
            if (upd.Count > 0) SendLine(Json.Ser(Json.New("t", "chats", "items", upd)));
            foreach (var r in changed) TryRecent(a, r.Gid, true);
            foreach (var r in recheck) TryRecent(a, r.Gid, false);
        }

        /// <summary>צ'אט אחד שלא נפתח (למשל חסום בסינון) לא עוצר את ההודעות של האחרים. רק כשהדף עצמו נפל אין טעם להמשיך.</summary>
        void TryRecent(Account a, string gid, bool live)
        {
            if (!Open) return;
            try { SendRecent(a, gid, 6, live); }
            catch (GChatException e) when (e.Filtered || e.Status is not (401 or 403))
            {
                Log(e.Message);
                // תקלה רגעית: הבדיקה הבאה תנסה שוב, אחרת ההודעה החדשה לא תגיע לטלפון. צ'אט שלא נפתח שוב ושוב: רק כשיהיה בו חדש
                int n;
                lock (refused) refused.TryGetValue(Comp(a, gid), out n);
                if (!e.Filtered && n < 2) lock (a.SortSeen) a.SortSeen[gid] = 0;
            }
        }

        // ---------------- צ'אט שלא נפתח

        /// <summary>כמה פעמים ברצף הצ'אט הזה לא נטען.</summary>
        readonly Dictionary<string, int> refused = new();

        /// <summary>
        /// טוען הודעות. צ'אט שגוגל או הסינון לא נותנים לפתוח מופיע ברשימה בכל זאת, ולכן הטלפון מקבל על זה הודעה (blocked) ולא
        /// סופר אותו כ"לא נקרא". כשהוא נטען שוב, הטלפון מבין לבד לפי ההודעות שהגיעו.
        /// </summary>
        List<Dictionary<string, object>> Load(Account a, string gid, int topics, long before, out bool more, out List<object> readers)
        {
            string comp = Comp(a, gid);
            try
            {
                var m = a.Gc.Messages(gid, topics, before, out more, out readers);
                lock (refused) refused.Remove(comp);
                return m;
            }
            catch (GChatException e) when (e.Filtered || e.Status is 400 or 404 or >= 500)
            {
                int n;
                lock (refused) { refused.TryGetValue(comp, out n); refused[comp] = ++n; }
                // שגיאה אחת יכולה להיות תקלה רגעית
                if (e.Filtered || n >= 2) SendLine(Json.Ser(Json.New("t", "blocked", "g", comp, "f", e.Filtered)));
                throw;
            }
        }

        /// <summary>בקשה של הטלפון להודעות ("open" או "older"). הוא מקבל תשובה גם כשזה נכשל, אחרת הוא נשאר על "טוען".</summary>
        void LoadJob(Account a, string gid, string kind, int topics, long before)
        {
            jobs.Add(() =>
            {
                try
                {
                    var m = Load(a, gid, topics, before, out bool more, out var readers);
                    var x = Json.New(kind, true, "more", more);
                    if (readers != null) x["rr"] = readers;
                    SendMsgs(a, gid, m, x);
                }
                catch (Exception e)
                {
                    SendLine(Json.Ser(Json.New("t", "msgs", "g", Comp(a, gid), "items", new object[0], kind, true, "more", true, "err", Heb.Of(e))));
                    GoogleFailed(a, e);
                }
            });
        }

        // ---------------- מי קרא

        /// <summary>מה הטלפון כבר יודע על מי שקרא, בכל צ'אט, כדי לא לשלוח אותו דבר שוב.</summary>
        readonly Dictionary<string, string> readersSent = new();

        void SendReaders(Account a, string gid)
        {
            Load(a, gid, 1, 0, out _, out var readers);
            if (readers == null) return;
            string comp = Comp(a, gid), js = Json.Ser(readers);
            lock (readersSent)
            {
                if (readersSent.TryGetValue(comp, out var before) && before == js) return;
                readersSent[comp] = js;
            }
            var ids = ReaderIds(readers);
            a.Gc.ResolveUsers(ids);
            SendUsers(a, null, null, ids);
            SendLine(Json.Ser(Json.New("t", "rr", "g", comp, "rr", readers)));
        }

        static List<string> ReaderIds(object readers)
        {
            var ids = new List<string>();
            foreach (var r in readers as List<object> ?? new List<object>()) ids.Add((string)((object[])r)[0]);
            return ids;
        }

        // ---------------- הודעות מתוזמנות

        void SendScheduled(Account a, string gid)
        {
            var r = Json.New("t", "scheds", "g", Comp(a, gid));
            try { r["items"] = a.Gc.Scheduled(gid); }
            catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
            SendLine(Json.Ser(r));
        }

        // ---------------- קובץ שמגיע מהטלפון בחלקים

        const long UploadMax = 30L * 1024 * 1024;
        readonly Dictionary<string, MemoryStream> uploads = new();
        /// <summary>קבצים שהגיעו שלמים מהטלפון, ועוד לא נשלחו כי אין אינטרנט: בניסיון הבא הם לא עוברים שוב.</summary>
        readonly Dictionary<string, byte[]> kept = new();
        static SentBook Sent => SentBook.Of("chat");

        /// <summary>
        /// כישלון שיעבור לבד: 1 = אין אינטרנט במחשב, 2 = הדפדפן או ההתחברות באמצע התאוששות (הטלפון מנסה כמה פעמים). 0 = לא.
        /// </summary>
        static int WillPass(Exception e) => e switch
        {
            GChatException { Offline: true } => 1,
            ChatPageException or GChatException { Filtered: false, Status: 401 or 502 or 503 or 504 } => 2,
            _ => 0,
        };

        /// <summary>חלק של קובץ. הטלפון שולח את הבא רק אחרי התשובה, ולכן הודעות ממשיכות לעבור באמצע.</summary>
        void OnPart(Dictionary<string, object> d)
        {
            string lid = Json.Str(d, "lid");
            long off = Json.Long(d, "off");
            string g = Json.Str(d, "g");
            if (off == 0 && g.Length > 0 && Sent.Done(lid) is { } was)
            {
                // נשלח כבר, ורק התשובה הלכה לאיבוד: אין צורך בקובץ
                SendLine(Json.Ser(Json.New("t", "sent", "lid", lid, "g", g, "ok", true, "id", was)));
                return;
            }
            var data = B64(Json.Str(d, "data"));
            string err = null;
            long got = 0;
            lock (uploads)
            {
                if (off == 0) uploads[lid] = new MemoryStream();
                if (off == 0 && kept.Remove(lid, out var whole)) { uploads[lid].Write(whole, 0, whole.Length); got = whole.Length; }
                else if (data == null || !uploads.TryGetValue(lid, out var all) || all.Length != off) err = "הקובץ לא הגיע שלם מהטלפון";
                else if (off + data.Length > UploadMax) err = "הקובץ גדול מדי";
                else { all.Write(data, 0, data.Length); got = all.Length; }
                if (err != null) uploads.Remove(lid);
            }
            var r = Json.New("t", "part", "lid", lid, "got", got);
            if (err != null) r["err"] = err;
            SendLine(Json.Ser(r));
        }

        byte[] TakeUpload(string lid)
        {
            lock (uploads) return uploads.Remove(lid, out var all) ? all.ToArray() : null;
        }

        IEnumerable<string> AllUsers(Account a, List<ChatRow> rows)
        {
            var ids = new List<string>();
            if (a.Gc != null && a.Gc.SelfId.Length > 0) ids.Add(a.Gc.SelfId);   // התמונה שלך, לפינה של מסך הבית
            foreach (var r in rows)
            {
                ids.AddRange(r.Users);
                if (r.Snippet != null) ids.Add(Json.Str(r.Snippet, "s"));
            }
            return ids;
        }

        void FillName(Account a, ChatRow r)
        {
            if (r.Name.Length > 0 || r.Users.Count == 0) return;
            var names = new List<string>();
            lock (a.Gc.Users)
                foreach (var id in r.Users)
                {
                    Member m;
                    if (a.Gc.Users.TryGetValue(id, out m) && !string.IsNullOrEmpty(m.Name)) names.Add(r.Users.Count > 1 ? m.Name.Split(' ')[0] : m.Name);
                }
            r.Name = string.Join(", ", names.ToArray());
        }

        static void MsgUserIds(List<Dictionary<string, object>> msgs, List<string> ids)
        {
            foreach (var m in msgs)
            {
                ids.Add(Json.Str(m, "s"));
                var q = Json.Obj(m.ContainsKey("q") ? m["q"] : null);
                if (q != null) ids.Add(Json.Str(q, "s"));
                object rp;
                if (m.TryGetValue("rp", out rp) && rp is List<string>) ids.AddRange((List<string>)rp);
            }
        }

        /// <summary>שולח לטלפון את פרטי המשתמשים שהוא עוד לא קיבל.</summary>
        void SendUsers(Account a, List<ChatRow> rows, List<Dictionary<string, object>> msgs, List<string> more = null)
        {
            var ids = new List<string>();
            if (more != null) ids.AddRange(more);
            if (rows != null) ids.AddRange(AllUsers(a, rows));
            if (msgs != null) MsgUserIds(msgs, ids);
            var items = new List<object>();
            lock (a.Gc.Users)
                foreach (var id in ids)
                {
                    Member m;
                    if (string.IsNullOrEmpty(id) || !a.Gc.Users.TryGetValue(id, out m) || string.IsNullOrEmpty(m.Name)) continue;
                    string key = id + "|" + m.Name + "|" + m.Avatar;
                    lock (usersSent) if (!usersSent.Add(key)) continue;
                    items.Add(Json.New("id", id, "n", m.Name, "av", m.Avatar ?? "", "e", m.Email ?? ""));
                }
            if (items.Count > 0) SendLine(Json.Ser(Json.New("t", "users", "items", items)));
        }

        void SendRecent(Account a, string gid, int topics, bool live)
        {
            var msgs = Load(a, gid, topics, 0, out _, out var readers);
            var x = Json.New("live", live);
            if (readers != null) x["rr"] = readers;
            SendMsgs(a, gid, msgs, x);
        }

        void SendMsgs(Account a, string gid, List<Dictionary<string, object>> msgs, Dictionary<string, object> extra)
        {
            var ids = new List<string>();
            MsgUserIds(msgs, ids);
            extra.TryGetValue("rr", out var readers);
            var readerIds = ReaderIds(readers);
            ids.AddRange(readerIds);
            a.Gc.ResolveUsers(ids);
            SendUsers(a, null, msgs, readerIds);
            string comp = Comp(a, gid);
            foreach (var m in msgs) m["g"] = comp;
            var d = Json.New("t", "msgs", "g", comp, "items", msgs);
            foreach (var kv in extra) d[kv.Key] = kv.Value;
            SendLine(Json.Ser(d));
        }

        // ---------------- בקשות מהטלפון

        /// <summary>מזהה צ'אט מהטלפון: "&lt;חשבון&gt;|space/…". בלי חשבון — החשבון הראשון.</summary>
        Account Route(string g, out string gid)
        {
            int bar = g.IndexOf('|');
            gid = bar >= 0 ? g.Substring(bar + 1) : g;
            string key = bar >= 0 ? g.Substring(0, bar) : null;
            foreach (var a in Accounts) if (a.Ok && (key == null || a.Key == key)) return a;
            return null;
        }

        static byte[] B64(string s)
        {
            try { return Convert.FromBase64String(s); } catch { return null; }
        }

        void HandleLine(string line)
        {
            var d = Json.Obj(Json.Parse(line));
            if (d == null) return;
            string t = Json.Str(d, "t");
            if (OnAccountMessage(t, d)) return;
            lastActivity = DateTime.UtcNow;   // פעולה מהטלפון: בודקים מהר בדקות הקרובות
            if (t == "sync")
            {
                var known = new Dictionary<string, long>();
                var k = Json.Obj(d.ContainsKey("known") ? d["known"] : null);
                if (k != null) foreach (var kv in k) { try { known[kv.Key] = Convert.ToInt64(kv.Value, CultureInfo.InvariantCulture); } catch { } }
                lock (stLock) phoneKnown = known;
                SendStatus();
                if (GOk) QueueSync();
                return;
            }
            if (t == "part") { OnPart(d); return; }
            string g = Json.Str(d, "g");
            string gid = "";
            Account acc = t == "av" ? Accounts.Find(x => x.Ok) : Route(g, out gid);
            if (acc == null)
            {
                const string err = "הדפדפן שבמחשב לא מחובר לגוגל צ'אט";
                string lid = Json.Str(d, "lid");
                if (t == "send" || t == "upload") SendLine(Json.Ser(Json.New("t", "sent", "lid", lid, "g", g, "ok", false, "err", err, "wait", 1)));
                if (t == "img") SendLine(Json.Ser(Json.New("t", "img", "id", Json.Str(d, "id"), "i", Json.Long(d, "i"), "err", err)));
                if (t == "aud") SendLine(Json.Ser(Json.New("t", "aud", "id", Json.Str(d, "id"), "i", Json.Long(d, "i"), "err", err)));
                if (t == "av") SendLine(Json.Ser(Json.New("t", "av", "url", Json.Str(d, "url"), "err", err)));
                if (t == "dm") SendLine(Json.Ser(Json.New("t", "dm", "u", Json.Str(d, "u"), "g", "", "err", err)));
                if (t == "edit" || t == "del") SendLine(Json.Ser(Json.New("t", t == "edit" ? "edited" : "deleted", "g", g, "id", Json.Str(d, "id"), "ok", false, "err", err)));
                if (t == "open" || t == "older") SendLine(Json.Ser(Json.New("t", "msgs", "g", g, "items", new object[0], "err", err, t == "older" ? "older" : "open", true)));
                if (t == "info" || t == "members" || t == "me" || t == "me-set" || t == "newdm") SendLine(Json.Ser(Json.New("t", t == "me-set" ? "me" : t, "g", g, "err", err)));
                if (t == "hide") SendLine(Json.Ser(Json.New("t", "hidden", "g", g, "ok", false, "err", err)));
                if (t == "sched" || t == "unsched") SendLine(Json.Ser(Json.New("t", "sched", "g", g, "id", Json.Str(d, "id"), "ok", false, "err", err)));
                if (t == "scheds") SendLine(Json.Ser(Json.New("t", "scheds", "g", g, "err", err)));
                if (t == "vid" || t == "vr") SendLine(Json.Ser(Json.New("t", t == "vid" ? "vinfo" : "vd", "id", Json.Str(d, "id"), "i", Json.Long(d, "i"), "off", Json.Long(d, "off"), "err", err)));
                return;
            }
            var a = acc;
            switch (t)
            {
                case "open":
                    LoadJob(a, gid, "open", 25, 0);
                    break;
                case "older":
                    LoadJob(a, gid, "older", 15, Math.Max(1, Json.Long(d, "before")));
                    break;
                case "chk":
                    // צ'אט פתוח בטלפון: בדיקה קלה מדי פעם, כדי שהודעות שנמחקו ייעלמו גם בטלפון
                    Job(a, () => SendRecent(a, gid, 8, false));
                    break;
                case "rr":
                    // צ'אט פתוח בטלפון, ועוד לא כולם קראו את ההודעה האחרונה
                    Job(a, () => SendReaders(a, gid));
                    break;
                case "pres":
                    {
                        var who = new List<string>();
                        foreach (var x in d.TryGetValue("u", out var u) && u is object[] arr ? arr : new object[0])
                            if (x is string id && id.Length > 0 && who.Count < 40) who.Add(id);
                        if (who.Count > 0) Job(a, () => SendLine(Json.Ser(Json.New("t", "pres", "items", a.Gc.Presence(who)))));
                        break;
                    }
                case "me":
                case "me-set":
                    {
                        // הסטטוס של החשבון: רק לקרוא, או לשנות ואז לקרוא
                        string mode = Json.Str(d, "mode"), text = Json.Str(d, "st"), emoji = Json.Str(d, "se");
                        long min = Json.Long(d, "min");
                        jobs.Add(() =>
                        {
                            var r = Json.New("t", "me", "g", a.Key + "|");
                            try
                            {
                                if (t == "me-set")
                                {
                                    if (mode == "text") a.Gc.SetCustomStatus(text, emoji, min);
                                    else a.Gc.SetAvailability(mode, min);
                                }
                                foreach (var kv in a.Gc.MyStatus()) r[kv.Key] = kv.Value;
                            }
                            catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "members":
                    jobs.Add(() =>
                    {
                        var r = Json.New("t", "members", "g", Comp(a, gid));
                        try
                        {
                            var ids = a.Gc.Members(gid);
                            if (ids.Count > 300) { r["all"] = ids.Count; ids.RemoveRange(300, ids.Count - 300); }
                            a.Gc.ResolveUsers(ids);
                            SendUsers(a, null, null, ids);
                            r["u"] = ids;
                        }
                        catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                        SendLine(Json.Ser(r));
                    });
                    break;
                case "hide":
                    jobs.Add(() =>
                    {
                        string err = null;
                        try { a.Gc.Hide(gid, true); lock (a.RowSent) a.RowSent.Remove(gid); }
                        catch (Exception e) { err = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                        var r = Json.New("t", "hidden", "g", Comp(a, gid), "ok", err == null);
                        if (err != null) r["err"] = err;
                        SendLine(Json.Ser(r));
                    });
                    break;
                case "scheds":
                    jobs.Add(() => SendScheduled(a, gid));
                    break;
                case "sched":
                case "unsched":
                    {
                        // תזמון חדש, שינוי (ch) או ביטול. הטלפון קובע את המזהה, ולכן בקשה שנשלחה שוב לא יוצרת הודעה שנייה
                        string id = Json.Str(d, "id"), th = Json.Str(d, "th"), text = d.ContainsKey("text") ? Json.Str(d, "text") : null;
                        long at = Json.Long(d, "at");
                        bool change = Json.Bool(d, "ch", false);
                        var ann = GChat.FormatAnnotations(d.ContainsKey("f") ? d["f"] : null);
                        ann.AddRange(GChat.MentionAnnotations(d.ContainsKey("mn") ? d["mn"] : null));
                        jobs.Add(() =>
                        {
                            string err = null;
                            try
                            {
                                if (t == "unsched") a.Gc.Unschedule(gid, th, id);
                                else if (at < DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()) err = "המועד כבר עבר";
                                else a.Gc.Schedule(gid, th, id, text, ann, at, change);
                            }
                            catch (GChatException e) when (!e.Filtered && e.Status is 400 or 403 or 404)
                            {
                                Log(t + ": " + e.Message);
                                err = e.Status == 404 && change ? "ההודעה כבר לא מתוזמנת. אולי היא נשלחה" : "גוגל לא קיבלה את התזמון (" + e.Status + ")";
                            }
                            catch (Exception e) { err = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            var r = Json.New("t", "sched", "g", Comp(a, gid), "id", id, "ok", err == null);
                            if (err != null) r["err"] = err;
                            SendLine(Json.Ser(r));
                            SendScheduled(a, gid);
                        });
                        break;
                    }
                case "newdm":
                    {
                        string mail = Json.Str(d, "mail").Trim();
                        jobs.Add(() =>
                        {
                            var r = Json.New("t", "newdm", "g", "");
                            try
                            {
                                var row = a.Gc.CreateDm(mail);
                                a.Gc.ResolveUsers(row.Users);
                                SendUsers(a, null, null, row.Users);
                                FillName(a, row);
                                r["g"] = Comp(a, row.Gid);
                                r["row"] = RowJson(a, row);
                            }
                            catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "unread":
                    {
                        // לא נקרא החל מההודעה שנכתבה בזמן הזה
                        long from = Json.Long(d, "ts");
                        Job(a, () => { a.Gc.MarkRead(gid, Math.Max(from - 1, 1)); lastPoll = DateTime.MinValue; });
                        break;
                    }
                case "info":
                    jobs.Add(() =>
                    {
                        var r = Json.New("t", "info", "g", Comp(a, gid));
                        try { foreach (var kv in a.Gc.GroupInfo(gid)) r[kv.Key] = kv.Value; }
                        catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                        SendLine(Json.Ser(r));
                    });
                    break;
                case "vid":
                case "vr":
                    {
                        // vid: להכין את הסרטון (המחשב מוריד אותו) ולהחזיר את הגודל. vr: חלק מהסרטון (off, n).
                        string id = Json.Str(d, "id"), k = Json.Str(d, "k"), ct = Json.Str(d, "ct");
                        int idx = (int)Json.Long(d, "i");
                        long off = Json.Long(d, "off");
                        int n = (int)Math.Max(1, Math.Min(Json.Long(d, "n") > 0 ? Json.Long(d, "n") : VideoChunk, 256 * 1024));
                        bool info = t == "vid";
                        videoQueue.Add(() =>
                        {
                            var r = Json.New("t", info ? "vinfo" : "vd", "id", id, "i", idx);
                            try
                            {
                                string path = EnsureVideo(a, k, ct);
                                if (info) r["size"] = new FileInfo(path).Length;
                                else { r["off"] = off; r["data"] = Convert.ToBase64String(ReadAt(path, off, n)); }
                            }
                            catch (Exception e)
                            {
                                r["err"] = Heb.Of(e);
                                if (!info) r["off"] = off;
                                if (e is ChatPageException) jobs.Add(() => GoogleFailed(a, e));
                            }
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "send":
                case "upload":
                    {
                        string text = Json.Str(d, "text"), th = Json.Str(d, "th"), lid = Json.Str(d, "lid");
                        string qid = Json.Str(d, "qid"), qth = Json.Str(d, "qth");
                        long qt = Json.Long(d, "qt");
                        var ann = GChat.FormatAnnotations(d.ContainsKey("f") ? d["f"] : null);
                        ann.AddRange(GChat.MentionAnnotations(d.ContainsKey("mn") ? d["mn"] : null));
                        // קובץ ארוך כבר הגיע קודם בחלקים (part), ואז אין כאן data
                        bool parts = t == "upload" && !d.ContainsKey("data");
                        byte[] img = t != "upload" ? null : parts ? TakeUpload(lid) : B64(Json.Str(d, "data"));
                        string name = Json.Str(d, "name"), ct = Json.Str(d, "ct");
                        jobs.Add(() =>
                        {
                            Dictionary<string, object> m = null;
                            string err = null, id = "", local = "btbridge%" + lid;
                            int wait = 0;
                            // אולי החיבור הקודם של הטלפון עוד מחכה לגוגל עם אותה הודעה
                            using var held = Sent.HoldAsync(lid).GetAwaiter().GetResult();
                            if (Sent.Done(lid) is { } was)
                            {
                                SendLine(Json.Ser(Json.New("t", "sent", "lid", lid, "g", Comp(a, gid), "ok", true, "id", was)));
                                return;
                            }
                            try
                            {
                                id = Sent.Once(lid,
                                    since => (m = a.Gc.FindSent(gid, th, local, text, (since - 60_000) * 1000)) == null ? null : Json.Str(m, "id"),
                                    () => { Go(); return m == null ? "" : Json.Str(m, "id"); },
                                    // גוגל ענתה שלא קיבלה אותה. בלי תשובה לא יודעים, ולכן בפעם הבאה קודם בודקים
                                    e => e is GChatException { Status: >= 400 and < 500 });
                            }
                            catch (Exception e)
                            {
                                err = Heb.Of(e);
                                wait = WillPass(e);
                                if (wait > 0 && parts && img is { Length: > 0 }) lock (uploads) kept[lid] = img;
                                if (e is ChatPageException or GChatException { Status: 401, Filtered: false }) GoogleFailed(a, e);
                            }

                            void Go()
                            {
                                if (t == "upload")
                                {
                                    if (img == null || img.Length == 0) throw new Exception("הקובץ לא הגיע מהטלפון");
                                    var voice = Json.Obj(d.ContainsKey("voice") ? d["voice"] : null);
                                    if (voice != null)
                                    {
                                        long vms = Json.Long(voice, "d");
                                        var w = voice.ContainsKey("w") ? voice["w"] as object[] : null;
                                        try { ann.Insert(0, a.Gc.Upload(gid, img, name, ct, vms, w)); }
                                        catch (GChatException) { ann.Insert(0, a.Gc.Upload(gid, img, name, ct)); }
                                    }
                                    else ann.Insert(0, a.Gc.Upload(gid, img, name.Length > 0 ? name : "image.jpg", ct.Length > 0 ? ct : "image/jpeg"));
                                }
                                m = a.Gc.Send(gid, text, th, local, qid, qth, qt, ann);
                            }
                            var r = Json.New("t", "sent", "lid", lid, "g", Comp(a, gid), "ok", err == null);
                            if (m != null) { m["g"] = Comp(a, gid); r["msg"] = m; }
                            if (id.Length > 0) r["id"] = id;
                            if (err != null) r["err"] = err;
                            if (wait > 0) r["wait"] = wait;
                            SendLine(Json.Ser(r));
                            if (err == null) { Log((t == "upload" ? "נשלחה תמונה מהטלפון" : "נשלחה הודעה מהטלפון") + (m == null ? " (בלי פרטי ההודעה בתשובה)" : "")); lastPoll = DateTime.MinValue; }
                            else Log("השליחה נכשלה: " + err);
                        });
                        break;
                    }
                case "edit":
                    {
                        string th = Json.Str(d, "th"), id = Json.Str(d, "id"), text = Json.Str(d, "text");
                        var ann = GChat.FormatAnnotations(d.ContainsKey("f") ? d["f"] : null);
                        ann.AddRange(GChat.MentionAnnotations(d.ContainsKey("mn") ? d["mn"] : null));
                        jobs.Add(() =>
                        {
                            Dictionary<string, object> m = null;
                            string err = null;
                            try { m = a.Gc.Edit(gid, th, id, text, ann); }
                            catch (Exception e) { err = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            var r = Json.New("t", "edited", "g", Comp(a, gid), "id", id, "ok", err == null);
                            if (m != null) { m["g"] = Comp(a, gid); r["msg"] = m; }
                            if (err != null) r["err"] = err;
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "del":
                    {
                        string th = Json.Str(d, "th"), id = Json.Str(d, "id");
                        jobs.Add(() =>
                        {
                            string err = null;
                            try { a.Gc.Delete(gid, th, id); }
                            catch (Exception e) { err = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            var r = Json.New("t", "deleted", "g", Comp(a, gid), "id", id, "ok", err == null);
                            if (err != null) r["err"] = err;
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "dm":
                    {
                        // לחיצה על פרופיל בקבוצה: הצ'אט האישי עם אותו אדם
                        string u = Json.Str(d, "u");
                        jobs.Add(() =>
                        {
                            var r = Json.New("t", "dm", "u", u, "g", "");
                            try
                            {
                                var row = a.Gc.FindDm(u);
                                if (row != null)
                                {
                                    FillName(a, row);
                                    r["g"] = Comp(a, row.Gid);
                                    r["row"] = RowJson(a, row);
                                }
                            }
                            catch (Exception e) { r["err"] = Heb.Of(e); if (e is ChatPageException) GoogleFailed(a, e); }
                            SendLine(Json.Ser(r));
                        });
                        break;
                    }
                case "react":
                    {
                        string th = Json.Str(d, "th"), id = Json.Str(d, "id"), e = Json.Str(d, "e");
                        bool rm = Json.Bool(d, "rm", false);
                        Job(a, () =>
                        {
                            a.Gc.React(gid, th, id, e, rm);
                            SendRecent(a, gid, 25, false);
                        });
                        break;
                    }
                case "read":
                    {
                        long ts = Json.Long(d, "ts");
                        Job(a, () => { a.Gc.MarkRead(gid, Math.Max(ts, 1)); lastPoll = DateTime.MinValue; });
                        break;
                    }
                case "aud":
                    {
                        string id = Json.Str(d, "id"), k = Json.Str(d, "k"), ct = Json.Str(d, "ct");
                        int idx = (int)Json.Long(d, "i");
                        jobs.Add(() =>
                        {
                            try
                            {
                                var raw = a.Gc.Download(k, ct);
                                SendLine(Json.Ser(Json.New("t", "aud", "id", id, "i", idx, "data", Convert.ToBase64String(raw))));
                            }
                            catch (Exception e)
                            {
                                SendLine(Json.Ser(Json.New("t", "aud", "id", id, "i", idx, "err", Heb.Of(e))));
                                if (e is ChatPageException) GoogleFailed(a, e);
                            }
                        });
                        break;
                    }
                case "img":
                    {
                        string id = Json.Str(d, "id"), k = Json.Str(d, "k"), ct = Json.Str(d, "ct");
                        int idx = (int)Json.Long(d, "i");
                        jobs.Add(() =>
                        {
                            try
                            {
                                var raw = a.Gc.Attachment(k, ct);
                                // סרטון: גוגל מחזירה תמונה מקדימה (פריים מהסרטון). מספיקה קטנה יותר.
                                bool vid = ct.StartsWith("video/");
                                var jpg = ImageTools.ToJpeg(raw, vid ? 480 : channel.Session.HasWifi ? 1080 : 720, vid ? 70 : 72, false);
                                SendLine(Json.Ser(Json.New("t", "img", "id", id, "i", idx, "data", Convert.ToBase64String(jpg))));
                            }
                            catch (Exception e)
                            {
                                SendLine(Json.Ser(Json.New("t", "img", "id", id, "i", idx, "err", Heb.Of(e))));
                                if (e is ChatPageException) GoogleFailed(a, e);
                            }
                        });
                        break;
                    }
                case "av":
                    {
                        string url = Json.Str(d, "url");
                        jobs.Add(() =>
                        {
                            try
                            {
                                string u = url.StartsWith("//") ? "https:" + url : url;
                                var raw = a.Gc.Fetch(u);
                                var jpg = ImageTools.ToJpeg(raw, 96, 80, true);
                                SendLine(Json.Ser(Json.New("t", "av", "url", url, "data", Convert.ToBase64String(jpg))));
                            }
                            catch (Exception e)
                            {
                                SendLine(Json.Ser(Json.New("t", "av", "url", url, "err", Heb.Of(e))));
                                if (e is ChatPageException) GoogleFailed(a, e);
                            }
                        });
                        break;
                    }
            }
        }
    }
}
