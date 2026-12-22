package com.btbridge.app.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.Deflater

/** The phone's side of a live copy (PROTOCOL.md section 7, "live"), against a computer that is played here. */
class LiveClientTest {
    private val open = mutableListOf<Closeable>()
    @After fun closeAll() = open.asReversed().forEach { runCatching { it.close() } }

    /** Makes messages as LiveSender.cs does. */
    private class Packer {
        private var z = Deflater(9, true)
        fun events(seq: Int, json: String, start: Boolean = false): ByteArray {
            if (start) z = Deflater(9, true)
            z.setInput(json.toByteArray())
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1000)
            while (true) {
                val n = z.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
                out.write(buf, 0, n)
                if (n < buf.size) break
            }
            return ByteBuffer.allocate(6 + out.size()).put(2).putInt(seq).put(if (start) 1 else 0).put(out.toByteArray()).array()
        }
    }

    private fun nothing(seq: Int) = ByteBuffer.allocate(6).put(2).putInt(seq).put(0).array()

    private fun part(seq: Int, req: Long, flags: Int, head: JSONObject?, data: ByteArray): ByteArray {
        val h = head?.toString()?.toByteArray()
        val b = ByteBuffer.allocate(10 + (if (h != null) 2 + h.size else 0) + data.size).put(3).putInt(seq).putInt(req.toInt()).put(flags.toByte())
        if (h != null) b.putShort(h.size.toShort()).put(h)
        return b.put(data).array()
    }

    private fun head(st: Int, size: Int, mime: String = "image/png", tag: String = "T1") =
        JSONObject().put("st", st).put("size", size).apply { if (st != 404) put("mime", mime).put("tag", tag) }

    private fun whole(seq: Int, req: Long, body: ByteArray, mime: String = "image/png", tag: String = "T1") = part(seq, req, 3, head(200, body.size, mime, tag), body)

    /** The client, with everything it said. */
    private inner class Phone(files: LiveFiles? = null) {
        val sent = CopyOnWriteArrayList<JSONObject>()
        val acks = CopyOnWriteArrayList<Long>()
        val got = CopyOnWriteArrayList<Triple<Long, Boolean, String>>()
        var whole = 0
        var now = 1000L
        var draws = true
        val pc = Packer()
        val c = LiveClient({ t, f -> sent += JSONObject().put("t", t).apply(f) }, { acks += it }, { whole++ }, files, { now })
        init {
            c.onEvents = { seq, start, json -> got += Triple(seq, start, String(json)); if (draws) c.drawn(seq) }
            open += Closeable { c.close() }
        }
        fun asked() = sent.filter { it.getString("t") == "file" }
        fun begin(seq: Int = 1) = c.onMessage(pc.events(seq, "[\"דף $seq\"]", true))
    }

    private fun folder(): File = Files.createTempDirectory("btb-live-test").toFile().also { d -> open += Closeable { d.deleteRecursively() } }

    // ------------------------------------------------------------------ events

    @Test fun eventsAreOneStream_andAStartBeginsAnother() {
        val p = Phone()
        val long = "[\"" + "שלום ".repeat(30_000) + "\"]"
        p.c.onMessage(p.pc.events(1, "[1]", true))
        p.c.onMessage(p.pc.events(2, long))
        p.c.onMessage(p.pc.events(3, long))
        p.c.onMessage(p.pc.events(4, "[4]", true))
        p.c.onMessage(p.pc.events(5, "[5]"))
        assertEquals(listOf("[1]", long, long, "[4]", "[5]"), p.got.map { it.third })
        assertEquals(listOf(true, false, false, true, false), p.got.map { it.second })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), p.acks)
        assertEquals(0, p.whole)
    }

    @Test fun ackOnlyAfterDrawing_andOnlyUpwards() {
        val p = Phone()
        p.draws = false
        p.begin()
        assertTrue(p.acks.isEmpty())
        assertEquals("nothing is on the screen yet", 0L, p.c.shown)
        val f = p.c.file("https://a/x.png")
        assertEquals("a file is asked for the page that arrived", 1, p.asked().single().getInt("d"))
        p.c.onMessage(whole(2, 1, byteArrayOf(1)))
        assertEquals(200, f.now!!.status)
        p.c.drawn(1)
        assertEquals("1 after 2 would take the computer back", listOf(2L), p.acks)
        assertEquals(1L, p.c.shown)
        p.c.onMessage(p.pc.events(3, "[]", true))
        assertEquals("the one before is still on the screen", 1L, p.c.shown)
        p.c.drawn(3)
        assertEquals(3L, p.c.shown)
    }

    @Test fun viewerThatFailsOrIsMissingDoesNotStopTheStream() {
        val p = Phone()
        p.c.onEvents = { _, _, _ -> throw IllegalStateException("x") }
        p.begin()
        p.c.onEvents = null
        p.c.onMessage(p.pc.events(2, "[]"))
        assertEquals(listOf(1L, 2L), p.acks)
    }

    @Test fun emptyMessageIsOnlyAcknowledged() {
        val p = Phone()
        p.c.onMessage(nothing(1)) // it may come before the first page
        p.begin(2)
        p.c.onMessage(nothing(3))
        assertEquals(1, p.got.size)
        assertEquals(listOf(1L, 2L, 3L), p.acks)
        assertEquals(0, p.whole)
    }

    @Test fun afterAGapNothingIsDrawnUntilAStart() {
        val p = Phone()
        p.begin()
        p.pc.events(2, "[2]") // lost
        p.c.onMessage(p.pc.events(3, "[3]"))
        p.c.onMessage(p.pc.events(4, "[4]"))
        assertEquals("asked once", 1, p.whole)
        assertEquals(listOf(1L, 3L, 4L), p.acks)
        p.c.onMessage(p.pc.events(5, "[5]", true))
        p.c.onMessage(p.pc.events(6, "[6]"))
        assertEquals(listOf(1L, 5L, 6L), p.got.map { it.first })
        assertEquals(1, p.whole)
    }

    @Test fun computerThatBeginsAnewByItselfIsNotAskedTo() {
        val p = Phone()
        p.begin()
        p.c.onMessage(nothing(3)) // 2 was lost, and the computer is taking the page again
        p.c.onMessage(p.pc.events(4, "[4]", true))
        assertEquals(0, p.whole)
        assertEquals(listOf(1L, 4L), p.got.map { it.first })
        // It didn't notice, and the page is quiet.
        p.c.onMessage(nothing(6))
        p.now += 25_000
        p.c.onMessage(nothing(7))
        assertEquals(1, p.whole)
    }

    @Test fun lateMessageIsThrownAway() {
        val p = Phone()
        p.begin()
        val late = p.pc.events(2, "[2]")
        p.c.onMessage(p.pc.events(3, "[3]", true))
        p.c.onMessage(late)
        p.c.onMessage(p.pc.events(4, "[4]"))
        assertEquals(listOf(1L, 3L, 4L), p.got.map { it.first })
        assertEquals(listOf(1L, 3L, 4L), p.acks)
    }

    @Test fun picturesShareTheNumbers() {
        val p = Phone()
        p.begin()
        p.c.onPicture(2)
        p.c.onPicture(3)
        p.c.onMessage(p.pc.events(4, "[4]", true))
        p.c.onMessage(p.pc.events(5, "[5]"))
        assertEquals(3, p.got.size)
        assertEquals(0, p.whole)
    }

    @Test fun brokenDataAsksForThePageAgain() {
        val p = Phone()
        p.begin()
        p.c.onMessage(byteArrayOf(2, 0, 0, 0, 2, 0, -1, -1, -1, -1))
        assertEquals(1, p.whole)
        assertEquals(listOf(1L, 2L), p.acks)
        for (bad in listOf(byteArrayOf(2, 0), byteArrayOf(9, 0, 0, 0, 3, 0), byteArrayOf(3, 0, 0, 0, 3, 0))) {
            try { p.c.onMessage(bad); fail("taken: ${bad.toList()}") } catch (_: ProtocolException) { }
        }
    }

    // ------------------------------------------------------------------ files

    @Test fun fileInParts_packed() {
        val p = Phone()
        p.begin()
        val css = "a{color:red}".repeat(500).toByteArray()
        val z = Deflater(9, true).run { setInput(css); finish(); val b = ByteArray(9000); b.copyOf(deflate(b)) }
        val f = p.c.file("https://a/s.css")
        val seen = mutableListOf<Int>()
        f.whenDone { seen += it.status }
        p.c.onMessage(part(2, 1, 1, head(200, z.size, "text/css; charset=utf-8").put("z", true), z.copyOf(10)))
        p.c.onMessage(p.pc.events(3, "[3]")) // in between
        assertNull(f.now)
        p.c.onMessage(part(4, 1, 2, null, z.copyOfRange(10, z.size)))
        assertArrayEquals(css, f.now!!.body())
        f.whenDone { seen += it.status }
        assertEquals(listOf(200, 200), seen)
        assertEquals(2, p.got.size)
    }

    @Test fun askingTwiceIsOneRequest() {
        val p = Phone()
        p.begin()
        val f = p.c.file("https://a/x.png", 100)
        assertSame(f, p.c.file("https://a/x.png", 100))
        assertNotSame("another width is another file", f, p.c.file("https://a/x.png", 200))
        assertEquals(listOf(100, 200), p.asked().map { it.getInt("w") })
        p.c.onMessage(whole(2, 1, byteArrayOf(7)))
        assertSame("already here", f, p.c.file("https://a/x.png", 100))
        assertEquals(2, p.asked().size)
        p.begin(3)
        p.c.file("https://a/x.png", 100)
        assertEquals("perhaps another page", 3, p.asked().size)
    }

    @Test fun cutFileIsAskedForAgain_andThenGivenUp() {
        val p = Phone()
        p.begin()
        val f = p.c.file("https://a/x.png")
        p.c.onMessage(part(2, 1, 1, head(200, 4), byteArrayOf(1, 2)))
        p.c.onMessage(part(3, 1, 2, null, ByteArray(0)))
        assertNull(f.now)
        assertEquals(listOf(1L, 2L), p.asked().map { it.getLong("req") })
        p.c.onMessage(whole(4, 2, byteArrayOf(1, 2, 3, 4)))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), f.now!!.body())

        val g = p.c.file("https://a/y.png")
        for (i in 0..3) p.c.onMessage(part(5 + i, 3L + i, 3, head(200, 4), byteArrayOf(1)))
        assertEquals(404, g.now!!.status)
        assertEquals(6, p.asked().size)
    }

    @Test fun refusalOfThePageBeforeIsNotTheAnswerOfTheNext() {
        val p = Phone()
        p.begin()
        val both = p.c.file("https://a/s.css")
        val old = p.c.file("https://a/old.png")
        p.begin(2)
        assertSame(both, p.c.file("https://a/s.css"))
        p.c.onMessage(part(3, 1, 3, head(404, 0), ByteArray(0)))
        p.c.onMessage(part(4, 2, 3, head(404, 0), ByteArray(0)))
        assertEquals("only the page before needed it", 404, old.now!!.status)
        assertNull(both.now)
        val again = p.asked().last()
        assertEquals("https://a/s.css", again.getString("url"))
        assertEquals(2, again.getInt("d"))
        assertEquals(3, p.asked().size)
        p.c.onMessage(part(5, again.getLong("req"), 3, head(404, 0), ByteArray(0)))
        assertEquals("the new page doesn't have it either", 404, both.now!!.status)
    }

    @Test fun lostRequestIsSentAgainWhenTheComputerIsIdle() {
        val p = Phone()
        p.begin()
        p.c.file("https://a/x.png")
        p.now += 5_000
        p.c.onMessage(nothing(2))
        assertEquals("not yet", 1, p.asked().size)
        p.now += 6_000
        p.c.onMessage(nothing(3))
        assertEquals("the same number, so that it can't come twice", listOf(1L, 1L), p.asked().map { it.getLong("req") })
        p.c.onMessage(nothing(4))
        assertEquals(2, p.asked().size)
    }

    @Test fun droppedFileIsStoppedWhenNobodyNeedsIt() {
        val p = Phone()
        p.begin()
        val f = p.c.file("https://a/x.png")
        p.c.file("https://a/x.png")
        p.c.drop(f)
        assertNull(f.now)
        p.c.drop(f)
        assertEquals(404, f.now!!.status)
        val stop = p.sent.last()
        assertEquals("file-stop", stop.getString("t"))
        assertEquals(1L, stop.getLong("req"))
        p.c.onMessage(whole(2, 1, byteArrayOf(1))) // it was on its way
        assertNotSame(f, p.c.file("https://a/x.png"))
    }

    @Test fun everyFileEndsWithTheStream() {
        val p = Phone()
        p.begin()
        val f = p.c.file("https://a/x.png")
        p.c.close()
        assertEquals(404, f.now!!.status)
        assertEquals(404, p.c.file("https://a/y.png").now!!.status)
    }

    // ------------------------------------------------------------------ kept files

    @Test fun keptFileIsOnlyConfirmed() {
        val files = LiveFiles(folder())
        val first = Phone(files)
        first.begin()
        first.c.file("https://a/x.png", 90)
        first.c.onMessage(whole(2, 1, byteArrayOf(5, 6), tag = "AB"))
        files.flush()

        val p = Phone(files)
        p.begin()
        val f = p.c.file("https://a/x.png", 90)
        assertEquals("AB", p.asked().single().getString("have"))
        assertNull(f.now)
        p.c.onMessage(part(2, 1, 3, head(304, 0, tag = "AB"), ByteArray(0)))
        assertArrayEquals(byteArrayOf(5, 6), f.now!!.body())
        assertEquals("image/png", f.now!!.mime)
    }

    @Test fun confirmedFileThatIsGoneIsAskedForWhole() {
        val dir = folder()
        val files = LiveFiles(dir)
        files.save("0 https://a/x.png", LiveResult(200, "image/png", "AB", raw = byteArrayOf(1)))
        files.flush()
        val p = Phone(files)
        p.begin()
        val f = p.c.file("https://a/x.png")
        dir.listFiles()!!.forEach { it.delete() }
        p.c.onMessage(part(2, 1, 3, head(304, 0, tag = "AB"), ByteArray(0)))
        assertNull(f.now)
        assertTrue(!p.asked().last().has("have"))
        p.c.onMessage(whole(3, 2, byteArrayOf(9)))
        assertArrayEquals(byteArrayOf(9), f.now!!.body())
    }

    @Test fun sheetByContentsIsNotAskedForAgain_andEmbeddedPicturesAreNotKept() {
        val files = LiveFiles(folder())
        val first = Phone(files)
        first.begin()
        first.c.file("https://btb.local/c/abc")
        first.c.file("https://btb.local/d/p1/7")
        first.c.onMessage(whole(2, 1, "a{}".toByteArray(), "text/css"))
        first.c.onMessage(whole(3, 2, byteArrayOf(1)))
        files.flush()
        val p = Phone(files)
        p.begin()
        assertEquals("a{}", String(p.c.file("https://btb.local/c/abc").now!!.body()))
        assertTrue(p.asked().isEmpty())
        assertNull(p.c.file("https://btb.local/d/p1/7").now)
        assertTrue(!p.asked().single().has("have"))
    }

    @Test fun keptFilesHaveALimit_andDoNotComeBackAfterTheyWereDeleted() {
        val dir = folder()
        val files = LiveFiles(dir, 10_000)
        fun save(i: Int) {
            files.save("k$i", LiveResult(200, "image/png", "T$i", raw = ByteArray(1000)))
            files.flush()
            dir.listFiles()!!.forEach { f -> if (f.lastModified() > 1_000_000_000_000) f.setLastModified(1_000_000L * (i + 1)) }
        }
        for (i in 0 until 9) save(i)
        assertNotNull(files.read("k0")) // used now, so it isn't the oldest any more
        for (i in 9 until 14) save(i)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 10_000)
        assertNotNull("used not long ago", files.tag("k0"))
        assertNull("the oldest", files.tag("k1"))
        assertEquals("T13", files.tag("k13"))
        files.save("big", LiveResult(200, "image/png", "B", raw = ByteArray(5000)))
        files.flush()
        assertNull(files.tag("big"))
        dir.deleteRecursively()
        files.save("k1", LiveResult(200, "image/png", "T", raw = ByteArray(10)))
        files.flush()
        assertTrue(!dir.exists())
    }

    // ------------------------------------------------------------------ for the browser component

    @Test(timeout = 20_000) fun styleIsAnsweredAtOnce_andFollowsLater() {
        val p = Phone()
        p.begin()
        val a = p.c.answer("https://a/s.css", "text/css,*/*;q=0.1", 2f)
        assertEquals("text/css", a.mime)
        Thread { Thread.sleep(150); p.c.onMessage(whole(2, 1, "b{}".toByteArray(), "text/css; charset=utf-8")) }.start()
        assertEquals("b{}", String(a.body.readBytes()))
        val b = p.c.answer("https://a/s.css", "text/css,*/*;q=0.1", 2f)
        assertEquals(listOf("text/css", "utf-8"), listOf(b.mime, b.charset))
        val no = p.c.answer("https://a/no.css", "text/css", 2f)
        p.c.onMessage(part(3, 2, 3, head(404, 0), ByteArray(0)))
        try { no.body.read(); fail("read") } catch (_: IOException) { }
        p.c.onMessage(p.pc.events(4, "[]"))
    }

    @Test fun pictureKeepsItsRealSize() {
        val p = Phone()
        p.begin()
        val url = "https://btb.local/i/100/640x480/https%3A%2F%2Fa%2Fx%20y.png%3Fq%3D1%2B1"
        val late = p.c.answer(url, "image/webp,*/*", 2.5f)
        val q = p.asked().single()
        assertEquals("https://a/x y.png?q=1+1", q.getString("url"))
        assertEquals(250, q.getInt("w"))
        p.c.onMessage(part(2, 1, 3, head(200, 3, "image/webp").put("iw", 640).put("ih", 480), byteArrayOf(1, 2, 3)))
        val svg = String(late.body.readBytes())
        assertTrue(svg, svg.contains("width=\"640\" height=\"480\"") && svg.contains("data:image/webp;base64,AQID"))
        val now = p.c.answer(url, "image/webp,*/*", 2.5f)
        assertEquals("image/svg+xml", now.mime)
        assertEquals(svg, String(now.body.readBytes()))
        assertEquals(1, p.asked().size)
    }

    // ------------------------------------------------------------------ inside a real session

    private object Nobody : RequestHandler {
        override fun handle(s: Session, id: Int, req: JSONObject): JSONObject? = null
        override fun onEvent(s: Session, ev: JSONObject) {}
    }

    /** A session with a computer that answers "screen-open", and keeps what else it got. */
    private fun connect(caps: Set<String>, answersLive: Boolean): Triple<Session, Link, MutableList<JSONObject>> {
        val k1 = ByteArray(32) { 1 }
        val k2 = ByteArray(32) { 2 }
        val (a, b) = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss -> Socket(InetAddress.getLoopbackAddress(), ss.localPort) to ss.accept() }
        val s = Session(HandshakeResult(RecordCodec(k1, k2), ByteArray(32), "צד", "windows", "FP", ByteArray(65), "0.8.0", caps), "", true, Nobody)
        val far = Link(false, b.getInputStream(), b.getOutputStream(), b, RecordCodec(k2, k1))
        val got = CopyOnWriteArrayList<JSONObject>()
        far.onRecord = { _, p ->
            if (Rec.type(p) == Rec.REQ || Rec.type(p) == Rec.EVT) got += Rec.parseJson(p)
            if (Rec.type(p) == Rec.REQ) far.send(Rec.json(Rec.RES, Rec.id(p), JSONObject().put("ok", true).put("kind", "windows").apply { if (answersLive) put("live", true) }))
        }
        far.start()
        s.attach(Link(false, a.getInputStream(), a.getOutputStream(), a, RecordCodec(k1, k2)))
        open += Closeable { s.close(); far.close() }
        return Triple(s, far, got)
    }

    private fun Link.message(id: Int, m: ByteArray, chunk: Int = 7) {
        for (at in m.indices step chunk) {
            val end = minOf(m.size, at + chunk)
            val flags = (if (at == 0) 1 else 0) or (if (end == m.size) 2 else 0)
            sendData(Rec.make(Rec.DATA, id, byteArrayOf(flags.toByte()) + m.copyOfRange(at, end)))
        }
    }

    private fun until(f: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!f()) { assertTrue("didn't happen", System.currentTimeMillis() < end); Thread.sleep(5) }
    }

    @Test(timeout = 30_000) fun copyAndPicturesInOneStream() {
        val (s, far, got) = connect(setOf("browser", "live"), true)
        val c = ScreenClient(s)
        val live = c.offerLive(null)!!
        val seen = CopyOnWriteArrayList<String>()
        live.onEvents = { seq, _, json -> seen += String(json); live.drawn(seq) }
        c.onFrame = { seq, _, _, _ -> seen += "תמונה $seq" }
        c.open(0, "auto", false) { put("browser", true) }
        assertTrue(got.first().getBoolean("live"))
        assertSame(live, c.live)
        val pc = Packer()
        far.message(c.id, pc.events(1, "[\"א\"]", true))
        far.message(c.id, ScreenProto.build(2, 10, 10, emptyList()))
        far.message(c.id, pc.events(3, "[\"ב\"]", true))
        until { seen.size == 3 }
        assertEquals(listOf("[\"א\"]", "תמונה 2", "[\"ב\"]"), seen)
        val f = live.file("https://a/x.png")
        until { got.any { it.str("t") == "file" } }
        val ask = got.first { it.str("t") == "file" }
        assertEquals(listOf("input", c.id, 3), listOf(ask.getString("ev"), ask.getInt("id"), ask.getInt("d")))
        far.message(c.id, whole(4, 1, byteArrayOf(8)))
        assertArrayEquals(byteArrayOf(8), f.await(5000)!!.body())
        until { got.count { it.str("ev") == "screen-ack" } == 4 }
        assertEquals(listOf(1, 2, 3, 4), got.filter { it.str("ev") == "screen-ack" }.map { it.getInt("seq") })
        far.message(c.id, pc.events(6, "[6]"))
        until { got.any { it.str("ev") == "screen-cfg" && it.getBoolean("key") } }
        val last = live.file("https://a/y.png")
        c.close()
        assertEquals(404, last.await(5000)!!.status)
    }

    @Test(timeout = 30_000) fun computerWithoutItSendsPicturesAsBefore() {
        val (old, _, _) = connect(setOf("browser"), false)
        assertNull(ScreenClient(old).offerLive(null))

        val (s, far, got) = connect(setOf("browser", "live"), false)
        val c = ScreenClient(s)
        c.offerLive(null)
        val frames = CopyOnWriteArrayList<Long>()
        c.onFrame = { seq, _, _, _ -> frames += seq }
        c.open(0, "auto", false)
        assertNull("the answer says no", c.live)
        far.message(c.id, ScreenProto.build(1, 10, 10, emptyList()))
        until { frames.size == 1 && got.any { it.str("ev") == "screen-ack" } }
    }
}
