package com.btbridge.app.core

import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

interface RequestHandler {
    /** Returns the response, or null when the handler replied itself (streams). Runs on a worker thread. */
    fun handle(s: Session, id: Int, req: JSONObject): JSONObject?
    fun onEvent(s: Session, ev: JSONObject)
}

/** Consumer of an incoming DATA…END stream. */
interface StreamSink {
    fun onData(buf: ByteArray, off: Int, len: Int)
    fun onEnd(end: JSONObject)
    fun onFail(why: String)
}

/** One authenticated connection to another device, over one or two links. */
class Session(hr: HandshakeResult, val peerAddress: String, val initiator: Boolean, private val handler: RequestHandler,
              /** The other side's address, when this connection was opened over Wi-Fi without Bluetooth (PROTOCOL.md section 9). */
              val wifiAddress: String? = null) {
    val peerName = hr.peerName
    val peerOs = hr.peerOs
    val peerFp = hr.peerFp
    val linkKey = hr.linkKey
    /** The other side's program version ("0.3.0") and optional features. */
    val peerApp = hr.peerApp
    val peerCaps = hr.peerCaps
    fun has(cap: String) = cap in peerCaps
    @Volatile var closed = false
        private set
    /** When the connection was made (monotonic milliseconds), for the "both sides connected at once" rule. */
    val createdAt: Long = System.nanoTime() / 1_000_000

    /** Wi-Fi addresses the other side announced (PROTOCOL.md section 5). */
    @Volatile var peerIps: List<String> = emptyList()
    @Volatile var peerPort = 0

    /** The computer's internet comes over its Wi-Fi (or it didn't say): a direct network would cut it off. */
    @Volatile var peerInternetOnWifi = true
    /** How many screens are browsing through this computer now. */
    val browsing = AtomicInteger()
    /** Browsing now, so the computer has to stay on its own Wi-Fi network (PROTOCOL.md section 8). */
    val needsPeerWifi: Boolean get() = browsing.get() > 0 && peerInternetOnWifi

    /** Wi-Fi link ids already accepted on this session: a recorded hello can't be replayed (PROTOCOL.md section 6). */
    val usedLinkIds: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    var onChanged: ((Session) -> Unit)? = null
    var onClosed: ((Session) -> Unit)? = null
    /** The Wi-Fi link dropped while Bluetooth is still up. */
    var onWifiLost: ((Session) -> Unit)? = null

    private val gate = Any()
    private var bt: Link? = null
    private var wifi: Link? = null
    private val nextId = AtomicLong(if (initiator) -1 else 0)
    private val pending = ConcurrentHashMap<Int, Promise<JSONObject>>()
    private val done = ConcurrentHashMap<Int, Promise<JSONObject>>()
    private val sinks = ConcurrentHashMap<Int, SinkEntry>()
    private val outgoing = ConcurrentHashMap<Int, CancelToken>()

    private val cancelHandlers = ConcurrentHashMap<Int, () -> Unit>()

    /** What [Usb] remembers about the cable to this computer (PROTOCOL.md section 10). */
    val usbLock = Any()
    @Volatile var usbUntil = 0L
    @Volatile var usbRetryAt = 0L

    /** A file that the other side is moving to or from the cable now: it reports how much is done. */
    class UsbWork(private val progress: (Long) -> Unit) {
        @Volatile var at = System.currentTimeMillis()
            private set
        fun report(done: Long) { at = System.currentTimeMillis(); progress(done) }
    }
    private val usbWork = ConcurrentHashMap<Int, UsbWork>()

    /** Connections to the internet through this computer (PROTOCOL.md section 11). Only when it has "net". */
    val net = NetClient(this)
    /** Other apps on this phone that work through the computer (PROTOCOL.md section 12). Only when it has "app". */
    val apps = AppHub(this)

    /** Last time a file or screen stream moved data (for closing an idle direct network). */
    @Volatile var lastDataActivity = System.currentTimeMillis()
        private set
    val hasActiveStreams: Boolean get() = sinks.isNotEmpty() || outgoing.isNotEmpty() || cancelHandlers.isNotEmpty()

    /** Sticky streams (files) fail when their link drops. Screen streams survive a link change. */
    private class SinkEntry(val sink: StreamSink, val sticky: Boolean) {
        @Volatile var link: Link? = null
        @Volatile var lastActivity = System.currentTimeMillis()
    }

    private val watchdog = timer.scheduleAtFixedRate({
        val now = System.currentTimeMillis()
        for ((id, e) in sinks) if (now - e.lastActivity > 90_000 && sinks.remove(id) != null) e.sink.onFail("ההעברה נתקעה")
    }, 15, 15, TimeUnit.SECONDS)

    val hasWifi: Boolean get() = synchronized(gate) { wifi?.alive == true }
    val linkText: String
        get() = synchronized(gate) { if (wifi?.alive != true) "בלוטוס" else if (bt == null) "וויפי" else "וויפי + בלוטוס" }

    private fun control(): Link = synchronized(gate) { bt ?: wifi } ?: throw IOException("החיבור נסגר")

    val dataLink: Link
        get() = synchronized(gate) { wifi?.takeIf { it.alive } ?: bt } ?: throw IOException("החיבור נסגר")

    /**
     * Big control records (a long folder listing, search results, a long copied text) take the Wi-Fi link when there is
     * one: they are heavy for Bluetooth. Small ones, among them every request that changes something, stay on Bluetooth,
     * so a Wi-Fi link that just died can't lose them (PROTOCOL.md section 6, "bulk").
     */
    private fun linkFor(record: ByteArray): Link =
        (if (record.size >= BULK_RECORD && has("bulk")) synchronized(gate) { wifi?.takeIf { it.alive } } else null) ?: control()

    fun attach(link: Link) {
        val old = synchronized(gate) {
            if (link.isWifi) wifi.also { wifi = link } else bt.also { bt = link }
        }
        link.onRecord = ::dispatch
        link.onClosed = ::linkClosed
        link.start()
        old?.close("הוחלף")
        Log.w("session $peerName: ${link.kind} link up")
        onChanged?.invoke(this)
    }

    private fun linkClosed(link: Link) {
        var wifiLost = false
        val dead = synchronized(gate) {
            if (bt === link) bt = null
            if (wifi === link) { wifi = null; wifiLost = true }
            bt == null && wifi == null
        }
        net.linkClosed(link)
        apps.linkClosed()
        for ((id, e) in sinks) if (dead || (e.sticky && e.link === link)) sinks.remove(id)?.sink?.onFail("החיבור נותק")
        if (dead) close()
        else {
            onChanged?.invoke(this)
            if (wifiLost) onWifiLost?.invoke(this)
        }
    }

    /** Closes the Wi-Fi link when its network is going away, instead of waiting until it is noticed. Bluetooth goes on. */
    fun dropWifi() { synchronized(gate) { if (bt != null) wifi else null }?.close("הרשת הישירה נסגרת") }

    fun close() {
        val links = synchronized(gate) {
            if (closed) return
            closed = true
            listOfNotNull(bt, wifi)
        }
        watchdog.cancel(false)
        links.forEach { it.close() }
        pending.values.forEach { it.completeExceptionally(IOException("החיבור נסגר")) }
        done.values.forEach { it.completeExceptionally(IOException("החיבור נסגר")) }
        outgoing.values.forEach { it.cancel() }
        sinks.values.forEach { it.sink.onFail("החיבור נסגר") }
        sinks.clear()
        net.closeAll()
        apps.closeAll()
        Log.w("session $peerName closed")
        onClosed?.invoke(this)
    }

    /**
     * Closes on purpose, and says so first (PROTOCOL.md section 5, "bye"): "user" when the user disconnected.
     * Waits up to a second and a half, so not for the main thread.
     */
    fun leave(why: String) {
        if (!closed && has("bye")) {
            runCatching { sendEvent(JSONObject().put("ev", "bye").put("why", why)) }
            // The other side closes when it reads this, and that closes this side too.
            repeat(30) { if (!closed) Thread.sleep(50) }
        }
        close()
    }

    // ------------------------------------------------------------------ outgoing

    fun newId(): Int = nextId.addAndGet(2).toInt()

    /** [bulk]: the request itself may be long, and then goes over Wi-Fi like a long answer. */
    fun request(req: JSONObject, id: Int? = null, timeoutSec: Long = 60, cancel: CancelToken? = null, bulk: Boolean = false): JSONObject {
        val rid = id ?: newId()
        val f = Promise<JSONObject>()
        pending[rid] = f
        try {
            val rec = Rec.json(Rec.REQ, rid, req)
            (if (bulk) linkFor(rec) else control()).send(rec)
            cancel?.onCancel { f.completeExceptionally(CancellationException("בוטל")) }
            val res = try { await(f, rid, req, timeoutSec) }
                catch (e: TimeoutException) { throw IOException("אין תשובה מהמכשיר השני") }
                catch (e: ExecutionException) { throw e.cause ?: e }
            throwIfError(res)
            return res
        } finally {
            pending.remove(rid)
        }
    }

    /**
     * Waits for the answer. A big answer comes over Wi-Fi, and is lost when that link is already dead without anyone
     * having noticed. A question that changes nothing is then asked once more, for an answer over Bluetooth.
     */
    private fun await(f: Promise<JSONObject>, id: Int, req: JSONObject, timeoutSec: Long): JSONObject {
        val first = if (has("bulk") && hasWifi) againAfter(req.str("op")) else 0L
        if (first <= 0 || first >= timeoutSec) return f.get(timeoutSec, TimeUnit.SECONDS)
        try { return f.get(first, TimeUnit.SECONDS) } catch (_: TimeoutException) { }
        Log.w("session $peerName: no answer to ${req.str("op")}, asking again")
        control().send(Rec.json(Rec.REQ, id, JSONObject(req.toString()).put("again", true)))
        return f.get(timeoutSec - first, TimeUnit.SECONDS)
    }

    /** [again]: the first answer got lost on Wi-Fi, so this one goes over Bluetooth whatever its size. */
    fun reply(id: Int, o: JSONObject, again: Boolean = false) {
        val r = Rec.json(Rec.RES, id, o)
        (if (again) control() else linkFor(r)).send(r)
    }
    fun sendEvent(o: JSONObject) = control().send(Rec.json(Rec.EVT, 0, o))
    /** An event that may be long (copied text). */
    fun sendBulkEvent(o: JSONObject) { val r = Rec.json(Rec.EVT, 0, o); linkFor(r).send(r) }

    /**
     * An event that should arrive fast (screen input and screen acks): on Wi-Fi when it is up, otherwise Bluetooth.
     * The other side accepts events on either link. It is still a control record, so it goes before data on that link.
     */
    fun sendFastEvent(o: JSONObject) = dataLink.send(Rec.json(Rec.EVT, 0, o))
    /** A short record that must not wait behind data (the acknowledgements of an app's channel). */
    internal fun sendControl(rec: ByteArray) = control().send(rec)
    fun sendDone(id: Int, o: JSONObject) = control().send(Rec.json(Rec.DONE, id, o))

    fun cancel(id: Int) {
        outgoing[id]?.cancel()
        sinks.remove(id)?.sink?.onFail("בוטל")
        cancelHandlers.remove(id)?.invoke()
        runCatching { control().send(Rec.make(Rec.CANCEL, id)) }
    }

    fun forgetStream(id: Int) { sinks.remove(id) }

    fun expectStream(id: Int, sink: StreamSink, sticky: Boolean = true) { sinks[id] = SinkEntry(sink, sticky) }

    /** Runs when the other side cancels stream id (long-running sources such as screen sharing). */
    fun expectCancel(id: Int, onCancel: () -> Unit) { cancelHandlers[id] = onCancel }
    fun forgetCancel(id: Int) { cancelHandlers.remove(id) }
    fun touchData() { lastDataActivity = System.currentTimeMillis() }

    fun expectDone(id: Int): Promise<JSONObject> = Promise<JSONObject>().also { done[id] = it }

    fun forgetDone(id: Int) { done.remove(id) }

    fun expectUsb(id: Int, progress: (Long) -> Unit): UsbWork = UsbWork(progress).also { usbWork[id] = it }
    fun forgetUsb(id: Int) { usbWork.remove(id) }

    /** Tells the other side how much of a cable transfer is done (PROTOCOL.md section 10). */
    fun sendUsb(id: Int, bytes: Long) {
        touchData()
        sendEvent(JSONObject().put("ev", "usb").put("id", id).put("done", bytes))
    }

    /** The end of a stream whose contents went over the cable (or why they didn't). */
    fun sendEnd(id: Int, o: JSONObject) = control().send(Rec.json(Rec.END, id, o))

    /** Waits for the other side to finish with a file from the cable, as long as it keeps reporting. */
    fun awaitUsbDone(f: Promise<JSONObject>, work: UsbWork): JSONObject {
        while (true) {
            try { return f.get(30, TimeUnit.SECONDS) }
            catch (e: TimeoutException) { if (System.currentTimeMillis() - work.at > 120_000) throw IOException("אין תשובה מהמכשיר השני") }
            catch (e: ExecutionException) { throw e.cause ?: e }
        }
    }

    /** Sends src as DATA records on the data link, then END on the same link. Blocking. */
    fun streamOut(id: Int, src: InputStream, progress: ((Int) -> Unit)?, cancel: CancelToken?) {
        val link = dataLink
        val token = CancelToken()
        cancel?.onCancel { token.cancel() }
        outgoing[id] = token
        try {
            val buf = ByteArray(link.chunkSize)
            while (true) {
                token.throwIfCancelled()
                val n = src.read(buf)
                if (n < 0) break
                if (n == 0) continue
                link.sendData(Rec.make(Rec.DATA, id, buf, 0, n), token)
                progress?.invoke(n)
                touchData()
            }
            link.sendData(Rec.json(Rec.END, id, JSONObject().put("ok", true)))
        } catch (e: CancellationException) {
            runCatching { link.sendData(Rec.json(Rec.END, id, JSONObject().put("err", "cancelled"))) }
            throw e
        } catch (e: Exception) {
            // A local read error: tell the other side, so it doesn't wait for the rest.
            if (link.alive) runCatching { link.sendData(Rec.json(Rec.END, id, JSONObject().put("err", Heb.of(e)))) }
            throw e
        } finally {
            outgoing.remove(id)
        }
    }

    // ------------------------------------------------------------------ incoming

    private fun dispatch(link: Link, p: ByteArray) {
        val id = Rec.id(p)
        when (Rec.type(p)) {
            Rec.REQ -> {
                val req = Rec.parseJson(p)
                workers.execute { handleRequest(id, req) }
            }
            Rec.RES -> pending.remove(id)?.complete(Rec.parseAnswer(p))
            Rec.DONE -> done.remove(id)?.complete(Rec.parseJson(p))
            Rec.DATA -> sinks[id]?.also { touchData() }?.let { e ->
                if (e.link == null) e.link = link
                e.lastActivity = System.currentTimeMillis()
                try { e.sink.onData(p, 5, p.size - 5) }
                catch (ex: Exception) {
                    sinks.remove(id)
                    e.sink.onFail(Heb.of(ex))
                    runCatching { control().send(Rec.make(Rec.CANCEL, id)) }
                }
            }
            Rec.END -> sinks.remove(id)?.let { e ->
                val o = Rec.parseJson(p)
                val err = o.str("err")
                if (err != null) e.sink.onFail(if (err == "cancelled") "בוטל" else err) else e.sink.onEnd(o)
            }
            Rec.CANCEL -> {
                outgoing[id]?.cancel()
                sinks.remove(id)?.sink?.onFail("בוטל בצד השני")
                cancelHandlers.remove(id)?.invoke()
            }
            Rec.NET -> net.onRecord(id, p)
            Rec.APP -> apps.onRecord(id, p)
            Rec.EVT -> try {
                val ev = Rec.parseJson(p)
                if (ev.str("ev") == "usb") usbProgress(ev.getInt("id"), ev.long("done")) else handler.onEvent(this, ev)
            } catch (e: Exception) { Log.w("event: ${e.message}") }
        }
    }

    /** Nothing moves on the stream itself while its file is on the cable, so this is what keeps it alive. */
    private fun usbProgress(id: Int, bytes: Long) {
        touchData()
        sinks[id]?.lastActivity = System.currentTimeMillis()
        usbWork[id]?.report(bytes)
    }

    private fun handleRequest(id: Int, req: JSONObject) {
        val res: JSONObject? = try {
            handler.handle(this, id, req)
        } catch (e: RemoteException) {
            JSONObject().put("err", e.code).put("msg", Heb.of(e))
        } catch (e: FileNotFoundException) {
            JSONObject().put("err", "notfound").put("msg", Heb.of(e))
        } catch (e: SecurityException) {
            JSONObject().put("err", "denied").put("msg", Heb.of(e))
        } catch (e: CancellationException) {
            null
        } catch (e: Exception) {
            JSONObject().put("err", "io").put("msg", Heb.of(e))
        }
        if (res != null) runCatching { reply(id, res, again = req.bool("again") == true) }
    }

    companion object {
        /** From this size a control record is "big" (PROTOCOL.md section 6). */
        const val BULK_RECORD = 4096

        /** Seconds to wait before asking again, or 0 for a request that must not be sent twice. A search takes up to 20 by itself. */
        fun againAfter(op: String?): Long = when (op) {
            "list", "info", "windows", "apps", "log", "pages", "pc-tabs", "window-url", "outline", "word", "word-find", "chat", "chat-list", "media", "console", "settings-get", "browser-profiles" -> askAgainSec
            "search" -> askAgainSec + 20
            else -> 0
        }
        /** Settable for the tests. */
        @Volatile var askAgainSec = 12L

        private val workers = Executors.newCachedThreadPool { r -> Thread(r, "bridge-worker").apply { isDaemon = true } }
        private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "session-timer").apply { isDaemon = true } }

        /**
         * Both sides connected to each other at the same moment (two connections a few seconds apart, in opposite
         * directions). Each side must keep the same one, or each closes the one the other kept: the one opened by the
         * device with the lower fingerprint stays. The Windows side has exactly the same rule (Bridge.KeepOlder).
         * An older connection is always replaced, since it may be one that died without anyone noticing yet.
         */
        fun keepOlder(olderInitiator: Boolean, olderAgeMs: Long, newInitiator: Boolean, myFp: String, peerFp: String): Boolean {
            if (olderAgeMs > 10_000 || olderInitiator == newInitiator) return false
            val olderOpener = if (olderInitiator) myFp else peerFp
            val newOpener = if (newInitiator) myFp else peerFp
            // Ordinal comparison, like string.CompareOrdinal on Windows.
            return olderOpener < newOpener
        }

        fun throwIfError(o: JSONObject) {
            val err = o.str("err") ?: return
            throw RemoteException(err, o.str("msg") ?: err)
        }
    }
}
