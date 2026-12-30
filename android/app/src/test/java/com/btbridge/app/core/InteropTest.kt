package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Runs the real Kotlin core against the real Windows core (windows/InteropTest) over TCP:
 * handshake with a Hebrew password, a wrong password first, Wi-Fi link, file operations both ways,
 * and a second connection that must not ask for a password.
 * Needs INTEROP_EXE = path of InteropTest.exe; skipped otherwise.
 */
class InteropTest {
    private val password = "סיסמה-123"
    private val exe = System.getenv("INTEROP_EXE")

    private class MemStore(override val deviceName: String) : Store {
        private val salt = Crypto.random(16)
        private val key = Crypto.pbkdf2("סיסמה-123", salt, 50_000)
        private val trusted = CopyOnWriteArrayList<TrustedDevice>()
        override val pwSalt = Crypto.b64(salt)
        override val pwIter = 50_000
        override val hasPassword = true
        override fun passwordKey() = key
        override fun findByFp(fp: String) = trusted.firstOrNull { it.fp == fp }
        override fun findByAddress(address: String) = trusted.firstOrNull { it.address == address }
        override fun trust(fp: String, pub: ByteArray, name: String, address: String, os: String) {
            trusted.removeAll { it.fp == fp || it.address == address }
            trusted += TrustedDevice(fp, Crypto.b64(pub), name, address, os)
        }
        override fun touch(fp: String, name: String, address: String) {}
        fun forgetAll() = trusted.clear()
    }

    /**
     * Unit tests have no image library, so tiles are 24-bit BMP here (the Windows side decodes any GDI+ format).
     * The real app uses JPEG through Bitmap.compress.
     */
    private object JvmCodec : TileCodec {
        override fun encode(px: IntArray, stride: Int, x: Int, y: Int, w: Int, h: Int, quality: Int): ByteArray {
            val row = (w * 3 + 3) and 3.inv()
            val b = java.nio.ByteBuffer.allocate(54 + row * h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put('B'.code.toByte()).put('M'.code.toByte()).putInt(54 + row * h).putInt(0).putInt(54)
            b.putInt(40).putInt(w).putInt(h).putShort(1).putShort(24).putInt(0).putInt(row * h).putInt(2835).putInt(2835).putInt(0).putInt(0)
            for (r in h - 1 downTo 0) {
                val start = b.position()
                for (c in 0 until w) {
                    val p = px[(y + r) * stride + x + c]
                    b.put((p and 0xff).toByte()).put((p shr 8 and 0xff).toByte()).put((p shr 16 and 0xff).toByte())
                }
                b.position(start + row)
            }
            return b.array()
        }

        /** Width and height from a JPEG's SOF marker. */
        fun decodeSize(j: ByteArray): Pair<Int, Int> {
            var i = 2
            while (i + 9 < j.size) {
                if (j[i] != 0xFF.toByte()) { i++; continue }
                val m = j[i + 1].toInt() and 0xff
                val len = ((j[i + 2].toInt() and 0xff) shl 8) or (j[i + 3].toInt() and 0xff)
                if (m in 0xC0..0xC3) {
                    val h = ((j[i + 5].toInt() and 0xff) shl 8) or (j[i + 6].toInt() and 0xff)
                    val w = ((j[i + 7].toInt() and 0xff) shl 8) or (j[i + 8].toInt() and 0xff)
                    return w to h
                }
                i += 2 + len
            }
            error("no SOF in JPEG")
        }
    }

    /** A 1080×2340 "phone screen" with a moving bar. */
    private class FakePhoneScreen : ScreenGrabber {
        override val realW = 1080
        override val realH = 2340
        private var n = 0
        override fun grab(maxW: Int): Frame {
            val (w, h) = ScreenProto.fit(realW, realH, maxW)
            val px = IntArray(w * h) { 0x103050 + (it % w) }
            val y0 = (n++ * 50) % (h - 40)
            for (y in y0 until y0 + 40) for (x in 0 until w) px[y * w + x] = 0x20FF20
            return Frame(w, h, px)
        }
    }

    /** A minimal Bridge: sessions + file service + Wi-Fi links + screen sharing, without Bluetooth. */
    private class Node : RequestHandler {
        val store = MemStore("טלפון-בדיקה")
        val me = Identity(Crypto.newKeyPair())
        val sessions = CopyOnWriteArrayList<Session>()
        val inbox: File = Files.createTempDirectory("btb-inbox").toFile()
        val received = CopyOnWriteArrayList<File>()
        val inputs = CopyOnWriteArrayList<String>()
        val clips = CopyOnWriteArrayList<String>()
        /** Like the app: settings that the computer may change. */
        @Volatile var shared = true
        private fun settings() = listOf(SettingGroup("שיתוף", listOf(
            Setting("clipboard", "לוח", DeviceSettings.SWITCH, shared, set = { shared = it as Boolean }),
            Setting("", "הרשאה", DeviceSettings.INFO, false),
        )))
        val files = FileService({ store.deviceName }, "android", File("."), { emptyList() }, { inbox }, { _, f, _ -> received += f })
        val wifi = WifiLinks({ sessions.filter { !it.closed } }, ::ips, WifiLinks::plainConnect, 0, ::hello).also { it.start() }

        /** Like the app: a known computer that comes back over Wi-Fi without Bluetooth. */
        private fun hello(sock: Socket, first: ByteArray) {
            val hr = Handshake.server(sock.getInputStream(), sock.getOutputStream(), me, store, "android", "", Lockout(), first, wifiOpen = false)
            addWifi(hr, false, sock)
        }

        /** Like the app: a connection over Wi-Fi without Bluetooth. */
        fun addWifi(hr: HandshakeResult, initiator: Boolean, sock: Socket): Session {
            sock.soTimeout = 0
            val s = Session(hr, "", initiator, this, sock.inetAddress.hostAddress)
            sessions += s
            s.attach(Link(true, sock.getInputStream(), sock.getOutputStream(), sock, hr.codec))
            wifi.announce(s)
            return s
        }

