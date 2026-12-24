package com.btbridge.chat;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;

import com.btbridge.chat.Model.Msg;

/** קובץ בתוך הודעה: כרטיס עם השם, שיורד בהקשה (דרך אותו מנגנון של הסרטונים) ואז נפתח או נשמר. */
final class FileCard {
    private FileCard() { }

    /** מספרי הקבצים של הודעה ב-Vid, כדי שלא יתנגשו עם התמונות והסרטונים שלה. */
    static final int BASE = 1000;

    /** המקום הקבוע של הקובץ בטלפון. */
    static File file(Context c, Msg m, int i) {
        JSONObject o = m.fs == null ? null : m.fs.optJSONObject(i);
        return Files.of(c, m.id, i, o == null ? "קובץ" : o.optString("n", "קובץ"));
    }

    static View view(Activity a, Msg m, int i, int width, Runnable longPress) {
        JSONObject o = m.fs.optJSONObject(i);
        String name = o.optString("n"), link = o.optString("u");
        LinearLayout row = Th.row(a);
        row.setPadding(Th.dp(a, 10), Th.dp(a, 8), Th.dp(a, 10), Th.dp(a, 8));
        row.setBackgroundDrawable(Th.press(Th.round(Th.QUOTE_BG, Th.dp(a, 12)), Th.round(Th.alpha(Th.TEXT, 0x22), Th.dp(a, 12))));
        row.addView(new Glyph(a, link.length() > 0 ? Glyph.LINK : Glyph.FILE, Th.PRIMARY), Th.lp(Th.dp(a, 24), Th.dp(a, 24)));
        LinearLayout col = Th.col(a);
        col.setPadding(Th.dp(a, 10), 0, Th.dp(a, 10), 0);
        TextView t = Th.text(a, name, 14.5f, Th.TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        Th.autoDir(t);
        col.addView(t, Th.lp(-1, -2));
        String s = status(a, m, i, o);
        if (s.length() > 0) col.addView(Th.text(a, s, 12.5f, Th.SUB, false), Th.lp(-1, -2));
        row.addView(col, Th.lp(0, -2, 1));
        row.setMinimumWidth(width);
        row.setOnClickListener(v -> tap(a, m, i, o));
        row.setOnLongClickListener(v -> { longPress.run(); return true; });
        return row;
    }

    private static String status(Context c, Msg m, int i, JSONObject o) {
        if (m.id.length() == 0) {
            if (m.state != Msg.SENDING) return "";
            int p = Uploads.percent(m.lid);
            return p < 100 ? "עובר למחשב… " + p + "%" : "עולה לגוגל צ'אט…";
        }
        if (o.optString("k").length() == 0) return o.optString("u").length() > 0 ? "קובץ בדרייב · הקשה לפתיחה" : "";
        File f = file(c, m, i);
        if (f.exists()) return Fmt.size(f.length()) + " · הקשה לפתיחה";
        Vid.Entry e = Vid.peek(m.id, BASE + i);
        if (e == null || !e.wantAll) return "הקשה להורדה";
        if (e.err.length() > 0) return "לא ירד: " + e.err + " · הקשה לניסיון נוסף";
        if (!ChatLink.connected()) return "ימשיך לרדת כשהמחשב יתחבר";
        return e.size < 0 ? "המחשב מוריד…" : "יורד… " + e.percent() + "% מתוך " + Fmt.size(e.size);
    }

    private static void tap(Activity a, Msg m, int i, JSONObject o) {
        if (m.id.length() == 0) {
            if (m.state == Msg.FAILED) ChatLink.resend(a, m);
            return;
        }
        if (o.optString("u").length() > 0) {
            if (!ChatLink.browse(a, o.optString("u"))) Toast.makeText(a, "גשר בלוטוס לא מותקן", Toast.LENGTH_SHORT).show();
            return;
        }
        File f = file(a, m, i);
        if (f.exists()) { menu(a, f, o.optString("ct")); return; }
        if (o.optString("k").length() == 0) return;
        if (!ChatLink.connected()) { Toast.makeText(a, "אין חיבור למחשב", Toast.LENGTH_SHORT).show(); return; }
        Context app = a.getApplicationContext();
        Vid.Entry e = Vid.get(app, m.id, BASE + i, o.optString("k"), o.optString("ct"));
        // כבר יורד, ולא נכשל: הקשה נוספת לא מוסיפה עוד בקשה
        if (e.wantAll && e.err.length() == 0) return;
        if (e.err.length() > 0) { Vid.start(app, e); Store.get(app).touched(m.gid); return; }
        Vid.whenComplete(app, e, () -> {
            boolean ok = Vid.take(app, m.id, BASE + i, f);
            Toast.makeText(app, ok ? "הקובץ ירד: " + f.getName() : "הקובץ לא נשמר. אולי אין מקום בטלפון", Toast.LENGTH_LONG).show();
            Store.get(app).touched(m.gid);
        });
        Store.get(app).touched(m.gid);
    }

    private static final int ASK_WRITE = 12;

    private static void menu(Activity a, File f, String type) {
        Sheet s = Sheet.create(a, f.getName());
        s.item(Glyph.FILE, "פתיחה", () -> {
            try { Files.open(a, f, type); }
            catch (ActivityNotFoundException e) { Toast.makeText(a, "אין אפליקציה שפותחת את הקובץ הזה", Toast.LENGTH_LONG).show(); }
        });
        s.item(Glyph.DOWNLOAD, "שמירה בהורדות", () -> {
            // עד אנדרואיד 9 הכתיבה להורדות דורשת הרשאה
            if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29 && a.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, ASK_WRITE);
                Toast.makeText(a, "אחרי האישור צריך להקיש שוב", Toast.LENGTH_LONG).show();
                return;
            }
            new Thread(() -> {
                String say;
                try { Files.save(a.getApplicationContext(), f, type); say = "נשמר בהורדות"; }
                catch (Exception e) { say = "השמירה נכשלה. אולי אין מקום בטלפון"; }
                final String told = say;
                a.runOnUiThread(() -> Toast.makeText(a, told, Toast.LENGTH_LONG).show());
            }, "save-file").start();
        });
        s.show();
    }
}
