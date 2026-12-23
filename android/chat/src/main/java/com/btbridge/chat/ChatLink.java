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
        return sendMessage(c, gid, text, thread, null, null, null);
    }

    static Msg sendMessage(Context c, String gid, String text, String thread, Msg quote) {
        return sendMessage(c, gid, text, thread, quote, null, null);
    }

    /**
     * quote (לא חובה) = ההודעה שמצטטים בתשובה. fmt = עיצוב הטקסט [[התחלה, אורך, סוג]].
     * image (לא חובה) = קובץ JPEG מקומי לשליחה עם ההודעה.
     */
    static Msg sendMessage(Context c, String gid, String text, String thread, Msg quote, JSONArray fmt, java.io.File image) {
        Msg m = Store.get(c).addPending(gid, text, thread);
        m.f = fmt != null && fmt.length() > 0 ? fmt : null;
        String qid = "", qth = "";
        long qt = 0;
        if (quote != null && quote.id.length() > 0) {
            qid = quote.id; qth = quote.th; qt = quote.time;
            try { m.q = new JSONObject().put("s", quote.s).put("text", quote.preview()).put("id", quote.id).put("t", quote.time).put("th", quote.th); } catch (Exception ignored) { }
        }
        boolean ok;
        if (image != null) {
            m.local = image.getPath();
            Store.get(c).touched(gid);
            String data;
            try {
                byte[] b = new byte[(int) image.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(image)) { int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
                data = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
            } catch (Exception e) {
                Store.get(c).sent(gid, m.lid, false, null, "לא ניתן לקרוא את התמונה");
                return m;
            }
            ok = send(json("t", "upload", "g", gid, "text", text, "th", thread == null ? "" : thread, "lid", m.lid, "qid", qid, "qth", qth, "qt", qt,
                    "f", m.f == null ? new JSONArray() : m.f, "name", "image.jpg", "ct", "image/jpeg", "data", data));
        } else {
            ok = send(json("t", "send", "g", gid, "text", text, "th", thread == null ? "" : thread, "lid", m.lid, "qid", qid, "qth", qth, "qt", qt,
                    "f", m.f == null ? new JSONArray() : m.f));
        }
        if (!ok) Store.get(c).sent(gid, m.lid, false, null, "אין חיבור למחשב");
        return m;
    }

    /** עריכת הודעה שלי. מעדכן מיד בטלפון, והמחשב מחזיר את הגרסה הסופית. */
    static boolean edit(Context c, Msg m, String text, JSONArray fmt) {
        if (!send(json("t", "edit", "g", m.gid, "th", m.th, "id", m.id, "text", text, "f", fmt == null ? new JSONArray() : fmt))) return false;
        m.text = text;
        m.f = fmt != null && fmt.length() > 0 ? fmt : null;
        m.ed = true;
        Store.get(c).touched(m.gid);
        return true;
    }

    static boolean delete(Context c, Msg m) {
        return send(json("t", "del", "g", m.gid, "th", m.th, "id", m.id));
    }

    static void resend(Context c, Msg m) {
        Store st = Store.get(c);
        st.removeMsg(m.gid, m);
        Msg q = null;
        if (m.q != null && m.q.optString("id").length() > 0) {
            q = new Msg();
            q.id = m.q.optString("id"); q.th = m.q.optString("th"); q.s = m.q.optString("s");
            q.text = m.q.optString("text"); q.time = m.q.optLong("t");
        }
        java.io.File img = m.local.length() > 0 ? new java.io.File(m.local) : null;
        sendMessage(c, m.gid, m.text, m.in ? m.th : null, q, m.f, img != null && img.exists() ? img : null);
    }

    static boolean react(String gid, Msg m, String emoji, boolean remove) {
        return send(json("t", "react", "g", gid, "th", m.th, "id", m.id, "e", emoji, "rm", remove));
    }

    static boolean read(String gid, long ts) {
        return send(json("t", "read", "g", gid, "ts", ts));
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

    /** שליחת הודעה קולית שהוקלטה בטלפון (קובץ m4a). */
    static Msg sendVoice(Context c, String gid, java.io.File f, long durMs, JSONArray wave, String thread, Msg quote) {
        Msg m = Store.get(c).addPending(gid, "", thread);
        try {
            m.au = new JSONArray().put(new JSONObject().put("d", durMs).put("w", wave).put("local", f.getPath()).put("ct", "audio/mpeg"));
        } catch (Exception ignored) { }
        String qid = "", qth = "";
        long qt = 0;
        if (quote != null && quote.id.length() > 0) {
            qid = quote.id; qth = quote.th; qt = quote.time;
            try { m.q = new JSONObject().put("s", quote.s).put("text", quote.preview()).put("id", quote.id).put("t", quote.time).put("th", quote.th); } catch (Exception ignored) { }
        }
        Store.get(c).touched(gid);
        String data;
        try {
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; } }
            data = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            Store.get(c).sent(gid, m.lid, false, null, "לא ניתן לקרוא את ההקלטה");
            return m;
        }
        JSONObject voice = new JSONObject();
        try { voice.put("d", durMs).put("w", wave); } catch (Exception ignored) { }
        boolean ok = send(json("t", "upload", "g", gid, "text", "", "th", thread == null ? "" : thread, "lid", m.lid, "qid", qid, "qth", qth, "qt", qt,
                "f", new JSONArray(), "name", "UserRecording_" + System.currentTimeMillis() + ".m4a", "ct", "audio/mpeg", "voice", voice, "data", data));
        if (!ok) Store.get(c).sent(gid, m.lid, false, null, "אין חיבור למחשב");
        return m;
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

    private static boolean send(String line) {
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
                String err = o.has("err") ? o.optString("err") : null;
                st.sent(o.optString("g"), o.optString("lid"), o.optBoolean("ok"), o.optJSONObject("msg"), err);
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
