// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
#nullable disable
using System.Diagnostics;
using System.Globalization;
using System.Text;

namespace BtBridge.Core.GoogleChat
{
    class GChatException : Exception
    {
        public readonly int Status;
        /// <summary>הסינון (נטפרי) חסם את הבקשה, ולא גוגל.</summary>
        public readonly bool Filtered;
        /// <summary>הבקשה לא קיבלה תשובה בכלל. בדרך כלל אין לרגע אינטרנט במחשב.</summary>
        public bool Offline;
        public GChatException(int status, string m, bool filtered = false) : base(m) { Status = status; Filtered = filtered; }
    }

    class Member { public string Id, Name, Avatar, Email; }

    class ChatRow
    {
        public string Gid, Name = "", Avatar = "", Emoji = "";
        public bool Dm;
        public List<string> Users = new List<string>();
        public long Sort, LastRead, Unread;
        public bool Muted;
        /// <summary>נעוץ בראש הרשימה בגוגל צ'אט.</summary>
        public bool Pinned;
        public Dictionary<string, object> Snippet;

        public Dictionary<string, object> ToJson()
        {
            var d = Json.New("g", Gid, "n", Name, "dm", Dm, "u", Users, "s", Sort, "lr", LastRead, "un", Unread);
            if (Avatar.Length > 0) d["av"] = Avatar;
            if (Emoji.Length > 0) d["em"] = Emoji;
            if (Pinned) d["pin"] = true;
            if (Snippet != null) d["sn"] = Snippet;
            return d;
        }
    }

    /// <summary>הבקשות לגוגל צ'אט, דרך הדף הפתוח בדפדפן הנפרד.</summary>
    class GChat
    {
        readonly ChatPage cdp;
        public readonly int Index;          // מספר החשבון בכרום (u/0, u/1…)
        public string SelfId = "";
        public readonly Dictionary<string, Member> Users = new Dictionary<string, Member>();

        public GChat(ChatPage cdp) : this(cdp, 0) { }
        public GChat(ChatPage cdp, int index) { this.cdp = cdp; Index = index; }

        string AuthUser { get { return Index > 0 ? "&authuser=" + Index : ""; } }

        static object[] Hdr() { return new object[] { 0, 3, 1, "iw", null }; }

        static object[] WithHeader(object[] body)
        {
            // ברוב הבקשות כותרת הבקשה היא שדה 100
            if (body.Length < 100) Array.Resize(ref body, 100);
            body[99] = Hdr();
            return body;
        }

        public object[] Call(string ep, object[] body)
        {
            string js = "(async()=>{window.__btc=(window.__btc||1000)+1;" +
                "const r=await fetch('/u/" + Index + "/api/" + ep + "?c='+window.__btc,{method:'POST',credentials:'include'," +
                "headers:{'Content-Type':'application/json','Accept-Language':'iw','X-Framework-Xsrf-Token':((window.WIZ_global_data||{}).SMqcke||'')}," +
                "body:" + Json.Ser(Json.Ser(body)) + "});return {s:r.status,t:await r.text()};})()";
            var v = Json.Obj(cdp.Eval(js, 45000));
            if (v == null) throw new GChatException(0, "אין תשובה מהדף");
            int status = (int)Json.Long(v, "s");
            string text = Json.Str(v, "t");
            if (status != 200)
            {
                if (text.IndexOf("netfree", StringComparison.OrdinalIgnoreCase) >= 0) throw new GChatException(status, "נטפרי חסמה את הבקשה (" + ep + ")", true);
                throw new GChatException(status, "שגיאה " + status + " (" + ep + ")");
            }
            int nl = text.IndexOf('\n');
            if (text.StartsWith(")]}'") && nl > 0) text = text.Substring(nl + 1);
            var arr = Json.Parse(text) as object[];
            if (arr == null || arr.Length == 0) throw new GChatException(status, "תשובה ריקה (" + ep + ")");
            return arr[0] as object[];
        }

        /// <summary>1 = מחובר, 2 = צריך להתחבר (דף ההתחברות של גוגל), 3 = החשבון הזה לא קיים בכרום, 0 = עדיין נטען.</summary>
        public int LoginState(out string url)
        {
            var v = Json.Obj(cdp.Eval("({u:location.href,t:!!(window.WIZ_global_data||{}).SMqcke})", 8000));
            url = Json.Str(v, "u");
            if (url.StartsWith("https://chat.google.com") && Json.Bool(v, "t", false))
            {
                // חשבון נוסף: הכרטיסייה חייבת להיות על u/N שלו (אחרת גוגל העבירה אותה לחשבון אחר)
                if (Index > 0 && url.IndexOf("/u/" + Index + "/", StringComparison.Ordinal) < 0) return 3;
                return 1;
            }
            if (url.StartsWith("https://accounts.google.com") || url.StartsWith("https://workspace.google.com") || url.StartsWith("https://www.google.com")) return 2;
            return 0;
        }

        public bool LoggedIn() { string u; return LoginState(out u) == 1; }

        public void LoadSelf()
        {
            var m = Call("get_self_user_status", WithHeader(new object[0]));
            SelfId = Pb.S(m, 1, 1, 1);
        }

        // ---------------- רשימת הצ'אטים

