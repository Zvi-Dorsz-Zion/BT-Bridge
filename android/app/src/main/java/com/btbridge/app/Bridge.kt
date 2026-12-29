package com.btbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.storage.StorageManager
import com.btbridge.app.core.AskPassword
import com.btbridge.app.core.AuthException
import com.btbridge.app.core.ConfirmPeer
import com.btbridge.app.core.Handshake
import com.btbridge.app.core.HandshakeResult
import com.btbridge.app.core.FileService
import com.btbridge.app.core.Link
import com.btbridge.app.core.Lockout
import com.btbridge.app.core.Log
import com.btbridge.app.core.PasswordAnswer
import com.btbridge.app.core.RequestHandler
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.Root
import com.btbridge.app.core.ScreenSource
import com.btbridge.app.core.str
import com.btbridge.app.core.Session
import com.btbridge.app.core.SavedTransfer
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.TransferLog
import com.btbridge.app.core.Usb
import com.btbridge.app.core.UsbStage
import com.btbridge.app.core.WifiConnect
import com.btbridge.app.core.WifiLinks
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CancellationException
import com.btbridge.app.core.Promise
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A first connection over Wi-Fi to a typed address: the user compares [digits] with the computer's screen. */
class IdentityRequest(val peerName: String, val digits: String, val answer: Promise<Boolean>)

class PasswordRequest(val peerName: String, val wrongBefore: Boolean, val answer: Promise<PasswordAnswer?>)

/** The app's core on Android: Bluetooth listener, outgoing connections, sessions, transfers. */
class Bridge(private val ctx: Context) : RequestHandler {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7f3c2a10-5b8e-4d21-9c47-2e6b1a9d0f53")
        fun key(address: String) = address.filter { it.isLetterOrDigit() }.uppercase()

