package com.btbridge.inject;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import com.btbridge.link.BridgeLink;
import com.btbridge.link.BridgeProxy;
import com.btbridge.link.BridgeState;

import java.io.IOException;

/** The connection to the bridge: the proxy it gives, the user's approval, and telling the user why there is no internet. */
final class Way implements Application.ActivityLifecycleCallbacks {
    /** How long a request waits: for the bridge to answer, for a computer, and for the user to approve. */
    private static final long ANSWER = 10_000, APPROVAL = 60_000;

    private static Way self;

    private final Context app;
    private final BridgeLink link;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object(), asking = new Object();
    private BridgeProxy got;
    /** 0: the user wasn't asked yet. 1: is asked now. 2: answered. Once each time the app starts. */
    private int asked;
    private Activity front;
    private String told = "";
    private long toldAt;

    Way(Context c) {
        self = this;
        app = c.getApplicationContext();
        link = BridgeLink.get(c);
        link.addListener(s -> {
            synchronized (lock) { got = null; lock.notifyAll(); }
            Start.log("bridge: " + s.code);
            if (s.code == BridgeState.NOT_APPROVED) ask();
        });
    }

    void hold(Object who) { link.acquire(who); }
    void let(Object who) { link.release(who); }

    /** Waits for it; null when there is none. Not on the main thread. */
    BridgeProxy proxy() {
        long from = SystemClock.elapsedRealtime();
        synchronized (lock) {
            while (got == null) {
                BridgeState s = link.state();
                if (s.ready()) break;
                boolean user = s.code == BridgeState.NOT_APPROVED && asked < 2;
                if (user) main.post(this::ask);
                long left = from + (user ? APPROVAL : ANSWER) - SystemClock.elapsedRealtime();
                boolean never = s.code == BridgeState.NOT_INSTALLED || s.code == BridgeState.OLD_BRIDGE || s.code == BridgeState.OLD_COMPUTER
                    || s.code == BridgeState.NOT_APPROVED && asked == 2;
                if (never || left <= 0) { tell(s.text()); return null; }
                try { lock.wait(Math.min(left, 1000)); } catch (InterruptedException e) { return null; }
            }
            if (got != null) return got;
        }
        // One at a time: an app often begins with many requests together.
        synchronized (asking) {
            synchronized (lock) { if (got != null) return got; }
            try {
                BridgeProxy p = link.proxy();
                synchronized (lock) { got = p; }
                return p;
            } catch (IOException e) {
                tell(e.getMessage());
                return null;
            }
        }
    }

    void forget(BridgeProxy p) { synchronized (lock) { if (got == p) got = null; } }

    /** On the main thread. Without a screen of the app in front there is nobody to ask, and it waits for one. */
    private void ask() {
        synchronized (lock) {
            if (asked != 0 || front == null || link.state().code != BridgeState.NOT_APPROVED) return;
            asked = 1;
        }
        try { front.startActivity(new Intent(front, Ask.class)); } catch (RuntimeException e) { answered(); }
    }

    static void answered() {
        Way w = self;
        if (w != null) synchronized (w.lock) { w.asked = 2; w.lock.notifyAll(); }
    }

    static Intent approval(Context c) { return BridgeLink.get(c).approvalIntent(); }

    private void tell(String why) {
        main.post(() -> {
            long now = SystemClock.elapsedRealtime();
            if (front == null || why == null || why.equals(told) && now - toldAt < 60_000) return;
            told = why;
            toldAt = now;
            Toast.makeText(app, "אין אינטרנט דרך המחשב: " + why, Toast.LENGTH_LONG).show();
        });
    }

    // While a screen of the app is shown the bridge is held, so it doesn't begin again for each request.
    @Override public void onActivityStarted(Activity a) { link.acquire(a); }
    @Override public void onActivityStopped(Activity a) { link.release(a); }
    @Override public void onActivityResumed(Activity a) { if (!(a instanceof Ask)) { front = a; ask(); } }
    @Override public void onActivityPaused(Activity a) { if (front == a) front = null; }
    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }
}