        public List<ChatRow> World(int count)
        {
            // PaginatedWorldRequest: 1 כותרת, 2 בקשות מקטע (גודל עמוד, 5 = כמה עם קטע הודעה), 4 אפשרויות, 5 מרחבים
            var req = Pb.M(1, Hdr(), 2, new object[] { Pb.M(1, count, 5, count) }, 4, new object[] { 1 }, 5, true);
            var m = Call("paginated_world", req);
            var rows = new List<ChatRow>();
            var items = new List<object>(Pb.A(m, 4));
            foreach (var sec in Pb.A(m, 1)) foreach (var it in Pb.A(sec, 2)) items.Add(it);
            var seen = new HashSet<string>();
            foreach (var it in items)
            {
                var rs = Pb.F(it, 4);
                string gid = Pb.GroupStr(Pb.F(it, 1));
                if (gid.Length == 0 || !seen.Add(gid)) continue;
                if (Pb.B(rs, 15) || Pb.L(rs, 9) > 0) continue;                  // חסום / מוסתר
                long ms = Pb.L(rs, 16);
                if (ms != 0 && ms != 2) continue;                                  // לא חבר בצ'אט
                var row = new ChatRow { Gid = gid, Dm = gid.StartsWith("dm/") };
                row.Sort = Pb.L(it, 3);
                row.LastRead = Pb.L(rs, 2);
                row.Unread = Pb.L(rs, 4);
                row.Pinned = Pb.B(rs, 5);
                row.Name = Pb.S(it, 5);
                string av = Pb.S(it, 16);
                if (av.StartsWith("//")) av = "https:" + av;
                row.Avatar = av;
                row.Emoji = Pb.S(it, 18, 1, 1);                                   // אימוג'י שנבחר כתמונת המרחב
                foreach (var u in Pb.A(it, 6, 1)) { string id = Pb.S(u, 1); if (id.Length > 0 && id != SelfId) row.Users.Add(id); }
                if (row.Users.Count == 0)
                    foreach (var u in Pb.A(it, 20, 1)) { string id = Pb.S(u, 1); if (id.Length > 0 && id != SelfId) row.Users.Add(id); }
                if (row.Name.Length == 0) row.Name = Pb.S(it, 20, 3);
                var msg = Pb.F(it, 13);
                if (msg != null)
                {
                    var sm = ParseMessage(gid, msg, false, null);
                    if (sm != null) row.Snippet = sm;
                }
                rows.Add(row);
            }
            rows.Sort((a, b) => b.Sort.CompareTo(a.Sort));
            return rows;
        }

        // ---------------- הודעות

        /// <summary>
        /// הודעות של צ'אט. before=0 → העמוד האחרון. אחרת: נושאים שזמן המיון שלהם מוקדם מ-before.
        /// </summary>
        /// <param name="readers">
        /// מי קרא ועד מתי: [[משתמש, זמן], …], בלי החשבון עצמו. null כשגוגל לא מציגה את זה בצ'אט הזה, או כשטוענים הודעות ישנות.
        /// </param>
        public List<Dictionary<string, object>> Messages(string gid, int topics, long before, out bool more, out List<object> readers)
        {
            // 5 = מה לצרף לתשובה: 3 הוא אישורי הקריאה
            var body = Pb.M(8, Pb.GroupId(gid), 2, before > 0 ? Math.Max(topics * 2, 20) : topics, 5, new object[] { 3, 4 }, 6, 1000, 7, 30, 11, 2);
            if (before > 0) body[3] = Pb.M(5, new object[] { before });
            var m = Call("list_topics", WithHeader(body));
            var list = new List<Dictionary<string, object>>();
            int older = 0;
            foreach (var tp in Pb.A(m, 1))
            {
                long sort = Pb.L(tp, 2);
                if (before > 0 && sort >= before) continue;
                older++;
                var reps = Pb.A(tp, 7);
                Dictionary<string, object> head = null;
                for (int i = 0; i < reps.Length; i++)
                {
                    var d = ParseMessage(gid, reps[i], i > 0, reps.Length > 1 && i == 0 ? (int?)reps.Length : null);
                    if (d == null) continue;
                    if (i == 0) head = d;
                    list.Add(d);
                }
                if (head != null && reps.Length > 1)
                {
                    // סיכום השרשור: זמן התשובה האחרונה ומי ענה (עד 3, האחרונים קודם)
                    head["rl"] = Pb.L(reps[reps.Length - 1], 3);
                    var who = new List<string>();
                    for (int i = reps.Length - 1; i >= 1 && who.Count < 3; i--)
                    {
                        string s = Pb.S(reps[i], 2, 1, 1);
                        if (s.Length > 0 && !who.Contains(s)) who.Add(s);
                    }
                    head["rp"] = who;
                }
            }
            more = before > 0 ? older > 0 : !Pb.B(m, 4);
            readers = before > 0 ? null : Readers(Pb.F(m, 6));
            list.Sort((a, b) => ((long)a["time"]).CompareTo((long)b["time"]));
            return list;
        }

        /// <summary>אישורי הקריאה: 1 = מופעלים בצ'אט הזה, 2 = [{2 = עד איזה זמן קרא, 3 = המשתמש}].</summary>
        List<object> Readers(object set)
        {
            if (set == null || !Pb.B(set, 1)) return null;
            var list = new List<object>();
            foreach (var r in Pb.A(set, 2))
            {
                var u = Pb.F(r, 3);
                string id = Pb.S(u, 1, 1);
                long at = Pb.L(r, 2);
                if (id.Length == 0 || id == SelfId || at <= 0) continue;
                if (Pb.S(u, 2).Length > 0) Remember(id, Pb.S(u, 2), Pb.S(u, 3), Pb.S(u, 4));
                list.Add(new object[] { id, at });
            }
            return list;
        }

