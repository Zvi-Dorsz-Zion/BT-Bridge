package com.btbridge.inject;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.List;

/** Tells the app's network code to go through {@link Local}. What is in the phone itself or at home goes straight there. */
final class Selector extends ProxySelector {
    private final List<Proxy> there;

    Selector(int port) throws UnknownHostException {
        there = Collections.singletonList(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(InetAddress.getByAddress("127.0.0.1", new byte[]{127, 0, 0, 1}), port)));
    }

    @Override
    public List<Proxy> select(URI u) {
        if (u == null) throw new IllegalArgumentException("uri");
        String kind = u.getScheme();
        boolean web = "http".equalsIgnoreCase(kind) || "https".equalsIgnoreCase(kind);
        // A name that isn't a proper one (with "_", for example) has no host here, and is still a site.
        return web && !near(u.getHost()) ? there : Collections.singletonList(Proxy.NO_PROXY);
    }

    /** Nothing to do: there is no other way. */
    @Override
    public void connectFailed(URI u, SocketAddress a, IOException e) { }

    /** This phone, or something in the home network: an air conditioner, a printer. By the name only, without looking it up. */
    static boolean near(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.indexOf(':') >= 0) return h.equals("::1") || h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb") || h.startsWith("fc") || h.startsWith("fd");
        if (h.indexOf('.') < 0 || h.endsWith(".local") || h.endsWith(".localhost")) return true;
        String[] p = h.split("\\.");
        if (p.length != 4) return false;
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            if (p[i].isEmpty() || p[i].length() > 3) return false;
            for (char c : p[i].toCharArray()) { if (c < '0' || c > '9') return false; n[i] = n[i] * 10 + c - '0'; }
        }
        return n[0] == 127 || n[0] == 10 || n[0] == 0 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] >= 16 && n[1] < 32
            || n[0] == 169 && n[1] == 254 || n[0] >= 224;
    }
}
