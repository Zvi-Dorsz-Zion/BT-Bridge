package com.btbridge.app

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.btbridge.app.core.AppChannel
import com.btbridge.app.core.CancelToken
import com.btbridge.app.core.Crypto
import com.btbridge.app.core.Heb
import com.btbridge.app.core.LocalProxy
import com.btbridge.app.core.Log
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.Session
import com.btbridge.app.core.StreamSink
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.bool
import com.btbridge.app.core.str
import com.btbridge.link.AnswerBody
import com.btbridge.link.BridgeException
import com.btbridge.link.BridgeState
import com.btbridge.link.IBridge
import com.btbridge.link.IBridgeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/** What an app asks for in its manifest. Only what is written there can be approved, and so nothing is asked for later on. */
data class AppAsk(val sites: Set<String>, val uses: Set<String>) {
    /** All of this is in [other] too. */
    fun within(other: AppAsk) = other.sites.containsAll(sites) && other.uses.containsAll(uses)

    companion object {
        const val INTERNET = "internet"; const val SITES = "sites"; const val FILES = "files"
        /** In the folders on the computer that the user chooses for the app, and only there ([AppFolder]). */
        const val FILES_READ = "files.read"; const val FILES_WRITE = "files.write"
        const val NOTIFY = "notify"; const val BACKGROUND = "background"; const val SERVICE = "service:"

        private val siteName = Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")

        private fun words(s: String?) = s.orEmpty().split(',', ' ', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

        fun of(sites: String?, uses: String?) = AppAsk(words(sites).filter { siteName.matches(it) }.toSet(), words(uses))
    }
}

/** A folder on a computer (its fingerprint) that the user chose for an app. */
data class AppFolder(val fp: String, val path: String)

/** An app that the user approved. [sig]: who signed it, so another app can't take its name. [background]: may work while a computer is connected. */
data class LinkedApp(val pkg: String, val name: String, val sig: String, val ask: AppAsk, val background: Boolean,
                     val folders: List<AppFolder> = emptyList()) {
    fun json(): JSONObject = JSONObject().put("pkg", pkg).put("name", name).put("sig", sig).put("bg", background)
        .put("sites", JSONArray(ask.sites)).put("uses", JSONArray(ask.uses))
        .put("folders", JSONArray(folders.map { JSONObject().put("fp", it.fp).put("path", it.path) }))

    companion object {
        private fun strings(a: JSONArray?) = if (a == null) emptySet() else (0 until a.length()).map { a.getString(it) }.toSet()
        fun of(o: JSONObject) = LinkedApp(o.getString("pkg"), o.getString("name"), o.getString("sig"),
            AppAsk(strings(o.optJSONArray("sites")), strings(o.optJSONArray("uses"))), o.optBoolean("bg", true),
            o.optJSONArray("folders")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { AppFolder(it.getString("fp"), it.getString("path")) } } ?: emptyList())
    }
}

/** What became of an app's work in the background. [log]: for the log. [text]: for the settings, or null when it is seen there anyway. */
enum class Behind(val log: String, val text: String?, val wrong: Boolean = false) {
    WORKING("held", "פועלת ברקע."),
    STARTING("Android was asked to start it", "אנדרואיד עוד לא הפעיל אותה ברקע."),
    STOPPED("its process ended", "הטלפון סגר אותה, ואנדרואיד אמור להפעיל אותה שוב. אם זה חוזר, כדאי לבדוק את החיסכון בסוללה בהגדרות הטלפון.", true),
    REFUSED("Android refused to start it", "הטלפון לא מאפשר להפעיל אותה ברקע.", true),
    NO_COMPUTER("not held: no computer", "לא פועלת ברקע עכשיו: אין מחשב מחובר."),
    OFF("not held: switched off", null),
    NOT_APPROVED("not held: not approved as it is now", null),
}

/**
 * Other apps on this phone that work through the bridge: who is approved, who is connected now, and what each may do. An app
 * talks to [AppLinkService]; the computer's side is PROTOCOL.md section 12.
 */
