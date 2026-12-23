package com.btbridge.inject;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

/** The browser component inside the app. It has a network of its own, and a setting of its own for a proxy. */
final class Web {
    private Web() { }

    static void lead(int port) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) { Start.log("web: too old"); return; }
        ProxyConfig.Builder b = new ProxyConfig.Builder().addProxyRule("http://127.0.0.1:" + port);
        // The same as in Selector. The phone itself is left out by the component's own rule.
        for (String home : new String[]{"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "*.local"}) b.addBypassRule(home);
        ProxyController.getInstance().setProxyOverride(b.build(), Runnable::run, () -> Start.log("web: ready"));
    }
}
