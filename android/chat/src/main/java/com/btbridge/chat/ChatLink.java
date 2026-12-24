// מבוסס על ביטיצ'אט מאת DHOC979, ‏https://github.com/Xnet2/btchat (קומיט b10de22), באישור היוצר.
package com.btbridge.chat;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.btbridge.link.BridgeChannel;
import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeState;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import com.btbridge.chat.Model.Chat;
import com.btbridge.chat.Model.Msg;

/**
 * החיבור למחשב, דרך גשר בלוטוס: ערוץ לשירות gchat שבמחשב. מחליף את שירות הבלוטות' של ביטיצ'אט.
 * אין כאן שירות ואין התראה קבועה: ברקע הגשר מחזיק את האפליקציה פעילה.
 */
final class ChatLink implements BridgeChannel.Listener, BridgeLink.Listener, BridgeLink.NotificationListener {
    interface Listener { void onLinkChanged(); }

    /** תשובה לבקשת טעינת הודעות (פתיחת צ'אט או הודעות קודמות). */
    interface LoadCallback { void loaded(String gid, boolean older, boolean more, String err); }

    static volatile ChatLink self;
    static volatile Listener listener;
    static volatile LoadCallback loadCallback;

    /** תשובה לבקשת הצ'אט האישי עם משתמש (g ריק = אין צ'אט כזה). */
    interface DmCallback { void dm(String user, String gid, String err); }
    static volatile DmCallback dmCallback;

    static boolean findDm(String chatGid, String user) {
        return send(json("t", "dm", "g", chatGid, "u", user));
    }

    /** מה שהמחשב יודע לעשות (ChatService.Version). 0 = לא מחובר, או גרסה ישנה שלא אומרת. */
    static volatile int pcVersion;
    static final String OLD_PC = "צריך לעדכן את גשר בלוטוס במחשב";

    /** תשובה אחת לבקשה אחת, בתהליכון הראשי. מכל סוג מחכים לתשובה אחת בכל רגע. */
    interface Reply { void got(JSONObject o); }
    private static final java.util.Map<String, Reply> waiting = new java.util.concurrent.ConcurrentHashMap<>();

    /** בקשה מהסוג החדש. מחזיר למה היא לא יצאה, או null כשהיא יצאה. */
    static String ask(String type, String gid, Reply reply, Object... more) {
        if (!connected()) return "אין חיבור למחשב";
        if (pcVersion < 2) return Store.googleOk ? OLD_PC : "המחשב עוד מתחבר לגוגל צ'אט";
        Object[] kv = new Object[more.length + 4];
        kv[0] = "t"; kv[1] = type; kv[2] = "g"; kv[3] = gid;
        System.arraycopy(more, 0, kv, 4, more.length);
        String answer = type.equals("hide") ? "hidden" : type.equals("me-set") ? "me" : type;
        if (reply != null) waiting.put(answer, reply);
        return send(json(kv)) ? null : "אין חיבור למחשב";
    }

    /** אפשר לשלוח עכשיו לצ'אט הזה: המחשב מחובר, והחשבון שלו מחובר בו. */
    static boolean ready(Context c, String gid) {
        if (!connected() || !Store.googleOk) return false;
        int bar = gid.indexOf('|');
        JSONObject a = bar > 0 ? Store.account(c, gid.substring(0, bar)) : null;
        return a == null || a.optBoolean("ok", true);
    }

    /** חשבונות שעוד לא מחוברים במחשב: [{i, st, login}]. */
    static volatile JSONArray pending;
    /** הדף שבו צריך להתחבר כדי שיהיה צ'אט, או ריק. */
    static volatile String loginUrl = "";
    /** המסך שביקש להוסיף חשבון, עד שהמחשב עונה. */
    private static WeakReference<Activity> asking;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BridgeLink link;
    private final BridgeChannel channel;

    private ChatLink(Context c) {
        app = c;
        link = BridgeLink.get(c);
        link.addListener(this);
        link.setNotificationListener(this);
        channel = link.open("gchat", this);
    }

    /** פעם אחת, כשהאפליקציה מתחילה (ChatApp). */
    static void start(Context c) { if (self == null) self = new ChatLink(c); }

