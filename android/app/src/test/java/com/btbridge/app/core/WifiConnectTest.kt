package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Connecting over Wi-Fi without Bluetooth (PROTOCOL.md section 9), both sides in Kotlin. */
class WifiConnectTest {
    private class MemStore(override val deviceName: String) : Store {
        val list = CopyOnWriteArrayList<TrustedDevice>()
        override val pwSalt = Crypto.b64(ByteArray(16) { 7 })
        override val pwIter = 10_000
        override val hasPassword = true
        private val key = Crypto.pbkdf2("סיסמה", ByteArray(16) { 7 }, 10_000)
        override fun passwordKey() = key
        override fun findByFp(fp: String) = list.firstOrNull { it.fp == fp }
        override fun findByAddress(address: String) = if (address.isEmpty()) null else list.firstOrNull { it.address == address }
        override fun trust(fp: String, pub: ByteArray, name: String, address: String, os: String) {
            list.removeAll { it.fp == fp }
            list += TrustedDevice(fp, Crypto.b64(pub), name, address, os)
        }
        override fun touch(fp: String, name: String, address: String) {}
    }

    private class Peer(name: String) {
        val store = MemStore(name)
        val me = Identity(Crypto.newKeyPair())
    }

    private val computer = Peer("מחשב")
    private val phone = Peer("טלפון")
    private var asked = 0