        public Dictionary<string, object> ParseMessage(string gid, object msg, bool inThread, int? threadSize)
        {
            string id = Pb.S(msg, 1, 2);
            if (id.Length == 0) return null;
            string topic = Pb.S(msg, 1, 1, 4, 2);
            string sender = Pb.S(msg, 2, 1, 1);
            if (Pb.L(msg, 8) > 0)
            {
                // נמחקה: נשאר רק סימון "ההודעה נמחקה", כמו בגוגל צ'אט
                var del = Json.New("g", gid, "id", id, "th", topic, "s", sender, "time", Pb.L(msg, 3), "text", "", "del", true);
                if (inThread) del["in"] = true;
                if (sender == SelfId) del["me"] = true;
                return del;
            }
            string text = Pb.S(msg, 10);
            var d = Json.New("g", gid, "id", id, "th", topic, "s", sender, "time", Pb.L(msg, 3), "text", text);
            if (sender.Length > 0 && sender == SelfId) d["me"] = true;
            if (Pb.L(msg, 17) > 0) d["ed"] = true;
            if (Pb.L(msg, 28) == 2) d["sys"] = true;
            if (inThread) d["in"] = true;
            if (threadSize.HasValue) d["rc"] = threadSize.Value - 1;
            string senderName = Pb.S(msg, 2, 2);
            if (sender.Length > 0 && senderName.Length > 0) Remember(sender, senderName, Pb.S(msg, 2, 3), Pb.S(msg, 2, 4));

            var atts = new List<object>();
            var auds = new List<object>();
            var notes = new List<string>();
            var fmts = new List<object>();
            var files = new List<object>();     // קבצים: {k, ct, n} להורדה, או {n, u} לקישור בדרייב
            var mentions = new List<object>();  // אזכורים: [התחלה, אורך, משתמש, סוג] (3 = אדם, 4 = כולם)
            foreach (var an in Pb.A(msg, 11))
            {
                long type = Pb.L(an, 1);
                if (type == 6)
                {
                    long mk = Pb.L(an, 5, 2);
                    if (mk == 3 || mk == 4) mentions.Add(new object[] { Pb.L(an, 2), Pb.L(an, 3), Pb.S(an, 5, 1, 1), mk });
                    continue;
                }
                var fm = Pb.F(an, 8);
                if (fm != null)
                {
                    // עיצוב טקסט: [התחלה, אורך, סוג] — 1 מודגש, 2 נטוי, 3 קו חוצה, 4/5/7 קוד, 8 קו תחתון
                    long ft = Pb.L(fm, 1);
                    if (ft == 1 || ft == 2 || ft == 3 || ft == 4 || ft == 5 || ft == 7 || ft == 8)
                        fmts.Add(new object[] { Pb.L(an, 2), Pb.L(an, 3), ft });
                    continue;
                }
                var up = Pb.F(an, 10);
                if (up != null)
                {
                    string ct = Pb.S(up, 4), tok = Pb.S(up, 1), nm = Pb.S(up, 3);
                    if (ct.StartsWith("image/") && tok.Length > 0) atts.Add(Json.New("k", tok, "ct", ct, "n", nm));
                    else if (ct.StartsWith("video/") && tok.Length > 0)
                    {
                        // סרטון: נכנס עם התמונות (התמונה המקדימה מגיעה כמו תמונה), ו-v מסמן שאפשר לנגן אותו. 5 = [רוחב, גובה]
                        atts.Add(Json.New("k", tok, "ct", ct, "n", nm, "v", 1, "w", Pb.L(up, 5, 1), "h", Pb.L(up, 5, 2)));
                    }
                    else if (ct.StartsWith("audio/") && tok.Length > 0)
                    {
                        // הודעה קולית: שדה 18 = [משך {שניות, ננו}, גל קול (עוצמות)]
                        var vm = Pb.F(up, 18);
                        long ms = Pb.L(vm, 1, 1) * 1000 + Pb.L(vm, 1, 2) / 1000000;
                        var wave = new List<object>();
                        foreach (var x in Pb.A(vm, 2)) { try { wave.Add(Convert.ToInt32(x)); } catch { } }
                        auds.Add(Json.New("k", tok, "ct", ct, "n", nm, "d", ms, "w", wave, "tr", Pb.S(up, 20)));   // 20 = תמלול
                    }
                    else
                    {
                        // גם כהערה, בשביל גרסה ישנה של האפליקציה בטלפון (החדשה מציגה את files במקומה)
                        notes.Add((ct.StartsWith("video/") ? "🎬 " : "📎 ") + (nm.Length > 0 ? nm : "קובץ"));
                        files.Add(Json.New("k", tok, "ct", ct, "n", nm.Length > 0 ? nm : "קובץ"));
                    }
                    continue;
                }
                var drive = Pb.F(an, 4);
                if (drive != null)
                {
                    string t = Pb.S(drive, 2), did = Pb.S(drive, 1);
                    if (t.Length == 0) t = "קובץ בדרייב";
                    notes.Add("📄 " + t);
                    files.Add(Json.New("n", t, "u", did.Length > 0 ? "https://drive.google.com/open?id=" + Uri.EscapeDataString(did) : ""));
                    continue;
                }
                if (type == 12 && text.Length == 0)
                {
                    var mc = Pb.F(an, 11);
                    long kind = Pb.L(mc, 2);
                    notes.Add(kind == 2 || kind == 3 ? "הצטרפו לצ'אט" : kind == 4 || kind == 5 ? "יצאו מהצ'אט" : "עדכון חברים בצ'אט");
                    d["sys"] = true;
                }
                if (type == 11 && text.Length == 0) notes.Add("📹 שיחת וידאו");
            }
            if (atts.Count > 0) d["a"] = atts;
            if (auds.Count > 0) d["au"] = auds;
            if (fmts.Count > 0) d["f"] = fmts;
            if (files.Count > 0) d["fs"] = files;
            if (mentions.Count > 0) d["mn"] = mentions;
            if (notes.Count > 0) d["note"] = string.Join("\n", notes.ToArray());
            if (text.Length == 0 && atts.Count == 0 && auds.Count == 0 && notes.Count == 0) return null;

            var reacts = new List<object>();
            foreach (var r in Pb.A(msg, 21))
            {
                string e = Pb.S(r, 1, 1);
                long n = Pb.L(r, 2);
                if (e.Length == 0 || n <= 0) continue;
                var rd = Json.New("e", e, "n", n);
                if (Pb.B(r, 3)) rd["m"] = true;
                reacts.Add(rd);
            }
            if (reacts.Count > 0) d["r"] = reacts;

            var rt = Pb.F(msg, 37);
            if (rt != null)
            {
                string rs = Pb.S(rt, 4, 1);
                if (rs.Length == 0) rs = Pb.S(rt, 5, 1, 1);
                d["q"] = Json.New("s", rs, "text", Pb.S(rt, 6), "id", Pb.S(rt, 1, 2));
            }
            return d;
        }