    static boolean connected() { return self != null && self.channel.isOpen(); }

    static BridgeState bridge() { return BridgeLink.get(self.app).state(); }

    // ---------------------------------------------------------------- מצב

    /** מה מפריע עכשיו, במשפט אחד, או null כשהכול עובד. */
    static String problem() {
        BridgeState s = bridge();
        if (!s.ready()) return s.code == BridgeState.NO_COMPUTER ? "אין חיבור למחשב. מוצגות ההודעות השמורות" : s.text();
        if (!connected()) return "מתחבר למחשב…";
        if (!Store.googleOk) return Store.googleMsg.length() > 0 ? Store.googleMsg : "המחשב מתחבר לגוגל צ'אט…";
        return null;
    }

    /** יש מה לעשות עם זה מכאן. */
    static boolean canFix() {
        BridgeState s = bridge();
        return s.code == BridgeState.NOT_APPROVED || s.ready() && connected() && !Store.googleOk && loginUrl.length() > 0;
    }

    static void fix(Activity a) {
        if (bridge().code == BridgeState.NOT_APPROVED) open(a, self.link.approvalIntent());
        else if (loginUrl.length() > 0) login(a, loginUrl);
    }

    /** מסך של גשר בלוטוס שבו מתחברים לחשבון: בחלון חד-פעמי במחשב, או מהטלפון. */
    static void login(Activity a, String url) { open(a, self.link.loginIntent(url)); }

    static void addAccount(Activity a) {
        asking = new WeakReference<>(a);
        if (!send(json("t", "acc-add"))) Toast.makeText(a, "אין חיבור למחשב", Toast.LENGTH_SHORT).show();
    }

    /** מהרשימה כאן בלבד. בדפדפן שבמחשב החשבון נשאר מחובר. */
    static boolean removeAccount(int index) { return send(json("t", "acc-del", "i", index)); }

    static void setBackground(boolean on) { self.link.setBackground(on); }

    private static void open(Activity a, Intent i) {
        // startActivityForResult, ולא startActivity: רק כך הגשר יודע מי מבקש
        try { a.startActivityForResult(i, 20); }
        catch (ActivityNotFoundException e) { Toast.makeText(a, "צריך לעדכן את גשר בלוטוס בטלפון", Toast.LENGTH_LONG).show(); }
    }

