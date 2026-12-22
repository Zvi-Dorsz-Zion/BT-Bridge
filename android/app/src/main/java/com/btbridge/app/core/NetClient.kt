package com.btbridge.app.core

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What a NET record is about, and why a connection was refused or ended (PROTOCOL.md section 11). The same numbers as NetRelay.cs. */
object NetRec {
    const val OPEN = 1; const val OPENED = 2; const val DATA = 3; const val MORE = 4; const val FIN = 5; const val RESET = 6

    const val CLOSED = 0; const val BLOCKED = 1; const val NO_NAME = 2; const val UNREACHABLE = 3
    const val TIMED_OUT = 4; const val DENIED = 5; const val TOO_MANY = 6

    /** Small records on Bluetooth: a big upload must not hold up everything else in the queue. */
    fun chunk(l: Link): Int = if (l.isWifi) 64 * 1024 else 4 * 1024
    /** How much may be on its way for one connection before this side has taken it. */
    fun window(l: Link): Int = if (l.isWifi) 512 * 1024 else 64 * 1024

    fun why(reason: Int): String = when (reason) {
        BLOCKED -> "הכתובת הזו נמצאת במחשב עצמו או ברשת הביתית, והגישה אליה מהטלפון חסומה"
        NO_NAME -> "האתר לא נמצא. בדוק שהכתובת נכונה, ושיש אינטרנט במחשב"
        UNREACHABLE -> "האתר לא מקבל חיבורים, או שאין אינטרנט במחשב"
        TIMED_OUT -> "האתר לא ענה בזמן"
        DENIED -> "השליטה במחשב הזה כבויה בהגדרות של גשר בלוטוס במחשב"
        TOO_MANY -> "פתוחים יותר מדי חיבורים בבת אחת"
        else -> "החיבור לאתר נסגר"
    }
}

/** The computer didn't open a connection to a site. [reason]: one of those in [NetRec]. */
class NetRefused(val reason: Int) : IOException(NetRec.why(reason))

/**
 * Connections to the internet through the computer (PROTOCOL.md section 11, "net"). One per session.
 * Used by [LocalProxy], for the browser screen that the phone draws itself.
 */
class NetClient(private val s: Session) {
    private val conns = ConcurrentHashMap<Int, NetConn>()
    private val ids = AtomicInteger()

    /** Bytes that came from sites and that went to them, for showing how much a page took. */
    val received = AtomicLong()
    val sent = AtomicLong()

    /** Opens a connection from the computer to [host]. Blocking; throws [NetRefused] when the computer can't or won't. */
    fun open(host: String, port: Int): NetConn {
        // It stays on this link, both ways, so nothing arrives out of order when a faster one comes up.
        val link = s.dataLink
        val c = NetConn(this, link, ids.incrementAndGet())
        conns[c.id] = c
        try {
            val target = Crypto.utf8((if (':' in host) "[$host]" else host) + ":" + port)
            link.send(make(c.id, NetRec.OPEN, Crypto.concat(Crypto.u32(NetRec.window(link)), target)))
            c.awaitOpen(OPEN_LIMIT_MS)
            return c
        } catch (e: Exception) {
            c.close()
            throw e
        }
    }

    /** A NET record arrived. Runs on the link's reading thread: never blocks, and never throws (that would close the link). */
    fun onRecord(id: Int, p: ByteArray) {
        if (p.size < 6) return
        s.touchData()
        // Not there any more: the computer hasn't heard yet that it ended.
        val c = conns[id] ?: return
        when (p[5].toInt()) {
            NetRec.OPENED -> if (p.size == 10) c.opened(number(p))
            NetRec.DATA -> { received.addAndGet(p.size - HEAD.toLong()); c.arrived(p) }
            NetRec.MORE -> if (p.size == 10) c.addCredit(number(p))
            NetRec.FIN -> c.arrived(null)
            NetRec.RESET -> c.ended(NetRefused(if (p.size > 6) p[6].toInt() else NetRec.CLOSED))
        }
    }

    private fun number(p: ByteArray) = ByteBuffer.wrap(p, HEAD, 4).int

    /** A link closed: whatever was on its way there is lost, so the connections that used it can't go on. */
    fun linkClosed(link: Link) {
        for (c in conns.values) if (c.link === link) c.ended(IOException("החיבור נותק"))
    }

    fun closeAll() { for (c in conns.values) c.ended(IOException("החיבור נסגר")) }

    internal fun remove(c: NetConn) { conns.remove(c.id) }
    internal fun countSent(n: Int) { sent.addAndGet(n.toLong()); s.touchData() }

    companion object {
        /** The record's type and id, and the kind of NET record. */
        internal const val HEAD = 6
        /** The computer gives up after 25 seconds; the rest is for a slow link. */
        private const val OPEN_LIMIT_MS = 35_000L

        internal fun make(id: Int, kind: Int, body: ByteArray = ByteArray(0), off: Int = 0, len: Int = body.size): ByteArray {
            val b = ByteArray(1 + len)
            b[0] = kind.toByte()
            System.arraycopy(body, off, b, 1, len)
            return Rec.make(Rec.NET, id, b)
        }
    }
}