        void Remember(string id, string name, string avatar, string email)
        {
            lock (Users)
            {
                Member m;
                if (!Users.TryGetValue(id, out m)) Users[id] = m = new Member { Id = id };
                if (!string.IsNullOrEmpty(name)) m.Name = name;
                if (!string.IsNullOrEmpty(avatar)) m.Avatar = avatar.StartsWith("//") ? "https:" + avatar : avatar;
                if (!string.IsNullOrEmpty(email)) m.Email = email;
            }
        }

        /// <summary>משלים שמות ותמונות של משתמשים שעוד לא מוכרים.</summary>
        public void ResolveUsers(IEnumerable<string> ids)
        {
            var missing = new List<string>();
            lock (Users)
                foreach (var id in ids)
                    if (!string.IsNullOrEmpty(id) && !missing.Contains(id) && (!Users.ContainsKey(id) || string.IsNullOrEmpty(Users[id].Name))) missing.Add(id);
            for (int i = 0; i < missing.Count; i += 40)
            {
                var batch = new List<object>();
                for (int j = i; j < Math.Min(missing.Count, i + 40); j++) batch.Add(Pb.M(1, new object[] { missing[j] }));
                var m = Call("get_members", WithHeader(Pb.M(1, batch.ToArray())));
                foreach (var mem in Pb.A(m, 1))
                {
                    var u = Pb.F(mem, 1);
                    string id = Pb.S(u, 1, 1);
                    if (id.Length > 0) Remember(id, Pb.S(u, 2), Pb.S(u, 3), Pb.S(u, 4));
                }
            }
        }

        // ---------------- פעולות

        /// <summary>הערות עיצוב לשליחה, מתוך [[התחלה, אורך, סוג], …] שהטלפון שולח.</summary>
        public static List<object> FormatAnnotations(object fmts)
        {
            var list = new List<object>();
            var arr = fmts as object[];
            if (arr == null) return list;
            foreach (var o in arr)
            {
                var f = o as object[];
                if (f == null || f.Length < 3) continue;
                long s = Convert.ToInt64(f[0]), l = Convert.ToInt64(f[1]), t = Convert.ToInt64(f[2]);
                if (l <= 0) continue;
                // Annotation: 1 סוג (8 = עיצוב), 2 התחלה, 3 אורך, 8 פרטי העיצוב, 20 = לא להציג כשבב
                list.Add(Pb.M(1, 8, 2, s, 3, l, 8, Pb.M(1, t), 20, 3));
            }
            return list;
        }

        /// <summary>אזכורים (@) לשליחה, מתוך [[התחלה, אורך, משתמש, סוג], …] שהטלפון שולח. סוג 4 = כולם, בלי משתמש.</summary>
        public static List<object> MentionAnnotations(object mentions)
        {
            var list = new List<object>();
            foreach (var o in mentions as object[] ?? new object[0])
            {
                var f = o as object[];
                if (f == null || f.Length < 3) continue;
                long s = Convert.ToInt64(f[0]), l = Convert.ToInt64(f[1]);
                string id = Convert.ToString(f[2], CultureInfo.InvariantCulture);
                bool everyone = f.Length > 3 && Convert.ToInt64(f[3]) == 4;
                if (l <= 0 || string.IsNullOrEmpty(id) && !everyone) continue;
                // Annotation: 1 סוג (6 = אזכור), 5 = {1 המשתמש, 2 סוג האזכור (3 = אדם, 4 = כולם)}
                list.Add(Pb.M(1, 6, 2, s, 3, l, 5, everyone ? Pb.M(2, 4) : Pb.M(1, new object[] { id }, 2, 3), 20, 3));
            }
            return list;
        }

        /// <summary>שליחת הודעה. quoteId (לא חובה) = ציטוט של הודעה קיימת, כמו "ציטוט בתשובה" בגוגל צ'אט.</summary>
        public Dictionary<string, object> Send(string gid, string text, string thread, string localId, string quoteId, string quoteThread, long quoteTime)
        {
            return Send(gid, text, thread, localId, quoteId, quoteThread, quoteTime, null);
        }

