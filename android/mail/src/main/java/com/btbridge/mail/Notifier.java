package com.btbridge.mail;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;

import com.btbridge.link.BridgeLink;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** ההתראות: אחת לכל שיחה, עם ארכיון, תשובה וסימון כנקרא. המפתח של שיחה: חשבון, שורה חדשה, מזהה. */
final class Notifier {
    private static final Set<String> shown = new HashSet<>();

    private static NotificationManager nm(Context c) { return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE); }

    private static String channel(Context c) { return "mail_" + (Prefs.sound(c) ? "s" : "") + (Prefs.vibrate(c) ? "v" : "") + "_"; }

    static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        for (String[] x : new String[][]{{"mail_sv_", "דואר חדש"}, {"mail_s_", "דואר חדש (בלי רטט)"}, {"mail_v_", "דואר חדש (רטט בלבד)"}, {"mail__", "דואר חדש (שקט)"}}) {
            NotificationChannel n = new NotificationChannel(x[0], x[1], NotificationManager.IMPORTANCE_HIGH);
            if (!x[0].contains("_s")) n.setSound(null, null);
            n.enableVibration(x[0].contains("v_"));
            nm(c).createNotificationChannel(n);
        }
        nm(c).createNotificationChannel(new NotificationChannel(FAILED, "הודעות שלא נשלחו", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static final String FAILED = "failed";

    /** הודעה שחיכתה, ולא נשלחה. לחיצה פותחת את הדואר היוצא. */
    static void failed(Context c, JSONObject mail, String err) {
        String s = mail.optString("s"), text = (Prefs.preview(c) ? (s.isEmpty() ? "(ללא נושא)" : s) + "\n" : "") + err;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, FAILED) : new Notification.Builder(c);
        Intent open = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("acc", mail.optString("acc")).putExtra("box", Folder.OUTBOX);
        b.setSmallIcon(R.drawable.ic_email).setContentTitle("ההודעה לא נשלחה").setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, FAILED.hashCode(), open, flags()));
        if (Build.VERSION.SDK_INT >= 21) b.setColor(0xFF0B57D0).setCategory(Notification.CATEGORY_ERROR).setVisibility(Notification.VISIBILITY_PRIVATE);
        nm(c).notify(FAILED, 2, b.build());
    }

    /** הדואר היוצא נפתח: רואים בו מה לא נשלח. */
    static void seen(Context c) { nm(c).cancel(FAILED, 2); }

    /** שורות שהגיעו עכשיו מהמחשב: מתריע על מה שחדש ולא נקרא, ומסיר התראות של מה שכבר נקרא. */
    static void news(Context c, Store.Account a, List<JSONObject> rows) {
        Store st = Store.get(c);
        long had = Prefs.notified(c, a.key), max = had;
        int what = Prefs.notifyWhat(c);
        for (JSONObject r : rows) {
            String key = a.key + "\n" + r.optString("th");
            JSONObject last = null;
            JSONArray m = r.optJSONArray("m");
            for (int i = 0; i < m.length(); i++) {
                JSONObject x = m.optJSONObject(i);
                if (Store.hasLabel(x, "^i")) max = Math.max(max, x.optLong("t"));
                if (Store.hasLabel(x, "^i") && st.unreadMsg(x) && x.optLong("t") > had && !Store.hasLabel(x, "^f")) last = x;
            }
            if (!st.unread(r) || !Store.has(r, "^i")) { if (isShown(key)) cancel(c, key); continue; }
            // בפעם הראשונה בחשבון הכול "חדש", ולכן לא מתריעים
            if (last == null || had == 0 || what == Prefs.NONE || r.optString("th").equals(ThreadActivity.visible)) continue;
            if (what != Prefs.ALL && !Folder.PRIMARY.has(r)) continue;
            post(c, a, r, last, key);
        }
        if (max > had) Prefs.setNotified(c, a.key, max);
    }

    private static synchronized boolean isShown(String key) { return shown.contains(key); }

    static Intent intent(Context c, String key) {
        String[] k = key.split("\n");
        return new Intent(c, ThreadActivity.class).putExtra("acc", k[0]).putExtra("th", k.length > 1 ? k[1] : "");
    }

    private static int flags() { return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0); }

    private static PendingIntent action(Context c, String what, String key) {
        return PendingIntent.getBroadcast(c, (what + key).hashCode(), new Intent(c, ActionReceiver.class).setAction(what).putExtra("key", key), flags());
    }

    @SuppressWarnings("deprecation")
    private static void post(Context c, Store.Account a, JSONObject r, JSONObject m, String key) {
        boolean preview = Prefs.preview(c);
        String from = m.optString("n").isEmpty() ? m.optString("f") : m.optString("n"), subject = r.optString("s").isEmpty() ? "(ללא נושא)" : r.optString("s");
        String title = preview ? from : "גשר מייל", text = preview ? subject : "הודעה חדשה";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, channel(c)) : new Notification.Builder(c);
        Intent list = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("acc", a.key);
        b.setSmallIcon(R.drawable.ic_email).setContentTitle(title).setContentText(text).setWhen(m.optLong("t")).setShowWhen(true).setAutoCancel(true).setPriority(Notification.PRIORITY_HIGH)
                .setContentIntent(PendingIntent.getActivities(c, key.hashCode(), new Intent[]{list, intent(c, key)}, flags())).setDeleteIntent(action(c, ActionReceiver.DISMISS, key));
        if (preview) b.setStyle(new Notification.BigTextStyle().bigText(subject + "\n" + r.optString("sn")));
        if (Store.get(c).accounts().size() > 1) b.setSubText(a.key);
        int size = c.getResources().getDimensionPixelSize(android.R.dimen.notification_large_icon_width);
        AvatarView v = new AvatarView(c);
        v.set(m.optString("n"), m.optString("f"), false);
        v.layout(0, 0, size, size);
        Bitmap pic = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(pic));
        b.setLargeIcon(pic);
        if (Build.VERSION.SDK_INT >= 21) b.setColor(0xFF0B57D0).setCategory(Notification.CATEGORY_EMAIL).setVisibility(Notification.VISIBILITY_PRIVATE);
        b.addAction(R.drawable.ic_archive, "ארכיון", action(c, "archive", key));
        if (Build.VERSION.SDK_INT >= 24) {
            // כאן אנדרואיד חייב להוסיף את הטקסט, ולכן לא IMMUTABLE
            PendingIntent p = PendingIntent.getBroadcast(c, (ActionReceiver.REPLY + key).hashCode(), new Intent(c, ActionReceiver.class).setAction(ActionReceiver.REPLY).putExtra("key", key),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            b.addAction(new Notification.Action.Builder(R.drawable.ic_reply, "השב", p).addRemoteInput(new RemoteInput.Builder(ActionReceiver.REPLY).setLabel("תשובה").build()).build());
        }
        b.addAction(R.drawable.ic_drafts, "נקרא", action(c, "read", key));
        if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_LIGHTS | (Prefs.sound(c) ? Notification.DEFAULT_SOUND : 0) | (Prefs.vibrate(c) ? Notification.DEFAULT_VIBRATE : 0));
        synchronized (Notifier.class) { shown.add(key); }
        nm(c).notify(key, 1, b.build());
        // גם במחשב, אם ביקשו. הגשר דואג שלא תופיע שם פעמיים כשכל התראות הטלפון מוצגות במחשב
        if (Prefs.onPc(c)) BridgeLink.get(c).notifyComputer(key, title, text, true);
    }

    static void cancel(Context c, String key) { forget(key); nm(c).cancel(key, 1); }
    static synchronized void forget(String key) { shown.remove(key); }
}
