package com.btbridge.sample;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import com.btbridge.link.BridgeLink;
import com.btbridge.link.WebRequest;

import java.util.List;

/** What works in the background is started here, because the bridge may start the app without any screen. */
public final class SampleApp extends Application {
    static final String WATCH = "releases";

    @Override
    public void onCreate() {
        super.onCreate();
        BridgeLink link = BridgeLink.get(this);
        link.setWatchListener(new BridgeLink.WatchListener() {
            @Override
            public void onNews(String key, int status, byte[] body, List<String> found) {
                String text = found == null || found.isEmpty() ? "הדף השתנה" : found.get(0);
                show("חדש באתר", text);
                // Shown on the computer too, but not twice if it already shows all the phone's notifications.
                link.notifyComputer(key, "חדש באתר", text, false);
            }

            @Override
            public void onWatchFailed(String key, String code, String message) { show("הבדיקה לא הצליחה", message); }
        });
        // The computer looks every 5 minutes at the names of the releases, and tells only when they change.
        if (getSharedPreferences("sample", MODE_PRIVATE).getBoolean(WATCH, false)) watch(this);
    }

    static void watch(Context c) {
        BridgeLink.get(c).watch(WATCH, new WebRequest("https://api.github.com/repos/rrweb-io/rrweb/releases?per_page=5")
            .header("User-Agent", "BridgeSample"), 300, "\"tag_name\":\\s*\"([^\"]+)\"");
    }

    private void show(String title, String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("news", "חדשות", NotificationManager.IMPORTANCE_DEFAULT));
            b = new Notification.Builder(this, "news");
        } else b = new Notification.Builder(this);
        nm.notify(1, b.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(title).setContentText(text).setAutoCancel(true).build());
    }
}
