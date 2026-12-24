package com.btbridge.mail;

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
import com.btbridge.link.BridgeException;
import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeState;
import com.btbridge.link.WebRequest;
import com.btbridge.link.WebResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * החיבור למחשב, דרך גשר בלוטוס: ערוץ לשירות gmail שבמחשב. קבצים מצורפים ותמונות מגיעים בבקשות רגילות של הגשר.
 * אין כאן שירות ואין התראה קבועה: ברקע הגשר מחזיק את האפליקציה פעילה.
 */
final class MailLink implements BridgeChannel.Listener, BridgeLink.Listener, BridgeLink.NotificationListener {
    interface Listener { void onLinkChanged(); }
    /** התשובה, או null והסיבה. בתהליכון הראשי. */
    interface Reply { void got(JSONObject o, String err); }

    static volatile MailLink self;
    private static final List<Listener> listeners = new ArrayList<>();
    private static WeakReference<Activity> asking;

    /** כמה זמן אפשר לבטל שליחה. */
    static final long UNDO = 5000;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BridgeLink link;
    private final BridgeChannel channel;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Map<Integer, Reply> waiting = new HashMap<>();
    private int next;

    private volatile boolean ok;
    /** החשבונות שמחוברים עכשיו במחשב. השני עשוי להיטען אחרי הראשון. */
    private volatile Set<String> okAccounts = Collections.emptySet();
    /** כמה פעמים ברצף המחשב לא הצליח לשלוח בגלל תקלה שתעבור: כל פעם מנסים קצת אחר כך. */
    private volatile int waits;
    /** כמה ניסיונות לתקלה שאולי תעבור, וכמה כשאין אינטרנט במחשב (בערך לילה שלם). */
    private static final int TRIES = 5, TRIES_OFFLINE = 200;
    private volatile String msg = "", loginUrl = "";
    volatile JSONArray pending = new JSONArray();

    private MailLink(Context c) {
        app = c;
        link = BridgeLink.get(c);
        link.addListener(this);
        link.setNotificationListener(this);
        channel = link.open("gmail", this);
    }

    static void start(Context c) { if (self == null) self = new MailLink(c); }

    static void listen(Listener l, boolean on) { if (on) { if (!listeners.contains(l)) listeners.add(l); } else listeners.remove(l); }

    // ---------------------------------------------------------------- מצב

    static boolean ready() { return self.channel.isOpen() && self.ok; }
    /** החשבון הזה מחובר במחשב, ואפשר לשלוח ממנו עכשיו. */
    static boolean ready(String acc) { MailLink s = self; return s != null && s.channel.isOpen() && s.ok && s.okAccounts.contains(acc); }

    /** מתי תישלח הודעה שמחכה, במשפט אחד. */
    static String when() {
        BridgeState s = bridge();
        if (self.channel.isOpen()) return "תישלח כשהמחשב יתחבר לג'ימייל";
        return s.code >= BridgeState.NO_COMPUTER && !s.background ? "תישלח כשהמחשב יתחבר והאפליקציה פתוחה" : "תישלח כשהמחשב יתחבר";
    }
    static BridgeState bridge() { return self.link.state(); }

    /** מה מפריע עכשיו, במשפט אחד, או null כשהכול עובד. */
    static String problem() {
        BridgeState s = bridge();
        if (!s.ready()) return s.code == BridgeState.NO_COMPUTER ? "אין חיבור למחשב. מוצג הדואר השמור" : s.text();
        if (!self.channel.isOpen()) return "מתחבר למחשב…";
        if (!self.ok) return self.msg.isEmpty() ? "המחשב מתחבר לג'ימייל…" : self.msg;
        return null;
    }

    /** מה אפשר לעשות עם זה מכאן, או null. */
    static String fixText() {
        BridgeState s = bridge();
        if (s.code == BridgeState.NOT_APPROVED) return "אישור";
        return s.ready() && self.channel.isOpen() && !self.ok && !self.loginUrl.isEmpty() ? "התחברות" : null;
    }

