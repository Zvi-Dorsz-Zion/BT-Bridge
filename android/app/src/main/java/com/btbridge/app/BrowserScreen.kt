package com.btbridge.app

import android.app.Activity
import android.graphics.Bitmap
import android.view.WindowManager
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
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.Session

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
}

/** Whether a page ([url], null: the first one) opens in the phone's own browser: by the settings, the link and what was chosen for its site. */
private fun opensFast(s: Session, url: String?): Boolean {
    val store = App.bridge.store
    return FastWeb.offered(s) && store.browserWay.opensFast(s.hasWifi, store.fastBroken) && (url == null || !store.prefersComputer(url))
}

/**
 * The two browsers as one: the computer's (RemoteScreen.kt), as a live copy or as pictures, and the phone's own, the fast one
 * (FastBrowser.kt). One list has the tabs of both, and only the browser whose tab is seen is on the screen.
 * [firstLink]: the link for which all of it was opened. [start]: the first page of the computer's, if not its usual one.
 * [everyday]: the computer's is the one that is used there every day, and new tabs open in it too.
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

    /** The computer's browser has nothing left to show, or is gone. False: neither has the phone's, so all of it ends. */
    fun endComputer(): Boolean {
        if (!phoneOpen) return false
        computerOpen = false
        computerStart = null
        computer.tabs = emptyList()
        computer.pictures.clear()
        phoneShown = true
        return true
    }

    /** The same for the phone's own. */
    fun endPhone(): Boolean {
        if (!computerOpen) return false
        phoneOpen = false
        phoneStart = null
        phoneBeside = null
        phone.tabs = emptyList()
        phone.pictures.clear()
        phoneShown = false
        return true
    }
}

/**
 * The browser: both of its ways, in one list of tabs. [s] is null while the computer isn't connected; the tabs of the phone's own
 * browser stay then, because their pages are here. [onGone]: the computer is away, and nothing is left to show.
 */
@Composable
fun BrowserScreen(fp: String, s: Session?, target: RemoteTarget, onGone: () -> Unit, onClose: () -> Unit) {
    val sides = remember {
        val link = Links.pending.value?.takeIf { it.fp == fp }
        // A page that was asked for in one of the computer's browsers opens there, whatever the settings say.
        val fast = s != null && target.start == null && target.pc == null && link?.picture != true && opensFast(s, link?.url)
        Browsers(startFast = fast, firstLink = link, start = target.start, everyday = target.pc != null)
    }
    SideEffect { sides.session = s }
    if (s != null) SideEffect {
        sides.canFast = FastWeb.offered(s)
        sides.canComputer = s.has("browser")
    }
    LaunchedEffect(s == null) { if (s == null && !sides.endComputer()) onGone() }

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
        onDispose {
            win.setSoftInputMode(before)
            ctl.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    if (s != null && sides.computerOpen) key("computer") { RemoteScreen(s, target, start = sides.computerStart, sides = sides, onClose = onClose) }
    if (sides.phoneOpen) key("phone") { FastBrowserScreen(fp, s, sides, onClose) }
}