        fun add(hr: HandshakeResult, initiator: Boolean, sock: Socket): Session {
            val s = Session(hr, "AABBCCDDEE09", initiator, this)
            sessions += s
            // Like the app: a dropped Wi-Fi link comes back by itself.
            s.onWifiLost = { x -> Thread { Thread.sleep(500); wifi.refresh(x) }.start() }
            s.attach(Link(false, sock.getInputStream(), sock.getOutputStream(), sock, hr.codec))
            wifi.announce(s)
            return s
        }

        override fun handle(s: Session, id: Int, req: JSONObject): JSONObject? {
            if (req.str("op") == "log") return JSONObject().put("ok", true).put("text", "יומן בדיקה")
            if (req.str("op") == "settings-get") return DeviceSettings.json(settings())
            if (req.str("op") == "settings-set") {
                DeviceSettings.change(settings(), req.str("id") ?: "", req.opt("value"))
                return JSONObject().put("ok", true)
            }
            if (req.str("op") != "screen-open") return files.handle(s, id, req)
            val src = ScreenSource(s, id, FakePhoneScreen(), { ev, x, y, x2, y2 -> inputs += "${ev.str("t")} $x $y $x2 $y2" }, JvmCodec, req)
            s.reply(id, JSONObject().put("ok", true).put("kind", "android").put("monitors", org.json.JSONArray()))
            src.start()
            return null
        }

        override fun onEvent(s: Session, ev: JSONObject) {
            if (ev.str("ev") == "clip") { clips += ev.str("text") ?: ""; return }
            if (!ScreenSource.onEvent(s, ev)) wifi.onEvent(s, ev)
        }

        private fun ips(): List<String> = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().map { it.hostAddress!! }
    }

    private fun pattern(n: Int) = ByteArray(n) { ((it * 31 + 7) and 0xff).toByte() }

    init {
        // The Windows side checks that our version and features arrive.
        AppInfo.version = "9.9.9"
    }

    /** Sends the same Wi-Fi hello twice on raw connections: the first must be answered, the second refused (PROTOCOL.md section 6). */
    private fun replayRefused(s: Session): Boolean {
        val linkId = Crypto.random(16)
        val hello = Crypto.concat(linkId, Crypto.hmac(s.linkKey, Crypto.utf8("btb-wifi"), linkId))
        fun attempt(): ByteArray? = Socket(s.peerIps.first(), s.peerPort).use { c ->
            c.soTimeout = 3000
            Wire.write(c.getOutputStream(), hello)
            runCatching { Wire.read(c.getInputStream()) }.getOrNull()
        }
        val first = attempt()
        val second = attempt()
        println("REPLAY first=${first?.size} second=${second?.size}")
        return first?.size == 48 && second == null
    }

    @Test(timeout = 300_000)
    fun kotlinServer_windowsClient() {
        assumeTrue("INTEROP_EXE not set", exe != null)
        val node = Node()
        val dir = Files.createTempDirectory("btb-kt").toFile()
        File(dir, "from-kotlin.bin").writeBytes(pattern(3_000_000))
        File(dir, "sub").mkdirs()
        File(dir, "sub/deep-findme.txt").writeText("x")
        val ss = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val lockout = Lockout()
        Thread {
            while (true) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                Thread {
                    try {
                        val hr = Handshake.server(c.getInputStream(), c.getOutputStream(), node.me, node.store, "android", "AABBCCDDEE02", lockout)
                        node.add(hr, false, c)
                    } catch (e: Exception) {
                        println("serve failed: $e")
                        c.close()
                    }
                }.start()
            }
        }.apply { isDaemon = true }.start()

