package com.btbridge.gemini;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * מה ששמור בטלפון: רשימת השיחות, השיחות שנפתחו, טיוטות, ושאלות שעוד לא נענו.
 * <p>שיחה: {@code {c: מזהה, s: שם, at: זמן}}. שאלה ותשובה: {@code {id, q, a, m, at, f, next}}, כמו ב-PROTOCOL.md, סעיף 14.
 * <p>שאלה בדרך: {@code {key, c, q, files, mode, at, state, err, a, m}}. {@code state}: wait מחכה, sending נשלחה, held מחכה שילחצו, failed לא נשלחה.
 * שיחה חדשה שעוד אין לה מזהה בג'מיני נקראת {@code n:<key>} של השאלה הראשונה.
 */
final class Store {
    interface Listener { void onStoreChanged(); }

    /** כמה שיחות שלמות נשארות בטלפון. */
    private static final int KEEP = 80;

    private static Store self;
    static synchronized Store get(Context c) { return self == null ? self = new Store(c.getApplicationContext()) : self; }

    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final ExecutorService disk = Executors.newSingleThreadExecutor();

    private final List<JSONObject> chats = new ArrayList<>();
    private final Map<String, List<JSONObject>> turns = new HashMap<>();
    private final List<JSONObject> out = new ArrayList<>();
    private final Map<String, String> drafts = new HashMap<>();
    /** המשך הרשימה והמשך כל שיחה, כמו שהמחשב נתן. ריק: אין עוד. חסר: עוד לא ידוע. */
    private final Map<String, String> more = new HashMap<>();

    private Store(Context c) {
        dir = new File(c.getFilesDir(), "store");
        dir.mkdirs();
        try {
            JSONObject o = new JSONObject(read(new File(dir, "main.json")));
            list(o.optJSONArray("chats"), chats);
            list(o.optJSONArray("out"), out);
            JSONObject d = o.optJSONObject("drafts");
            for (java.util.Iterator<String> i = d == null ? Collections.<String>emptyList().iterator() : d.keys(); i.hasNext(); ) { String k = i.next(); drafts.put(k, d.optString(k)); }
            // נסגרה באמצע שליחה: המחשב יודע אם השאלה כבר נשלחה, ולא ישלח פעמיים
            for (JSONObject x : out) if (x.optString("state").equals("sending")) x.put("state", "wait");
        } catch (IOException | JSONException ignored) { }
    }

