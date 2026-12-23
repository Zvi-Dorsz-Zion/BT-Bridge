package com.btbridge.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.btbridge.app.core.LiveAnswer
import com.btbridge.app.core.LiveClient
import com.btbridge.app.core.LiveResult
import com.btbridge.app.core.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Draws a live copy of a page that runs on the computer (PROTOCOL.md section 7, "live") with Android's browser component.
 * It only ever opens one page, our own (assets/live), which draws what [LiveClient] brings. The page of the site is inside
 * it in a frame that can't run any code, nothing here goes out to the network, and every file comes from the computer.
 *
 * Create, [attach] and [close] it on the main thread. Depends on nothing else in the app, so that it can be tried alone.
 *
 * @param say what the finger did, for the computer: an input event of this type ("node-tap", "node-scroll" or "live").
 *   Called on a thread of its own, in order.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class LiveWeb(ctx: Context, private val say: (type: String, extra: JSONObject) -> Unit) :
    // Light, whatever the phone is set to: otherwise sites would be drawn with their dark colors, which the computer didn't show.
    WebView(ContextThemeWrapper(ctx, android.R.style.Theme_Material_Light_NoActionBar)) {

    /** A whole page is on the screen, from the message of this number. On the main thread, like all of these. */
    var onDrawn: ((Long) -> Unit)? = null
    /** The finger pulls the page down from its top: how far (pixels), and whether it was just lifted there. */
    var onPull: ((Float, Boolean) -> Unit)? = null
    /** Two fingers enlarged the page, or it is back at its normal size. */
    var onZoom: ((Boolean) -> Unit)? = null
    /** The component ended (the phone was short of memory). This one is of no use any more; pictures were asked for instead. */
    var onGone: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    /** Sending may wait for the link, and the page must not wait with it. */
    private val out = Executors.newSingleThreadExecutor { r -> Thread(r, "live-web").apply { isDaemon = true } }
    @Volatile private var live: LiveClient? = null
    @Volatile private var gone = false
    /** The newest message that was handed over to be drawn. */
    @Volatile private var taken = 0L
    /** This one's mark in the addresses of our page, because another one may still be closing. */
    private val mark = "${System.nanoTime()}${next.incrementAndGet()}"
    /** Files that worker.js will fetch now, by its number for them. The newest ones: a page that is gone doesn't fetch its files. */
    private val here = object : LinkedHashMap<String, LiveResult>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, LiveResult>) = size > 200
    }
    /** Whether this component can draw copies. Null: not known yet. */
    private var able: Boolean? = null
    private var waiting: ((Boolean) -> Unit)? = null

    init {
        settings.apply {
            javaScriptEnabled = true
            // Only what comes through [answer]. A WebSocket goes around this, so the page itself forbids those (connect-src).
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            // It would ask about the addresses of the site's files over the phone's own connection. The computer's browser checks them.
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
            // The phone's own enlarging of text breaks the lines elsewhere than on the computer.
            textZoom = 100
            // Pictures without encryption in a page of ours that is "https". All of them come from us anyway.
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            // With two fingers. How much is in page.html; the buttons of old phones aren't shown.
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        // The keyboard belongs to RemoteKeyView. If a tap here took the focus from it, typing would stop.
        isFocusable = false
        isFocusableInTouchMode = false
        setBackgroundColor(Color.WHITE)
        addJavascriptInterface(Page(), "app")
        webViewClient = Client()
        // Films don't play in the copy. Without this the component draws a large "play" sign in the place of each.
        webChromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        open[mark] = this
        serveWorker()
        loadUrl("$HOME?$mark")
    }

    /** Runs [f] once it is known whether this component is new enough to draw copies. Never, if it can't even open our page. */
    fun whenReady(f: (Boolean) -> Unit) {
        val a = able
        if (a != null) f(a) else waiting = f
    }

    /** Draws what [l] brings from now on. Before the stream opens. */
    fun attach(l: LiveClient) {
        live = l
        l.onEvents = { seq, start, json ->
            taken = seq
            // Handed over as it is: it was made by the computer's program, and is a list of values.
            val js = try { "phone.add($seq,$start,${String(json, Charsets.UTF_8)}).then(()=>app.drawn($seq))" } catch (e: OutOfMemoryError) { null }
            if (js != null) main.post { if (gone) l.drawn(seq) else evaluateJavascript(js, null) }
            else {
                Log.w("live: no memory for the page")
                picture()
                l.drawn(seq)
            }
        }
    }

    /** Pictures instead of the copy, from now on. */
    private fun picture() = later { say("live", JSONObject().put("on", false)) }

    /** Back from what two fingers enlarged. */
    fun normalSize() { if (!gone) zoomBy(.02f) } // it stops at the least that page.html allows. (.01f is refused: as a float it is a little less than .01)

    /** A small copy of what is on the screen, [width] pixels wide. */
    fun small(width: Int): Bitmap? {
        if (gone || this.width <= 0 || height <= 0) return null
        return runCatching {
            val k = width.toFloat() / this.width
            Bitmap.createBitmap(width, maxOf(1, (height * k).toInt()), Bitmap.Config.RGB_565).also { b -> Canvas(b).apply { scale(k, k) }.let { draw(it) } }
        }.getOrNull()
    }

    fun close() {
        if (!end()) return
        stopLoading()
        leave()
    }

    /** Not right now: it may be on the screen, or in the middle of telling us something. */
    private fun leave() { main.post { (parent as? ViewGroup)?.removeView(this); destroy() } }

    /** False: it ended before. */
    private fun end(): Boolean {
        if (gone) return false
        gone = true
        open.remove(mark)
        synchronized(here) { here.clear() }
        onDrawn = null
        onPull = null
        onZoom = null
        waiting = null
        out.shutdown()
        return true
    }

    private fun later(f: () -> Unit) {
        try { out.execute { runCatching(f).onFailure { Log.w("live page: ${it.message}") } } } catch (_: RejectedExecutionException) {} // closed
    }


    /** What our page calls. On a thread of the component, which the page waits for. */
    private inner class Page {
        @JavascriptInterface
        fun ready(can: Boolean) {
            main.post {
                if (gone || able != null) return@post
                able = can
                // Before anything is drawn: letters as wide as the computer's.
                if (can) evaluateJavascript("window.EXTRA_RULES=${JSONArray(rules())}", null)
                waiting?.let { waiting = null; it(can) }
            }
        }

        @JavascriptInterface
        fun drawn(seq: Long) = later { live?.drawn(seq) }

        @JavascriptInterface
        fun toPc(text: String) {
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (val t = o.optString("t")) {
                "node-tap", "node-scroll", "live" -> { o.remove("t"); later { say(t, o) } }
                "image" -> later { order(o.getString("at"), o.getString("url"), o.getInt("w")) }
                "want" -> later { want(o.getString("id"), o.getString("url")) }
                "shown" -> { val seq = o.getLong("d"); main.post { onDrawn?.invoke(seq) } }
                "zoom" -> { val on = o.getBoolean("on"); main.post { onZoom?.invoke(on) } }
                "pull" -> main.post { mayPull = true } // about the finger that is on the screen now: not behind what is being sent
            }
        }
    }

    /** Brings a picture before the component asks for it, so that it doesn't hold one of its few threads meanwhile. */
    private fun order(at: String, url: String, w: Int) {
        // The same width as LiveClient.answer finds in the address.
        val f = live?.file(url, ceil(w * density.toDouble()).toInt()) ?: return
        f.whenDone { r -> main.post { if (!gone) evaluateJavascript("phone.ready(${JSONObject.quote(at)},${r.status == 200})", null) } }
    }

    /** worker.js waits for this file. It is told when it is here, and then asks for it by its number. */
    private fun want(id: String, url: String) {
        val f = live?.file(url) ?: return
        f.whenDone { r ->
            val ok = r.status == 200 && !gone
            if (ok) synchronized(here) { here[id] = r }
            main.post { if (!gone) evaluateJavascript("phone.got(${JSONObject.quote(id)},$ok)", null) }
        }
    }

    private fun take(id: String): WebResourceResponse {
        val r = synchronized(here) { here.remove(id) }
        val l = live
        return if (r == null || l == null) none() else response(l.answer(r))
    }

    private fun rules(): List<String> = try {
        asset("fonts.css").bufferedReader().useLines { l -> l.filter { it.startsWith("@font-face") }.toList() }
    } catch (e: IOException) { emptyList() }

    private fun asset(name: String): InputStream = asset(context, name)

    private inner class Client : WebViewClient() {
        /** Our page stays. */
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true

        /** Never null: that would mean "from the network". On threads of the component. */
        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse {
            val url = r.url.toString()
            return try { ours(url) ?: theirs(url, r) } catch (e: Exception) {
                Log.w("live file: ${e.message}")
                none()
            }
        }

        override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
            Log.w("live: the browser component ended")
            picture()
            val l = live
            val f = onGone
            // What it was still drawing is dealt with too, or the computer would wait for it.
            if (l != null && taken > 0) later { l.drawn(taken) }
            if (end()) {
                f?.invoke()
                leave()
            }
            return true // without this the whole app would end
        }
    }

    /** The files of our own page. Null: it is one of the site's. */
    private fun ours(url: String): WebResourceResponse? {
        if (!url.startsWith(HOME)) return null
        val name = url.substring(HOME.length).substringBefore('?')
        return when {
            name.isEmpty() -> file("text/html", "page.html")
            // What the library writes the page of the site into. The sandbox already forbids its code; this forbids it again.
            name == "frame" -> WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Content-Security-Policy" to "script-src 'none'; connect-src 'none'; worker-src 'none'"), ByteArrayInputStream("<!doctype html>".toByteArray()))
            name == "replay.js" || name == "phone.js" -> file("text/javascript", name)
            FONT.matches(name) -> file("font/ttf", "fonts/" + name.substring(2), "Cache-Control" to "max-age=31536000")
            // Made up by the computer: a style, or a picture, that was written inside the page. Or a picture and its size, by phone.js.
            name.startsWith("c/") || name.startsWith("d/") || name.startsWith("i/") -> null
            else -> none()
        }
    }

    private fun file(mime: String, name: String, vararg more: Pair<String, String>) = file(context, mime, name, *more)

    private fun theirs(url: String, r: WebResourceRequest): WebResourceResponse {
        val l = live
        if (l == null || r.isForMainFrame) return none()
        return response(l.answer(url, r.requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value ?: "", density))
    }

    // ------------------------------------------------------------------ pulling down to refresh

    /** The page said that nothing under this finger can scroll up any more. */
    private var mayPull = false
    private var pulling = false
    private var sideways = false
    private var startX = 0f
    private var startY = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dy = e.y - startY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = e.x; startY = e.y; mayPull = false; pulling = false; sideways = false }
            MotionEvent.ACTION_MOVE -> {
                if (!pulling && !sideways && abs(e.x - startX) > maxOf(slop.toFloat(), abs(dy))) sideways = true
                if (mayPull && !sideways && dy > slop) pulling = true
                if (pulling) onPull?.invoke(maxOf(0f, dy), false)
            }
            MotionEvent.ACTION_UP -> { if (pulling) onPull?.invoke(maxOf(0f, dy), true); pulling = false; mayPull = false }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { if (pulling) onPull?.invoke(0f, false); pulling = false; mayPull = false; sideways = true }
        }
        return super.onTouchEvent(e)
    }

    companion object {
        /** An address that leads nowhere. Everything under it is answered here. */
        private const val HOME = "https://btb.local/"
        private val FONT = Regex("""f/[A-Za-z-]+\.ttf""")
        /** The frame with the page of the site may use what we give it. */
        private val OPEN = "Access-Control-Allow-Origin" to "*"

        private val next = AtomicInteger()
        private val open = ConcurrentHashMap<String, LiveWeb>()

        private fun asset(ctx: Context, name: String): InputStream = ctx.assets.open("live/$name")

        private fun file(ctx: Context, mime: String, name: String, vararg more: Pair<String, String>) =
            WebResourceResponse(mime, if (mime.startsWith("text/")) "utf-8" else null, 200, "OK", mapOf(OPEN, *more), asset(ctx, name))

        private fun response(a: LiveAnswer) = WebResourceResponse(a.mime, a.charset, a.status, if (a.status == 200) "OK" else "Not Found", mapOf(OPEN), a.body)

        private fun none() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", mapOf(OPEN), ByteArrayInputStream(ByteArray(0)))
    }

    /**
     * What worker.js asks for: itself, and files that are here already. There is one such setting for all of the app, so what
     * the pages of the fast way (FastWeb.kt) ask for goes on as if it wasn't there.
     */
    private fun serveWorker() {
        if (Build.VERSION.SDK_INT < 24) return // a component that is new enough doesn't exist there
        val app = context.applicationContext
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest): WebResourceResponse? {
                val url = r.url.toString()
                if (!url.startsWith(HOME)) return null
                val name = url.substring(HOME.length)
                return try {
                    if (name == "worker.js") file(app, "text/javascript", name)
                    else if (name.startsWith("x/")) name.split('/').let { open[it[1]]?.take(it[2]) } ?: none()
                    else none()
                } catch (e: Exception) { Log.w("live file: ${e.message}"); none() }
            }
        })
    }
}
