// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.btbridge.chat.Model.Msg;

/**
 * "שמורים": תמונות וסרטונים ששמרו מהצ'אט. עותק מקומי בנגן (לא במטמון), כך שאפשר לצפות בהם בלי חיבור.
 * נמחקים רק כשמוחקים אותם בעצמך (גם אם ההודעה נמחקה בגוגל צ'אט).
 */
final class Saved {
    private Saved() { }

    static final class Item {
        String id = "", f = "", th = "", n = "", s = "";
        int i;
        boolean v;
        long t, at;

        JSONObject toJson() throws Exception {
            return new JSONObject().put("id", id).put("i", i).put("f", f).put("th", th).put("n", n).put("s", s).put("v", v).put("t", t).put("at", at);
        }

        static Item from(JSONObject o) {
            Item it = new Item();
            it.id = o.optString("id"); it.i = o.optInt("i"); it.f = o.optString("f"); it.th = o.optString("th");
            it.n = o.optString("n"); it.s = o.optString("s"); it.v = o.optBoolean("v"); it.t = o.optLong("t"); it.at = o.optLong("at");
            return it;
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    /** תמונות שביקשו לשמור לפני שנטענו: נשמרות כשהן מגיעות מהמחשב. */
    private static final Map<String, Item> waitingImages = new HashMap<>();

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "saved");
        d.mkdirs();
        return d;
    }

    static File file(Context c, Item it) { return new File(dir(c), it.f); }

    static File thumb(Context c, Item it) { return it.th.length() > 0 ? new File(dir(c), it.th) : null; }

    private static File index(Context c) { return new File(dir(c), "saved.json"); }

    private static List<Item> cache;   // הרשימה בזיכרון (נקראת מהקובץ פעם אחת)

    static synchronized List<Item> list(Context c) {
        if (cache == null) cache = read(c);
        List<Item> l = new ArrayList<>();
        for (Item it : cache) if (file(c, it).exists()) l.add(it);
        return l;
    }

    private static List<Item> read(Context c) {
        List<Item> l = new ArrayList<>();
        File f = index(c);
        if (!f.exists()) return l;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            JSONArray a = new JSONArray(new String(b, 0, n, "UTF-8"));
            for (int i = 0; i < a.length(); i++) l.add(Item.from(a.getJSONObject(i)));
        } catch (Exception ignored) { }
        return l;
    }

    private static synchronized void write(Context c, List<Item> l) {
        cache = new ArrayList<>(l);
        try {
            JSONArray a = new JSONArray();
            for (Item it : l) a.put(it.toJson());
            File tmp = new File(dir(c), "saved.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(a.toString().getBytes("UTF-8")); out.getFD().sync(); }
            tmp.renameTo(index(c));
        } catch (Exception ignored) { }
    }

    static synchronized boolean has(Context c, String id, int i) {
        for (Item it : list(c)) if (it.id.equals(id) && it.i == i) return true;
        return false;
    }

    private static synchronized void add(Context c, Item it) {
        List<Item> l = list(c);
        for (Item x : l) if (x.id.equals(it.id) && x.i == it.i) return;
        l.add(0, it);
        write(c, l);
    }

    static synchronized void remove(Context c, Item it) {
        List<Item> l = list(c);
        List<Item> out = new ArrayList<>();
        for (Item x : l) {
            if (x.id.equals(it.id) && x.i == it.i && x.f.equals(it.f)) {
                file(c, x).delete();
                File th = thumb(c, x);
                if (th != null) th.delete();
            } else out.add(x);
        }
        write(c, out);
    }

    static long totalSize(Context c) {
        long n = 0;
        for (Item it : list(c)) {
            n += file(c, it).length();
            File th = thumb(c, it);
            if (th != null) n += th.length();
        }
        return n;
    }

    private static boolean copy(File src, File dst) {
        File tmp = new File(dst.getPath() + ".tmp");
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(tmp)) {
            byte[] b = new byte[64 * 1024];
            int r;
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(dst);
    }

    private static Item meta(Context c, Msg m, int i, String chatTitle) {
        Item it = new Item();
        it.id = m.id; it.i = i; it.v = m.isVideo(i);
        it.n = chatTitle == null ? "" : chatTitle;
        it.s = m.me ? "את/ה" : Store.get(c).userName(m.s);
        it.t = m.time;
        it.at = System.currentTimeMillis();
        String base = System.currentTimeMillis() + "_" + m.id.replaceAll("[^A-Za-z0-9_-]", "_") + "_" + i;
        it.f = base + (it.v ? ".mp4" : ".jpg");
        if (it.v) it.th = base + "_th.jpg";
        return it;
    }

    private static void toast(Context c, String s) {
        main.post(() -> Toast.makeText(c, s, Toast.LENGTH_LONG).show());
    }

    /** שמירה ב"שמורים" של התמונה / הסרטון במקום i בהודעה. */
    static void save(Context c, Msg m, int i, String chatTitle) {
        Context app = c.getApplicationContext();
        if (m.id.length() == 0) return;
        if (has(app, m.id, i)) { toast(app, "כבר נמצא ב\"שמורים\""); return; }
        Item it = meta(app, m, i, chatTitle);
        if (!it.v) {
            File src = Pics.imageFile(app, m.id, i);
            if (src.exists()) { finishImage(app, it, src); return; }
            if (!ChatLink.requestImage(m, i)) { toast(app, "אין חיבור למחשב"); return; }
            synchronized (waitingImages) { waitingImages.put(m.id + "#" + i, it); }
            toast(app, "טוען את התמונה ושומר…");
            return;
        }
        // סרטון: אם הוא כבר כולו בנגן — מעתיקים; אחרת מביאים את כולו מהמחשב ואז שומרים
        JSONObject a = m.a.optJSONObject(i);
        File done = Vid.completeFile(app, m.id, i);
        Runnable fin = () -> new Thread(() -> finishVideo(app, it), "save-video").start();
        if (done != null) { fin.run(); return; }
        if (!ChatLink.connected()) { toast(app, "אין חיבור למחשב"); return; }
        Vid.Entry e = Vid.get(app, m.id, i, a != null ? a.optString("k") : "", a != null ? a.optString("ct") : "");
        Vid.whenComplete(app, e, fin);
        toast(app, "שומר את הסרטון… אפשר להמשיך להשתמש בטלפון בינתיים");
    }

    private static void finishImage(Context c, Item it, File src) {
        if (copy(src, file(c, it))) { add(c, it); toast(c, "נשמר ב\"שמורים\" (בהגדרות)"); }
        else toast(c, "השמירה נכשלה — אולי אין מקום בטלפון");
    }

    private static void finishVideo(Context c, Item it) {
        File src = Vid.completeFile(c, it.id, it.i);
        if (src == null || !copy(src, file(c, it))) { toast(c, "שמירת הסרטון נכשלה — אולי אין מקום בטלפון"); return; }
        File th = Pics.imageFile(c, it.id, it.i);
        if (th.exists()) copy(th, new File(dir(c), it.th)); else it.th = "";
        add(c, it);
        toast(c, "הסרטון נשמר ב\"שמורים\" (בהגדרות)");
    }

    /** תמונה הגיעה מהמחשב: אם ביקשו לשמור אותה — שומרים עכשיו. */
    static void onImage(Context c, String id, int i) {
        Item it;
        synchronized (waitingImages) { it = waitingImages.remove(id + "#" + i); }
        if (it == null) return;
        File src = Pics.imageFile(c, id, i);
        if (src.exists()) finishImage(c, it, src);
        else toast(c, "התמונה לא נטענה, ולכן לא נשמרה");
    }
}