    private static void list(JSONArray a, List<JSONObject> to) { for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) to.add(a.optJSONObject(i)); }

    void listen(Listener l, boolean on) { if (on) { if (!listeners.contains(l)) listeners.add(l); } else listeners.remove(l); }
    private void changed() { main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onStoreChanged(); }); }

    // ---------------------------------------------------------------- קבצים

    private static String read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            for (int r; n < b.length && (r = in.read(b, n, b.length - n)) > 0; ) n += r;
            return new String(b, 0, n, "UTF-8");
        }
    }

    /** קובץ חדש, ורק אחריו מחליפים: מה שנקטע באמצע לא מוחק את מה שהיה. */
    private static void write(File f, String s) {
        File t = new File(f.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(t)) {
            o.write(s.getBytes("UTF-8"));
            o.getFD().sync();
        } catch (IOException e) { t.delete(); return; }
        t.renameTo(f);
    }

    private void save() {
        String s;
        try {
            JSONObject d = new JSONObject();
            for (Map.Entry<String, String> e : drafts.entrySet()) d.put(e.getKey(), e.getValue());
            s = new JSONObject().put("chats", new JSONArray(chats)).put("out", new JSONArray(out)).put("drafts", d).toString();
        } catch (JSONException e) { return; }
        disk.execute(() -> write(new File(dir, "main.json"), s));
    }

    private File file(String c) { return new File(dir, "c-" + c.replaceAll("[^0-9A-Za-z_]", "_") + ".json"); }

    private void saveTurns(String c) {
        String s = new JSONArray(turns.get(c)).toString();
        disk.execute(() -> {
            write(file(c), s);
            File[] all = dir.listFiles((d, n) -> n.startsWith("c-") && n.endsWith(".json"));
            if (all == null || all.length <= KEEP) return;
            Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < all.length - KEEP; i++) all[i].delete();
        });
    }

    // ---------------------------------------------------------------- השיחות

    static boolean isNew(String c) { return c.isEmpty() || c.startsWith("n:"); }

    /** החדשות למעלה, ומעליהן שיחות חדשות שעוד לא נשלחו. */
    synchronized List<JSONObject> chats() {
        List<JSONObject> all = new ArrayList<>();
        Set<String> had = new HashSet<>();
        for (int i = out.size() - 1; i >= 0; i--) {
            JSONObject x = out.get(i);
            String c = x.optString("c");
            if (!isNew(c) || !had.add(c)) continue;
            try { all.add(new JSONObject().put("c", c).put("s", x.optString("q")).put("at", x.optLong("at"))); } catch (JSONException ignored) { }
        }
        all.addAll(chats);
        return all;
    }

    synchronized String title(String c) {
        for (JSONObject x : chats()) if (x.optString("c").equals(c)) return x.optString("s");
        return "";
    }

    /** דף של הרשימה הגיע. הראשון מחליף את כל מה שחדש מהאחרון שבו: מה שאיננו שם נמחק בג'מיני. */
    synchronized void gotChats(JSONArray items, boolean first, String next) {
        List<JSONObject> got = new ArrayList<>();
        list(items, got);
        Set<String> ids = new HashSet<>();
        long last = Long.MAX_VALUE;
        for (JSONObject x : got) { ids.add(x.optString("c")); last = Math.min(last, x.optLong("at")); }
        List<JSONObject> keep = new ArrayList<>();
        for (JSONObject x : chats) if (!ids.contains(x.optString("c")) && !(first && (next.isEmpty() || x.optLong("at") > last))) keep.add(x);
        chats.clear();
        chats.addAll(got);
        chats.addAll(keep);
        sort();
        more.put("", next);
        save();
        changed();
    }

    private void sort() { Collections.sort(chats, (a, b) -> Long.compare(b.optLong("at"), a.optLong("at"))); }

    synchronized String more(String c) { return more.get(c); }

    synchronized void rename(String c, String s) {
        for (JSONObject x : chats) if (x.optString("c").equals(c)) try { x.put("s", s); } catch (JSONException ignored) { }
        save();
        changed();
    }

    synchronized void remove(String c) {
        for (int i = chats.size() - 1; i >= 0; i--) if (chats.get(i).optString("c").equals(c)) chats.remove(i);
        turns.remove(c);
        drafts.remove(c);
        disk.execute(() -> file(c).delete());
        save();
        changed();
    }

    // ---------------------------------------------------------------- שיחה אחת

    /** השאלות והתשובות, מהישנה לחדשה. */
    synchronized List<JSONObject> turns(String c) { return isNew(c) ? new ArrayList<>() : new ArrayList<>(load(c)); }

    private List<JSONObject> load(String c) {
        List<JSONObject> t = turns.get(c);
        if (t != null) return t;
        t = new ArrayList<>();
        try { list(new JSONArray(read(file(c))), t); } catch (IOException | JSONException ignored) { }
        turns.put(c, t);
        return t;
    }

    /** דף של השיחה, מהחדשה לישנה. הראשון אומר גם מה כבר איננו. */
    synchronized void gotTurns(String c, JSONArray items, boolean first, String next) {
        List<JSONObject> got = new ArrayList<>(), was = load(c), now = new ArrayList<>();
        list(items, got);
        Collections.reverse(got);
        Set<String> ids = new HashSet<>();
        long oldest = Long.MAX_VALUE;
        for (JSONObject x : got) { ids.add(x.optString("id")); oldest = Math.min(oldest, x.optLong("at")); }
        boolean joins = false;
        for (JSONObject x : was) {
            if (ids.contains(x.optString("id"))) joins = true;
            else if (first ? x.optLong("at") < oldest && !next.isEmpty() : true) now.add(x);
        }
        // הרבה נוסף במקום אחר, ויש חור בין מה ששמור למה שהגיע: מתחילים מחדש ממה שהגיע
        boolean hole = first && !joins && !next.isEmpty() && !was.isEmpty();
        if (hole) now.clear();
        now.addAll(got);
        Collections.sort(now, (a, b) -> Long.compare(a.optLong("at"), b.optLong("at")));
        turns.put(c, now);
        // כשהדף הראשון מתחבר למה ששמור, ההמשך שלו מתחיל אחרי הדף, ומה ששמור כבר פשוט יגיע שוב
        more.put(c, next);
        saveTurns(c);
        changed();
    }

    // ---------------------------------------------------------------- טיוטות

    synchronized String draft(String c) { String s = drafts.get(isNew(c) ? "" : c); return s == null ? "" : s; }

    synchronized void draft(String c, String s) {
        String k = isNew(c) ? "" : c;
        if (s.trim().isEmpty() ? drafts.remove(k) == null : s.equals(drafts.put(k, s))) return;
        save();
    }

    // ---------------------------------------------------------------- שאלות בדרך

    /** שאלה חדשה. מחזיר את השיחה שלה: שיחה חדשה מקבלת כאן מזהה זמני. */
    synchronized JSONObject ask(String c, String q, JSONArray files, String mode, boolean go) {
        String key = UUID.randomUUID().toString().replace("-", "");
        JSONObject x = new JSONObject();
        try { x.put("key", key).put("c", c.isEmpty() ? "n:" + key : c).put("q", q).put("files", files).put("mode", mode).put("at", System.currentTimeMillis()).put("state", go ? "wait" : "held"); } catch (JSONException ignored) { }
        out.add(x);
        save();
        changed();
        return x;
    }

    synchronized List<JSONObject> outAll() { return new ArrayList<>(out); }

    synchronized List<JSONObject> outOf(String c) {
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject x : out) if (x.optString("c").equals(c)) l.add(x);
        return l;
    }

    synchronized void set(JSONObject x, String state, String err) {
        try { x.put("state", state).put("err", err); } catch (JSONException ignored) { }
        save();
        changed();
    }

    /** משנה מצב רק אם השאלה עוד כאן, ובמצב הזה. */
    synchronized boolean move(JSONObject x, String from, String to) {
        if (!out.contains(x) || !x.optString("state").equals(from)) return false;
        set(x, to, "");
        return true;
    }

    synchronized void drop(JSONObject x) {
        out.remove(x);
        Picked.delete(x.optJSONArray("files"));
        save();
        changed();
    }

    /** הערוץ נסגר: מה שהיה באמצע חוזר להמתנה. התשובה שכבר הגיעה נשארת מוצגת. */
    synchronized void hold() {
        boolean any = false;
        for (JSONObject x : out) if (x.optString("state").equals("sending")) { try { x.put("state", "wait"); } catch (JSONException ignored) { } any = true; }
        if (any) { save(); changed(); }
    }

    /** עוד חלק מהתשובה. לא נשמר בקובץ: התשובה השלמה תגיע בסוף. */
    synchronized void said(String key, String c, int from, String a, String m) {
        for (JSONObject x : out) {
            if (!x.optString("key").equals(key)) continue;
            String had = x.optString("a");
            try { x.put("a", had.substring(0, Math.min(from, had.length())) + a).put("m", m); } catch (JSONException ignored) { }
            if (!c.isEmpty()) named(x.optString("c"), c, x);
            changed();
            return;
        }
    }

    /** לשיחה חדשה יש עכשיו מזהה אמיתי: גם מה שמחכה אחריה עובר אליו. */
    private void named(String was, String c, JSONObject first) {
        if (!isNew(was) || was.equals(c)) return;
        for (JSONObject x : out) if (x.optString("c").equals(was)) try { x.put("c", c); } catch (JSONException ignored) { }
        String now = names.get(was);
        if (now == null) names.put(was, c);
        boolean had = false;
        for (JSONObject x : chats) had |= x.optString("c").equals(c);
        if (!had) try { chats.add(0, new JSONObject().put("c", c).put("s", first.optString("q")).put("at", first.optLong("at"))); } catch (JSONException ignored) { }
        save();
    }

    private final Map<String, String> names = new HashMap<>();
    /** המזהה של שיחה עכשיו: מסך שפתח שיחה חדשה מחזיק עוד את הזמני. */
    synchronized String now(String c) { String n = names.get(c); return n == null ? c : n; }

    /** התשובה השלמה. */
    synchronized void answered(JSONObject x, String c, JSONObject turn) {
        named(x.optString("c"), c, x);
        List<JSONObject> t = load(c);
        for (int i = t.size() - 1; i >= 0; i--) if (t.get(i).optString("id").equals(turn.optString("id"))) t.remove(i);
        t.add(turn);
        saveTurns(c);
        for (JSONObject y : chats) if (y.optString("c").equals(c)) try { y.put("at", Math.max(y.optLong("at"), turn.optLong("at"))); } catch (JSONException ignored) { }
        sort();
        drop(x);
    }

    /** מוחק מהטלפון את מה ששמור. שאלות שמחכות וטיוטות נשארות. */
    synchronized void clear() {
        chats.clear();
        turns.clear();
        more.clear();
        disk.execute(() -> { File[] all = dir.listFiles((d, n) -> n.startsWith("c-")); if (all != null) for (File f : all) f.delete(); });
        save();
        changed();
    }
}
