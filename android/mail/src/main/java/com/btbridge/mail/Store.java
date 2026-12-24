package com.btbridge.mail;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * הדואר ששמור בטלפון: שורות הרשימות, ההודעות שנפתחו, הדואר היוצא, ופעולות שמחכות למחשב.
 * מבנה השורות וההודעות כמו שהמחשב שולח אותן (PROTOCOL.md, סעיף 13).
 */
final class Store {
    interface Listener { void onMailChanged(); }

    /** רשימה של תיבה אחת. */
    static final class Box {
        final List<String> ids = new ArrayList<>();
        /** יש עוד במחשב אחרי האחרונה. */
        boolean more = true;
        /** מתי הגיעה מהמחשב. 0 = עוד לא, בהפעלה הזו. */
        long at;
    }

    static final class Account {
        final String key;
        String name = "";
        int index;
        final Map<String, JSONObject> rows = new HashMap<>();
        final Map<String, Box> boxes = new LinkedHashMap<>();
        final List<String[]> labels = new ArrayList<>();
        final Set<String> tabs = new LinkedHashSet<>();
        JSONObject unread = new JSONObject();
        boolean dirty;
        Account(String key) { this.key = key; }
    }

    private static final int KEEP_ROWS = 600, KEEP_IDS = 150;
    private static Store one;
    static synchronized Store get(Context c) { return one == null ? one = new Store(c.getApplicationContext()) : one; }

    private final Context app;
    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Account> accounts = new LinkedHashMap<>();
    /** הודעות שנקראו כאן בלי לסמן אותן בג'ימייל. */
    private final Set<String> readHere = new LinkedHashSet<>();
    /** כתובת, ואחריה השם. לפי הסדר: מי שהופיע לאחרונה בסוף. */
    private final LinkedHashMap<String, String> people = new LinkedHashMap<>();
    /**
     * דואר יוצא: [{key, acc, kind, …, state, at, asked, tries}]. state: ‏wait (מחכה, ויישלח לבד), held (ביקשו לא לשלוח לבד), sending
     * או failed. asked: ביקשו במפורש לשלוח אותה כשיהיה חיבור, גם כשההגדרה כבויה.
     */
    private final List<JSONObject> out = new ArrayList<>();
    /** פעולות שעוד לא בוצעו בג'ימייל, לפי הסדר. */
    private final List<JSONObject> acts = new ArrayList<>();
    private boolean dirty;

    private Store(Context c) {
        app = c;
        dir = new File(c.getFilesDir(), "mail");
        new File(dir, "msgs").mkdirs();
        try { load(); } catch (Exception e) { android.util.Log.w("BridgeMail", e); }
    }

    // ---------------------------------------------------------------- מי מקשיב

    void listen(Listener l, boolean on) { if (on) { if (!listeners.contains(l)) listeners.add(l); } else listeners.remove(l); }

    private final Runnable tell = () -> { for (Listener l : new ArrayList<>(listeners)) l.onMailChanged(); };
    private final Runnable save = () -> new Thread(this::saveNow).start();

    /** מתהליכון כלשהו: המסכים יתעדכנו, ומה שהשתנה יישמר עוד מעט. */
    void changed() {
        main.removeCallbacks(tell);
        main.post(tell);
        main.removeCallbacks(save);
        main.postDelayed(save, 3000);
    }

    // ---------------------------------------------------------------- חשבונות

    synchronized List<Account> accounts() { return new ArrayList<>(accounts.values()); }

    /** החשבון שמוצג עכשיו, או null כשעוד אין. */
    synchronized Account current() {
        Account a = accounts.get(Prefs.account(app));
        return a != null || accounts.isEmpty() ? a : accounts.values().iterator().next();
    }

    synchronized Account account(String key) { return accounts.get(key); }