/** One connection to a site. One thread sends and another receives; [close] may come from anywhere. */
class NetConn internal constructor(private val owner: NetClient, val link: Link, val id: Int) {
    private val lock = Object()
    private var isOpen = false
    /** Why it can't go on. */
    private var error: IOException? = null
    /** How many bytes the computer can take now. */
    private var credit = 0
    /** Whole DATA records that weren't taken yet, and how much more may come before the computer is told that there is room. */
    private val waiting = ArrayDeque<ByteArray>()
    private var room = NetRec.window(link)
    private var allArrived = false
    private var allSent = false
    private var handedOn = false
    /** Lets [close] end a wait for a place in the link's queue. */
    private val stop = CancelToken()

    internal fun awaitOpen(limitMs: Long) = synchronized(lock) {
        val until = System.nanoTime() + limitMs * 1_000_000
        while (!isOpen) {
            error?.let { throw it }
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) throw NetRefused(NetRec.TIMED_OUT)
            lock.wait(left)
        }
    }

    internal fun opened(window: Int) = synchronized(lock) {
        if (!isOpen && window > 0) credit = window
        isOpen = true
        lock.notifyAll()
    }

    internal fun addCredit(n: Int) = synchronized(lock) {
        if (n > 0 && credit <= Int.MAX_VALUE / 2 - n) credit += n
        lock.notifyAll()
    }

    /** Null = the site has no more to send. */
    internal fun arrived(record: ByteArray?) {
        val tooMuch = synchronized(lock) {
            if (record == null) allArrived = true
            else {
                room -= record.size - NetClient.HEAD
                if (room >= 0) waiting.addLast(record)
            }
            lock.notifyAll()
            room < 0
        }
        // More than it was allowed: the other side doesn't follow the protocol, and could fill the memory.
        if (tooMuch) close()
    }

    /** Ended by the other side, or together with its link. */
    internal fun ended(why: IOException) {
        owner.remove(this)
        synchronized(lock) {
            if (error == null) error = why
            waiting.clear()
            lock.notifyAll()
        }
        stop.cancel()
    }

    /** Sends to the site. Blocks while the computer has no room for more. */
    fun send(buf: ByteArray, off: Int, len: Int) {
        var at = off
        val end = off + len
        while (at < end) {
            val n = synchronized(lock) {
                while (credit <= 0 && error == null) lock.wait()
                error?.let { throw it }
                minOf(credit, end - at, NetRec.chunk(link)).also { credit -= it }
            }
            link.sendData(NetClient.make(id, NetRec.DATA, buf, at, n), stop)
            owner.countSent(n)
            at += n
        }
    }

    /** Nothing more to send. In the same queue as the data, so it can't get there before it. */
    fun finish() {
        synchronized(lock) {
            if (allSent || error != null) return
            allSent = true
            lock.notifyAll()
        }
        link.sendData(NetClient.make(id, NetRec.FIN), stop)
    }

    /** Passes everything the site sends to [out], until it has no more. Blocking. */
    fun receiveTo(out: OutputStream) {
        var taken = 0
        while (true) {
            val p = next() ?: return
            out.write(p, NetClient.HEAD, p.size - NetClient.HEAD)
            taken += p.size - NetClient.HEAD
            if (taken < NetRec.window(link) / 4) continue
            synchronized(lock) { room += taken }
            link.send(NetClient.make(id, NetRec.MORE, Crypto.u32(taken)))
            taken = 0
        }
    }

    private fun next(): ByteArray? {
        var until = 0L
        while (true) synchronized(lock) {
            waiting.removeFirstOrNull()?.let { return it }
            if (allArrived) return null
            error?.let { throw it }
            if (!allSent) lock.wait()
            else {
                // Our side is closed: a site that stays silent then won't say anything any more.
                val now = System.nanoTime() / 1_000_000
                if (until == 0L) until = now + SILENT_LIMIT_MS
                if (now >= until) throw IOException("האתר לא סיים")
                lock.wait(until - now)
            }
        }
    }

    /** Everything that [receiveTo] got was handed on. */
    fun done() = synchronized(lock) {
        handedOn = true
        lock.notifyAll()
    }

    /** After [finish]: waits for the site to finish too. */
    fun awaitDone() = synchronized(lock) { while (!handedOn && error == null) lock.wait() }

    /** Ends it, wherever it is. After both sides finished there is nobody to tell. */
    fun close() {
        val tell = synchronized(lock) { error == null && !(allSent && allArrived) }
        ended(IOException("נסגר"))
        if (tell) runCatching { link.send(NetClient.make(id, NetRec.RESET, byteArrayOf(NetRec.CLOSED.toByte()))) }
    }

    private companion object {
        const val SILENT_LIMIT_MS = 60_000L
    }
}