        public Dictionary<string, object> Send(string gid, string text, string thread, string localId, string quoteId, string quoteThread, long quoteTime, List<object> annotations)
        {
            // MessageInfo: 1 = קבלת עיצוב, 3 = הודעה מצוטטת (SendReplyTarget: מזהה + זמן יצירה)
            object[] info = Pb.M(1, true);
            if (!string.IsNullOrEmpty(quoteId))
                info = Pb.M(1, true, 3, Pb.M(1, Pb.MessageId(gid, string.IsNullOrEmpty(quoteThread) ? quoteId : quoteThread, quoteId), 2, quoteTime));
            object ann = annotations != null && annotations.Count > 0 ? annotations.ToArray() : null;
            object[] m;
            if (string.IsNullOrEmpty(thread))
            {
                m = Call("create_topic", WithHeader(Pb.M(5, Pb.GroupId(gid), 2, text, 3, ann, 4, localId, 8, true, 9, info)));
                var reps = Pb.A(m, 1, 7);
                return reps.Length > 0 ? ParseMessage(gid, reps[0], false, null) : null;
            }
            m = Call("create_message", WithHeader(Pb.M(1, Pb.M(4, Pb.TopicId(gid, thread)), 2, text, 3, ann, 4, localId, 7, info)));
            return ParseMessage(gid, Pb.F(m, 1), true, null);
        }

        /// <summary>
        /// הודעה שניסינו לשלוח בלי לדעת איך זה נגמר: אם היא בכל זאת הגיעה לגוגל, מחזיר אותה. אחרת null.
        /// גוגל מחזירה בכל הודעה את המזהה ששלחנו איתה (14). אם הוא חסר: לפי הטקסט, מהזמן since (מיליוניות שנייה).
        /// </summary>
        public Dictionary<string, object> FindSent(string gid, string thread, string localId, string text, long since)
        {
            var m = Call("list_topics", WithHeader(Pb.M(8, Pb.GroupId(gid), 2, 30, 5, new object[] { 3, 4 }, 6, 1000, 7, 30, 11, 2)));
            bool reply = !string.IsNullOrEmpty(thread);
            foreach (var tp in Pb.A(m, 1))
            {
                var reps = Pb.A(tp, 7);
                for (int i = 0; i < reps.Length; i++)
                {
                    if (Pb.S(reps[i], 2, 1, 1) != SelfId) continue;
                    string own = Pb.S(reps[i], 14), says = Pb.S(reps[i], 10).Trim();
                    bool same = own.Length > 0 ? own == localId
                        : reply == i > 0 && Pb.L(reps[i], 3) >= since && says == text.Trim() && (says.Length > 0 || Pb.A(reps[i], 11).Length > 0);
                    if (same) return ParseMessage(gid, reps[i], i > 0, null);
                }
            }
            return null;
        }

        public Dictionary<string, object> Edit(string gid, string thread, string msgId, string text, List<object> annotations)
        {
            object ann = annotations != null && annotations.Count > 0 ? annotations.ToArray() : null;
            var m = Call("edit_message", WithHeader(Pb.M(1, Pb.MessageId(gid, string.IsNullOrEmpty(thread) ? msgId : thread, msgId), 2, text, 3, ann, 5, Pb.M(1, true))));
            return ParseMessage(gid, Pb.F(m, 1), !string.IsNullOrEmpty(thread) && thread != msgId, null);
        }

        // ---------------- הודעות מתוזמנות. גוגל שומרת אותן אצלה ושולחת בזמן, גם כשהמחשב כבוי

        // הודעה שעוד לא נשלחה: 1 מזהה {1 המזהה, שהלקוח קובע, 2 הצ'אט, 3 השרשור}, 4 טקסט, 5 עיצוב ואזכורים, 6 ציטוט,
        // 7 סוג (1 = מתוזמנת, 2 = טיוטה), 8 התזמון {1 מועד, 2 מצב, 3 למה לא נשלחה}. בבקשות האלה הכותרת היא שדה 1.
        // לקוח מהקוד של האתר (2026-12-28).
        static object[] UnsentId(string gid, string thread, string id) =>
            string.IsNullOrEmpty(thread) ? Pb.M(1, id, 2, Pb.GroupId(gid)) : Pb.M(1, id, 2, Pb.GroupId(gid), 3, thread);

        /// <summary>בקשה לתזמון חדש, או לשינוי של קיים. בשינוי בלי טקסט (null) משתנה רק המועד, ומה שמצורף להודעה נשאר.</summary>
        internal static object[] ScheduleBody(string gid, string thread, string id, string text, List<object> annotations, long atMs, bool change)
        {
            object ann = annotations != null && annotations.Count > 0 ? annotations.ToArray() : null;
            var when = Pb.M(1, new object[] { atMs / 1000 });
            var uid = UnsentId(gid, thread, id);
            if (!change) return Pb.M(1, Hdr(), 2, Pb.M(1, uid, 4, text, 5, ann, 7, 1, 8, when));
            // 3 = מה משתנה: {1 שדות פנימיים [{שדה, מה בתוכו}], 2 שדות שלמים}
            var inner = new object[] { Pb.M(1, 8, 2, Pb.M(2, new object[] { 1 })) };
            return text == null
                ? Pb.M(1, Hdr(), 2, Pb.M(1, uid, 8, when), 3, Pb.M(1, inner))
                : Pb.M(1, Hdr(), 2, Pb.M(1, uid, 4, text, 5, ann, 8, when), 3, Pb.M(1, inner, 2, new object[] { 4, 5 }));
        }

