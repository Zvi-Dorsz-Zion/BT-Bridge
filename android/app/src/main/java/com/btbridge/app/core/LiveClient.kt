package com.btbridge.app.core

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** What came for a file of the page. [status] is 200 or 404. [fullW] and [fullH]: the picture was made smaller, and this is its real size. */
class LiveResult(val status: Int, val mime: String = "", val tag: String = "", val packed: Boolean = false,
                 val fullW: Int = 0, val fullH: Int = 0, internal val raw: ByteArray = ByteArray(0)) {
    /** The contents, unpacked. */
    fun body(): ByteArray = if (!packed) raw else try {
        val z = Inflater(true)
        try { LiveClient.unpack(z, raw, 0) } finally { z.end() }
    } catch (e: DataFormatException) { throw IOException("קובץ פגום") }

    companion object { val NONE = LiveResult(404) }
}

/** A file that the page needs, there already or on its way. It always ends, with 404 when it can't be had. */
class LiveFile internal constructor(val url: String, val width: Int, internal val key: String) {
    private val result = Promise<LiveResult>()
    private val listeners = ArrayList<(LiveResult) -> Unit>()
    /** Threads that wait in [await]: the browser itself waits for this file. */
    internal val waited = AtomicInteger()
    // The rest is guarded by the client's lock.
    /** The newest picture of the page that asked for it, and how many asked. */
    internal var wantedAt = 0L
    internal var wanted = 1
    internal var cuts = 0

    /** Null while it is on its way. */
    val now: LiveResult? get() = if (result.isDone) result.get() else null

    /** Null when it didn't come within this time. */
    fun await(ms: Long): LiveResult? {
        waited.incrementAndGet()
        try { return result.get(ms, TimeUnit.MILLISECONDS) }
        catch (_: TimeoutException) { return null }
        finally { waited.decrementAndGet() }
    }

    /** Runs [f] when it ended, or now if it did. Usually on the link's reading thread: it must not block. */
    fun whenDone(f: (LiveResult) -> Unit) {
        val r = synchronized(listeners) { now.also { if (it == null) listeners += f } }
        if (r != null) f(r)
    }

    internal fun end(r: LiveResult) {
        val all = synchronized(listeners) {
            if (!result.complete(r)) return
            ArrayList(listeners).also { listeners.clear() }
        }
        for (f in all) runCatching { f(r) }
    }
}

/** An answer for the phone's browser component, which must know the kind of the file before the file itself is here. */
class LiveAnswer(val status: Int, val mime: String, val charset: String?, val body: InputStream)

/**
 * The phone's side of a live copy (PROTOCOL.md section 7, "live"), without the drawing: unpacks what happened in the page,
 * and brings the files the page needs. [ScreenClient] hands it the messages. Plain JVM code, for the unit tests.
 *
 * @param send an input event of this type
 * @param sendAck "message number … was dealt with"
 * @param askWhole asks for the whole page again
 */
