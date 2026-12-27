package com.btbridge.gemini;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import com.btbridge.link.BridgeLink;

/** ההתחלה של האפליקציה, גם כשהגשר מפעיל אותה ברקע בלי שום מסך. */
public final class GeminiApp extends Application implements Application.ActivityLifecycleCallbacks {
    @Override
    public void onCreate() {
        super.onCreate();
        Ui.load(this);
        Notifier.channels(this);
        Link.start(this);
        registerActivityLifecycleCallbacks(this);
        new Thread(() -> Picked.clean(this)).start();
    }

    // כל מסך שנראה מחזיק את החיבור לגשר. ברקע מחזיק אותו BridgeAppService
    @Override public void onActivityStarted(Activity a) { BridgeLink.get(this).acquire(a); }
    @Override public void onActivityStopped(Activity a) { BridgeLink.get(this).release(a); }

    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityResumed(Activity a) { }
    @Override public void onActivityPaused(Activity a) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }
}
