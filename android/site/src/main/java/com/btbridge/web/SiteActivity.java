package com.btbridge.web;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeProxy;
import com.btbridge.link.BridgeState;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * An app that is one site. The page is drawn here, and everything it asks for comes from the computer, through "גשר בלוטוס" that is
 * installed on the same phone ({@link BridgeLink#proxy}). Which site it is, is written in assets/site.json when the app is made.
 * With "there" it draws nothing: the site opens in the computer's separate browser, with the sign-ins that it has.
 */
public final class SiteActivity extends Activity implements BridgeLink.Listener {
    private static final int APPROVE = 1, FILES = 2, STORAGE = 3;
    /** How far (dp) the finger pulls the page down to refresh it, as in the bridge's own browser. */
    private static final int PULL_DP = 110;

    private final ExecutorService pool = Executors.newCachedThreadPool();
    /** The page, and above it the windows that it opened. The last one is seen. */
    private final List<PageView> pages = new ArrayList<>();
    private BridgeLink link;
    private BridgeProxy proxy;
    /** Being asked for now. */
    private boolean asking;

    private String url = "";
    private boolean there, phone, only;

    private FrameLayout stage;
    private ProgressBar progress;
    private TextView note;
    private Runnable onNote;
    private ScrollView message;
    private TextView messageTitle, messageText;
    private Button messageButton, messageOther;
    /** A film over the whole screen. */
    private View film;
    private WebChromeClient.CustomViewCallback filmOver;
    private ValueCallback<Uri[]> files;
    private Runnable afterStorage;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            JSONObject o = new JSONObject(read("site.json"));
            url = o.getString("url");
            there = o.optBoolean("there");
            phone = o.optBoolean("phone");
            only = o.optBoolean("only");
        } catch (Exception e) { url = ""; }
        build();
        if (!Pages.isWeb(url)) { say("האפליקציה לא תקינה", "צריך ליצור אותה מחדש.", null, null, null, null); return; }
        if (there) { openThere(); return; }
        link = BridgeLink.get(this);
        link.addListener(this);
        link.acquire(this);
        onBridgeState(link.state());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (there) openThere();
    }

    @Override
    protected void onPause() {
        super.onPause();
        for (WebView w : pages) w.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!pages.isEmpty()) top().onResume();
    }

    @Override
    protected void onDestroy() {
        if (files != null) files.onReceiveValue(null);
        for (PageView w : pages) { stage.removeView(w); w.destroy(); }
        pages.clear();
        if (link != null) { link.removeListener(this); link.release(this); }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ the way to the computer

    @Override
    public void onBridgeState(BridgeState s) {
        if (isFinishing()) return;
        if (s.ready()) {
            say(null);
            if (proxy == null || pages.isEmpty() || top().failed != null) busy("מתחבר למחשב…");
            else hideMessage();
            connect();
            return;
        }
        // What is already seen stays, and goes on when the computer is back.
        if (!pages.isEmpty() && top().failed == null && proxy != null && s.code != BridgeState.NOT_APPROVED) {
            say(s.code == BridgeState.CONNECTING ? null : s.text() + ". הדף יחזור לפעול כשהחיבור יחזור.");
            return;
        }
        switch (s.code) {
            case BridgeState.CONNECTING: busy("מתחבר…"); break;
            case BridgeState.NOT_APPROVED:
                say("אישור חד-פעמי", "כדי שהאתר ייפתח דרך המחשב, צריך לאשר את האפליקציה הזו בגשר בלוטוס.", "אשר", this::approve, null, null);
                break;
            case BridgeState.NOT_INSTALLED:
                say("חסר גשר בלוטוס", "האתר נפתח דרך המחשב, בעזרת האפליקציה \"גשר בלוטוס\". צריך להתקין אותה בטלפון, ואת התוכנה שלה במחשב.", null, null, null, null);
                break;
            case BridgeState.NO_COMPUTER:
                say("אין מחשב מחובר", "צריך לחבר את הטלפון למחשב בגשר בלוטוס. אחרי החיבור האתר ייפתח כאן לבד.", "פתח את גשר בלוטוס", this::openBridge, null, null);
                break;
            default: say("האתר לא נפתח", s.text() + ".", null, null, null, null);
        }
    }

    private void approve() {
        try { startActivityForResult(link.approvalIntent(), APPROVE); }
        catch (ActivityNotFoundException e) { toast("צריך לעדכן את גשר בלוטוס בטלפון"); }
    }

    private void openBridge() {
        Intent i = getPackageManager().getLaunchIntentForPackage(BridgeLink.BRIDGE_PACKAGE);
        if (i != null) startActivity(i);
    }

    /** Asks for the proxy, also when there is one: after a break it may be another. */
    private void connect() {
        if (asking) return;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            say("רכיב הדפדפן של הטלפון ישן", "צריך לעדכן אותו (\"Android System WebView\"), או לפתוח את האתר בדפדפן שבמחשב.",
                "פתח בדפדפן שבמחשב", this::openThere, null, null);
            return;
        }
        asking = true;
        pool.execute(() -> {
            BridgeProxy p = null;
            String why = "";
            try { p = link.proxy(); } catch (IOException e) { why = e.getMessage(); }
            BridgeProxy got = p;
            String text = why;
            runOnUiThread(() -> {
                asking = false;
                if (isDestroyed()) return;
                // Not ready any more: its own words are already on the screen.
                if (got == null) { if (link.state().ready()) say("האתר לא נפתח", text + ".", "נסה שוב", this::connect, null, null); }
                else use(got);
            });
        });
    }

    private void use(BridgeProxy p) {
        if (p.same(proxy)) { go(); return; }
        proxy = p;
        // Without the last call, addresses of the phone itself would go around it.
        ProxyConfig c = new ProxyConfig.Builder().addProxyRule("http://" + p.host + ":" + p.port).removeImplicitRules().build();
        try {
            ProxyController.getInstance().setProxyOverride(c, Runnable::run, () -> runOnUiThread(() -> { if (!isDestroyed()) go(); }));
        } catch (RuntimeException e) {
            proxy = null;
            say("האתר לא נפתח", "רכיב הדפדפן של הטלפון לא קיבל את ההגדרה.", "נסה שוב", this::connect, "פתח בדפדפן שבמחשב", this::openThere);
        }
    }

    /** There is a way out: opens the site, or what didn't open before. */
    private void go() {
        if (pages.isEmpty()) add(new PageView(this)).load(url);
        else if (top().failed != null) top().load(top().failed);
        else hideMessage();
    }

    // ------------------------------------------------------------------ the site in the computer's own browser

    private void openThere() {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClassName(BridgeLink.BRIDGE_PACKAGE, "com.btbridge.app.SiteActivity")
            .putExtra("there", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            if (there) finish();
        } catch (ActivityNotFoundException | SecurityException e) {
            say("חסר גשר בלוטוס", "האתר נפתח בדפדפן שבמחשב, בעזרת האפליקציה \"גשר בלוטוס\". צריך להתקין אותה בטלפון, או לעדכן אותה.", "נסה שוב", this::openThere, null, null);
        }
    }

    // ------------------------------------------------------------------ pages

    private PageView top() { return pages.get(pages.size() - 1); }

    private PageView add(PageView w) {
        if (!pages.isEmpty()) { top().onPause(); top().setVisibility(View.GONE); }
        pages.add(w);
        stage.addView(w, new FrameLayout.LayoutParams(-1, -1));
        Pages.prepare(w, phone);
        w.setWebViewClient(new Client(w));
        w.setWebChromeClient(new Chrome(w));
        w.setDownloadListener((link, agent, disposition, mime, length) -> {
            download(link, agent, disposition, mime, w.getUrl());
            // A window that was opened only for the file has nothing to show.
            if (w.getUrl() == null && pages.size() > 1) close(w);
        });
        w.onPull = (px, up) -> {
            boolean far = px >= PULL_DP * getResources().getDisplayMetrics().density;
            say(far && !up ? "לשחרר כדי לרענן" : null);
            if (far && up) w.reload();
        };
        return w;
    }

    private void close(PageView w) {
        if (pages.size() < 2 || !pages.remove(w)) return;
        stage.removeView(w);
        w.stopLoading();
        // Not right now: the page itself may be the one that asked to close, and is still in the middle of it.
        stage.post(w::destroy);
        top().setVisibility(View.VISIBLE);
        top().onResume();
        progress.setVisibility(View.GONE);
        say(null);
        hideMessage();
    }

    @Override
    public void onBackPressed() {
        if (film != null) filmOver.onCustomViewHidden();
        else if (pages.isEmpty()) super.onBackPressed();
        else if (top().canGoBack()) { top().failed = null; hideMessage(); top().goBack(); }
        else if (pages.size() > 1) close(top());
        else moveTaskToBack(true);
    }

    /** One page. */
    @SuppressLint("ViewConstructor")
    private static final class PageView extends PullView {
        /** The address that didn't open. */
        String failed;
        /** The last one that was asked for, and how many times the proxy asked for its password since. */
        String asked = "";
        int logins;

        PageView(Activity a) { super(a); }

        void load(String to) {
            failed = null;
            asked = to;
            loadUrl(to);
        }
    }

    private final class Client extends WebViewClient {
        private final PageView w;

        Client(PageView w) { this.w = w; }

        /** True: it isn't opened here. */
        private boolean leads(String to, boolean tapped) {
            if (!Pages.isWeb(to)) {
                String l = to.toLowerCase(java.util.Locale.ROOT);
                if (l.startsWith("about:") || l.startsWith("blob:") || l.startsWith("data:") || l.startsWith("javascript:")) return false;
                outside(to, tapped);
                return true;
            }
            if (only && !Pages.sameSite(url, to)) {
                if (tapped) toast("הקישור מוביל לאתר אחר, והוא לא נפתח באפליקציה הזו");
                return true;
            }
            w.asked = to;
            w.failed = null;
            return false;
        }

        // Called from Android 7.0; the other one before it.
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return r.isForMainFrame() && leads(r.getUrl().toString(), Build.VERSION.SDK_INT < 24 || r.hasGesture());
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView v, String to) { return leads(to, true); }

        @Override
        public void onPageStarted(WebView v, String at, Bitmap icon) {
            if (at.equals(w.failed)) return;
            w.failed = null;
            if (w != top()) return;
            hideMessage();
            progress.setVisibility(View.VISIBLE);
            // Said before a name and a password are typed for nothing.
            if (Pages.host(at).equals("accounts.google.com"))
                say("גוגל לא מאפשרת להתחבר כאן לחשבון. הקש כאן כדי לפתוח את האתר בדפדפן שבמחשב.", SiteActivity.this::openThere);
            else say(null);
        }

        @Override
        public void onPageFinished(WebView v, String at) {
            w.logins = 0;
            if (w == top()) progress.setVisibility(View.GONE);
        }

        private void failed(String at, String why) {
            w.failed = at;
            if (w != top()) return;
            progress.setVisibility(View.GONE);
            say("האתר לא נפתח", why + ".", "נסה שוב", () -> { busy("טוען…"); w.load(at); }, "פתח בדפדפן שבמחשב", SiteActivity.this::openThere);
        }

        /** Only of the page itself; on every Android version. */
        @Override
        public void onReceivedError(WebView v, int code, String description, String address) {
            String at = address == null || address.isEmpty() ? w.asked : address;
            boolean certificate = code == ERROR_FAILED_SSL_HANDSHAKE;
            failed(at, code == ERROR_TIMEOUT ? "האתר לא ענה בזמן" : certificate ? UNTRUSTED : "החיבור לאתר נקטע");
            // The component only knows that there was no connection. The bridge knows why.
            pool.execute(() -> {
                String why = link.proxyProblem(Pages.host(at));
                if (why != null) runOnUiThread(() -> { if (!isDestroyed() && at.equals(w.failed)) failed(at, why.replaceAll("\\.+$", "")); });
            });
        }

        /** Never goes on in spite of it: whoever stands in the middle could read everything, passwords too. */
        @Override
        public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
            h.cancel();
            // Something inside a page that is otherwise fine is only missing from it.
            if (!Pages.host(e.getUrl()).equals(Pages.host(w.asked)) && w.getProgress() > 10) return;
            failed(w.asked.isEmpty() ? e.getUrl() : w.asked, e.getPrimaryError() == SslError.SSL_UNTRUSTED ? UNTRUSTED : "התעודה של האתר לא תקינה");
        }

        @Override
        public void onReceivedHttpAuthRequest(WebView v, HttpAuthHandler h, String host, String realm) {
            BridgeProxy p = proxy;
            if (p != null && p.asks(host, realm)) {
                // Refused again and again: the proxy is a new one, and this is still about the old.
                if (++w.logins > 20) h.cancel(); else h.proceed(p.user, p.password);
            } else if (w == top()) signIn(host, h);
            else h.cancel();
        }

        @Override
        public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            // The phone was short of memory. Without this the whole app would end.
            String at = Pages.isWeb(w.asked) ? w.asked : url;
            for (PageView p : pages) { stage.removeView(p); p.destroy(); }
            pages.clear();
            say("הדף נסגר", "לא נשאר מספיק זיכרון בטלפון.", "פתח שוב", () -> { busy("טוען…"); add(new PageView(SiteActivity.this)).load(at); }, null, null);
            return true;
        }
    }

    private static final String UNTRUSTED = "הטלפון לא מכיר את מי שחתם על התעודה של האתר. זה קורה כשבמחשב פועל סינון שהאפליקציה לא מכירה";

    private final class Chrome extends WebChromeClient {
        private final PageView w;

        Chrome(PageView w) { this.w = w; }

        @Override
        public void onProgressChanged(WebView v, int percent) { if (w == top()) progress.setProgress(percent); }

        @Override
        public boolean onCreateWindow(WebView v, boolean dialog, boolean tapped, Message result) {
            // Windows that a page opens by itself are advertisements.
            if (!tapped || pages.size() > 5) return false;
            ((WebView.WebViewTransport) result.obj).setWebView(add(new PageView(SiteActivity.this)));
            result.sendToTarget();
            return true;
        }

        @Override
        public void onCloseWindow(WebView v) { close(w); }

        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> answer, FileChooserParams p) {
            if (files != null) files.onReceiveValue(null);
            files = answer;
            Intent ask = p.createIntent();
            if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) ask.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try { startActivityForResult(ask, FILES); return true; }
            catch (ActivityNotFoundException e) { files = null; toast("אין בטלפון אפליקציה לבחירת קבצים"); return false; }
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback done) {
            if (film != null) { done.onCustomViewHidden(); return; }
            film = view;
            filmOver = done;
            view.setBackgroundColor(Color.BLACK);
            ((ViewGroup) getWindow().getDecorView()).addView(view, new FrameLayout.LayoutParams(-1, -1));
            view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        @Override
        public void onHideCustomView() {
            if (film != null) ((ViewGroup) film.getParent()).removeView(film);
            film = null;
            filmOver = null;
        }
    }

    /** A page led out of the web: to the phone's dialer or mail, only by the user's own tap. Never opens an app of the page's choice. */
    private void outside(String to, boolean tapped) {
        String scheme = to.substring(0, Math.max(0, to.indexOf(':'))).toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("intent")) {
            String web = null;
            try { web = Intent.parseUri(to, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url"); } catch (java.net.URISyntaxException ignored) { }
            if (web != null && Pages.isWeb(web) && (!only || Pages.sameSite(url, web))) { top().load(web); return; }
        }
        if (!tapped) return;
        String action = scheme.equals("tel") ? Intent.ACTION_DIAL : scheme.equals("mailto") || scheme.startsWith("sms") ? Intent.ACTION_SENDTO
            : scheme.equals("geo") ? Intent.ACTION_VIEW : null;
        if (action == null) { toast("הקישור הזה פותח אפליקציה, והוא לא נפתח מכאן"); return; }
        try { startActivity(new Intent(action, Uri.parse(to))); } catch (ActivityNotFoundException e) { toast("אין בטלפון אפליקציה שפותחת את הקישור הזה"); }
    }

    private void signIn(String host, HttpAuthHandler h) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        EditText name = new EditText(this), pass = new EditText(this);
        name.setHint("שם משתמש");
        name.setSingleLine();
        pass.setHint("סיסמה");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(name);
        box.addView(pass);
        new AlertDialog.Builder(this).setTitle("האתר " + host + " מבקש שם וסיסמה").setView(box)
            .setPositiveButton("התחבר", (d, n) -> h.proceed(name.getText().toString(), pass.getText().toString()))
            .setNegativeButton("ביטול", (d, n) -> h.cancel()).setOnCancelListener(d -> h.cancel()).show();
    }

    // ------------------------------------------------------------------ files

    private void download(String link, String agent, String disposition, String mime, String page) {
        if (!Pages.isWeb(link)) { toast("הקובץ הזה נוצר בתוך הדף, ואי אפשר להוריד אותו מכאן"); return; }
        BridgeProxy p = proxy;
        if (p == null) { toast("אין מחשב מחובר"); return; }
        Runnable start = () -> {
            String name = Pages.fileName(link, disposition, mime);
            toast("יורד: " + name);
            pool.execute(() -> {
                String said;
                try { said = "הקובץ בהורדות: " + Files.fetch(getApplicationContext(), p, link, name, mime, agent, page); }
                catch (Exception e) { said = "הקובץ לא ירד: " + (e.getMessage() == null ? "שגיאה" : e.getMessage()); }
                String text = said;
                runOnUiThread(() -> toast(text));
            });
        };
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            afterStorage = start;
            requestPermissions(new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE }, STORAGE);
        } else start.run();
    }

    @Override
    public void onRequestPermissionsResult(int what, String[] names, int[] answers) {
        super.onRequestPermissionsResult(what, names, answers);
        Runnable r = afterStorage;
        if (what != STORAGE || r == null) return;
        afterStorage = null;
        if (answers.length > 0 && answers[0] == PackageManager.PERMISSION_GRANTED) r.run();
        else toast("בלי ההרשאה הזו אי אפשר לשמור קבצים");
    }

    @Override
    protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what != FILES || files == null) return;
        Uri[] all = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                all = new Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < all.length; i++) all[i] = data.getClipData().getItemAt(i).getUri();
            } else all = WebChromeClient.FileChooserParams.parseResult(result, data);
        }
        files.onReceiveValue(all);
        files = null;
    }

    // ------------------------------------------------------------------ the screen

    private void build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        note = new TextView(this);
        note.setPadding(dp(12), dp(8), dp(12), dp(8));
        note.setTextColor(0xFF1E3A8A);
        note.setBackgroundColor(0xFFDBEAFE);
        note.setVisibility(View.GONE);
        note.setOnClickListener(v -> { if (onNote != null) onNote.run(); });
        column.addView(note, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout middle = new FrameLayout(this);
        stage = new FrameLayout(this);
        middle.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE);
        // The bar itself stands in the middle of its height.
        FrameLayout.LayoutParams thin = new FrameLayout.LayoutParams(-1, dp(12), Gravity.TOP);
        thin.topMargin = -dp(5);
        middle.addView(progress, thin);
        column.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.CENTER);
        words.setPadding(dp(24), dp(24), dp(24), dp(24));
        messageTitle = new TextView(this);
        messageTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        messageTitle.setTextColor(0xFF111827);
        messageTitle.setGravity(Gravity.CENTER);
        messageText = new TextView(this);
        messageText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        messageText.setTextColor(0xFF374151);
        messageText.setGravity(Gravity.CENTER);
        messageText.setPadding(0, dp(12), 0, dp(16));
        messageButton = new Button(this);
        messageOther = new Button(this, null, android.R.attr.borderlessButtonStyle);
        for (TextView v : new TextView[] { messageTitle, messageText, messageButton, messageOther }) words.addView(v, new LinearLayout.LayoutParams(-2, -2));
        message = new ScrollView(this);
        message.setFillViewport(true);
        message.setBackgroundColor(Color.WHITE);
        message.setClickable(true);
        message.addView(words, new FrameLayout.LayoutParams(-1, -2));
        message.setVisibility(View.GONE);
        root.addView(message, new FrameLayout.LayoutParams(-1, -1));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        // The page decides for itself.
        stage.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        setContentView(root);
    }

    private void say(String title, String text, String button, Runnable onButton, String other, Runnable onOther) {
        messageTitle.setText(title);
        messageText.setText(text);
        set(messageButton, button, onButton);
        set(messageOther, other, onOther);
        message.setVisibility(View.VISIBLE);
    }

    private static void set(Button b, String text, Runnable r) {
        b.setVisibility(text == null ? View.GONE : View.VISIBLE);
        b.setText(text);
        b.setOnClickListener(r == null ? null : v -> r.run());
    }

    private void busy(String text) { say(getTitle().toString(), text, null, null, null, null); }

    private void hideMessage() { message.setVisibility(View.GONE); }

    /** A line above the page. Null takes it away. */
    private void say(String line) { say(line, null); }

    private void say(String line, Runnable onTap) {
        note.setText(line);
        onNote = onTap;
        note.setVisibility(line == null ? View.GONE : View.VISIBLE);
    }

    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private String read(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) all.write(b, 0, n);
            return all.toString("UTF-8");
        }
    }
}