    /** קישור, בדפדפן של גשר בלוטוס. */
    static boolean browse(Activity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(BridgeLink.BRIDGE_PACKAGE));
            return true;
        } catch (ActivityNotFoundException e) { return false; }
    }

    private void linkChanged() {
        main.post(() -> {
            Listener l = listener;
            if (l != null) l.onLinkChanged();
        });
    }

    @Override
    public void onBridgeState(BridgeState s) {
        if (s.computer.length() > 0) Prefs.setPcName(app, s.computer);
        linkChanged();
    }

    // ---------------------------------------------------------------- הערוץ (הכול בתהליכון אחד שלו)

    @Override
    public void onOpen(BridgeChannel c) {
        Store.googleOk = false;
        Store.googleMsg = "";
        loginUrl = "";
        waits = 0;
        synchronized (mediaQueue) { mediaQueue.clear(); mediaInFlight = 0; }
        Pics.loading.clear();
        // המחשב משלים לפי זה מה שהוחמץ
        try { c.send(new JSONObject().put("t", "sync").put("known", Store.get(app).known())); } catch (org.json.JSONException ignored) { }
        linkChanged();
        Vid.resume();
    }

    @Override
    public void onMessage(BridgeChannel c, JSONObject o) {
        try { onLine(o); } catch (Exception e) { android.util.Log.w("BridgeChat", e); }
    }

    @Override
    public void onClosed(BridgeChannel c, String why) {
        synchronized (mediaQueue) { mediaQueue.clear(); mediaInFlight = 0; }
        Pics.loading.clear();
        Vid.linkLost();
        Store.googleOk = false;
        pcVersion = 0;
        waiting.clear();
        Store.presence.clear();
        main.removeCallbacks(again);
        Uploads.linkLost(app);
        Store.get(app).failSending("החיבור למחשב נותק");
        Store.get(app).saveNow();
        linkChanged();
    }

    // ---------------------------------------------------------------- מה שעשו במחשב עם התראה

    @Override
    public void onReply(String gid, String text) { if (text.trim().length() > 0) ReplyReceiver.reply(app, gid, text.trim()); }

    @Override
    public void onOpen(String gid) {
        // אנדרואיד לא תמיד מרשה לפתוח מסך מהרקע
        try { app.startActivity(new Intent(app, ChatActivity.class).putExtra("g", gid).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    @Override
    public void onDismiss(String gid) { Notifier.cancel(app, gid); }

    // ---------------------------------------------------------------- בקשות מהממשק

    static boolean open(String gid) {
        return send(json("t", "open", "g", gid));
    }

    static boolean older(String gid, long before) {
        return send(json("t", "older", "g", gid, "before", before));
    }

    /** צ'אט פתוח על המסך: בדיקה קלה מדי פעם, כדי שהודעות שנמחקו בגוגל צ'אט ייעלמו גם כאן. */
    static boolean check(String gid) {
        return send(json("t", "chk", "g", gid));
    }

    /** תשובה לבקשת פרטי מרחב (תיאור וכללים). */
    interface InfoCallback { void info(String gid, String err); }
    static volatile InfoCallback infoCallback;

    static boolean requestInfo(String gid) {
        return send(json("t", "info", "g", gid));
    }

    /** סרטון: vid = להכין במחשב ולקבל את הגודל, vr = חלק מהקובץ. */
    static boolean videoInfo(String id, int i, String k, String ct) {
        return send(json("t", "vid", "id", id, "i", i, "k", k, "ct", ct));
    }

    static boolean videoChunk(String id, int i, String k, String ct, long off, int n) {
        return send(json("t", "vr", "id", id, "i", i, "k", k, "ct", ct, "off", off, "n", n));
    }

    /** שולח הודעה (נשמרת מיד בטלפון כ"שולח…"). */
    static Msg sendMessage(Context c, String gid, String text, String thread) {
        return sendMessage(c, gid, text, thread, null, null, null, null);
    }

    /**
     * quote (לא חובה) = ההודעה שמצטטים בתשובה. fmt = עיצוב הטקסט [[התחלה, אורך, סוג]]. mn = אזכורים [[התחלה, אורך, משתמש, סוג]].
     * image (לא חובה) = קובץ JPEG מקומי לשליחה עם ההודעה.
     */
    static Msg sendMessage(Context c, String gid, String text, String thread, Msg quote, JSONArray fmt, JSONArray mn, java.io.File image) {
        Msg m = Store.get(c).addPending(gid, text, thread);
        m.f = fmt != null && fmt.length() > 0 ? fmt : null;
        m.mn = mn != null && mn.length() > 0 ? mn : null;
        m.q = quoteOf(quote);
        if (image != null) m.local = image.getPath();
        out(c, m, false);
        return m;
    }

    /** שליחת קובץ כמו שהוא (עד Uploads.MAX). */
    static Msg sendFile(Context c, String gid, java.io.File f, String name, String ct, String text, String thread, Msg quote, JSONArray fmt, JSONArray mn) {
        Msg m = Store.get(c).addPending(gid, text, thread);
        m.f = fmt != null && fmt.length() > 0 ? fmt : null;
        m.mn = mn != null && mn.length() > 0 ? mn : null;
        m.q = quoteOf(quote);
        try { m.fs = new JSONArray().put(new JSONObject().put("n", name).put("ct", ct).put("local", f.getPath())); } catch (Exception ignored) { }
        out(c, m, false);
        return m;
    }

    /** שליחת הודעה קולית שהוקלטה בטלפון (קובץ m4a). */
    static Msg sendVoice(Context c, String gid, java.io.File f, long durMs, JSONArray wave, String thread, Msg quote) {
        Msg m = Store.get(c).addPending(gid, "", thread);
        try {
            m.au = new JSONArray().put(new JSONObject().put("d", durMs).put("w", wave).put("local", f.getPath()).put("ct", "audio/mpeg"));
        } catch (Exception ignored) { }
        m.q = quoteOf(quote);
        out(c, m, false);
        return m;
    }

    private static JSONObject quoteOf(Msg quote) {
        if (quote == null || quote.id.length() == 0) return null;
        try { return new JSONObject().put("s", quote.s).put("text", quote.preview()).put("id", quote.id).put("t", quote.time).put("th", quote.th); }
        catch (Exception e) { return null; }
    }

    private static String b64(java.io.File f) throws java.io.IOException {
        byte[] b = new byte[(int) f.length()];
        if (b.length == 0) throw new java.io.FileNotFoundException();
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(f, "r")) { in.readFully(b); }
        return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
    }

    // ---------------------------------------------------------------- מה שמחכה לשליחה

    /** כמה ניסיונות לתקלה שאולי תעבור, וכמה כשאין אינטרנט במחשב (בערך לילה שלם). אחר כך ההודעה מסומנת כנכשלה. */
    private static final int TRIES = 5, TRIES_OFFLINE = 200;
    /** כמה פעמים ברצף המחשב ביקש לחכות: כל פעם מנסים קצת אחר כך. */
    private static int waits;

    /** מה יקרה עם הודעה שמחכה, במשפט אחד. */
    static String when(Msg m) {
        if (m.state == Msg.HELD) return "לא תישלח לבד · לחיצה לאפשרויות";
        if (connected()) return !ready(self.app, m.gid) ? "תישלח כשהמחשב יתחבר לגוגל צ'אט" : m.tries > 0 ? "עוד לא נשלחה. המחשב ינסה שוב" : "תישלח אחרי ההודעה שלפניה";
        BridgeState s = bridge();
        return s.code >= BridgeState.NO_COMPUTER && !s.background ? "תישלח כשהמחשב יתחבר והאפליקציה פתוחה" : "תישלח כשהמחשב יתחבר";
    }

    /** הודעה שמחכה, ועורכים אותה עכשיו על המסך: עד הסוף היא לא יוצאת, וגם לא מה שנכתב אחריה באותו צ'אט. */
    private static Msg editing;

    /** false: ההודעה כבר יצאה. null: העריכה הסתיימה. */
    static synchronized boolean edit(Context c, Msg m) {
        if (m != null && !m.waits()) return false;
        editing = m;
        if (m == null) pump(c);
        return true;
    }

    /** ביטול של הודעה שמחכה. false: היא כבר יצאה. */
    static synchronized boolean cancel(Context c, Msg m) {
        if (!m.waits()) return false;
        Store.get(c).removeMsg(m.gid, m);
        // העותקים שלנו של מה שצורף, ולא המקור
        if (m.local.length() > 0) new java.io.File(m.local).delete();
        for (JSONArray l : new JSONArray[]{m.fs, m.au}) if (l != null && l.optJSONObject(0) != null && l.optJSONObject(0).optString("local").length() > 0) new java.io.File(l.optJSONObject(0).optString("local")).delete();
        return true;
    }

    /** מה שמחכה יוצא עכשיו, לפי הסדר שבו נכתב, אם אפשר. */
    static synchronized void pump(Context c) {
        Store st = Store.get(c);
        if (!connected() || !Store.googleOk) return;
        java.util.Set<String> stop = new java.util.HashSet<>();
        for (Msg m : st.queued()) {
            if (stop.contains(m.gid) || !ready(c, m.gid)) continue;
            // הקובץ שלפניה עוד עובר למחשב. בסופו pump נקרא שוב
            if (m == editing || Uploads.busy(m.gid)) { stop.add(m.gid); continue; }
            if (st.move(m, Msg.QUEUED, Msg.SENDING)) transmit(c, m);
        }
    }

    private final Runnable again = new Runnable() { @Override public void run() { new Thread(() -> pump(app), "chat-again").start(); } };

    /** המחשב מחובר, ועדיין לא הצליח לשלוח: ההודעה חוזרת לתור, ומנסים שוב עוד מעט. */
    private void later(String gid, String lid, int kind, String err) {
        Store st = Store.get(app);
        Msg m = st.findPending(gid, lid);
        if (m == null || m.state != Msg.SENDING) return;
        if (++m.tries >= (kind == 1 ? TRIES_OFFLINE : TRIES)) { m.tries = 0; failed(app, gid, lid, err); return; }
        st.state(m, Prefs.autoSend(app) ? Msg.QUEUED : Msg.HELD, "");
        main.removeCallbacks(again);
        main.postDelayed(again, Math.min(300_000, 10_000L << Math.min(5, waits++)));
    }

    /** ההודעה לא נשלחה, ולא תישלח לבד. */
    static void failed(Context c, String gid, String lid, String err) {
        Store st = Store.get(c);
        st.sent(gid, lid, false, null, "", err);
        if (!gid.equals(ChatActivity.visibleGid)) Notifier.failed(c, gid, err);
    }

    /** הודעה שנכתבה עכשיו, או שביקשו לשלוח שוב. בלי חיבור היא מחכה, ונשלחת לבד כשהמחשב מתחבר (אלא אם ביקשו שלא). */
    private static void out(Context c, Msg m, boolean asked) {
        Store st = Store.get(c);
        m.tries = 0;
        boolean ready = ready(c, m.gid), behind = false;
        for (Msg x : st.snapshot(m.gid)) if (x != m && x.state == Msg.QUEUED && x.time < m.time) behind = true;
        if (!ready || behind) {
            st.state(m, ready || asked || Prefs.autoSend(c) ? Msg.QUEUED : Msg.HELD, "");
            if (ready) pump(c);
            return;
        }
        st.state(m, Msg.SENDING, "");
        transmit(c, m);
    }

    /** שולח למחשב הודעה שכבר מסומנת "נשלחת", מכל סוג. */
    private static void transmit(Context c, Msg m) {
        Store st = Store.get(c);
        m.safe = pcVersion >= 3;
        String line;
        try {
            JSONObject o = new JSONObject().put("g", m.gid).put("text", m.text).put("th", m.in ? m.th : "").put("lid", m.lid);
            o.put("qid", m.q == null ? "" : m.q.optString("id")).put("qth", m.q == null ? "" : m.q.optString("th")).put("qt", m.q == null ? 0 : m.q.optLong("t"));
            o.put("f", m.f == null ? new JSONArray() : m.f);
            if (m.mn != null) o.put("mn", m.mn);
            JSONObject voice = m.au == null ? null : m.au.optJSONObject(0), file = m.fs == null ? null : m.fs.optJSONObject(0);
            if (file != null) {
                Uploads.start(c, m, o.put("t", "upload").put("name", file.optString("n")).put("ct", file.optString("ct")));
                return;
            }
            if (voice != null) o.put("t", "upload").put("name", "UserRecording_" + System.currentTimeMillis() + ".m4a").put("ct", "audio/mpeg")
                    .put("voice", new JSONObject().put("d", voice.optLong("d")).put("w", voice.optJSONArray("w"))).put("data", b64(new java.io.File(voice.optString("local"))));
            else if (m.local.length() > 0) o.put("t", "upload").put("name", "image.jpg").put("ct", "image/jpeg").put("data", b64(new java.io.File(m.local)));
            else o.put("t", "send");
            line = o.toString();
        } catch (Exception e) {
            failed(c, m.gid, m.lid, "לא ניתן לקרוא את הקובץ");
            return;
        }
        if (!send(line)) st.state(m, Msg.QUEUED, "");
    }

    /** עריכת הודעה שלי. מעדכן מיד בטלפון, והמחשב מחזיר את הגרסה הסופית. */
    static boolean edit(Context c, Msg m, String text, JSONArray fmt, JSONArray mn) {
        if (!send(json("t", "edit", "g", m.gid, "th", m.th, "id", m.id, "text", text, "f", fmt == null ? new JSONArray() : fmt, "mn", mn == null ? new JSONArray() : mn))) return false;
        m.text = text;
        m.f = fmt != null && fmt.length() > 0 ? fmt : null;
        m.mn = mn != null && mn.length() > 0 ? mn : null;
        m.ed = true;
        Store.get(c).touched(m.gid);
        return true;
    }

    static boolean delete(Context c, Msg m) {
        return send(json("t", "del", "g", m.gid, "th", m.th, "id", m.id));
    }

    /** שליחה חוזרת, של אותה הודעה ובאותו מזהה. */
    static void resend(Context c, Msg m) { out(c, m, true); }

    static boolean react(String gid, Msg m, String emoji, boolean remove) {
        return send(json("t", "react", "g", gid, "th", m.th, "id", m.id, "e", emoji, "rm", remove));
    }

    static boolean read(String gid, long ts) {
        return send(json("t", "read", "g", gid, "ts", ts));
    }

    static boolean unread(String gid, long ts) {
        return pcVersion >= 2 && send(json("t", "unread", "g", gid, "ts", ts));
    }

    /** מי קרא, בצ'אט שפתוח על המסך. המחשב עונה רק כשמשהו השתנה. */
    static boolean readers(String gid) {
        return pcVersion >= 2 && send(json("t", "rr", "g", gid));
    }

    /** מי מהאנשים האלה פעיל עכשיו. */
    static void presence(String gid, java.util.Collection<String> users) {
        if (pcVersion < 2 || users.isEmpty() || !Store.googleOk) return;
        JSONArray u = new JSONArray();
        for (String x : users) u.put(x);
        send(json("t", "pres", "g", gid, "u", u));
    }

    static boolean requestImage(Msg m, int i) {
        if (!connected() || m.a == null) return false;
        JSONObject a = m.a.optJSONObject(i);
        if (a == null) return false;
        String key = m.id + "#" + i;
        if (Pics.loading.contains(key)) return true;
        Pics.loading.add(key);
        Pics.failed.remove(key);
        queue(json("t", "img", "id", m.id, "i", i, "k", a.optString("k"), "ct", a.optString("ct")));
        return true;
    }

    /** מבקש מהמחשב קובץ של הודעה קולית. false אם המחשב לא מחובר. */
    static boolean requestAudio(Msg m, int i) {
        if (!connected() || m.au == null) return false;
        JSONObject a = m.au.optJSONObject(i);
        if (a == null) return false;
        String key = "aud:" + m.id + "#" + i;
        if (Pics.loading.contains(key)) return true;
        Pics.loading.add(key);
        Pics.failed.remove(key);
        queue(json("t", "aud", "id", m.id, "i", i, "k", a.optString("k"), "ct", a.optString("ct")));
        return true;
    }

    static void requestAvatar(String url) {
        if (!connected() || url.length() == 0) return;
        String key = "av:" + url;
        if (Pics.loading.contains(key) || Pics.failed.containsKey(key)) return;
        Pics.loading.add(key);
        queue(json("t", "av", "url", url));
    }

    private static String json(Object... kv) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    static boolean send(String line) {
        ChatLink s = self;
        return s != null && s.channel.send(line);
    }

    // תור לבקשות תמונה: לכל היותר 2 בבת אחת, כדי שההודעות לא יתעכבו מאחורי תמונות
    private static final ArrayDeque<String> mediaQueue = new ArrayDeque<>();
    private static int mediaInFlight;

    private static void queue(String line) {
        synchronized (mediaQueue) { mediaQueue.add(line); }
        pump();
    }

    private static void pump() {
        synchronized (mediaQueue) {
            while (mediaInFlight < 2 && !mediaQueue.isEmpty()) {
                mediaInFlight++;
                send(mediaQueue.poll());
            }
        }
    }

    private static void mediaDone() {
        synchronized (mediaQueue) { mediaInFlight = Math.max(0, mediaInFlight - 1); }
        pump();
    }

    // ---------------------------------------------------------------- מה שמגיע מהמחשב

    private void onLine(JSONObject o) {
        Store st = Store.get(app);
        switch (o.optString("t")) {
            case "login":
                // חשבון נוסף: המחשב שמר לו מקום, ועכשיו מתחברים אליו
                main.post(() -> {
                    android.app.Activity a = asking == null ? null : asking.get();
                    asking = null;
                    if (a != null && !a.isFinishing()) login(a, o.optString("url"));
                });
                break;
            case "status":
                pcVersion = Math.max(1, o.optInt("v"));
                Store.googleOk = o.optBoolean("ok");
                Store.googleMsg = o.optString("msg");
                JSONArray accs = o.optJSONArray("accounts");
                pending = o.optJSONArray("pending");
                loginUrl = o.optString("login");
                boolean all = pending == null || pending.length() == 0;
                // כל עוד לא כל החשבונות נטענו במחשב, מה ששמור כאן של האחרים נשאר
                if (accs != null && accs.length() > 0 && (all || accs.length() >= Store.accounts(app).length())) Store.setAccounts(app, accs);
                if (accs != null && accs.length() > 0 && all) {
                    java.util.Set<String> keys = new java.util.HashSet<>();
                    for (int i = 0; i < accs.length(); i++) { JSONObject a = accs.optJSONObject(i); if (a != null) keys.add(a.optString("k")); }
                    st.keepAccounts(keys);
                }
                if (o.optString("self").length() > 0) Prefs.setSelf(app, o.optString("self"));
                linkChanged();
                Store.Listener sl = Store.listener;
                if (sl != null) main.post(() -> sl.changed(null));
                // מה שנכתב בלי חיבור יוצא עכשיו, לפי הסדר
                pump(app);
                break;
            case "users": {
                JSONArray a = o.optJSONArray("items");
                if (a != null) st.updateUsers(a);
                break;
            }
            case "chats": {
                JSONArray a = o.optJSONArray("items");
                if (a == null) break;
                List<String> read = st.updateChats(a);
                for (String gid : read) {
                    Chat c = st.chat(gid);
                    if (c != null && !c.hasUnread()) main.post(() -> Notifier.cancel(app, gid));
                }
                break;
            }
            case "msgs": {
                String gid = o.optString("g");
                JSONArray a = o.optJSONArray("items");
                boolean older = o.optBoolean("older"), open = o.optBoolean("open");
                String err = o.has("err") ? o.optString("err") : null;
                List<Msg> added = a != null && a.length() > 0 ? st.merge(gid, a, older, !o.optBoolean("more", true)) : new ArrayList<Msg>();
                if (o.optJSONArray("rr") != null) st.setReaders(gid, o.optJSONArray("rr"));
                if (older || open) {
                    boolean more = o.optBoolean("more");
                    main.post(() -> {
                        LoadCallback cb = loadCallback;
                        if (cb != null) cb.loaded(gid, older, more, err);
                    });
                }
                if (!older) notifyNew(gid, added);
                break;
            }
            case "sent": {
                String gid = o.optString("g"), lid = o.optString("lid");
                Uploads.forget(lid);
                if (o.optBoolean("ok")) {
                    waits = 0;
                    st.sent(gid, lid, true, o.optJSONObject("msg"), o.optString("id"), null);
                    pump(app);
                } else if (o.optInt("wait") > 0) later(gid, lid, o.optInt("wait"), o.optString("err"));
                else failed(app, gid, lid, o.optString("err"));
                break;
            }
            case "dm": {
                String g = o.optString("g");
                JSONObject row = o.optJSONObject("row");
                if (row != null) st.updateChats(new JSONArray().put(row));
                String u = o.optString("u"), err = o.optString("err");
                main.post(() -> {
                    DmCallback cb = dmCallback;
                    if (cb != null) cb.dm(u, g, err);
                });
                break;
            }
            case "edited":
            case "deleted": {
                String gid = o.optString("g");
                if (!o.optBoolean("ok")) {
                    String err = o.optString("err", "שגיאה");
                    boolean edit = o.optString("t").equals("edited");
                    main.post(() -> android.widget.Toast.makeText(app, (edit ? "העריכה נכשלה: " : "המחיקה נכשלה: ") + err, android.widget.Toast.LENGTH_LONG).show());
                    open(gid);   // מחזירים את ההודעה למצב האמיתי
                } else if (o.optString("t").equals("deleted")) st.markDeleted(gid, o.optString("id"));
                else if (o.optJSONObject("msg") != null) st.replaceMsg(gid, o.optJSONObject("msg"));
                break;
            }
            case "aud": {
                String id = o.optString("id");
                int i = o.optInt("i");
                String key = "aud:" + id + "#" + i;
                if (o.has("data")) {
                    Pics.saveAudio(app, id, i, o.optString("data"));
                    // אם המשתמש לחץ "נגן" וחיכה להורדה — מנגנים מיד
                    String vk = Voice.key(id, i);
                    if (vk.equals(Voice.pending)) {
                        Voice.pending = "";
                        java.io.File f = Pics.audioFile(app, id, i);
                        main.post(() -> Voice.play(app, vk, f));
                    }
                } else {
                    Pics.failed.put(key, o.optString("err", "שגיאה"));
                    if (Voice.key(id, i).equals(Voice.pending)) Voice.pending = "";
                }
                Pics.loading.remove(key);
                mediaDone();
                imagesChanged();
                break;
            }
            case "img": {
                String key = o.optString("id") + "#" + o.optInt("i");
                if (o.has("data")) Pics.saveImage(app, o.optString("id"), o.optInt("i"), o.optString("data"));
                else Pics.failed.put(key, o.optString("err", "שגיאה"));
                Pics.loading.remove(key);
                Saved.onImage(app, o.optString("id"), o.optInt("i"));
                mediaDone();
                imagesChanged();
                break;
            }
            case "av": {
                String url = o.optString("url");
                if (o.has("data")) Pics.saveAvatar(app, url, o.optString("data"));
                else Pics.failed.put("av:" + url, o.optString("err"));
                Pics.loading.remove("av:" + url);
                mediaDone();
                imagesChanged();
                break;
            }
            case "info": {
                String gid = o.optString("g"), err = o.optString("err");
                if (err.length() == 0) st.setInfo(gid, o);
                main.post(() -> {
                    InfoCallback cb = infoCallback;
                    if (cb != null) cb.info(gid, err);
                });
                break;
            }
            case "rr":
                st.setReaders(o.optString("g"), o.optJSONArray("rr"));
                break;
            case "blocked":
                st.setBlocked(o.optString("g"));
                break;
            case "pres":
                if (o.optJSONArray("items") != null) st.setPresence(o.optJSONArray("items"));
                break;
            case "part":
                Uploads.onPart(app, o);
                break;
            case "newdm":
                if (o.optJSONObject("row") != null) st.updateChats(new JSONArray().put(o.optJSONObject("row")));
                answer(o);
                break;
            case "hidden":
                if (o.optBoolean("ok")) st.removeChat(o.optString("g"));
                answer(o);
                break;
            case "me":
            case "members":
                answer(o);
                break;
            case "vinfo":
                Vid.onInfo(app, o.optString("id"), o.optInt("i"), o.optLong("size"), o.optString("err"));
                break;
            case "vd":
                Vid.onChunk(app, o.optString("id"), o.optInt("i"), o.optLong("off"), o.optString("data"), o.optString("err"));
                break;
            default:
                break;
        }
    }

    private void answer(JSONObject o) {
        Reply r = waiting.remove(o.optString("t"));
        if (r != null) main.post(() -> r.got(o));
    }

    private final Runnable imagesTick = () -> {
        Store.Listener l = Store.listener;
        if (l != null) l.changed("*img");
    };

    private void imagesChanged() {
        main.removeCallbacks(imagesTick);
        main.postDelayed(imagesTick, 120);
    }

    /** הודעות חדשות שלא נקראו: התראה (אם לא מושתק ואם הצ'אט לא פתוח כרגע על המסך). */
    private void notifyNew(String gid, List<Msg> added) {
        Store st = Store.get(app);
        Chat c = st.chat(gid);
        if (c == null || added.isEmpty()) return;
        List<Msg> fresh = new ArrayList<>();
        long max = 0;
        for (Msg m : added) {
            if (m.me || m.sys || m.time <= c.lastRead || m.time <= c.notified) continue;
            fresh.add(m);
            max = Math.max(max, m.time);
        }
        if (fresh.isEmpty()) return;
        st.setNotified(gid, max);
        if (gid.equals(ChatActivity.visibleGid)) return;
        if (!Prefs.notify(app) || Prefs.muted(app, gid)) return;
        main.post(() -> Notifier.post(app, c, fresh));
    }

}