class LiveClient(
    private val send: (type: String, extra: JSONObject.() -> Unit) -> Unit,
    private val sendAck: (Long) -> Unit,
    private val askWhole: () -> Unit,
    private val store: LiveFiles? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /**
     * What happened in the page: a JSON list of events in UTF-8. With start = true the page begins anew. Called on the link's
     * reading thread. Whoever draws it calls [drawn] afterwards, also when it failed: without that the computer stops sending.
     */
    var onEvents: ((seq: Long, start: Boolean, json: ByteArray) -> Unit)? = null

    private val gate = Any()
    private var closed = false

    // ------------------------------------------------------------------ messages

    private var last = 0L
    private var acked = 0L
    private var inflater: Inflater? = null
    /** Something is missing, so events mean nothing until the page begins anew. So it is before the first one, too. */
    private var lost = true
    private var lostAt = NEVER
    private var askedAt = NEVER
    /** The newest picture of the page that arrived, and those that weren't drawn yet. */
    private var newest = 0L
    private val undrawn = ArrayDeque<Long>()

    /** The picture of the page that is on the screen now ("d" of a tap or a scroll). 0: none yet. */
    @Volatile var shown = 0L
        private set

    /** A whole message of kind [EVENTS] or [FILE]. */
    fun onMessage(m: ByteArray) {
        if (m.size < 6) throw ProtocolException("הודעה קטועה")
        val seq = number(m, 1)
        when (m[0].toInt()) {
            EVENTS -> events(seq, m)
            FILE -> part(seq, m)
            else -> throw ProtocolException("הודעה לא מוכרת")
        }
    }

    /** A picture came in the same stream. It shares the numbers. */
    fun onPicture(seq: Long) { synchronized(gate) { arrived(seq) } }

    /** Message [seq] is on the screen. */
    fun drawn(seq: Long) = synchronized(gate) {
        while (undrawn.isNotEmpty() && undrawn.first() <= seq) shown = undrawn.removeFirst()
        ack(seq)
    }

    /** Only upwards: the computer goes by the last one it got, and files are acknowledged before events that are still being drawn. */
    private fun ack(seq: Long) {
        if (closed || seq <= acked) return
        acked = seq
        sendAck(seq)
    }

    /** False: it is late (it came over a link that was replaced), and newer ones were dealt with already. */
    private fun arrived(seq: Long): Boolean {
        if (closed || seq <= last) return false
        if (last != 0L && seq != last + 1 && !lost) { lost = true; lostAt = clock() }
        last = seq
        return true
    }

    private fun events(seq: Long, m: ByteArray) {
        val start = m.size > 6 && m[5].toInt() and BEGIN != 0
        val json: ByteArray
        synchronized(gate) {
            if (!arrived(seq)) return
            if (start) {
                inflater?.end()
                inflater = Inflater(true)
                lost = false
                lostAt = NEVER
                askedAt = NEVER
                newest = seq
                // It may be another page, where the same address is another file.
                ready.clear()
                readySize = 0
            } else if (lost) {
                // The computer usually notices by itself and begins anew, and asking then would bring the whole page twice.
                // So only when it goes on as if nothing happened, or when nothing comes.
                if (m.size > 6 || lostAt != NEVER && clock() - lostAt > PATIENCE_MS) again()
            }
            if (m.size == 6) askAgain()
            if (m.size == 6 || lost) { ack(seq); return }
            json = try { unpack(inflater!!, m, 6, MOST_EVENTS) } catch (e: DataFormatException) {
                Log.w("live: ${e.message}")
                lost = true
                if (e is TooMuch) {
                    // Drawing it would take all of the phone's memory. A picture of it doesn't.
                    lostAt = NEVER
                    send("live") { put("on", false) }
                } else { lostAt = clock(); again() }
                ack(seq)
                return
            }
            if (start) undrawn.addLast(seq)
        }
        val f = onEvents
        try { if (f != null) { f(seq, start, json); return } } catch (e: Exception) { Log.w("live: ${e.message}") }
        drawn(seq)
    }

    private fun again() {
        val now = clock()
        if (askedAt != NEVER && now - askedAt < PATIENCE_MS) return
        askedAt = now
        askWhole()
    }

    // ------------------------------------------------------------------ files

    /** One request to the computer. */
    private class Asked(val req: Long, val file: LiveFile, val at: Long, val have: String?, var moved: Long) {
        var head: JSONObject? = null
        val body = ByteArrayOutputStream()
    }

    private var reqs = 0L
    private val asked = LinkedHashMap<Long, Asked>()
    /** Files on their way, by address and width. */
    private val coming = HashMap<String, LiveFile>()
    /** What this picture of the page got already: the browser may ask for it right after it was ordered with [file]. */
    private val ready = LinkedHashMap<String, LiveFile>(16, 0.75f, true)
    private var readySize = 0L

    /**
     * A file of the page: from here if it is known to be right, otherwise from the computer. Returns at once.
     * [width]: how wide the picture is shown, in the screen's pixels. 0: not known, or not a picture.
     */
    fun file(url: String, width: Int = 0): LiveFile {
        val key = "$width $url"
        val f: LiveFile
        synchronized(gate) {
            coming[key]?.let { it.wanted++; it.wantedAt = newest; return it }
            ready[key]?.let { return it }
            f = LiveFile(url, width, key)
            f.wantedAt = newest
            if (closed) { f.end(LiveResult.NONE); return f }
            coming[key] = f
        }
        val have = if (kept(url)) store?.tag(key) else null
        // The address is made of the contents, so it can't have changed.
        val known = if (have != null && url.startsWith(SHEETS)) store?.read(key) else null
        synchronized(gate) {
            if (coming[key] !== f) return f // closed or dropped meanwhile
            if (known == null) { ask(f, have); return f }
            settle(f, known)
        }
        f.end(known!!)
        return f
    }

    /** Whoever asked for it with [file] doesn't need it any more. It is stopped when nobody else does. */
    fun drop(f: LiveFile) {
        synchronized(gate) {
            if (coming[f.key] !== f || --f.wanted > 0) return
            coming.remove(f.key)
            asked.values.firstOrNull { it.file === f }?.let { a ->
                asked.remove(a.req)
                send("file-stop") { put("req", a.req) }
            }
        }
        f.end(LiveResult.NONE)
    }

    private fun ask(f: LiveFile, have: String?) {
        val a = Asked(++reqs, f, newest, have, clock())
        asked[a.req] = a
        request(a)
    }

    private fun request(a: Asked) = send("file") {
        put("d", a.at).put("req", a.req).put("url", a.file.url)
        if (a.file.width > 0) put("w", a.file.width)
        a.have?.let { put("have", it) }
    }

    /**
     * The computer has nothing to send. A request that is still open may have been lost with a link, or the end of its answer
     * was. The same number again: a computer that is still working on it takes no notice.
     */
    private fun askAgain() {
        val now = clock()
        for (a in asked.values) if (now - a.moved > QUIET_MS) { a.moved = now; request(a) }
    }

    private fun part(seq: Long, m: ByteArray) {
        if (m.size < 10) throw ProtocolException("הודעה קטועה")
        val a: Asked
        val r: LiveResult
        synchronized(gate) {
            if (!arrived(seq)) return
            ack(seq)
            a = asked[number(m, 5)] ?: return
            a.moved = clock()
            var at = 10
            if (m[9].toInt() and ScreenProto.FIRST != 0) {
                val n = if (m.size < 12) Int.MAX_VALUE else ByteBuffer.wrap(m, 10, 2).short.toInt() and 0xffff
                if (n > m.size - 12) throw ProtocolException("הודעה קטועה")
                a.head = JSONObject(String(m, 12, n, Charsets.UTF_8))
                a.body.reset()
                at = 12 + n
            }
            val size = a.head?.optLong("size") ?: Long.MAX_VALUE
            if (a.head != null && size > MOST_FILE) {
                asked.remove(a.req)
                send("file-stop") { put("req", a.req) }
                settle(a.file, LiveResult.NONE)
                r = LiveResult.NONE
            } else {
                // Without its beginning, or longer than it should be: it won't be right, and is only waited for.
                if (a.head != null && a.body.size() <= size) a.body.write(m, at, m.size - at)
                if (m[9].toInt() and ScreenProto.LAST == 0) return
                asked.remove(a.req)
                r = ended(a) ?: return
                settle(a.file, r)
            }
        }
        a.file.end(r)
    }

    /** What the answer means. Null: the file was asked for again. */
    private fun ended(a: Asked): LiveResult? {
        val f = a.file
        val h = a.head
        if (h == null || a.body.size().toLong() != h.optLong("size")) {
            // Cut in the middle: the page was taken again, or a link was lost. The page still waits for it.
            if (++f.cuts > 3) return LiveResult.NONE
            ask(f, a.have)
            return null
        }
        when (h.optInt("st")) {
            200 -> {
                val r = LiveResult(200, h.str("mime") ?: "", h.str("tag") ?: "", h.optBoolean("z"), h.optInt("iw"), h.optInt("ih"), a.body.toByteArray())
                if (kept(f.url) && r.tag.isNotEmpty()) store?.save(f.key, r)
                return r
            }
            304 -> {
                store?.read(f.key)?.let { if (it.tag == h.str("tag")) return it }
                if (a.have == null) return LiveResult.NONE
                ask(f, null) // it was deleted here meanwhile
                return null
            }
        }
        // Refused because its page is gone. If the new page asked for the same address, it only joined that request, and the
        // computer hasn't heard of it. So it is also when the browser still waits: it joins such requests by itself.
        if (newest > a.at && (f.wantedAt > a.at || f.waited.get() > 0)) { ask(f, a.have); return null }
        return LiveResult.NONE
    }

    /** It isn't on its way any more. After this the lock is left, and [LiveFile.end] tells those who wait. */
    private fun settle(f: LiveFile, r: LiveResult) {
        coming.remove(f.key)
        if (r.status != 200 || r.raw.size > MOST_READY) return
        readySize += r.raw.size - (ready.put(f.key, f)?.now?.raw?.size ?: 0)
        val i = ready.entries.iterator()
        while (readySize > MOST_READY && i.hasNext()) {
            val old = i.next().value
            if (old === f) continue
            readySize -= old.now?.raw?.size ?: 0
            i.remove()
        }
    }

    /** The stream ended. Every file that is waited for ends too. */
    fun close() {
        val all = synchronized(gate) {
            if (closed) return
            closed = true
            inflater?.end()
            inflater = null
            asked.clear()
            ready.clear()
            ArrayList(coming.values).also { coming.clear() }
        }
        for (f in all) f.end(LiveResult.NONE)
    }

    // ------------------------------------------------------------------ for the browser component

    private val waiters = AtomicInteger()
    /** Answers whose contents are still on their way. Each of them holds a thread of the component. */
    private val late = AtomicInteger()

    /** What to answer to a request of the browser component, once the file is here. For whoever ordered it before with [file]. */
    fun answer(r: LiveResult): LiveAnswer = answer(r, null)

    /**
     * Answers a request of the browser component for a file of the copy. It asks and reads on a few threads for all of the page
     * (some 16), and must be told the kind of the file at once. So a file that isn't here yet is better ordered before, with
     * [file] and [LiveFile.whenDone], and only then asked for. This is for those that can't be (files in a frame of the page):
     * the contents follow when they arrive, and a file that doesn't come is an error in reading. Only a few may wait like that,
     * and the others are refused, so that the style of the page is never behind them.
     *
     * [accept]: the request's Accept header. [density]: pixels of the screen for one of the page.
     */
    fun answer(url: String, accept: String, density: Float): LiveAnswer {
        val im = PICTURE.matchEntire(url)
        val real = if (im != null) runCatching { URLDecoder.decode(im.groupValues[4], "UTF-8") }.getOrNull() ?: return notFound() else url
        val shownAt = im?.let { it.groupValues[2] to it.groupValues[3] }
        val f = file(real, im?.let { Math.ceil((it.groupValues[1].toIntOrNull() ?: 0) * density.toDouble()).toInt() } ?: 0)
        f.now?.let { return answer(it, shownAt) }
        val style = accept.startsWith("text/css")
        if (late.incrementAndGet() > MOST_LATE && !style) { late.decrementAndGet(); drop(f); return notFound() }
        f.whenDone { late.decrementAndGet() }
        if (style) return LiveAnswer(200, "text/css", "utf-8", Late(f) { it.body() })
        // The size is in the address, so it can be wrapped whatever it is.
        if (shownAt != null) return LiveAnswer(200, SVG, "utf-8", Late(f) { wrap(it, shownAt) })
        if (accept.startsWith("image/")) {
            if (url.substringBefore('?').substringBefore('#').endsWith(".svg", true)) return LiveAnswer(200, SVG, "utf-8", Late(f) { it.body() })
            // A background: only the computer knows if it is a drawing, or was made smaller. Some may wait for that.
            try { if (waiters.incrementAndGet() <= 2) f.await(20_000)?.let { return answer(it, null) } } finally { waiters.decrementAndGet() }
            return LiveAnswer(200, "image/png", null, Late(f) { it.body() }) // the browser recognizes the other kinds by itself
        }
        return LiveAnswer(200, "application/octet-stream", null, Late(f) { it.body() })
    }

    private fun answer(r: LiveResult, shownAt: Pair<String, String>?): LiveAnswer {
        if (r.status != 200) return notFound()
        return try {
            if (r.fullW > 0) LiveAnswer(200, SVG, "utf-8", ByteArrayInputStream(wrap(r, shownAt ?: (r.fullW.toString() to r.fullH.toString()))))
            else LiveAnswer(200, r.mime.substringBefore(';').trim().ifEmpty { "application/octet-stream" },
                r.mime.substringAfter("charset=", "").trim().ifEmpty { null }, ByteArrayInputStream(r.body()))
        } catch (e: IOException) { notFound() }
    }

    /** The contents of a file that is still on its way. */
    private class Late(private val f: LiveFile, private val made: (LiveResult) -> ByteArray) : InputStream() {
        private var from: InputStream? = null

        private fun source(): InputStream = from ?: run {
            var r: LiveResult? = null
            while (r == null) r = f.await(60_000) // it always ends
            if (r.status != 200) throw IOException("הקובץ לא הגיע")
            ByteArrayInputStream(made(r)).also { from = it }
        }

        override fun read(): Int = source().read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else source().read(b, off, len)
        override fun available(): Int = from?.available() ?: 0
    }

    companion object {
        const val EVENTS = 2
        const val FILE = 3
        private const val BEGIN = 1

        private const val NEVER = Long.MIN_VALUE
        /** How long the computer may take to begin anew by itself: it takes the whole page first. */
        private const val PATIENCE_MS = 20_000L
        private const val QUIET_MS = 10_000L
        /** More than this of events at once is a page that the phone can't draw. */
        private const val MOST_EVENTS = 24 * 1024 * 1024
        private const val MOST_FILE = 24 * 1024 * 1024
        private const val MOST_READY = 6 * 1024 * 1024
        private const val MOST_LATE = 6

        private const val SHEETS = "https://btb.local/c/"
        /** Pictures that were written inside the page: their address is only good for that page. */
        private const val EMBEDDED = "https://btb.local/d/"
        private const val SVG = "image/svg+xml"
        /** As phone.js asks for a picture: how wide it is shown, its real size, and its address. */
        private val PICTURE = Regex("""https://btb\.local/i/(\d{1,6})/(\d{1,6})x(\d{1,6})/(.*)""")
        private val MIME = Regex("""[\w.+-]+/[\w.+-]+""")

        private fun notFound() = LiveAnswer(404, "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        private fun kept(url: String) = !url.startsWith(EMBEDDED)
        private fun number(m: ByteArray, at: Int) = ByteBuffer.wrap(m, at, 4).int.toLong() and 0xffffffffL

        /** The page must see a picture in its real size, also when a smaller one was sent. */
        private fun wrap(r: LiveResult, size: Pair<String, String>): ByteArray {
            val (w, h) = size
            val mime = r.mime.substringBefore(';').trim().takeIf { MIME.matches(it) } ?: "image/png"
            return Crypto.utf8("""<svg xmlns="http://www.w3.org/2000/svg" width="$w" height="$h" viewBox="0 0 $w $h" preserveAspectRatio="none">""" +
                """<image width="$w" height="$h" preserveAspectRatio="none" href="data:$mime;base64,${B64.encode(r.body())}"/></svg>""")
        }

        private class TooMuch : DataFormatException("יותר מדי תוכן")

        /** Everything that can be unpacked from here on. The stream itself may go on in the next message. */
        internal fun unpack(z: Inflater, m: ByteArray, off: Int, most: Int = 2 * MOST_FILE): ByteArray {
            z.setInput(m, off, m.size - off)
            val out = ByteArrayOutputStream(maxOf(1024, (m.size - off) * 3))
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = z.inflate(buf)
                if (n == 0) {
                    if (z.finished() || z.needsInput()) return out.toByteArray()
                    throw DataFormatException("דחיסה לא תקינה")
                }
                out.write(buf, 0, n)
                if (out.size() > most) throw TooMuch()
            }
        }
    }
}

