// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * סרטונים בסטרימינג: המחשב מוריד את הסרטון מגוגל (מהר), והנגן מבקש ממנו בבלוטות' רק את החלקים
 * שהוא צריך — קודם את המקום שמנגנים, ואחר כך את ההמשך. כך אפשר להתחיל לראות לפני שכל הקובץ הגיע.
 * החלקים נשמרים בקובץ במטמון (עם מפה של מה שכבר הגיע), כך שצפייה חוזרת לא מורידה שוב.
 */
final class Vid {
    private Vid() { }

    static final int CHUNK = 64 * 1024;
    private static final int IN_FLIGHT = 3;
    private static final long CACHE_MAX = 400L * 1024 * 1024;

    /** עדכון לממשק (התקדמות / מוכן / שגיאה). נקרא בתהליכון הראשי. */
    interface Listener { void videoChanged(Entry e); }
    private static final List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    static void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }

    static void removeListener(Listener l) { listeners.remove(l); }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<String, Entry> entries = new HashMap<>();

    static final class Entry {
        final String id, k, ct;
        final int i;
        final File file, mapFile;
        long size = -1;                       // עוד לא ידוע (המחשב עוד מוריד מגוגל)
        int chunks;
        final BitSet have = new BitSet();
        final Set<Integer> inflight = new HashSet<>();
        int cursor;                           // מאיזה חלק להמשיך להביא
        boolean wantAll;                      // להביא את כל הקובץ (צפייה או שמירה)
        boolean infoAsked, abort;
        int users;                            // כמה נגנים צופים בו עכשיו (בצ'אט ובמסך מלא)
        String err = "";
        RandomAccessFile raf;
        long lastMapSave;
        final List<Runnable> onComplete = new ArrayList<>();

        Entry(Context c, String id, int i, String k, String ct) {
            this.id = id; this.i = i; this.k = k; this.ct = ct.length() > 0 ? ct : "video/mp4";
            String base = id.replaceAll("[^A-Za-z0-9_-]", "_") + "_" + i;
            file = new File(dir(c), base + ".mp4");
            mapFile = new File(dir(c), base + ".map");
        }

        synchronized boolean complete() { return size >= 0 && chunks > 0 && have.cardinality() >= chunks; }

        synchronized int percent() {
            if (size <= 0 || chunks == 0) return 0;
            return (int) (100L * have.cardinality() / chunks);
        }

        /** כמה מהקובץ כבר הגיע ברציפות מההתחלה (לפס ההתקדמות). */
        synchronized long contiguous() {
            if (size <= 0) return 0;
            int n = have.nextClearBit(0);
            return Math.min(size, (long) n * CHUNK);
        }
    }

    private static File dir(Context c) {
        File d = new File(c.getCacheDir(), "vid");
        d.mkdirs();
        return d;
    }

    private static String key(String id, int i) { return id + "#" + i; }

    /** הסרטון של הודעה (נוצר אם צריך; ממשיך מאיפה שהפסיק אם חלק כבר הגיע בעבר). */
    static synchronized Entry get(Context c, String id, int i, String k, String ct) {
        Entry e = entries.get(key(id, i));
        if (e != null) return e;
        e = new Entry(c, id, i, k, ct);
        loadMap(e);
        entries.put(key(id, i), e);
        return e;
    }

    /** מה שכבר התחיל לרדת, או null. */
    static synchronized Entry peek(String id, int i) { return entries.get(key(id, i)); }

    /** קובץ שירד כולו עובר למקום הקבוע שלו. */
    static boolean take(Context c, String id, int i, File to) {
        File f = completeFile(c, id, i);
        if (f == null) return false;
        Entry e;
        synchronized (Vid.class) { e = entries.remove(key(id, i)); }
        if (e != null) synchronized (e) {
            try { if (e.raf != null) e.raf.close(); } catch (Exception ignored) { }
            e.raf = null;
        }
        boolean ok = f.renameTo(to);
        new File(f.getPath().replace(".mp4", ".map")).delete();
        return ok;
    }

    /** קובץ מלא שכבר נמצא בנגן, או null. */
    static File completeFile(Context c, String id, int i) {
        Entry e;
        synchronized (Vid.class) { e = entries.get(key(id, i)); }
        if (e == null) { e = new Entry(c, id, i, "", ""); loadMap(e); }
        return e.complete() && e.file.exists() ? e.file : null;
    }

    private static void loadMap(Entry e) {
        if (!e.mapFile.exists() || !e.file.exists()) return;
        try (FileInputStream in = new FileInputStream(e.mapFile)) {
            byte[] b = new byte[(int) e.mapFile.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            JSONObject o = new JSONObject(new String(b, 0, n, "UTF-8"));
            long size = o.optLong("size", -1);
            if (size <= 0 || e.file.length() != size) return;
            e.size = size;
            e.chunks = (int) ((size + CHUNK - 1) / CHUNK);
            BitSet bs = BitSet.valueOf(Base64.decode(o.optString("have"), Base64.NO_WRAP));
            e.have.or(bs);
        } catch (Exception ignored) { }
    }

    private static void saveMap(Entry e, boolean now) {
        long t = System.currentTimeMillis();
        if (!now && t - e.lastMapSave < 2000) return;
        e.lastMapSave = t;
        try (FileOutputStream out = new FileOutputStream(e.mapFile)) {
            JSONObject o = new JSONObject().put("size", e.size).put("have", Base64.encodeToString(e.have.toByteArray(), Base64.NO_WRAP));
            out.write(o.toString().getBytes("UTF-8"));
        } catch (Exception ignored) { }
    }

    /** מתחילים להביא את הסרטון (לצפייה). */
    static void start(Context c, Entry e) {
        synchronized (e) {
            e.wantAll = true;
            e.abort = false;
            if (e.err.length() > 0) { e.err = ""; e.infoAsked = false; }
            if (e.size < 0) {
                if (!e.infoAsked && ChatLink.videoInfo(e.id, e.i, e.k, e.ct)) e.infoAsked = true;
                return;
            }
        }
        trim(c, e);
        pump(e);
    }

    /** נגן מתחיל לצפות בסרטון. */
    static void watch(Context c, Entry e) {
        synchronized (e) { e.users++; }
        start(c, e);
    }

    /**
     * נגן סיים לצפות: משחררים קריאה שלו שמחכה לחלק (לפני שסוגרים אותו), ואם אף אחד לא צופה
     * ולא ביקשו לשמור — מפסיקים להביא.
     */
    static void unwatch(Entry e, VidSource src) {
        if (src != null) src.cancelled = true;
        synchronized (e) {
            e.users = Math.max(0, e.users - 1);
            if (e.users == 0 && e.onComplete.isEmpty()) e.wantAll = false;
            saveMap(e, true);
            e.notifyAll();
        }
    }

    /** כשהסרטון כולו בנגן — מריצים את הפעולה (למשל שמירה ב"שמורים"). מתחיל להביא אם צריך. */
    static void whenComplete(Context c, Entry e, Runnable r) {
        synchronized (e) {
            if (!e.complete()) { e.onComplete.add(r); r = null; }
        }
        if (r != null) { r.run(); return; }
        start(c, e);
    }

    static void onInfo(Context c, String id, int i, long size, String err) {
        Entry e;
        synchronized (Vid.class) { e = entries.get(key(id, i)); }
        if (e == null) return;
        synchronized (e) {
            e.infoAsked = false;
            if (err != null && err.length() > 0) { e.err = err; e.notifyAll(); }
            else if (size > 0) {
                if (e.size != size) {
                    e.size = size;
                    e.chunks = (int) ((size + CHUNK - 1) / CHUNK);
                    e.have.clear();
                    try {
                        if (e.raf != null) { e.raf.close(); e.raf = null; }
                        RandomAccessFile f = new RandomAccessFile(e.file, "rw");
                        f.setLength(size);
                        f.close();
                    } catch (Exception ex) { e.err = "אין מספיק מקום בטלפון"; }
                    saveMap(e, true);
                }
                e.notifyAll();
            }
        }
        if (e.err.length() == 0) { trim(c, e); pump(e); }
        changed(e);
    }

    static void onChunk(Context c, String id, int i, long off, String data, String err) {
        Entry e;
        synchronized (Vid.class) { e = entries.get(key(id, i)); }
        if (e == null) return;
        List<Runnable> done = null;
        synchronized (e) {
            int idx = (int) (off / CHUNK);
            e.inflight.remove(idx);
            if (err != null && err.length() > 0) { e.err = err; e.notifyAll(); }
            else {
                try {
                    byte[] b = Base64.decode(data, Base64.DEFAULT);
                    if (e.raf == null) e.raf = new RandomAccessFile(e.file, "rw");
                    e.raf.seek(off);
                    e.raf.write(b);
                    e.have.set(idx);
                } catch (Exception ex) { e.err = "שגיאה בשמירת הסרטון בטלפון"; }
                boolean comp = e.complete();
                saveMap(e, comp);
                if (comp && !e.onComplete.isEmpty()) { done = new ArrayList<>(e.onComplete); e.onComplete.clear(); }
                e.notifyAll();
            }
        }
        if (done != null) for (Runnable r : done) main.post(r);
        pump(e);
        changed(e);
    }

    /** החיבור למחשב נותק: הבקשות שבדרך לא יחזרו. בחיבור הבא ממשיכים מאותו מקום. */
    static void linkLost() {
        List<Entry> all;
        synchronized (Vid.class) { all = new ArrayList<>(entries.values()); }
        for (Entry e : all) synchronized (e) { e.inflight.clear(); e.infoAsked = false; e.notifyAll(); }
    }

    /** חיבור חדש למחשב: ממשיכים סרטונים שהתחילו לרדת (למשל שמירה שנקטעה בגלל ניתוק). */
    static void resume() {
        List<Entry> all;
        synchronized (Vid.class) { all = new ArrayList<>(entries.values()); }
        for (Entry e : all) {
            synchronized (e) {
                if (!e.wantAll || e.complete()) continue;
                e.err = "";
                if (e.size < 0) {
                    if (!e.infoAsked && ChatLink.videoInfo(e.id, e.i, e.k, e.ct)) e.infoAsked = true;
                    continue;
                }
            }
            pump(e);
        }
    }

    /** שולח בקשות לחלקים הבאים (עד 3 בבת אחת). */
    static void pump(Entry e) {
        synchronized (e) {
            if (e.size < 0 || e.err.length() > 0 || e.chunks == 0) return;
            while (e.inflight.size() < IN_FLIGHT) {
                int next = nextMissing(e);
                if (next < 0) break;
                if (!ChatLink.videoChunk(e.id, e.i, e.k, e.ct, (long) next * CHUNK, CHUNK)) break;
                e.inflight.add(next);
            }
        }
    }

    private static int nextMissing(Entry e) {
        for (int n = Math.max(0, e.cursor); n < e.chunks; n++) if (!e.have.get(n) && !e.inflight.contains(n)) return n;
        if (!e.wantAll) return -1;
        for (int n = 0; n < Math.min(e.cursor, e.chunks); n++) if (!e.have.get(n) && !e.inflight.contains(n)) return n;
        return -1;
    }

    /**
     * קריאה של הנגן מהסרטון (מתוך MediaDataSource): מחכה עד שהחלק הגיע מהמחשב.
     * מחזירה -1 בסוף הקובץ או כשאין חיבור / שגיאה.
     */
    static int readAt(Entry e, VidSource src, long pos, byte[] buf, int off, int size) {
        if (size <= 0) return 0;
        long deadline = System.currentTimeMillis() + 45000;
        synchronized (e) {
            if (e.size < 0) return -1;
            if (pos >= e.size) return -1;
            int idx = (int) (pos / CHUNK);
            if (!e.have.get(idx)) e.cursor = idx;
            while (!e.have.get(idx)) {
                if (e.abort || src.cancelled || e.err.length() > 0 || System.currentTimeMillis() > deadline) return -1;
                pump(e);
                try { e.wait(400); } catch (InterruptedException ex) { return -1; }
            }
            // ממשיכים להביא מהמקום שמנגנים (גם אחרי קפיצה בסרגל)
            if (idx + 1 < e.chunks && !e.have.get(idx + 1)) e.cursor = idx + 1;
            int n = (int) Math.min(size, Math.min((long) (idx + 1) * CHUNK, e.size) - pos);
            try {
                if (e.raf == null) e.raf = new RandomAccessFile(e.file, "rw");
                e.raf.seek(pos);
                e.raf.readFully(buf, off, n);
            } catch (Exception ex) { return -1; }
            pump(e);
            return n;
        }
    }

    private static final Set<Entry> pending = new HashSet<>();
    private static boolean tickPosted;

    /** עדכון לממשק — לכל היותר פעם ב-250ms, לכל הסרטונים שהשתנו. */
    private static void changed(Entry e) {
        synchronized (pending) {
            pending.add(e);
            if (tickPosted) return;
            tickPosted = true;
        }
        main.postDelayed(() -> {
            List<Entry> now;
            synchronized (pending) { now = new ArrayList<>(pending); pending.clear(); tickPosted = false; }
            for (Entry x : now) for (Listener l : listeners) l.videoChanged(x);
        }, 250);
    }

    /** הודעה שנמחקה: גם הסרטון שלה יוצא מהמטמון. */
    static void forget(Context c, String id, int i) {
        Entry e;
        synchronized (Vid.class) { e = entries.remove(key(id, i)); }
        if (e == null) e = new Entry(c, id, i, "", "");
        synchronized (e) {
            e.abort = true;
            try { if (e.raf != null) e.raf.close(); } catch (Exception ignored) { }
            e.raf = null;
            e.notifyAll();
        }
        e.file.delete();
        e.mapFile.delete();
    }

    static void clearAll(Context c) {
        List<Entry> all;
        synchronized (Vid.class) { all = new ArrayList<>(entries.values()); entries.clear(); }
        for (Entry e : all) synchronized (e) { e.abort = true; try { if (e.raf != null) e.raf.close(); } catch (Exception ignored) { } e.notifyAll(); }
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    /** המטמון של הסרטונים בנגן: עד 400MB — הישנים נמחקים (חוץ מזה שמנגנים עכשיו). השמורים לא נמחקים. */
    private static void trim(Context c, Entry keep) {
        File[] fs = dir(c).listFiles((d, n) -> n.endsWith(".mp4"));
        if (fs == null) return;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long total = 0;
        for (File f : fs) {
            total += f.length();
            if (total <= CACHE_MAX || f.equals(keep.file)) continue;
            synchronized (Vid.class) {
                boolean open = false;
                for (Entry x : entries.values()) if (x.file.equals(f) && (x.wantAll || x.raf != null)) open = true;
                if (open) continue;
            }
            f.delete();
            new File(f.getPath().replace(".mp4", ".map")).delete();
        }
    }
}
