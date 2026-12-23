package com.btbridge.inject;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.BtBridgeConnectivity;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Parcel;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Many apps ask Android first whether there is internet, and when the phone has only Bluetooth they don't even try. So while the phone
 * has no network of its own and the bridge can be used, this app is told that there is one: a mobile network, so that it doesn't
 * download heavy things as on Wi-Fi. When the phone has any network, the app hears the truth.
 * If this can't be done on some Android, everything stays as it was.
 */
@SuppressWarnings("deprecation")
@SuppressLint({"NewApi", "MissingPermission", "DiscouragedPrivateApi", "PrivateApi"})
public final class Online {
    private static final int OURS = 64123;

    private static Way way;
    private static Handler thread;
    private static Network network;
    private static NetworkCapabilities capabilities;
    private static final List<Told> all = new ArrayList<>();

    private Online() { }

    // ---------------------------------------------------------------- the answers

    public static boolean on(ConnectivityManager real) { return way.may() && !has(real); }
    public static boolean is(Network n) { return n != null && n.equals(network); }
    public static Network network() { return network; }
    public static NetworkCapabilities capabilities() { return new NetworkCapabilities(capabilities); }

    public static LinkProperties link() { try { return new LinkProperties(); } catch (Throwable e) { return null; } }

    public static NetworkInfo info() {
        NetworkInfo i = new NetworkInfo(ConnectivityManager.TYPE_MOBILE, 13, "MOBILE", "LTE");
        i.setDetailedState(NetworkInfo.DetailedState.CONNECTED, null, null);
        try { NetworkInfo.class.getMethod("setIsAvailable", boolean.class).invoke(i, true); } catch (Throwable ignored) { }
        return i;
    }

    private static boolean has(ConnectivityManager real) {
        if (Build.VERSION.SDK_INT >= 23) return real.getActiveNetwork() != null;
        NetworkInfo i = real.getActiveNetworkInfo();
        return i != null && i.isConnected();
    }

    // ---------------------------------------------------------------- whoever wants to be told

    private static final class Told {
        final ConnectivityManager real;
        final ConnectivityManager.NetworkCallback call;
        final Handler where;
        final boolean usual;
        boolean said;

        Told(ConnectivityManager r, ConnectivityManager.NetworkCallback c, Handler h, boolean u) { real = r; call = c; where = h; usual = u; }
    }

    /** {@code usual}: about the phone's usual network, and not about each one. */
    public static void tell(ConnectivityManager real, NetworkRequest r, ConnectivityManager.NetworkCallback c, Handler h, boolean usual) {
        if (network == null || c == null) return;
        if (r != null && Build.VERSION.SDK_INT >= 28) {
            if (!r.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return;
            boolean any = true;
            for (int t = 0; t <= 6; t++) if (r.hasTransport(t)) any = false;
            if (!any && !r.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return;
        }
        synchronized (all) { all.add(new Told(real, c, h != null ? h : thread, usual)); }
        thread.post(Online::look);
    }

    public static void enough(ConnectivityManager.NetworkCallback c) {
        synchronized (all) { for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).call == c) all.remove(i); }
    }

    private static boolean still(Told t) { synchronized (all) { return all.contains(t); } }

    /** After every change, of the bridge or of the phone's own network. */
    private static void look() {
        List<Told> now;
        synchronized (all) { now = new ArrayList<>(all); }
        for (Told t : now) {
            boolean own = has(t.real), on = way.may() && !own;
            if (on == t.said) continue;
            t.said = on;
            // Another network came instead, and it is told by itself.
            if (!on && own && t.usual) continue;
            t.where.post(() -> {
                if (!still(t)) return;
                try {
                    if (!on) { t.call.onLost(network); return; }
                    t.call.onAvailable(network);
                    t.call.onCapabilitiesChanged(network, capabilities());
                    LinkProperties l = link();
                    if (l != null) t.call.onLinkPropertiesChanged(network, l);
                    if (Build.VERSION.SDK_INT >= 29) t.call.onBlockedStatusChanged(network, false);
                } catch (AbstractMethodError | NoSuchMethodError ignored) { }
            });
        }
    }

    // ---------------------------------------------------------------- the beginning

