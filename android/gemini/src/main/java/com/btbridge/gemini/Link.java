package com.btbridge.gemini;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Toast;

import com.btbridge.link.BridgeChannel;
import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeState;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * החיבור למחשב, דרך גשר בלוטוס: ערוץ לשירות gemini שבמחשב. אין כאן שירות ואין התראה קבועה: ברקע הגשר מחזיק את האפליקציה פעילה.
 */
final class Link implements BridgeChannel.Listener, BridgeLink.Listener, BridgeLink.NotificationListener {
    interface Listener { void onLinkChanged(); }
    /** התשובה, או null והסיבה. בתהליכון הראשי. */
    interface Reply { void got(JSONObject o, String err); }

    static volatile Link self;
    private static final List<Listener> listeners = new ArrayList<>();

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BridgeLink link;
    private final BridgeChannel channel;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Map<Integer, Reply> waiting = new HashMap<>();
    private int next;

    private volatile boolean ok;
    private volatile String msg = "", needs = "", loginUrl = "";
    /** כמה פעמים ברצף המחשב לא הצליח בגלל תקלה שתעבור: כל פעם מנסים קצת אחר כך. */
    private volatile int waits;
    /** כמה ניסיונות לתקלה שאולי תעבור, וכמה כשאין אינטרנט במחשב (בערך לילה שלם). */
    private static final int TRIES = 5, TRIES_OFFLINE = 200;

    private Link(Context c) {
        app = c;
        link = BridgeLink.get(c);
        link.addListener(this);
        link.setNotificationListener(this);
        channel = link.open("gemini", this);
    }

    static void start(Context c) { if (self == null) self = new Link(c); }

    static void listen(Listener l, boolean on) { if (on) { if (!listeners.contains(l)) listeners.add(l); } else listeners.remove(l); }

    static Context context() { return self.app; }

    // ---------------------------------------------------------------- מצב

    static boolean ready() { Link s = self; return s != null && s.channel != null && s.channel.isOpen() && s.ok; }
    static BridgeState bridge() { return self.link.state(); }

    /** מה מפריע עכשיו, במשפט אחד, או null כשהכול עובד. */
    static String problem() {
        BridgeState s = bridge();
        if (!s.ready()) return s.code == BridgeState.NO_COMPUTER ? "אין חיבור למחשב. מוצגות השיחות השמורות" : s.text();
        if (!self.channel.isOpen()) return "מתחבר למחשב…";
        if (!self.ok) return self.msg.isEmpty() ? "המחשב מתחבר לג'מיני…" : self.msg;
        return null;
    }

    /** מה אפשר לעשות עם זה מכאן, או null. */
    static String fixText() {
        BridgeState s = bridge();
        if (s.code == BridgeState.NOT_APPROVED) return "אישור";
        if (!s.ready() || !self.channel.isOpen() || self.ok || self.loginUrl.isEmpty()) return null;
        return self.needs.equals("consent") ? "פתיחה" : "התחברות";
    }

    static void fix(Activity a) {
        if (bridge().code == BridgeState.NOT_APPROVED) open(a, self.link.approvalIntent());
        else if (!self.loginUrl.isEmpty()) open(a, self.link.loginIntent(self.loginUrl));
    }

    /** מתי תישלח שאלה שמחכה, במשפט אחד. */
    static String when() {
        BridgeState s = bridge();
        if (self.channel.isOpen()) return self.ok ? "בתור" : "תישלח כשהמחשב יתחבר לג'מיני";
        return s.code >= BridgeState.NO_COMPUTER && !s.background ? "תישלח כשהמחשב יתחבר והאפליקציה פתוחה" : "תישלח כשהמחשב יתחבר";
    }

    static void setBackground(boolean on) { self.link.setBackground(on); }

    static void open(Activity a, Intent i) {
        // startActivityForResult, ולא startActivity: רק כך הגשר יודע מי מבקש
        try { a.startActivityForResult(i, 20); } catch (ActivityNotFoundException e) { toast(a, "צריך לעדכן את גשר בלוטוס בטלפון"); }
    }

