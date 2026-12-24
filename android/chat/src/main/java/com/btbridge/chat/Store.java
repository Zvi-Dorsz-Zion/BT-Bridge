// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;
import com.btbridge.chat.Model.User;

/** כל הנתונים שבנגן: צ'אטים, משתמשים והודעות. נשמרים בקבצים ומתעדכנים מהמחשב. */
final class Store {
    interface Listener { void changed(String gid); }

    private static Store inst;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    final Map<String, Chat> chats = new HashMap<>();
    final Map<String, User> users = new HashMap<>();
    private final Map<String, List<Msg>> msgs = new HashMap<>();
    private final Set<String> dirtyMsgs = new HashSet<>();
    private boolean dirtyChats;
    static volatile Listener listener;
    static volatile boolean googleOk;
    static volatile String googleMsg = "";
    private static final int KEEP = 400;

    static synchronized Store get(Context c) {
        if (inst == null) {
            inst = new Store(c.getApplicationContext());
            inst.load();
        }
        return inst;
    }

    private Store(Context c) { app = c; }

    // ---------------------------------------------------------------- שמירה

    private File chatsFile() { return new File(app.getFilesDir(), "chats.json"); }

    private File msgsFile(String gid) {
        File d = new File(app.getFilesDir(), "msgs");
        d.mkdirs();
        return new File(d, gid.replace('/', '_').replace('|', '~') + ".json");
    }