/**
 * Files of pages, kept between visits: one folder for each computer, so that one can't put files in the pages of another.
 * What the site changed is found by the tag, which the computer compares. Anything that goes wrong here only means that the
 * file comes from the computer again.
 */
class LiveFiles(private val dir: File, private val most: Long = 60L * 1024 * 1024) {
    init { runCatching { dir.mkdirs() } }

    private val lock = Any()
    /** How much there is. Counted when first needed. */
    private var total = -1L
    private val writer by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "live-files").apply { isDaemon = true } } }

    private fun at(key: String) = File(dir, Crypto.sha256(Crypto.utf8(key)).copyOf(16).joinToString("") { "%02x".format(it.toInt() and 0xff) })

    /** The tag of what is kept, or null. */
    fun tag(key: String): String? = open(key) { h, _ -> h.str("tag") }

    fun read(key: String): LiveResult? = open(key) { h, s ->
        val body = s.readBytes()
        if (body.size != h.getInt("size")) return@open null
        at(key).setLastModified(System.currentTimeMillis()) // the ones not used for the longest time are deleted first
        LiveResult(200, h.getString("mime"), h.getString("tag"), h.optBoolean("z"), h.optInt("iw"), h.optInt("ih"), body)
    }

    private fun <T> open(key: String, f: (JSONObject, InputStream) -> T?): T? = synchronized(lock) {
        val file = at(key)
        if (!file.exists()) return null
        try {
            DataInputStream(file.inputStream().buffered()).use { s ->
                val h = ByteArray(s.readUnsignedShort())
                s.readFully(h)
                f(JSONObject(String(h, Charsets.UTF_8)), s)
            }
        } catch (e: Exception) { null }
    }

    /** Written on a thread of its own. */
    fun save(key: String, r: LiveResult) {
        if (r.raw.size > most / 8) return
        writer.execute { runCatching { write(key, r) }.onFailure { Log.w("live files: ${it.message}") } }
    }

    private fun write(key: String, r: LiveResult) = synchronized(lock) {
        // Deleted together with the computer ("forget device"): it must not come back.
        if (!dir.isDirectory) return
        if (total < 0) total = dir.listFiles().orEmpty().sumOf { it.length() }
        val h = Crypto.utf8(JSONObject().put("tag", r.tag).put("mime", r.mime).put("z", r.packed)
            .put("iw", r.fullW).put("ih", r.fullH).put("size", r.raw.size).toString())
        val file = at(key)
        val part = File(dir, "part")
        part.outputStream().use { it.write(byteArrayOf((h.size shr 8).toByte(), h.size.toByte())); it.write(h); it.write(r.raw) }
        val before = file.length()
        if (!part.renameTo(file)) {
            file.delete()
            if (!part.renameTo(file)) { total = -1; return }
        }
        total += file.length() - before
        if (total <= most) return
        for (old in dir.listFiles().orEmpty().map { it to it.lastModified() }.sortedBy { it.second }) {
            if (total <= most * 3 / 4) break
            val n = old.first.length()
            if (old.first != file && old.first.delete()) total -= n
        }
    }

    /** Waits until what was saved is written. For the tests. */
    internal fun flush() { writer.submit {}.get() }
}
