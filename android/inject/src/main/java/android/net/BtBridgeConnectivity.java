package android.net;

import android.app.PendingIntent;
import android.os.Handler;

import com.btbridge.inject.Online;

/**
 * What the app gets when it asks Android whether there is internet. It asks the real one, and only when the phone has no network at
 * all and the bridge is there, the answer is that there is one ({@link Online}).
 * It is in this package only because the constructor above it isn't open to others; it is never made through it ({@link Online}).
 */
@SuppressWarnings({"deprecation", "MissingPermission", "NewApi"})
public class BtBridgeConnectivity extends ConnectivityManager {
    public ConnectivityManager real;

    @Override public NetworkInfo getActiveNetworkInfo() { return Online.on(real) ? Online.info() : real.getActiveNetworkInfo(); }
    @Override public Network getActiveNetwork() { return Online.on(real) ? Online.network() : real.getActiveNetwork(); }
    @Override public NetworkInfo getNetworkInfo(int type) { return type == TYPE_MOBILE && Online.on(real) ? Online.info() : real.getNetworkInfo(type); }
    @Override public NetworkInfo getNetworkInfo(Network n) { return Online.is(n) ? Online.info() : real.getNetworkInfo(n); }
    @Override public NetworkCapabilities getNetworkCapabilities(Network n) { return Online.is(n) ? Online.capabilities() : real.getNetworkCapabilities(n); }
    @Override public LinkProperties getLinkProperties(Network n) { return Online.is(n) ? Online.link() : real.getLinkProperties(n); }
    @Override public boolean isActiveNetworkMetered() { return Online.on(real) || real.isActiveNetworkMetered(); }
    @Override public boolean isDefaultNetworkActive() { return Online.on(real) || real.isDefaultNetworkActive(); }

    @Override
    public NetworkInfo[] getAllNetworkInfo() {
        NetworkInfo[] all = real.getAllNetworkInfo();
        if (!Online.on(real)) return all;
        java.util.List<NetworkInfo> out = new java.util.ArrayList<>();
        out.add(Online.info());
        if (all != null) for (NetworkInfo i : all) if (i != null && i.getType() != TYPE_MOBILE) out.add(i);
        return out.toArray(new NetworkInfo[0]);
    }

    @Override
    public Network[] getAllNetworks() {
        Network[] all = real.getAllNetworks();
        Network n = Online.on(real) ? Online.network() : null;
        if (n == null) return all;
        Network[] out = java.util.Arrays.copyOf(all, all.length + 1);
        out[all.length] = n;
        return out;
    }

    // Whoever wants to be told
    @Override public void registerDefaultNetworkCallback(NetworkCallback c) { real.registerDefaultNetworkCallback(c); Online.tell(real, null, c, null, true); }
    @Override public void registerDefaultNetworkCallback(NetworkCallback c, Handler h) { real.registerDefaultNetworkCallback(c, h); Online.tell(real, null, c, h, true); }
    @Override public void registerNetworkCallback(NetworkRequest r, NetworkCallback c) { real.registerNetworkCallback(r, c); Online.tell(real, r, c, null, false); }
    @Override public void registerNetworkCallback(NetworkRequest r, NetworkCallback c, Handler h) { real.registerNetworkCallback(r, c, h); Online.tell(real, r, c, h, false); }
    @Override public void registerBestMatchingNetworkCallback(NetworkRequest r, NetworkCallback c, Handler h) { real.registerBestMatchingNetworkCallback(r, c, h); Online.tell(real, r, c, h, false); }
    @Override public void requestNetwork(NetworkRequest r, NetworkCallback c) { real.requestNetwork(r, c); Online.tell(real, r, c, null, false); }
    @Override public void requestNetwork(NetworkRequest r, NetworkCallback c, Handler h) { real.requestNetwork(r, c, h); Online.tell(real, r, c, h, false); }
    @Override public void requestNetwork(NetworkRequest r, NetworkCallback c, int ms) { real.requestNetwork(r, c, ms); Online.tell(real, r, c, null, false); }
    @Override public void requestNetwork(NetworkRequest r, NetworkCallback c, Handler h, int ms) { real.requestNetwork(r, c, h, ms); Online.tell(real, r, c, h, false); }
    @Override public void unregisterNetworkCallback(NetworkCallback c) { Online.enough(c); real.unregisterNetworkCallback(c); }

    // What means nothing for a network that isn't there
    @Override public boolean bindProcessToNetwork(Network n) { return Online.is(n) || real.bindProcessToNetwork(n); }
    @Override public void reportBadNetwork(Network n) { if (!Online.is(n)) real.reportBadNetwork(n); }
    @Override public void reportNetworkConnectivity(Network n, boolean ok) { if (!Online.is(n)) real.reportNetworkConnectivity(n, ok); }
    @Override public boolean requestBandwidthUpdate(Network n) { return !Online.is(n) && real.requestBandwidthUpdate(n); }
    @Override public int getMultipathPreference(Network n) { return Online.is(n) ? 0 : real.getMultipathPreference(n); }

    // The rest, as it is
    @Override public void addDefaultNetworkActiveListener(OnNetworkActiveListener l) { real.addDefaultNetworkActiveListener(l); }
    @Override public void removeDefaultNetworkActiveListener(OnNetworkActiveListener l) { real.removeDefaultNetworkActiveListener(l); }
    @Override public boolean getBackgroundDataSetting() { return real.getBackgroundDataSetting(); }
    @Override public Network getBoundNetworkForProcess() { return real.getBoundNetworkForProcess(); }
    @Override public int getConnectionOwnerUid(int p, java.net.InetSocketAddress a, java.net.InetSocketAddress b) { return real.getConnectionOwnerUid(p, a, b); }
    @Override public ProxyInfo getDefaultProxy() { return real.getDefaultProxy(); }
    @Override public int getNetworkPreference() { return real.getNetworkPreference(); }
    @Override public void setNetworkPreference(int p) { real.setNetworkPreference(p); }
    @Override public byte[] getNetworkWatchlistConfigHash() { return real.getNetworkWatchlistConfigHash(); }
    @Override public int getRestrictBackgroundStatus() { return real.getRestrictBackgroundStatus(); }
    @Override public void registerNetworkCallback(NetworkRequest r, PendingIntent i) { real.registerNetworkCallback(r, i); }
    @Override public void requestNetwork(NetworkRequest r, PendingIntent i) { real.requestNetwork(r, i); }
    @Override public void releaseNetworkRequest(PendingIntent i) { real.releaseNetworkRequest(i); }
    @Override public void unregisterNetworkCallback(PendingIntent i) { real.unregisterNetworkCallback(i); }
}
