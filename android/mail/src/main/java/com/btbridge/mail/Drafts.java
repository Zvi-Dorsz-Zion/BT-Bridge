package com.btbridge.mail;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * מה שנכתב ועוד לא נשלח ולא נשמר: עותק בטלפון בכל ירידה ממסך הכתיבה. אנדרואיד עשוי לסגור את המסך בלי לשאול,
 * ואז הרשימה מציעה להמשיך. הכול בתהליכון הראשי. מבנה ההודעה כמו בדואר היוצא.
 */
final class Drafts {
    /** מסכי הכתיבה שקיימים עכשיו. מה שכתוב בהם לא מוצע: הוא עדיין שם. */
    private static final Set<String> open = new HashSet<>();
    /** נקרא כשמסך כתיבה נסגר, בזמן שהרשימה מוצגת. */
    static Runnable left;

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("compose", Context.MODE_PRIVATE); }

    static void opened(String key) { open.add(key); }

    /** over: נסגר לגמרי, ולא רק עד שיחזרו אליו. */
    static void closed(String key, boolean over) {
        open.remove(key);
        if (over && left != null) left.run();
    }

    static void keep(Context c, JSONObject mail) { sp(c).edit().putString(mail.optString("key"), mail.toString()).apply(); }

    static void drop(Context c, String key) { if (sp(c).contains(key)) sp(c).edit().remove(key).apply(); }

    /** מוחק גם את הקבצים שצורפו. */
    static void delete(Context c, JSONObject mail) {
        for (int i = 0; mail.optJSONArray("files") != null && i < mail.optJSONArray("files").length(); i++) {
            JSONObject f = mail.optJSONArray("files").optJSONObject(i);
            if (f != null && f.has("path")) new File(f.optString("path")).delete();
        }
        drop(c, mail.optString("key"));
    }

    /** הודעה שהמסך שלה נסגר באמצע הכתיבה, או null. */
    static JSONObject waiting(Context c) {
        for (Map.Entry<String, ?> e : sp(c).getAll().entrySet()) {
            if (open.contains(e.getKey())) continue;
            try {
                JSONObject o = new JSONObject(String.valueOf(e.getValue()));
                // חשבון שהוסר מהאפליקציה: אין ממה לשלוח. אם יחזור, גם ההודעה תחזור
                if (Store.get(c).account(o.optString("acc")) != null) return o;
            } catch (JSONException x) { drop(c, e.getKey()); }
        }
        return null;
    }
}