    static void begin(Context app, Way w) throws Throwable {
        way = w;
        network = make();
        capabilities = able();
        if (capabilities == null) throw new IllegalStateException("capabilities");
        HandlerThread t = new HandlerThread("btbridge-online");
        t.start();
        thread = new Handler(t.getLooper());
        ConnectivityManager real = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        put(app);
        way.changed = () -> thread.post(Online::look);
        if (Build.VERSION.SDK_INT >= 24) real.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            // A little later: the app has to hear first that the other one is gone.
            @Override public void onAvailable(Network n) { thread.postDelayed(Online::look, 1000); }
            @Override public void onLost(Network n) { thread.postDelayed(Online::look, 1000); }
        });
    }

    private static Network make() throws Exception {
        if (Build.VERSION.SDK_INT >= 28) return Network.fromNetworkHandle((long) OURS << 32 | 0xcafed00dL);
        java.lang.reflect.Constructor<Network> c = Network.class.getDeclaredConstructor(int.class);
        c.setAccessible(true);
        return c.newInstance(OURS);
    }

    /** Android has no open way to make these; what a request asks for is written in the same form. */
    private static NetworkCapabilities able() throws Exception {
        NetworkRequest r = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(16 /* checked */).build();
        // How it is written differs between the versions, so what comes out is checked.
        for (int way = 0; way < 2; way++) {
            Parcel p = Parcel.obtain();
            try {
                r.writeToParcel(p, 0);
                p.setDataPosition(0);
                NetworkCapabilities c = way == 0 ? NetworkCapabilities.CREATOR.createFromParcel(p) : p.readParcelable(NetworkCapabilities.class.getClassLoader());
                if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(16)) return c;
            } catch (RuntimeException ignored) {
            } finally { p.recycle(); }
        }
        Field f = NetworkRequest.class.getDeclaredField("networkCapabilities");
        f.setAccessible(true);
        return (NetworkCapabilities) f.get(r);
    }

    /**
     * From now on whoever asks this screen (or the app itself) for the connectivity service gets ours. Android keeps the services that
     * were already asked for in a list, and only the place there is changed. The app's own context must stay as it was: Android
     * counts on what kind it is.
     */
    static void put(Context c) {
        if (thread == null) return;
        try {
            Context base = c;
            while (base instanceof ContextWrapper && ((ContextWrapper) base).getBaseContext() != null) base = ((ContextWrapper) base).getBaseContext();
            ConnectivityManager real = (ConnectivityManager) base.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (real == null || real instanceof BtBridgeConnectivity) return;
            ConnectivityManager ours = ours(real);
            // From Android 12 each screen has a list of its own, and before that there is one for all.
            try { if (inList(base, real, ours)) return; } catch (Throwable e) { Start.log("online: " + e); }
            try { if (forAll(real, ours)) return; } catch (Throwable e) { Start.log("online: " + e); }
            // Neither is open here. A screen can still be wrapped, but not the app itself.
            if (!(c instanceof Activity)) return;
            Field f = ContextWrapper.class.getDeclaredField("mBase");
            f.setAccessible(true);
            f.set(c, new Around(((Activity) c).getBaseContext(), ours));
        } catch (Throwable e) { Start.log("online: " + e); }
    }

    private static boolean inList(Context base, ConnectivityManager real, ConnectivityManager ours) throws Exception {
        Field f = base.getClass().getDeclaredField("mServiceCache");
        f.setAccessible(true);
        Object[] list = (Object[]) f.get(base);
        for (int i = 0; i < list.length; i++) if (list[i] == real) { list[i] = ours; return true; }
        return false;
    }

    private static boolean forAll(ConnectivityManager real, ConnectivityManager ours) throws Exception {
        Field f = Class.forName("android.app.SystemServiceRegistry").getDeclaredField("SYSTEM_SERVICE_FETCHERS");
        f.setAccessible(true);
        Object one = ((java.util.Map<?, ?>) f.get(null)).get(Context.CONNECTIVITY_SERVICE);
        for (Class<?> k = one.getClass(); k != null; k = k.getSuperclass())
            for (Field x : k.getDeclaredFields()) if (!Modifier.isStatic(x.getModifiers())) {
                x.setAccessible(true);
                if (x.get(one) == real) { x.set(one, ours); return true; }
            }
        return false;
    }

    private static ConnectivityManager ours(ConnectivityManager real) throws Exception {
        if (real == null || real instanceof BtBridgeConnectivity) return real;
        Class<?> u = Class.forName("sun.misc.Unsafe");
        Field one = u.getDeclaredField("theUnsafe");
        one.setAccessible(true);
        BtBridgeConnectivity c = (BtBridgeConnectivity) u.getMethod("allocateInstance", Class.class).invoke(one.get(null), BtBridgeConnectivity.class);
        // For what Android itself does with it, past the methods that are open to all.
        for (Field f : ConnectivityManager.class.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) try { f.setAccessible(true); f.set(c, f.get(real)); } catch (Throwable ignored) { }
        c.real = real;
        return c;
    }

    private static final class Around extends ContextWrapper {
        private final ConnectivityManager net;
        Around(Context base, ConnectivityManager n) { super(base); net = n; }
        @Override public Object getSystemService(String name) { return Context.CONNECTIVITY_SERVICE.equals(name) ? net : super.getSystemService(name); }
    }
}
