package com.btbridge.app

import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.Found
import com.btbridge.app.core.Heb
import com.btbridge.app.core.LocalProxy
import com.btbridge.app.core.PageState
import com.btbridge.app.core.Session
import com.btbridge.app.core.Visit
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Why a page isn't shown. [certificate]: the phone doesn't trust the one who signed the site (a filter it doesn't know). */
internal class Problem(val url: String, val text: String, val certificate: Boolean = false)

/** A site that asks for a name and a password by itself, before its page. */
internal class SiteLogin(val host: String, val handler: HttpAuthHandler)

/** [beside]: the tab of the computer's browser from which it was opened. [opener]: the page whose link opened it. */
internal class FastTab(val id: String, view: PullWebView, val child: Boolean, val beside: String? = null, val opener: String = "") {
    /** Another one takes its place when the page has to begin again ([FastPages.wake]). */
    var view by mutableStateOf(view)
    /** The component is closed, and only the address, the name and the picture are left. */
    var asleep by mutableStateOf(false)
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var loading by mutableStateOf(false)
    var back by mutableStateOf(false)
    var forward by mutableStateOf(false)
    var problem by mutableStateOf<Problem?>(null)
    var found by mutableStateOf<Found?>(null)
    var finding = ""
    /** The page asks for a password. */
    var password by mutableStateOf(false)
    /** Its site is asked for as a phone now. */
    var mobile by mutableStateOf(false)
    /** The last page that was asked for, also when it didn't open. */
    var asked = ""
    /** The last address that went into the history. The same page again (refreshed, or after the tab slept) isn't another visit. */
    var noted = ""
    var logins = 0

    val name: String get() = if (problem != null) "הדף לא נפתח" else title
    val page: PageState get() = PageState(back, forward, loading, if (problem != null) "neutral" else if (url.startsWith("https", true)) "secure" else "", mobile)
}

/** How far (dp) the finger pulls the page down to refresh it, as in the picture. */
internal const val FAST_PULL_DP = 110

/**
 * The tabs of the phone's own browser for the computer [fp], with the components that draw them. They belong to [sides], and not to the
 * screen (FastBrowser.kt): the screen comes and goes, and the pages stay as they were. On the main thread.
 */
internal class FastPages(private val fp: String, private val sides: Browsers, first: Context) {
    private val b = App.bridge
    private val app = first.applicationContext
    /** The screen while there is one, and otherwise the app: a page must not hold on to a screen that is gone. */
    private val ctx = MutableContextWrapper(app)
    private val density = first.resources.displayMetrics.density

    val tabs = mutableStateListOf<FastTab>()
    var shown by mutableStateOf<FastTab?>(null)
    var proxy by mutableStateOf<LocalProxy?>(null)
        private set
    /** Why nothing opened at all. */
    var failed by mutableStateOf<String?>(null)
        private set
    var pulled by mutableFloatStateOf(0f)
    var refreshing by mutableStateOf(false)
    var login by mutableStateOf<SiteLogin?>(null)
    /** A page opened safely, so the phone does know who signs the computer's internet, whatever is wrong with one site. */
    var signed by mutableStateOf(false)
        private set
    /** A video over the whole screen, and how the page is told that it ended. */
    var full by mutableStateOf<Pair<View, WebChromeClient.CustomViewCallback>?>(null)

    /** Null while the computer isn't connected. */
    private val session: Session? get() = b.sessionFor(fp)
    /** All of the browser closes. */
    var onClose: () -> Unit = {}
    private var attached = false
    private var pick: ((Intent) -> Unit)? = null
    /** A page is waiting for files that the user picks. */
    private var files: ValueCallback<Array<Uri>>? = null

    /** A screen shows them from now on. [picker]: opens Android's picker of files, whose answer goes to [picked]. */
    fun attach(screen: Context, picker: (Intent) -> Unit) {
        ctx.baseContext = screen
        attached = true
        pick = picker
    }

    fun picked(all: Array<Uri>?) {
        files?.onReceiveValue(all)
        files = null
    }

    /** The screen closed. The pages stay, and rest. */
    fun rest() {
        attached = false
        pick = null
        onClose = {}
        picked(null)
        login?.handler?.cancel()
        login = null
        full?.second?.onCustomViewHidden()
        full = null
        pulled = 0f
        refreshing = false
        for (t in tabs) if (!t.asleep) {
            (t.view.parent as? ViewGroup)?.removeView(t.view)
            // Nobody sees how to stop it.
            t.view.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(e){e.pause()})", null)
            t.view.onPause()
        }
        ctx.baseContext = app
        runCatching { CookieManager.getInstance().flush() }
    }

    /** All of them close. */
    fun end() {
        for (t in tabs.toList()) closeTab(t, replace = false)
        runCatching { CookieManager.getInstance().flush() }
        proxy?.let { p -> b.runInBackground { FastWeb.leave(p) } }
        proxy = null
    }

    /** The phone is short of memory: all but the page that is seen now. */
    fun sleep() {
        for (t in tabs) {
            if (t.asleep || attached && sides.phoneShown && t === shown) continue
            t.asleep = true
            t.loading = false
            (t.view.parent as? ViewGroup)?.removeView(t.view)
            t.view.stopLoading()
            t.view.destroy()
        }
    }

    /** It is looked at again: its page is loaded anew. */
    fun wake(t: FastTab) {
        if (!t.asleep) return
        fresh(t)
        if (t.problem == null) go(t, t.url.ifEmpty { t.asked }.ifEmpty { WebAddress.HOME })
    }

    private fun fresh(t: FastTab) {
        t.view = PullWebView(ctx)
        t.asleep = false
        t.back = false
        t.forward = false
        dress(t)
    }

    private val starting = Mutex()

    /** Opens the way through the computer, if it isn't open, and the first page, if there is none. */
    suspend fun start(): Unit = starting.withLock<Unit> {
        if (FastWeb.holds(proxy)) return@withLock
        val on = session
        if (on == null) { if (tabs.isEmpty()) leave(); return@withLock }
        KeptTabs.onlyPhoneOf(fp)
        try {
            var opened: LocalProxy? = null
            try {
                withContext(Dispatchers.IO) {
                    on.request(JSONObject().put("op", "net"), timeoutSec = 20)
                    // Only an old direct network has to be out of the way first. A faster link may also come later.
                    if (b.hotspot.active) b.ensureInternet(on) else b.runInBackground { b.ensureInternet(on) }
                    opened = FastWeb.use(fp)
                }
            } catch (e: CancellationException) {
                // The screen was closed meanwhile.
                opened?.let { p -> b.runInBackground { FastWeb.leave(p) } }
                throw e
            }
            proxy = opened
            failed = null
            if (tabs.isNotEmpty()) return@withLock
            // A link from another app takes the place of the first page.
            val link = Links.pending.value?.takeIf { sides.phoneShown && it.fp == fp && !it.there && Links.pending.compareAndSet(it, null) }
            link?.let { sides.opening(it, sides.phone) }
            newTab(link?.url ?: sides.phoneStart ?: WebAddress.HOME, beside = sides.phoneBeside.takeIf { link == null })
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = Heb.of(e) }
    }

    private fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    /** Goes to an address, as a computer or as a phone, by what was chosen for its site. */
    fun go(t: FastTab, url: String) {
        if (t.asleep) fresh(t)
        val phone = b.store.isMobileSite(WebAddress.siteOf(url))
        if (phone != t.mobile) { t.mobile = phone; FastWeb.identify(t.view, phone) }
        t.problem = null
        t.asked = url
        t.view.loadUrl(url)
    }

    /** Nothing is left here: the computer's tabs are seen, if there are any. */
    fun leave() {
        if (sides.endPhone()) return
        if (attached) onClose() else KeptTabs.drop(fp, sides)
    }

    /** The same page in the computer's browser, with its sign-ins. [always]: this way can't work here (the certificate). */
    fun toComputer(url: String?, always: Boolean = false) {
        if (always) {
            b.store.fastBroken = true
            if (b.store.browserWay == BrowserWay.FAST) b.store.browserWay = BrowserWay.LIVE
        }
        sides.openComputer(url)
    }

    /** The same, by the user's own choice: from now on this site opens there by itself. [told]: the button said so. */
    fun moveToComputer(url: String, told: Boolean = false) {
        b.store.siteMoved(WebAddress.siteOf(url), toComputer = true, told = told)
        toComputer(url.ifEmpty { null })
    }

    /**
     * Opens a page of a site that is better in the computer's browser there, and then this tab stays where it is.
     * Not from a page of the same site: whoever has it open here chose that.
     */
    fun opensThere(t: FastTab, url: String): Boolean {
        if (session?.has("browser") != true || !b.store.siteRules.there(url)) return false
        val at = t.url.ifEmpty { t.asked }.ifEmpty { t.opener }
        if (WebAddress.siteOf(at) == WebAddress.siteOf(url)) return false
        if (WebAddress.isGoogleAccount(url) && (WebAddress.isGoogleAccount(at) || WebAddress.isGoogleSignIn(at))) return false
        Toast.makeText(ctx, "האתר נפתח בדפדפן שבמחשב, " + whyThisWay(url), Toast.LENGTH_SHORT).show()
        toComputer(url)
        return true
    }

    fun closeTab(t: FastTab, replace: Boolean = true) {
        val at = tabs.indexOf(t)
        if (at < 0) return
        tabs.removeAt(at)
        if (BrowserPages.isWeb(t.url) && t.problem == null) b.closedPages.run {
            removeAll { it.url == t.url }
            addFirst(Visit(t.url, t.title, System.currentTimeMillis()))
            if (size > 25) removeLast()
        }
        sides.phone.pictures.remove(t.id)
        // The screen tells this too, but it may not be there.
        sides.phone.tabs = sides.phone.tabs.filter { it.id != t.id }
        if (login?.handler != null && shown === t) { login?.handler?.cancel(); login = null }
        // The one that opened it stands before it.
        if (shown === t) shown = tabs.getOrNull(maxOf(0, at - 1))
        if (!t.asleep) {
            t.asleep = true
            val w = t.view
            (w.parent as? ViewGroup)?.removeView(w)
            w.stopLoading()
            // Not right now: the page itself may be the one that asked to close, and is still in the middle of it.
            Handler(Looper.getMainLooper()).post { w.destroy() }
        }
        if (replace && tabs.isEmpty()) leave()
    }

    /** A page led out of the web: to the phone's dialer or mail, only by the user's own tap. Never opens an app of the page's choice. */
    fun outside(t: FastTab, url: String, tapped: Boolean) {
        val action = when (url.substringBefore(':').lowercase()) {
            "tel" -> Intent.ACTION_DIAL
            "mailto", "sms", "smsto" -> Intent.ACTION_SENDTO
            "geo", "market" -> Intent.ACTION_VIEW
            "intent" -> {
                val web = runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()
                if (web != null && BrowserPages.isWeb(web)) go(t, web) else if (tapped) toast("הקישור הזה פותח אפליקציה, והוא לא נפתח מכאן")
                return
            }
            else -> { if (tapped) toast("הקישור הזה לא נפתח בדפדפן"); return }
        }
        if (tapped) runCatching { ctx.startActivity(Intent(action, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast("אין בטלפון אפליקציה שפותחת את הקישור הזה") }
    }

    fun newTab(url: String?, from: FastTab? = null, beside: String? = from?.beside): FastTab {
        val t = FastTab(java.util.UUID.randomUUID().toString(), PullWebView(ctx), from != null, beside, from?.url ?: "")
        dress(t)
        tabs.add(if (from == null) tabs.size else minOf(tabs.indexOf(from) + 1, tabs.size).coerceAtLeast(0), t)
        shown = t
        if (url != null) go(t, url)
        return t
    }

    /** All that this browser is told by the component of a tab. */
    private fun dress(t: FastTab) {
        val w = t.view
        t.mobile = false
        FastWeb.prepare(w)
        FastWeb.identify(w, false)
        w.onPull = { px, up ->
            if (up && px >= FAST_PULL_DP * density && !refreshing) { refreshing = true; t.problem = null; w.reload() }
            pulled = if (up || refreshing) 0f else px
        }
        w.setFindListener { at, count, done -> if (done) t.found = Found(t.finding, count, if (count == 0) 0 else at + 1, false) }
        w.setDownloadListener { link, agent, disposition, mime, _ ->
            if (!BrowserPages.isWeb(link)) toast("הקובץ הזה נוצר בתוך הדף. אפשר להוריד אותו בדפדפן שבמחשב.")
            else toast("יורד אל: ${b.store.downloadLabel}\n" + FastWeb.download(fp, link, disposition, mime, agent, t.url))
            // A tab that a link opened only for the file has nothing to show.
            if (t.child && t.url.isEmpty()) closeTab(t)
        }
        w.webViewClient = object : WebViewClient() {
            private fun leads(url: String, tapped: Boolean): Boolean {
                if (!BrowserPages.isWeb(url)) {
                    if (url.startsWith("about:", true) || url.startsWith("blob:", true) || url.startsWith("data:", true) || url.startsWith("javascript:", true)) return false
                    outside(t, url, tapped)
                    return true
                }
                if (opensThere(t, url)) {
                    // Not right now: the component is still in the middle of asking.
                    Handler(Looper.getMainLooper()).post {
                        if (t !in tabs) return@post
                        t.loading = false
                        val before = w.url?.takeIf { it != "about:blank" && w.copyBackForwardList().size > 0 }
                        // A tab that only led there has nothing to show.
                        if (before == null) closeTab(t) else t.url = before
                    }
                    return true
                }
                t.problem = null
                t.asked = url
                if (b.store.isMobileSite(WebAddress.siteOf(url)) == t.mobile) return false
                go(t, url)
                return true
            }

            // Called from Android 7.0; the other one before it.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                r.isForMainFrame && leads(r.url.toString(), Build.VERSION.SDK_INT < 24 || r.hasGesture())
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean = leads(url, true)

            private fun refresh() {
                t.back = w.canGoBack()
                t.forward = w.canGoForward()
                t.title = w.title?.takeIf { it != t.url && !it.startsWith("http") } ?: ""
            }

            override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
                t.loading = true
                t.url = if (url == "about:blank") "" else url
                t.title = ""
                t.password = false
                t.found = null
                if (t.problem?.url != url) t.problem = null
            }
            override fun doUpdateVisitedHistory(v: WebView, url: String, again: Boolean) {
                if (url != "about:blank") t.url = url
                refresh()
                // Only what the user went to: a page may go on by itself while nobody looks.
                if (attached && !again && t.problem == null && url != t.noted && b.store.keepHistory) {
                    t.noted = url
                    b.phoneHistory.visit(url)
                    if (t.title.isNotEmpty()) b.phoneHistory.title(url, t.title)
                }
            }
            override fun onPageFinished(v: WebView, url: String) {
                t.loading = false
                t.logins = 0
                refresh()
                if (t.problem == null && url.startsWith("https", true)) { signed = true; if (b.store.fastBroken) b.store.fastBroken = false } // the certificate is known now
            }

            /** Only of the page itself; on every Android version. */
            @Deprecated("Deprecated in Java")
            override fun onReceivedError(v: WebView, code: Int, description: String?, url: String?) {
                val at = url ?: t.asked
                t.loading = false
                if (t.problem?.certificate == true && t.problem?.url == at) return
                // An address that the computer couldn't reach also looks like a failed handshake here, so what the proxy knows comes first.
                val known = proxy?.problem(WebAddress.host(at))
                val certificate = known == null && session != null && code == ERROR_FAILED_SSL_HANDSHAKE
                t.problem = Problem(at, if (certificate) UNTRUSTED else known ?: when {
                    session == null -> "המחשב לא מחובר"
                    code == ERROR_TIMEOUT -> "האתר לא ענה בזמן"
                    code == ERROR_REDIRECT_LOOP -> "האתר מפנה את הדפדפן שוב ושוב לאותם דפים"
                    else -> "החיבור לאתר נקטע"
                }, certificate)
            }

            /** Never goes on in spite of it: whoever stands in the middle could read everything, passwords too. */
            override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                h.cancel()
                // Something inside a page that is otherwise fine is only missing from it.
                if (WebAddress.host(e.url) != WebAddress.host(t.asked) && w.progress > 10) return
                t.loading = false
                t.problem = Problem(t.asked.ifEmpty { e.url }, if (e.primaryError == SslError.SSL_UNTRUSTED) UNTRUSTED else "התעודה של האתר לא תקינה", true)
            }

            override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String?) {
                val p = proxy
                if (p != null && host == LocalProxy.HOST && realm == p.realm) {
                    // Refused again and again: the proxy is a new one, and this is still about the old.
                    if (++t.logins > 20) h.cancel() else h.proceed(p.user, p.password)
                } else if (attached && shown === t && login == null) login = SiteLogin(host, h)
                else h.cancel()
            }

            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                // The phone was short of memory. The tab goes on with a new page; without this the whole app would end.
                (w.parent as? ViewGroup)?.removeView(w)
                w.destroy()
                if (t in tabs && t.view === w && !t.asleep) {
                    val was = t.url
                    t.asleep = true
                    t.loading = false
                    // One that isn't seen opens again when it is (wake). This one waits for the user: its page may be what took the memory.
                    if (attached && sides.phoneShown && shown === t) {
                        fresh(t)
                        t.problem = Problem(was, "הדף נסגר, כי לא נשאר מספיק זיכרון בטלפון")
                        t.asked = was
                    }
                }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, title: String?) { 
                t.title = title?.takeIf { it != t.url } ?: ""
                if (t.title.isNotEmpty() && t.url == t.noted && b.store.keepHistory) b.phoneHistory.title(t.url, t.title)
            }
            override fun onCreateWindow(v: WebView, dialog: Boolean, tapped: Boolean, result: Message): Boolean {
                // Windows that a page opens by itself are advertisements.
                if (!tapped) return false
                if (tabs.size >= BrowserTab.MOST) { toast("פתוחות כבר ${BrowserTab.MOST} כרטיסיות. סגור אחת כדי לפתוח עוד."); return false }
                (result.obj as WebView.WebViewTransport).webView = newTab(null, from = t).view
                result.sendToTarget()
                return true
            }
            override fun onCloseWindow(v: WebView) { if (t.child) closeTab(t) }
            override fun onShowFileChooser(v: WebView, answer: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                val open = pick ?: return false // nobody sees the page now
                picked(null)
                files = answer
                val ask = p.createIntent().apply { if (p.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }
                return runCatching { open(ask); true }.getOrElse { files = null; toast("אין בטלפון אפליקציה לבחירת קבצים"); false }
            }
            override fun onShowCustomView(view: View, done: CustomViewCallback) { if (attached) full = view to done else done.onCustomViewHidden() }
            override fun onHideCustomView() { full = null }
        }
    }

    fun keepPicture(t: FastTab?) {
        val w = t?.takeIf { !it.asleep }?.view ?: return
        if (w.width <= 0 || w.height <= 0 || t.url.isEmpty()) return
        runCatching {
            val k = 300f / w.width
            val bmp = Bitmap.createBitmap(300, maxOf(1, (w.height * k).toInt()), Bitmap.Config.RGB_565)
            android.graphics.Canvas(bmp).apply { scale(k, k); translate(-w.scrollX.toFloat(), -w.scrollY.toFloat()); w.draw(this) }
            sides.phone.pictures[t.id] = bmp
        }
    }
}

private const val UNTRUSTED = "הטלפון לא מכיר את מי שחתם על התעודה של האתר. זה קורה כשבמחשב פועל סינון שהאפליקציה לא מכירה. " +
    "אפשר לפתוח את הדף בדפדפן שבמחשב, או להתקין בטלפון את התעודה של הסינון"
