package com.btbridge.app

import android.app.Activity
import android.content.Context
import android.content.Intent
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
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.Found
import com.btbridge.app.core.Heb
import com.btbridge.app.core.LocalProxy
import com.btbridge.app.core.PageState
import com.btbridge.app.core.Session
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Why a page isn't shown. [certificate]: the phone doesn't trust the one who signed the site (a filter it doesn't know). */
private class Problem(val url: String, val text: String, val certificate: Boolean = false)

/** A site that asks for a name and a password by itself, before its page. */
private class SiteLogin(val host: String, val handler: HttpAuthHandler)

/** [beside]: the tab of the computer's browser from which it was opened. [opener]: the page whose link opened it. */
private class FastTab(val id: String, val view: PullWebView, val child: Boolean, val beside: String? = null, val opener: String = "") {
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
    var logins = 0

    val name: String get() = if (problem != null) "הדף לא נפתח" else title
    val page: PageState get() = PageState(back, forward, loading, if (problem != null) "neutral" else if (url.startsWith("https", true)) "secure" else "", mobile)
}

/** What the user was on the way to: by the address, or else the page from which the sign-in was opened. */
private fun pageAfterSignIn(t: FastTab): String {
    WebAddress.afterSignIn(t.url)?.let { return it }
    val list = t.view.copyBackForwardList()
    for (i in list.currentIndex - 1 downTo 0) list.getItemAtIndex(i).url.let { if (BrowserPages.isWeb(it) && !WebAddress.isGoogleSignIn(it)) return it }
    return t.url
}

/** Whether a field for a password is seen in the page. */
private const val HAS_PASSWORD = "Array.prototype.some.call(document.querySelectorAll('input[type=password]'),function(e){return e.offsetWidth>0&&e.offsetHeight>0})"

/** How far (dp) the finger pulls the page down to refresh it, as in the picture. */
private const val PULL_DP = 110

/**
 * The browser, drawn by this phone, with the computer's internet ([FastWeb]). The bar, the menu and the tabs are those of the
 * browser in a picture (BrowserBar.kt). [s] is null while the computer isn't connected: the pages stay, and go on when it is back.
 * [sides]: the computer's browser, whose tabs are in the same list (BrowserScreen.kt), and the page to start with. While one of
 * those is seen, this one isn't on the screen, and its pages wait. [onClose]: all of the browser closes.
 */
@Composable
fun FastBrowserScreen(fp: String, s: Session?, sides: Browsers, onClose: () -> Unit) {
    val b = App.bridge
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val now by rememberUpdatedState(s)
    val tabs = remember { mutableStateListOf<FastTab>() }
    var shown by remember { mutableStateOf<FastTab?>(null) }
    val seen = sides.phoneShown
    val pictures = sides.phone.pictures
    var proxy by remember { mutableStateOf<LocalProxy?>(null) }
    /** Why nothing opened at all. */
    var failed by remember { mutableStateOf<String?>(null) }
    var bar by remember { mutableStateOf(true) }
    var editing by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var tabsOpen by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    /** The page (address and name) that an icon of the home screen is being made for. */
    var homeSite by remember { mutableStateOf<Pair<String, String>?>(null) }
    /** The camera looks for a code with a link. */
    var scanning by remember { mutableStateOf(false) }
    /** The page for whose site a way is being chosen. */
    var always by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf<Int?>(null) }
    var pulled by remember { mutableFloatStateOf(0f) }
    var refreshing by remember { mutableStateOf(false) }
    var lastBack by remember { mutableLongStateOf(0L) }
    var login by remember { mutableStateOf<SiteLogin?>(null) }
    var explain by remember { mutableStateOf(!b.store.fastExplained) }
    /** Sites where the user chose to stay here with the password. */
    val stay = remember { mutableStateListOf<String>() }
    /** A page opened safely, so the phone does know who signs the computer's internet, whatever is wrong with one site. */
    var signed by remember { mutableStateOf(false) }
    /** A video over the whole screen, and how the page is told that it ended. */
    var full by remember { mutableStateOf<Pair<View, WebChromeClient.CustomViewCallback>?>(null) }
    /** A page is waiting for files that the user picks. */
    val files = remember { arrayOfNulls<ValueCallback<Array<Uri>>>(1) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val several = r.data?.clipData?.let { c -> Array(c.itemCount) { c.getItemAt(it).uri } }
        files[0]?.onReceiveValue(if (r.resultCode != Activity.RESULT_OK) null else several ?: WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        files[0] = null
    }

    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    /** Goes to an address, as a computer or as a phone, by what was chosen for its site. */
    fun go(t: FastTab, url: String) {
        val phone = b.store.isMobileSite(WebAddress.siteOf(url))
        if (phone != t.mobile) { t.mobile = phone; FastWeb.identify(t.view, phone) }
        t.problem = null
        t.asked = url
        t.view.loadUrl(url)
    }

    /** Nothing is left here: the computer's tabs are seen, if there are any. */
    fun leave() { if (!sides.endPhone()) onClose() }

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
        if (now?.has("browser") != true || !b.store.siteRules.there(url)) return false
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
        pictures.remove(t.id)
        if (login?.handler != null && shown === t) { login?.handler?.cancel(); login = null }
        // The one that opened it stands before it.
        if (shown === t) shown = tabs.getOrNull(maxOf(0, at - 1))
        (t.view.parent as? ViewGroup)?.removeView(t.view)
        t.view.stopLoading()
        // Not right now: the page itself may be the one that asked to close, and is still in the middle of it.
        Handler(Looper.getMainLooper()).post { t.view.destroy() }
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
        val w = t.view
        FastWeb.prepare(w)
        FastWeb.identify(w, false)
        w.onPull = { px, up ->
            if (up && px >= PULL_DP * density && !refreshing) { refreshing = true; t.problem = null; w.reload() }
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
                val certificate = known == null && now != null && code == ERROR_FAILED_SSL_HANDSHAKE
                t.problem = Problem(at, if (certificate) UNTRUSTED else known ?: when {
                    now == null -> "המחשב לא מחובר"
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
                } else if (shown === t && login == null) login = SiteLogin(host, h)
                else h.cancel()
            }

            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                // The phone was short of memory. The tab goes on with a new page; without this the whole app would end.
                val at = tabs.indexOf(t)
                val was = t.url
                val wasShown = shown === t
                (w.parent as? ViewGroup)?.removeView(w)
                w.destroy()
                if (at >= 0) {
                    tabs.removeAt(at)
                    val n = newTab(null, from = if (t.child) t else null)
                    tabs.remove(n)
                    tabs.add(minOf(at, tabs.size), n)
                    n.problem = Problem(was, "הדף נסגר, כי לא נשאר מספיק זיכרון בטלפון")
                    n.asked = was
                    if (wasShown) shown = n
                }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, title: String?) { t.title = title?.takeIf { it != t.url } ?: "" }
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
                files[0]?.onReceiveValue(null)
                files[0] = answer
                val ask = p.createIntent().apply { if (p.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }
                return runCatching { pick.launch(ask); true }.getOrElse { files[0] = null; toast("אין בטלפון אפליקציה לבחירת קבצים"); false }
            }
            override fun onShowCustomView(view: View, done: CustomViewCallback) { full = view to done }
            override fun onHideCustomView() { full = null }
        }
        tabs.add(if (from == null) tabs.size else minOf(tabs.indexOf(from) + 1, tabs.size).coerceAtLeast(0), t)
        shown = t
        if (url != null) go(t, url)
        return t
    }

    fun keepPicture(t: FastTab?) {
        val w = t?.view ?: return
        if (w.width <= 0 || w.height <= 0 || t.url.isEmpty()) return
        runCatching {
            val k = 300f / w.width
            val bmp = Bitmap.createBitmap(300, maxOf(1, (w.height * k).toInt()), Bitmap.Config.RGB_565)
            android.graphics.Canvas(bmp).apply { scale(k, k); translate(-w.scrollX.toFloat(), -w.scrollY.toFloat()); w.draw(this) }
            pictures[t.id] = bmp
        }
    }

    fun closeFind() { finding = false; shown?.apply { found = null; this.finding = ""; view.clearMatches() } }

    /** The same order as in the picture (RemoteScreen). */
    fun back() {
        val t = shown
        val at = System.currentTimeMillis()
        val all = sides.tabs.size
        when {
            full != null -> full?.second?.onCustomViewHidden().also { full = null }
            editing -> editing = false
            t == null -> leave()
            finding -> closeFind()
            t.view.canGoBack() -> { t.problem = null; t.view.goBack() }
            t.child && tabs.size > 1 -> closeTab(t)
            // Back to the tab of the computer's browser from which it was opened.
            t.beside != null && sides.computer.tabs.any { it.id == t.beside } -> { sides.pick(sides.computer.tabs.first { it.id == t.beside }); closeTab(t) }
            // Like an app: only what the icon opened closes, and the home screen is seen again. The other tabs stay for later.
            sides.bare && all > 1 -> { sides.bare = false; closeTab(t); (ctx as? Activity)?.moveTaskToBack(true) }
            tabs.size == 1 && all > 1 -> closeTab(t)
            all > 1 && at - lastBack > 2500 -> {
                lastBack = at
                Toast.makeText(ctx, "לחיצה נוספת תסגור את הדפדפן, עם $all הכרטיסיות", Toast.LENGTH_SHORT).show()
            }
            else -> onClose()
        }
    }
    BackHandler(enabled = seen) { back() }

    // While browsing, the computer isn't taken off its own network.
    DisposableEffect(s) {
        s?.browsing?.incrementAndGet()
        onDispose { s?.browsing?.decrementAndGet() }
    }

    DisposableEffect(Unit) {
        onDispose {
            files[0]?.onReceiveValue(null)
            login?.handler?.cancel()
            for (t in tabs.toList()) closeTab(t, replace = false)
            runCatching { CookieManager.getInstance().flush() }
            proxy?.let { p -> b.runInBackground { FastWeb.leave(p) } }
        }
    }

    LaunchedEffect(Unit) {
        val start = now ?: return@LaunchedEffect leave()
        try {
            var opened: LocalProxy? = null
            try {
                withContext(Dispatchers.IO) {
                    start.request(JSONObject().put("op", "net"), timeoutSec = 20)
                    // Only an old direct network has to be out of the way first. A faster link may also come later.
                    if (b.hotspot.active) b.ensureInternet(start) else b.runInBackground { b.ensureInternet(start) }
                    opened = FastWeb.use(fp)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // The screen was closed meanwhile.
                opened?.let { p -> b.runInBackground { FastWeb.leave(p) } }
                throw e
            }
            proxy = opened
            // A link from another app takes the place of the first page.
            val link = Links.pending.value?.takeIf { sides.phoneShown && it.fp == fp && !it.there && Links.pending.compareAndSet(it, null) }
            link?.let { sides.opening(it, sides.phone) }
            newTab(link?.url ?: sides.phoneStart ?: WebAddress.HOME, beside = sides.phoneBeside.takeIf { link == null })
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { failed = Heb.of(e) }
    }

    val link by Links.pending.collectAsState()
    LaunchedEffect(link, proxy, seen) {
        val l = link ?: return@LaunchedEffect
        val t = shown
        if (proxy == null || t == null || !seen || l.fp != fp || !Links.pending.compareAndSet(l, null)) return@LaunchedEffect
        if (l.home) { tabsOpen = false; scanning = false; pages = null; menu = false; info = false }
        if (sides.pickHome(l)) return@LaunchedEffect
        if (now != null && (l.picture || l.there || !sides.opensFast(l.url))) {
            sides.opening(l, sides.computer)
            sides.openComputer(l.url, l.picture)
            return@LaunchedEffect
        }
        sides.opening(l, sides.phone)
        if (tabs.size >= BrowserTab.MOST) go(t, l.url) else newTab(l.url)
    }

    // What the other half of the browser may ask for.
    SideEffect {
        val side = sides.phone
        side.tabs = tabs.map { BrowserTab(it.id, it.name, it.url, it === shown, it.child, fast = true, beside = it.beside) }
        side.pick = { id -> tabs.firstOrNull { it.id == id }?.let { shown = it } }
        side.close = { id -> tabs.firstOrNull { it.id == id }?.let { x -> if (tabs.size == 1 && sides.computer.tabs.isEmpty()) { newTab(WebAddress.HOME); tabsOpen = false }; closeTab(x) } }
        side.open = { url, beside ->
            val t = shown
            if (tabs.size >= BrowserTab.MOST && t != null) go(t, url ?: WebAddress.HOME) else newTab(url ?: WebAddress.HOME, beside = beside)
        }
        side.leaving = {
            keepPicture(shown)
            tabsOpen = false
            scanning = false
            editing = false
            menu = false
            // A film goes on there, and nobody sees how to stop it.
            full?.second?.onCustomViewHidden()
            full = null
        }
        sides.settle(side)
    }

    // Only the tab on the screen works at full speed.
    LaunchedEffect(shown, seen) {
        finding = false
        editing = false
        for (t in tabs) if (t === shown && seen) t.view.onResume() else t.view.onPause()
    }

    // A sign-in may also open in the page long after it came. Nothing is read from the field, only that it is there.
    LaunchedEffect(shown, seen, shown?.url, shown?.loading) {
        val t = shown ?: return@LaunchedEffect
        if (!seen || t.loading || !BrowserPages.isWeb(t.url)) return@LaunchedEffect
        repeat(100) {
            t.view.evaluateJavascript(HAS_PASSWORD) { t.password = it == "true" }
            delay(3000)
        }
    }

    // What didn't open because the computer was away opens when it is back.
    LaunchedEffect(s) { if (s != null) shown?.let { t -> if (t.problem != null && t.problem?.certificate == false && t.asked.isNotEmpty()) go(t, t.asked) } }

    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        withTimeoutOrNull(2000) { snapshotFlow { shown?.loading == true }.first { it } }
        withTimeoutOrNull(20_000) { snapshotFlow { shown?.loading == true }.first { !it } }
        refreshing = false
    }

    fun act(a: BrowserAction) {
        val t = shown
        when (a) {
            BrowserAction.BACK -> t?.apply { problem = null; view.goBack() }
            BrowserAction.FORWARD -> t?.apply { problem = null; view.goForward() }
            BrowserAction.RELOAD -> t?.let { if (it.problem != null || it.url.isEmpty()) go(it, it.asked) else it.view.reload() }
            BrowserAction.STOP -> t?.apply { view.stopLoading(); loading = false }
            BrowserAction.STAR -> t?.let {
                val on = now ?: return toast("המחשב לא מחובר")
                val (url, title) = it.url to it.title
                scope.launch {
                    toast(withContext(Dispatchers.IO) {
                        runCatching { if (BrowserPages.add(on, url, title)) "נוסף לסימניות" else "הדף כבר נמצא בסימניות" }.getOrElse { e -> Heb.of(e) }
                    })
                }
            }
            BrowserAction.INFO -> info = true
            BrowserAction.NEW_TAB -> sides.newTab()
            BrowserAction.BOOKMARKS -> pages = PAGES_BOOKMARKS
            BrowserAction.HISTORY -> pages = PAGES_HISTORY
            BrowserAction.RECENT -> pages = PAGES_RECENT
            BrowserAction.SHARE -> t?.let { sharePage(ctx, it.url, it.title) }
            BrowserAction.HOME_SCREEN -> t?.let {
                if (HomeSites.supported(ctx)) homeSite = it.url to it.title else toast("מסך הבית בטלפון הזה לא מקבל סמלים מאפליקציות")
            }
            BrowserAction.FIND -> finding = true
            BrowserAction.MOBILE -> t?.let {
                val site = WebAddress.siteOf(it.url)
                if (site.isNotEmpty()) { b.store.setMobileSite(site, !it.mobile); go(it, it.url) }
            }
            BrowserAction.HIDE_BAR -> bar = false
            BrowserAction.COMPUTER -> t?.let {
                // Whoever goes back from here doesn't want this by itself the next time either.
                b.store.setFilmWay(WebAddress.siteOf(it.url), null)
                moveToComputer(it.url.ifEmpty { it.asked })
            }
            BrowserAction.ALWAYS -> t?.let { always = it.url }
            BrowserAction.EXIT -> onClose()
            // Only for the computer's browser.
            BrowserAction.AS_PICTURE, BrowserAction.AS_COPY, BrowserAction.FAST, BrowserAction.DOWNLOADS, BrowserAction.KEYBOARD, BrowserAction.KEYS, BrowserAction.QUALITY, BrowserAction.ZOOM,
            BrowserAction.SIGN_IN -> {}
        }
    }

    if (!seen) return

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            val t = shown
            val url = t?.url ?: ""
            val page = t?.page ?: PageState(loading = failed == null)
            if (finding && t != null) FindBar(t.found, onFind = { q, step ->
                if (step == 0) { t.finding = q; t.found = null; if (q.isBlank()) t.view.clearMatches() else t.view.findAllAsync(q) }
                else if (q.isNotBlank()) t.view.findNext(step > 0)
            }, onClose = { closeFind() })
            else if (bar && !sides.bare) BrowserBar(
                url.ifEmpty { t?.problem?.url ?: "" }, page, if (t != null) sides.tabs.size else null, editing, { editing = it && shown != null },
                onGo = { typed -> t?.let { val to = WebAddress.of(typed); if (!opensThere(it, to)) go(it, to) } },
                onScan = if (hasCamera(ctx)) ({ scanning = true }) else null, onInfo = { info = true },
                onTabs = { keepPicture(shown); tabsOpen = true }, onMenu = { menu = true },
                menu = {
                    BrowserMenu(menu, { menu = false }, url, page, web = true, pages = now?.has("pages") == true, tabs = true, newTab = t != null && sides.canAdd(),
                        zoomed = false, picture = false, ways = if (now?.has("browser") == true) listOf(BrowserAction.COMPUTER, BrowserAction.ALWAYS) else emptyList(), act = { act(it) })
                },
            )
            if (s == null) Text("המחשב לא מחובר. הדפים יחזרו לפעול כשהחיבור יחזור.", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(12.dp, 6.dp),
                color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
            // Said before a name and a password are typed for nothing.
            else if (t != null && WebAddress.isGoogleSignIn(url) && s.has("browser")) Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(12.dp, 6.dp)) {
                Text("גוגל לא מאפשרת להיכנס לחשבון במצב המהיר. בדפדפן שבמחשב משתמשים בחשבון שמחובר שם.",
                    color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { moveToComputer(pageAfterSignIn(t), told = true) }) { Text("פתח בדפדפן שבמחשב") }
            }
            else if (t != null && t.password && s.has("browser") && WebAddress.siteOf(url) !in stay) Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 12.dp)) {
                val color = MaterialTheme.colorScheme.onSecondaryContainer
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("יש כאן התחברות. אם כבר התחברת לאתר הזה במחשב, אפשר לפתוח אותו שם. הוא ייפתח שם גם בפעם הבאה.", Modifier.weight(1f),
                        color = color, style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { stay += WebAddress.siteOf(url) }, Modifier.size(40.dp)) { Icon(Icons.Filled.Close, "להישאר כאן", Modifier.size(18.dp), tint = color) }
                }
                TextButton(onClick = { moveToComputer(url, told = true) }) { Text("פתח בדפדפן שבמחשב") }
            }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                val view = t?.view
                AndroidView({ FrameLayout(it) }, Modifier.fillMaxSize(), update = { f ->
                    if (f.getChildAt(0) !== view) {
                        f.removeAllViews()
                        if (view != null) {
                            (view.parent as? ViewGroup)?.removeView(view)
                            f.addView(view, FrameLayout.LayoutParams(-1, -1))
                        }
                    }
                })
                val p = t?.problem
                if (failed != null) ProblemPage("הדפדפן לא נפתח", failed!!, "סגור", { leave() }, onComputer = { toComputer(sides.phoneStart); leave() }.takeIf { now?.has("browser") == true })
                else if (p != null) ProblemPage("הדף לא נפתח", p.text, "נסה שוב", { go(t, p.url.ifEmpty { t.asked }) },
                    // When none opened yet, the certificate will be missing on the next site too, so it stays that way.
                    onComputer = { toComputer(p.url, p.certificate && !signed) }.takeIf { now?.has("browser") == true })
                if (pulled > 8 * density || refreshing) PullArrow(pulled / (PULL_DP * density), refreshing, Modifier.align(Alignment.TopCenter))
                // A tap outside the address closes it, and doesn't reach the page.
                if (editing) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { editing = false } })
                if (sides.bare && !finding) BareTop(page.loading, Modifier.align(Alignment.TopCenter)) { bar = true; sides.bare = false }
                else if (!bar && !finding) IconButton(onClick = { bar = true }, Modifier.align(Alignment.TopEnd).background(Color(0x88111827))) {
                    Icon(Icons.Filled.ExpandMore, "הצג", tint = Color.White)
                }
            }
        }

        val on = now
        pages?.let { start ->
            if (on == null) pages = null
            else Surface(Modifier.fillMaxSize()) {
                BrowserPagesScreen(on, start, shown?.url ?: "", shown?.title ?: "", onOpen = { url, another ->
                    pages = null
                    val t = shown
                    if (t != null && opensThere(t, url)) {}
                    else if (t != null && (!another || tabs.size >= BrowserTab.MOST)) go(t, url) else newTab(url)
                }, onClose = { pages = null })
            }
        }
        if (scanning) CodeScanScreen(onBack = { scanning = false }, onOpen = { url ->
            scanning = false
            shown?.let { if (!opensThere(it, url)) go(it, url) }
        })
        if (tabsOpen) BrowserTabs(
            sides.tabs, sides.pictures, canAdd = sides.canAdd(),
            onPick = { tabsOpen = false; sides.pick(it) }, onCloseTab = { sides.close(it) },
            onNew = { tabsOpen = false; sides.newTab() }, onDone = { tabsOpen = false },
        )
        if (info) shown?.let { PageInfoDialog(it.url, it.title, it.page, way = "לאתר") { info = false } }
        homeSite?.let { (at, name) -> HomeSiteDialog(on, fp, at, name, there = false) { homeSite = null } }
        always?.let { at ->
            SiteWayDialog(WebAddress.siteOf(at), onDismiss = { always = null }) { way ->
                always = null
                if (way == BrowserWay.LIVE || way == BrowserWay.PICTURE) toComputer(at)
            }
        }
        login?.let { l ->
            LoginDialog(l.host, onOk = { name, pass -> login = null; l.handler.proceed(name, pass) }, onCancel = { login = null; l.handler.cancel() })
        }
        if (explain && failed == null) AlertDialog(
            onDismissRequest = {},
            title = { Text("מצב מהיר") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("הדף מצויר בטלפון עצמו, ולכן הוא חד ומגיב מיד. האינטרנט עדיין מגיע מהמחשב, עם הסינון שלו.")
                    Text("ההתחברויות לאתרים והסיסמאות של הדפדפן הנפרד לא קיימות כאן, וצריך להתחבר מחדש. אפשר לפתוח כל דף בדפדפן שבמחשב, בתפריט שלמעלה.")
                }
            },
            confirmButton = { TextButton(onClick = { explain = false; b.store.fastExplained = true }) { Text("הבנתי") } },
            dismissButton = { if (now?.has("browser") == true) TextButton(onClick = {
                explain = false
                b.store.fastExplained = true
                if (b.store.browserWay != BrowserWay.PICTURE) b.store.browserWay = BrowserWay.LIVE
                toComputer(shown?.asked?.ifEmpty { null } ?: sides.phoneStart)
            }) { Text("הדפדפן שבמחשב") } },
        )
        full?.let { (view, _) ->
            AndroidView({ c -> FrameLayout(c).apply { setBackgroundColor(android.graphics.Color.BLACK) } }, Modifier.fillMaxSize(),
                update = { f -> if (f.getChildAt(0) !== view) { f.removeAllViews(); (view.parent as? ViewGroup)?.removeView(view); f.addView(view, FrameLayout.LayoutParams(-1, -1)) } },
                onRelease = { it.removeAllViews() })
        }
    }
}

private const val UNTRUSTED = "הטלפון לא מכיר את מי שחתם על התעודה של האתר. זה קורה כשבמחשב פועל סינון שהאפליקציה לא מכירה. " +
    "אפשר לפתוח את הדף בדפדפן שבמחשב, או להתקין בטלפון את התעודה של הסינון"

@Composable
private fun ProblemPage(title: String, text: String, button: String, onButton: () -> Unit, onComputer: (() -> Unit)?) = Surface(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(text.trimEnd('.') + ".", textAlign = TextAlign.Center)
        Button(onClick = onButton) { Text(button) }
        onComputer?.let { TextButton(onClick = it) { Text("פתח בדפדפן שבמחשב") } }
    }
}

@Composable
private fun LoginDialog(host: String, onOk: (String, String) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("האתר $host מבקש שם וסיסמה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("שם משתמש") }, singleLine = true)
                OutlinedTextField(pass, { pass = it }, label = { Text("סיסמה") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(onClick = { onOk(name, pass) }) { Text("התחבר") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("ביטול") } },
    )
}
