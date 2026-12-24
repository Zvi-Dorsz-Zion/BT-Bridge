package com.btbridge.app.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Hands one file to another app on this phone that takes files only by an address: for a few minutes, at an address inside the
 * phone. Every app here can reach a local port, so the address has a random part, and nothing else is answered.
 */
class OneFile(private val file: File, private val millis: Long = 5 * 60_000L) : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName(HOST))
    private val path = "/" + WifiLinks.hex(Crypto.random(16)) + "/" + plainName(file.name)
    val url: String get() = "http://$HOST:${server.localPort}$path"

    fun start(): OneFile {
        Thread({
            val end = System.nanoTime() + millis * 1_000_000
            try {
                while (true) {
                    val left = (end - System.nanoTime()) / 1_000_000
                    if (left <= 0) break
                    server.soTimeout = left.toInt().coerceAtLeast(1)
                    val sock = server.accept()
                    Thread({ sock.use { runCatching { serve(it) } } }, "one-file-client").apply { isDaemon = true }.start()
                }
            } catch (_: IOException) {
                // Its time is over, or it was closed.
            }
            close()
        }, "one-file").apply { isDaemon = true }.start()
        return this
    }

    override fun close() { runCatching { server.close() } }

    private fun serve(sock: Socket) {
        sock.soTimeout = 15_000
        val lines = head(sock) ?: return
        val first = lines.substringBefore("\r\n").split(' ')
        val out = sock.getOutputStream()
        val get = first[0] == "GET"
        if (!get && first[0] != "HEAD" || first.getOrNull(1) != path || !file.isFile) {
            out.write(Crypto.utf8("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))
            out.flush()
            return
        }
        out.write(Crypto.utf8("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${file.length()}\r\nConnection: close\r\n\r\n"))
        if (get) file.inputStream().use { it.copyTo(out, 64 * 1024) }
        out.flush()
    }

    /** The first lines of a request, up to the empty one. Null when it isn't one. */
    private fun head(sock: Socket): String? {
        val input = sock.getInputStream().buffered()
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0 || text.length > 16 * 1024) return null
            text.append(c.toChar())
        }
        return text.toString()
    }

    companion object {
        private const val HOST = "127.0.0.1"

        /** A name that needs no encoding in an address. */
        fun plainName(name: String): String {
            val end = name.substringAfterLast('.', "").filter { it.isPlain() }
            val start = name.substringBeforeLast('.').filter { it.isPlain() || it == '-' || it == '_' }.take(60).ifEmpty { "file" }
            return if (end.isEmpty()) start else "$start.$end"
        }

        private fun Char.isPlain() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
    }
}
