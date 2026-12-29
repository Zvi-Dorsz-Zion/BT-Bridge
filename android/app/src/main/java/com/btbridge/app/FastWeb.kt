package com.btbridge.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.FileService
import com.btbridge.app.core.LocalProxy
import com.btbridge.app.core.Log
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.WebAddress
import java.io.File
import java.io.IOException
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The fast way to browse: the page is drawn by this phone, and only its data comes through the computer
 * (PROTOCOL.md section 11). Android's own browser component does the drawing; everything it asks for goes through a proxy
 * inside this app, so nothing goes out over the phone's own connection. The screen itself is in FastBrowser.kt.
 */
object FastWeb {
    /** The component can also draw live copies (LiveWeb.kt). The one of Android 4.4 is a part of the system, and never gets newer. */
    val copies: Boolean get() = !OldAndroid.here

    /** The component on this phone can use a proxy of the app (from version 72 of it). */
    val supported: Boolean by lazy { copies && runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false) }

    fun offered(s: Session) = s.has("net") && supported

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var proxy: LocalProxy? = null
    private var computer = ""
    /** The open screen, and downloads that go on after it was closed. */
    private var users = 0

    /**
     * Sends everything the component asks for to the computer [fp]. Blocking. Whoever calls this calls [leave] once.
     * After the last one left, the setting stays and leads nowhere: better no connection than one around the computer.
     */
    @Synchronized
    fun use(fp: String): LocalProxy {
        proxy?.let { if (computer == fp) { users++; return it } else it.close() }
        proxy = null
        users = 0
        val p = LocalProxy { App.bridge.sessionFor(fp) }
        val done = CountDownLatch(1)
        var error: Throwable? = null
        main.post {
            try {
                // Without the last call, addresses of the phone itself would go around the proxy.
                val c = ProxyConfig.Builder().addProxyRule("http://${LocalProxy.HOST}:${p.port}").removeImplicitRules().build()
                ProxyController.getInstance().setProxyOverride(c, { it.run() }) { done.countDown() }
            } catch (e: Throwable) { error = e; done.countDown() }
        }
        if (!done.await(15, TimeUnit.SECONDS) || error != null) {
            p.close()
            Log.w("fast browser: proxy not set: $error")
            throw IOException("רכיב הדפדפן של הטלפון לא קיבל את ההגדרה. אפשר להשתמש בדפדפן שבמחשב.")
        }
        p.start()
        // For downloads, which the component leaves to us. Answers nobody but this proxy.
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? =
                proxy?.takeIf { requestorType == RequestorType.PROXY && requestingPrompt == it.realm }?.let { PasswordAuthentication(it.user, it.password.toCharArray()) }
        })
        proxy = p
        computer = fp
        users = 1
        return p
    }

    /** Not on the main thread: [use] may be waiting for it at that moment. */
    @Synchronized
    fun leave(p: LocalProxy) {
        if (proxy !== p || --users > 0) return
        proxy = null
        p.close()
    }

    /** This is still the way that everything goes. Another computer may have taken its place. */
    fun holds(p: LocalProxy?) = p != null && proxy === p

    // ------------------------------------------------------------------ how sites see it

    /** The component's version, which sites are told too. */
    private fun version(ctx: Context) = Regex("Chrome/(\\d+)").find(runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrDefault(""))?.groupValues?.get(1) ?: "120"

    /** As a computer, so that sites don't push their apps; or as a phone, for a site that the user chose it for. */
    fun identify(w: WebView, phone: Boolean) {
        val v = version(w.context)
        w.settings.userAgentString = "Mozilla/5.0 (${if (phone) "Linux; Android 10; K" else "Windows NT 10.0; Win64; x64"}) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$v.0.0.0 ${if (phone) "Mobile " else ""}Safari/537.36"
        // The newer, separate form of the same.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) runCatching {
            fun brand(name: String, n: String) = UserAgentMetadata.BrandVersion.Builder().setBrand(name).setMajorVersion(n).setFullVersion("$n.0.0.0").build()
            WebSettingsCompat.setUserAgentMetadata(w.settings, UserAgentMetadata.Builder()
                .setBrandVersionList(listOf(brand("Chromium", v), brand("Google Chrome", v), brand("Not_A Brand", "24"))).setFullVersion("$v.0.0.0")
                .setPlatform(if (phone) "Android" else "Windows").setPlatformVersion(if (phone) "10.0.0" else "15.0.0")
                .setArchitecture(if (phone) "" else "x86").setBitness(if (phone) UserAgentMetadata.BITNESS_DEFAULT else 64).setModel("").setMobile(phone).build())
        }.onFailure { Log.w("fast browser: ${it.message}") }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun prepare(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // As in the picture: every page gets the phone's width, and not what a site for computers asks for, which is tiny here.
            useWideViewPort = false
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            // As browsers do: pictures of a safe page may come without encryption, scripts may not.
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // A page has no business in this phone's files.
            allowFileAccess = false
            allowContentAccess = false
        }
        // On a narrower phone 320, the least that sites are made for.
        val dm = w.resources.displayMetrics
        val narrow = minOf(dm.widthPixels, dm.heightPixels)
        if (narrow / dm.density < 320) w.setInitialScale(narrow * 100 / 320)
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(w, true) }
    }

    // ------------------------------------------------------------------ files

    /** Brings a file that a page offers, through the computer, to the phone's downloads. It shows with the other transfers. */
    fun download(fp: String, url: String, disposition: String?, mime: String?, agent: String, page: String): String {
        val name = WebAddress.fileName(url, disposition, mime) { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        App.bridge.queue(Transfer(name, upload = false, peerFp = fp) { _, t -> fetch(t, fp, url, agent, page) }.also { App.bridge.browserDownloads.show(it) })
        return name
    }

    private fun fetch(t: Transfer, fp: String, url: String, agent: String, page: String) {
        val p = use(fp)
        var c: HttpURLConnection? = null
        val dir = App.bridge.store.downloadDir.apply { mkdirs() }
        val part = File.createTempFile("web", ".btpart", dir)
        try {
            c = open(p, url, agent, page)
            t.setDone(0)
            t.total = c.getHeaderField("Content-Length")?.toLongOrNull() ?: 0
            val conn = c
            // A read that waits for the site doesn't see the flag by itself.
            t.cancel.onCancel { conn.disconnect() }
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                conn.inputStream.use { input ->
                    while (true) {
                        t.cancel.throwIfCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        t.add(n)
                    }
                }
            }
            if (t.total > 0 && part.length() != t.total) throw IOException("הקובץ לא הגיע שלם")
            val to = FileService.uniqueFile(File(dir, t.name))
            if (!part.renameTo(to)) throw IOException("הקובץ לא נשמר")
            t.resultPath = to.path
            App.bridge.mediaScan(listOf(to))
        } finally {
            runCatching { c?.disconnect() }
            part.delete()
            leave(p)
        }
    }

    /** The answer with the file itself. The site gets the same cookies as from the page, and only its own. */
    private fun open(p: LocalProxy, url: String, agent: String, page: String): HttpURLConnection {
        var at = url
        repeat(10) {
            if (!BrowserPages.isWeb(at)) throw IOException("כתובת הקובץ לא תקינה")
            val c = URL(at).openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(LocalProxy.HOST, p.port))) as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 40_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept-Encoding", "identity") // so the length is the file's
            CookieManager.getInstance().getCookie(at)?.let { c.setRequestProperty("Cookie", it) }
            // Not from a safe page to an address without encryption, as browsers do.
            if (BrowserPages.isWeb(page) && !(page.startsWith("https", true) && !at.startsWith("https", true)))
                c.setRequestProperty("Referer", if (WebAddress.host(page) == WebAddress.host(at)) page.substringBefore('#') else page.split('/').take(3).joinToString("/") + "/")
            val code = try { c.responseCode } catch (e: IOException) { throw IOException(p.problem(WebAddress.host(at)) ?: "האתר לא ענה", e) }
            if (code in 200..299) return c
            val next = c.getHeaderField("Location")
            c.disconnect()
            if (code !in 301..308 || next == null) throw IOException("האתר לא נתן את הקובץ ($code)")
            at = URL(URL(at), next).toString()
        }
        throw IOException("האתר לא נתן את הקובץ")
    }
}

/** Tells when the finger pulls the page down from its top. A list or a map inside the page that uses the movement itself doesn't count. */
class PullWebView(ctx: Context) : WebView(ctx) {
    /** How far (pixels), and whether the finger was just lifted there. */
    var onPull: ((Float, Boolean) -> Unit)? = null
    private var startY = 0f
    private var fromTop = false
    private var pulling = false

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        // The page has nothing left to scroll that way, and didn't take the movement.
        if (fromTop && clampedY && scrollY == 0) pulling = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startY = e.y; fromTop = scrollY == 0; pulling = false }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { fromTop = false; if (pulling) onPull?.invoke(0f, false); pulling = false }
            MotionEvent.ACTION_MOVE -> if (pulling) onPull?.invoke(maxOf(0f, e.y - startY), false)
            MotionEvent.ACTION_UP -> { if (pulling) onPull?.invoke(maxOf(0f, e.y - startY), true); pulling = false }
        }
        return super.onTouchEvent(e)
    }
}
