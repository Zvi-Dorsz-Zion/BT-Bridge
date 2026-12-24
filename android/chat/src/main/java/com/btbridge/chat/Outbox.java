package com.btbridge.chat;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** עותק בטלפון של קובץ שעומדים לשלוח: הגישה לקובץ של אפליקציה אחרת נגמרת כשהמסך נסגר. */
final class Outbox {
    private Outbox() { }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "out");
        d.mkdirs();
        return d;
    }

    /** {הנתיב, השם, הסוג}, או {null, מה השתבש}. */
    static String[] copy(Context c, Uri u) {
        // רק תוכן שאפליקציה נתנה, ולא נתיב ישיר: אחרת אפשר לגרום לנו לשלוח קובץ פרטי שלנו
        if (!"content".equals(u.getScheme())) return new String[]{null, "אי אפשר לקבל את הקובץ הזה"};
        String name = "";
        try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) name = q.getString(0);
        } catch (Exception ignored) { }
        String ct = c.getContentResolver().getType(u);
        if (name.length() == 0) name = "קובץ";
        File f = new File(dir(c), System.currentTimeMillis() + "_" + Integer.toHexString((int) (Math.random() * 0xFFFF)) + ".bin");
        try (InputStream in = c.getContentResolver().openInputStream(u); FileOutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new java.io.FileNotFoundException();
            byte[] b = new byte[64 * 1024];
            long all = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                all += n;
                if (all > Uploads.MAX) { f.delete(); return new String[]{null, "אפשר לשלוח קובץ של עד 30 מ״ב"}; }
                out.write(b, 0, n);
            }
            if (all == 0) { f.delete(); return new String[]{null, "הקובץ ריק"}; }
        } catch (Exception e) {
            f.delete();
            return new String[]{null, "לא ניתן לקרוא את הקובץ"};
        }
        return new String[]{f.getPath(), name, Files.type(name, ct)};
    }

    /** עותק של קובץ שכבר אצלנו (העברת הודעה), כי אחרי השליחה הקובץ זז למקום של ההודעה החדשה. */
    static File again(Context c, File from) {
        File f = new File(dir(c), System.currentTimeMillis() + "_f.bin");
        try (FileOutputStream out = new FileOutputStream(f)) { Files.copy(new java.io.FileInputStream(from), out); return f; }
        catch (Exception e) { f.delete(); return null; }
    }
}
