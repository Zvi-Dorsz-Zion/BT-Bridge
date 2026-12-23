package com.btbridge.inject;

import android.util.Base64;

import com.btbridge.link.BridgeProxy;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A stop between the app's network code and the bridge's proxy. The bridge wants a name and a password, and much of the code in apps
 * (OkHttp, the browser component) can't give them by itself; they are added here.
 * Every app on the phone sees this port, so only a connection that comes from this very process is served ({@link Own}).
 */
final class Local {
    private static final int MAX_HEAD = 256 * 1024;

    private final ServerSocket server = new ServerSocket(0, 64, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "btbridge-net"); t.setDaemon(true); return t; });
    private final Way way;

    Local(Way w) throws IOException { way = w; }

    int port() { return server.getLocalPort(); }

    void start() {
        pool.execute(() -> {
            while (true) {
                Socket s;
                try { s = server.accept(); } catch (IOException e) { Start.log("closed: " + e); return; }
                pool.execute(() -> serve(s));
            }
        });
    }

    private void serve(Socket s) {
        Socket b = null;
        try {
            if (!Own.has(s.getPort())) { Start.log("refused: not from this app"); return; }
            way.hold(s);
            s.setTcpNoDelay(true);
            s.setSoTimeout(60_000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 16 * 1024);
            byte[] head = head(in);
            if (head == null) return;
            // From here on it may stay silent for as long as the app wants.
            s.setSoTimeout(0);
            int line = 0;
            while (head[line] != '\n') line++;
            String what = new String(head, 0, line, "ISO-8859-1").trim();

            for (int tries = 0; b == null; tries++) {
                BridgeProxy p = way.proxy();
                if (p == null) { Start.log("no way: " + short_(what)); refuse(s.getOutputStream()); return; }
                Socket n = new Socket(Proxy.NO_PROXY);
                try {
                    n.connect(new InetSocketAddress(p.host, p.port), 5000);
                    n.setTcpNoDelay(true);
                    OutputStream o = n.getOutputStream();
                    ByteArrayOutputStream all = new ByteArrayOutputStream(head.length + 200);
                    all.write(head, 0, line + 1);
                    all.write(("Proxy-Authorization: Basic " + Base64.encodeToString((p.user + ":" + p.password).getBytes("UTF-8"), Base64.NO_WRAP) + "\r\n").getBytes("ISO-8859-1"));
                    all.write(head, line + 1, head.length - line - 1);
                    o.write(all.toByteArray());
                    b = n;
                } catch (IOException e) {
                    close(n);
                    // The bridge began again, and its proxy is another one.
                    way.forget(p);
                    if (tries > 0) throw e;
                }
            }
            Start.log("through: " + short_(what));
            Socket there = b;
            pool.execute(() -> {
                try {
                    pass(there.getInputStream(), s.getOutputStream());
                    s.shutdownOutput();
                } catch (IOException e) { close(s); close(there); }
            });
            pass(in, b.getOutputStream());
            b.shutdownOutput();
            // What is still on its way back: the other thread ends when the bridge closes.
            while (!s.isClosed() && !s.isOutputShutdown()) Thread.sleep(200);
        } catch (IOException | InterruptedException e) {
            // The app left, or the connection broke.
        } catch (RuntimeException e) {
            Start.log("error: " + e);
        } finally {
            close(s);
            if (b != null) close(b);
            way.let(s);
        }
    }

    /** Without what comes after the site's name. */
    private static String short_(String line) {
        int slash = line.indexOf("://") < 0 ? -1 : line.indexOf('/', line.indexOf("://") + 3);
        return slash < 0 ? line : line.substring(0, slash);
    }

    private static void pass(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[32 * 1024];
        int n;
        while ((n = in.read(b)) >= 0) out.write(b, 0, n);
    }

    /** The first lines of a request, with the empty one at their end. Null when there is none. */
    private static byte[] head(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(1024);
        for (int ends = 0; ends < 2; ) {
            int c = in.read();
            if (c < 0 || b.size() > MAX_HEAD) return null;
            // An empty line before the request is allowed, and is left out.
            if (b.size() == 0 && (c == '\r' || c == '\n')) continue;
            b.write(c);
            if (c == '\n') ends++; else if (c != '\r') ends = 0;
        }
        return b.toByteArray();
    }

    private static void refuse(OutputStream o) throws IOException {
        o.write("HTTP/1.1 502 No computer\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes("ISO-8859-1"));
        o.flush();
    }

    private static void close(Socket s) { try { s.close(); } catch (IOException ignored) { } }
}