    /** Runs both sides of a handshake; [open] null = the other side answers as on Bluetooth. Throws what the phone's side threw. */
    private fun handshake(open: Boolean?, confirm: ConfirmPeer): HandshakeResult {
        val pool = Executors.newSingleThreadExecutor()
        return ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            Socket(InetAddress.getLoopbackAddress(), ss.localPort).use { a ->
                ss.accept().use { b ->
                    a.soTimeout = 10_000
                    b.soTimeout = 10_000
                    val server = pool.submit<Result<HandshakeResult>> {
                        runCatching { Handshake.server(b.getInputStream(), b.getOutputStream(), computer.me, computer.store, "windows", "", Lockout(), null, open) }
                    }
                    try {
                        val r = Handshake.client(a.getInputStream(), a.getOutputStream(), phone.me, phone.store, "android", "",
                            { _, _ -> asked++; PasswordAnswer("סיסמה", true) }, confirm)
                        assertTrue(server.get(10, TimeUnit.SECONDS).isSuccess)
                        r
                    } finally {
                        a.close()
                        pool.shutdown()
                    }
                }
            }
        }
    }

    private fun code(open: Boolean?, confirm: ConfirmPeer = ConfirmPeer { _, _ -> true }) =
        (runCatching { handshake(open, confirm) }.exceptionOrNull() as? AuthException)?.code

    @Test(timeout = 60_000)
    fun firstConnectionThenKnown() {
        var seen = ""
        val r = handshake(true) { _, fp -> seen = fp; true }
        assertEquals(computer.me.fp, seen)
        assertEquals(computer.me.fp, r.peerFp)
        assertEquals(1, asked)
        // Known on both sides: no password, also while the window is closed.
        handshake(false) { _, _ -> true }
        assertEquals(1, asked)
    }

    @Test(timeout = 60_000)
    fun passwordIsNeverAskedBeforeTheComputerProvedItself() {
        assertEquals("no proof of identity", "sig", code(open = null))
        assertEquals("window closed", "closed", code(open = false))
        assertTrue("user said no", runCatching { handshake(true) { _, _ -> false } }.exceptionOrNull() is CancellationException)
        assertEquals("another computer", "other", code(open = true) { _, _ -> throw AuthException("other", "אחר") })
        assertEquals(0, asked)
    }

    /** Someone on the network answers with the real computer's public key, but with a one-time key of its own. */
    @Test(timeout = 60_000)
    fun impostorWithTheRealPublicKeyIsRefused() {
        val impostor = Identity(Crypto.newKeyPair())
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            Socket(InetAddress.getLoopbackAddress(), ss.localPort).use { a ->
                ss.accept().use { b ->
                    val t = Thread {
                        val c = Wire.read(b.getInputStream())
                        val eph = Crypto.publicBytes(Crypto.newKeyPair().public as java.security.interfaces.ECPublicKey)
                        val sig = impostor.sign(Crypto.concat(Crypto.utf8("btb-h"), Crypto.sha256(c), eph))
                        Wire.write(b.getOutputStream(), Crypto.utf8(JSONObject().put("v", 2).put("name", "מחשב").put("os", "windows")
                            .put("id", Crypto.b64(computer.me.public)).put("eph", Crypto.b64(eph)).put("nonce", "").put("trusted", false).put("open", true)
                            .put("hs", Crypto.b64(sig)).put("pw", JSONObject().put("salt", computer.store.pwSalt).put("iter", 10_000).put("set", true)).toString()))
                    }.apply { start() }
                    val e = runCatching {
                        Handshake.client(a.getInputStream(), a.getOutputStream(), phone.me, phone.store, "android", "",
                            { _, _ -> asked++; PasswordAnswer("סיסמה", true) }, { _, _ -> true })
                    }.exceptionOrNull()
                    t.join()
                    assertEquals("sig", (e as AuthException).code)
                    assertEquals(0, asked)
                }
            }
        }
    }

    @Test
    fun codesAndAddresses() {
        val t = WifiConnect.parseQr("BTBRIDGE:1:0123456789ABCDEF:28415:192.168.1.5,10.0.0.2")!!
        assertEquals("0123456789ABCDEF", t.fp)
        assertEquals(28415, t.port)
        assertEquals(listOf("192.168.1.5", "10.0.0.2"), t.ips)
        for (bad in listOf("https://example.com", "BTBRIDGE:2:0123456789ABCDEF:28415:192.168.1.5", "BTBRIDGE:1:xyz:28415:192.168.1.5",
            "BTBRIDGE:1:0123456789ABCDEF:0:192.168.1.5", "BTBRIDGE:1:0123456789ABCDEF:28415:", "BTBRIDGE:1:0123456789ABCDEF:28415:evil.example"))
            assertNull(bad, WifiConnect.parseQr(bad))
        assertEquals(WifiConnect.PORT, WifiConnect.parseAddress(" 192.168.1.5 ")!!.port)
        assertEquals(5000, WifiConnect.parseAddress("192.168.1.5:5000")!!.port)
        for (bad in listOf("", "192.168.1", "192.168.1.300", "host", "192.168.1.5:99999", "1.2.3.4:5:6")) assertNull(bad, WifiConnect.parseAddress(bad))
        assertEquals("1844-6744-0737-0955-1615", Crypto.fingerprintAllDigits("FFFFFFFFFFFFFFFF"))
        assertEquals("0000-0000-0000-0000-0001", Crypto.fingerprintAllDigits("0000000000000001"))
    }

    @Test(timeout = 30_000)
    fun search() {
        assertNull(WifiConnect.parseAnswer("{\"btb\":\"here\",\"fp\":\"zz\",\"port\":1}", "1.1.1.1"))
        assertNull(WifiConnect.parseAnswer("junk", "1.1.1.1"))
        assertNotNull(WifiConnect.parseAnswer("{\"btb\":\"here\",\"fp\":\"0123456789ABCDEF\",\"port\":5}", "1.1.1.1"))
        val local = InetAddress.getLoopbackAddress()
        // The port is taken when the real program (or another test) runs on this computer.
        val answering = runCatching { DatagramSocket(InetSocketAddress(local, WifiConnect.PORT)) }.getOrNull()
        org.junit.Assume.assumeTrue(answering != null)
        answering!!.use { srv ->
            Thread {
                runCatching {
                    val q = DatagramPacket(ByteArray(200), 200)
                    srv.receive(q)
                    val a = Crypto.utf8("{\"btb\":\"here\",\"fp\":\"0123456789ABCDEF\",\"port\":28415,\"name\":\"מחשב\"}")
                    srv.send(DatagramPacket(a, a.size, q.socketAddress))
                }
            }.apply { isDaemon = true }.start()
            DatagramSocket().use { s ->
                val found = WifiConnect.find(listOf(Pair(s, local)), 5000) { true }
                assertEquals("מחשב", found.single().name)
                assertEquals("127.0.0.1", found.single().ip)
            }
        }
    }
}