        public void Schedule(string gid, string thread, string id, string text, List<object> annotations, long atMs, bool change)
        {
            if (!change)
            {
                try { Call("create_unsent_message", ScheduleBody(gid, thread, id, text, annotations, atMs, false)); return; }
                // כבר תוזמנה, ורק התשובה הלכה לאיבוד: מעדכנים אותה, ולא יוצרים שנייה
                catch (GChatException e) when (e.Status == 409) { }
            }
            Call("update_unsent_message", ScheduleBody(gid, thread, id, text, annotations, atMs, true));
        }

        public void Unschedule(string gid, string thread, string id)
        {
            try { Call("delete_unsent_message", Pb.M(1, Hdr(), 2, UnsentId(gid, thread, id))); }
            catch (GChatException e) when (e.Status == 404 && !e.Filtered) { } // כבר לא קיימת: נשלחה, או בוטלה במקום אחר
        }

        /// <summary>ההודעות המתוזמנות של צ'אט, לפי הסדר שבו יישלחו.</summary>
        public List<Dictionary<string, object>> Scheduled(string gid)
        {
            var list = new List<Dictionary<string, object>>();
            string page = "";
            for (int i = 0; i < 5; i++)
            {
                // 2 = {5 גודל עמוד, 6 העמוד הבא}, 3 = {1 צ'אט, 3 סוג, 6 = גם מה שבשרשורים}
                var m = Call("list_unsent_messages", Pb.M(1, Hdr(), 2, page.Length > 0 ? Pb.M(5, 50, 6, page) : Pb.M(5, 50), 3, Pb.M(1, Pb.GroupId(gid), 3, 1, 6, true)));
                foreach (var u in Pb.A(m, 1)) if (ReadScheduled(gid, u) is { } d) list.Add(d);
                page = Pb.S(m, 3);
                if (page.Length == 0) break;
            }
            list.Sort((a, b) => ((long)a["at"]).CompareTo((long)b["at"]));
            return list;
        }

        internal Dictionary<string, object> ReadScheduled(string gid, object u)
        {
            string id = Pb.S(u, 1, 1);
            if (id.Length == 0 || Pb.L(u, 7) != 1 || Pb.GroupStr(Pb.F(Pb.F(u, 1), 2)) != gid) return null;
            // הטקסט, העיצוב והאזכורים בנויים כמו בהודעה רגילה
            var d = ParseMessage(gid, Pb.M(1, Pb.M(2, id), 10, Pb.S(u, 4), 11, Pb.F(u, 5)), false, null);
            var r = Json.New("id", id, "at", Pb.L(u, 8, 1, 1) * 1000, "text", Pb.S(u, 4));
            foreach (var k in new[] { "f", "mn" }) if (d != null && d.TryGetValue(k, out var v)) r[k] = v;
            string thread = Pb.S(u, 1, 3);
            if (thread.Length > 0) r["th"] = thread;
            // מצורף לה קובץ: את הטקסט משנים רק בגוגל, כדי לא למחוק אותו
            foreach (var an in Pb.A(u, 5)) if (Pb.F(an, 10) != null || Pb.F(an, 4) != null) r["more"] = true;
            if (Pb.L(u, 8, 3) > 0) r["bad"] = true;
            return r;
        }

        /// <summary>הצ'אט האישי הקיים עם משתמש (מחפש בכל רשימת הצ'אטים), או null.</summary>
        public ChatRow FindDm(string userId)
        {
            foreach (var r in World(400))
                if (r.Dm && r.Users.Count == 1 && r.Users[0] == userId) return r;
            return null;
        }

        public void Delete(string gid, string thread, string msgId)
        {
            Call("delete_message", WithHeader(Pb.M(1, Pb.MessageId(gid, string.IsNullOrEmpty(thread) ? msgId : thread, msgId))));
        }

        /// <summary>מעלה תמונה לגוגל צ'אט ומחזיר הערת צירוף (Annotation) לשליחה עם ההודעה.</summary>
        public object[] Upload(string gid, byte[] data, string name, string ctype) { return Upload(gid, data, name, ctype, 0, null); }

        /// <summary>voiceMs > 0: הודעה קולית — מוסיפים את המשך ואת גל הקול, כמו בהקלטה מגוגל צ'אט.</summary>
        public object[] Upload(string gid, byte[] data, string name, string ctype, long voiceMs, object[] wave)
        {
            string plain = gid.Substring(gid.IndexOf('/') + 1);
            string js = "(async()=>{const raw=Uint8Array.from(atob(" + Json.Ser(Convert.ToBase64String(data)) + "),c=>c.charCodeAt(0));" +
                "const r1=await fetch('/uploads?group_id=" + Uri.EscapeDataString(plain) + "&key=AIzaSyD7InnYR3VKdb4j2rMUEbTCIr2VyEazl6k" + AuthUser + "',{method:'POST',credentials:'include',headers:{" +
                "'x-goog-upload-protocol':'resumable','x-goog-upload-command':'start','x-goog-upload-content-length':String(raw.length)," +
                "'x-goog-upload-content-type':" + Json.Ser(ctype) + ",'x-goog-upload-file-name':" + Json.Ser(name) + "," +
                "'X-Framework-Xsrf-Token':((window.WIZ_global_data||{}).SMqcke||'')}});" +
                "const u=r1.headers.get('x-goog-upload-url');if(!u)return {s:r1.status,e:'start'};" +
                "const r2=await fetch(u,{method:'PUT',credentials:'include',headers:{'x-goog-upload-command':'upload, finalize','x-goog-upload-protocol':'resumable','x-goog-upload-offset':'0'},body:raw});" +
                "return {s:r2.status,t:await r2.text()};})()";
            var v = Json.Obj(cdp.Eval(js, 120000));
            if (v == null || Json.Long(v, "s") != 200) throw new GChatException((int)Json.Long(v, "s"), "העלאת התמונה נכשלה");
            var meta = Proto.ToPblite(Convert.FromBase64String(Json.Str(v, "t").Trim()));
            if (voiceMs > 0)
            {
                if (meta.Length < 18) Array.Resize(ref meta, 18);
                meta[17] = new object[] { new object[] { voiceMs / 1000, (voiceMs % 1000) * 1000000 }, wave ?? new object[0] };
            }
            // Annotation: 1 סוג (13 = קובץ שהועלה), 10 פרטי הקובץ, 20 = להציג
            return Pb.M(1, 13, 10, meta, 20, 1);
        }

