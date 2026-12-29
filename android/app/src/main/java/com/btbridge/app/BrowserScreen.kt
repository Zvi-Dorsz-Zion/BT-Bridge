package com.btbridge.app

import android.app.Activity
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.Session
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What one of the two browsers tells about itself, and what may be asked of it. Its screen fills this in while it is open. */
class BrowserSide {
    var tabs by mutableStateOf(emptyList<BrowserTab>())
    /** How each tab looked when it was last seen, by its id. */
    val pictures = mutableStateMapOf<String, Bitmap>()
    var pick: (String) -> Unit = {}
    var close: (String) -> Unit = {}
    /** A new tab with this address (null: the first page), beside this tab of the other browser. */
    var open: (String?, String?) -> Unit = { _, _ -> }
    /** Another tab is about to take its place: the last moment for its picture. */
    var leaving: () -> Unit = {}

    /** What was asked while its screen wasn't there, or was still opening. */
    private val later = mutableListOf<() -> Unit>()

    /** Its screen isn't there, or is still opening, and the tabs are those that were there before: what is asked waits. */
    fun away() {
        pick = { id ->
            tabs = tabs.map { it.copy(active = it.id == id) }
            later += { pick(id) }
        }
        close = { id ->
            tabs = tabs.filter { it.id != id }
            later += { close(id) }
        }
        open = { url, beside -> later += { open(url, beside) } }
        leaving = {}
    }

    /** Its screen is there again, with its tabs. */
    fun back() {
        val all = later.toList()
        later.clear()
        for (f in all) f()
    }

    /** Nothing of it is left. */
    fun clear() {
        tabs = emptyList()
        pictures.clear()
        later.clear()
    }
}

/** Whether a page ([url], null: the first one) opens in the phone's own browser: by the settings, the link and what was chosen for its site. */
private fun opensFast(s: Session, url: String?): Boolean {
    val store = App.bridge.store
    return FastWeb.offered(s) && store.siteRules.fast(url, s.hasWifi, store.fastBroken)
}

/**
 * The two browsers as one: the computer's (RemoteScreen.kt), as a live copy or as pictures, and the phone's own, the fast one
 * (FastBrowser.kt). One list has the tabs of both, and only the browser whose tab is seen is on the screen.
 * [firstLink]: the link for which all of it was opened. [start]: the first page of the computer's, if not its usual one.
 * [everyday]: the computer's is the one that is used there every day, and new tabs open in it too.
 * All of this outlives the screen, and is there when the user comes back ([KeptTabs]); not with [everyday].
 */
class Browsers(startFast: Boolean, val firstLink: PendingLink? = null, start: String? = null, private val everyday: Boolean = false) {
    val computer = BrowserSide()
    val phone = BrowserSide()
    var computerOpen by mutableStateOf(!startFast)
        private set
    var phoneOpen by mutableStateOf(startFast)
        private set
    var phoneShown by mutableStateOf(startFast)
        private set
    /** The computer's shows only pictures this time: it was opened for signing in to an account. */
    var computerPicture = firstLink?.picture == true
        private set
    /** What each of them begins with, when it is opened for a page. */
    var computerStart: String? = start
        private set
    var phoneStart: String? = null
        private set
    var phoneBeside: String? = null
        private set
    /** What this computer and this phone can do. */
    var canFast by mutableStateOf(startFast)
    var canComputer by mutableStateOf(!startFast)
    /** Null while the computer isn't connected. */
    var session: Session? = null
    /** The pages of the phone's own. */
    internal var fast: FastPages? = null
    /** The tabs are still here after the user left. */
    val stays: Boolean get() = !everyday
    /** And the computer keeps its own too (PROTOCOL.md section 7, "keep"). Known since it was last connected. */
    var keeps by mutableStateOf(false)
    /** Leaving closes tabs of the computer's: it is an older one. */
    val leavingCloses: Boolean get() = stays && computerOpen && !keeps && computer.tabs.isNotEmpty()
    var onScreen = false
    /** The user was here before, and left. */
    var wasLeft = false
        private set
    /** The space that a page has on the screen: the computer's tabs may open again while the phone's are the ones that are seen. */
    var area by mutableStateOf(IntSize.Zero)
    /** Closes every tab, and leaves. */
    var closeAll: () -> Unit = {}
    /** Seen like an app: opened by an icon of the home screen, and without the bar until it is asked for. */
    var bare by mutableStateOf(firstLink?.home == true)
    /** The tab that each of those icons opened, by the icon's address. */
    private val homeTabs = mutableMapOf<String, String>()
    /** An icon whose tab is on its way: in which of the two, and the tabs that were there before it. */
    private var coming: Triple<String, BrowserSide, Set<String>>? = null

