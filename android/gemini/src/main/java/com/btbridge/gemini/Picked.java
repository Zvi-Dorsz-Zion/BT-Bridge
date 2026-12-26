package com.btbridge.gemini;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.UUID;

/**
 * קבצים שבחרו לצרף. הם מועתקים לאפליקציה מיד: הרשות לקרוא אותם נגמרת כשהמסך נסגר, והשאלה אולי תחכה למחשב.
 * <p>{@code {key, n: שם, ty: סוג, sz, path}}.
 */
final class Picked {
    static final long MAX = 20L * 1024 * 1024;
    static final int MOST = 10;

    private static File dir(Context c) { return new File(c.getFilesDir(), "up"); }

    /** לא מהתהליכון הראשי. */
    static JSONObject copy(Context c, Uri u) throws IOException {
        ContentResolver r = c.getContentResolver();
        String name = null;
        try (Cursor q = r.query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst()) name = q.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null || name.trim().isEmpty()) name = u.getLastPathSegment() == null ? "קובץ" : u.getLastPathSegment();
        name = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (name.length() > 100) name = name.substring(name.length() - 100);
        String type = r.getType(u);
        int dot = name.lastIndexOf('.');
        if (type == null || type.equals("application/octet-stream")) {
            String t = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
            type = t == null ? "application/octet-stream" : t;
        }
        // ג'מיני מזהה את הקובץ לפי הסיומת
        if (dot < 0) {
            String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
            if (e != null) name += "." + e;
        }
        String key = UUID.randomUUID().toString().replace("-", "");
        dir(c).mkdirs();
        File to = new File(dir(c), key);
        long all = 0;
        try (InputStream in = r.openInputStream(u); FileOutputStream out = new FileOutputStream(to)) {
            if (in == null) throw new IOException("הקובץ לא נפתח");
            byte[] b = new byte[32 * 1024];
            for (int n; (n = in.read(b)) > 0; ) {
                all += n;
                if (all > MAX) throw new IOException("אפשר לצרף קובץ של עד 20 מ״ב");
                out.write(b, 0, n);
            }
            if (all == 0) throw new IOException("הקובץ ריק");
            return new JSONObject().put("key", key).put("n", name).put("ty", type).put("sz", all).put("path", to.getPath());
        } catch (IOException | RuntimeException | JSONException e) {
            to.delete();
            throw e instanceof IOException ? (IOException) e : new IOException("הקובץ לא נקרא");
        }
    }

    static void delete(JSONArray files) {
        for (int i = 0; files != null && i < files.length(); i++) if (files.optJSONObject(i) != null && files.optJSONObject(i).has("path")) new File(files.optJSONObject(i).optString("path")).delete();
    }

    /** מוחק מה שנשאר מפעם קודמת ולא שייך לשום שאלה. */
    static void clean(Context c) {
        File[] all = dir(c).listFiles();
        if (all == null) return;
        long old = System.currentTimeMillis() - 86_400_000L;
        java.util.Set<String> used = new java.util.HashSet<>();
        for (JSONObject x : Store.get(c).outAll()) {
            JSONArray f = x.optJSONArray("files");
            for (int i = 0; f != null && i < f.length(); i++) used.add(f.optJSONObject(i).optString("key"));
        }
        for (File f : all) if (f.lastModified() < old && !used.contains(f.getName())) f.delete();
    }
}