object AppLinks {
    private const val META_SITES = "com.btbridge.link.SITES"
    private const val META_USES = "com.btbridge.link.USES"
    private const val APP_SERVICE = "com.btbridge.link.APP"
    /** The background work of apps ends only when the computer is away for longer than this: connections come and go. */
    private const val KEEP_MS = 2 * 60_000L

    private lateinit var ctx: Context
    private val b get() = App.bridge
    private val main = Handler(Looper.getMainLooper())
    private val clients = ConcurrentHashMap<Int, AppClient>()
    private val held = HashMap<String, ServiceConnection>()
    private var lastReady = 0L
    private val _behind = MutableStateFlow<Map<String, Behind>>(emptyMap())
    /** By package, for the apps that ask to work in the background. */
    val behind: StateFlow<Map<String, Behind>> = _behind

    fun start(c: Context) {
        ctx = c.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            b.store.version.collect { refresh() }
        }
    }

    /** A connection to a computer came, went or changed. */
    fun changed() { main.post(later) }

    // ------------------------------------------------------------------ who

    fun label(pkg: String): String = runCatching {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** What the app declares, or null when it declares nothing (or isn't there). */
    fun declared(pkg: String): AppAsk? {
        val meta = runCatching { ctx.packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA).metaData }.getOrNull() ?: return null
        val ask = AppAsk.of(meta.getString(META_SITES), meta.getString(META_USES))
        return ask.takeIf { it.uses.isNotEmpty() }
    }

    /** The certificate (or certificates) an app is signed with. Empty when it isn't known, and then it can't be approved. */
    @Suppress("DEPRECATION", "PackageManagerGetSignatures") // all of them are compared, and not only the first
    fun signature(pkg: String): String = runCatching {
        val pm = ctx.packageManager
        val all = if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        all.orEmpty().map { Crypto.b64(java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.sorted().joinToString(",")
    }.getOrDefault("")

    /** The approval of an app as it is installed now: the same signer, and nothing more in its manifest than what was approved. */
    fun approved(pkg: String): LinkedApp? {
        val a = b.store.linkedApps().firstOrNull { it.pkg == pkg } ?: return null
        return a.takeIf { it.sig.isNotEmpty() && it.sig == signature(pkg) && declared(pkg)?.within(it.ask) == true }
    }

    fun approve(pkg: String): Boolean {
        val ask = declared(pkg) ?: return false
        val sig = signature(pkg).ifEmpty { return false }
        // An update that asks for more is approved again, and keeps the folders that were chosen for the same app.
        val folders = b.store.linkedApps().firstOrNull { it.pkg == pkg && it.sig == sig }?.folders ?: emptyList()
        b.store.setLinkedApp(pkg, LinkedApp(pkg, label(pkg), sig, ask, background = true, folders = folders))
        return true
    }

    fun reachesFolders(a: LinkedApp) = AppAsk.FILES_READ in a.ask.uses || AppAsk.FILES_WRITE in a.ask.uses

    fun addFolder(pkg: String, f: AppFolder): Boolean {
        val a = approved(pkg)?.takeIf(::reachesFolders) ?: return false
        if (f !in a.folders) b.store.setLinkedApp(pkg, a.copy(folders = a.folders + f))
        return true
    }

    fun removeFolder(pkg: String, f: AppFolder) {
        val a = b.store.linkedApps().firstOrNull { it.pkg == pkg } ?: return
        b.store.setLinkedApp(pkg, a.copy(folders = a.folders - f))
    }

    fun remove(pkg: String) {
        b.store.setLinkedApp(pkg, null)
        for (c in clients.values) if (c.pkg == pkg) c.closeAll("האישור של האפליקציה בוטל")
    }

    fun setBackground(pkg: String, on: Boolean) {
        val a = b.store.linkedApps().firstOrNull { it.pkg == pkg } ?: return
        if (a.background != on) b.store.setLinkedApp(pkg, a.copy(background = on))
    }

    /** What the user is told about a use, on the approval screen. */
    fun describe(use: String): String? = when {
        use == AppAsk.INTERNET -> "לגלוש באינטרנט דרך המחשב"
        use == AppAsk.FILES -> "לשלוח קבצים לתיקיית ההורדות של המחשב"
        use == AppAsk.FILES_READ -> "לקרוא קבצים במחשב, רק בתיקיות שתבחר בשבילה"
        use == AppAsk.FILES_WRITE -> "לשמור קבצים חדשים במחשב, רק בתיקיות שתבחר בשבילה"
        use == AppAsk.NOTIFY -> "להציג התראות במחשב"
        use == AppAsk.BACKGROUND -> "לפעול ברקע כל עוד מחשב מחובר"
        use == AppAsk.SITES -> null // shown with the sites themselves
        use == AppAsk.SERVICE + "gchat" -> "לקרוא את הצ'אט של גוגל, לשלוח בו הודעות ולמחוק הודעות שלך"
        use == AppAsk.SERVICE + "gmail" -> "לקרוא את הדואר שלך בג'ימייל, לשלוח דואר בשמך ולמחוק הודעות"
        use == AppAsk.SERVICE + "gemini" -> "לקרוא את השיחות שלך בג'מיני, לשאול בו בשמך, ולמחוק שיחות"
        use.startsWith(AppAsk.SERVICE) -> "להשתמש בשירות \"${use.removePrefix(AppAsk.SERVICE)}\" שבמחשב"
        else -> "משהו שהגרסה הזו של גשר בלוטוס לא מכירה: $use"
    }

    // ------------------------------------------------------------------ the computer they work with

    /** The one chosen in the settings when it is connected, or else the first that can. */
    fun computer(): Session? {
        val all = b.sessions.value.filter { !it.closed && it.has("app") }
        return all.firstOrNull { it.peerFp == b.store.appComputer } ?: all.firstOrNull()
    }

    internal fun stateOf(pkg: String): String {
        val a = approved(pkg)
        val s = computer()
        val code = when {
            a == null -> BridgeState.NOT_APPROVED
            s != null -> BridgeState.READY
            b.sessions.value.any { it.peerOs == "windows" } -> BridgeState.OLD_COMPUTER
            else -> BridgeState.NO_COMPUTER
        }
        return JSONObject().put("state", code).put("computer", if (a == null || s == null) "" else b.displayName(s))
            .put("wifi", a != null && s?.hasWifi == true).put("bg", a?.background == true).toString()
    }

    /** After every change of the connections or of the approvals. On the main thread. */
    private fun refresh() {
        for (c in clients.values) c.tellState()
        val now = System.currentTimeMillis()
        val ready = computer() != null
        if (ready) lastReady = now
        val stay = ready || now - lastReady < KEEP_MS
        if (!ready && stay) {
            main.removeCallbacks(later)
            main.postDelayed(later, KEEP_MS)
        }
        val wanted = HashSet<String>()
        val asking = b.store.linkedApps().filter { AppAsk.BACKGROUND in it.ask.uses }
        for (a in asking) when {
            !a.background -> mark(a.pkg, Behind.OFF)
            !stay -> mark(a.pkg, Behind.NO_COMPUTER)
            approved(a.pkg) == null -> mark(a.pkg, Behind.NOT_APPROVED)
            else -> wanted += a.pkg
        }
        _behind.value = _behind.value.filterKeys { pkg -> asking.any { it.pkg == pkg } }
        for (pkg in held.keys - wanted) held.remove(pkg)?.let { runCatching { ctx.unbindService(it) } }
        for (pkg in wanted - held.keys) hold(pkg)
    }

    private val later = Runnable { refresh() }

    /** Only a change is written in the log. On the main thread. */
    private fun mark(pkg: String, now: Behind) {
        if (_behind.value[pkg] == now) return
        _behind.value = _behind.value + (pkg to now)
        Log.w("app $pkg, in the background: ${now.log}")
    }

    /**
     * Holding on to the app's own service (BridgeAppService in the library) keeps the app at work, like this one, for as long as a
     * computer is connected. So it needs no permanent notification of its own.
     */
    private fun hold(pkg: String) {
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { if (held[pkg] === this) mark(pkg, Behind.WORKING) }
            override fun onServiceDisconnected(name: ComponentName) { if (held[pkg] === this) mark(pkg, Behind.STOPPED) }
            override fun onBindingDied(name: ComponentName) {
                // The app was updated: its old service will not come back.
                if (held[pkg] === this) {
                    mark(pkg, Behind.STOPPED)
                    held.remove(pkg)
                    runCatching { ctx.unbindService(this) }
                    main.postDelayed(later, 3000)
                }
            }
        }
        val ok = runCatching { ctx.bindService(Intent(APP_SERVICE).setPackage(pkg), c, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w("app $pkg: ${it.message}") }.getOrDefault(false)
        if (ok) held[pkg] = c else runCatching { ctx.unbindService(c) }
        mark(pkg, if (ok) Behind.STARTING else Behind.REFUSED)
    }

    // ------------------------------------------------------------------ connected apps

    internal fun client(uid: Int): AppClient? = clients[uid]

    /** Who is calling. An app with several packages under one number is the first of them that declares something. */
    internal fun hello(uid: Int, app: IBridgeApp): String {
        val pkg = ctx.packageManager.getPackagesForUid(uid)?.firstOrNull { declared(it) != null }
            ?: return JSONObject().put("state", BridgeState.NOT_APPROVED).toString()
        val c = AppClient(ctx, uid, pkg, app)
        clients.put(uid, c)?.closeAll("")
        val gone = IBinder.DeathRecipient { bye(c) }
        try { app.asBinder().linkToDeath(gone, 0) } catch (e: android.os.RemoteException) { bye(c) }
        return stateOf(pkg)
    }

    internal fun bye(c: AppClient) {
        clients.remove(c.uid, c)
        c.closeAll("")
    }

    /** What the user did on the computer with a notification that an app sent there. The key: "app:package:the app's own key". */
    fun fromComputer(kind: String, key: String, text: String = "") {
        val (pkg, own) = key.removePrefix(KEY).split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val c = clients.values.firstOrNull { it.pkg == pkg } ?: throw RemoteException("notfound", "האפליקציה \"${label(pkg)}\" לא פועלת עכשיו בטלפון")
        c.event(JSONObject().put("t", kind).put("key", own).put("text", text))
    }

    const val KEY = "app:"
}

/** One app that is connected now. Its calls come one at a time, in order; whatever may take long goes to another thread. */
internal class AppClient(private val ctx: Context, val uid: Int, val pkg: String, private val app: IBridgeApp) {
    private val b = App.bridge
    private val channels = ConcurrentHashMap<Int, AppChannel>()
    private val running = ConcurrentHashMap<Int, CancelToken>()
    @Volatile private var told = ""
    /** The app's own way to the internet ([way]), and the computer that is told that somebody browses through it. */
    private var proxy: LocalProxy? = null
    private var through: Session? = null

    fun tellState() {
        val s = AppLinks.stateOf(pkg)
        if (s == told) return
        told = s
        runCatching { app.state(s) }
    }

    fun event(o: JSONObject) { app.event(o.toString()) }

    fun closeAll(why: String) {
        running.values.forEach { it.cancel() }
        endProxy()
        // Not here: this may be the thread that reads the connection.
        b.runInBackground { channels.values.forEach { it.close(why) } }
    }

    fun cancel(id: Int) { running[id]?.cancel() }
    fun close(ch: Int) { channels.remove(ch)?.let { c -> b.runInBackground { c.close() } } }

    fun send(ch: Int, json: String?, big: ParcelFileDescriptor?) {
        // Read here, so the messages keep their order.
        val text = if (big != null) ParcelFileDescriptor.AutoCloseInputStream(big).use { String(it.readBytes(), Charsets.UTF_8) } else json
        if (text != null) channels[ch]?.send(text)
    }

    fun request(id: Int, json: String, body: ParcelFileDescriptor?) {
        val stop = CancelToken()
        running[id] = stop
        b.runInBackground {
            var answered = false
            fun answer(o: JSONObject, out: ParcelFileDescriptor? = null) {
                answered = true
                runCatching { app.answer(id, o.toString(), out) }
            }
            try {
                val req = JSONObject(json)
                val me = AppLinks.approved(pkg) ?: throw RemoteException(BridgeException.NOT_APPROVED, "צריך לאשר את האפליקציה בגשר בלוטוס")
                when (req.str("op")) {
                    "background" -> { AppLinks.setBackground(pkg, req.bool("on") == true); answer(OK()) }
                    "notify" -> { notify(me, req); answer(OK()) }
                    "open" -> { openChannel(me, req); answer(OK()) }
                    "file" -> { sendFile(me, req.str("name") ?: "קובץ", body, stop); answer(OK()) }
                    "folders" -> {
                        if (!AppLinks.reachesFolders(me)) need(me, AppAsk.FILES_READ)
                        val s = filesComputer()
                        items(foldersOf(me, s).map { JSONObject().put("n", it.trimEnd('\\').substringAfterLast('\\')).put("p", it).put("d", true) }, ::answer)
                    }
                    "list" -> {
                        need(me, AppAsk.FILES_READ)
                        val s = filesComputer()
                        val found = RemoteFs.list(s, req.str("path") ?: "", chosenFolders(me, s)).items
                        items(found.map { JSONObject().put("n", it.name).put("p", it.path).put("d", it.isDir).put("s", it.size).put("m", it.mtime) }, ::answer)
                    }
                    "read" -> readFile(me, req.str("path") ?: "", stop, ::answer)
                    "write" -> answer(OK().put("path", writeFile(me, req.str("path") ?: "", req.str("name") ?: "קובץ", body, stop)))
                    "fetch" -> fetch(me, req, body, stop, ::answer)
                    "proxy" -> answer(way(me))
                    "proxy-why" -> answer(OK().put("why", synchronized(this) { proxy }?.problem(req.str("host") ?: "") ?: ""))
                    else -> throw RemoteException(BridgeException.UNSUPPORTED, "גשר בלוטוס בטלפון לא מכיר את הבקשה הזו. צריך לעדכן אותו")
                }
            } catch (e: Exception) {
                if (!answered) {
                    val code = (e as? RemoteException)?.code ?: BridgeException.IO
                    answer(JSONObject().put("err", code).put("msg", if (stop.isCancelled) "בוטל" else Heb.of(e)))
                }
            } finally {
                running.remove(id, stop)
                runCatching { body?.close() }
            }
        }
    }

    private fun OK() = JSONObject().put("ok", true)

    private fun need(me: LinkedApp, use: String) {
        if (use !in me.ask.uses) throw RemoteException(BridgeException.DENIED, "האפליקציה לא הצהירה שהיא צריכה את זה ($use)")
    }

    private fun computer() = AppLinks.computer() ?: throw RemoteException(BridgeException.NO_COMPUTER, "אין מחשב מחובר")

    private fun openChannel(me: LinkedApp, req: JSONObject) {
        val ch = req.getInt("ch")
        val svc = req.str("svc") ?: ""
        // Watching a site is a part of what an app that asks sites may do anyway.
        if (svc == "watch") { if (AppAsk.INTERNET !in me.ask.uses) need(me, AppAsk.SITES) } else need(me, AppAsk.SERVICE + svc)
        val s = computer()
        val c = s.apps.open(pkg, me.name, svc, sitesOf(me), onMessage = { text -> message(ch, text) }, onEnd = { why ->
            channels.remove(ch)
            runCatching { app.closed(ch, why) }
        }, background = me.background && AppAsk.BACKGROUND in me.ask.uses)
        channels[ch] = c
        // It ended before it was listed.
        if (!c.open) { channels.remove(ch); throw IOException("החיבור נסגר") }
    }

    private fun sitesOf(me: LinkedApp) = if (AppAsk.SITES in me.ask.uses || me.ask.uses.any { it.startsWith(AppAsk.SERVICE) }) me.ask.sites else emptySet()

    /** On the thread that reads the connection. */
    private fun message(ch: Int, text: String) {
        if (text.length <= MAX_TEXT) { app.message(ch, text, null); return }
        val p = ParcelFileDescriptor.createPipe()
        b.runInBackground { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(p[1]).use { it.write(Crypto.utf8(text)) } } }
        try { app.message(ch, null, p[0]) } finally { p[0].close() }
    }

    private fun fetch(me: LinkedApp, req: JSONObject, body: ParcelFileDescriptor?, stop: CancelToken, answer: (JSONObject, ParcelFileDescriptor?) -> Unit) {
        val inside = req.bool("inside") == true
        need(me, if (inside) AppAsk.SITES else AppAsk.INTERNET)
        val s = computer()
        val ask = JSONObject().put("app", pkg).put("sites", JSONArray(if (inside) me.ask.sites else emptySet<String>()))
        for (k in listOf("url", "method", "headers", "page")) if (req.has(k)) ask.put(k, req.get(k))
        if (inside) ask.put("inside", true)
        if (body != null) {
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(body).use { it.readBytes() }
            if (bytes.size > com.btbridge.link.BridgeLink.MAX_BODY) throw RemoteException("big", "תוכן הבקשה ארוך מדי")
            ask.put("body", Crypto.b64(bytes))
        }
        val p = ParcelFileDescriptor.createPipe()
        val sink = PipeSink(p[1])
        try {
            val head = s.apps.fetch(s.newId(), ask, sink, stop)
            answer(head, p[0])
        } catch (e: Exception) {
            sink.onFail("")
            throw e
        } finally { p[0].close() }
    }

    /**
     * All of the app's internet through the computer, for a browser component inside it: a proxy like the one of the phone's own
     * browser ([FastWeb]), for this app alone. Others on the phone see the port too, and don't have the password.
     */
    private fun way(me: LinkedApp): JSONObject {
        need(me, AppAsk.INTERNET)
        val s = computer()
        if (!s.has("net")) throw RemoteException(BridgeException.UNSUPPORTED, "צריך לעדכן את גשר בלוטוס במחשב")
        val p = synchronized(this) {
            // The approval may have been taken back while this was on its way, and nobody would close it any more.
            if (AppLinks.client(uid) !== this || AppLinks.approved(pkg) == null) throw RemoteException(BridgeException.NOT_APPROVED, "צריך לאשר את האפליקציה בגשר בלוטוס")
            if (through !== s) {
                through?.browsing?.decrementAndGet()
                through = s.also { it.browsing.incrementAndGet() }
            }
            proxy ?: LocalProxy { AppLinks.computer() }.also { proxy = it; it.start() }
        }
        // As in the browser itself (FastBrowser): only an old direct network has to be out of the way first.
        if (b.hotspot.active) b.ensureInternet(s) else b.runInBackground { b.ensureInternet(s) }
        return OK().put("host", LocalProxy.HOST).put("port", p.port).put("user", p.user).put("password", p.password).put("realm", p.realm)
    }

    private fun endProxy() {
        val p = synchronized(this) {
            through?.browsing?.decrementAndGet()
            through = null
            proxy.also { proxy = null }
        }
        // Not here: this may be the main thread.
        if (p != null) b.runInBackground { p.close() }
    }

    // ------------------------------------------------------------------ files, in the folders that the user chose

    private fun filesComputer() = computer().also {
        if (!it.has("files")) throw RemoteException(BridgeException.UNSUPPORTED, "צריך לעדכן את גשר בלוטוס במחשב")
    }

    private fun foldersOf(me: LinkedApp, s: Session) = me.folders.filter { it.fp == s.peerFp }.map { it.path }

    /** The computer checks every path against these, links and ".." included. */
    private fun chosenFolders(me: LinkedApp, s: Session) = foldersOf(me, s).ifEmpty {
        throw RemoteException(BridgeException.DENIED, "עוד לא נבחרה תיקייה במחשב הזה בשביל האפליקציה")
    }

    /** A list may be longer than what one call carries. */
    private fun items(l: List<JSONObject>, answer: (JSONObject, ParcelFileDescriptor?) -> Unit) {
        val text = Crypto.utf8(JSONArray(l).toString())
        val p = ParcelFileDescriptor.createPipe()
        b.runInBackground { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(p[1]).use { it.write(text) } } }
        try { answer(OK(), p[0]) } finally { p[0].close() }
    }

    private fun readFile(me: LinkedApp, path: String, stop: CancelToken, answer: (JSONObject, ParcelFileDescriptor?) -> Unit) {
        need(me, AppAsk.FILES_READ)
        val s = filesComputer()
        val within = chosenFolders(me, s)
        val signal = android.os.CancellationSignal()
        stop.onCancel { signal.cancel() }
        val (f, out) = ComputerReading.open(ctx, b, s, path, within, signal) {
            // The approval, or one of the folders, may be taken back while the app still reads.
            val now = AppLinks.approved(pkg)
            if (now == null || !now.folders.containsAll(within.map { AppFolder(s.peerFp, it) })) throw IOException("הגישה של האפליקציה בוטלה")
            b.sessionFor(s.peerFp) ?: throw IOException("המחשב לא מחובר")
        }
        out.use { answer(OK().put("size", f.size).put("m", f.mtime), it) }
    }

    /** Never in place of a file that is there: when the name is taken the computer chooses another one. Returns the path that it got. */
    private fun writeFile(me: LinkedApp, folder: String, name: String, body: ParcelFileDescriptor?, stop: CancelToken): String {
        need(me, AppAsk.FILES_WRITE)
        val s = filesComputer()
        val within = chosenFolders(me, s)
        val clean = com.btbridge.app.core.FileAsk.plainName(name)
        return send(clean, body, stop, s) { ss, f, t ->
            RemoteFs.upload(ss, { f.inputStream() }, f.length(), System.currentTimeMillis(), RemoteFs.join(ss, folder, clean), t, within = within)
        }
    }

    private fun sendFile(me: LinkedApp, name: String, body: ParcelFileDescriptor?, stop: CancelToken) {
        need(me, AppAsk.FILES)
        val clean = name.replace('/', '_').replace('\\', '_').take(100).ifBlank { "קובץ" }
        send(clean, body, stop, computer()) { ss, f, t ->
            RemoteFs.upload(ss, { f.inputStream() }, f.length(), System.currentTimeMillis(), clean, t, inbox = true)
        }
    }

    /** Takes what the app gave, sends it with [upload] as one of the transfers, and waits. Returns the path on the computer. */
    private fun send(clean: String, body: ParcelFileDescriptor?, stop: CancelToken, s: Session, upload: (Session, File, Transfer) -> Unit): String {
        if (body == null) throw IOException("הקובץ לא התקבל")
        // The app may end before the file is sent: a copy of our own stays until it is, as in "share" (ShareActivity).
        val dir = b.newShareDir()
        var queued = false
        try {
            val f = File(dir, clean)
            ParcelFileDescriptor.AutoCloseInputStream(body).use { i -> f.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
            stop.throwIfCancelled()
            if (f.length() > 5L * 1024 * 1024) b.ensureFastFiles(s)
            val done = com.btbridge.app.core.Promise<Boolean>()
            val t = Transfer(clean, upload = true, s.peerFp) { ss, tr -> upload(ss, f, tr) }
            stop.onCancel { t.cancel.cancel() }
            queued = true
            b.queue(t) { ok ->
                if (ok || t.cancel.isCancelled) dir.deleteRecursively()
                done.complete(ok)
            }
            if (!done.get()) throw IOException(if (t.cancel.isCancelled) "בוטל" else t.status.ifBlank { "הקובץ לא נשלח" })
            return t.resultPath ?: clean
        } finally { if (!queued) dir.deleteRecursively() }
    }

    private fun notify(me: LinkedApp, req: JSONObject) {
        need(me, AppAsk.NOTIFY)
        // The computer gets all of the phone's notifications anyway, this one among them, and leaves out one of the two copies.
        val also = req.bool("posted") == true && b.store.forwardNotifications && BridgeNotifications.isEnabled(ctx)
        computer().sendEvent(JSONObject().put("ev", "notif").put("own", true).put("also", also).put("app", me.name)
            .put("title", req.str("title") ?: "").put("text", (req.str("text") ?: "").take(2000))
            .put("key", AppLinks.KEY + pkg + ":" + (req.str("key") ?: "")).put("reply", req.bool("reply") == true))
    }

    private companion object {
        /** A longer text goes through a pipe: Android limits what one call may carry. */
        const val MAX_TEXT = 60_000
    }
}

/**
 * The body of an answer, on its way to an app that reads it from the other end. It comes on the thread that reads the connection
 * to the computer, so an app that reads slowly gets some room, and one that doesn't read at all loses the answer.
 */
private class PipeSink(private val out: ParcelFileDescriptor) : StreamSink {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val waiting = AtomicLong()
    @Volatile private var broken = false
    @Volatile private var why: String? = null

    init { Thread(::write, "app-body").apply { isDaemon = true }.start() }

    override fun onData(buf: ByteArray, off: Int, len: Int) {
        val until = System.currentTimeMillis() + 5000
        while (waiting.get() > MOST && !broken) {
            if (System.currentTimeMillis() > until) throw IOException("האפליקציה לא קוראת את התשובה")
            Thread.sleep(20)
        }
        if (broken) throw IOException("האפליקציה הפסיקה לקרוא את התשובה")
        waiting.addAndGet(len.toLong())
        queue.put(buf.copyOfRange(off, off + len))
    }

    override fun onEnd(end: JSONObject) { queue.put(END) }
    override fun onFail(why: String) { this.why = why.ifEmpty { "בוטל" }; queue.put(END) }

    private fun write() {
        try {
            java.io.FileOutputStream(out.fileDescriptor).let { o ->
                while (true) {
                    val d = queue.take()
                    if (d === END) break
                    AnswerBody.write(o, d)
                    waiting.addAndGet(-d.size.toLong())
                }
                // The app gets an error, and not only an end, when the answer breaks in the middle.
                AnswerBody.end(o, why)
            }
        } catch (e: IOException) { broken = true }
        runCatching { out.close() }
    }

    private companion object {
        const val MOST = 8L * 1024 * 1024
        val END = ByteArray(0)
    }
}

/** Where other apps connect (com.btbridge.link, the library in the "link" folder). Android itself says which app is calling. */
class AppLinkService : Service() {
    override fun onCreate() {
        super.onCreate()
        // An app may be what wakes the bridge up. Android doesn't always let the permanent service start from here.
        runCatching { BridgeService.start(this) }
        App.bridge.start()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val binder = object : IBridge.Stub() {
        private fun me() = AppLinks.client(Binder.getCallingUid())

        override fun hello(version: Int, app: IBridgeApp): String {
            val uid = Binder.getCallingUid()
            return AppLinks.hello(uid, app)
        }

        override fun request(id: Int, json: String, body: ParcelFileDescriptor?) { me()?.request(id, json, body) ?: body?.close() }
        override fun cancel(id: Int) { me()?.cancel(id) }
        override fun send(channel: Int, json: String?, big: ParcelFileDescriptor?) { runCatching { me()?.send(channel, json, big) } }
        override fun close(channel: Int) { me()?.close(channel) }
        override fun bye() { me()?.let { AppLinks.bye(it) } }
    }
}