    val tabs: List<BrowserTab> get() = BrowserTab.join(computer.tabs, phone.tabs, phoneShown)
    val pictures: Map<String, Bitmap> get() = computer.pictures + phone.pictures

    private fun show(fast: Boolean) {
        if (phoneShown == fast) return
        (if (phoneShown) phone else computer).leaving()
        phoneShown = fast
    }

    /** In the phone's own browser, beside this tab of the computer's. */
    fun openFast(url: String?, beside: String? = null) {
        if (phoneOpen && phone.tabs.isNotEmpty()) phone.open(url, beside)
        else { phoneStart = url; phoneBeside = beside; phoneOpen = true }
        show(true)
    }

    /** In the computer's browser. [picture]: opened now only as pictures. */
    fun openComputer(url: String?, picture: Boolean = false) {
        follow()
        if (computerOpen) computer.open(url, null)
        else { computerStart = url; computerPicture = picture; computerOpen = true }
        show(false)
    }

    /** A new page (null: the first one) opens the way that was chosen in the settings, wherever it was asked for. */
    fun opensFast(url: String?) = !everyday && (!canComputer || (session?.let { opensFast(it, url) } ?: phoneOpen))
    private fun newIsFast() = opensFast(null)
    fun canAdd() = (if (newIsFast()) phone else computer).tabs.size < BrowserTab.MOST
    fun newTab() = if (newIsFast()) openFast(null) else openComputer(null)

    fun pick(t: BrowserTab) {
        (if (t.fast) phone else computer).pick(t.id)
        show(t.fast)
    }

    fun close(t: BrowserTab) = (if (t.fast) phone else computer).close(t.id)

    /** An icon of the home screen was tapped again, and what it opened before is still here: that is seen, as it was left. */
    fun pickHome(l: PendingLink): Boolean {
        if (!l.home) return false
        val t = tabs.firstOrNull { it.id == homeTabs[l.url] } ?: return false
        // With the bar, the user may have gone on from there to anything else.
        if (!bare && WebAddress.siteOf(t.url) != WebAddress.siteOf(l.url)) return false
        bare = true
        pick(t)
        return true
    }

    /** This link opens now in [side]: in a new tab, or ([fresh], or when there are too many) in the one that is there. */
    fun opening(l: PendingLink, side: BrowserSide, fresh: Boolean = false) {
        bare = l.home
        if (!l.home) return
        val now = side.tabs
        val at = now.firstOrNull { it.active }
        if (at != null && (fresh || now.size >= BrowserTab.MOST)) { homeTabs[l.url] = at.id; coming = null }
        else coming = Triple(l.url, side, now.map { it.id }.toSet())
    }

    /** A site that is seen like an app goes on in the computer's browser, for its sign-in: from now on that is what its icon opened. */
    private fun follow() {
        if (!bare || !phoneShown || coming != null || computer.tabs.size >= BrowserTab.MOST) return
        val from = phone.tabs.firstOrNull { it.active }?.id ?: return
        homeTabs.entries.firstOrNull { it.value == from }?.let { coming = Triple(it.key, computer, computer.tabs.map { t -> t.id }.toSet()) }
    }

    /** The list of [side] may have changed. */
    fun settle(side: BrowserSide) {
        val (url, where, before) = coming ?: return
        if (where !== side) return
        side.tabs.firstOrNull { it.active && it.id !in before }?.let { homeTabs[url] = it.id; coming = null }
    }

    /** The user closed the last of the computer's tabs, or gave them up: the computer doesn't keep them either. As [endComputer]. */
    fun closeComputer(): Boolean {
        if (!endComputer()) return false
        dropComputer()
        return true
    }

    /** Tells the computer to close all of this phone's tabs. */
    fun dropComputer() {
        val s = session ?: return
        if (keeps) App.bridge.runInBackground { runCatching { s.request(JSONObject().put("op", "tabs-close"), timeoutSec = 20) } }
    }

    /** Tabs wait on the computer from before, and nothing here knew: this app was closed meanwhile. They join the list. */
    fun computerWaits() {
        if (computerOpen) return
        computerStart = null
        computerPicture = false
        computerOpen = true
    }

    /** The computer is away for so long that its tabs are closed by now. */
    fun computerLost() {
        computer.clear()
        keeps = false
    }

    /** The screen closed. */
    fun left() {
        onScreen = false
        wasLeft = true
        closeAll = {}
        bare = false
        computerStart = null
        computerPicture = false
        if (!computerOpen || keeps && computer.tabs.isNotEmpty()) return
        computerOpen = false
        computer.clear()
        phoneShown = true
    }

    /** The pages that this phone draws close. */
    fun end() {
        fast?.end()
        fast = null
    }

