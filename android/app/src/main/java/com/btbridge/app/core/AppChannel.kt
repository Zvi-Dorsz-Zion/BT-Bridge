package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Messages both ways between an app on this phone and a service on the computer (PROTOCOL.md section 12). Every message arrives
 * once and in order, also when the Wi-Fi link drops in the middle: whatever wasn't acknowledged is sent again on the link that is
 * left. The same as AppChannel.cs. Messages are JSON texts, which nobody here needs to read.
 * [onMessage] and [onEnd] come from the link's reading thread, one at a time, and must not take long.
 */
class AppChannel internal constructor(private val s: Session, val id: Int, private val onMessage: (String) -> Unit, private val onEnd: (String) -> Unit) {
    /** A record that wasn't acknowledged yet. [on]: the link it went out on, or null when it has to be sent. */
    private class Out(val n: Int, val rec: ByteArray) {
        var on: Link? = null
        var at = 0L
    }

    private val lock = Object()
    private val out = ArrayList<Out>()
    private var lastOut = 0
    private val receiving = Any()
    private var nextIn = 1
    private val early = HashMap<Int, ByteArray>()
    private val parts = ByteArrayOutputStream()
    private val over = AtomicBoolean()

    val open: Boolean get() = !over.get()

    init { Thread(::pump, "app-channel").apply { isDaemon = true }.start() }

    // ------------------------------------------------------------------ out

    /** Never blocks. A message on a channel that has ended is dropped. */
    fun send(message: String) {
        if (!open) return
        val bytes = Crypto.utf8(message)
        val chunk = try { if (s.dataLink.isWifi) 64 * 1024 else 8 * 1024 } catch (e: IOException) { return }
        synchronized(lock) {
            var at = 0
            do {
                val n = minOf(chunk, bytes.size - at)
                val body = ByteArray(HEAD + n)
                ByteBuffer.wrap(body).put((if (at + n == bytes.size) WHOLE else PART).toByte()).putInt(++lastOut).put(bytes, at, n)
                out += Out(lastOut, Rec.make(Rec.APP, id, body))
                at += n
            } while (at < bytes.size)
            lock.notifyAll()
        }
    }

    internal fun wake() = synchronized(lock) { lock.notifyAll() }

    private fun pump() {
        while (open) {
            val link = try { s.dataLink } catch (e: IOException) { Thread.sleep(300); continue } // the session is just closing, and ends this too
            val next = synchronized(lock) {
                var flying = 0L
                var first: Out? = null
                val now = System.currentTimeMillis()
                for (o in out) {
                    if (o.on?.alive == false || o.on != null && now - o.at > RESEND_MS) o.on = null
                    if (o.on != null) flying += o.rec.size else if (first == null) first = o
                }
                val window = if (link.isWifi) 512 * 1024 else 64 * 1024
                if (first != null && flying > 0 && flying + first.rec.size > window) first = null
                if (first == null) {
                    // While something is on its way: looks again now and then, for a link that died.
                    if (open) lock.wait(if (out.isEmpty()) 60_000L else 2000L)
                } else {
                    first.on = link
                    first.at = now
                }
                first
            } ?: continue
            try {
                if (next.rec.size <= Session.BULK_RECORD) link.send(next.rec) else link.sendData(next.rec)
                s.touchData()
            } catch (e: IOException) {
                synchronized(lock) { next.on = null }
                Thread.sleep(300)
            }
        }
    }

    // ------------------------------------------------------------------ in

    /** [p]: the whole record. Runs on the link's reading thread: never throws (that would close the link). */
    internal fun onRecord(p: ByteArray) {
        val n = ByteBuffer.wrap(p, 6, 4).int
        when (p[5].toInt()) {
            ACK -> synchronized(lock) {
                out.removeAll { it.n <= n }
                lock.notifyAll()
            }
            END -> finish(String(p, REC_HEAD, p.size - REC_HEAD, Charsets.UTF_8))
            WHOLE, PART -> {
                s.touchData()
                val have = synchronized(receiving) {
                    // Far ahead of what is missing: not something the other side may send.
                    if (n >= nextIn && n - nextIn < 10_000) early[n] = p
                    while (true) {
                        val r = early.remove(nextIn) ?: break
                        nextIn++
                        take(r)
                    }
                    nextIn - 1
                }
                // Lost with its link: what it was about is sent again, and is then acknowledged again.
                runCatching { s.sendControl(record(id, ACK, have)) }
            }
        }
    }

    private fun take(p: ByteArray) {
        val size = p.size - REC_HEAD
        if (p[5].toInt() == WHOLE && parts.size() == 0) {
            deliver(String(p, REC_HEAD, size, Charsets.UTF_8))
            return
        }
        if (parts.size().toLong() + size > MAX_MESSAGE) { close("הודעה ארוכה מדי"); return }
        parts.write(p, REC_HEAD, size)
        if (p[5].toInt() == PART) return
        val text = parts.toString("UTF-8")
        parts.reset()
        deliver(text)
    }

