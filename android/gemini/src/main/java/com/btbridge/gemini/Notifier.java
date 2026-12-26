package com.btbridge.gemini;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.btbridge.link.BridgeLink;

/** ההתראות: תשובה מוכנה, או שאלה שלא נשלחה, כשהשיחה לא על המסך. המפתח הוא המזהה של השיחה. */
final class Notifier {
    private static final String DONE = "done", FAILED = "failed";

    private static NotificationManager nm(Context c) { return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE); }

    static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        nm(c).createNotificationChannel(new NotificationChannel(DONE, "תשובה מוכנה", NotificationManager.IMPORTANCE_DEFAULT));
        nm(c).createNotificationChannel(new NotificationChannel(FAILED, "שאלות שלא נשלחו", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static Intent intent(Context c, String chat) {
        return new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("chat", chat);
    }

    static void done(Context c, String chat, String q, String a) {
        if (!Prefs.notifyDone(c)) return;
        boolean p = Prefs.preview(c);
        String text = Md.plain(a).trim();
        if (text.length() > 300) text = text.substring(0, 300) + "…";
        post(c, DONE, chat, p ? q : "גשר ג'מיני", p ? text : "התשובה מוכנה");
    }

    static void failed(Context c, String chat, String q, String err) { post(c, FAILED, chat, "השאלה לא נשלחה", (Prefs.preview(c) ? q + "\n" : "") + err); }

    @SuppressWarnings("deprecation")
    private static void post(Context c, String channel, String chat, String title, String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, channel) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_chat).setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, chat.hashCode(), intent(c, chat), PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)));
        if (Build.VERSION.SDK_INT >= 21) b.setColor(0xFF4A5BD0).setVisibility(Notification.VISIBILITY_PRIVATE);
        if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_ALL);
        nm(c).notify(chat, 1, b.build());
        // גם במחשב, אם ביקשו. הגשר דואג שלא תופיע שם פעמיים כשכל התראות הטלפון מוצגות במחשב
        if (Prefs.onPc(c)) BridgeLink.get(c).notifyComputer(chat, title, text, false);
    }

    static void cancel(Context c, String chat) { nm(c).cancel(chat, 1); }
}
