package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/** Big answers over Wi-Fi (PROTOCOL.md section 6, "bulk"): which link they take, and what happens when that link is dead. */
class BulkTest {
    private class Node(val answerSize: Int) : RequestHandler {
        val asked = AtomicInteger()
        override fun handle(s: Session, id: Int, req: JSONObject): JSONObject {
            asked.incrementAndGet()
            return JSONObject().put("items", JSONArray()).put("text", "x".repeat(answerSize))
        }
        override fun onEvent(s: Session, ev: JSONObject) {}
    }

    private fun sockets(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
        val a = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
        a to ss.accept()
    }

    private val k1 = ByteArray(32) { 1 }
    private val k2 = ByteArray(32) { 2 }

    private fun session(caps: Set<String>, initiator: Boolean, node: Node) =
        Session(HandshakeResult(RecordCodec(k1, k2), ByteArray(32), "צד", "windows", "FP", ByteArray(65), "0.6.0", caps), "", initiator, node)

    private fun link(wifi: Boolean, s: Socket, first: Boolean) =
        Link(wifi, s.getInputStream(), s.getOutputStream(), s, if (first) RecordCodec(k1, k2) else RecordCodec(k2, k1))

    /** Bluetooth works; the Wi-Fi link looks alive on both sides, but nothing that goes into it ever arrives. */
    private fun deadWifi(caps: Set<String>, size: Int, check: (Session, Node, Session) -> Unit) {
        val node = Node(size)
        val a = session(caps, true, Node(0))
        val b = session(caps, false, node)
        val (ba, bb) = sockets()
        a.attach(link(false, ba, true))
        b.attach(link(false, bb, false))
        val holes = listOf(sockets(), sockets())
        a.attach(link(true, holes[0].first, true))
        b.attach(link(true, holes[1].first, false))
        try { check(a, node, b) } finally { a.close(); b.close(); holes.forEach { it.second.close() } }
    }

    @Test(timeout = 60_000)
    fun lostBigAnswerIsAskedAgain() {
        val before = Session.askAgainSec
        Session.askAgainSec = 1
        try {
            deadWifi(setOf("bulk"), 20_000) { a, node, _ ->
                val res = a.request(JSONObject().put("op", "list"), timeoutSec = 10)
                assertEquals(20_000, res.getString("text").length)
                assertEquals("asked twice", 2, node.asked.get())
            }
        } finally { Session.askAgainSec = before }
    }

    @Test(timeout = 60_000)
    fun smallAnswersAndOldPeersStayOnBluetooth() {
        deadWifi(setOf("bulk"), 100) { a, node, _ ->
            a.request(JSONObject().put("op", "list"), timeoutSec = 5)
            assertEquals(1, node.asked.get())
        }
        // The other side is an older version: even a big answer goes over Bluetooth, as before.
        deadWifi(emptySet(), 20_000) { a, node, _ ->
            a.request(JSONObject().put("op", "list"), timeoutSec = 5)
            assertEquals(1, node.asked.get())
        }
    }

    @Test
    fun requestsThatChangeSomethingAreNeverSentTwice() {
        for (op in listOf("delete", "rename", "mkdir", "write", "read", "launch", "notif-reply", "ring", "screen-open", "direct", "bookmark"))
            assertEquals(op, 0L, Session.againAfter(op))
        assertTrue(Session.againAfter("list") > 0)
        assertTrue(Session.againAfter("pages") > 0)
    }
}
