package com.btbridge.chat;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import com.btbridge.chat.Model.Msg;

/**
 * קובץ שנשלח מהטלפון, בחלקים: החלק הבא יוצא רק אחרי שהמחשב קיבל את הקודם. כך הודעות ממשיכות לעבור באמצע, והקובץ לא
 * נטען כולו לזיכרון. בוויפי הכול עובר בוויפי, כי הגשר בוחר לבד את החיבור המהיר.
 */
final class Uploads {
    private Uploads() { }

    static final long MAX = 30L * 1024 * 1024;
    private static final int PART = 128 * 1024;

    private static final class One {
        Msg m;
        JSONObject last;   // הבקשה שיוצאת אחרי החלק האחרון
        File f;
        long size, got;
    }

    private static final Map<String, One> all = new HashMap<>();

    static void start(Context c, Msg m, JSONObject last) throws Exception {
        if (ChatLink.pcVersion < 2) { ChatLink.failed(c, m.gid, m.lid, ChatLink.OLD_PC); return; }
        One o = new One();
        o.m = m;
        o.last = last;
        o.f = new File(m.fs.getJSONObject(0).optString("local"));
        o.size = o.f.length();
        if (o.size == 0) throw new java.io.FileNotFoundException();
        synchronized (all) { all.put(m.lid, o); }
        next(c, o);
    }

    private static void next(Context c, One o) {
        String err = "לא ניתן לקרוא את הקובץ";
        try {
            boolean ok;
            if (o.got >= o.size) {
                // מכאן ההודעה אצל גוגל: אם החיבור ייפול עכשיו אי אפשר לדעת אם נשלחה
                synchronized (all) { all.remove(o.m.lid); }
                ok = ChatLink.send(o.last.toString());
                if (ok) { ChatLink.pump(c); return; }   // מה שנכתב אחרי הקובץ
            } else {
                byte[] b = new byte[(int) Math.min(PART, o.size - o.got)];
                try (RandomAccessFile f = new RandomAccessFile(o.f, "r")) { f.seek(o.got); f.readFully(b); }
                ok = ChatLink.send(new JSONObject().put("t", "part").put("lid", o.m.lid).put("g", o.m.gid).put("off", o.got)
                        .put("data", Base64.encodeToString(b, Base64.NO_WRAP)).toString());
            }
            if (ok) return;
            synchronized (all) { all.remove(o.m.lid); }
            Store.get(c).state(o.m, Msg.QUEUED, "");
            return;
        } catch (Exception e) { android.util.Log.w("BridgeChat", e); }
        synchronized (all) { all.remove(o.m.lid); }
        ChatLink.failed(c, o.m.gid, o.m.lid, err);
    }

    /** המחשב קיבל חלק. */
    static void onPart(Context c, JSONObject a) {
        One o;
        synchronized (all) { o = all.get(a.optString("lid")); }
        if (o == null) return;
        if (a.optString("err").length() > 0) {
            synchronized (all) { all.remove(o.m.lid); }
            ChatLink.failed(c, o.m.gid, o.m.lid, a.optString("err"));
            return;
        }
        o.got = a.optLong("got");
        Store.get(c).touched(o.m.gid);
        next(c, o);
    }

    /** כמה אחוזים כבר עברו למחשב, או 100 כשהוא כבר מעלה לגוגל. */
    static int percent(String lid) {
        synchronized (all) {
            One o = all.get(lid);
            return o == null || o.size == 0 ? 100 : (int) (100 * o.got / o.size);
        }
    }

    /** יש צ'אט שקובץ שלו עוד בדרך למחשב. מה שחיכה אחריו בתור יחכה לו, כדי שהסדר יישמר. */
    static boolean busy(String gid) {
        synchronized (all) { for (One o : all.values()) if (o.m.gid.equals(gid)) return true; }
        return false;
    }

    /** המחשב ענה בינתיים על ההודעה עצמה, למשל שהיא כבר נשלחה: אין צורך בשאר הקובץ. */
    static void forget(String lid) { synchronized (all) { all.remove(lid); } }

    /** החיבור נפל: מה שעוד לא הגיע כולו למחשב בטוח לא נשלח, ולכן הוא יישלח לבד בחיבור הבא. */
    static void linkLost(Context c) {
        ArrayList<One> l;
        synchronized (all) { l = new ArrayList<>(all.values()); all.clear(); }
        for (One o : l) Store.get(c).state(o.m, Prefs.autoSend(c) ? Msg.QUEUED : Msg.HELD, "");
    }
}