    private static String read(File f) {
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
            return new String(b, 0, n, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(File f, String s) {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(s.getBytes("UTF-8"));
            out.getFD().sync();
        } catch (Exception e) {
            return;
        }
        tmp.renameTo(f);
    }

    private synchronized void load() {
        String s = read(chatsFile());
        if (s == null) return;
        try {
            JSONObject o = new JSONObject(s);
            JSONArray c = o.optJSONArray("chats");
            if (c != null) for (int i = 0; i < c.length(); i++) {
                Chat ch = Chat.from(c.getJSONObject(i));
                if (ch.gid.indexOf('|') < 0) continue;   // מגרסה ישנה (בלי חשבון) — ייטען מחדש מהמחשב
                chats.put(ch.gid, ch);
            }
            JSONArray u = o.optJSONArray("users");
            if (u != null) for (int i = 0; i < u.length(); i++) {
                User us = User.from(u.getJSONObject(i));
                users.put(us.id, us);
            }
        } catch (Exception ignored) { }
    }

    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            new Thread(Store.this::saveNow, "store-save").start();
        }
    };

    private void scheduleSave() {
        main.removeCallbacks(saver);
        main.postDelayed(saver, 1500);
    }

    synchronized void saveNow() {
        try {
            if (dirtyChats) {
                JSONObject o = new JSONObject();
                JSONArray c = new JSONArray();
                for (Chat ch : chats.values()) c.put(ch.toJson());
                JSONArray u = new JSONArray();
                for (User us : users.values()) u.put(us.toJson());
                o.put("chats", c).put("users", u);
                write(chatsFile(), o.toString());
                dirtyChats = false;
            }
            for (String gid : dirtyMsgs) {
                List<Msg> l = msgs.get(gid);
                if (l == null) continue;
                JSONArray a = new JSONArray();
                for (Msg m : l) a.put(m.toJson());
                write(msgsFile(gid), a.toString());
            }
            dirtyMsgs.clear();
        } catch (Exception ignored) { }
    }

    private void changed(String gid) {
        main.post(() -> {
            Listener l = listener;
            if (l != null) l.changed(gid);
        });
    }

    // ---------------------------------------------------------------- צ'אטים ומשתמשים

    /** עדכון רשימת הצ'אטים מהמחשב. מחזיר צ'אטים שסומנו כנקראים (כדי לנקות התראות). */
    synchronized List<String> updateChats(JSONArray items) {
        List<String> read = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String gid = o.optString("g");
            if (gid.length() == 0) continue;
            Chat c = chats.get(gid);
            if (c == null) { c = new Chat(); c.gid = gid; chats.put(gid, c); }
            long before = c.lastRead;
            c.apply(o);
            if (c.lastRead > before || c.unread == 0) read.add(gid);
        }
        dirtyChats = true;
        scheduleSave();
        changed(null);
        return read;
    }

    synchronized void updateUsers(JSONArray items) {
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            User u = User.from(o);
            if (u.id.length() == 0) continue;
            users.put(u.id, u);
        }
        dirtyChats = true;
        scheduleSave();
        changed(null);
    }

    synchronized String userName(String id) {
        User u = users.get(id);
        return u != null && u.name.length() > 0 ? u.name : "";
    }

    synchronized String userMail(String id) {
        User u = users.get(id);
        return u != null ? u.mail : "";
    }

    synchronized List<User> people() { return new ArrayList<>(users.values()); }

    synchronized String userAvatar(String id) {
        User u = users.get(id);
        return u != null ? u.av : "";
    }

    synchronized String title(Chat c) {
        if (c.name.length() > 0) return c.name;
        StringBuilder sb = new StringBuilder();
        for (String u : c.users) {
            String n = userName(u);
            if (n.length() == 0) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(c.users.length > 1 ? n.split(" ")[0] : n);
        }
        return sb.length() > 0 ? sb.toString() : (c.dm ? "צ'אט" : "מרחב");
    }

    /** תמונת הצ'אט: של המרחב, או של האדם בשיחה אישית. */
    synchronized String chatAvatar(Chat c) {
        if (c.av.length() > 0) return c.av;
        if (c.users.length == 1) return userAvatar(c.users[0]);
        return "";
    }

    synchronized Chat chat(String gid) { return chats.get(gid); }

    synchronized List<Chat> chatList() {
        List<Chat> l = new ArrayList<>(chats.values());
        // הנעוצים קודם, ובכל חלק לפי הזמן
        final Set<String> top = new HashSet<>();
        for (Chat c : l) if (Prefs.pinned(app, c)) top.add(c.gid);
        Collections.sort(l, (a, b) -> {
            boolean pa = top.contains(a.gid), pb = top.contains(b.gid);
            return pa != pb ? (pa ? -1 : 1) : Long.compare(b.lastTime(), a.lastTime());
        });
        return l;
    }

    // ---------------------------------------------------------------- מי קרא, צ'אט חסום, הסתרה וסימון

    /** מי פעיל עכשיו: משתמש ← {p, d, st, se}. רק בזיכרון, ונמחק כשאין חיבור. */
    static final Map<String, JSONObject> presence = new java.util.concurrent.ConcurrentHashMap<>();

    /** 0 = לא ידוע או לא פעיל, 1 = פעיל, 2 = לא להפריע. */
    static int presenceOf(String user) {
        JSONObject o = presence.get(user);
        return o == null ? 0 : o.optInt("d") == 2 ? 2 : o.optInt("p") == 1 ? 1 : 0;
    }

    void setPresence(JSONArray items) {
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null) presence.put(o.optString("u"), o);
        }
        changed(null);
    }

    synchronized void setReaders(String gid, JSONArray r) {
        Chat c = chats.get(gid);
        if (c == null || r == null || c.readers != null && c.readers.toString().equals(r.toString())) return;
        c.readers = r;
        dirtyChats = true;
        scheduleSave();
        changed(gid);
    }

    synchronized void setBlocked(String gid) {
        Chat c = chats.get(gid);
        if (c == null || c.blocked) return;
        c.blocked = true;
        dirtyChats = true;
        scheduleSave();
        changed(null);
        changed(gid);
    }

    /** הצ'אט הוסתר: יורד מהרשימה כאן. הוא חוזר לבד כשהמחשב שולח אותו שוב. */
    synchronized void removeChat(String gid) {
        chats.remove(gid);
        msgs.remove(gid);
        dirtyMsgs.remove(gid);
        msgsFile(gid).delete();
        dirtyChats = true;
        scheduleSave();
        changed(null);
    }

    /** לא נקרא, מהזמן הזה והלאה. */
    synchronized void markUnreadLocal(String gid, long from) {
        Chat c = chats.get(gid);
        if (c == null) return;
        c.marked = true;
        c.lastRead = Math.min(c.lastRead, from - 1);
        c.readSent = c.lastRead;
        dirtyChats = true;
        scheduleSave();
        changed(null);
    }

    static final int FIND_TEXT = 0, FIND_MENTIONS = 1, FIND_FILES = 2;

    /** חיפוש בהודעות ששמורות בטלפון, החדשות קודם. gid ריק = בכל הצ'אטים של החשבון. */
    synchronized List<Msg> find(String acc, String gid, String text, int what) {
        List<Msg> out = new ArrayList<>();
        String q = text.trim().toLowerCase(java.util.Locale.ROOT);
        if (what == FIND_TEXT && q.length() == 0) return out;
        for (Chat c : new ArrayList<>(chats.values())) {
            if (gid.length() > 0 ? !c.gid.equals(gid) : acc.length() > 0 && !acc.equals(c.acc())) continue;
            for (Msg m : messages(c.gid)) {
                if (m.del || m.sys || m.id.length() == 0) continue;
                boolean yes;
                if (what == FIND_MENTIONS) yes = !m.me && m.mentions(c.acc());
                else if (what == FIND_FILES) yes = m.images() + m.files() > 0;
                else {
                    yes = m.text.toLowerCase(java.util.Locale.ROOT).contains(q);
                    for (int i = 0; !yes && i < m.files(); i++) yes = m.fs.optJSONObject(i).optString("n").toLowerCase(java.util.Locale.ROOT).contains(q);
                }
                if (yes) out.add(m);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.time, a.time));
        return out.size() > 300 ? new ArrayList<>(out.subList(0, 300)) : out;
    }

    // ---------------------------------------------------------------- הודעות שמחכות לחיבור

    synchronized void state(Msg m, int state, String err) {
        m.state = state;
        m.err = err;
        dirtyMsgs.add(m.gid);
        count(m.gid);
        scheduleSave();
        changed(m.gid);
    }

    /** מצב חדש, רק אם ההודעה עוד במצב from. כך שליחה לא יוצאת פעמיים, ומה שכבר יצא לא נערך ולא מתבטל. */
    synchronized boolean move(Msg m, int from, int to) {
        if (m.state != from || !messages(m.gid).contains(m)) return false;
        state(m, to, "");
        return true;
    }

    /** כמה הודעות בצ'אט מחכות, וכמה לא נשלחו. מוצג ברשימה, גם לפני שההודעות עצמן נקראו מהזיכרון. */
    private void count(String gid) {
        Chat c = chats.get(gid);
        List<Msg> l = msgs.get(gid);
        if (c == null || l == null) return;
        int w = 0, f = 0;
        for (Msg m : l) if (m.waits()) w++; else if (m.state == Msg.FAILED) f++;
        if (w == c.waiting && f == c.failed) return;
        c.waiting = w;
        c.failed = f;
        dirtyChats = true;
    }

    /** ההודעה האחרונה בצ'אט שעוד לא נשלחה, או null. */
    synchronized Msg unsent(String gid, boolean failed) {
        List<Msg> l = messages(gid);
        for (int i = l.size() - 1; i >= 0; i--) if (failed ? l.get(i).state == Msg.FAILED : l.get(i).waits()) return l.get(i);
        return null;
    }

    /** כמה הודעות מחכות לשליחה בכל הצ'אטים. */
    synchronized int waitingAll() {
        int n = 0;
        for (Chat c : chats.values()) n += c.waiting;
        return n;
    }

    /** מה שמחכה, לפי הסדר שבו נכתב. */
    synchronized List<Msg> queued() {
        List<Msg> l = new ArrayList<>();
        for (String gid : new ArrayList<>(chats.keySet())) for (Msg m : messages(gid)) if (m.state == Msg.QUEUED) l.add(m);
        Collections.sort(l, (a, b) -> Long.compare(a.time, b.time));
        return l;
    }

    /** הצ'אטים של חשבון אחד. */
    synchronized List<Chat> chatList(String acc) {
        List<Chat> l = new ArrayList<>();
        for (Chat c : chatList()) if (acc == null || acc.length() == 0 || acc.equals(c.acc())) l.add(c);
        return l;
    }

    // ---------------------------------------------------------------- חשבונות

    /** החשבונות שהמחשב מחובר אליהם: [{k, n, e, av, ok}]. */
    static JSONArray accounts(Context c) {
        try { return new JSONArray(c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("accounts", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    static void setAccounts(Context c, JSONArray a) {
        c.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putString("accounts", a.toString()).apply();
    }

    /** החשבון שמוצג עכשיו (אם לא נבחר או כבר לא קיים — הראשון). */
    static String current(Context c) {
        String cur = c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("account", "");
        JSONArray a = accounts(c);
        String first = "";
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String k = o.optString("k");
            if (first.length() == 0) first = k;
            if (k.equals(cur)) return cur;
        }
        return first.length() > 0 ? first : cur;
    }

    static void setCurrent(Context c, String k) {
        c.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putString("account", k).apply();
    }

    static JSONObject account(Context c, String k) {
        JSONArray a = accounts(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optString("k").equals(k)) return o;
        }
        return null;
    }

    /** כמה צ'אטים לא נקראו בחשבון (בלי מושתקים). */
    synchronized int unreadCount(String acc) {
        int n = 0;
        for (Chat ch : chats.values()) if (acc.equals(ch.acc()) && ch.hasUnread() && !Prefs.muted(app, ch.gid)) n++;
        return n;
    }

    /** הודעה ערוכה / שנמחקה (מהמחשב). */
    synchronized void replaceMsg(String gid, JSONObject msg) {
        Msg m = Msg.from(msg);
        m.gid = gid;
        List<Msg> l = messages(gid);
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(m.id)) { l.set(i, m); break; }
        dirtyMsgs.add(gid);
        scheduleSave();
        changed(gid);
    }

    synchronized void markDeleted(String gid, String id) {
        for (Msg m : messages(gid)) if (m.id.equals(id)) wipe(m);
        Chat c = chats.get(gid);
        if (c != null && c.snippet != null && c.snippet.id.equals(id)) { c.snippet.del = true; c.snippet.text = ""; dirtyChats = true; }
        dirtyMsgs.add(gid);
        scheduleSave();
        changed(gid);
    }

    /** הודעה שנמחקה: נשאר רק הסימון "ההודעה נמחקה". גם התמונות, הקול והסרטון שלה נמחקים מהמטמון (לא מה"שמורים"). */
    private void wipe(Msg m) {
        if (m.id.length() > 0) {
            for (int i = 0; i < Math.max(m.images(), 1); i++) {
                Pics.imageFile(app, m.id, i).delete();
                Vid.forget(app, m.id, i);
            }
            int na = m.au == null ? 0 : m.au.length();
            for (int i = 0; i < na; i++) Pics.audioFile(app, m.id, i).delete();
            for (int i = 0; i < m.files(); i++) {
                Vid.forget(app, m.id, FileCard.BASE + i);
                FileCard.file(app, m, i).delete();
            }
        }
        m.del = true; m.text = ""; m.a = null; m.au = null; m.fs = null; m.mn = null; m.r = null; m.f = null; m.q = null; m.note = ""; m.rc = 0; m.rp = null;
    }

    /** פרטי המרחב (תיאור וכללים) שהגיעו מהמחשב. */
    synchronized void setInfo(String gid, JSONObject o) {
        Chat c = chats.get(gid);
        if (c == null) return;
        c.desc = o.optString("d");
        c.rules = o.optString("r");
        if (o.optString("em").length() > 0) c.em = o.optString("em");
        dirtyChats = true;
        scheduleSave();
        changed(null);
    }

    synchronized void touched(String gid) {
        dirtyMsgs.add(gid);
        scheduleSave();
        changed(gid);
    }

    synchronized void setNotified(String gid, long t) {
        Chat c = chats.get(gid);
        if (c != null && t > c.notified) { c.notified = t; dirtyChats = true; scheduleSave(); }
    }

    /** סימון מקומי כנקרא (ההודעה לגוגל נשלחת בנפרד). */
    synchronized void markReadLocal(String gid, long t) {
        Chat c = chats.get(gid);
        if (c == null) return;
        c.lastRead = Math.max(c.lastRead, t);
        c.unread = 0;
        c.marked = false;
        c.readSent = Math.max(c.readSent, t);
        dirtyChats = true;
        scheduleSave();
        changed(null);
    }

    /** הזמן האחרון שידוע לנגן לכל צ'אט — המחשב שולח רק מה שחסר. */
    synchronized JSONObject known() {
        JSONObject o = new JSONObject();
        for (Chat c : chats.values()) {
            long t = 0;
            List<Msg> l = messages(c.gid);
            for (Msg m : l) if (m.state == Msg.OK && m.time > t) t = m.time;
            if (t == 0 && c.notified > 0) t = c.notified;
            if (t > 0) try { o.put(c.gid, t); } catch (Exception ignored) { }
        }
        return o;
    }

    // ---------------------------------------------------------------- הודעות

    synchronized List<Msg> messages(String gid) {
        List<Msg> l = msgs.get(gid);
        if (l != null) return l;
        l = new ArrayList<>();
        String s = read(msgsFile(gid));
        if (s != null) {
            try {
                JSONArray a = new JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    Msg m = Msg.from(a.getJSONObject(i));
                    // האפליקציה נסגרה באמצע השליחה
                    if (m.state == Msg.SENDING) m.state = !m.safe ? Msg.FAILED : Prefs.autoSend(app) ? Msg.QUEUED : Msg.HELD;
                    l.add(m);
                }
            } catch (Exception ignored) { }
        }
        msgs.put(gid, l);
        count(gid);
        return l;
    }

    /** עותק של ההודעות (בטוח לשימוש בממשק). */
    synchronized List<Msg> snapshot(String gid) {
        return new ArrayList<>(messages(gid));
    }

    /**
     * הודעות שנמחקו בגוגל צ'אט: המחשב שולח את הנושאים האחרונים (הכי פעילים) בצ'אט.
     * הודעה ששמורה בנגן, שנמצאת בטווח הזמן שהתשובה מכסה ולא הגיעה בה — נמחקה.
     *
     * הטווח: הנושאים מגיעים לפי זמן הפעילות האחרון שלהם, ולכן כל נושא שזמן הפעילות שלו מאוחר
     * מהנושא הכי "ישן" שבתשובה חייב להופיע בה. הודעה ראשית שנכתבה אחרי הזמן הזה — הנושא שלה פעיל
     * לפחות מאז, ולכן הייתה אמורה להגיע. תשובות בשרשור: לפי התשובה הכי מוקדמת שהגיעה באותו שרשור.
     */
    private int prune(List<Msg> l, JSONArray items) {
        Map<String, Long> topicLast = new HashMap<>();     // זמן הפעילות האחרון בכל נושא שבתשובה
        Map<String, Long> firstReply = new HashMap<>();    // התשובה הכי מוקדמת שהגיעה בכל שרשור
        Set<String> heads = new HashSet<>(), ids = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id"), th = o.optString("th");
            if (id.length() == 0) continue;
            ids.add(id);
            String topic = th.length() > 0 ? th : id;
            long t = Math.max(o.optLong("time"), o.optLong("rl"));
            Long prev = topicLast.get(topic);
            if (prev == null || t > prev) topicLast.put(topic, t);
            if (o.optBoolean("in")) {
                Long f = firstReply.get(topic);
                if (f == null || o.optLong("time") < f) firstReply.put(topic, o.optLong("time"));
            } else heads.add(topic);
        }
        if (topicLast.isEmpty()) return 0;
        long since = Long.MAX_VALUE;
        for (long t : topicLast.values()) since = Math.min(since, t);
        int n = 0;
        for (Msg x : l) {
            if (x.id.length() == 0 || x.del || x.state != Msg.OK || ids.contains(x.id)) continue;
            String topic = x.th.length() > 0 ? x.th : x.id;
            boolean gone;
            if (!x.in) gone = x.time >= since;
            else if (!heads.contains(topic)) gone = false;                       // השרשור לא בתשובה — אי אפשר לדעת
            else {
                Long f = firstReply.get(topic);
                gone = f == null ? true : x.time >= f;                         // השרשור הגיע בלי תשובות בכלל: כולן נמחקו
            }
            if (gone) { wipe(x); n++; }
        }
        return n;
    }

    /**
     * מיזוג הודעות מהמחשב. מחזיר את ההודעות שלא היו קודם (לצורך התראות).
     * older=false: התשובה מכסה את ההודעות האחרונות, ולכן גם מזהים הודעות שנמחקו בגוגל צ'אט.
     */
    synchronized List<Msg> merge(String gid, JSONArray items, boolean older, boolean noMoreOlder) {
        List<Msg> l = messages(gid);
        if (!older) prune(l, items);
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < l.size(); i++) idx.put(l.get(i).key(), i);
        List<Msg> added = new ArrayList<>();
        Chat c = chats.get(gid);
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            Msg m = Msg.from(o);
            m.gid = gid;
            if (m.id.length() == 0) continue;
            Integer at = idx.get(m.key());
            if (at != null) {
                if (l.get(at).lid.length() > 0) adoptLocalImage(l.get(at), m);   // נשלחה מכאן, ועד עכשיו ידענו רק את המזהה שלה
                l.set(at, m);
                continue;
            }
            // הודעה שנשלחה מהנגן חוזרת מגוגל: מחליפה את ההודעה הממתינה
            if (m.me) {
                boolean replaced = false;
                for (int j = l.size() - 1; j >= 0 && j >= l.size() - 30; j--) {
                    Msg p = l.get(j);
                    if (p.id.length() == 0 && !p.waits() && p.text.equals(m.text) && (p.fs == null) == (m.fs == null) && (p.local.length() == 0) == (m.images() == 0)) {
                        adoptLocalImage(p, m);
                        l.set(j, m); idx.put(m.key(), j); replaced = true; break;
                    }
                }
                if (replaced) continue;
            }
            l.add(m);
            idx.put(m.key(), l.size() - 1);
            added.add(m);
        }
        Collections.sort(l, (a, b) -> {
            boolean pa = a.id.length() == 0, pb = b.id.length() == 0;
            if (pa != pb) return pa ? 1 : -1;   // ממתינות בסוף
            return Long.compare(a.time, b.time);
        });
        while (l.size() > KEEP) l.remove(0);
        if (c != null) {
            c.blocked = false;   // ההודעות הגיעו, אז הוא נפתח
            if (older && noMoreOlder) c.noMore = true;
            for (int i = l.size() - 1; i >= 0; i--) {
                Msg last = l.get(i);
                if (last.id.length() == 0 || last.in) continue;
                if (c.snippet == null || last.time >= c.snippet.time) c.snippet = last;
                break;
            }
            dirtyChats = true;
        }
        dirtyMsgs.add(gid);
        scheduleSave();
        changed(gid);
        return added;
    }

    /** תמונה שנשלחה מהנגן: הקובץ המקומי הופך לתמונה של ההודעה האמיתית (בלי להוריד אותה שוב). */
    private void adoptLocalImage(Msg pending, Msg real) {
        if (real.id.length() == 0) return;
        // הודעה קולית שהוקלטה בנגן: הקובץ עובר למטמון של ההודעה האמיתית
        if (pending.au != null && pending.au.length() > 0) {
            String lp = pending.au.optJSONObject(0) != null ? pending.au.optJSONObject(0).optString("local") : "";
            File src = new File(lp), dst = Pics.audioFile(app, real.id, 0);
            if (lp.length() > 0 && src.exists() && !dst.exists()) src.renameTo(dst);
        }
        // קובץ שנשלח מכאן: הוא כבר בטלפון, ואין צורך להוריד אותו. תמונה שנשלחה כקובץ חוזרת כתמונה
        if (pending.files() > 0) {
            File from = new File(pending.fs.optJSONObject(0).optString("local"));
            File to = real.files() > 0 ? FileCard.file(app, real, 0) : real.images() > 0 && !real.isVideo(0) ? Pics.imageFile(app, real.id, 0) : null;
            if (to == null || to.exists() || !from.renameTo(to)) from.delete();
        }
        if (pending.local.length() == 0) return;
        File src = new File(pending.local);
        File dst = Pics.imageFile(app, real.id, 0);
        if (src.exists() && !dst.exists()) src.renameTo(dst);
    }

    synchronized Msg addPending(String gid, String text, String th) {
        Msg m = new Msg();
        m.gid = gid;
        m.text = text;
        m.th = th == null ? "" : th;
        m.in = th != null && th.length() > 0;
        m.me = true;
        m.time = System.currentTimeMillis() * 1000;
        m.lid = Long.toHexString(System.nanoTime()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
        m.state = Msg.SENDING;
        messages(gid).add(m);
        dirtyMsgs.add(gid);
        changed(gid);
        return m;
    }

    /** תשובה מהמחשב על שליחה. id: המזהה בגוגל, גם כשאין את ההודעה עצמה (היא נשלחה כבר קודם, והתשובה הלכה לאיבוד). */
    synchronized void sent(String gid, String lid, boolean ok, JSONObject msg, String id, String err) {
        List<Msg> l = messages(gid);
        for (int i = 0; i < l.size(); i++) {
            Msg p = l.get(i);
            if (!lid.equals(p.lid)) continue;
            if (ok && msg != null) {
                Msg m = Msg.from(msg);
                m.gid = gid;
                adoptLocalImage(p, m);
                boolean dup = false;
                for (Msg x : l) if (x != p && x.id.equals(m.id)) dup = true;
                if (dup) l.remove(i); else l.set(i, m);
                Chat c = chats.get(gid);
                if (c != null && !m.in) { c.snippet = m; c.sort = Math.max(c.sort, m.time); c.lastRead = Math.max(c.lastRead, m.time); dirtyChats = true; }
            } else if (ok) {
                // נשלח, אבל בלי פרטים: נשאר במקום (בצבע הרגיל) עד שההודעה האמיתית תגיע מגוגל
                p.state = Msg.OK;
                if (id.length() > 0) {
                    boolean here = false;
                    for (Msg x : l) if (x != p && x.id.equals(id)) { here = true; adoptLocalImage(p, x); }
                    if (here) l.remove(i); else p.id = id;
                }
            } else {
                p.state = Msg.FAILED;
                p.err = err == null ? "" : err;
            }
            break;
        }
        dirtyMsgs.add(gid);
        count(gid);
        scheduleSave();
        changed(gid);
    }

    synchronized Msg findPending(String gid, String lid) {
        for (Msg m : messages(gid)) if (lid.equals(m.lid)) return m;
        return null;
    }

    synchronized void removeMsg(String gid, Msg m) {
        messages(gid).remove(m);
        dirtyMsgs.add(gid);
        count(gid);
        scheduleSave();
        changed(gid);
    }

    /**
     * הודעה שאין לה תשובה מהמחשב (החיבור נפל באמצע). מחשב שיודע לא לשלוח פעמיים: היא תישלח שוב לבד. מחשב ישן: מסומנת כנכשלה,
     * כי אולי היא כבר נשלחה.
     */
    synchronized void failSending(String why) {
        for (Map.Entry<String, List<Msg>> e : msgs.entrySet()) {
            boolean any = false;
            for (Msg m : e.getValue()) if (m.state == Msg.SENDING) {
                m.state = !m.safe ? Msg.FAILED : Prefs.autoSend(app) ? Msg.QUEUED : Msg.HELD;
                m.err = m.safe ? "" : why;
                any = true;
            }
            if (any) { dirtyMsgs.add(e.getKey()); count(e.getKey()); changed(e.getKey()); }
        }
        scheduleSave();
    }

    /** מחיקת כל ההודעות השמורות (ההגדרות נשארות). */
    /** הסרת צ'אטים של חשבונות שהוסרו מהמחשב. */
    synchronized void keepAccounts(java.util.Set<String> keys) {
        if (keys.isEmpty()) return;
        boolean any = false;
        java.util.Iterator<Map.Entry<String, Chat>> it = chats.entrySet().iterator();
        while (it.hasNext()) {
            Chat c = it.next().getValue();
            if (!keys.contains(c.acc())) { it.remove(); msgs.remove(c.gid); msgsFile(c.gid).delete(); any = true; }
        }
        if (any) { dirtyChats = true; scheduleSave(); changed(null); }
    }

    synchronized void clearAll() {
        msgs.clear();
        chats.clear();
        users.clear();
        dirtyChats = true;
        File d = new File(app.getFilesDir(), "msgs");
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        saveNow();
        changed(null);
    }
}
