package com.btbridge.app.core

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A proxy inside the phone, for this app's own browser screen only: whatever it asks for goes to the computer, and from
 * there to the internet (PROTOCOL.md section 11). The rest of the phone isn't affected.
 *
 * Android gives every app on the phone a way to a local port, so each request must carry [user] and [password], which are
 * made anew each time and never leave this app. [session] is asked for each connection, so a computer that connected again
 * is used at once.
 */
class LocalProxy(private val session: () -> Session?) : Closeable {
    val user = "btbridge"
    val password = hex(Crypto.random(24))
    /** What the browser is told that the password is for. Random too, so no site can ask for the same one. */
    val realm = "btbridge-" + hex(Crypto.random(8))

    private val server = ServerSocket(0, 64, InetAddress.getByName(HOST))
    val port: Int get() = server.localPort

    private val expected = Crypto.utf8("Basic " + B64.encode(Crypto.utf8("$user:$password")))
    private val open: MutableSet<Socket> = java.util.Collections.newSetFromMap(ConcurrentHashMap())

    /** Why the last tries to reach sites failed, by the site's name. The browser itself only says that there was no connection. */
    private val problems = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 50
    }

    fun problem(host: String): String? = synchronized(problems) { problems[host.lowercase()] }

    fun start() {
        workers.execute {
            while (true) {
                val sock = try { server.accept() } catch (e: IOException) { break }
                if (open.size >= MAX_CLIENTS) { runCatching { sock.close() }; continue }
                open += sock
                // Closed between "accept" and this line: nobody else would close it.
                if (server.isClosed) runCatching { sock.close() }
                workers.execute {
                    try { serve(sock) }
                    catch (_: Exception) { } // the browser left, or the connection broke: nothing to answer any more
                    finally {
                        open -= sock
                        runCatching { sock.close() }
                    }
                }
            }
        }
    }

    override fun close() {
        runCatching { server.close() }
        for (s in open) runCatching { s.close() }
    }

    /** The first lines of a request. */
    private class Head(val method: String, val target: String, val headers: List<Pair<String, String>>) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
        val chunked: Boolean get() = header("Transfer-Encoding") != null
        /** The length of what follows the headers; null when it isn't a number. */
        val length: Long? get() = header("Content-Length").let { if (it == null) 0L else it.toLongOrNull()?.takeIf { n -> n >= 0 } }
    }

    private fun serve(sock: Socket) {
        sock.tcpNoDelay = true
        // Browsers open connections ahead of time, but whoever doesn't say anything is let go.
        sock.soTimeout = 60_000
        val input = BufferedInputStream(sock.getInputStream(), 16 * 1024)
        val out = sock.getOutputStream()
        var tries = 0
        while (true) {
            val h = readHead(input) ?: return
            if (!Crypto.same(h.header("Proxy-Authorization")?.let { Crypto.utf8(it) }, expected)) {
                // The browser asks the first time without the password, and then again with it on the same connection.
                val again = ++tries < 3 && !h.chunked && h.length == 0L
                out.write(Crypto.utf8("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"$realm\"\r\n" +
                    "Content-Length: 0\r\nConnection: ${if (again) "keep-alive" else "close"}\r\n\r\n"))
                out.flush()
                if (!again) return
                continue
            }
            // From here on a connection may stay silent for as long as the browser wants.
            sock.soTimeout = 0
            if (h.method == "CONNECT") tunnel(sock, h, input, out) else plain(sock, h, input, out)
            return
        }
    }

    /** An https site (or any other encrypted connection): the bytes pass as they are, and only the browser and the site can read them. */
    private fun tunnel(sock: Socket, h: Head, input: InputStream, out: OutputStream) {
        val (host, port) = hostPort(h.target, 0) ?: return refuse(out, 400, "כתובת לא תקינה")
        val c = connect(host, port, out) ?: return
        try {
            out.write(Crypto.utf8("HTTP/1.1 200 Connection established\r\n\r\n"))
            out.flush()
            back(sock, c, out)
            val buf = ByteArray(NetRec.chunk(c.link))
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                c.send(buf, 0, n)
            }
            c.finish()
            c.awaitDone()
        } finally {
            c.close()
        }
    }

    /**
     * An http site. One request for each connection: the next one may be for another site, and this way the end of the answer
     * doesn't have to be looked for.
     */
    private fun plain(sock: Socket, h: Head, input: InputStream, out: OutputStream) {
        val left = h.length
        if (h.chunked || left == null) return refuse(out, 411, "הבקשה לא נתמכת")
        if (!h.target.startsWith("http://", ignoreCase = true)) return refuse(out, 400, "כתובת לא תקינה")
        val rest = h.target.substring(7)
        val slash = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val (host, port) = hostPort(rest.substring(0, slash).substringAfterLast('@'), 80) ?: return refuse(out, 400, "כתובת לא תקינה")
        val path = rest.substring(slash).let { if (it.startsWith("/")) it else "/$it" }
        val c = connect(host, port, out) ?: return
        try {
            back(sock, c, out)
            val lines = StringBuilder("${h.method} $path HTTP/1.1\r\n")
            for ((name, value) in h.headers) if (name.lowercase() !in ownHeaders) lines.append("$name: $value\r\n")
            val head = lines.append("Connection: close\r\n\r\n").toString().toByteArray(Charsets.ISO_8859_1)
            c.send(head, 0, head.size)
            val buf = ByteArray(NetRec.chunk(c.link))
            var more: Long = left
            while (more > 0) {
                val n = input.read(buf, 0, minOf(more, buf.size.toLong()).toInt())
                if (n < 0) return
                c.send(buf, 0, n)
                more -= n
            }
            // The answer passes on the other thread. When it is over the browser closes; it may also leave before, or want
            // something else, and that needs a new connection.
            input.read()
        } finally {
            c.close()
        }
    }

    /** Passes what the site sends to the browser, on a thread of its own. The browser's side is closed when it is over. */
    private fun back(sock: Socket, c: NetConn, out: OutputStream) = workers.execute {
        try {
            c.receiveTo(out)
            out.flush()
            // Everything arrived. The browser reads it to its end and closes; its closing ends the other thread.
            sock.shutdownOutput()
            c.done()
        } catch (_: Exception) {
            c.close()
            runCatching { sock.close() }
        }
    }

    /** Null when there is no connection; the browser has been told then. */
    private fun connect(host: String, port: Int, out: OutputStream): NetConn? {
        val s = session()
        val why = if (s == null || s.closed) "המחשב לא מחובר" else try {
            return s.net.open(host, port).also { synchronized(problems) { problems.remove(host.lowercase()) } }
        } catch (e: Exception) { Heb.of(e) }
        synchronized(problems) { problems[host.lowercase()] = why }
        refuse(out, 502, why)
        return null
    }

    private fun refuse(out: OutputStream, code: Int, why: String) {
        val body = Crypto.utf8("<!doctype html><html dir=\"rtl\" lang=\"he\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">" +
            "<title>הדף לא נפתח</title><body style=\"font-family:sans-serif;padding:24px\"><h2>הדף לא נפתח</h2><p>${why.trimEnd('.')}.</p>")
        out.write(Crypto.utf8("HTTP/1.1 $code Error\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"))
        out.write(body)
        out.flush()
    }

    private fun readHead(input: InputStream): Head? {
        val b = java.io.ByteArrayOutputStream(1024)
        var ends = 0 // line ends in a row
        while (ends < 2) {
            val c = input.read()
            if (c < 0) return null
            b.write(c)
            if (b.size() > MAX_HEAD) throw IOException("הבקשה ארוכה מדי")
            if (c == '\n'.code) ends++ else if (c != '\r'.code) ends = 0
        }
        val lines = b.toString("ISO-8859-1").split("\n").map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size != 3) return null
        return Head(first[0].uppercase(), first[1], lines.drop(1).mapNotNull { l ->
            val colon = l.indexOf(':')
            if (colon <= 0) null else l.substring(0, colon).trim() to l.substring(colon + 1).trim()
        })
    }

    companion object {
        const val HOST = "127.0.0.1"
        private const val MAX_CLIENTS = 128
        private const val MAX_HEAD = 256 * 1024
        /** Between the browser and this proxy only: a site must not get them, above all not the password. */
        private val ownHeaders = setOf("connection", "proxy-connection", "proxy-authorization", "keep-alive")
        private val workers = Executors.newCachedThreadPool { r -> Thread(r, "net-proxy").apply { isDaemon = true } }

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

        /** "site:port", "site" or "[IPv6]:port". Null when it isn't an address. */
        fun hostPort(text: String, usual: Int): Pair<String, Int>? {
            val end = if (text.startsWith("[")) text.indexOf(']').also { if (it < 0) return null } + 1 else text.indexOf(':').let { if (it < 0) text.length else it }
            val host = text.substring(0, end).removePrefix("[").removeSuffix("]")
            val port = if (end >= text.length) usual else {
                if (text[end] != ':') return null
                text.substring(end + 1).let { if (it.isEmpty()) usual else it.toIntOrNull() ?: return null }
            }
            return if (host.isEmpty() || host.length > 255 || port !in 1..65535) null else host to port
        }
    }
}
