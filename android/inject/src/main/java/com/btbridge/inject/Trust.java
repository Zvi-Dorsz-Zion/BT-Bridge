package com.btbridge.inject;

import android.content.Context;
import android.net.http.X509TrustManagerExtensions;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.security.InvalidAlgorithmParameterException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.TrustManagerFactorySpi;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * NetFree on the computer signs the sites with its own certificates, and an app doesn't know them. They are added to what Android
 * trusts, for this app alone. Nothing else is accepted, and an app that chose certificates of its own keeps to them.
 */
public final class Trust {
    private static Context app;
    private static Provider system;
    private static KeyStore own;

    private Trust() { }

    static void install(Context c) throws NoSuchAlgorithmException {
        app = c;
        String kind = TrustManagerFactory.getDefaultAlgorithm();
        system = TrustManagerFactory.getInstance(kind).getProvider();
        Security.insertProviderAt(new Added(kind), 1);
    }

    /** Read only when it is first needed. */
    private static synchronized KeyStore own() throws KeyStoreException {
        if (own != null) return own;
        try {
            KeyStore k = KeyStore.getInstance(KeyStore.getDefaultType());
            k.load(null, null);
            int n = 0;
            for (Certificate x : CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(Start.read(app, "btbridge/netfree_ca.pem"))))
                k.setCertificateEntry("netfree" + n++, x);
            Start.log("trust: " + n);
            return own = k;
        } catch (KeyStoreException e) { throw e; } catch (Exception e) { throw new KeyStoreException(e); }
    }

    @SuppressWarnings("deprecation")
    public static final class Added extends Provider {
        public Added(String kind) {
            super("BtBridgeTrust", 1.0, "NetFree, through the bridge");
            put("TrustManagerFactory." + kind, Factory.class.getName());
        }
    }

    public static final class Factory extends TrustManagerFactorySpi {
        private TrustManagerFactory base;
        private X509TrustManager more;

        public Factory() { }

        private static TrustManagerFactory make() throws KeyStoreException {
            try { return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm(), system); }
            catch (NoSuchAlgorithmException e) { throw new KeyStoreException(e); }
        }

        @Override
        protected void engineInit(KeyStore k) throws KeyStoreException {
            base = make();
            base.init(k);
            more = null;
            if (k != null) return;
            TrustManagerFactory f = make();
            f.init(own());
            for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) more = (X509TrustManager) t;
        }

        @Override
        protected void engineInit(ManagerFactoryParameters p) throws InvalidAlgorithmParameterException {
            try { base = make(); } catch (KeyStoreException e) { throw new InvalidAlgorithmParameterException(e); }
            base.init(p);
            more = null;
        }

        @Override
        protected TrustManager[] engineGetTrustManagers() {
            TrustManager[] all = base.getTrustManagers().clone();
            if (more != null) for (int i = 0; i < all.length; i++) {
                if (Build.VERSION.SDK_INT >= 24 && all[i] instanceof X509ExtendedTrustManager && more instanceof X509ExtendedTrustManager)
                    all[i] = new Both24((X509ExtendedTrustManager) all[i], (X509ExtendedTrustManager) more);
                else if (all[i] instanceof X509TrustManager) all[i] = new Both((X509TrustManager) all[i], more);
            }
            return all;
        }
    }

    private interface Check { void run(boolean second) throws CertificateException; }

    /** What Android says, and only if it says no, NetFree. When both say no the first answer is told. */
    private static void either(Check c) throws CertificateException {
        try { c.run(false); }
        catch (CertificateException e) { try { c.run(true); } catch (CertificateException x) { throw e; } }
    }

    private static List<X509Certificate> chain(X509TrustManager a, X509TrustManager b, X509Certificate[] chain, String how, String host) throws CertificateException {
        try { return new X509TrustManagerExtensions(a).checkServerTrusted(chain, how, host); }
        catch (CertificateException e) {
            try { return new X509TrustManagerExtensions(b).checkServerTrusted(chain, how, host); } catch (CertificateException x) { throw e; }
        }
    }

    private static X509Certificate[] issuers(X509TrustManager a, X509TrustManager b) {
        X509Certificate[] one = a.getAcceptedIssuers(), two = b.getAcceptedIssuers(), all = Arrays.copyOf(one, one.length + two.length);
        System.arraycopy(two, 0, all, one.length, two.length);
        return all;
    }

    /** Android 5 and 6. */
    public static final class Both implements X509TrustManager {
        private final X509TrustManager a, b;
        Both(X509TrustManager a, X509TrustManager b) { this.a = a; this.b = b; }
        @Override public void checkClientTrusted(X509Certificate[] c, String how) throws CertificateException { a.checkClientTrusted(c, how); }
        @Override public void checkServerTrusted(X509Certificate[] c, String how) throws CertificateException { either(second -> (second ? b : a).checkServerTrusted(c, how)); }
        /** Android and OkHttp look for this one by its name. */
        public List<X509Certificate> checkServerTrusted(X509Certificate[] c, String how, String host) throws CertificateException { return chain(a, b, c, how, host); }
        @Override public X509Certificate[] getAcceptedIssuers() { return issuers(a, b); }
    }

    /** From Android 7. */
    public static final class Both24 extends X509ExtendedTrustManager {
        private final X509ExtendedTrustManager a, b;
        Both24(X509ExtendedTrustManager a, X509ExtendedTrustManager b) { this.a = a; this.b = b; }
        @Override public void checkClientTrusted(X509Certificate[] c, String how) throws CertificateException { a.checkClientTrusted(c, how); }
        @Override public void checkClientTrusted(X509Certificate[] c, String how, Socket s) throws CertificateException { a.checkClientTrusted(c, how, s); }
        @Override public void checkClientTrusted(X509Certificate[] c, String how, SSLEngine e) throws CertificateException { a.checkClientTrusted(c, how, e); }
        @Override public void checkServerTrusted(X509Certificate[] c, String how) throws CertificateException { either(second -> (second ? b : a).checkServerTrusted(c, how)); }
        @Override public void checkServerTrusted(X509Certificate[] c, String how, Socket s) throws CertificateException { either(second -> (second ? b : a).checkServerTrusted(c, how, s)); }
        @Override public void checkServerTrusted(X509Certificate[] c, String how, SSLEngine e) throws CertificateException { either(second -> (second ? b : a).checkServerTrusted(c, how, e)); }
        public List<X509Certificate> checkServerTrusted(X509Certificate[] c, String how, String host) throws CertificateException { return chain(a, b, c, how, host); }
        @Override public X509Certificate[] getAcceptedIssuers() { return issuers(a, b); }
    }
}
