package com.btbridge.mail;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import com.btbridge.link.BridgeLink;

/** ההתחלה של האפליקציה, גם כשהגשר מפעיל אותה ברקע בלי שום מסך. */
public final class MailApp extends Application implements Application.ActivityLifecycleCallbacks {
    @Override
    public void onCreate() {
        super.onCreate();
        Ui.load(this);
        Notifier.channels(this);
        MailLink.start(this);
        registerActivityLifecycleCallbacks(this);
        new Thread(() -> Files.clean(this)).start();
    }

    // כל מסך שנראה מחזיק את החיבור לגשר. ברקע מחזיק אותו BridgeAppService
    @Override public void onActivityStarted(Activity a) { BridgeLink.get(this).acquire(a); }

    @Override
    public void onActivityStopped(Activity a) {
        BridgeLink.get(this).release(a);
        // אפשר שהאפליקציה תיסגר עכשיו: מה שהגיע נשמר
        new Thread(() -> Store.get(this).saveNow()).start();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityResumed(Activity a) { }
    @Override public void onActivityPaused(Activity a) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }
}