    /** The computer's browser has nothing left to show, or is gone. False: neither has the phone's, so all of it ends. */
    fun endComputer(): Boolean {
        if (!phoneOpen) return false
        computerOpen = false
        computerStart = null
        computer.clear()
        phoneShown = true
        return true
    }

    /** The same for the phone's own. */
    fun endPhone(): Boolean {
        if (!computerOpen) return false
        phoneOpen = false
        phoneStart = null
        phoneBeside = null
        phoneShown = false
        end()
        phone.clear()
        return true
    }
}

/**
 * The browser: both of its ways, in one list of tabs. [s] is null while the computer isn't connected; the tabs of the phone's own
 * browser stay then, because their pages are here, and those of the computer's wait there. [onGone]: the computer is away, and nothing
 * is left to show. [onClose]: the user left; the tabs stay for the next time ([KeptTabs]).
 */
@Composable
fun BrowserScreen(fp: String, s: Session?, target: RemoteTarget, onGone: () -> Unit, onClose: () -> Unit) {
    val own = target.pc == null
    val sides = remember {
        (if (own) KeptTabs.find(fp) else null)?.let { return@remember it }
        val link = Links.pending.value?.takeIf { it.fp == fp }
        // A page that was asked for in one of the computer's browsers opens there, whatever the settings say.
        val fast = s != null && target.start == null && target.pc == null && link?.picture != true && link?.there != true && opensFast(s, link?.url)
        Browsers(startFast = fast, firstLink = link, start = target.start, everyday = target.pc != null)
    }
    val leave = { if (s == null) onGone() else onClose() }
    SideEffect {
        sides.session = s
        sides.closeAll = {
            sides.dropComputer()
            sides.computer.clear()
            if (own) KeptTabs.drop(fp, sides)
            leave()
        }
    }
    if (s != null) SideEffect {
        sides.canFast = FastWeb.offered(s)
        sides.canComputer = s.has("browser")
        sides.keeps = own && listOf("keep", "web", "touch", "tabs").all { s.has(it) }
    }
    DisposableEffect(Unit) {
        val again = sides.wasLeft
        sides.onScreen = true
        if (own) KeptTabs.put(fp, sides)
        // A page that was asked for now, beside those that are here from before.
        if (again) target.start?.let { sides.openComputer(it) }
        onDispose {
            sides.left()
            if (!own) sides.end() else if (sides.tabs.isEmpty()) KeptTabs.drop(fp, sides)
        }
    }
    // The computer's tabs wait there while it is away. An older computer closed them.
    LaunchedEffect(s == null, sides.keeps) { if (s == null && !(sides.keeps && sides.computerOpen) && !sides.endComputer()) onGone() }
    LaunchedEffect(s) {
        if (s == null || !own || !s.has("keep") || sides.computerOpen) return@LaunchedEffect
        val n = withContext(Dispatchers.IO) { runCatching { s.request(JSONObject().put("op", "tabs-kept"), timeoutSec = 20).optInt("n") }.getOrDefault(0) }
        if (n > 0) sides.computerWaits()
    }

    // Full screen; with the phone keyboard open the page gets shorter, instead of moving up under its bar.
    val ctx = LocalContext.current
    val shorter = s?.has("web") != false
    DisposableEffect(shorter) {
        val win = (ctx as Activity).window
        val before = win.attributes.softInputMode
        @Suppress("DEPRECATION") // its replacement needs the whole window laid out around the keyboard by hand
        if (shorter) win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        if (OldAndroid.here) OldAndroid.fullScreen(win, true)
        onDispose {
            win.setSoftInputMode(before)
            ctl.show(WindowInsetsCompat.Type.systemBars())
            if (OldAndroid.here) OldAndroid.fullScreen(win, false)
        }
    }

    if (s != null && sides.computerOpen) key("computer") { RemoteScreen(s, target, start = sides.computerStart, sides = sides, onClose = leave) }
    else if (sides.computerOpen && sides.keeps && !sides.phoneShown) ComputerAway(sides, leave)
    if (sides.phoneOpen) key("phone") { FastBrowserScreen(fp, s, sides, leave) }
}

/** In place of a page of the computer's browser, until the computer is back. */
@Composable
private fun ComputerAway(sides: Browsers, onLeave: () -> Unit) {
    BackHandler(onBack = onLeave)
    val t = sides.computer.tabs.firstOrNull { it.active }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text("מתחבר שוב למחשב…", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (t != null) Text(t.title.ifBlank { t.url }, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text("הדף יחזור למקום שבו היה. הכרטיסיות מחכות במחשב רבע שעה.", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            TextButton(onClick = onLeave) { Text("יציאה מהדפדפן") }
        }
    }
}