        /** Errors that mean "the connection went away", not "this file can't be transferred". */
        private val linkErrors = listOf("החיבור נותק", "החיבור נסגר", "ההעברה נתקעה", "אין תשובה מהמכשיר השני")
    }

    val store = AndroidStore(ctx)
    val me = store.identity()
    private val files = FileService({ store.deviceName }, "android", Environment.getExternalStorageDirectory(), ::roots,
        { store.downloadDir }, ::onReceived, ::mediaScan, ::arriving)
    val hotspot = DirectHotspot(ctx)

    /**
     * Tells Android about files that were added, renamed or deleted, so they show up right away in "Downloads",
     * the gallery and file managers (those read the media index, not the disk). The app's own folders are skipped.
     */
    fun mediaScan(files: List<File>) {
        val own = listOf(ctx.cacheDir.path, ctx.filesDir.path, ctx.getExternalFilesDir(null)?.path).filterNotNull()
        val paths = files.map { it.path }.filter { p -> own.none { p.startsWith(it) } }
        if (paths.isEmpty()) return
        android.media.MediaScannerConnection.scanFile(ctx, paths.toTypedArray(), null, null)
    }

    init {
        Usb.stage = UsbStage({ Environment.getExternalStorageDirectory() }, ::usbState) { changed ->
            // From Android 9 the computer sees the folder itself; before it, only what the media index knows.
            if (Build.VERSION.SDK_INT < 28) mediaScan(changed)
        }
        Usb.hint = { say(App.CHANNEL_TIPS, it) }
        Usb.beforeFallback = ::ensureFastLink
    }

    /**
     * "ready" when a computer is on the USB cable and can read files, "locked" when it is there but the phone is set to
     * something else (charging only, for example), or "off". Android keeps this in a broadcast that stays available.
     */
    private fun usbState(): String {
        val i = runCatching { ctx.applicationContext.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE")) }.getOrNull()
        if (i == null || !i.getBooleanExtra("connected", false)) return "off"
        // "unlocked" exists from Android 6; before it, file transfer needs no approval.
        val open = !i.hasExtra("unlocked") || i.getBooleanExtra("unlocked", false)
        return if (open && i.getBooleanExtra("mtp", false)) "ready" else "locked"
    }

    val wifi = WifiLinks({ sessions.value }, ::localIps, ::connectTcp, WifiConnect.PORT, ::incomingWifi)
    private val lockout = Lockout()
    private val list = CopyOnWriteArrayList<Session>()

    val sessions = MutableStateFlow<List<Session>>(emptyList())
    val listenStatus = MutableStateFlow("מתחיל…")
    val passwordRequest = MutableStateFlow<PasswordRequest?>(null)
    val identityRequest = MutableStateFlow<IdentityRequest?>(null)
    val transfers = MutableStateFlow<List<Transfer>>(emptyList())
    /** Bumped while transfers run, so the UI redraws progress. */
    val tick = MutableStateFlow(0L)
    /** A message for the user. [channel] is one of the channels in [App]. */
    class Notice(val channel: String, val text: String, /** Takes the place of the one before with the same number. */ val id: Int? = null)
    val notices = MutableSharedFlow<Notice>(extraBufferCapacity = 8)
    private fun say(channel: String, text: String) { notices.tryEmit(Notice(channel, text)) }
    /** A newer version is out, says a computer. [key] is another one for each time that the user should be told. */
    class NewVersion(val version: String, val key: String, val notes: List<String>)
    val newVersions = MutableSharedFlow<NewVersion>(extraBufferCapacity = 4)

    /** What is new in this version and in those before it, the newest first. */
    val news: List<com.btbridge.app.core.Release> by lazy {
        com.btbridge.app.core.News.parse(runCatching { ctx.assets.open("news.json").bufferedReader().use { it.readText() } }.getOrDefault(""))
    }

    fun unseenNews() = com.btbridge.app.core.News.unseen(news, store.newsSeen, com.btbridge.app.core.AppInfo.version)

    /** "What's new" is shown here now: the computers don't show it too. */
    fun sawNews() {
        store.newsSeen = com.btbridge.app.core.AppInfo.version
        bg.execute { sessions.value.forEach { tellNewsSeen(it) } }
    }

    private fun tellNewsSeen(s: Session) {
        val seen = store.newsSeen
        if (s.has("news") && seen.isNotEmpty())
            runCatching { s.sendEvent(JSONObject().put("ev", "news-seen").put("version", seen)) }.onFailure { Log.w("news: ${it.message}") }
    }

    /** [answer] is "later" or "skip". Blocking. */
    fun answerNews(version: String, answer: String) {
        val to = sessions.value.filter { it.has("news") }
        for (s in to) runCatching { s.sendEvent(JSONObject().put("ev", "news-answer").put("version", version).put("a", answer)) }.onFailure { Log.w("news: ${it.message}") }
        // No computer to remember it: it is shown again when one is connected.
        if (to.isEmpty() && answer == NewsReceiver.LATER) store.newsTold = ""
    }

    /** How many are waiting right now for a faster link ([ensureFastLink]); it can take half a minute. */
    val findingFastLink = MutableStateFlow(0)

    private val bg = Executors.newCachedThreadPool { r -> Thread(r, "bridge-bg").apply { isDaemon = true } }
    private val transferExec = Executors.newSingleThreadExecutor { r -> Thread(r, "transfers").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        loadTransfers()
        store.onSite = ::sendSite
        wifi.start()
        Thread(::listenLoop, "bt-listen").apply { isDaemon = true }.start()
        val timer = Executors.newSingleThreadScheduledExecutor()
        timer.scheduleAtFixedRate({
            // One exception must not stop the progress updates for good (a scheduled task that throws never runs again).
            runCatching {
                val active = transfers.value.filter { it.active }
                if (active.isNotEmpty()) {
                    active.forEach { it.tick() }
                    tick.value++
                }
            }
        }, 300, 300, TimeUnit.MILLISECONDS)
        timer.scheduleAtFixedRate({ runCatching { closeIdleHotspot() } }, 15, 15, TimeUnit.SECONDS)
        timer.scheduleAtFixedRate({ runCatching { cleanViewFiles() } }, 10, 15 * 60, TimeUnit.SECONDS)
        timer.scheduleAtFixedRate({ runCatching { holdWifiWhileBusy() } }, 2, 2, TimeUnit.SECONDS)
        timer.scheduleAtFixedRate({ runCatching { cleanShareCopies() } }, 20, 6 * 3600, TimeUnit.SECONDS)
        watchBattery()
        watchWifi()
    }

    /** Copies of files shared from the gallery ("שלח למחשב"), each in its own folder; deleted after sending. */
    fun newShareDir(): File = File(File(ctx.cacheDir, "שיתוף"), "${System.currentTimeMillis()}-${shareSeq.incrementAndGet()}").apply { mkdirs() }
    private val shareSeq = java.util.concurrent.atomic.AtomicInteger()

    /** Copies left over (a transfer that never finished, the app closed in the middle) are removed after a day. */
    private fun cleanShareCopies() {
        val before = System.currentTimeMillis() - 24 * 3_600_000L
        File(ctx.cacheDir, "שיתוף").listFiles()?.forEach { d -> if (d.lastModified() < before) d.deleteRecursively() }
    }

    /** The same now, whatever their age. One that is still arriving stays. */
    fun clearViewFiles() {
        File(ctx.cacheDir, "צפייה").listFiles()?.forEach { d -> if (d.walk().none { it.name.endsWith(".btpart") }) d.deleteRecursively() }
    }

    /** Deletes files that were opened only for viewing, after the time chosen in the settings. */
    private fun cleanViewFiles() {
        Usb.stage?.clean()
        val root = File(ctx.cacheDir, "צפייה")
        val before = System.currentTimeMillis() - maxOf(1, store.viewCleanupHours) * 3_600_000L
        root.listFiles()?.forEach { d ->
            val created = d.name.toLongOrNull() ?: d.lastModified()
            if (created < before) d.deleteRecursively()
        }
    }

    fun displayName(s: Session) = store.nameFor(s.peerFp, s.peerName)

    fun sessionFor(fp: String): Session? = sessions.value.firstOrNull { it.peerFp == fp && !it.closed }

    // ------------------------------------------------------------------ fast link

    /**
     * Before a big transfer or screen sharing: when there is no Wi-Fi link, first tries the shared network again
     * (the link may just have dropped), and only then opens the direct network (PROTOCOL.md section 8). Blocking; never throws.
     */
    fun ensureFastLink(s: Session) {
        if (s.hasWifi) return
        findingFastLink.update { it + 1 }
        try { findFastLink(s) } finally { findingFastLink.update { it - 1 } }
    }

    /**
     * The same before browsing through the computer. A direct network that is still open from an earlier transfer is closed
     * first: the computer is on it, and so has no internet. While browsing ([Session.browsing]) none is opened. Blocking.
     */
    fun ensureInternet(s: Session) {
        if (hotspot.active && s.hasWifi && s.needsPeerWifi && !hotspotKeptOpen) {
            if (transfers.value.any { it.active }) {
                say(App.CHANNEL_EVENTS, "המחשב מחובר עכשיו לרשת הישירה של הטלפון בשביל ההעברה, ולכן אין בו אינטרנט. הגלישה תחזור אחרי שההעברה תסתיים.")
                return
            }
            closeHotspot()
            s.dropWifi()
            // The computer goes back to its own network. When the phone is there too, the fast link comes back with it.
            repeat(32) { if (!s.hasWifi && !s.closed) Thread.sleep(250) }
            return
        }
        ensureFastLink(s)
    }

    /** The same before big files. A phone on a cable already has a fast way for them (not for the screen). */
    fun ensureFastFiles(s: Session) {
        if (!Usb.usable(s, Long.MAX_VALUE)) ensureFastLink(s)
    }

    private fun findFastLink(s: Session) {
        wifi.refresh(s)
        repeat(12) { if (!s.hasWifi && !s.closed) Thread.sleep(250) }
        if (s.hasWifi || store.directMode == "off" || s.peerOs != "windows" || !DirectHotspot.supported || s.needsPeerWifi) return
        try {
            openDirect(s)
            repeat(50) { if (!s.hasWifi && !s.closed) Thread.sleep(500) }
        } catch (e: Exception) {
            Log.w("direct: ${e.message}")
            say(App.CHANNEL_EVENTS, "רשת ישירה לא נפתחה: ${com.btbridge.app.core.Heb.of(e)}. ממשיך בבלוטוס.")
        }
    }

    private fun openDirect(s: Session) {
        val c = hotspot.start()
        s.sendEvent(JSONObject().put("ev", "direct").put("ssid", c.ssid).put("pass", c.pass))
        // Our new address on the hotspot.
        Thread.sleep(500)
        wifi.announce(s)
    }

    /** The "send to a device without the app" screen is using the hotspot: it stays open while that screen is shown. */
    @Volatile var hotspotKeptOpen = false

    /** 90 seconds without transfers or screen sharing: close the hotspot, and tell the computers to go back. */
    private fun closeIdleHotspot() {
        if (!hotspot.active || hotspotKeptOpen) return
        val now = System.currentTimeMillis()
        // The picture of a browser never stops by itself, and needs the computer back on its own network.
        val busy = transfers.value.any { it.active } || sessions.value.none { it.needsPeerWifi } &&
            sessions.value.any { it.hasActiveStreams || now - it.lastDataActivity < 90_000 }
        if (!busy) closeHotspot()
    }

    private fun closeHotspot() {
        hotspot.stop()
        for (s in sessions.value) if (s.peerOs == "windows") runCatching { s.sendEvent(JSONObject().put("ev", "direct-end")) }
    }

    /**
     * Phones put Wi-Fi to sleep between packets, which slows screen sharing and transfers and can drop the link.
     * While something is moving, keep Wi-Fi fully awake; otherwise let it rest.
     */
    private var wifiLock: WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    private fun holdWifiWhileBusy() {
        val busy = sessions.value.any { it.hasWifi && it.hasActiveStreams } || transfers.value.any { it.active }
        val lock = wifiLock ?: ctx.applicationContext.service<WifiManager>()
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "btbridge")?.apply { setReferenceCounted(false) }
            ?.also { wifiLock = it } ?: return
        if (busy && !lock.isHeld) lock.acquire() else if (!busy && lock.isHeld) lock.release()
    }

    // ------------------------------------------------------------------ received files

    private fun onReceived(s: Session, f: File, update: Boolean) { received.tryEmit(Received(f, displayName(s), update)) }

    /** A line for a file that starts to arrive; the rest of an interrupted one goes on in the same line. */
    private fun arriving(s: Session, f: File, size: Long, update: Boolean): Transfer {
        val t = transfers.value.firstOrNull { it.incoming == f.path && !it.active && !it.succeeded }?.also { it.restart() }
            ?: Transfer(f.name, upload = false, s.peerFp).apply { incoming = f.path }
        t.doneStatus = if (update) "עדכון לגשר בלוטוס מ-${displayName(s)}. הקש \"פתח\" כדי להתקין." else "התקבל מ-${displayName(s)}"
        t.after = { _ -> tick.value++; saveTransfers() }
        transfers.update { l -> if (l.none { it === t }) listOf(t) + l else l }
        saveTransfers()
        return t
    }

    class Received(val file: File, val from: String, val update: Boolean)

    /** Files that arrived through "send to device" (the service shows a notification). */
    val received = MutableSharedFlow<Received>(extraBufferCapacity = 16)

    /** A file that a computer asked to open here, for a notification that opens it. */
    class ToOpen(val file: File, val from: String)
    val toOpen = MutableSharedFlow<ToOpen>(extraBufferCapacity = 8)

    /**
     * PROTOCOL.md section 4, "open". Android lets an app in the background open screens only in some cases, and "control from the
     * computer" (the accessibility service) is one of them. Without it there is a notification to tap ("asked").
     */
    private fun openHere(s: Session, path: String): JSONObject {
        if (!store.allowControl) throw RemoteException("denied", "השליטה בטלפון כבויה בהגדרות של גשר בלוטוס בטלפון")
        val f = File(path)
        if (f.isDirectory) throw RemoteException("unsupported", "אי אפשר לפתוח תיקייה בטלפון מהמחשב")
        if (!f.isFile) throw RemoteException("notfound", "הקובץ לא נמצא בטלפון")
        val ok = JSONObject().put("ok", true)
        if (BridgeAccessibility.isEnabled(ctx)) {
            main.post { runCatching { LocalFiles.open(ctx, f) }.onFailure { Log.w("open: ${it.message}") } }
            return ok
        }
        if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled())
            throw RemoteException("denied", "כדי לפתוח קבצים בטלפון מהמחשב, הפעל בטלפון: הגדרות ← נגישות ← גשר בלוטוס. אפשר גם לאשר לגשר בלוטוס להציג התראות.")
        toOpen.tryEmit(ToOpen(f, displayName(s)))
        return ok.put("asked", true)
    }

    // ------------------------------------------------------------------ settings, from the computer

    /** "settings-get" and "settings-set" (PROTOCOL.md section 4): the computer shows the settings of this phone, and changes them. */
    private fun settings(s: Session, req: JSONObject): JSONObject {
        if (!store.allowControl) throw RemoteException("denied", "השליטה בטלפון כבויה בהגדרות של גשר בלוטוס בטלפון")
        if (req.str("op") == "settings-get") return com.btbridge.app.core.DeviceSettings.json(ownSettings(this, ctx))
        synchronized(settingsLock) {
            com.btbridge.app.core.DeviceSettings.change(ownSettings(this, ctx), req.str("id") ?: "", req.opt("value"))?.let {
                Log.w("settings: ${it.id} was changed from ${s.peerName}")
                notices.tryEmit(Notice(App.CHANNEL_CONTROL, "${displayName(s)} שינה כאן הגדרה: ${it.title}", id = 12))
            }
        }
        return JSONObject().put("ok", true)
    }
    private val settingsLock = Any()

    // ------------------------------------------------------------------ clipboard, notifications, battery

    /** The last text we put on the clipboard from the computer, so it isn't sent straight back. */
    @Volatile private var lastClip: String? = null

    /**
     * Sends copied text to the connected computers (PROTOCOL.md section 5, "clip"). Returns true when it went out.
     * Without [force], text that came from the computer (or was already sent) isn't sent again.
     */
    fun shareClipboard(text: String, force: Boolean = false): Boolean {
        if (!store.shareClipboard || text.isEmpty() || text.length > 200_000 || (!force && text == lastClip)) return false
        lastClip = text
        var sent = false
        for (s in sessions.value) if (s.has("clip")) runCatching { s.sendBulkEvent(JSONObject().put("ev", "clip").put("text", text)); sent = true }
        return sent
    }

    private fun receiveClipboard(text: String) {
        if (!store.shareClipboard || text.isEmpty() || text.length > 200_000) return
        lastClip = text
        main.post {
            runCatching {
                ctx.service<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("גשר בלוטוס", text))
            }.onFailure { Log.w("clipboard: ${it.message}") }
        }
    }

    /** A notification that appeared on this phone, for the computers (PROTOCOL.md section 5, "notif"). */
    fun forwardNotification(app: String, title: String, text: String, key: String = "", canReply: Boolean = false) {
        if (!store.forwardNotifications) return
        // "key" and "reply" let the computer answer, open or close it (PROTOCOL.md section 4, "notif-reply"...).
        val ev = JSONObject().put("ev", "notif").put("app", app).put("title", title).put("text", text.take(2000))
            .put("key", key).put("reply", canReply)
        for (s in sessions.value) if (s.has("notif")) runCatching { s.sendEvent(ev) }
    }

    @Volatile private var battery = -1
    @Volatile private var charging = false

    private fun watchBattery() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val pct = if (level < 0) -1 else level * 100 / scale
                val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                if (pct == battery && plugged == charging) return
                battery = pct
                charging = plugged
                bg.execute { for (s in sessions.value) sendBattery(s) }
            }
        }
        runCatching { ctx.applicationContext.registerReceiver(r, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
    }

    private fun sendBattery(s: Session) {
        if (battery < 0 || !s.has("battery")) return
        runCatching { s.sendEvent(JSONObject().put("ev", "battery").put("level", battery).put("charging", charging)) }
    }

    // ------------------------------------------------------------------ screen sharing

    private fun openScreen(s: Session, id: Int, req: JSONObject): JSONObject? {
        if (!store.allowControl) throw RemoteException("denied", "השליטה בטלפון כבויה בהגדרות של גשר בלוטוס בטלפון")
        if (OldAndroid.here) throw RemoteException("unsupported", "צפייה במסך הטלפון דורשת בטלפון אנדרואיד 5 ומעלה")
        val mp = Projection.obtain(ctx) ?: throw RemoteException("denied", "שיתוף המסך לא אושר בטלפון")
        val grab = ProjectionGrabber(ctx, mp)
        val src = ScreenSource(s, id, grab, AccessibilityInput, AndroidTileCodec, req)
        // The user stopped the sharing from the system: end the stream (the computer sees it ended) instead of a frozen picture.
        val stopped = object : android.media.projection.MediaProjection.Callback() {
            override fun onStop() { src.stop() }
        }
        runCatching { mp.registerCallback(stopped, main) }
        ScreenSource.listeners += object : (ScreenSource, Boolean) -> Unit {
            override fun invoke(x: ScreenSource, on: Boolean) {
                if (x === src && !on) {
                    grab.release()
                    runCatching { mp.unregisterCallback(stopped) }
                    if (Projection.perShare) Projection.release(mp)
                    ScreenSource.listeners.remove(this)
                }
            }
        }
        s.reply(id, JSONObject().put("ok", true).put("kind", "android").put("monitors", org.json.JSONArray())
            .put("input", BridgeAccessibility.instance != null && BridgeAccessibility.gesturesSupported))
        src.start()
        say(App.CHANNEL_CONTROL, "${displayName(s)} צופה במסך הטלפון")
        return null
    }

    fun adapter(): BluetoothAdapter? = ctx.service<BluetoothManager>()?.adapter

    fun hasBtPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ incoming

    @SuppressLint("MissingPermission")
    private fun listenLoop() {
        while (true) {
            var ss: BluetoothServerSocket? = null
            try {
                if (store.wifiOnly) {
                    listenStatus.value = "מוכן לחיבורים בוויפי"
                    Thread.sleep(3000)
                    continue
                }
                val a = adapter()
                if (a == null || !a.isEnabled || !hasBtPermission()) {
                    listenStatus.value = when {
                        a == null -> "אין בלוטוס במכשיר"
                        !hasBtPermission() -> "חסרה הרשאת בלוטוס"
                        else -> "הבלוטוס כבוי"
                    }
                    Thread.sleep(3000)
                    continue
                }
                ss = a.listenUsingRfcommWithServiceRecord("גשר בלוטוס", SERVICE_UUID)
                btServer = ss
                if (store.wifiOnly) { ss.close(); continue }
                listenStatus.value = "מוכן לחיבורים בבלוטוס"
                while (true) {
                    val sock = ss.accept()
                    bg.execute { incoming(sock) }
                }
            } catch (e: Exception) {
                runCatching { ss?.close() }
                if (store.wifiOnly) continue // stopped on purpose
                Log.w("listen: ${e.message}")
                listenStatus.value = "הבלוטוס לא זמין. מנסה שוב…"
                Thread.sleep(3000)
            }
        }
    }

    @Volatile private var btServer: BluetoothServerSocket? = null

    /** After "Wi-Fi only" was turned on: stops listening on Bluetooth. Open connections stay as they are. */
    fun applyWifiOnly() {
        if (store.wifiOnly) bg.execute { runCatching { btServer?.close() } }
    }

    /**
     * A computer that knows this phone came back over Wi-Fi without Bluetooth (PROTOCOL.md section 9). Devices we don't
     * know are refused here: a first connection is always opened from the phone. The caller closes the socket on failure.
     */
    private fun incomingWifi(sock: Socket, first: ByteArray) {
        sock.soTimeout = 20_000
        val hr = Handshake.server(sock.getInputStream(), sock.getOutputStream(), me, store, "android", "", lockout, first, wifiOpen = false)
        addWifiSession(hr, false, sock)
    }

    private fun addWifiSession(hr: HandshakeResult, initiator: Boolean, sock: Socket): Session {
        sock.soTimeout = 0
        return addSession(hr, store.findByFp(hr.peerFp)?.address ?: "", initiator,
            Link(true, sock.getInputStream(), sock.getOutputStream(), sock, hr.codec), sock.inetAddress?.hostAddress, tell = !initiator)
    }

    private fun incoming(sock: BluetoothSocket) {
        val addr = key(sock.remoteDevice.address ?: "")
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        bg.execute {
            Thread.sleep(180_000)
            if (!done.get()) runCatching { sock.close() }
        }
        try {
            val hr = Handshake.server(sock.inputStream, sock.outputStream, me, store, "android", addr, lockout)
            done.set(true)
            addSession(hr, addr, false, Link(false, sock.inputStream, sock.outputStream, sock, hr.codec), tell = true)
        } catch (e: Exception) {
            done.set(true)
            Log.w("incoming from $addr failed: ${e.message}")
            runCatching { sock.close() }
        }
    }

    // ------------------------------------------------------------------ outgoing

    fun sessionForAddress(address: String): Session? = sessions.value.firstOrNull { it.peerAddress == address }

    /** Devices (by fingerprint) that the user disconnected, here or there: not connected by themselves until the next connection. */
    private val held: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** The user pressed "disconnect": closes, and stays closed until someone connects again. */
    fun disconnect(s: Session) {
        held += s.peerFp
        bg.execute { runCatching { s.leave("user") } }
    }

    /** The app was just updated, which closed its connection: goes back to it by itself, once, and asks nothing. */
    @SuppressLint("MissingPermission")
    fun reconnectLast() = bg.execute {
        val t = store.findByFp(store.lastDevice) ?: store.trusted().singleOrNull() ?: return@execute
        // Bluetooth and the network need a moment, and the computer is trying too.
        Thread.sleep(3000)
        if (sessionFor(t.fp) != null) return@execute
        val dev = if (!hasBtPermission()) null
            else runCatching { adapter()?.bondedDevices?.firstOrNull { key(it.address) == t.address } }.getOrNull()
        runCatching { connectTo(dev, t.fp, interactive = false) }.onFailure { Log.w("reconnect after the update: ${it.message}") }
    }

    /** Blocking; call from a background thread. Not [interactive]: never asks for a password. */
    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, interactive: Boolean = true): Session {
        val addr = key(device.address)
        sessionForAddress(addr)?.let { return it }
        runCatching { adapter()?.cancelDiscovery() }
        val sock = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
        try {
            sock.connect()
            val hr = Handshake.client(sock.inputStream, sock.outputStream, me, store, "android", addr,
                AskPassword { name, wrong -> if (interactive) askPassword(name, wrong) else null })
            return addSession(hr, addr, true, Link(false, sock.inputStream, sock.outputStream, sock, hr.codec))
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    /**
     * Connects to a device from the list: over Bluetooth, and when that isn't possible, over Wi-Fi. [fp] is empty for a
     * paired device that never connected. Blocking.
     */
    fun connectTo(device: BluetoothDevice?, fp: String, interactive: Boolean = true): Session {
        if (fp.isNotEmpty()) sessionFor(fp)?.let { return it }
        if (device != null && !store.wifiOnly && hasBtPermission() && adapter()?.isEnabled == true) {
            try { return connect(device, interactive) } catch (e: Exception) {
                // The other side answered and refused, or the user cancelled: Wi-Fi wouldn't change that.
                if (fp.isEmpty() || e is AuthException || e is CancellationException) throw e
                Log.w("bluetooth connect: ${e.message}, trying Wi-Fi")
                return try { connectWifiKnown(fp, interactive) } catch (w: Exception) {
                    Log.w("wifi connect: ${w.message}")
                    throw if (w is AuthException || w is CancellationException) w else e
                }
            }
        }
        if (fp.isEmpty()) throw IOException("הבלוטוס כבוי או שאין לו הרשאה. אפשר להתחבר גם דרך \"התחבר בוויפי\".")
        return connectWifiKnown(fp, interactive)
    }

    /** Over Wi-Fi, to a device we know: where it was last time, and if it isn't there, wherever the search finds it. Blocking. */
    private fun connectWifiKnown(fp: String, interactive: Boolean = true): Session {
        sessionFor(fp)?.let { return it }
        val last = store.findByFp(fp)?.wifi?.let { WifiConnect.parseAddress(it) }
        if (last != null) {
            try { return connectWifi(WifiConnect.Target(last.ips, last.port, fp), interactive) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.w("wifi, last address: ${e.message}") }
        }
        val f = findComputers { it.fp == fp }.firstOrNull { it.fp == fp }
            ?: throw IOException("המחשב לא נמצא ברשת. ודא ששני המכשירים באותה רשת וויפי, ושגשר בלוטוס פתוח במחשב.")
        return connectWifi(WifiConnect.Target(listOf(f.ip), f.port, fp), interactive)
    }

    /**
     * Opens a connection over Wi-Fi without Bluetooth (PROTOCOL.md section 9). Without a fingerprint in [t] (a typed
     * address), a computer we don't know is shown to the user to compare. Blocking.
     */
    fun connectWifi(t: WifiConnect.Target, interactive: Boolean = true): Session {
        t.fp?.let { fp -> sessionFor(fp)?.let { return it } }
        val sock = t.ips.firstNotNullOfOrNull { ip ->
            runCatching { connectTcp(ip, t.port, 2500) }.onFailure { Log.w("wifi connect to $ip: ${it.message}") }.getOrNull()
        } ?: throw IOException("לא הצלחתי להגיע למחשב. ודא ששני המכשירים באותה רשת וויפי, שגשר בלוטוס פתוח במחשב, ושחומת האש של ווינדוס לא חוסמת אותו.")
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 20_000
            val hr = Handshake.client(sock.getInputStream(), sock.getOutputStream(), me, store, "android", "",
                AskPassword { name, wrong -> if (interactive) askPassword(name, wrong) else null },
                ConfirmPeer { name, fp ->
                    when {
                        t.fp != null -> if (t.fp == fp) true else throw AuthException("other", "בכתובת הזו נמצא מחשב אחר, ולכן לא התחברתי אליו")
                        store.findByFp(fp) != null -> true
                        else -> interactive && askIdentity(name, fp)
                    }
                })
            return addWifiSession(hr, true, sock)
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    /** Computers on this network that have the program open. Blocking, about a second and a half. */
    fun findComputers(enough: (WifiConnect.Found) -> Boolean = { false }): List<WifiConnect.Found> {
        val socks = mutableListOf<Pair<DatagramSocket, InetAddress>>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback || isMobile(ni)) continue
                for (ia in ni.interfaceAddresses) {
                    val everyone = ia.broadcast ?: continue
                    runCatching {
                        val s = DatagramSocket()
                        socks += Pair(s, everyone)
                        s.broadcast = true
                        if (Build.VERSION.SDK_INT >= 22) networkOf(ia.address)?.bindSocket(s)
                    }.onFailure { Log.w("search on ${ni.name}: ${it.message}") }
                }
            }
            return WifiConnect.find(socks, 1500, enough)
        } finally {
            socks.forEach { runCatching { it.first.close() } }
        }
    }

    /**
     * The phone joined a Wi-Fi network: goes back to the computers that were connected over Wi-Fi without Bluetooth.
     * Bluetooth, when it is used, gets a chance to connect first.
     */
    private fun watchWifi() {
        val joined = {
            bg.execute {
                Thread.sleep(if (store.wifiOnly) 2000 else 15_000)
                for (t in store.trusted()) if (t.wifi.isNotEmpty() && t.fp !in held && sessionFor(t.fp) == null)
                    runCatching { connectWifiKnown(t.fp, interactive = false) }.onFailure { Log.w("wifi reconnect: ${it.message}") }
            }
        }
        if (OldAndroid.here) return OldAndroid.onWifi(ctx, joined)
        val cm = ctx.service<ConnectivityManager>() ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = joined()
        }
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        }.onFailure { Log.w("watch wifi: ${it.message}") }
    }

    private fun askIdentity(peerName: String, fp: String): Boolean {
        val f = Promise<Boolean>()
        identityRequest.value = IdentityRequest(peerName, com.btbridge.app.core.Crypto.fingerprintAllDigits(fp), f)
        return try { f.get(2, TimeUnit.MINUTES) } catch (e: Exception) { false } finally { identityRequest.value = null }
    }

    private fun askPassword(peerName: String, wrong: Boolean): PasswordAnswer? {
        val f = Promise<PasswordAnswer?>()
        passwordRequest.value = PasswordRequest(peerName, wrong, f)
        return try { f.get(3, TimeUnit.MINUTES) } catch (e: Exception) { null } finally { passwordRequest.value = null }
    }

    /** [tell]: says that the device connected; not when the connection turned out to be a second one. */
    private fun addSession(hr: HandshakeResult, addr: String, initiator: Boolean, link: Link, wifiAddress: String? = null,
                           tell: Boolean = false): Session {
        val s = Session(hr, addr, initiator, this, wifiAddress)
        val older = synchronized(list) {
            // Both sides connected at the same moment: keep the same connection the other side keeps (Session.keepOlder).
            val now = System.nanoTime() / 1_000_000
            val twin = list.firstOrNull { it.peerFp == hr.peerFp && !it.closed &&
                Session.keepOlder(it.initiator, now - it.createdAt, initiator, me.fp, hr.peerFp) }
            if (twin != null) {
                Log.w("session ${hr.peerName}: both sides connected at once, keeping the earlier connection")
                runCatching { link.close("כפול") }
                return twin
            }
            list.filter { it.peerFp == hr.peerFp }.also { o ->
                list.removeAll(o.toSet())
                list.add(s)
            }
        }
        older.forEach { it.close() }
        held -= s.peerFp
        store.lastDevice = s.peerFp
        s.onClosed = { list.remove(it); publish(); if (sessionFor(it.peerFp) == null) browserDownloads.away(it.peerFp) }
        s.onChanged = { publish() }
        // A dropped Wi-Fi link comes back by itself within seconds, not only on the 30-second announcement.
        s.onWifiLost = {
            bg.execute {
                for (wait in listOf(2000L, 8000L)) {
                    Thread.sleep(wait)
                    if (s.closed || s.hasWifi) break
                    wifi.refresh(s)
                }
            }
        }
        s.attach(link)
        wifi.announce(s)
        publish()
        if (tell) say(App.CHANNEL_EVENTS, if (link.isWifi) "${s.peerName} התחבר בוויפי" else "${s.peerName} התחבר")
        bg.execute {
            sendBattery(s)
            resumeInterrupted(s.peerFp)
        }
        bg.execute { syncSites(s) }
        bg.execute { browserDownloads.sync(s) }
        bg.execute { tellNewsSeen(s) }
        return s
    }

    /** This computer's copy of the list of sites, and this phone's: each gets what is newer in the other (PROTOCOL.md section 4, "sites"). */
    private fun syncSites(s: Session) {
        if (!s.has("sites")) return
        runCatching {
            val res = s.request(JSONObject().put("op", "sites").put("tag", store.sites.tag()).put("list", store.sharedSitesTag))
            store.offersWork = res.optBoolean("send")
            res.optJSONObject("list")?.let { l -> l.optJSONObject("sites")?.let { store.setSharedSites(l.optString("tag"), it.toString()) } }
            val theirs = res.optJSONArray("items") ?: return
            val needs = store.sites.merge(theirs)
            if (needs.isNotEmpty()) s.request(JSONObject().put("op", "sites").put("items", store.sites.json(needs)), bulk = true)
        }.onFailure { Log.w("sites: ${it.message}") }
    }

    /** One choice changed. A computer that isn't connected gets it the next time. */
    private fun sendSite(site: String) = bg.execute {
        for (s in sessions.value) if (s.has("sites"))
            runCatching { s.request(JSONObject().put("op", "sites").put("items", store.sites.json(listOf(site)))) }.onFailure { Log.w("sites: ${it.message}") }
    }

    /** The user agreed to offer this for the shared list. Null: took it back; it may not have been sent yet. */
    fun offerSite(site: String, way: com.btbridge.app.core.BrowserWay?) = bg.execute {
        val o = JSONObject().put("s", site).apply { way?.let { put("w", it.id) } }
        // Any one of them sends it.
        sessions.value.firstOrNull { it.has("sites") }?.let { s ->
            runCatching { s.request(JSONObject().put("op", "sites").put("offer", org.json.JSONArray().put(o))) }.onFailure { Log.w("sites: ${it.message}") }
        }
    }

    private fun publish() {
        sessions.value = list.filter { !it.closed }
        // Also when only a link of the same connection came or went, which the line above doesn't tell.
        AppLinks.changed()
        ComputerFiles.changed(ctx, this)
    }

    // ------------------------------------------------------------------ RequestHandler

    override fun handle(s: Session, id: Int, req: JSONObject): JSONObject? = when (req.str("op")) {
        "screen-open" -> openScreen(s, id, req)
        "direct" -> {
            if (store.directMode == "off") throw RemoteException("denied", "רשת ישירה כבויה בהגדרות של הטלפון")
            if (s.needsPeerWifi) throw RemoteException("denied", "הטלפון גולש עכשיו דרך המחשב, ורשת ישירה הייתה מנתקת את האינטרנט")
            try { openDirect(s) } catch (e: IllegalStateException) { throw RemoteException("io", e.message ?: "הרשת הישירה לא נפתחה") }
            JSONObject().put("ok", true)
        }
        "ring" -> {
            Ring.start(ctx, displayName(s))
            JSONObject().put("ok", true)
        }
        "log" -> JSONObject().put("ok", true).put("text", Log.tail(64 * 1024))
        // The computer opens an app on the phone, and acts on the phone's notifications (PROTOCOL.md section 4).
        "apps" -> JSONObject().put("ok", true).put("items", PhoneApps.list(ctx))
        "launch" -> { PhoneApps.launch(ctx, req.str("pkg") ?: ""); JSONObject().put("ok", true) }
        "settings-get", "settings-set" -> settings(s, req)
        "open" -> openHere(s, req.str("path") ?: throw RemoteException("bad", "חסר שדה: path"))
        "notif-reply", "notif-open", "notif-dismiss" -> {
            val key = req.str("key") ?: ""
            val text = req.str("text") ?: ""
            val what = req.str("op")!!.removePrefix("notif-")
            when {
                // Sent by an app that works through the bridge, and not by Android (AppLinks.kt).
                key.startsWith(AppLinks.KEY) -> AppLinks.fromComputer(what, key, text)
                what == "reply" -> BridgeNotifications.reply(ctx, key, text)
                what == "open" -> BridgeNotifications.open(key)
                else -> BridgeNotifications.dismiss(key)
            }
            JSONObject().put("ok", true)
        }
        else -> files.handle(s, id, req)
    }

    /** The pages of the phone's own browser. */
    val phoneHistory = com.btbridge.app.core.PhoneHistory(File(ctx.filesDir, "history.txt"), { bg.execute(it) })
    /** The tabs of that browser that were closed since the app started, the newest first. On the main thread. */
    val closedPages = ArrayDeque<com.btbridge.app.core.Visit>()

    /** What the browser's pages give to download. */
    val browserDownloads = BrowserDownloads(this)

    override fun onEvent(s: Session, ev: JSONObject) {
        if (ScreenSource.onEvent(s, ev)) return
        if (com.btbridge.app.core.ScreenClient.onEvent(s, ev)) return
        when (ev.str("ev")) {
            "clip" -> receiveClipboard(ev.str("text") ?: "")
            // Closed on purpose there. After "user" it isn't connected again by itself.
            "bye" -> {
                if (ev.str("why") == "user") held += s.peerFp
                s.close()
            }
            "news-seen" -> store.newsSeen = ev.str("version") ?: ""
            "news" -> {
                val notes = ev.optJSONArray("notes")
                val n = NewVersion(ev.str("version") ?: "", ev.str("key") ?: "", if (notes == null) emptyList() else (0 until notes.length()).map { notes.optString(it) })
                if (n.version.isNotEmpty() && n.key != store.newsTold) newVersions.tryEmit(n)
            }
            "download" -> browserDownloads.onEvent(s, ev)
            // The shared list there is another one now.
            "sites" -> bg.execute { syncSites(s) }
            // The computer took a file from the transfer folder (PROTOCOL.md section 10).
            "usb-free" -> Usb.stage?.remove(ev.str("name") ?: "")
            else -> {
                wifi.onEvent(s, ev)
                val at = s.wifiAddress
                if (at != null && ev.str("ev") == "net" && s.peerPort > 0) store.setWifi(s.peerFp, "$at:${s.peerPort}")
            }
        }
    }

    // ------------------------------------------------------------------ transfers

    /**
     * Runs transfers one at a time, each on its device's current session. When the connection drops in the middle,
     * the transfer waits and continues from where it stopped once the device is back.
     * [after] gets true when it finally succeeded.
     */
    fun queue(t: Transfer, after: ((Boolean) -> Unit)? = null) {
        if (after != null) t.after = after
        add(t)
        transferExec.execute { runTransfer(t) }
    }

    /** Only into the list: its turn to run comes later. */
    fun add(t: Transfer) {
        transfers.update { l -> if (l.none { it === t }) listOf(t) + l else l }
        saveTransfers()
    }

    private fun runTransfer(t: Transfer) {
        var ok = false
        if (t.cancel.isCancelled) {
            t.status = "בוטל"
        } else {
            val s = sessionFor(t.peerFp)
            if (s == null) {
                t.interrupted = true
                t.status = "ממתין לחיבור. ימשיך כשהמכשיר יתחבר שוב."
            } else {
                t.status = "מעביר…"
                saveTransfers()
                try {
                    t.work!!(s, t)
                    t.status = "הושלם ✓"
                    t.succeeded = true
                    ok = true
                } catch (e: Exception) {
                    val why = com.btbridge.app.core.Heb.of(e)
                    when {
                        t.cancel.isCancelled -> t.status = "בוטל"
                        s.closed -> {
                            t.interrupted = true
                            t.status = "נקטע. ימשיך כשהמכשיר יתחבר שוב."
                        }
                        (e is CancellationException || linkErrors.any { why.contains(it) }) && t.attempts < 5 -> {
                            // Only the Wi-Fi link dropped; Bluetooth is still up. Go on right away from where it stopped.
                            t.status = "החיבור התחלף. ממשיך…"
                            t.active = false
                            t.restart()
                            transferExec.execute { runTransfer(t) }
                            return
                        }
                        else -> {
                            t.status = "שגיאה: $why"
                            Log.w("transfer ${t.name}: $e")
                        }
                    }
                }
            }
        }
        t.active = false
        tick.value++
        saveTransfers()
        if (!t.interrupted) runCatching { t.after?.invoke(ok) }
    }

    /** The user pressed "continue", or the device came back. */
    fun resume(t: Transfer) {
        if (t.active || t.work == null) return
        t.restart()
        queue(t)
    }

    private fun resumeInterrupted(fp: String) {
        transfers.value.filter { it.interrupted && !it.active && it.peerFp == fp }.reversed().forEach { resume(it) }
    }

    fun clearFinished() {
        transfers.update { l -> l.filter { it.active || it.interrupted } }
        saveTransfers()
    }

    /** One that is waiting to go on, and the user doesn't want any more. What arrived of it goes too. */
    fun remove(t: Transfer) {
        transfers.update { l -> l.filterNot { it === t } }
        val waited = t.interrupted
        t.cancel.cancel()
        t.interrupted = false
        saveTransfers()
        bg.execute {
            t.job?.let { if (!t.upload) File(it.local + ".btpart").delete() }
            // Whoever still waited for it hears that it is over. After an error they already did.
            if (waited) runCatching { t.after?.invoke(false) }
        }
    }

    /** A download that didn't finish yet, or was interrupted, goes to [f]. */
    fun isDownloading(f: File): Boolean = transfers.value.any { !it.upload && (it.active || it.canResume) && it.job?.local == f.path }

    // ------------------------------------------------------------------ the list is kept when the app closes

    private val transfersFile = File(ctx.filesDir, "transfers.json")
    private val savePending = java.util.concurrent.atomic.AtomicBoolean()

    /** Writes the list a second from now, once for all that happens meanwhile. */
    fun saveTransfers() {
        if (!started || !savePending.compareAndSet(false, true)) return
        bg.execute {
            Thread.sleep(1000)
            savePending.set(false)
            runCatching {
                synchronized(transfersFile) {
                    // To another file first: an app that is killed in the middle must not leave half a list.
                    val tmp = File(transfersFile.path + ".tmp")
                    tmp.writeText(TransferLog.write(transfers.value))
                    if (!tmp.renameTo(transfersFile)) throw IOException("rename")
                }
            }.onFailure { Log.w("transfers not saved: ${it.message}") }
        }
    }

    /** The list from the last time. What was in the middle goes on when its device connects, if its file can still be reached. */
    private fun loadTransfers() {
        if (!transfersFile.isFile) return
        runCatching {
            val old = TransferLog.read(transfersFile.readText()).map(::restored)
            transfers.update { it + old }
        }.onFailure { Log.w("transfers not loaded: ${it.message}") }
    }

    private fun restored(r: SavedTransfer): Transfer {
        val j = r.job
        // It was still on its way to the computer. What became of it is asked when the computer connects.
        if (r.unfinished && r.pc != null && j == null) return browserDownloads.line(r.name, r.peerFp, r.pc).apply {
            at = r.at
            total = r.total
            setDone(r.done)
            status = BrowserDownloads.AWAY
        }
        val t = when {
            r.succeeded || j == null -> null
            // Only to look at it: whoever waited for it is gone.
            !r.upload -> if (j.local.startsWith(ctx.cacheDir.path)) null
                else fetch(r.peerFp, RemoteItem(r.name, j.remote, false, j.size, j.mtime), File(j.local))
            !File(j.local).isFile -> null
            else -> Transfer(r.name, upload = true, r.peerFp) { ss, tr ->
                RemoteFs.upload(ss, { File(j.local).inputStream() }, j.size, j.mtime, j.remote, tr, j.inbox, j.overwrite)
            }.apply {
                job = j
                // The copy that was made for sending goes with it (ShareActivity).
                val dir = File(j.local).parentFile
                if (j.local.startsWith(File(ctx.cacheDir, "שיתוף").path)) after = { ok -> if (ok || cancel.isCancelled) dir?.deleteRecursively() }
            }
        } ?: Transfer(r.name, r.upload, r.peerFp)
        t.job?.move = j?.move == true
        t.active = false
        t.at = r.at
        t.total = r.total
        t.setDone(r.done)
        t.attempts = if (r.started) 1 else 0
        // How much is really here, and not how much there was when the list was written.
        if (t.work != null && !r.upload && j != null) {
            t.total = j.size
            t.setDone(if (r.started) File(j.local + ".btpart").length() else 0L)
        }
        t.succeeded = r.succeeded
        t.resultPath = r.resultPath
        t.status = r.status
        t.incoming = r.incoming
        t.pc = r.pc
        t.asks = r.asks && t.work != null
        if (r.unfinished) {
            t.interrupted = t.work != null
            // The other device goes on with a file that it was sending, and then it is the same line ([arriving]).
            t.status = if (t.interrupted || r.incoming != null) "נקטע. ימשיך כשהמכשיר יתחבר שוב." else "נקטע כשהאפליקציה נסגרה"
        }
        // What was to happen after it is gone with the app. The file staying on the computer is the safe side.
        if (t.work != null && j?.move == true) t.after = { ok ->
            if (ok) { t.status = "הושלם ✓ · לא נמחק מהמחשב, כי האפליקציה נסגרה באמצע"; tick.value++; saveTransfers() }
        }
        return t
    }

    /**
     * Files that arrived here and were later deleted leave the list by themselves. Only finished, successful
     * downloads and received files; uploads and active, interrupted or failed transfers always stay.
     */
    fun dropGoneDownloads() {
        fun gone(t: Transfer) = t.succeeded && !t.upload && !t.active && !t.interrupted &&
            t.resultPath?.let { !File(it).exists() && storageIsHere(it) } == true
        if (transfers.value.none(::gone)) return
        transfers.update { l -> l.filterNot(::gone) }
        saveTransfers()
    }

    /** False for a file on a memory card that was taken out: it is still there, and only can't be seen now. */
    private fun storageIsHere(path: String): Boolean = path.startsWith(ctx.cacheDir.path) || path.startsWith(ctx.filesDir.path) ||
        (if (OldAndroid.here) androidx.core.os.EnvironmentCompat.getStorageState(File(path)) else Environment.getExternalStorageState(File(path))) ==
            Environment.MEDIA_MOUNTED

    /**
     * "Remove device": closes its connection, forgets the trust, and deletes its nickname, saved places and sort choices.
     * [key] is its Bluetooth address key; [fp] is empty for a paired device that never connected.
     */
    fun removeDevice(fp: String, key: String) {
        for (s in sessions.value) if ((fp.isNotEmpty() && s.peerFp == fp) || (key.isNotEmpty() && s.peerAddress == key)) s.close()
        if (fp.isNotEmpty()) store.forget(fp)
        store.removeDeviceData(fp, key)
        Log.w("device removed: ${fp.ifEmpty { key }}")
    }

    fun runInBackground(f: () -> Unit) = bg.execute(f)

    // ------------------------------------------------------------------ storage and network

    fun roots(): List<Root> {
        val out = mutableListOf<Root>()
        val ext = Environment.getExternalStorageDirectory()
        for ((name, rel) in listOf(
            "הורדות" to Environment.DIRECTORY_DOWNLOADS,
            "מצלמה" to "DCIM/Camera",
            "תמונות" to Environment.DIRECTORY_PICTURES,
            "מסמכים" to Environment.DIRECTORY_DOCUMENTS,
        )) {
            val d = File(ext, rel)
            if (d.isDirectory) out += Root(name, d)
        }
        val sm = ctx.service<StorageManager>()
        var primaryAdded = false
        if (Build.VERSION.SDK_INT >= 30 && sm != null) {
            for (v in sm.storageVolumes) {
                val dir = v.directory ?: continue
                val st = runCatching { StatFs(dir.path) }.getOrNull()
                val name = if (v.isPrimary) "זיכרון פנימי" else (v.getDescription(ctx) ?: "כרטיס זיכרון")
                out += Root(name, dir, st?.totalBytes ?: 0, st?.availableBytes ?: 0)
                if (v.isPrimary) primaryAdded = true
            }
        }
        if (!primaryAdded) out += Root("זיכרון פנימי", ext)
        return out
    }

    private fun localIps(): List<String> {
        val out = mutableListOf<Pair<Int, String>>()
        for (ni in NetworkInterface.getNetworkInterfaces()) {
            if (!ni.isUp || ni.isLoopback || isMobile(ni)) continue
            val n = ni.name.lowercase()
            val rank = if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan")) 0 else 1
            for (a in ni.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) out += rank to a.hostAddress!!
        }
        return out.sortedBy { it.first }.map { it.second }.distinct()
    }

    /** Mobile data and virtual interfaces: the computer is never there. */
    private fun isMobile(ni: NetworkInterface): Boolean {
        val n = ni.name.lowercase()
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy") || n.startsWith("tun")
    }

    /** The network that actually contains [target] (Wi-Fi without internet is not the default). Android 4.4 has only one at a time. */
    private fun networkOf(target: InetAddress): Network? {
        if (OldAndroid.here) return null
        val cm = ctx.service<ConnectivityManager>()
        @Suppress("DEPRECATION")
        return cm?.allNetworks?.firstOrNull { n ->
            cm.getLinkProperties(n)?.linkAddresses?.any { la -> samePrefix(la.address, target, la.prefixLength) } == true
        }
    }

    /** Opens a TCP socket on the network that contains [ip]. */
    private fun connectTcp(ip: String, port: Int, timeoutMs: Int): Socket {
        val target = InetAddress.getByName(ip)
        val sock = networkOf(target)?.socketFactory?.createSocket() ?: Socket()
        sock.connect(InetSocketAddress(target, port), timeoutMs)
        return sock
    }

    private fun samePrefix(a: InetAddress, b: InetAddress, bits: Int): Boolean {
        val x = a.address
        val y = b.address
        if (x.size != y.size || bits <= 0) return false
        var left = bits
        for (i in x.indices) {
            if (left <= 0) return true
            val mask = if (left >= 8) 0xff else (0xff shl (8 - left)) and 0xff
            if ((x[i].toInt() and mask) != (y[i].toInt() and mask)) return false
            left -= 8
        }
        return true
    }
}
