package com.btbridge.chat;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** קבצים מהודעות שכבר ירדו לטלפון: פתיחה באפליקציה אחרת, ושמירה בהורדות. אותו רכיב כמו בגשר מייל. */
public final class Files extends ContentProvider {
    static File dir(Context c) {
        File d = new File(c.getCacheDir(), "files");
        d.mkdirs();
        return d;
    }

    /** המקום של קובץ מצורף בטלפון: תיקייה לכל הודעה, כדי שהשם יישאר כמו שהוא. */
    static File of(Context c, String msg, int i, String name) {
        File d = new File(dir(c), hash(msg + "#" + i));
        d.mkdirs();
        String n = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (n.isEmpty() || n.startsWith(".")) n = "קובץ" + n;
        if (n.length() > 100) n = n.substring(n.length() - 100);
        return new File(d, n);
    }

    static String type(String name, String given) {
        int dot = name.lastIndexOf('.');
        String t = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return t != null ? t : given == null || !given.contains("/") ? "application/octet-stream" : given;
    }

    static void open(Context c, File f, String type) throws ActivityNotFoundException {
        Uri u = new Uri.Builder().scheme("content").authority("com.btbridge.chat.files").appendPath(f.getParentFile().getName()).appendPath(f.getName()).build();
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, type(f.getName(), type)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri(null, u));
        c.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    /** שומר בתיקיית ההורדות של הטלפון. */
    static void save(Context c, File f, String type) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver r = c.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
            v.put(MediaStore.MediaColumns.MIME_TYPE, type(f.getName(), type));
            Uri u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new IOException("אין אפשרות לשמור בהורדות");
            try (OutputStream o = r.openOutputStream(u)) { copy(new FileInputStream(f), o); }
            return;
        }
        File d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        d.mkdirs();
        File to = new File(d, f.getName());
        int dot = f.getName().lastIndexOf('.');
        for (int i = 1; to.exists(); i++) to = new File(d, dot > 0 ? f.getName().substring(0, dot) + " (" + i + ")" + f.getName().substring(dot) : f.getName() + " (" + i + ")");
        try (OutputStream o = new FileOutputStream(to)) { copy(new FileInputStream(f), o); }
        c.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(to)));
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        try {
            byte[] b = new byte[32 * 1024];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        } finally { in.close(); }
    }

    private static String hash(String s) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"))) b.append(String.format(Locale.US, "%02x", x));
            return b.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** כמה מקום הם תופסים, ומחיקה שלהם (הם יורדים שוב כשצריך). */
    static long size(Context c, boolean delete) {
        long n = 0;
        File[] all = dir(c).listFiles();
        if (all == null) return 0;
        for (File d : all) {
            File[] in = d.listFiles();
            if (in != null) for (File x : in) { n += x.length(); if (delete) x.delete(); }
            if (delete) d.delete();
        }
        return n;
    }

    // ---------------------------------------------------------------- מה שהאפליקציה השנייה קוראת

    private File file(Uri u) throws FileNotFoundException {
        java.util.List<String> p = u.getPathSegments();
        if (p.size() != 2 || !p.get(0).matches("[0-9a-f]+") || p.get(1).contains("/") || p.get(1).equals("..")) throw new FileNotFoundException();
        File f = new File(new File(dir(getContext()), p.get(0)), p.get(1));
        if (!f.isFile()) throw new FileNotFoundException();
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("קריאה בלבד");
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri u) { return type(String.valueOf(u.getLastPathSegment()), null); }

    @Override
    public Cursor query(Uri u, String[] cols, String s, String[] a, String o) {
        File f;
        try { f = file(u); } catch (FileNotFoundException e) { return null; }
        if (cols == null) cols = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols, 1);
        MatrixCursor.RowBuilder r = c.newRow();
        for (String k : cols) r.add(k.equals(OpenableColumns.DISPLAY_NAME) ? f.getName() : k.equals(OpenableColumns.SIZE) ? (Object) f.length() : null);
        return c;
    }

    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
