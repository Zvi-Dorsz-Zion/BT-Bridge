package com.btbridge.app.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The phone's side of "net" (PROTOCOL.md section 11), against a computer that is played here, and the proxy in front of it. */
class NetClientTest {
    private val open = mutableListOf<Closeable>()
    @After fun closeAll() = open.asReversed().forEach { runCatching { it.close() } }

    private object Nobody : RequestHandler {
        override fun handle(s: Session, id: Int, req: JSONObject): JSONObject? = null
        override fun onEvent(s: Session, ev: JSONObject) {}
    }

    private val k1 = ByteArray(32) { 1 }
    private val k2 = ByteArray(32) { 2 }

    private fun sockets(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
        val a = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
        a to ss.accept()
    }

    /**
     * A computer whose every site answers with what it got. "big:1" sends [size] bytes by itself; "no:1" is refused;
     * "deaf:1" takes nothing. It checks that neither side sends more than it was allowed.
     */
    private class Computer(val link: Link, val size: Int) {
        val credit = ConcurrentHashMap<Int, AtomicInteger>()
        val resets = AtomicInteger()
        val targets = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val room = ConcurrentHashMap<Int, AtomicInteger>()
        private val deaf = ConcurrentHashMap.newKeySet<Int>()
        @Volatile var overrun = false
        /** The sites answer here: the link's reading thread has to stay free, to hear that there is room again. */
        private val sites = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sites").apply { isDaemon = true } }

        private fun send(id: Int, kind: Int, body: ByteArray = ByteArray(0)) = NetClient.make(id, kind, body)

        /** Never more than the phone has room for. */
        private fun pay(id: Int, data: ByteArray) {
            var at = 0
            while (at < data.size) {
                val c = credit[id] ?: return
                val n = minOf(c.get(), data.size - at, 4096)
                if (n <= 0) { Thread.sleep(1); continue }
                c.addAndGet(-n)
                link.sendData(send(id, NetRec.DATA, data.copyOfRange(at, at + n)))
                at += n
            }
        }

        fun onRecord(p: ByteArray) {
            val id = Rec.id(p)
            when (p[5].toInt()) {
                NetRec.OPEN -> {
                    val target = String(p, 10, p.size - 10, Charsets.UTF_8)
                    targets += target
                    if (target.startsWith("no:")) { link.send(send(id, NetRec.RESET, byteArrayOf(NetRec.BLOCKED.toByte()))); return }
                    if (target.startsWith("deaf:")) deaf += id
                    credit[id] = AtomicInteger(ByteBuffer.wrap(p, 6, 4).int)
                    room[id] = AtomicInteger(10_000)
                    link.send(send(id, NetRec.OPENED, Crypto.u32(10_000)))
                    if (target.startsWith("big:")) Thread {
                        runCatching { pay(id, pattern(size)); link.sendData(send(id, NetRec.FIN)) }
                    }.start()
                }
                NetRec.DATA -> {
                    val d = p.copyOfRange(6, p.size)
                    if (room[id]!!.addAndGet(-d.size) < 0) overrun = true
                    if (id in deaf) return
                    sites.execute {
                        runCatching {
                            Thread.sleep(1)
                            room[id]!!.addAndGet(d.size)
                            link.send(send(id, NetRec.MORE, Crypto.u32(d.size)))
                            pay(id, d)
                        }
                    }
                }
                NetRec.MORE -> credit[id]?.addAndGet(ByteBuffer.wrap(p, 6, 4).int)
                NetRec.FIN -> sites.execute { runCatching { link.sendData(send(id, NetRec.FIN)) } }
                NetRec.RESET -> { resets.incrementAndGet(); credit.remove(id) }
            }
        }
    }

    private fun connect(size: Int = 0): Pair<Session, Computer> {
        val (a, b) = sockets()
        val s = Session(HandshakeResult(RecordCodec(k1, k2), ByteArray(32), "צד", "windows", "FP", ByteArray(65), "0.7.0", setOf("net")), "", true, Nobody)
        val far = Link(false, b.getInputStream(), b.getOutputStream(), b, RecordCodec(k2, k1))
        val pc = Computer(far, size)
        far.onRecord = { _, p -> if (Rec.type(p) == Rec.NET) pc.onRecord(p) }
        far.start()
        s.attach(Link(false, a.getInputStream(), a.getOutputStream(), a, RecordCodec(k1, k2)))
        open += Closeable { s.close(); far.close() }
        return s to pc
    }

