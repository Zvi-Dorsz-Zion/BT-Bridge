package com.btbridge.mail;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.btbridge.link.WebResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * גוף ההודעה. בלי סקריפטים, ובלי שום חיבור לרשת מהטלפון: תמונות מגיעות דרך המחשב, או בכלל לא.
 */
@SuppressLint("ViewConstructor")
final class BodyView extends WebView {
    private static final Pattern REMOTE = Pattern.compile("(?i)<img[^>]+src\\s*=\\s*[\"']?https?:|background(-image)?\\s*[:=][^;>]*https?:");
    private static final Pattern STYLED = Pattern.compile("(?i)bgcolor|background");
    /** לא כל התמונות יחד: הבלוטוס משרת גם את מה שהמשתמש מחכה לו. */
    private static final Semaphore TURN = new Semaphore(3);

    private final int account;
    private volatile boolean images;

    static boolean hasImages(String html) { return REMOTE.matcher(html).find(); }

    @SuppressLint("SetJavaScriptEnabled")
    BodyView(Activity a, int account) {
        super(a);
        this.account = account;
        WebSettings s = getSettings();
        s.setJavaScriptEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setDefaultTextEncodingName("utf-8");
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW); // שום דבר לא יוצא לרשת מכאן
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        setBackgroundColor(Ui.BG);
        setWebViewClient(new WebViewClient() {
            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) { tap(a, url); return true; }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return answer(r.getUrl().toString()); }

            @SuppressWarnings("deprecation")
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, String url) { return answer(url); }
        });
    }

    private static void tap(Activity a, String url) {
        if (url.startsWith("mailto:")) a.startActivity(new Intent(a, ComposeActivity.class).setAction(Intent.ACTION_SENDTO).setData(Uri.parse(url)));
        else if (url.startsWith("http://") || url.startsWith("https://")) MailLink.browse(a, url);
        else if (url.startsWith("tel:")) try { a.startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse(url))); } catch (Exception ignored) { }
    }

    void show(String html, boolean withImages) {
        images = withImages;
        // הודעה פשוטה מקבלת את צבעי הלילה. מעוצבת נשארת על לבן, כמו שנכתבה
        boolean night = Ui.dark && !STYLED.matcher(html).find();
        setBackgroundColor(night ? Ui.BG : 0xFFFFFFFF);
        String text = night ? "#E3E3E3" : "#1F1F1F", back = night ? "#131314" : "#FFFFFF", link = night ? "#A8C7FA" : "#0B57D0";
        loadDataWithBaseURL("https://mail.google.com/", "<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\"><style>"
                + "body{margin:0;padding:2px 0;font:15px/1.45 sans-serif;color:" + text + ";background:" + back + ";overflow-wrap:break-word;word-wrap:break-word}"
                + "a{color:" + link + "}img{max-width:100%;height:auto}pre{white-space:pre-wrap}table{max-width:100%}"
                + "blockquote.gmail_quote{margin:0 8px 0 0;border-right:1px solid #ccc;padding-right:8px}</style></head><body dir=auto>" + html + "</body></html>", "text/html", "utf-8", null);
    }

    /** נקודה שקופה אחת: בלי סמל של תמונה שבורה. */
    private static final byte[] NOTHING = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0);

    private static WebResourceResponse empty() { return new WebResourceResponse("image/gif", null, new ByteArrayInputStream(NOTHING)); }

    /** תמיד תשובה משלנו, ולכן הטלפון לא פונה לרשת. בתהליכון של הרכיב. */
    private WebResourceResponse answer(String url) {
        if (url.startsWith("data:")) return null;
        if (!images || !url.startsWith("http") || url.endsWith("/favicon.ico")) return empty();
        try {
            File f = picture(getContext(), url, account);
            return f == null ? empty() : new WebResourceResponse(kind(f), null, new FileInputStream(f));
        } catch (Exception e) { return empty(); }
    }

    private static String kind(File f) {
        byte[] b = new byte[12];
        try (FileInputStream in = new FileInputStream(f)) { if (in.read(b) < 4) return "image/*"; } catch (Exception e) { return "image/*"; }
        if (b[0] == (byte) 0x89) return "image/png";
        if (b[0] == 'G') return "image/gif";
        if (b[0] == (byte) 0xFF) return "image/jpeg";
        if (b[0] == 'R' && b[8] == 'W') return "image/webp";
        return b[0] == '<' ? "image/svg+xml" : "image/*";
    }

    /** תמונה דרך המחשב, או מה שכבר ירד. null = אין. */
    private static File picture(Context c, String url, int account) throws Exception {
        File d = new File(c.getCacheDir(), "img");
        d.mkdirs();
        File f = new File(d, Store.hash(url));
        if (f.isFile()) return f.length() == 0 ? null : f;
        TURN.acquire();
        try {
            // גוגל שומרת עותק של כל תמונה, ואחרי # כתובה הכתובת המקורית
            int hash = url.indexOf('#');
            byte[] b = null;
            for (String u : new String[]{hash < 0 ? url : url.substring(0, hash), hash < 0 || !url.startsWith("http", hash + 1) ? null : url.substring(hash + 1)}) {
                if (u == null) continue;
                try (WebResponse r = MailLink.fetch(u, account)) {
                    String t = r.header("Content-Type");
                    if (r.ok() && (t == null || t.startsWith("image/") || t.startsWith("application/octet"))) { b = r.bytes(); break; }
                }
            }
            if (b == null) return null;
            File t = new File(f.getPath() + "." + Thread.currentThread().getId());
            try (FileOutputStream o = new FileOutputStream(t)) { o.write(b); }
            return t.renameTo(f) || f.isFile() ? f : null;
        } finally { TURN.release(); }
    }
}
