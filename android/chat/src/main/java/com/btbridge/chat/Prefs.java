// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** ההגדרות של האפליקציה. */
final class Prefs {
    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("prefs", Context.MODE_PRIVATE);
    }

    static boolean notify(Context c) { return sp(c).getBoolean("notify", true); }
    static boolean sound(Context c) { return sp(c).getBoolean("sound", true); }
    static boolean vibrate(Context c) { return sp(c).getBoolean("vibrate", true); }
    static boolean preview(Context c) { return sp(c).getBoolean("preview", true); }
    static boolean replyFromNotif(Context c) { return sp(c).getBoolean("reply", true); }
    /** ההתראות מוצגות גם במחשב. */
    static boolean onPc(Context c) { return sp(c).getBoolean("onPc", false); }
    static boolean syncRead(Context c) { return sp(c).getBoolean("syncRead", true); }
    /** לסמן כנקרא כשפותחים צ'אט. כשזה כבוי, מסמנים ביד. */
    static boolean autoRead(Context c) { return sp(c).getBoolean("autoRead", true); }
    /** הודעה שנכתבה בלי חיבור נשלחת לבד כשהמחשב מתחבר. כשזה כבוי, היא מחכה ללחיצה. */
    static boolean autoSend(Context c) { return sp(c).getBoolean("autoSend", true); }
    static boolean enterSends(Context c) { return sp(c).getBoolean("enterSends", false); }
    /** 0 = לפי המערכת, 1 = בהיר, 2 = כהה */
    static int theme(Context c) { return sp(c).getInt("theme", 0); }
    static String pcName(Context c) { return sp(c).getString("pcName", ""); }
    static String self(Context c) { return sp(c).getString("self", ""); }
    static void setSelf(Context c, String v) { sp(c).edit().putString("self", v).apply(); }

    static void set(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); }
    static void setTheme(Context c, int v) { sp(c).edit().putInt("theme", v).apply(); }
    static void setPcName(Context c, String v) { sp(c).edit().putString("pcName", v).apply(); }

    /** נעוץ: לפי מה שבחרו כאן, ואם לא בחרו, לפי גוגל צ'אט. */
    static boolean pinned(Context c, Model.Chat ch) {
        if (sp(c).getStringSet("pinOn", new HashSet<String>()).contains(ch.gid)) return true;
        return ch.pin && !sp(c).getStringSet("pinOff", new HashSet<String>()).contains(ch.gid);
    }

    static void setPinned(Context c, String gid, boolean on) {
        Set<String> a = new HashSet<>(sp(c).getStringSet("pinOn", new HashSet<String>())), b = new HashSet<>(sp(c).getStringSet("pinOff", new HashSet<String>()));
        if (on) { a.add(gid); b.remove(gid); } else { a.remove(gid); b.add(gid); }
        sp(c).edit().putStringSet("pinOn", a).putStringSet("pinOff", b).apply();
    }

    /** טיוטה: מה שנכתב ועוד לא נשלח. key הוא הצ'אט, או הצ'אט והשרשור. */
    static String draft(Context c, String key) { return c.getSharedPreferences("drafts", Context.MODE_PRIVATE).getString(key, ""); }

    static void setDraft(Context c, String key, String text) {
        SharedPreferences.Editor e = c.getSharedPreferences("drafts", Context.MODE_PRIVATE).edit();
        if (text.trim().length() == 0) e.remove(key); else e.putString(key, text);
        e.apply();
    }

    static boolean muted(Context c, String gid) {
        return sp(c).getStringSet("muted", new HashSet<String>()).contains(gid);
    }

    static void setMuted(Context c, String gid, boolean on) {
        Set<String> s = new HashSet<>(sp(c).getStringSet("muted", new HashSet<String>()));
        if (on) s.add(gid); else s.remove(gid);
        sp(c).edit().putStringSet("muted", s).apply();
    }
}
