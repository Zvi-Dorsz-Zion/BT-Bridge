package com.btbridge.gemini;

import android.content.Context;
import android.content.SharedPreferences;

/** ההגדרות של האפליקציה. */
final class Prefs {
    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("prefs", Context.MODE_PRIVATE); }

    /** 0 = לפי המערכת, 1 = בהיר, 2 = כהה */
    static int theme(Context c) { return sp(c).getInt("theme", 0); }
    /** התראה כשתשובה מוכנה, והשיחה שלה לא על המסך. */
    static boolean notifyDone(Context c) { return sp(c).getBoolean("notify", true); }
    /** ההתראות מוצגות גם במחשב. */
    static boolean onPc(Context c) { return sp(c).getBoolean("onPc", false); }
    /** השאלה ותחילת התשובה מופיעות בהתראה. */
    static boolean preview(Context c) { return sp(c).getBoolean("preview", true); }
    /** שאלה שנכתבה בלי חיבור נשלחת לבד כשהמחשב מתחבר. כשזה כבוי, היא מחכה שילחצו עליה. */
    static boolean autoSend(Context c) { return sp(c).getBoolean("autoSend", true); }
    static String pcName(Context c) { return sp(c).getString("pcName", ""); }
    /** המודל שנבחר, או ריק: מה שהדף של ג'מיני בוחר בעצמו. */
    static String mode(Context c) { return sp(c).getString("mode", ""); }
    static String modeName(Context c) { return sp(c).getString("modeName", ""); }

    static void set(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); }
    static void set(Context c, String key, int v) { sp(c).edit().putInt(key, v).apply(); }
    static void set(Context c, String key, String v) { sp(c).edit().putString(key, v).apply(); }
}