        public void React(string gid, string thread, string msgId, string emoji, bool remove)
        {
            Call("update_reaction", WithHeader(Pb.M(1, Pb.MessageId(gid, string.IsNullOrEmpty(thread) ? msgId : thread, msgId), 2, Pb.M(1, emoji), 3, remove ? 2 : 1)));
        }

        public void MarkRead(string gid, long time)
        {
            Call("mark_group_readstate", WithHeader(Pb.M(1, Pb.GroupId(gid), 2, time)));
        }

        // מספרי השדות בבקשות שמכאן ועד GroupInfo: מהגדרת הפרוטוקול הפתוחה של purple-googlechat (googlechat.proto).

        /// <summary>מסתיר צ'אט מהרשימה בכל המכשירים, או מחזיר אותו. שום הודעה לא נמחקת.</summary>
        public void Hide(string gid, bool hide)
        {
            Call("hide_group", WithHeader(Pb.M(1, Pb.GroupId(gid), 2, hide)));
        }

        /// <summary>מי פעיל עכשיו, ומה הסטטוס שכתב. p: 1 = פעיל, d: 2 = לא להפריע.</summary>
        public List<object> Presence(List<string> ids)
        {
            var want = new List<object>();
            foreach (var id in ids) want.Add(new object[] { id });
            var m = Call("get_user_presence", WithHeader(Pb.M(1, want.ToArray(), 2, true, 3, true)));
            var list = new List<object>();
            foreach (var p in Pb.A(m, 1))
            {
                string id = Pb.S(p, 1, 1);
                if (id.Length > 0) list.Add(WithStatus(Json.New("u", id, "p", Pb.L(p, 2), "d", Pb.L(p, 3)), Pb.F(p, 5)));
            }
            return list;
        }

        /// <summary>מוסיף את הסטטוס שנכתב ביד: טקסט ואימוג'י, אם עוד לא פג.</summary>
        static Dictionary<string, object> WithStatus(Dictionary<string, object> d, object userStatus)
        {
            var c = Pb.F(userStatus, 6);
            long until = Pb.L(c, 3);
            if (c == null || until > 0 && until < DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() * 1000) return d;
            string text = Pb.S(c, 1), emoji = Pb.S(c, 4, 1);
            if (emoji.Length == 0) emoji = Pb.S(c, 2);
            if (text.Length > 0) d["st"] = text;
            if (emoji.Length > 0) d["se"] = emoji;
            return d;
        }

        /// <summary>הסטטוס של החשבון עצמו. sh: האם מראים לאחרים שהוא פעיל.</summary>
        public Dictionary<string, object> MyStatus()
        {
            var s = Pb.F(Call("get_self_user_status", WithHeader(new object[0])), 1);
            return WithStatus(Json.New("d", Pb.L(s, 2, 1), "du", Pb.L(s, 2, 2), "sh", Pb.B(s, 5)), s);
        }

        /// <summary>mode: ‏auto, ‏dnd (לזמן שנבחר) או away.</summary>
        public void SetAvailability(string mode, long minutes)
        {
            Call("set_presence_shared", WithHeader(Pb.M(1, mode != "away")));
            bool dnd = mode == "dnd";
            Call("set_dnd_duration", WithHeader(Pb.M(1, dnd ? Math.Max(1, minutes) * 60_000_000L : 0L, 2, dnd ? 2 : 1)));
        }

        /// <summary>סטטוס כתוב, לזמן שנבחר. בלי טקסט ובלי אימוג'י: מוחק את הקיים.</summary>
        public void SetCustomStatus(string text, string emoji, long minutes)
        {
            object[] body = text.Length == 0 && emoji.Length == 0
                ? Pb.M(3, 0L)
                : Pb.M(1, Pb.M(1, text, 4, Pb.M(1, emoji)), 3, Math.Max(1, minutes) * 60_000_000L);
            Call("set_custom_status", WithHeader(body));
        }

        /// <summary>צ'אט אישי לפי כתובת מייל: חדש, או הקיים אם כבר יש כזה.</summary>
        public ChatRow CreateDm(string email)
        {
            // 3 = ההיסטוריה נשמרת, 7 = את מי מזמינים
            var m = Call("create_dm", WithHeader(Pb.M(3, Pb.M(1, 1), 7, new object[] { Pb.M(2, email) })));
            string gid = Pb.GroupStr(Pb.P(m, 1, 1));
            if (gid.Length == 0) throw new GChatException(0, "גוגל צ'אט לא פתח את הצ'אט");
            var row = new ChatRow { Gid = gid, Dm = true, Sort = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() * 1000 };
            row.LastRead = row.Sort;
            foreach (var x in Pb.A(m, 4))
            {
                string id = Pb.S(x, 1, 1, 1, 1);
                if (id.Length > 0 && id != SelfId && !row.Users.Contains(id)) row.Users.Add(id);
            }
            if (row.Users.Count == 0) row.Name = email;
            return row;
        }