    @Test(timeout = 60_000)
    fun bigAnswerArrivesWhole_andSlowReaderIsWaitedFor() {
        val (s, _) = connect(700_000)
        val c = s.net.open("big", 1)
        val got = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) { if (size() < 200_000) Thread.sleep(2); super.write(b, off, len) }
        }
        c.receiveTo(got)
        assertArrayEquals(pattern(700_000), got.toByteArray())
        assertEquals(700_000L, s.net.received.get())
    }

    @Test(timeout = 60_000)
    fun uploadStaysInsideTheWindow() {
        val (s, pc) = connect()
        val c = s.net.open("echo", 443)
        assertEquals(listOf("echo:443"), pc.targets.toList())
        val data = pattern(150_000)
        val got = ByteArrayOutputStream()
        val reader = Thread { c.receiveTo(got) }.apply { start() }
        c.send(data, 0, data.size)
        c.finish()
        reader.join()
        assertArrayEquals(data, got.toByteArray())
        assertFalse("sent more than allowed", pc.overrun)
        c.close()
        Thread.sleep(200)
        assertEquals("both sides finished, so nothing to cancel", 0, pc.resets.get())
    }

    @Test(timeout = 60_000)
    fun refusalTellsWhy() {
        val (s, _) = connect()
        val e = runCatching { s.net.open("no", 1) }.exceptionOrNull()
        assertEquals(NetRec.BLOCKED, (e as NetRefused).reason)
        assertTrue(Heb.isHebrew(e.message))
    }

    @Test(timeout = 60_000)
    fun closingAndLosingTheLinkEndWhoeverWaits() {
        val (s, pc) = connect()
        fun blocked(end: (NetConn) -> Unit) {
            val c = s.net.open("deaf", 1)
            var failed = false
            // More than the computer takes, so this waits for room that never comes.
            val t = Thread { failed = runCatching { c.send(ByteArray(50_000), 0, 50_000) }.isFailure }.apply { start() }
            Thread.sleep(300)
            assertTrue(t.isAlive)
            end(c)
            t.join(3000)
            assertTrue("still waiting", !t.isAlive && failed)
        }
        blocked { it.close() }
        Thread.sleep(200)
        assertEquals("the computer is told", 1, pc.resets.get())
        blocked { s.close() }
        assertTrue(runCatching { s.net.open("echo", 1) }.isFailure)
    }

    /** PROTOCOL.md section 8: while browsing, a computer that has its internet over Wi-Fi isn't taken off its network. */
    @Test(timeout = 60_000)
    fun browsingKeepsTheComputerOnItsNetwork() {
        val (s, _) = connect()
        val links = WifiLinks({ emptyList() }, { emptyList() }, WifiLinks::plainConnect)
        fun net(wifi: Boolean?) = links.onEvent(s, JSONObject().put("ev", "net").put("port", 0).apply { if (wifi != null) put("wifinet", wifi) })
        assertFalse("not browsing", s.needsPeerWifi)
        s.browsing.incrementAndGet()
        assertTrue("an older computer doesn't say", s.needsPeerWifi)
        net(false)
        assertFalse("on a cable", s.needsPeerWifi)
        net(true)
        assertTrue(s.needsPeerWifi)
        net(false); net(null)
        assertTrue(s.needsPeerWifi)
        s.browsing.decrementAndGet()
        assertFalse(s.needsPeerWifi)
    }

    // ---------------------------------------------------------------- the proxy

    private fun proxy(session: () -> Session?) = LocalProxy(session).also { it.start(); open += it }

    private fun ask(sock: Socket, text: String) = sock.getOutputStream().run { write(text.toByteArray()); flush() }

    private fun head(input: InputStream): String {
        val b = StringBuilder()
        while (!b.endsWith("\r\n\r\n")) b.append(input.read().also { if (it < 0) return b.toString() }.toChar())
        return b.toString()
    }

    private fun LocalProxy.auth() = "Proxy-Authorization: Basic " + B64.encode("$user:$password".toByteArray()) + "\r\n"

    @Test(timeout = 60_000)
    fun withoutThePasswordNothingGoesOut() {
        val (s, pc) = connect()
        val p = proxy { s }
        Socket("127.0.0.1", p.port).use { c ->
            for (wrong in listOf("", "Proxy-Authorization: Basic ${B64.encode("btbridge:guess".toByteArray())}\r\n", "Proxy-Authorization: x\r\n")) {
                ask(c, "CONNECT echo:443 HTTP/1.1\r\nHost: echo:443\r\n$wrong\r\n")
                val h = head(c.getInputStream())
                assertTrue(h, h.startsWith("HTTP/1.1 407 ") && h.contains("Basic realm=\"${p.realm}\""))
            }
            assertEquals("three tries, and that's all", -1, c.getInputStream().read())
        }
        assertTrue("reached the computer: ${pc.targets}", pc.targets.isEmpty())
    }

    @Test(timeout = 60_000)
    fun tunnelPassesBytesBothWays() {
        val (s, _) = connect()
        val p = proxy { s }
        Socket("127.0.0.1", p.port).use { c ->
            // As the browser does it: first without the password, then again on the same connection.
            ask(c, "CONNECT echo:443 HTTP/1.1\r\nHost: echo:443\r\n\r\n")
            assertTrue(head(c.getInputStream()).startsWith("HTTP/1.1 407 "))
            ask(c, "CONNECT echo:443 HTTP/1.1\r\nHost: echo:443\r\n${p.auth()}\r\n")
            assertTrue(head(c.getInputStream()).startsWith("HTTP/1.1 200 "))
            val data = pattern(60_000)
            Thread { c.getOutputStream().write(data); c.shutdownOutput() }.start()
            assertArrayEquals(data, c.getInputStream().readBytes())
        }
    }

    @Test(timeout = 60_000)
    fun plainSiteGetsAnOrdinaryRequest_withoutThePassword() {
        val (s, pc) = connect()
        val p = proxy { s }
        Socket("127.0.0.1", p.port).use { c ->
            ask(c, "POST http://echo:8080/a?b=1 HTTP/1.1\r\nHost: echo:8080\r\n${p.auth()}Proxy-Connection: keep-alive\r\nContent-Length: 5\r\n\r\nhello")
            // This "site" sends back what it got.
            val got = head(c.getInputStream())
            assertEquals("POST /a?b=1 HTTP/1.1\r\nHost: echo:8080\r\nContent-Length: 5\r\nConnection: close\r\n\r\n", got)
            assertEquals("hello", String(ByteArray(5) { c.getInputStream().read().toByte() }))
            // Another request on the same connection could be for another site: it isn't passed on.
            ask(c, "GET http://other/ HTTP/1.1\r\n\r\n")
            assertEquals(-1, runCatching { c.getInputStream().read() }.getOrDefault(-1))
        }
        assertEquals(listOf("echo:8080"), pc.targets.toList())
    }

    @Test(timeout = 60_000)
    fun problemsAreExplained() {
        val (s, _) = connect()
        var now: Session? = s
        val p = proxy { now }
        fun get(url: String) = Socket("127.0.0.1", p.port).use { c ->
            ask(c, "GET $url HTTP/1.1\r\n${p.auth()}\r\n")
            c.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
        assertTrue(get("http://no:1/").contains("חסומה"))
        assertTrue(p.problem("NO")!!.contains("חסומה"))
        assertNull(p.problem("echo"))
        now = null
        assertTrue(get("http://echo/").contains("המחשב לא מחובר"))
        assertTrue(get("ftp://echo/").startsWith("HTTP/1.1 400 "))
    }

    @Test
    fun addresses() {
        assertEquals("a.com" to 443, LocalProxy.hostPort("a.com:443", 0))
        assertEquals("a.com" to 80, LocalProxy.hostPort("a.com", 80))
        assertEquals("::1" to 8080, LocalProxy.hostPort("[::1]:8080", 80))
        assertEquals("::1" to 80, LocalProxy.hostPort("[::1]", 80))
        for (bad in listOf("", ":80", "a.com:", "a.com:0", "a.com:70000", "a.com:x", "[::1", "[::1]x", "::1")) assertNull(bad, LocalProxy.hostPort(bad, 0))
    }

    private companion object {
        fun pattern(n: Int) = ByteArray(n) { ((it * 31 + 7) and 0xff).toByte() }
    }
}
