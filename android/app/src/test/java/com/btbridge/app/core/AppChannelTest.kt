package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Messages of apps (PROTOCOL.md section 12): once and in order, whatever happens to the links. The other side here is a small one of its own. */
class AppChannelTest {
    private class Node : RequestHandler {
        override fun handle(s: Session, id: Int, req: JSONObject): JSONObject = JSONObject().put("ok", true)
        override fun onEvent(s: Session, ev: JSONObject) {}
    }

    private fun sockets(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
        val a = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
        a to ss.accept()
    }

    private val k1 = ByteArray(32) { 1 }
    private val k2 = ByteArray(32) { 2 }

    private fun link(wifi: Boolean, s: Socket, mine: Boolean) =
        Link(wifi, s.getInputStream(), s.getOutputStream(), s, if (mine) RecordCodec(k1, k2) else RecordCodec(k2, k1))

    /** The computer: opens what it is asked to, acknowledges, and puts whole messages together. */
    private class Computer {
        val got = LinkedBlockingQueue<String>()
        private var next = 1
        private val early = HashMap<Int, ByteArray>()
        private val parts = ByteArrayOutputStream()

        fun onRecord(l: Link, p: ByteArray) = synchronized(this) {
            val id = Rec.id(p)
            if (Rec.type(p) == Rec.REQ) { l.send(Rec.json(Rec.RES, id, JSONObject().put("ok", true))); return@synchronized }
            if (Rec.type(p) != Rec.APP || p[5].toInt() !in 1..2) return@synchronized
            val n = ByteBuffer.wrap(p, 6, 4).int
            if (n >= next) early[n] = p
            while (true) {
                val r = early.remove(next) ?: break
                next++
                parts.write(r, 10, r.size - 10)
                if (r[5].toInt() == 1) { got.put(parts.toString("UTF-8")); parts.reset() }
            }
            runCatching { l.send(AppChannel.record(id, AppChannel.ACK, next - 1)) }
        }
    }

    private fun session() = Session(HandshakeResult(RecordCodec(k1, k2), ByteArray(32), "צד", "windows", "FP", ByteArray(65), "0.10.0", setOf("app", "bulk")), "", true, Node())

    @Test(timeout = 60_000)
    fun longAndShortMessagesKeepTheirOrder() {
        val pc = Computer()
        val s = session()
        val (a, b) = sockets()
        s.attach(link(false, a, true))
        val far = link(false, b, false).apply { onRecord = pc::onRecord; start() }
        try {
            val c = s.apps.open("pkg", "שם", "test", listOf("example.com"), {}, {})
            val sent = (1..40).map { i -> "$i:" + "א".repeat(if (i % 7 == 0) 90_000 else i) }
            sent.forEach { c.send(it) }
            for (m in sent) assertEquals(m, pc.got.poll(20, TimeUnit.SECONDS))
        } finally { s.close(); far.close() }
    }

    /** The Wi-Fi link takes messages and loses them, and then closes: they come again over Bluetooth, each of them once. */
    @Test(timeout = 60_000)
    fun whatWasLostWithTheWifiComesAgain() {
        val pc = Computer()
        val s = session()
        val (a, b) = sockets()
        s.attach(link(false, a, true))
        val far = link(false, b, false).apply { onRecord = pc::onRecord; start() }
        val hole = sockets()
        try {
            val c = s.apps.open("pkg", "שם", "test", emptyList(), {}, {})
            val wifi = link(true, hole.first, true)
            s.attach(wifi)
            val sent = (1..10).map { "הודעה $it" }
            sent.forEach { c.send(it) }
            assertEquals(null, pc.got.poll(500, TimeUnit.MILLISECONDS))
            wifi.close("בדיקה")
            for (m in sent) assertEquals(m, pc.got.poll(20, TimeUnit.SECONDS))
            assertEquals(null, pc.got.poll(500, TimeUnit.MILLISECONDS))
        } finally { s.close(); far.close(); hole.second.close() }
    }

    @Test(timeout = 60_000)
    fun messagesFromTheComputerOutOfOrder() {
        val pc = Computer()
        val s = session()
        val (a, b) = sockets()
        s.attach(link(false, a, true))
        val far = link(false, b, false).apply { onRecord = pc::onRecord; start() }
        val got = LinkedBlockingQueue<String>()
        val ended = LinkedBlockingQueue<String>()
        try {
            val c = s.apps.open("pkg", "שם", "test", emptyList(), { got.put(it) }, { ended.put(it) })
            fun rec(kind: Int, n: Int, t: String) = AppChannel.record(c.id, kind, n, Crypto.utf8(t))
            far.send(rec(AppChannel.WHOLE, 3, "ג"))
            far.send(rec(AppChannel.PART, 1, "א"))
            far.send(rec(AppChannel.WHOLE, 2, "ב"))
            far.send(rec(AppChannel.WHOLE, 2, "שוב"))
            assertEquals("אב", got.poll(5, TimeUnit.SECONDS))
            assertEquals("ג", got.poll(5, TimeUnit.SECONDS))
            assertEquals(null, got.poll(300, TimeUnit.MILLISECONDS))
            far.send(rec(AppChannel.END, 0, "סוף"))
            assertEquals("סוף", ended.poll(5, TimeUnit.SECONDS))
            assertTrue(!c.open)
        } finally { s.close(); far.close() }
    }
}