        /// <summary>החברים בצ'אט: המזהים שלהם.</summary>
        public List<string> Members(string gid)
        {
            // 4 = מה לצרף: 0 הוא רשימת החברים
            var m = Call("get_group", WithHeader(Pb.M(1, Pb.GroupId(gid), 4, new object[] { 0 }, 5, true)));
            var ids = new List<string>();
            foreach (var x in Pb.A(m, 4)) { string id = Pb.S(x, 1, 1, 1, 1); if (id.Length > 0 && !ids.Contains(id)) ids.Add(id); }
            foreach (var x in Pb.A(m, 7)) { string id = Pb.S(x, 1, 1); if (id.Length > 0 && !ids.Contains(id)) ids.Add(id); }
            return ids;
        }

        /// <summary>פרטי מרחב: שם, אימוג'י, תיאור וכללים (מה שמופיע ב"פרטי המרחב" בגוגל צ'אט).</summary>
        public Dictionary<string, object> GroupInfo(string gid)
        {
            var m = Call("get_group", WithHeader(Pb.M(1, Pb.GroupId(gid))));
            var g = Pb.F(m, 1);
            if (g == null) throw new GChatException(0, "לא התקבלו פרטי המרחב");
            // 2 שם, 30 אימוג'י, 37 = [תיאור, כללים]
            return Json.New("n", Pb.S(g, 2), "em", Pb.S(g, 30, 1, 1), "d", Pb.S(g, 37, 1), "r", Pb.S(g, 37, 2));
        }

        /// <summary>מוריד קובץ מתוך הדף (עם העוגיות של החשבון) ומחזיר את הבתים.</summary>
        public byte[] Fetch(string url)
        {
            string js = "(async()=>{const r=await fetch(" + Json.Ser(url) + ",{credentials:'include'});" +
                "if(!r.ok)return {s:r.status,f:r.status==418||/netfree/i.test(await r.text().catch(()=>''))};" +
                "const b=await r.blob();const d=await new Promise((ok,no)=>{const f=new FileReader();f.onload=()=>ok(f.result);f.onerror=no;f.readAsDataURL(b);});" +
                "return {s:200,d:d};})()";
            var v = Json.Obj(cdp.Eval(js, 60000));
            if (Json.Bool(v, "f", false)) throw new GChatException((int)Json.Long(v, "s"), "חסום בנטפרי", true);
            if (v == null || Json.Long(v, "s") != 200) throw new GChatException((int)Json.Long(v, "s"), "ההורדה נכשלה");
            string data = Json.Str(v, "d");
            int comma = data.IndexOf(',');
            return Convert.FromBase64String(comma >= 0 ? data.Substring(comma + 1) : data);
        }

        /// <summary>קובץ קול (או כל קובץ) כמו שהוא, בלי שינוי גודל.</summary>
        public byte[] Download(string token, string ctype)
        {
            var ms = new MemoryStream();
            DownloadTo(token, ctype, ms, 30L * 1024 * 1024);
            return ms.ToArray();
        }

        /// <summary>מוריד קובץ מצורף לתוך out (עד max בתים). סרטונים נשמרים כך ישר לקובץ.</summary>
        public void DownloadTo(string token, string ctype, Stream output, long max)
        {
            // הקישור מפנה לשרת קבצים אחר, ומהדף עצמו הדפדפן חוסם את הקריאה (CORS).
            // לכן מורידים דרך הדפדפן עצמו (עם העוגיות של החשבון), בחלקים.
            string url = "https://chat.google.com/api/get_attachment_url?url_type=DOWNLOAD_URL&content_type=" + Uri.EscapeDataString(ctype) +
                "&attachment_token=" + Uri.EscapeDataString(token) + AuthUser;
            var tree = Json.Obj(cdp.Send("Page.getFrameTree", null, 8000)["frameTree"]);
            string frameId = Json.Str(Json.Obj(tree["frame"]), "id");
            var r = cdp.Send("Network.loadNetworkResource", Json.New("frameId", frameId, "url", url,
                "options", Json.New("disableCache", true, "includeCredentials", true)), 60000);
            var res = Json.Obj(r.ContainsKey("resource") ? r["resource"] : null);
            if (res == null || !Json.Bool(res, "success", false)) throw new GChatException((int)Json.Long(res, "httpStatusCode"), "ההורדה נכשלה");
            string h = Json.Str(res, "stream");
            long total = 0;
            try
            {
                while (total < max)
                {
                    var c = cdp.Send("IO.read", Json.New("handle", h, "size", 1048576), 30000);
                    string data = Json.Str(c, "data");
                    byte[] b = Json.Bool(c, "base64Encoded", false) ? Convert.FromBase64String(data) : Encoding.GetEncoding(28591).GetBytes(data);
                    output.Write(b, 0, b.Length);
                    total += b.Length;
                    if (Json.Bool(c, "eof", false)) return;
                }
                throw new GChatException(0, "הקובץ גדול מדי");
            }
            finally { try { cdp.Send("IO.close", Json.New("handle", h), 5000); } catch { } }
        }

        public byte[] Attachment(string token, string ctype)
        {
            return Fetch("/api/get_attachment_url?url_type=FIFE_URL&content_type=" + Uri.EscapeDataString(ctype) +
                "&attachment_token=" + Uri.EscapeDataString(token) + "&sz=w1080" + AuthUser);
        }
    }
}
