package com.btbridge.web;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.CookieManager;

import com.btbridge.link.BridgeProxy;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.URL;

/** Brings a file that a page offers, through the computer, to the phone's downloads. The component leaves this to the app. */
final class Files {
    private Files() { }

    /** Returns the name it got there. */
    static String fetch(Context c, BridgeProxy p, String url, String name, String mime, String agent, String page) throws IOException {
        // Answers nobody but this proxy.
        Authenticator.setDefault(new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return getRequestorType() == RequestorType.PROXY && p.realm.equals(getRequestingPrompt()) ? new PasswordAuthentication(p.user, p.password.toCharArray()) : null;
            }
        });
        HttpURLConnection h = open(p, url, agent, page);
        try (InputStream in = h.getInputStream()) {
            String length = h.getHeaderField("Content-Length");
            long size = length == null ? -1 : Long.parseLong(length.trim());
            return Build.VERSION.SDK_INT >= 29 ? modern(c, in, size, name, mime) : old(c, in, size, name);
        } catch (NumberFormatException e) { throw new IOException("תשובה לא תקינה מהאתר"); }
        finally { h.disconnect(); }
    }

    private static String modern(Context c, InputStream in, long size, String name, String mime) throws IOException {
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        if (mime != null && mime.indexOf('/') > 0) v.put(MediaStore.MediaColumns.MIME_TYPE, mime.split(";")[0].trim());
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri to = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (to == null) throw new IOException("הקובץ לא נשמר");
        boolean whole = false;
        try (OutputStream out = r.openOutputStream(to)) {
            copy(in, out, size);
            whole = true;
        } finally { if (!whole) r.delete(to, null, null); }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        r.update(to, done, null, null);
        return name;
    }

    private static String old(Context c, InputStream in, long size, String name) throws IOException {
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        dir.mkdirs();
        int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
        File to = new File(dir, name);
        for (int i = 1; to.exists(); i++) to = new File(dir, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));
        File part = File.createTempFile("site", ".part", dir);
        try {
            try (OutputStream out = new FileOutputStream(part)) { copy(in, out, size); }
            if (!part.renameTo(to)) throw new IOException("הקובץ לא נשמר");
        } finally { part.delete(); }
        MediaScannerConnection.scanFile(c, new String[] { to.getPath() }, null, null);
        return to.getName();
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        if (out == null) throw new IOException("הקובץ לא נשמר");
        byte[] b = new byte[64 * 1024];
        long all = 0;
        int n;
        while ((n = in.read(b)) >= 0) { out.write(b, 0, n); all += n; }
        if (size >= 0 && all != size) throw new IOException("הקובץ לא הגיע שלם");
    }

    /** The answer with the file itself. The site gets the same cookies as from the page, and only its own. */
    private static HttpURLConnection open(BridgeProxy p, String url, String agent, String page) throws IOException {
        String at = url;
        for (int i = 0; i < 10; i++) {
            if (!Pages.isWeb(at)) break;
            HttpURLConnection c = (HttpURLConnection) new URL(at).openConnection(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(p.host, p.port)));
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(40_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("User-Agent", agent);
            c.setRequestProperty("Accept-Encoding", "identity"); // so the length is the file's
            String cookies = CookieManager.getInstance().getCookie(at);
            if (cookies != null) c.setRequestProperty("Cookie", cookies);
            // Not from a safe page to an address without encryption, as browsers do. To another site: only which site it is.
            if (Pages.isWeb(page) && !(page.regionMatches(true, 0, "https", 0, 5) && !at.regionMatches(true, 0, "https", 0, 5)))
                c.setRequestProperty("Referer", Pages.host(page).equals(Pages.host(at)) ? page.split("#", 2)[0] : page.substring(0, page.indexOf("://") + 3) + Pages.host(page) + "/");
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) return c;
            String next = c.getHeaderField("Location");
            c.disconnect();
            if (code < 301 || code > 308 || next == null) throw new IOException("האתר לא נתן את הקובץ (" + code + ")");
            at = new URL(new URL(at), next).toString();
        }
        throw new IOException("האתר לא נתן את הקובץ");
    }
}
