package com.btbridge.web;

import android.annotation.SuppressLint;
import android.util.DisplayMetrics;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

import java.net.URLDecoder;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How pages are shown, and small things about addresses. The same choices as in the bridge's own browser (FastWeb.kt, WebAddress.kt). */
final class Pages {
    private Pages() { }

    static boolean isWeb(String url) {
        return url != null && (url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8));
    }

    static String host(String url) {
        if (!isWeb(url)) return "";
        String at = url.substring(url.indexOf("://") + 3).split("[/?#]", 2)[0];
        at = at.substring(at.lastIndexOf('@') + 1);
        return (at.startsWith("[") ? at.substring(1).split("]", 2)[0] : at.split(":", 2)[0]).toLowerCase(Locale.ROOT);
    }

    /** The site itself, or a part of it: "forum.example.com" when the site is "www.example.com". */
    static boolean sameSite(String site, String other) {
        String o = host(other), s = host(site), rest = s.replaceFirst("^(www|m|mobile)\\.", "");
        // "m.co.il" is a site by itself, and "co.il" is half of the country.
        if (rest.matches(".{4,}\\..+|.+\\..+\\..+")) s = rest;
        return o.equals(s) || o.endsWith("." + s);
    }

    @SuppressLint("SetJavaScriptEnabled")
    static void prepare(WebView w, boolean phone) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // Every page gets the phone's width, and not what a site for computers asks for, which is tiny here.
        s.setUseWideViewPort(false);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // A page has no business in this phone's files.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // On a narrower phone 320, the least that sites are made for.
        DisplayMetrics d = w.getResources().getDisplayMetrics();
        int narrow = Math.min(d.widthPixels, d.heightPixels);
        if (narrow / d.density < 320) w.setInitialScale(narrow * 100 / 320);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);

        // As a computer, so that sites don't push their own apps; or as a phone, when that was chosen.
        Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(s.getUserAgentString());
        String v = m.find() ? m.group(1) : "120";
        s.setUserAgentString("Mozilla/5.0 (" + (phone ? "Linux; Android 10; K" : "Windows NT 10.0; Win64; x64") + ") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
            + v + ".0.0.0 " + (phone ? "Mobile " : "") + "Safari/537.36");
        // The newer, separate form of the same.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) try {
            WebSettingsCompat.setUserAgentMetadata(s, new UserAgentMetadata.Builder()
                .setBrandVersionList(Arrays.asList(brand("Chromium", v), brand("Google Chrome", v), brand("Not_A Brand", "24"))).setFullVersion(v + ".0.0.0")
                .setPlatform(phone ? "Android" : "Windows").setPlatformVersion(phone ? "10.0.0" : "15.0.0")
                .setArchitecture(phone ? "" : "x86").setBitness(phone ? UserAgentMetadata.BITNESS_DEFAULT : 64).setModel("").setMobile(phone).build());
        } catch (RuntimeException ignored) { }
    }

    private static UserAgentMetadata.BrandVersion brand(String name, String v) {
        return new UserAgentMetadata.BrandVersion.Builder().setBrand(name).setMajorVersion(v).setFullVersion(v + ".0.0.0").build();
    }

    /** The name for a file that a site sends. Safe to use as a file's name. */
    static String fileName(String url, String disposition, String mime) {
        String name = null;
        Matcher m = Pattern.compile("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;]+)", Pattern.CASE_INSENSITIVE).matcher(disposition == null ? "" : disposition);
        if (m.find()) try { name = URLDecoder.decode(m.group(2).trim().replace("\"", "").replace("+", "%2B"), m.group(1)); } catch (Exception ignored) { }
        if (name == null) name = URLUtil.guessFileName(url, disposition, mime);
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).replaceAll("[\\x00-\\x1f:*?\"<>|]", "").trim().replaceAll("^\\.+", "");
        if (name.isEmpty()) name = "קובץ";
        if (name.length() > 120) name = name.substring(0, 100) + (name.lastIndexOf('.') > name.length() - 12 ? name.substring(name.lastIndexOf('.')) : "");
        String type = mime == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(mime.split(";")[0].trim());
        return name.indexOf('.') < 0 && type != null ? name + "." + type : name;
    }
}