    /** מה שהמחשב אומר על החשבונות. all: הכול מחוברים, ולכן מי שלא ברשימה הוסר. */
    synchronized void setAccounts(JSONArray list, boolean all) {
        Set<String> have = new HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            String k = o == null ? "" : o.optString("k");
            if (k.isEmpty()) continue;
            have.add(k);
            Account a = accounts.get(k);
            if (a == null) accounts.put(k, a = new Account(k));
            if (!o.optString("n").isEmpty()) a.name = o.optString("n");
            a.index = o.optInt("i");
            a.dirty = true;
        }
        if (all && !have.isEmpty())
            for (String k : new ArrayList<>(accounts.keySet()))
                if (!have.contains(k)) {
                    accounts.remove(k);
                    new File(dir, "acc_" + hash(k) + ".json").delete();
                    dirty = true;
                }
        changed();
    }

    // ---------------------------------------------------------------- שורות ותיבות

    static boolean has(JSONObject row, String label) {
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) if (hasLabel(m.optJSONObject(i), label)) return true;
        return false;
    }

    static boolean hasLabel(JSONObject msg, String label) {
        JSONArray l = msg == null ? null : msg.optJSONArray("l");
        for (int i = 0; l != null && i < l.length(); i++) if (label.equals(l.optString(i))) return true;
        return false;
    }

    /** הכרטיסייה של שיחה בדואר הנכנס, או ריק כשהיא בראשי. */
    static String tab(JSONObject row) {
        JSONArray m = row.optJSONArray("m");
        for (int i = m == null ? -1 : m.length() - 1; i >= 0; i--) {
            JSONArray l = m.optJSONObject(i).optJSONArray("l");
            for (int j = 0; l != null && j < l.length(); j++) {
                String s = l.optString(j);
                if (!s.startsWith("^sq_ig_i_")) continue;
                for (String t : new String[]{"promo", "social", "notification", "group"}) if (s.endsWith(t)) return t;
                return "";
            }
        }
        return "";
    }

    synchronized boolean unread(JSONObject row) {
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) if (unreadMsg(m.optJSONObject(i))) return true;
        return false;
    }

    synchronized boolean unreadMsg(JSONObject m) { return hasLabel(m, "^u") && !readHere.contains(m.optString("id")); }

    static List<String> ids(JSONObject row) {
        List<String> l = new ArrayList<>();
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) l.add(m.optJSONObject(i).optString("id"));
        return l;
    }

    synchronized JSONObject row(Account a, String th) { return a == null ? null : a.rows.get(th); }

    synchronized Box box(Account a, Folder f) {
        Box b = a.boxes.get(f.q);
        if (b == null) {
            a.boxes.put(f.q, b = new Box());
            // עד שתגיע התשובה מהמחשב: מה שכבר ידוע
            if (f.knows()) for (JSONObject r : a.rows.values()) if (f.has(r)) b.ids.add(r.optString("th"));
            sort(a, b);
        }
        return b;
    }

    synchronized List<JSONObject> list(Account a, Folder f) {
        List<JSONObject> l = new ArrayList<>();
        for (String id : box(a, f).ids) { JSONObject r = a.rows.get(id); if (r != null) l.add(r); }
        return l;
    }

    private static void sort(Account a, Box b) {
        for (int i = b.ids.size() - 1; i >= 0; i--) if (!a.rows.containsKey(b.ids.get(i))) b.ids.remove(i);
        Collections.sort(b.ids, (x, y) -> Long.compare(a.rows.get(y).optLong("t"), a.rows.get(x).optLong("t")));
    }

    /** שורה שהמחשב שלח. פעולות שעוד בדרך לג'ימייל נשארות כמו שנעשו כאן. */
    private void put(Account a, JSONObject row) {
        String th = row.optString("th");
        for (JSONObject act : acts) if (act.optString("acc").equals(a.key)) apply(act, row, th);
        a.rows.put(th, row);
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) met(m.optJSONObject(i).optString("f"), m.optJSONObject(i).optString("n"));
    }

    /** מסדר מחדש את כל התיבות שיודעים מה שייך אליהן, אחרי ששורות השתנו. */
    private void place(Account a, java.util.Collection<String> which) {
        for (Map.Entry<String, Box> e : a.boxes.entrySet()) {
            Folder f = Folder.of(e.getKey(), a.labels);
            Box b = e.getValue();
            long oldest = 0;
            if (b.more && !b.ids.isEmpty()) { JSONObject last = a.rows.get(b.ids.get(b.ids.size() - 1)); if (last != null) oldest = last.optLong("t"); }
            for (String th : which) {
                JSONObject r = a.rows.get(th);
                boolean in = b.ids.contains(th);
                if (r == null || !f.knows()) continue;
                boolean fits = f.has(r);
                if (in && !fits) b.ids.remove(th);
                else if (!in && fits && r.optLong("t") >= oldest) b.ids.add(th);
            }
            sort(a, b);
        }
    }

    /** ראש הדואר הנכנס השתנה. מחזיר את השורות שהגיעו. */
    synchronized List<JSONObject> news(Account a, JSONArray items, JSONArray top, boolean all) {
        List<JSONObject> got = new ArrayList<>();
        Set<String> now = new HashSet<>(), touched = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject r = items.optJSONObject(i);
            put(a, r);
            got.add(r);
            touched.add(r.optString("th"));
        }
        long oldest = Long.MAX_VALUE;
        for (int i = 0; i < top.length(); i++) {
            now.add(top.optString(i));
            JSONObject r = a.rows.get(top.optString(i));
            if (r != null) oldest = Math.min(oldest, r.optLong("t"));
        }
        // מה שהיה בנכנס, חדש מספיק כדי להיות בראש, ואיננו שם: הועבר בג'ימייל למקום אחר
        for (JSONObject r : a.rows.values())
            if (!now.contains(r.optString("th")) && has(r, "^i") && !has(r, "^k") && !has(r, "^s") && (all || r.optLong("t") > oldest) && !pending(a, r.optString("th"))) {
                labels(r, null, null, "^i");
                touched.add(r.optString("th"));
            }
        place(a, touched);
        a.dirty = true;
        changed();
        return got;
    }

    /** תשובה לבקשת רשימה. first: העמוד הראשון, ולכן הוא מחליף את מה שהיה. */
    synchronized void page(Account a, Folder f, JSONArray items, boolean more, boolean first) {
        Set<String> touched = new HashSet<>();
        Box b = box(a, f);
        List<String> got = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject r = items.optJSONObject(i);
            put(a, r);
            touched.add(r.optString("th"));
            if (!f.knows() || f.has(r)) got.add(r.optString("th"));
        }
        if (first) b.ids.clear();
        for (String th : got) if (!b.ids.contains(th)) b.ids.add(th);
        b.more = more;
        b.at = System.currentTimeMillis();
        place(a, touched);
        a.dirty = true;
        changed();
    }

    synchronized void setLabels(Account a, JSONObject o) {
        a.labels.clear();
        JSONArray l = o.optJSONArray("items");
        for (int i = 0; l != null && i < l.length(); i++) a.labels.add(new String[]{l.optJSONArray(i).optString(0), l.optJSONArray(i).optString(1)});
        if (o.optJSONObject("un") != null) a.unread = o.optJSONObject("un");
        JSONArray t = o.optJSONArray("tabs");
        if (t != null) { a.tabs.clear(); for (int i = 0; i < t.length(); i++) a.tabs.add(t.optString(i)); }
        a.dirty = true;
        changed();
    }

    /** כמה שיחות שלא נקראו בתיבה, או 0. */
    synchronized int unreadIn(Account a, Folder f) {
        if (f.q.equals(Folder.OUTBOX)) return outbox(a.key).size();
        if (f == Folder.INBOX) return a.unread.optInt("^i");
        if (f == Folder.PRIMARY || f.q.equals("@promo") || f.q.equals("@social") || f.q.equals("@updates") || f.q.equals("@forums")) {
            for (java.util.Iterator<String> it = a.unread.keys(); it.hasNext(); ) { String k = it.next(); if (k.startsWith("^sq_ig_i_") && k.endsWith(f.label)) return a.unread.optInt(k); }
            return 0;
        }
        return f.label.startsWith("^") && !f.label.equals("^t") && !f.label.equals("^f") && !f.label.equals("^k") ? a.unread.optInt(f.label) : 0;
    }

    // ---------------------------------------------------------------- פעולות

    private static void labels(JSONObject row, Set<String> only, String add, String... del) {
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) {
            JSONObject x = m.optJSONObject(i);
            if (only != null && !only.contains(x.optString("id"))) continue;
            JSONArray old = x.optJSONArray("l"), now = new JSONArray();
            for (int j = 0; old != null && j < old.length(); j++) {
                boolean drop = old.optString(j).equals(add);
                for (String d : del) if (old.optString(j).equals(d)) drop = true;
                if (!drop) now.put(old.optString(j));
            }
            if (add != null) now.put(add);
            try { x.put("l", now); } catch (JSONException ignored) { }
        }
    }

    /** מה שפעולה עושה לשורה, אם היא נוגעת בה. */
    private static void apply(JSONObject act, JSONObject row, String th) {
        JSONArray on = act.optJSONArray("on");
        for (int i = 0; on != null && i < on.length(); i++) {
            JSONObject o = on.optJSONObject(i);
            if (!o.optString("th").equals(th)) continue;
            Set<String> ids = new HashSet<>();
            for (int j = 0; j < o.optJSONArray("msgs").length(); j++) ids.add(o.optJSONArray("msgs").optString(j));
            String l = act.optString("label");
            switch (act.optString("what")) {
                case "read": labels(row, ids, null, "^u"); break;
                case "unread": labels(row, ids, "^u"); break;
                case "star": labels(row, ids, "^t"); break;
                case "unstar": labels(row, ids, null, "^t"); break;
                case "archive": labels(row, ids, null, "^i", "^k", "^s"); break;
                case "inbox": case "notspam": labels(row, ids, "^i", "^k", "^s"); break;
                case "trash": labels(row, ids, "^k", "^i", "^s", "^r"); break;
                case "spam": labels(row, ids, "^s", "^i", "^k"); break;
                case "label": labels(row, ids, l); break;
                case "unlabel": labels(row, ids, null, l); break;
            }
        }
    }

    private boolean pending(Account a, String th) {
        for (JSONObject x : acts) {
            if (!x.optString("acc").equals(a.key)) continue;
            JSONArray on = x.optJSONArray("on");
            for (int i = 0; on != null && i < on.length(); i++) if (on.optJSONObject(i).optString("th").equals(th)) return true;
        }
        return false;
    }

    /** מבצע כאן מיד, ורושם לביצוע בג'ימייל כשיש חיבור. msgs: רק ההודעות האלה, או null לכל השיחה. */
    JSONObject act(Account a, String what, String label, List<JSONObject> rows, List<String> msgs) {
        JSONObject o = new JSONObject();
        synchronized (this) {
            try {
                JSONArray on = new JSONArray();
                List<String> which = new ArrayList<>();
                for (JSONObject r : rows) {
                    on.put(new JSONObject().put("th", r.optString("th")).put("msgs", new JSONArray(msgs == null ? ids(r) : msgs)));
                    which.add(r.optString("th"));
                }
                o.put("acc", a.key).put("what", what).put("label", label).put("on", on);
                if (what.equals("unread")) for (JSONObject r : rows) readHere.removeAll(ids(r));
                for (String th : which) { JSONObject r = a.rows.get(th); if (r != null) apply(o, r, th); }
                acts.add(o);
                place(a, which);
                a.dirty = dirty = true;
            } catch (JSONException ignored) { }
        }
        changed();
        MailLink.flush();
        return o;
    }

    /** פתיחת שיחה. לפי ההגדרה: מסמן גם בג'ימייל, או רק כאן. */
    void opened(Account a, JSONObject row) {
        if (!unread(row)) return;
        List<String> ids = new ArrayList<>();
        JSONArray m = row.optJSONArray("m");
        for (int i = 0; m != null && i < m.length(); i++) if (unreadMsg(m.optJSONObject(i))) ids.add(m.optJSONObject(i).optString("id"));
        if (Prefs.syncRead(app)) { act(a, "read", "", Collections.singletonList(row), ids); return; }
        synchronized (this) {
            readHere.addAll(ids);
            while (readHere.size() > 3000) readHere.remove(readHere.iterator().next());
            dirty = true;
        }
        changed();
    }

    /** הפעולה הבאה, מאלה שהחשבון שלהן כבר מחובר במחשב. */
    synchronized JSONObject nextAct() { for (JSONObject o : acts) if (MailLink.ready(o.optString("acc"))) return o; return null; }
    void actDone(JSONObject o) { synchronized (this) { acts.remove(o); dirty = true; } changed(); }

    // ---------------------------------------------------------------- דואר יוצא

    synchronized List<JSONObject> outbox(String acc) {
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject o : out) if (!o.optString("t").equals("draft") && o.optString("acc").equals(acc)) l.add(o);
        return l;
    }

    synchronized List<JSONObject> outAll() { return new ArrayList<>(out); }
    void outAdd(JSONObject o) { synchronized (this) { out.add(o); dirty = true; } changed(); }
    /** false: כבר איננו שם, למשל כי נשלח. */
    boolean outRemove(JSONObject o) { boolean was; synchronized (this) { was = out.remove(o); dirty = true; } changed(); return was; }
    /** מוציא מהדואר היוצא, לעריכה או למחיקה. false: היא כבר נשלחת, או נשלחה. */
    boolean outTake(JSONObject o) {
        synchronized (o) {
            if (o.optString("state").equals("sending")) return false;
            try { o.put("state", "back"); } catch (JSONException ignored) { }
        }
        return outRemove(o);
    }

    /** כשההגדרה "לשלוח לבד" כבויה: מה שמחכה ולא ביקשו עליו במפורש נשאר בדואר היוצא. טיוטות נשמרות תמיד. */
    void outHold() {
        if (Prefs.autoSend(app)) return;
        boolean any = false;
        for (JSONObject o : outAll())
            synchronized (o) {
                if (!o.optString("state").equals("wait") || o.optString("t").equals("draft") || o.optBoolean("asked")) continue;
                try { o.put("state", "held"); any = true; } catch (JSONException ignored) { }
            }
        if (any) outChanged();
    }

    void outChanged() { synchronized (this) { dirty = true; } changed(); }

    // ---------------------------------------------------------------- אנשים

    private void met(String mail, String name) {
        if (mail.isEmpty() || mail.toLowerCase(Locale.ROOT).matches(".*(no-?reply|do-?not-?reply|notifications?@|mailer-daemon|bounce).*")) return;
        String k = mail.toLowerCase(Locale.ROOT), was = people.remove(k);
        people.put(k, name.isEmpty() && was != null ? was : name);
        if (people.size() > 2000) people.remove(people.keySet().iterator().next());
    }

    synchronized void met(JSONArray list) {
        for (int i = 0; list != null && i < list.length(); i++) { JSONArray p = list.optJSONArray(i); if (p != null) met(p.optString(0), p.optString(1)); }
        dirty = true;
    }

    /** הצעות להשלמה: [כתובת, שם], האחרונים קודם. */
    synchronized List<String[]> suggest(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        List<String[]> l = new ArrayList<>();
        if (t.isEmpty()) return l;
        List<Map.Entry<String, String>> all = new ArrayList<>(people.entrySet());
        for (int i = all.size() - 1; i >= 0 && l.size() < 8; i--) {
            String k = all.get(i).getKey(), n = all.get(i).getValue().toLowerCase(Locale.ROOT);
            if (k.startsWith(t) || n.startsWith(t) || n.contains(" " + t) || t.length() > 2 && k.contains(t)) l.add(new String[]{k, all.get(i).getValue()});
        }
        return l;
    }

    // ---------------------------------------------------------------- הודעות שנפתחו

    private File msgFile(String id) { return new File(new File(dir, "msgs"), hash(id) + ".json"); }

    /** ההודעה השלמה, אם כבר ירדה. */
    JSONObject message(String id) {
        File f = msgFile(id);
        if (!f.isFile()) return null;
        try { return new JSONObject(read(f)); } catch (Exception e) { return null; }
    }

    void saveMessage(JSONObject m) { try { write(msgFile(m.optString("id")), m.toString()); } catch (IOException e) { android.util.Log.w("BridgeMail", e); } }

    // ---------------------------------------------------------------- קבצים

    static String hash(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", h[i]));
            return b.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }

    static String read(File f) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream((int) f.length());
        Files.copy(new FileInputStream(f), o);
        return o.toString("UTF-8");
    }

    private static synchronized void write(File f, String s) throws IOException {
        File t = new File(f.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(s.getBytes("UTF-8")); }
        if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw new IOException("rename"); }
    }

    private void load() throws Exception {
        File f = new File(dir, "state.json");
        if (f.isFile()) {
            JSONObject o = new JSONObject(read(f));
            each(o.optJSONArray("out"), out);
            each(o.optJSONArray("acts"), acts);
            JSONArray r = o.optJSONArray("read"), p = o.optJSONArray("people");
            for (int i = 0; r != null && i < r.length(); i++) readHere.add(r.optString(i));
            for (int i = 0; p != null && i < p.length(); i++) people.put(p.optJSONArray(i).optString(0), p.optJSONArray(i).optString(1));
            // מה שהיה באמצע שליחה: אותו מזהה, ולכן לא יישלח פעמיים
            for (JSONObject x : out) if (x.optString("state").equals("sending")) x.put("state", "wait");
            outHold();
        }
        File[] all = dir.listFiles((d, n) -> n.startsWith("acc_") && n.endsWith(".json"));
        for (File x : all == null ? new File[0] : all) {
            try {
                JSONObject o = new JSONObject(read(x));
                Account a = new Account(o.getString("k"));
                a.name = o.optString("n");
                a.index = o.optInt("i");
                JSONArray rows = o.optJSONArray("rows"), l = o.optJSONArray("labels"), t = o.optJSONArray("tabs");
                for (int i = 0; rows != null && i < rows.length(); i++) a.rows.put(rows.optJSONObject(i).optString("th"), rows.optJSONObject(i));
                for (int i = 0; l != null && i < l.length(); i++) a.labels.add(new String[]{l.optJSONArray(i).optString(0), l.optJSONArray(i).optString(1)});
                for (int i = 0; t != null && i < t.length(); i++) a.tabs.add(t.optString(i));
                if (o.optJSONObject("un") != null) a.unread = o.optJSONObject("un");
                JSONObject b = o.optJSONObject("boxes");
                for (java.util.Iterator<String> it = b == null ? Collections.<String>emptyIterator() : b.keys(); it.hasNext(); ) {
                    String q = it.next();
                    Box box = new Box();
                    JSONArray ids = b.optJSONArray(q);
                    for (int i = 0; i < ids.length(); i++) if (a.rows.containsKey(ids.optString(i))) box.ids.add(ids.optString(i));
                    a.boxes.put(q, box);
                }
                accounts.put(a.key, a);
            } catch (JSONException e) { android.util.Log.w("BridgeMail", e); }
        }
        List<Account> sorted = new ArrayList<>(accounts.values());
        Collections.sort(sorted, (x, y) -> x.index - y.index);
        accounts.clear();
        for (Account a : sorted) accounts.put(a.key, a);
    }

    private static void each(JSONArray a, List<JSONObject> to) { for (int i = 0; a != null && i < a.length(); i++) to.add(a.optJSONObject(i)); }

    /** לא מהתהליכון הראשי. */
    void saveNow() {
        Map<File, String> all = new LinkedHashMap<>();
        synchronized (this) {
            try {
                if (dirty) {
                    JSONArray p = new JSONArray();
                    for (Map.Entry<String, String> e : people.entrySet()) p.put(new JSONArray().put(e.getKey()).put(e.getValue()));
                    all.put(new File(dir, "state.json"), new JSONObject().put("out", new JSONArray(out)).put("acts", new JSONArray(acts)).put("read", new JSONArray(readHere)).put("people", p).toString());
                    dirty = false;
                }
                for (Account a : accounts.values()) {
                    if (!a.dirty) continue;
                    a.dirty = false;
                    JSONObject boxes = new JSONObject();
                    Set<String> keep = new LinkedHashSet<>();
                    for (Map.Entry<String, Box> e : a.boxes.entrySet()) {
                        if (!e.getKey().startsWith("@")) continue; // חיפושים לא נשמרים
                        List<String> ids = e.getValue().ids;
                        ids = new ArrayList<>(ids.subList(0, Math.min(KEEP_IDS, ids.size())));
                        boxes.put(e.getKey(), new JSONArray(ids));
                        for (String id : ids) if (keep.size() < KEEP_ROWS) keep.add(id);
                    }
                    JSONArray rows = new JSONArray(), l = new JSONArray();
                    for (String id : keep) if (a.rows.get(id) != null) rows.put(a.rows.get(id));
                    for (String[] x : a.labels) l.put(new JSONArray().put(x[0]).put(x[1]));
                    all.put(new File(dir, "acc_" + hash(a.key) + ".json"), new JSONObject().put("k", a.key).put("n", a.name).put("i", a.index).put("rows", rows)
                            .put("labels", l).put("tabs", new JSONArray(a.tabs)).put("un", a.unread).put("boxes", boxes).toString());
                }
            } catch (JSONException ignored) { }
        }
        for (Map.Entry<File, String> e : all.entrySet()) try { write(e.getKey(), e.getValue()); } catch (IOException x) { android.util.Log.w("BridgeMail", x); }
        // הודעות שנפתחו לפני יותר מחודש יורדות שוב כשצריך
        File[] msgs = new File(dir, "msgs").listFiles();
        long old = System.currentTimeMillis() - 30 * 86_400_000L;
        for (File f : msgs == null || msgs.length < 300 ? new File[0] : msgs) if (f.lastModified() < old) f.delete();
    }
}