    static Intent computerFiles() { return self.link.pickFileIntent(true); }

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }

    /** קישור, בדפדפן של גשר בלוטוס. */
    static void browse(Context a, String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(BridgeLink.BRIDGE_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (ActivityNotFoundException e) { toast(a, "אין דפדפן לקישור הזה"); }
    }

    private void linkChanged() { main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onLinkChanged(); }); }

    @Override
    public void onBridgeState(BridgeState s) {
        if (!s.computer.isEmpty()) Prefs.set(app, "pcName", s.computer);
        linkChanged();
    }

    // ---------------------------------------------------------------- הערוץ (הכול בתהליכון אחד שלו)

    @Override
    public void onOpen(BridgeChannel c) {
        ok = false;
        waits = 0;
        msg = needs = loginUrl = "";
        c.send("{\"t\":\"sync\"}");
        linkChanged();
    }

    @Override
    public void onClosed(BridgeChannel c, String why) {
        ok = false;
        main.removeCallbacks(again);
        List<Reply> all;
        synchronized (waiting) { all = new ArrayList<>(waiting.values()); waiting.clear(); }
        for (Reply r : all) if (r instanceof Waiter) r.got(null, "החיבור למחשב נותק"); else main.post(() -> r.got(null, "החיבור למחשב נותק"));
        Store.get(app).hold();
        linkChanged();
    }

    @Override
    public void onMessage(BridgeChannel c, JSONObject o) {
        switch (o.optString("t")) {
            case "answer": {
                Reply r;
                synchronized (waiting) { r = waiting.remove(o.optInt("id")); }
                if (r == null) break;
                if (r instanceof Waiter) ((Waiter) r).code = o.optString("code");
                Runnable give = () -> { if (o.optBoolean("ok")) r.got(o, null); else r.got(null, o.optString("err", "שגיאה")); };
                if (r instanceof Waiter) give.run(); else main.post(give);
                break;
            }
            case "status":
                ok = o.optBoolean("ok");
                msg = o.optString("msg");
                needs = o.optString("needs");
                loginUrl = o.optString("login");
                linkChanged();
                if (ok) flush();
                break;
            case "say":
                Store.get(app).said(o.optString("key"), o.optString("c"), o.optInt("from"), o.optString("a"), o.optString("m"));
                break;
        }
    }

    /** שולח בקשה. התשובה מגיעה תמיד, גם כשאין חיבור. */
    static void ask(String t, JSONObject o, Reply r) { self.request(t, o, r, 5); }

    private void request(String t, JSONObject o, Reply r, int minutes) {
        int id;
        synchronized (waiting) { id = ++next; waiting.put(id, r); }
        boolean sent = false;
        try { sent = channel.send(new JSONObject(o.toString()).put("t", t).put("id", id)); } catch (JSONException ignored) { }
        // המחשב עונה תמיד. ההמתנה היא רק למקרה שמשהו הלך לאיבוד
        if (sent) main.postDelayed(() -> give(id, "המחשב לא ענה בזמן"), minutes * 60_000L);
        else main.post(() -> give(id, "אין חיבור למחשב"));
    }

    private void give(int id, String err) {
        Reply r;
        synchronized (waiting) { r = waiting.remove(id); }
        if (r != null) r.got(null, err);
    }

    /** מי שמחכה בתהליכון אחר, וצריך לדעת גם איזו תקלה זו. */
    private abstract static class Waiter implements Reply { volatile String code = ""; }

    private static final class Failed extends IOException {
        final String code;
        Failed(String code, String why) { super(why); this.code = code; }
    }

    /** כמו {@link #ask}, ומחכה. לא מהתהליכון הראשי. */
    private JSONObject wait(String t, JSONObject o, int minutes) throws IOException {
        CountDownLatch done = new CountDownLatch(1);
        JSONObject[] got = new JSONObject[1];
        String[] why = {"המחשב לא ענה בזמן"};
        Waiter w = new Waiter() { @Override public void got(JSONObject a, String err) { got[0] = a; if (err != null) why[0] = err; done.countDown(); } };
        request(t, o, w, minutes);
        try { done.await(minutes + 1, TimeUnit.MINUTES); } catch (InterruptedException e) { throw new IOException("בוטל"); }
        if (got[0] == null) throw new Failed(w.code, why[0]);
        return got[0];
    }

    /** עומדים לכתוב שאלה: המחשב פותח את הדף המלא, כדי שהשליחה תהיה מהירה. לא יותר מפעם בדקה. */
    static void warm() {
        long now = System.currentTimeMillis();
        if (!ready() || now - warmed < 60_000) return;
        warmed = now;
        self.channel.send("{\"t\":\"warm\"}");
    }
    private static long warmed;

    // ---------------------------------------------------------------- רשימה ושיחה

    /** מביא את ראש הרשימה, או את ההמשך שלה. */
    static void list(boolean more, Reply r) {
        Store st = Store.get(self.app);
        String next = more ? st.more("") : "";
        JSONObject o = new JSONObject();
        try { o.put("n", 28).put("more", next == null ? "" : next); } catch (JSONException ignored) { }
        ask("list", o, (a, err) -> {
            if (a != null) st.gotChats(a.optJSONArray("items"), !more || next == null, a.optString("more"));
            r.got(a, err);
        });
    }

    static void chat(String c, boolean more, Reply r) {
        Store st = Store.get(self.app);
        String next = more ? st.more(c) : "";
        JSONObject o = new JSONObject();
        // מעט בכל פעם: שיחה ארוכה כבדה בבלוטוס
        try { o.put("c", c).put("n", bridge().wifi ? 10 : 5).put("more", next == null ? "" : next); } catch (JSONException ignored) { }
        ask("chat", o, (a, err) -> {
            if (a != null) st.gotTurns(c, a.optJSONArray("items"), !more || next == null, a.optString("more"));
            r.got(a, err);
        });
    }

    static void stop(JSONObject x) {
        try { ask("stop", new JSONObject().put("key", x.optString("key")), (a, err) -> { if (err != null) toast(self.app, err); }); } catch (JSONException ignored) { }
    }

    // ---------------------------------------------------------------- שאלות שמחכות

    /** שולח מה שמחכה, לפי הסדר, אם יש חיבור. */
    static void flush() { Link s = self; if (s != null) s.work.execute(s::flushNow); }

    private final Runnable again = Link::flush;

    private void flushNow() {
        Store st = Store.get(app);
        for (JSONObject x : st.outAll()) {
            if (!ready()) return;
            if (st.move(x, "wait", "sending")) sendOne(st, x);
        }
    }

    private void sendOne(Store st, JSONObject x) {
        try {
            JSONArray files = x.optJSONArray("files"), keys = new JSONArray();
            for (int i = 0; files != null && i < files.length(); i++) {
                JSONObject f = files.getJSONObject(i);
                upload(f);
                keys.put(f.getString("key"));
            }
            String c = x.optString("c");
            JSONObject a = wait("send", new JSONObject().put("key", x.getString("key")).put("c", Store.isNew(c) ? "" : c).put("q", x.optString("q")).put("files", keys).put("mode", x.optString("mode")), 21);
            waits = 0;
            JSONObject turn = a.getJSONObject("turn");
            st.answered(x, a.getString("c"), turn);
            main.post(() -> {
                if (!MainActivity.isShown(a.optString("c"))) Notifier.done(app, a.optString("c"), x.optString("q"), turn.optString("a"));
                // השם שג'מיני נתן לשיחה חדשה
                if (Store.isNew(c)) main.postDelayed(() -> list(false, (l, e) -> { }), 2500);
            });
        } catch (IOException | JSONException e) {
            String code = e instanceof Failed ? ((Failed) e).code : "";
            if (code.equals("stopped")) { st.drop(x); return; }
            // המחשב כאן, והתקלה תעבור לבד: אין אינטרנט, או שהדפדפן עוד מתאושש
            boolean here = ready(), passes = code.equals("offline") || code.equals("slow") || code.equals("busy") || code.equals("login") || code.equals("consent");
            int tries = here ? x.optInt("tries") + 1 : x.optInt("tries");
            boolean later = !here || passes && tries < (code.equals("offline") ? TRIES_OFFLINE : TRIES);
            try { x.put("tries", later ? tries : 0); } catch (JSONException ignored) { }
            st.set(x, later ? "wait" : "failed", later ? "" : e.getMessage());
            if (later && here) {
                main.removeCallbacks(again);
                main.postDelayed(again, Math.min(300_000, 10_000L << Math.min(5, waits++)));
            }
            if (!later) main.post(() -> { if (!MainActivity.isShown(x.optString("c"))) Notifier.failed(app, x.optString("c"), x.optString("q"), e.getMessage()); });
        }
    }

    private void upload(JSONObject f) throws IOException, JSONException {
        File file = new File(f.getString("path"));
        if (!file.isFile()) throw new IOException("הקובץ " + f.optString("n") + " כבר לא נמצא");
        long size = file.length(), at = 0;
        byte[] b = new byte[192 * 1024];
        try (FileInputStream in = new FileInputStream(file)) {
            do {
                int n = 0;
                for (int r; n < b.length && (r = in.read(b, n, b.length - n)) > 0; ) n += r;
                JSONObject r = wait("up", new JSONObject().put("key", f.getString("key")).put("name", f.optString("n")).put("ty", f.optString("ty"))
                        .put("off", at).put("data", Base64.encodeToString(b, 0, n, Base64.NO_WRAP)).put("end", at + n >= size), 5);
                // המחשב כבר קיבל אותו בניסיון קודם
                at = r.optBoolean("have") ? size : at + n;
            } while (at < size);
        }
    }

    // ---------------------------------------------------------------- מה שעשו במחשב עם התראה

    @Override public void onReply(String key, String text) { }

    @Override
    public void onOpen(String key) {
        // אנדרואיד לא תמיד מרשה לפתוח מסך מהרקע
        try { app.startActivity(Notifier.intent(app, key)); } catch (Exception ignored) { }
    }

    @Override public void onDismiss(String key) { Notifier.cancel(app, key); }
}
