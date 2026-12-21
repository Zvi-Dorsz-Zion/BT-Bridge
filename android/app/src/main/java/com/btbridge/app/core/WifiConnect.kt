package com.btbridge.app.core

import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Connecting over Wi-Fi without Bluetooth (PROTOCOL.md section 9): the known port, reading the computer's QR code or a
 * typed address, and the search on the network. The Windows side has the same in WifiConnect.cs.
 */
object WifiConnect {
    /** TCP for connections and UDP for the search. */
    const val PORT = 28415

    /** Where to connect. [fp] is known from the QR code; for a typed address the user compares it on both screens. */
    class Target(val ips: List<String>, val port: Int, val fp: String?)

    /** A computer that answered the search. [name] comes only while its "connect over Wi-Fi" window is open. */
    class Found(val fp: String, val ip: String, val port: Int, val name: String?)

    private val fpShape = Regex("[0-9A-F]{16}")

    /** "BTBRIDGE:1:fp:port:ip,ip", or null when it is some other code. */
    fun parseQr(text: String): Target? {
        val p = text.trim().split(':')
        if (p.size != 5 || p[0] != "BTBRIDGE" || p[1] != "1" || !fpShape.matches(p[2])) return null
        val port = p[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val ips = p[4].split(',').filter(::isIp)
        return if (ips.isEmpty()) null else Target(ips, port, p[2])
    }

    /** "192.168.1.5" or "192.168.1.5:28415", or null when it isn't an address. */
    fun parseAddress(text: String): Target? {
        val p = text.trim().split(':')
        if (p.size > 2 || !isIp(p[0])) return null
        val port = if (p.size == 1) PORT else p[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return Target(listOf(p[0]), port, null)
    }

    private fun isIp(s: String): Boolean {
        val p = s.split('.')
        return p.size == 4 && p.all { x -> x.length in 1..3 && x.all { it in '0'..'9' } && x.toInt() <= 255 }
    }

    private val question = Crypto.utf8("{\"btb\":\"find\"}")

    fun parseAnswer(text: String, ip: String): Found? = try {
        val o = JSONObject(text)
        val fp = o.str("fp") ?: ""
        val port = o.optInt("port")
        if (o.str("btb") == "here" && fpShape.matches(fp) && port in 1..65535) Found(fp, ip, port, o.str("name")) else null
    } catch (_: Exception) { null }

    /**
     * Asks on each network (a socket on it, and its broadcast address) and collects the answers. Blocking.
     * Stops early once [enough] says so.
     */
    fun find(sockets: List<Pair<DatagramSocket, InetAddress>>, timeoutMs: Int, enough: (Found) -> Boolean = { false }): List<Found> {
        val out = LinkedHashMap<String, Found>()
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        var askAt = System.nanoTime()
        val buf = ByteArray(1024)
        while (sockets.isNotEmpty() && System.nanoTime() < end) {
            // Broadcasts get lost easily, so the question goes out again twice a second.
            if (System.nanoTime() >= askAt) {
                for ((s, to) in sockets) runCatching { s.send(DatagramPacket(question, question.size, to, PORT)) }
                askAt = System.nanoTime() + 500_000_000L
            }
            for ((s, _) in sockets) {
                try {
                    s.soTimeout = 100
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val f = parseAnswer(String(buf, 0, p.length, Charsets.UTF_8), p.address.hostAddress ?: continue) ?: continue
                    if (f.fp !in out) out[f.fp] = f
                    if (enough(f)) return out.values.toList()
                } catch (_: SocketTimeoutException) {
                } catch (_: IOException) {
                    Thread.sleep(50)
                }
            }
        }
        return out.values.toList()
    }
}