        val state = Files.createTempDirectory("btb-cs").toFile()
        val p = ProcessBuilder(exe, "client", ss.localPort.toString(), state.path, dir.path).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        p.waitFor(120, TimeUnit.SECONDS)
        println(out)
        ss.close()
        assertTrue("windows client failed:\n$out", out.contains("OK") && p.exitValue() == 0)
        assertTrue("wifi link", out.contains("WIFI True"))
        val up = File(dir, "from-windows.bin")
        assertTrue(up.exists())
        assertTrue(up.readBytes().contentEquals(pattern(2_500_000)))
        assertTrue(File(dir, "שם-חדש").isDirectory)
        assertTrue(!File(dir, "למחיקה").exists())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".btpart") })
        assertTrue("replay test", out.contains("REPLAY refused"))
        assertTrue("resumed download", out.contains("RESUME-DOWNLOAD ok"))
        assertTrue("search from windows", out.contains("SEARCH ok"))
        assertTrue("clip from windows: ${node.clips}", node.clips.contains("מהמחשב"))
        assertTrue("settings from windows", out.contains("SETTINGS ok") && !node.shared)

        // "Send to device" from Windows landed in the phone's inbox, and "../" was refused.
        val got = File(File(node.inbox, "תת"), "מחשב.bin")
        assertTrue("inbox file", got.exists() && got.readBytes().contentEquals(pattern(300_000)))
        assertTrue(node.received.any { it.path == got.path })
        assertTrue(!File(node.inbox.parentFile, "escape.bin").exists())

        // Screen: frames went out, and the Windows viewer's input arrived mapped to the real 1080×2340 screen.
        assertTrue("screen frames", out.contains("SCREEN frames="))
        val (fw, fh) = Regex("size=(\\d+)x(\\d+)").find(out)!!.destructured
        val tap = node.inputs.first { it.startsWith("tap") }.split(" ")
        assertEquals(540, tap[1].toInt())
        assertEquals(2340 / 4, tap[2].toInt(), 3)
        assertTrue("frame scaled from 1080 wide: ${fw}x$fh", fw.toInt() == 1080)
        val swipe = node.inputs.first { it.startsWith("swipe") }.split(" ")
        assertEquals(30 * 1080 / fw.toInt(), swipe[3].toInt())
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertTrue("expected $expected±$tolerance, got $actual", kotlin.math.abs(expected - actual) <= tolerance)

    /** PROTOCOL.md section 9: the whole connection over Wi-Fi, first from the phone and then back from the computer. */
    @Test(timeout = 120_000)
    fun wifiOnly_kotlinClient_thenWindowsClient() {
        assumeTrue("INTEROP_EXE not set", exe != null)
        val node = Node()
        val state = Files.createTempDirectory("btb-cs").toFile()
        val dir = Files.createTempDirectory("btb-srv").toFile()
        File(dir, "from-windows.bin").writeBytes(pattern(3_000_000))
        val p = ProcessBuilder(exe, "server", state.path).redirectErrorStream(true).start()
        val winOut = CopyOnWriteArrayList<String>()
        try {
            val win = p.outputStream.bufferedWriter(Charsets.UTF_8)
            Thread { p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { println("[win] $it"); winOut += it } }.apply { isDaemon = true }.start()
            fun waitFor(what: String): String {
                repeat(150) { winOut.firstOrNull { it.startsWith(what) }?.let { return it }; Thread.sleep(100) }
                throw AssertionError("no '$what' from windows: $winOut")
            }
            fun tell(line: String) { win.write(line + "\n"); win.flush() }
            val (_, portText, fp) = waitFor("WIFI-PORT").split(" ")

            fun connect(ask: AskPassword, confirm: ConfirmPeer): Session {
                val sock = Socket(InetAddress.getLoopbackAddress(), portText.toInt())
                try {
                    val hr = Handshake.client(sock.getInputStream(), sock.getOutputStream(), node.me, node.store, "android", "", ask, confirm)
                    return node.addWifi(hr, true, sock)
                } catch (e: Exception) { sock.close(); throw e }
            }
            val noPassword = AskPassword { _, _ -> throw AssertionError("password asked") }

            // The window is closed: a phone that isn't known is refused before anyone is asked for a password.
            val closed = runCatching { connect(noPassword) { _, _ -> true } }.exceptionOrNull()
            assertEquals("closed", (closed as AuthException).code)

            tell("OPEN"); waitFor("OPEN-DONE")
            // The user says it isn't the same computer: nothing goes on.
            assertTrue(runCatching { connect(noPassword) { _, _ -> false } }.isFailure)

            var seen = ""
            var asked = 0
            val s = connect({ _, _ -> asked++; PasswordAnswer(password, true) }) { _, got -> seen = got; true }
            assertEquals(fp, seen)
            assertEquals(1, asked)
            assertTrue("one link, over Wi-Fi", s.hasWifi && s.linkText == "וויפי")
            val got = File(state, "got.bin")
            RemoteFs.download(s, RemoteFs.join(s, dir.path, "from-windows.bin"), got, Transfer("got", false))
            assertTrue(got.readBytes().contentEquals(pattern(3_000_000)))
            RemoteFs.mkdir(s, RemoteFs.join(s, dir.path, "תיקייה"))
            assertTrue("small requests work without Bluetooth", File(dir, "תיקייה").isDirectory)
            s.close()
            tell("CLOSE"); waitFor("CLOSE-DONE")
            Thread.sleep(500)

            // Known now: connects while the window is closed, without a password.
            connect(noPassword) { _, _ -> true }.close()
            Thread.sleep(500)

            // And the computer comes back to the phone by itself, to the port the phone announced.
            tell("RECONNECT")
            assertEquals("RECONNECTED וויפי True", waitFor("RECONNECT"))
            repeat(50) { if (node.sessions.none { !it.closed }) Thread.sleep(100) }
            val back = node.sessions.last { !it.closed }
            assertTrue(!back.initiator && RemoteFs.list(back, dir.path).items.any { it.name == "from-windows.bin" })
            back.close()

            // The phone forgot the computer, and refuses it.
            node.store.forgetAll()
            Thread.sleep(500)
            winOut.removeAll { it.startsWith("RECONNECT") }
            tell("RECONNECT")
            assertTrue(waitFor("RECONNECT").startsWith("RECONNECT-FAIL"))
        } finally {
            runCatching { p.outputStream.close() }
            p.waitFor(5, TimeUnit.SECONDS)
            p.destroy()
        }
    }

    /** A site for the test: "/big" sends [big] bytes, "/count" answers how many bytes were posted, anything else what was asked. */
    private class Site(private val big: ByteArray) : java.io.Closeable {
        private val ss = ServerSocket(0, 64, InetAddress.getLoopbackAddress())
        val port = ss.localPort
        init {
            Thread { while (true) { val c = runCatching { ss.accept() }.getOrNull() ?: break; Thread { runCatching { c.use(::serve) } }.start() } }
                .apply { isDaemon = true }.start()
        }

        private fun serve(c: Socket) {
            val input = c.getInputStream().buffered()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { if (it < 0) return }.toChar())
            var left = Regex("Content-Length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            var count = 0
            val buf = ByteArray(8192)
            while (left > 0) { val n = input.read(buf, 0, minOf(left, buf.size)); if (n < 0) return; left -= n; count += n }
            val body = when (head.split(' ')[1]) {
                "/big" -> big
                "/count" -> "$count".toByteArray()
                else -> head.toString().toByteArray()
            }
            c.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray()); write(body); flush() }
        }

        override fun close() = ss.close()
    }

    /** PROTOCOL.md section 11: the phone's proxy, the real computer's side, and a site. */
    @Test(timeout = 180_000)
    fun internetThroughTheComputer() {
        assumeTrue("INTEROP_EXE not set", exe != null)
        val node = Node()
        val state = Files.createTempDirectory("btb-cs").toFile()
        val p = ProcessBuilder(exe, "server", state.path).redirectErrorStream(true).start()
        val winOut = CopyOnWriteArrayList<String>()
        val big = pattern(6_000_000)
        val site = Site(big)
        val reader = p.inputStream.bufferedReader(Charsets.UTF_8)
        val port = reader.readLine().removePrefix("PORT ").trim().toInt()
        val win = p.outputStream.bufferedWriter(Charsets.UTF_8)
        Thread { reader.forEachLine { println("[win] $it"); winOut += it } }.apply { isDaemon = true }.start()
        fun tell(line: String) {
            win.write(line + "\n"); win.flush()
            repeat(100) { if (winOut.none { it == "$line-DONE" }) Thread.sleep(50) }
            assertTrue(line, winOut.any { it == "$line-DONE" })
        }
        val sock = Socket(InetAddress.getLoopbackAddress(), port)
        val hr = Handshake.client(sock.getInputStream(), sock.getOutputStream(), node.me, node.store, "android", "AABBCCDDEE01",
            AskPassword { _, _ -> PasswordAnswer(password, true) })
        val s = node.add(hr, true, sock)
        val proxy = LocalProxy { s }.also { it.start() }
        try {
            assertTrue("caps ${s.peerCaps}", s.has("net"))
            assertTrue(s.request(JSONObject().put("op", "net")).optBoolean("ok"))
            val auth = "Proxy-Authorization: Basic " + B64.encode("${proxy.user}:${proxy.password}".toByteArray()) + "\r\n"

            /** Sends a request to the proxy, and returns the whole answer. */
            fun ask(text: String, body: ByteArray = ByteArray(0)): Pair<String, ByteArray> = Socket("127.0.0.1", proxy.port).use { c ->
                c.getOutputStream().run { write(text.toByteArray()); write(body); flush() }
                val all = c.getInputStream().readBytes()
                val end = (0..all.size - 4).first { all[it] == 13.toByte() && all[it + 1] == 10.toByte() && all[it + 2] == 13.toByte() && all[it + 3] == 10.toByte() }
                String(all, 0, end, Charsets.UTF_8) to all.copyOfRange(end + 4, all.size)
            }
            fun get(path: String) = ask("GET http://127.0.0.1:${site.port}$path HTTP/1.1\r\nHost: x\r\n$auth\r\n")
            /** The same through a tunnel, as for https. */
            fun tunnel(path: String): ByteArray = Socket("127.0.0.1", proxy.port).use { c ->
                c.getOutputStream().run { write("CONNECT 127.0.0.1:${site.port} HTTP/1.1\r\n$auth\r\n".toByteArray()); flush() }
                val input = c.getInputStream()
                fun head() = StringBuilder().apply { while (!endsWith("\r\n\r\n")) append(input.read().also { assertTrue("$this", it >= 0) }.toChar()) }.toString()
                assertTrue(head().startsWith("HTTP/1.1 200 "))
                c.getOutputStream().run { write("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                head()
                input.readBytes()
            }

            // The computer itself is closed to the phone's pages, by address and by name.
            for (host in listOf("127.0.0.1", "localhost", "127.1", "[::1]", "[::ffff:127.0.0.1]", "192.168.1.1")) {
                val (h, body) = ask("GET http://$host:${site.port}/ HTTP/1.1\r\n$auth\r\n")
                assertTrue("$host: $h", h.startsWith("HTTP/1.1 502 ") && String(body).contains("חסומה"))
            }
            assertTrue(String(ask("GET http://no-such-site.invalid/ HTTP/1.1\r\n$auth\r\n").second).contains("לא נמצא"))

            tell("NET-LOCAL")
            val (_, asked) = get("/a?b")
            assertEquals("GET /a?b HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", String(asked))
            assertTrue("big", get("/big").second.contentEquals(big))
            assertTrue("big through a tunnel", tunnel("/big").contentEquals(big))
            val (_, count) = ask("POST http://127.0.0.1:${site.port}/count HTTP/1.1\r\nContent-Length: ${big.size}\r\n$auth\r\n", big)
            assertEquals("${big.size}", String(count))

            // Many at once, as a page does, and small requests of the bridge still get through.
            val good = java.util.concurrent.atomic.AtomicInteger()
            val all = (1..30).map { Thread { if (tunnel("/big").contentEquals(big)) good.incrementAndGet() }.apply { start() } }
            assertTrue(s.request(JSONObject().put("op", "log"), timeoutSec = 10).has("text"))
            all.forEach { it.join() }
            assertEquals(30, good.get())
            assertTrue("port that nobody listens on", String(ask("GET http://127.0.0.1:1/ HTTP/1.1\r\n$auth\r\n").second).contains("לא מקבל"))

            // Turned off on the computer: said when asked, and to a page that is open.
            tell("NET-OFF")
            assertEquals("denied", (runCatching { s.request(JSONObject().put("op", "net")) }.exceptionOrNull() as RemoteException).code)
            assertTrue(String(get("/").second).contains("כבויה"))
            tell("NET-ON")
            assertTrue(get("/").first.startsWith("HTTP/1.1 200 "))
        } finally {
            proxy.close()
            site.close()
            s.close()
            runCatching { p.outputStream.close() }
            p.waitFor(5, TimeUnit.SECONDS)
            p.destroy()
        }
    }

    @Test(timeout = 300_000)
    fun windowsServer_kotlinClient() {
        assumeTrue("INTEROP_EXE not set", exe != null)
        val node = Node()
        val state = Files.createTempDirectory("btb-cs").toFile()
        val dir = Files.createTempDirectory("btb-srv").toFile()
        File(dir, "from-windows.bin").writeBytes(pattern(3_000_000))
        File(dir, "sub").mkdirs()
        File(dir, "sub/deep-findme.txt").writeText("x")
        val p = ProcessBuilder(exe, "server", state.path).redirectErrorStream(true).start()
        val winOut = CopyOnWriteArrayList<String>()
        try {
            val reader = p.inputStream.bufferedReader(Charsets.UTF_8)
            val port = reader.readLine().removePrefix("PORT ").trim().toInt()
            val win = p.outputStream.bufferedWriter(Charsets.UTF_8)
            Thread { reader.forEachLine { println("[win] $it"); winOut += it } }.apply { isDaemon = true }.start()

            var asked = 0
            fun connect(ask: AskPassword): Session {
                val sock = Socket(InetAddress.getLoopbackAddress(), port)
                val hr = Handshake.client(sock.getInputStream(), sock.getOutputStream(), node.me, node.store, "android", "AABBCCDDEE01", ask)
                return node.add(hr, true, sock)
            }

            val s = connect { _, wrong ->
                asked++
                PasswordAnswer(if (wrong) password else "טעות", true)
            }
            assertEquals(2, asked)
            assertEquals("מחשב-בדיקה", s.peerName)
            assertEquals("windows", s.peerOs)
            repeat(50) { if (!s.hasWifi) Thread.sleep(100) }
            assertTrue("wifi link", s.hasWifi)
            assertTrue("caps ${s.peerCaps}", s.has("resume") && s.has("clip") && s.peerApp.isNotEmpty())
            assertTrue("windows saw our version: $winOut", winOut.any { it.contains("app=9.9.9 clip=True") })

            // A recorded Wi-Fi hello must not be accepted twice; the real link comes back afterwards.
            assertTrue("replay refused", replayRefused(s))
            repeat(80) { if (!s.hasWifi) Thread.sleep(100) }
            assertTrue("wifi back after replay test", s.hasWifi)

            val listing = RemoteFs.list(s, dir.path)
            assertTrue(listing.items.any { it.name == "from-windows.bin" && it.size == 3_000_000L })
            val root = RemoteFs.list(s, "")
            assertTrue("drives in root", root.items.isNotEmpty())

            val got = File(state, "got.bin")
            RemoteFs.download(s, RemoteFs.join(s, dir.path, "from-windows.bin"), got, Transfer("got", false))
            assertTrue(got.readBytes().contentEquals(pattern(3_000_000)))

            // Resume a download: part of it is here from an interrupted try.
            val item = listing.items.first { it.name == "from-windows.bin" }
            val resumed = File(state, "resumed.bin")
            File(resumed.path + ".btpart").writeBytes(pattern(3_000_000).copyOfRange(0, 1_100_000))
            RemoteFs.download(s, item.path, resumed, Transfer("resumed", false).apply { attempts = 1 }, item.size, item.mtime)
            assertTrue("resumed download", resumed.readBytes().contentEquals(pattern(3_000_000)))

            // A file that another app reads through the picker: parts of it, from any place, and its size and date alone.
            assertTrue("parts of files offered", s.has("files"))
            val alone = RemoteFs.readPart(s, item.path, 0, 0)
            assertEquals(listOf(item.size, item.mtime, 0L), listOf(alone.size, alone.mtime, alone.data.size.toLong()))
            assertTrue("a part", RemoteFs.readPart(s, item.path, 1_000_001, 300_000).data.contentEquals(pattern(3_000_000).copyOfRange(1_000_001, 1_300_001)))
            assertEquals(10, RemoteFs.readPart(s, item.path, item.size - 10, 5000).data.size)
            assertEquals("isdir", (runCatching { RemoteFs.readPart(s, dir.path, 0, 0) }.exceptionOrNull() as RemoteException).code)
            val ranges = RangeReader(item.size, { 512 * 1024 }, { f -> Thread(f).start() }) { at, len -> RemoteFs.readPart(s, item.path, at, len).data }
            val whole = ByteArray(item.size.toInt())
            assertEquals(whole.size, ranges.read(0, whole.size, whole))
            assertTrue("a file in parts", whole.contentEquals(pattern(3_000_000)))

            // The computer's open windows, for "programs on the computer".
            assertTrue("window control offered", s.has("window") && s.has("browser"))
            val wins = s.request(JSONObject().put("op", "windows"))
            assertTrue("windows list", wins.optJSONArray("items") != null && wins.has("browser"))

            // Search on the computer: a name inside a subfolder, in any letter case, with its folder.
            val found = RemoteFs.search(s, dir.path, "FINDME")
            assertTrue("search: ${found.items.map { it.path }}", found.items.any { it.name == "deep-findme.txt" && it.folder.endsWith("sub") })

            val upSrc = pattern(2_500_000)
            val t = Transfer("up", true)
            val landed = RemoteFs.upload(s, { upSrc.inputStream() }, upSrc.size.toLong(), System.currentTimeMillis(),
                RemoteFs.join(s, dir.path, "from-kotlin.bin"), t)
            assertTrue(File(landed).readBytes().contentEquals(upSrc))
            // Same name again: the other side keeps both.
            val landed2 = RemoteFs.upload(s, { upSrc.inputStream() }, upSrc.size.toLong(), 0,
                RemoteFs.join(s, dir.path, "from-kotlin.bin"), Transfer("up2", true))
            assertTrue(landed2.endsWith("from-kotlin (1).bin"))

            // What an app saves through the picker: an empty file that takes the name, and then the contents in its place.
            val made = RemoteFs.upload(s, { ByteArray(0).inputStream() }, 0, 1000, RemoteFs.join(s, dir.path, "נשמר.bin"), Transfer("made", true))
            assertEquals(0L, File(made).length())
            assertEquals(made, RemoteFs.upload(s, { upSrc.inputStream() }, upSrc.size.toLong(), 0, made, Transfer("made", true), overwrite = true))
            assertTrue("saved in place", File(made).readBytes().contentEquals(upSrc))

            // An app that was given one folder: nothing out of it, by any name.
            val own = File(dir, "של האפליקציה").apply { File(this, "תת").mkdirs() }
            File(own, "תת/א.txt").writeText("שלום")
            val only = listOf(own.path)
            fun denied(f: () -> Unit) = (runCatching(f).exceptionOrNull() as? RemoteException)?.code == "denied"
            assertEquals(listOf("תת"), RemoteFs.list(s, own.path, only).items.map { it.name })
            assertEquals("שלום", String(RemoteFs.readPart(s, own.path + "\\תת\\א.txt", 0, 100, only).data, Charsets.UTF_8))
            val saved = RemoteFs.upload(s, { upSrc.inputStream() }, upSrc.size.toLong(), 0, own.path + "\\חדש.bin", Transfer("own", true), within = only)
            // The computer writes a short name (THISUS~1) in full.
            assertTrue("an app saved a file: $saved", File(saved).parentFile.canonicalFile == own.canonicalFile && File(saved).length() == upSrc.size.toLong())
            assertTrue("outside", denied { RemoteFs.list(s, dir.path, only) })
            assertTrue("the drives", denied { RemoteFs.list(s, "", only) })
            assertTrue("dots", denied { RemoteFs.readPart(s, own.path + "\\..\\from-windows.bin", 0, 10, only) })
            assertTrue("a longer name", denied { RemoteFs.list(s, own.path + " 2", only) })
            assertTrue("a device name", denied { RemoteFs.list(s, "\\\\?\\" + own.path, only) })
            assertTrue("writing outside", denied { RemoteFs.upload(s, { ByteArray(1).inputStream() }, 1, 0, dir.path + "\\לא.bin", Transfer("own", true), within = only) })
            assertTrue("replacing", denied { RemoteFs.upload(s, { ByteArray(1).inputStream() }, 1, 0, saved, Transfer("own", true), overwrite = true, within = only) })
            assertTrue("nothing was changed", !File(dir, "לא.bin").exists() && File(saved).length() == upSrc.size.toLong())
            // A junction in the folder that leads out of it.
            val out = File(own, "קישור")
            if (ProcessBuilder("cmd", "/c", "mklink", "/J", out.path, dir.path).start().waitFor() == 0) {
                assertTrue("a link", denied { RemoteFs.readPart(s, out.path + "\\from-windows.bin", 0, 10, only) })
                // Only the link itself: what it leads to stays.
                Files.delete(out.toPath())
            } else println("JUNCTION not made, not checked")

            // Resume an upload: the other side keeps the part that arrived before the interruption.
            val full = pattern(2_000_000)
            File(dir, "resume-up.bin.btpart").writeBytes(full.copyOfRange(0, 700_000))
            val tu = Transfer("resume-up", true).apply { attempts = 1 }
            val landed3 = RemoteFs.upload(s, { full.inputStream() }, full.size.toLong(), 0, RemoteFs.join(s, dir.path, "resume-up.bin"), tu)
            assertTrue("resumed upload", File(landed3).readBytes().contentEquals(full))

            // Shared clipboard, both ways, and the other side's log.
            s.sendEvent(JSONObject().put("ev", "clip").put("text", "מהטלפון"))
            win.write("CLIP hello-from-windows\n"); win.flush()
            repeat(50) { if (node.clips.isEmpty()) Thread.sleep(100) }
            assertTrue("clip from windows: ${node.clips}", node.clips.contains("hello-from-windows"))
            assertTrue("log", s.request(JSONObject().put("op", "log")).has("text"))

            // Cancel in the middle of a download: the stream stops and nothing is left behind.
            val big = File(dir, "big.bin").apply { writeBytes(ByteArray(100_000_000)) }
            val tc = Transfer("big", false)
            val dst = File(state, "big.bin")
            Thread { while (tc.done.get() == 0L) Thread.sleep(1); tc.cancel.cancel() }.start()
            val failed = runCatching { RemoteFs.download(s, big.path, dst, tc) }.isFailure
            assertTrue("cancel", failed && !dst.exists() && !File(dst.path + ".btpart").exists())

            RemoteFs.mkdir(s, RemoteFs.join(s, dir.path, "תיקייה"))
            RemoteFs.rename(s, RemoteFs.join(s, dir.path, "תיקייה"), RemoteFs.join(s, dir.path, "שם-חדש"))
            assertTrue(File(dir, "שם-חדש").isDirectory)
            RemoteFs.delete(s, listOf(RemoteFs.join(s, dir.path, "שם-חדש")))
            assertTrue(!File(dir, "שם-חדש").exists())

            // "Delete from the computer when done": a folder with a hidden file (which isn't listed) stays, an emptied one goes.
            assertTrue("bulk and moved offered", s.has("bulk") && s.has("moved"))
            val mv = File(dir, "להעברה").apply { mkdirs() }
            val seen = File(mv, "גלוי.txt").apply { writeText("x") }
            val hidden = File(mv, "מוסתר.txt").apply { writeText("x") }
            Files.setAttribute(hidden.toPath(), "dos:hidden", true)
            assertTrue("hidden file isn't listed", RemoteFs.list(s, mv.path).items.map { it.name } == listOf("גלוי.txt"))
            assertTrue("folder with a hidden file stays", !RemoteFs.deleteMoved(s, listOf(seen.path, mv.path)))
            assertTrue(!seen.exists() && hidden.exists())
            val mv2 = File(dir, "להעברה 2").apply { File(this, "ריקה").mkdirs() }
            val alone2 = File(mv2, "קובץ.txt").apply { writeText("x") }
            assertTrue("emptied folder goes", RemoteFs.deleteMoved(s, listOf(alone2.path, mv2.path)) && !mv2.exists())

            // A long listing (it goes over Wi-Fi).
            val many = File(dir, "הרבה").apply { mkdirs() }
            repeat(400) { File(many, "קובץ מספר $it.txt").writeText("") }
            assertEquals(400, RemoteFs.list(s, many.path).items.size)

            // "Send to device" into the computer's downloads folder.
            val inboxed = RemoteFs.upload(s, { upSrc.inputStream() }, upSrc.size.toLong(), 0, "מהטלפון/צילום.jpg", Transfer("inbox", true), inbox = true)
            assertTrue(inboxed.startsWith(File(state, "inbox").path))
            assertTrue(File(inboxed).readBytes().contentEquals(upSrc))

            // Screen sharing from the (fake) computer screen, then input back to it.
            val sc = ScreenClient(s)
            val frames = java.util.concurrent.CountDownLatch(4)
            var tiles = 0
            sc.onFrame = { _, _, _, list ->
                for (t in list) {
                    val (tw, th) = JvmCodec.decodeSize(t.jpeg)
                    assertTrue("tile ${tw}x$th vs ${t.w}x${t.h}", tw == t.w && th == t.h)
                    tiles++
                }
                frames.countDown()
            }
            sc.open(0, "auto", false)
            assertEquals("windows", sc.kind)
            assertEquals(1, sc.monitors.size)
            assertTrue("frames", frames.await(20, TimeUnit.SECONDS))
            assertTrue("tiles", tiles > 0)
            // Frame is 1280 wide on Wi-Fi (sharp), so frame coordinates = real coordinates here.
            sc.input("click", 640.0, 360.0) { put("b", 0).put("n", 1) }
            sc.input("text", extra = { put("s", "שלום") })
            sc.input("key", extra = { put("k", "Enter") })
            Thread.sleep(800)
            sc.close()
            Thread.sleep(300)

            // The computer stops a file while it arrives: sending ends, and the next try (which the app makes by itself) is refused.
            val stopped = Transfer("עצור.bin", upload = true)
            val size = 40_000_000L
            fun slow() = object : java.io.InputStream() {
                private var left = size
                override fun read() = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left <= 0) return -1
                    Thread.sleep(5)
                    return minOf(len.toLong(), left, 32_768L).toInt().also { left -= it }
                }
            }
            fun send() = runCatching { RemoteFs.upload(s, ::slow, size, 1000, "עצור.bin", stopped, inbox = true) }.exceptionOrNull()
            var first: Throwable? = null
            val sending = Thread { first = send() }.apply { start() }
            repeat(100) { if (stopped.done.get() == 0L) Thread.sleep(50) }
            win.write("STOP\n"); win.flush()
            sending.join(20_000)
            assertTrue("stopped: $first", !sending.isAlive && first != null)
            assertEquals("cancelled", (send() as RemoteException).code)

            // Opening on the computer (the test there only prints it). What runs a program has to be asked about first.
            assertTrue("caps ${s.peerCaps}", s.has("open"))
            File(dir, "מסמך.txt").writeText("x")
            File(dir, "תוכנה.bat").writeText("rem")
            RemoteFs.open(s, RemoteFs.join(s, dir.path, "מסמך.txt"))
            RemoteFs.open(s, RemoteFs.join(s, dir.path, "sub"))
            RemoteFs.openLink(s, "https://example.com/a?b=1")
            fun code(work: () -> Unit) = (runCatching(work).exceptionOrNull() as? RemoteException)?.code
            assertEquals("runs", code { RemoteFs.open(s, RemoteFs.join(s, dir.path, "תוכנה.bat")) })
            // Windows drops the dots and spaces at the end, so this is the same file.
            assertEquals("runs", code { RemoteFs.open(s, RemoteFs.join(s, dir.path, "תוכנה.bat. ")) })
            assertEquals("notfound", code { RemoteFs.open(s, RemoteFs.join(s, dir.path, "אין כזה.txt")) })
            assertEquals("bad", code { RemoteFs.openLink(s, "file:///C:/Windows/notepad.exe") })
            RemoteFs.open(s, RemoteFs.join(s, dir.path, "תוכנה.bat"), run = true)
            repeat(50) { if (winOut.count { it.startsWith("OPEN ") } < 4) Thread.sleep(50) }
            val openedThere = winOut.filter { it.startsWith("OPEN ") }
            assertEquals("$openedThere", 4, openedThere.size)
            assertTrue("$openedThere", openedThere[0].endsWith("מסמך.txt") && openedThere[1].endsWith("sub\\") &&
                openedThere[2] == "OPEN https://example.com/a?b=1" && openedThere[3].endsWith("תוכנה.bat"))

            // A link in a chosen profile of the everyday browser. The two profiles are the test's own.
            assertTrue("caps ${s.peerCaps}", s.has("profiles"))
            val profiles = RemoteFs.browserProfiles(s)
            assertEquals(listOf(BrowserProfile("chrome|Profile 1", "כרום", "עבודה", "work@example.com"), BrowserProfile("edge|Default", "אדג'", "בית", "")), profiles)
            RemoteFs.openLink(s, "https://example.com/c d", profiles[0])
            assertEquals("bad", code { RemoteFs.openLink(s, "--no-sandbox", profiles[0]) })
            assertEquals("notfound", code { RemoteFs.openLink(s, "https://example.com/", BrowserProfile("chrome|..", "", "", "")) })
            repeat(50) { if (winOut.none { it.startsWith("OPENIN ") }) Thread.sleep(50) }
            assertEquals(listOf("OPENIN chrome|Profile 1 https://example.com/c%20d"), winOut.filter { it.startsWith("OPENIN ") })

            // The computer keeps a copy of the list of sites, and both count its tag the same way.
            assertTrue("caps ${s.peerCaps}", s.has("sites"))
            fun sites(put: JSONObject.() -> Unit) = s.request(JSONObject().put("op", "sites").apply(put))
            val mine = SiteWays(null) { }
            assertTrue("both empty", sites { put("tag", mine.tag()) }.optBoolean("same"))
            mine.set("דוגמה.co.il", 100) { it.copy(way = BrowserWay.LIVE, own = true) }
            mine.set("example.com", 200) { it.copy(way = BrowserWay.FAST, film = BrowserWay.PICTURE) }
            mine.set("example.com", 300) { SiteWay() }
            sites { put("items", mine.json()) }
            assertTrue("the same after sending", sites { put("tag", mine.tag()) }.optBoolean("same"))
            // A phone that lost its list gets it back; an older choice doesn't take the place of a newer one.
            val lost = SiteWays(null) { }
            lost.set("example.com", 250) { it.copy(way = BrowserWay.LIVE) }
            assertTrue(lost.merge(sites { put("tag", lost.tag()) }.getJSONArray("items")).isEmpty())
            assertEquals(mine.tag(), lost.tag())
            sites { put("items", org.json.JSONArray("[{\"s\":\"example.com\",\"at\":1,\"w\":\"fast\"},{\"s\":\"a b\",\"at\":9,\"w\":\"fast\"}]")) }
            assertTrue("older and bad ones are refused", sites { put("tag", mine.tag()) }.optBoolean("same"))

            // The shared list comes only when this side has another one.
            val list = sites { put("list", "") }.getJSONObject("list")
            assertTrue(list.getString("tag").isNotEmpty() && list.has("sites"))
            assertTrue(!sites { put("list", list.getString("tag")) }.has("list"))

            // The settings of the computer: it describes them itself. What must not be changed from here isn't among them.
            assertTrue("caps ${s.peerCaps}", s.has("settings"))
            fun settings() = DeviceSettings.parse(s.request(JSONObject().put("op", "settings-get"))).flatMap { it.items }.associateBy { it.id }
            fun set(id: String, value: Any) = s.request(JSONObject().put("op", "settings-set").put("id", id).put("value", value))
            val before = settings()
            assertTrue("${before.keys}", before.keys.containsAll(listOf("name", "downloads", "theme", "wifionly", "clipboard", "notice-files", "sitelist")))
            // "startup" needs the real program, and is left out in this test: it would write to the registry.
            assertTrue("${before.keys}", before.keys.none { it.contains("password") || it.contains("control") && it != "notice-control" || it == "startup" })
            assertEquals("מחשב-בדיקה", before["name"]!!.value)
            assertTrue(before["wifionly"]!!.ask.isNotEmpty() && before["downloads"]!!.ltr)
            set("theme", "dark"); set("clipboard", false); set("notice-files", false); set("name", "שם חדש"); set("cleanup", "24")
            val after = settings()
            assertEquals(listOf<Any>("dark", false, false, "שם חדש", "24"), listOf("theme", "clipboard", "notice-files", "name", "cleanup").map { after[it]!!.value })
            assertEquals("bad", code { set("theme", "pink") })
            assertEquals("bad", code { set("downloads", "relative\\folder") })
            assertEquals("bad", code { set("downloads", File(dir, "אין כזו").path) })
            assertEquals("unsupported", code { set("allowcontrol", true) })
            assertEquals(before["downloads"]!!.value, settings()["downloads"]!!.value)
            set("clipboard", true); set("name", "מחשב-בדיקה")
            // With "let known devices control" off, they aren't even shown.
            win.write("NET-OFF\n"); win.flush()
            repeat(50) { if (winOut.none { it == "NET-OFF-DONE" }) Thread.sleep(50) }
            assertEquals("denied", code { settings() })
            assertEquals("denied", code { set("theme", "light") })
            win.write("NET-ON\n"); win.flush()
            repeat(50) { if (winOut.none { it == "NET-ON-DONE" }) Thread.sleep(50) }
            assertEquals("dark", settings()["theme"]!!.value)

            // Session still healthy after all that.
            assertTrue(RemoteFs.list(s, dir.path).items.isNotEmpty())
            // "Disconnect": the computer closes as soon as it hears, long before this side gives up waiting for it.
            assertTrue("caps ${s.peerCaps}", s.has("bye"))
            val left = System.currentTimeMillis()
            s.leave("user")
            assertTrue("the computer closed after bye", s.closed && System.currentTimeMillis() - left < 1200)
            Thread.sleep(300)

            // Second connection: trusted both ways, no password.
            val s2 = connect { _, _ -> throw AssertionError("password asked on a trusted connection") }
            assertTrue(RemoteFs.list(s2, dir.path).items.any { it.name == "from-kotlin.bin" })
            s2.close()
            Thread.sleep(300)

            // Only the computer forgot us: the password is asked once, then both trust each other again.
            win.write("FORGET\n"); win.flush()
            repeat(50) { if (winOut.none { it == "FORGOT" }) Thread.sleep(100) }
            var asked3 = 0
            connect { _, _ -> asked3++; PasswordAnswer(password, true) }.close()
            assertEquals(1, asked3)
            Thread.sleep(300)
            connect { _, _ -> throw AssertionError("password asked after trust was restored") }.close()

            // What the Windows side reported.
            assertTrue("input click: $winOut", winOut.any { it.startsWith("INPUT click 640 360") })
            assertTrue("input text", winOut.any { it.startsWith("INPUT text") && it.contains("שלום") })
            assertTrue("input key", winOut.any { it.startsWith("INPUT key") && it.contains("Enter") })
            assertTrue("received", winOut.any { it.startsWith("RECEIVED") && it.contains("צילום.jpg") })
            assertTrue("clip reached windows", winOut.any { it == "CLIP מהטלפון" })
        } finally {
            runCatching { p.outputStream.close() }
            p.waitFor(5, TimeUnit.SECONDS)
            p.destroy()
        }
    }
}
