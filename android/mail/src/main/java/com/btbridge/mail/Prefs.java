package com.btbridge.mail;

import android.content.Context;
import android.content.SharedPreferences;

/** ההגדרות של האפליקציה. */
final class Prefs {
    /** על מה להתריע. {@link #ASK}: עוד לא נבחר, והאפליקציה שואלת. */
    static final int ASK = 0, PRIMARY = 1, ALL = 2, NONE = 3;
    /** מתי לטעון תמונות שבתוך ההודעות. */
    static final int IMAGES_WIFI = 0, IMAGES_ALWAYS = 1, IMAGES_TAP = 2;

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("prefs", Context.MODE_PRIVATE); }

    static int notifyWhat(Context c) { return sp(c).getInt("notifyWhat", ASK); }
    static boolean sound(Context c) { return sp(c).getBoolean("sound", true); }
    static boolean vibrate(Context c) { return sp(c).getBoolean("vibrate", true); }
    static boolean preview(Context c) { return sp(c).getBoolean("preview", true); }
    /** ההתראות מוצגות גם במחשב. */
    static boolean onPc(Context c) { return sp(c).getBoolean("onPc", false); }
    /** פתיחת הודעה כאן מסמנת אותה כנקראה גם בג'ימייל. */
    static boolean syncRead(Context c) { return sp(c).getBoolean("syncRead", true); }
    static int images(Context c) { return sp(c).getInt("images", IMAGES_WIFI); }
    /** החלקה לצד: ארכיון, או מחיקה. */
    static boolean swipeDeletes(Context c) { return sp(c).getBoolean("swipeDeletes", false); }
    /** הודעה שנכתבה בלי חיבור נשלחת לבד כשהמחשב מתחבר. כשזה כבוי, היא מחכה בדואר היוצא. */
    static boolean autoSend(Context c) { return sp(c).getBoolean("autoSend", true); }
    static String signature(Context c) { return sp(c).getString("signature", ""); }
    /** 0 = לפי המערכת, 1 = בהיר, 2 = כהה */
    static int theme(Context c) { return sp(c).getInt("theme", 0); }
    static String pcName(Context c) { return sp(c).getString("pcName", ""); }
    /** החשבון שמוצג עכשיו. */
    static String account(Context c) { return sp(c).getString("account", ""); }

    static void set(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); }
    static void set(Context c, String key, int v) { sp(c).edit().putInt(key, v).apply(); }
    static void set(Context c, String key, String v) { sp(c).edit().putString(key, v).apply(); }

    static long notified(Context c, String acc) { return sp(c).getLong("notified:" + acc, 0); }
    static void setNotified(Context c, String acc, long t) { sp(c).edit().putLong("notified:" + acc, t).apply(); }
}