    static void fix(Activity a) {
        if (bridge().code == BridgeState.NOT_APPROVED) open(a, self.link.approvalIntent());
        else if (!self.loginUrl.isEmpty()) open(a, self.link.loginIntent(self.loginUrl));
    }

    static void addAccount(Activity a) {
        asking = new WeakReference<>(a);
        if (!self.channel.send("{\"t\":\"acc-add\"}")) toast(a, "אין חיבור למחשב");
    }

    /** מהרשימה כאן בלבד. בדפדפן שבמחשב החשבון נשאר מחובר. */
    static boolean removeAccount(int index) { return self.channel.send("{\"t\":\"acc-del\",\"i\":" + index + "}"); }

    static void setBackground(boolean on) { self.link.setBackground(on); }

    private static void open(Activity a, Intent i) {
        // startActivityForResult, ולא startActivity: רק כך הגשר יודע מי מבקש
        try { a.startActivityForResult(i, 20); } catch (ActivityNotFoundException e) { toast(a, "צריך לעדכן את גשר בלוטוס בטלפון"); }
    }

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }

    /** קישור, בדפדפן של גשר בלוטוס. */
    static void browse(Activity a, String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(BridgeLink.BRIDGE_PACKAGE)); }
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
        okAccounts = Collections.emptySet();
        waits = 0;
        msg = loginUrl = "";
        c.send("{\"t\":\"sync\"}");
        linkChanged();
    }

    @Override
    public void onClosed(BridgeChannel c, String why) {
        ok = false;
        okAccounts = Collections.emptySet();
        main.removeCallbacks(again);
        Store.get(app).outHold();
        List<Reply> all;
        synchronized (waiting) { all = new ArrayList<>(waiting.values()); waiting.clear(); }
        main.post(() -> { for (Reply r : all) r.got(null, "החיבור למחשב נותק"); });
        new Thread(() -> Store.get(app).saveNow()).start();
        linkChanged();
    }

    @Override
    public void onMessage(BridgeChannel c, JSONObject o) {
        Store st = Store.get(app);
        switch (o.optString("t")) {
            case "answer": {
                Reply r;
                synchronized (waiting) { r = waiting.remove(o.optInt("id")); }
                if (r instanceof Waiter) ((Waiter) r).code = o.optString("code");
                if (r != null) main.post(() -> { if (o.optBoolean("ok")) r.got(o, null); else r.got(null, o.optString("err", "שגיאה")); });
                break;
            }
            case "status": {
                JSONArray a = o.optJSONArray("accounts");
                Set<String> now = new HashSet<>();
                for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null && a.optJSONObject(i).optBoolean("ok")) now.add(a.optJSONObject(i).optString("k"));
                okAccounts = now;
                ok = o.optBoolean("ok");
                msg = o.optString("msg");
                loginUrl = o.optString("login");
                pending = o.optJSONArray("pending") == null ? new JSONArray() : o.optJSONArray("pending");
                if (a != null && a.length() > 0) st.setAccounts(a, pending.length() == 0);
                linkChanged();
                if (ok) flush();
                break;
            }
            case "rows": {
                Store.Account a = st.account(o.optString("acc"));
                if (a == null) break;
                List<JSONObject> got = st.news(a, o.optJSONArray("items"), o.optJSONArray("top"), o.optBoolean("all"));
                Notifier.news(app, a, got);
                break;
            }
            case "labels": {
                Store.Account a = st.account(o.optString("acc"));
                if (a != null) st.setLabels(a, o);
                break;
            }
            case "login":
                // חשבון נוסף: המחשב שמר לו מקום, ועכשיו מתחברים אליו
                main.post(() -> {
                    Activity a = asking == null ? null : asking.get();
                    asking = null;
                    if (a != null && !a.isFinishing()) open(a, link.loginIntent(o.optString("url")));
                });
                break;
        }
    }

    /** שולח בקשה. התשובה מגיעה תמיד, גם כשאין חיבור. */
    static void ask(String t, JSONObject o, Reply r) { self.request(t, o, r); }

    private void request(String t, JSONObject o, Reply r) {
        int id;
        synchronized (waiting) { id = ++next; waiting.put(id, r); }
        boolean sent = false;
        try { sent = channel.send(new JSONObject(o.toString()).put("t", t).put("id", id)); } catch (JSONException ignored) { }
        if (sent) {
            // המחשב עונה תמיד. זה רק למקרה שמשהו הלך לאיבוד
            main.postDelayed(() -> give(id, "המחשב לא ענה בזמן"), 5 * 60_000);
            return;
        }
        main.post(() -> give(id, "אין חיבור למחשב"));
    }

    private void give(int id, String err) {
        Reply r;
        synchronized (waiting) { r = waiting.remove(id); }
        if (r != null) r.got(null, err);
    }

    /** מי שמחכה לתשובה, וצריך לדעת גם איזו תקלה זו. */
    private abstract static class Waiter implements Reply { volatile String code = ""; }

    private static final class Failed extends IOException {
        final String code;
        Failed(String code, String why) { super(why); this.code = code; }
    }

    /** כמו {@link #ask}, ומחכה. לא מהתהליכון הראשי. */
    private JSONObject wait(String t, JSONObject o) throws IOException {
        CountDownLatch done = new CountDownLatch(1);
        JSONObject[] got = new JSONObject[1];
        String[] why = {"המחשב לא ענה בזמן"};
        Waiter w = new Waiter() { @Override public void got(JSONObject a, String err) { got[0] = a; if (err != null) why[0] = err; done.countDown(); } };
        request(t, o, w);
        try { done.await(6, TimeUnit.MINUTES); } catch (InterruptedException e) { throw new IOException("בוטל"); }
        if (got[0] == null) throw new Failed(w.code, why[0]);
        return got[0];
    }

    static void poll() { self.channel.send("{\"t\":\"poll\"}"); }

    // ---------------------------------------------------------------- מה שמחכה לג'ימייל

    /** מבצע פעולות ושולח דואר שמחכים, לפי הסדר, אם יש חיבור. */
    static void flush() { MailLink s = self; if (s != null) s.work.execute(s::flushNow); }

    private final Runnable again = MailLink::flush;

    private void flushNow() {
        Store st = Store.get(app);
        for (JSONObject a; ready() && (a = st.nextAct()) != null; ) {
            try { wait("act", a); }
            catch (IOException e) {
                if (!ready(a.optString("acc"))) continue; // נשאר, ויבוצע כשיחזור החיבור
                String why = e.getMessage();
                main.post(() -> toast(app, "הפעולה לא בוצעה: " + why));
                poll();
            }
            st.actDone(a);
        }
        long soon = Long.MAX_VALUE;
        for (JSONObject o : st.outAll()) {
            if (!ready()) return;
            if (!o.optString("state").equals("wait") || !ready(o.optString("acc"))) continue;
            long left = o.optLong("at") - System.currentTimeMillis();
            if (left > 0) { soon = Math.min(soon, left); continue; }
            sendOne(st, o);
        }
        if (soon != Long.MAX_VALUE) main.postDelayed(MailLink::flush, soon + 50);
    }

    private void sendOne(Store st, JSONObject o) {
        try {
            synchronized (o) {
                if (!o.optString("state").equals("wait")) return; // בוטל ברגע האחרון
                o.put("state", "sending");
            }
            st.outChanged();
            JSONArray files = o.optJSONArray("files");
            for (int i = 0; files != null && i < files.length(); i++) {
                JSONObject f = files.getJSONObject(i);
                if (f.has("path")) upload(o, f);
            }
            wait(o.optString("t"), o);
            waits = 0;
            st.outRemove(o);
            boolean draft = o.optString("t").equals("draft");
            if (!draft) { st.met(o.optJSONArray("to")); st.met(o.optJSONArray("cc")); st.met(o.optJSONArray("bcc")); }
            for (int i = 0; files != null && i < files.length(); i++) if (files.getJSONObject(i).has("path")) new File(files.getJSONObject(i).getString("path")).delete();
            main.post(() -> { toast(app, draft ? "הטיוטה נשמרה" : "ההודעה נשלחה"); for (Listener l : new ArrayList<>(listeners)) l.onLinkChanged(); });
        } catch (IOException | JSONException e) {
            String code = e instanceof Failed ? ((Failed) e).code : "";
            // המחשב כאן, והתקלה תעבור לבד: אין אינטרנט, או שהדפדפן והחשבון עוד מתאוששים
            boolean here = ready(o.optString("acc")), passes = code.equals("offline") || code.equals("slow") || code.equals("busy"), draft = o.optString("t").equals("draft");
            int tries = here ? o.optInt("tries") + 1 : o.optInt("tries");
            boolean later = !here || passes && tries < (code.equals("offline") ? TRIES_OFFLINE : TRIES);
            String wait = draft || o.optBoolean("asked") || Prefs.autoSend(app) ? "wait" : "held";
            try { o.put("tries", later ? tries : 0).put("err", later ? "" : e.getMessage()).put("state", later ? wait : "failed"); } catch (JSONException ignored) { }
            st.outChanged();
            if (later && here) {
                main.removeCallbacks(again);
                main.postDelayed(again, Math.min(300_000, 10_000L << Math.min(5, waits++)));
            }
            if (!later) main.post(() -> {
                if (!draft && listeners.isEmpty()) Notifier.failed(app, o, e.getMessage());
                else toast(app, (draft ? "הטיוטה לא נשמרה: " : "ההודעה לא נשלחה: ") + e.getMessage());
            });
        }
    }

    private void upload(JSONObject mail, JSONObject f) throws IOException, JSONException {
        File file = new File(f.getString("path"));
        if (!file.isFile()) throw new IOException("הקובץ " + f.optString("n") + " כבר לא נמצא");
        long size = file.length(), at = 0;
        byte[] b = new byte[192 * 1024];
        try (FileInputStream in = new FileInputStream(file)) {
            do {
                int n = 0;
                for (int r; n < b.length && (r = in.read(b, n, b.length - n)) > 0; ) n += r;
                JSONObject r = wait("up", new JSONObject().put("acc", mail.optString("acc")).put("key", f.getString("key")).put("name", f.optString("n")).put("ty", f.optString("ty"))
                        .put("off", at).put("data", Base64.encodeToString(b, 0, n, Base64.NO_WRAP)).put("end", at + n >= size));
                // המחשב כבר קיבל אותו בניסיון קודם
                at = r.optBoolean("have") ? size : at + n;
                f.put("sent", at);
                Store.get(app).outChanged();
            } while (at < size);
        }
    }

    // ---------------------------------------------------------------- קבצים ותמונות

    /** בקשה לקובץ של ג'ימייל (מתוך האתר, עם ההתחברות שבמחשב) או לתמונה מהרשת. לא מהתהליכון הראשי. */
    static WebResponse fetch(String url, int account) throws IOException {
        WebRequest r = new WebRequest(url);
        if ("mail.google.com".equals(Uri.parse(url).getHost())) r.inside().fromPage("https://mail.google.com/mail/u/" + account + "/feed/atom");
        return self.link.fetch(r);
    }

    interface Progress { void at(long n); }

    static void download(String url, int account, File to, Progress p) throws IOException {
        File t = new File(to.getPath() + ".part");
        try (WebResponse r = fetch(url, account)) {
            if (!r.ok()) throw new BridgeException(BridgeException.IO, "הקובץ לא התקבל (" + r.status + ")");
            try (FileOutputStream o = new FileOutputStream(t)) {
                byte[] b = new byte[16 * 1024];
                long all = 0;
                for (int n; (n = r.body.read(b)) > 0; ) { o.write(b, 0, n); all += n; if (p != null) p.at(all); }
            }
        }
        if (!t.renameTo(to)) throw new IOException("הקובץ לא נשמר");
    }

    // ---------------------------------------------------------------- מה שעשו במחשב עם התראה

    @Override
    public void onReply(String key, String text) { if (!text.trim().isEmpty()) ActionReceiver.reply(app, key, text.trim()); }

    @Override
    public void onOpen(String key) {
        // אנדרואיד לא תמיד מרשה לפתוח מסך מהרקע
        try { app.startActivity(Notifier.intent(app, key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    @Override
    public void onDismiss(String key) { Notifier.cancel(app, key); }
}
