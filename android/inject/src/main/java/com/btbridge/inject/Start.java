package com.btbridge.inject;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ProxySelector;

/**
 * The beginning. Android makes the providers of an app before the app itself begins, so this one can lead its internet to the bridge
 * without a change in its own code. Whatever goes wrong here must not stop the app.
 */
public final class Start extends ContentProvider {
    private static final String TAG = "BtBridgeNet";
    private static boolean log;

    static void log(String what) { if (log) Log.i(TAG, what); }

    @Override
    public boolean onCreate() {
        Context c = getContext();
        try { begin(c); } catch (Throwable e) { Log.w(TAG, "start", e); }
        return true;
    }

    private static void begin(Context c) throws Exception {
        JSONObject how = new JSONObject(new String(read(c, "btbridge/inject.json"), "UTF-8"));
        log = how.optBoolean("log");
        try { Trust.install(c); } catch (Throwable e) { Log.w(TAG, "trust", e); }

        Way way = new Way(c);
        if (c.getApplicationContext() instanceof Application) ((Application) c.getApplicationContext()).registerActivityLifecycleCallbacks(way);
        Local local = new Local(way);
        local.start();
        ProxySelector ours = new Selector(local.port());
        ProxySelector.setDefault(ours);
        if (how.optBoolean("net")) try { Online.begin(c.getApplicationContext(), way); } catch (Throwable e) { Log.w(TAG, "online", e); }
        log("ready, port " + local.port());

        Handler main = new Handler(Looper.getMainLooper());
        // The bridge may need time to wake up, and the first request comes soon.
        way.hold(local);
        main.postDelayed(() -> way.let(local), 30_000);
        // When the phone moves to another network Android puts its own selector back.
        c.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context x, Intent i) {
                main.postDelayed(() -> { if (ProxySelector.getDefault() != ours) { ProxySelector.setDefault(ours); log("selector put back"); } }, 300);
            }
        }, new IntentFilter(android.net.Proxy.PROXY_CHANGE_ACTION));

        // Not now: an app may still want to choose a folder for the browser component, which is possible only before it is loaded.
        // First in the queue: before the first screen, which may open a page at once.
        if (how.optBoolean("web")) main.postAtFrontOfQueue(() -> {
            try { Web.lead(local.port()); } catch (Throwable e) { Log.w(TAG, "web", e); }
        });
    }

    static byte[] read(Context c, String asset) throws java.io.IOException {
        try (InputStream in = c.getAssets().open(asset)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) all.write(b, 0, n);
            return all.toByteArray();
        }
    }

    // Nobody asks this provider for anything.
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
