package com.btbridge.app

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.layout.onSizeChanged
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
import com.btbridge.app.core.PageState
import com.btbridge.app.core.Session
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the user was on the way to: by the address, or else the page from which the sign-in was opened. */
private fun pageAfterSignIn(t: FastTab): String {
    WebAddress.afterSignIn(t.url)?.let { return it }
    val list = t.view.copyBackForwardList()
    for (i in list.currentIndex - 1 downTo 0) list.getItemAtIndex(i).url.let { if (BrowserPages.isWeb(it) && !WebAddress.isGoogleSignIn(it)) return it }
    return t.url
}

/** Whether a field for a password is seen in the page. */
private const val HAS_PASSWORD = "Array.prototype.some.call(document.querySelectorAll('input[type=password]'),function(e){return e.offsetWidth>0&&e.offsetHeight>0})"

/**
 * The browser, drawn by this phone, with the computer's internet ([FastWeb]). The bar, the menu and the tabs are those of the
 * browser in a picture (BrowserBar.kt). [s] is null while the computer isn't connected: the pages stay, and go on when it is back.
 * The tabs themselves are in [FastPages], and stay when this screen closes.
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
    val web = remember { sides.fast ?: FastPages(fp, sides, ctx).also { sides.fast = it } }
    val tabs = web.tabs
    var shown by web::shown
    val seen = sides.phoneShown
    val failed by web::failed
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
    val pulled by web::pulled
    var refreshing by web::refreshing
    var lastBack by remember { mutableLongStateOf(0L) }
    var login by web::login
    var explain by remember { mutableStateOf(!b.store.fastExplained) }
    /** Sites where the user chose to stay here with the password. */
    val stay = remember { mutableStateListOf<String>() }
    var full by web::full
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val several = r.data?.clipData?.let { c -> Array(c.itemCount) { c.getItemAt(it).uri } }
        web.picked(if (r.resultCode != Activity.RESULT_OK) null else several ?: WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
    }
    SideEffect { web.onClose = onClose }
    DisposableEffect(Unit) {
        web.attach(ctx) { pick.launch(it) }
        onDispose { web.rest() }
    }

    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    fun go(t: FastTab, url: String) = web.go(t, url)
    fun leave() = web.leave()
    fun toComputer(url: String?, always: Boolean = false) = web.toComputer(url, always)
    fun moveToComputer(url: String, told: Boolean = false) = web.moveToComputer(url, told)
    fun opensThere(t: FastTab, url: String) = web.opensThere(t, url)
    fun closeTab(t: FastTab) = web.closeTab(t)
    fun newTab(url: String?, beside: String? = null) = web.newTab(url, beside = beside)

    /** Leaves the browser. Its tabs stay. */
    fun exit() {
        web.keepPicture(shown)
        onClose()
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
            !sides.stays && tabs.size == 1 && all > 1 -> closeTab(t)
            // An older computer closes its tabs when they are left, and so do those of its everyday browser: not by one press too many.
            (sides.leavingCloses || !sides.stays && all > 1) && at - lastBack > 2500 -> {
                lastBack = at
                Toast.makeText(ctx, if (sides.stays) "לחיצה נוספת תסגור את הכרטיסיות שפתוחות בדפדפן שבמחשב" else "לחיצה נוספת תסגור את הדפדפן, עם $all הכרטיסיות", Toast.LENGTH_SHORT).show()
            }
            else -> exit()
        }
    }
    BackHandler(enabled = seen) { back() }

    // While browsing, the computer isn't taken off its own network.
    DisposableEffect(s) {
        s?.browsing?.incrementAndGet()
        onDispose { s?.browsing?.decrementAndGet() }
    }

    LaunchedEffect(Unit) { web.start() }

    val link by Links.pending.collectAsState()
    LaunchedEffect(link, web.proxy, seen) {
        val l = link ?: return@LaunchedEffect
        val t = shown
        if (web.proxy == null || t == null || !seen || l.fp != fp || !Links.pending.compareAndSet(l, null)) return@LaunchedEffect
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
            web.keepPicture(shown)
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
        if (seen) shown?.let { web.wake(it) }
        for (t in tabs) if (!t.asleep) { if (t === shown && seen) t.view.onResume() else t.view.onPause() }
    }

    // A sign-in may also open in the page long after it came. Nothing is read from the field, only that it is there.
    LaunchedEffect(shown, seen, shown?.url, shown?.loading) {
        val t = shown ?: return@LaunchedEffect
        if (!seen || t.loading || !BrowserPages.isWeb(t.url)) return@LaunchedEffect
        repeat(100) {
            if (!t.asleep) t.view.evaluateJavascript(HAS_PASSWORD) { t.password = it == "true" }
            delay(3000)
        }
    }

    // What didn't open because the computer was away opens when it is back.
    LaunchedEffect(s) {
        if (s == null || tabs.isEmpty()) return@LaunchedEffect
        web.start()
        shown?.let { t -> if (t.problem != null && t.problem?.certificate == false && t.asked.isNotEmpty()) go(t, t.asked) }
    }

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
            BrowserAction.EXIT -> exit()
            BrowserAction.CLOSE_ALL -> sides.closeAll()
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
                onTabs = { web.keepPicture(shown); tabsOpen = true }, onMenu = { menu = true },
                menu = {
                    BrowserMenu(menu, { menu = false }, url, page, web = true, pages = now?.has("pages") == true, tabs = true, newTab = t != null && sides.canAdd(),
                        zoomed = false, picture = false, ways = if (now?.has("browser") == true) listOf(BrowserAction.COMPUTER, BrowserAction.ALWAYS) else emptyList(), closeAll = sides.stays, act = { act(it) })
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

            Box(Modifier.fillMaxWidth().weight(1f).onSizeChanged { sides.area = it }) {
                val view = t?.takeIf { !it.asleep }?.view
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
                    onComputer = { toComputer(p.url, p.certificate && !web.signed) }.takeIf { now?.has("browser") == true })
                if (pulled > 8 * density || refreshing) PullArrow(pulled / (FAST_PULL_DP * density), refreshing, Modifier.align(Alignment.TopCenter))
                // A tap outside the address closes it, and doesn't reach the page.
                if (editing) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { editing = false } })
                DownloadStrip(Modifier.align(Alignment.BottomCenter))
                if (sides.bare && !finding) BareTop(page.loading, Modifier.align(Alignment.TopCenter)) { bar = true; sides.bare = false }
                else if (!bar && !finding) IconButton(onClick = { bar = true }, Modifier.align(Alignment.TopEnd).background(Color(0x88111827))) {
                    Icon(Icons.Filled.ExpandMore, "הצג", tint = Color.White)
                }
            }
        }

        val on = now
        pages?.let { start ->
            // Without the computer there is still the phone's own history.
            Surface(Modifier.fillMaxSize()) {
                BrowserPagesScreen(on, start, shown?.url ?: "", shown?.title ?: "", onOpen = { url, another ->
                    pages = null
                    val t = shown
                    if (t != null && opensThere(t, url)) {}
                    else if (t != null && (!another || tabs.size >= BrowserTab.MOST)) go(t, url) else newTab(url)
                }, onClose = { pages = null })
            }
        }
        if (scanning) CodeScanScreen(onBack = { scanning = false }, computer = on, onOpen = { url ->
            scanning = false
            shown?.let { if (!opensThere(it, url)) go(it, url) }
        })
        if (tabsOpen) BrowserTabs(
            sides.tabs, sides.pictures, canAdd = sides.canAdd(),
            onPick = { tabsOpen = false; sides.pick(it) }, onCloseTab = { sides.close(it) },
            onNew = { tabsOpen = false; sides.newTab() }, onDone = { tabsOpen = false }, onCloseAll = if (sides.stays) ({ sides.closeAll() }) else null,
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