    private fun deliver(text: String) {
        if (!open) return
        try { onMessage(text) } catch (e: Exception) { Log.w("app message: ${e.message}") }
    }

    // ------------------------------------------------------------------ end

    /** Ends it from this side. */
    fun close(why: String = "") {
        if (!open) return
        runCatching { s.sendControl(record(id, END, 0, Crypto.utf8(why))) }
        finish(why)
    }

    /** Without a word to the other side: it ended it, or the connection to it is gone. */
    internal fun finish(why: String) {
        if (!over.compareAndSet(false, true)) return
        s.apps.remove(this)
        wake()
        try { onEnd(why) } catch (e: Exception) { Log.w("app channel end: ${e.message}") }
    }

    internal companion object {
        // What an APP record is about: [u8 kind][u32 number][body]. The record's id is the number of the channel.
        const val WHOLE = 1; const val PART = 2; const val ACK = 3; const val END = 4
        private const val HEAD = 5
        /** With the record's own type and id. */
        const val REC_HEAD = 10
        private const val MAX_MESSAGE = 48L * 1024 * 1024
        /** No answer for this long: the record is lost, or its link is dead and nobody has noticed yet. */
        private const val RESEND_MS = 30_000L

        fun record(id: Int, kind: Int, n: Int, text: ByteArray = ByteArray(0)): ByteArray =
            Rec.make(Rec.APP, id, ByteBuffer.allocate(HEAD + text.size).put(kind.toByte()).putInt(n).put(text).array())
    }
}

/** What apps on this phone ask of the computer of one session (PROTOCOL.md section 12). Only when it has "app". */
class AppHub(private val s: Session) {
    private val all = ConcurrentHashMap<Int, AppChannel>()
    private val ids = AtomicInteger()

    /**
     * Opens a channel to the service [svc]. Messages may already come while this waits. Blocking. [background]: the user lets the app
     * work in the background, so the computer keeps its page for a while after the app has left.
     */
    fun open(app: String, name: String, svc: String, sites: Collection<String>, onMessage: (String) -> Unit, onEnd: (String) -> Unit,
             background: Boolean = false): AppChannel {
        val c = AppChannel(s, ids.incrementAndGet(), onMessage, onEnd)
        all[c.id] = c
        try {
            s.request(JSONObject().put("op", "app-open").put("ch", c.id).put("svc", svc).put("app", app).put("name", name)
                .put("sites", JSONArray(sites)).put("bg", background), timeoutSec = 30)
        } catch (e: Exception) {
            c.close()
            throw e
        }
        return c
    }

    /**
     * One request to a site. Returns what comes before the body, and the body goes into [body], which may begin even before this
     * returns. Blocking. [id]: of the stream, for [Session.cancel].
     */
    fun fetch(id: Int, req: JSONObject, body: StreamSink, cancel: CancelToken): JSONObject {
        s.expectStream(id, body)
        try { return s.request(req.put("op", "app-fetch"), id, timeoutSec = 85, cancel = cancel, bulk = true) }
        catch (e: Exception) {
            s.forgetStream(id)
            if (e !is RemoteException) s.cancel(id)
            throw e
        }
    }

    internal fun onRecord(id: Int, p: ByteArray) {
        if (p.size < AppChannel.REC_HEAD) return
        val c = all[id]
        if (c != null) c.onRecord(p)
        // The computer still talks to one that has ended here.
        else if (p[5].toInt() != AppChannel.ACK && p[5].toInt() != AppChannel.END) runCatching { s.sendControl(AppChannel.record(id, AppChannel.END, 0)) }
    }

    /** A link went away: what was on its way there has to go on the other one. */
    internal fun linkClosed() { for (c in all.values) c.wake() }

    internal fun remove(c: AppChannel) { all.remove(c.id) }

    /** The connection is gone. */
    internal fun closeAll() { for (c in all.values) c.finish("") }
}

/** The computer's separate browser, for signing in to an account in it (PROTOCOL.md section 12). [window]: it is open there now. */
class AccountState(val browser: String, val signed: Boolean, val window: Boolean) {
    companion object {
        private fun of(o: JSONObject) = AccountState(o.str("browser") ?: "", o.bool("signed") == true, o.bool("window") == true)

        /** Blocking. */
        fun read(s: Session) = of(s.request(JSONObject().put("op", "account"), timeoutSec = 20))

        /** Shows the browser's window on the computer, once, with this page. Closing it there is up to the user. Blocking, up to a minute. */
        fun showWindow(s: Session, url: String?) = of(s.request(JSONObject().put("op", "account-window").apply { if (url != null) put("url", url) }, timeoutSec = 60))
    }
}
