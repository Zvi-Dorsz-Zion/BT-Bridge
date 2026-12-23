package com.btbridge.inject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;

public class SelectorTest {
    @Test
    public void homeGoesStraight() {
        for (String h : new String[]{"localhost", "127.0.0.1", "10.0.0.138", "192.168.1.1", "172.16.0.1", "172.31.9.9", "169.254.1.1", "239.255.255.250", "printer", "tv.local", "::1", "[fe80::1]", "fd00::1"})
            assertTrue(h, Selector.near(h));
        for (String h : new String[]{"example.com", "8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.1.1", "10.example.com", "1.2.3", "2606:4700::1111", "local.co.il", null})
            assertFalse(String.valueOf(h), Selector.near(h));
    }

    @Test
    public void sitesGoThroughTheBridge() throws Exception {
        Selector s = new Selector(1234);
        for (String u : new String[]{"https://example.com/", "http://example.com:8080/x", "HTTPS://A.co.il", "https://a_b.example.com/"}) {
            Proxy p = s.select(new URI(u)).get(0);
            assertEquals(u, Proxy.Type.HTTP, p.type());
            assertEquals(1234, ((InetSocketAddress) p.address()).getPort());
        }
        for (String u : new String[]{"http://192.168.1.7/on", "socket://example.com:25", "ftp://example.com/"}) assertEquals(u, Proxy.NO_PROXY, s.select(new URI(u)).get(0));
    }
}
