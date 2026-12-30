package com.btbridge.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.Choices
import com.btbridge.app.core.CopyState
import com.btbridge.app.core.DateAsk
import com.btbridge.app.core.Download
import com.btbridge.app.core.EverydayTab
import com.btbridge.app.core.EverydayTabs
import com.btbridge.app.core.FileAsk
import com.btbridge.app.core.Found
import com.btbridge.app.core.Missing
import com.btbridge.app.core.PageState
import com.btbridge.app.core.ScreenClient
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.roundToInt

private val keys = listOf(
    "יציאה (אסקייפ)" to ("esc" to emptyList()), "טאב" to ("tab" to emptyList()), "אנטר" to ("enter" to emptyList()),
    "מחיקה אחורה" to ("back" to emptyList()), "מחיקה" to ("del" to emptyList()), "מקש חלונות" to ("win" to emptyList()),
    "חץ שמאלה" to ("left" to emptyList()), "חץ ימינה" to ("right" to emptyList()), "חץ למעלה" to ("up" to emptyList()), "חץ למטה" to ("down" to emptyList()),
    "תחילת השורה" to ("home" to emptyList()), "סוף השורה" to ("end" to emptyList()),
    "העתק" to ("c" to listOf("ctrl")), "הדבק" to ("v" to listOf("ctrl")), "גזור" to ("x" to listOf("ctrl")),
    "בטל פעולה אחרונה" to ("z" to listOf("ctrl")), "בחר הכל" to ("a" to listOf("ctrl")), "שמור" to ("s" to listOf("ctrl")),
    "מעבר בין חלונות" to ("tab" to listOf("alt")), "סגור חלון" to ("f4" to listOf("alt")), "הצג את שולחן העבודה" to ("d" to listOf("win")),
    "רענון" to ("f5" to emptyList()), "צילום מסך" to ("prtsc" to emptyList()),
)

/** How far (dp) the finger pulls the page down to refresh it. */
private const val PULL_DP = 110

/**
 * One program's window on the computer ([window], of the program [app]), or the separate browser ([browser]), which opens with
 * [start] when that is given. With [pc] it isn't the separate browser but the everyday one of the computer: the tab [tab] that is open
 * there, itself or ([copy]) its page again, or a new tab.
 */
data class RemoteTarget(val title: String, val window: Long? = null, val browser: Boolean = false, val app: String = "", val start: String? = null,
                        val pc: String? = null, val tab: Int? = null, val copy: Boolean = false,
                        /** A window of commands: what is written in it has a screen of its own (ConsoleScreen.kt). */
                        val console: Boolean = false) {
    /** Word: a document that is open in it has a screen of its own (WordScreen.kt). */
    val isWord: Boolean get() = window != null && app.lowercase() == "winword"
    /** The Claude program: the conversation in it has a screen of its own (ClaudeScreen.kt). */
    val isClaude: Boolean get() = window != null && app.lowercase() == "claude"
    /** The window is of a browser that people use: its page can also open in the separate one. */
    val isWebWindow: Boolean get() = window != null && app.lowercase() in setOf("chrome", "msedge", "firefox", "brave", "vivaldi", "opera")
}

/** A finger held this long without moving is a long press. */
private const val LONG_MS = 500L
/** A second tap starting this soon after the first one ended makes a double tap. */
private const val DOUBLE_MS = 350L
/** Moves, scrolls and touches go out at most this often. */
private const val EVERY_MS = 30L

/**
 * What belongs to one stream of [RemoteScreen], and starts anew with the next one. [tab]: the user's own tab that it opens with.
 * Together in one object, and not each a variable of the screen: every such variable takes registers of that one big function. Above 256
 * of them R8 wrote a wrong register into it, Android refused the whole file (VerifyError), and the app crashed whenever the screen opened
 * (0.15.1). New state of that screen belongs here, or in [EverydayPick].
 */
private class StreamState(tab: Int?) {
    /** All of the user's own tabs in the everyday browser that are shown in it. */
    val taken = mutableSetOf<Int>().apply { tab?.let { add(it) } }
    /** It ended because it was stopped in the browser on the computer. This comes on its own, before the end or right after it. */
    var stopped by mutableStateOf(false)
    /** Why touches do nothing now: the program (or the window in front) runs as administrator on the computer. */
    var blocked by mutableStateOf<String?>(null)
    /** The page asks for a file, or for a date. */
    var fileAsk by mutableStateOf<FileAsk?>(null)
    var dateAsk by mutableStateOf<DateAsk?>(null)
    /** The page's size that the computer was asked for. Null until it is open. */
    var asked by mutableStateOf<Pair<Int, Int>?>(null)
    /** Draws the page itself (PROTOCOL.md section 7, "live"). Null: there are only pictures. */
    var copy by mutableStateOf<LiveWeb?>(null)
    /** The last thing that was drawn is the copy, and not a picture. The computer goes from one to the other in the same stream. */
    var copyDrawn by mutableStateOf(false)
    /** Two fingers enlarged the copy. (A picture is enlarged by the screen, with its scale.) */
    var copyLarge by mutableStateOf(false)
    /** What the computer says about the shown tab: copy or pictures, and what the copy can't show. */
    var copyState by mutableStateOf(CopyState())
    /** The page that is seen has something that a copy can't show: other ways are offered. */
    var missing by mutableStateOf<Missing?>(null)
    /** Tabs that are pictures only because of that, and for which page. On the next page they are copies again. */
    val pictureFor = mutableMapOf<String, String>()
    /** Tabs and their pages where it was already offered, or done by itself. */
    val offered = mutableSetOf<Pair<String, String>>()
    /** The last web page of each tab, and of all of them. */
    val pageBefore = mutableMapOf<String, String>()
    /** When a tab last went from a site here to the phone's own browser. */
    val wentFast = mutableMapOf<Pair<String, String>, Long>()
}

/** The everyday browser of the computer in [RemoteScreen], through all of its streams. */
private class EverydayPick(tab: Int?) {
    /** The user's own tab that the stream opens with. */
    var tab by mutableStateOf(tab)
    /** What else is open there (null: not read yet), or why it can't be read. */
    var tabs by mutableStateOf<List<EverydayTab>?>(null)
    var error by mutableStateOf<String?>(null)
}

/** The computer's half of the browser ([Browsers]) stays when its screen doesn't. What is asked of it meanwhile waits until its tabs are here ([ready]). */
@Composable
private fun KeptHalf(side: BrowserSide, ready: Boolean) {
    LaunchedEffect(ready) { if (ready) side.back() }
    DisposableEffect(Unit) { onDispose { side.away() } }
}

/**
 * The computer's screen on the phone.
 * The computer's screen or one program: tap = click, double tap = double click, one finger drag = scroll,
 * hold then drag = mouse drag, hold = right click. "Mouse mode" (in the bar): drag = mouse drag, hold = right click.
 * Two fingers: pinch = zoom (around the fingers), move = move the zoomed picture (or scroll at normal size),
 * double tap with two fingers = normal size.
 * The separate browser, when the computer supports touches: taps and drags are real touches (a drag scrolls the page).
 * It looks like a browser on the phone (BrowserBar.kt), and the page follows the size of the space it has.
 * When both sides can, the page isn't a picture: the phone draws a live copy of it (LiveWeb.kt), in the same place.
 * [start]: the browser's first page, if not its usual one. [sides]: the browser's other half, with the tabs that the phone draws by
 * itself (BrowserScreen.kt). While one of those is seen, this one isn't on the screen, and its tabs wait.
 * [onBrowse]: opens this address in the separate browser, in place of this screen. [onList]: shows the program as a list (ProgramScreen.kt).
 * With a [target], only that program (or the separate browser) is shown and controlled, and the computer's
 * screen and mouse are left alone.
 */
@Composable
fun RemoteScreen(s: Session, target: RemoteTarget?, start: String? = null, sides: Browsers? = null,
                 onBrowse: ((String) -> Unit)? = null, onList: (() -> Unit)? = null, onClose: () -> Unit) {
    val b = App.bridge
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    var reopen by remember { mutableIntStateOf(0) }
    var monitor by remember { mutableIntStateOf(-1) }
    var profile by remember { mutableStateOf("auto") }
    var restoreCursor by remember { mutableStateOf(false) }
    val client = remember(s, reopen) { ScreenClient(s) }
    // Most of this screen's state is in these two, and not in variables here: this function is close to the most that R8 can handle.
    val everyday = remember { EverydayPick(target?.tab) }
    val st = remember(client) { StreamState(everyday.tab) }
    /** They are shown themselves, and not copies of their pages. */
    val takes = target?.tab != null && !target.copy
    /** The stream that ended (or never opened) while this screen stayed. */
    var over by remember { mutableStateOf<ScreenClient?>(null) }
    var status by remember { mutableStateOf(if (target == null) "מתחבר למסך המחשב…" else "פותח את ${target.title}…") }
    /** The separate browser's page, and how taps reach the program ("uia" / "window"). */
    var pageUrl by remember { mutableStateOf("") }
    var pageTitle by remember { mutableStateOf("") }
    /** The bookmarks, history, recent tabs or downloads are shown over the page (one of PAGES_…). */
    var pages by remember { mutableStateOf<Int?>(null) }
    /** Picked there when nothing was behind the picture any more: the browser opens again with this address. */
    var openNext by remember { mutableStateOf(start) }
    /** The address is open for typing, "find in page" is open, the tabs are shown, the lock was tapped. */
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
    val shown = sides?.phoneShown != true
    /** Seen like an app (Browsers). */
    val bare = sides?.bare == true
    /** The separate browser's tabs, as the computer reports them. */
    var tabs by remember { mutableStateOf(emptyList<BrowserTab>()) }
    var mode by remember { mutableStateOf("") }
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var fps by remember { mutableIntStateOf(0) }
    var bar by remember { mutableStateOf(true) }
    var keyboard by remember { mutableStateOf(false) }
    val keysHolder = remember { RemoteKeysHolder() }
    var menu by remember { mutableStateOf("") }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var mouseMode by remember { mutableStateOf(b.store.remoteMouseMode) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val isBrowser = target?.browser == true
    /** The computer tells what a browser's screen needs, and the page follows the size of this one (PROTOCOL.md section 7, "web"). */
    val web = isBrowser && s.has("web")
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(PageState()) }
    var found by remember { mutableStateOf<Found?>(null) }
    var choices by remember { mutableStateOf<Choices?>(null) }
    /** A file that just arrived on the computer. */
    var arrived by remember { mutableStateOf<Download?>(null) }
    /** How each tab looked when it was last seen, for the screen of tabs. */
    val pictures = sides?.computer?.pictures ?: remember { mutableStateMapOf() }
    /** The kind of text field that was tapped in the page ("" = none any more), and a count of these news. */
    var field by remember { mutableStateOf("") }
    var fieldNews by remember { mutableIntStateOf(0) }
    /** The keyboard opened because of a field, and closes with it. Opened from the menu, it stays. */
    var keyboardOfField by remember { mutableStateOf(false) }
    /** Pulling down to refresh: the page allows it for this finger, how far it came (pixels), and the page is refreshing. */
    var pullAllowed by remember { mutableStateOf(false) }
    var pulled by remember { mutableFloatStateOf(0f) }
    var refreshing by remember { mutableStateOf(false) }
    var lastBack by remember { mutableLongStateOf(0L) }
    /** The computer turns our taps and drags into real touches on the page (PROTOCOL.md section 7, "touch"). */
    val browserTouch = isBrowser && s.has("touch")
    /** The computer understands the second half of a double click ("after"). */
    val dbl = s.has("dbl")

    /** The copy, while it is what the user sees. */
    fun copyShown(): LiveWeb? = st.copy?.takeIf { st.copyDrawn && over !== client }

    /** Opens the browser again (nothing is behind the picture any more), with this address or its first page. */
    fun openAgain(url: String?) {
        // The user's own tab is still where it was. Its address would load it anew, without what was written in it.
        openNext = if (takes && url == pageUrl) null else url
        if (takes && url == pageUrl) tabs.firstOrNull { it.active }?.id?.toIntOrNull()?.let { if (it in st.taken) everyday.tab = it }
        tabs = emptyList()
        version = 0
        bitmap = null
        status = "פותח את ${target?.title}…"
        reopen++
    }

    fun closeFind() {
        finding = false
        found = null
        client.input("find", extra = { put("s", "") })
    }

    /** Ends the computer's browser. When the phone's own has tabs, those are seen then; otherwise the whole screen closes. */
    fun leave() { if (sides?.endComputer() != true) onClose() }

    /** A small copy of the picture, for the screen of tabs. */
    fun keepPicture(tab: String?) {
        copyShown()?.let { w -> if (tab != null) w.small(300)?.let { pictures[tab] = it }; return }
        val bmp = bitmap ?: return
        if (tab == null || version == 0) return
        pictures[tab] = Bitmap.createScaledBitmap(bmp, 300, maxOf(1, 300 * bmp.height / bmp.width), true)
    }

    /** Leaves. The tabs stay, when the computer can keep them. */
    fun exit() {
        keepPicture(tabs.firstOrNull { it.active }?.id)
        onClose()
    }

    /** As in a browser on the phone: back closes what is open over the page, then goes back in it, and at last leaves. */
    fun back() {
        val now = System.currentTimeMillis()
        val tab = tabs.firstOrNull { it.active }
        val all = sides?.tabs?.size ?: tabs.size
        when {
            editing -> editing = false
            !web || over === client -> leave()
            finding -> closeFind()
            page.back -> client.input("back")
            // Opened by a link of another tab: it closes, and that one is shown again.
            tab?.child == true && tabs.size > 1 -> client.input("tab-close", extra = { put("tab", tab.id) })
            // Like an app: only what the icon opened closes, and the home screen is seen again. The other tabs stay for later.
            sides != null && bare && all > 1 -> {
                sides.bare = false
                if (tabs.size > 1 && tab != null) client.input("tab-close", extra = { put("tab", tab.id) }) else if (!sides.closeComputer()) onClose()
                (ctx as? Activity)?.moveTaskToBack(true)
            }
            sides?.keeps == true -> exit()
            // The last one here, and there are others that the phone draws by itself: only this one closes.
            tabs.size <= 1 && all > tabs.size -> leave()
            // Leaving closes all the tabs: not by one press too many.
            all > 1 && now - lastBack > 2500 -> {
                lastBack = now
                Toast.makeText(ctx, "לחיצה נוספת תסגור את הדפדפן, עם $all הכרטיסיות", Toast.LENGTH_SHORT).show()
            }
            else -> onClose()
        }
    }

    BackHandler(enabled = shown) { back() }

    /** The page's size for the space it has here, in page pixels, as a phone's browser would lay it out. */
    fun pageSize(): Pair<Int, Int> {
        val w = viewSize.width / density
        // The computer lays out at least 320 wide: on a narrower phone the height grows by the same ratio, so the picture
        // still fills the space.
        return w.roundToInt() to (viewSize.height / density * (maxOf(w, 320f) / w)).roundToInt()
    }

    // The screen stays on.
    if (shown) DisposableEffect(Unit) {
        val win = (ctx as Activity).window
        win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // Full screen. For the browser that is done around both of its halves.
    if (sides == null) DisposableEffect(Unit) {
        val win = (ctx as Activity).window
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        if (OldAndroid.here) OldAndroid.fullScreen(win, true)
        onDispose {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            if (OldAndroid.here) OldAndroid.fullScreen(win, false)
        }
    }

    // While browsing, the computer isn't taken off its own network (also not for a big file).
    if (isBrowser) DisposableEffect(s) {
        s.browsing.incrementAndGet()
        onDispose { s.browsing.decrementAndGet() }
    }

    // Leaving (or reopening) always ends the stream, also while it is still opening.
    DisposableEffect(client) {
        onDispose {
            client.close()
            st.copy?.close()
        }
    }

    LaunchedEffect(client) {
        page = PageState()
        choices = null
        pulled = 0f
        var frames = 0
        var lastFrame = 0L
        var lastSecond = System.currentTimeMillis()
        // A frame is acknowledged only once it is drawn, so frames don't pile up while drawing lags behind.
        client.manualAck = true
        client.onFrame = { seq, w, h, tiles ->
            // Decode on the link thread, draw on the main thread (in order; every frame, since tiles are changes).
            val decoded = tiles.mapNotNull { t -> BitmapFactory.decodeByteArray(t.jpeg, 0, t.jpeg.size)?.let { t to it } }
            main.post {
                try {
                    var bmp = bitmap
                    if (bmp == null || bmp.width != w || bmp.height != h) {
                        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bitmap = bmp
                    }
                    val c = android.graphics.Canvas(bmp!!)
                    for ((t, tb) in decoded) {
                        c.drawBitmap(tb, t.x.toFloat(), t.y.toFloat(), null)
                        tb.recycle()
                    }
                    version++
                    st.copyDrawn = false
                    lastFrame = seq
                    frames++
                    val now = System.currentTimeMillis()
                    if (now - lastSecond >= 1000) { fps = frames; frames = 0; lastSecond = now }
                    if (status.isNotEmpty()) status = ""
                } finally {
                    client.ack(seq)
                }
            }
        }
        client.onClosed = { why -> main.post { status = "השיתוף הסתיים: $why"; over = client } }
        client.onInfo = { ev ->
            main.post {
                // Nobody is here to draw it any more (LiveWeb.onGone), and this tab doesn't know that yet.
                ev.optJSONObject("live")?.let {
                    st.copyState = CopyState.of(it)
                    if (st.copyState.on && st.copy == null) client.input("live", extra = { put("on", false) })
                }
                ev.optString("url").takeIf { it.isNotEmpty() }?.let {
                    pageTitle = ev.optString("title")
                    pageUrl = it
                }
                ev.optJSONObject("page")?.let { page = PageState.of(it) }
                if (ev.optBoolean("stopped")) st.stopped = true
                ev.optString("untaken").takeIf { it.isNotEmpty() }?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
                ev.optJSONObject("find")?.let { found = Found.of(it) }
                ev.optJSONObject("select")?.let { choices = Choices.of(it) }
                ev.optJSONObject("file")?.let {
                    if (it.optBoolean("err")) Toast.makeText(ctx, "הקובץ לא נמסר לאתר. אפשר לנסות שוב.", Toast.LENGTH_LONG).show()
                    else st.fileAsk = FileAsk.of(it)
                }
                ev.optJSONObject("date")?.let { st.dateAsk = DateAsk.of(it) }
                if (ev.has("edit")) { field = ev.optString("edit"); fieldNews++ }
                if (ev.has("pull")) { pullAllowed = ev.optBoolean("pull"); if (!pullAllowed) pulled = 0f }
                // A newer computer tells it to the whole app (BrowserDownloads), and not to this screen.
                if (!s.has("dl")) ev.optJSONObject("download")?.let {
                    val d = BrowserPages.download(it)
                    when (d.state) {
                        "run" -> Toast.makeText(ctx, "יורד למחשב: ${d.name}", Toast.LENGTH_SHORT).show()
                        "done" -> arrived = d
                        else -> Toast.makeText(ctx, "ההורדה לא הושלמה: ${d.name}", Toast.LENGTH_LONG).show()
                    }
                }
                ev.optString("mode").takeIf { it.isNotEmpty() }?.let { mode = it }
                if (ev.has("admin")) st.blocked = if (!ev.optBoolean("admin")) null else {
                    val name = ev.optString("title").let { if (it.length > 60) it.take(60) + "…" else it }
                    "החלון הפעיל במחשב" + (if (name.isEmpty()) "" else " ($name)") + " רץ כמנהל, ולכן ווינדוס לא מאפשר לשלוט בו מכאן."
                }
                ev.optJSONArray("tabs")?.let { arr ->
                    val before = tabs.firstOrNull { it.active }?.id
                    val now = (0 until arr.length()).map { i ->
                        val t = arr.getJSONObject(i)
                        BrowserTab(t.optString("id"), t.optString("title"), t.optString("url"), t.optBoolean("active"), t.optBoolean("child"))
                    }
                    if (before != null && now.none { it.id == before && it.active }) {
                        // Another tab is shown from now on: the picture is still of the one before, and so are these.
                        if (now.any { it.id == before }) keepPicture(before)
                        choices = null
                        st.dateAsk = null
                        finding = false
                        found = null
                        if (keyboardOfField) keyboard = false
                    }
                    pictures.keys.retainAll(now.map { it.id }.toSet())
                    tabs = now
                }
            }
        }
        // It gets ready while the computer opens the browser. Without the component on this phone there are pictures, as always.
        val ready = CompletableDeferred<Boolean>()
        // Pages are pictures by the settings, and there are sites for which the user chose a copy.
        val copyWanted = b.store.sites.list().any { (_, w) -> w.own && w.way == BrowserWay.LIVE }
        val drawer = if (!FastWeb.copies || !web || !browserTouch || !s.has("tabs") || !s.has("live") || b.store.browserWay == BrowserWay.PICTURE && !copyWanted
                || sides?.computerPicture == true) null
            else runCatching { LiveWeb(ctx) { t, o -> client.input(t, extra = { for (k in o.keys()) put(k, o.get(k)) }) } }.getOrNull()
        drawer?.run {
            st.copy = this
            whenReady { ready.complete(it) }
            var drawnPage = ""
            onZoom = { st.copyLarge = it }
            onDrawn = { seq ->
                // Another page begins at its normal size, as in any browser. The same one that was taken anew stays as it was.
                val now = tabs.firstOrNull { it.active }?.id + " " + pageUrl.substringBefore('#')
                if (st.copyLarge && now != drawnPage) normalSize()
                drawnPage = now
                // Drawing a page takes a while, and pictures may have taken its place meanwhile.
                if (seq > lastFrame) {
                    st.copyDrawn = true
                    // A picture from before must not show up later, nor stay enlarged. The next one comes whole.
                    bitmap = null
                    scale = 1f
                    pan = Offset.Zero
                }
                if (over !== client) status = ""
            }
            onPull = { px, up ->
                if (!refreshing) {
                    pulled = if (up) 0f else px
                    if (up && px >= PULL_DP * density) { client.input("reload"); refreshing = true }
                }
            }
            onGone = { st.copy = null; st.copyLarge = false; pulled = 0f }
        }

        fun noCopy() {
            st.copy?.close()
            st.copy = null
        }

        try {
            // The separate browser's page is laid out for the space under its bars: wait until that space is known.
            // While a tab of the phone's own is seen, this one has the same space as that.
            val pageH = if (isBrowser) snapshotFlow { if (viewSize.height > 0 || sides?.phoneShown != true) viewSize else sides?.area ?: viewSize }.first { it.height > 0 }
                .also { if (viewSize.height == 0) viewSize = it }.height else 0
            if (drawer != null) {
                // Asked for only when it can really be drawn here. Too old, or it doesn't even open: pictures.
                if (withTimeoutOrNull(8000) { ready.await() } != true) noCopy()
                else client.offerLive(withContext(Dispatchers.IO) { b.store.liveFiles(s.peerFp) })?.let { drawer.attach(it) }
            }
            withContext(Dispatchers.IO) {
                if (isBrowser) b.ensureInternet(s) else b.ensureFastLink(s)
                client.open(monitor, profile, restoreCursor) {
                    // Wider than twice this screen is never needed, even zoomed in.
                    if (profile == "auto") put("maxw", 2 * ctx.resources.displayMetrics.widthPixels)
                    when {
                        web -> {
                            val (vw, vh) = pageSize()
                            put("browser", true).put("vw", vw).put("vh", vh).put("ui", true).put("touch", true).put("tabs", true).put("ask", true)
                            if (sides?.keeps == true) put("keep", true)
                        }
                        isBrowser -> {
                            // The page is laid out for this phone's screen, as a phone browser would.
                            // The computer lays out at least 320 wide: on a narrower phone the height grows by the same
                            // ratio, so the picture still fills the space under the bars.
                            val vw = config.screenWidthDp
                            val vh = (pageH / density) * (maxOf(vw, 320) / vw.toFloat())
                            put("browser", true).put("vw", vw).put("vh", vh.roundToInt())
                            if (browserTouch) put("touch", true)
                            if (s.has("tabs")) put("tabs", true)
                        }
                        target?.window != null -> put("window", target.window)
                    }
                    if (target?.pc != null) {
                        put("pc", target.pc)
                        everyday.tab?.let { put("tab", it).put("copy", target.copy) }
                    }
                }
            }
            mode = client.mode
            if (client.admin) st.blocked = ADMIN_PROGRAM
            // Not what was asked then, if the space changed while it was opening: the next lines compare it with the space now.
            if (web) st.asked = 0 to 0
            if (client.live == null) noCopy()
            // It may be there already, and then nothing else comes to take this away.
            if (!st.copyDrawn) status = if (st.copy != null) "ממתין לדף…" else "ממתין לתמונה…"
        } catch (e: Exception) {
            status = "השיתוף לא נפתח: ${com.btbridge.app.core.Heb.of(e)}"
            over = client
        }
    }

    // A link from another app (LinkActivity). Sent only once the computer is listening: with its first list of tabs or picture.
    val link by Links.pending.collectAsState()
    LaunchedEffect(client, link, shown) {
        val l = link
        // Links open in the separate browser: another screen takes the place of this one for them.
        if (l == null || !isBrowser || target?.pc != null || !shown || l.fp != s.peerFp) return@LaunchedEffect
        // The browser that opened for this link stays with it, also when a faster connection came meanwhile.
        val other = sides != null && l !== sides.firstLink
        if (other && l.home) { tabsOpen = false; scanning = false; pages = null; menu = ""; info = false; editing = false; keyboard = false }
        if (sides != null && other && over !== client && sides.pickHome(l)) {
            Links.pending.compareAndSet(l, null)
            return@LaunchedEffect
        }
        if (sides != null && other && !l.picture && !l.there && sides.opensFast(l.url)) {
            if (Links.pending.compareAndSet(l, null)) { sides.opening(l, sides.phone); sides.openFast(l.url) }
            return@LaunchedEffect
        }
        if (over === client) {
            // Nothing is behind this picture any more: open the browser again, and this starts over with it.
            openAgain(null)
            return@LaunchedEffect
        }
        // Opened just now, for this link: it takes the place of the first page. Otherwise it gets a tab of its own.
        val fresh = tabs.isEmpty() && version == 0
        snapshotFlow { tabs.isNotEmpty() || version > 0 }.first { it }
        if (!Links.pending.compareAndSet(l, null)) return@LaunchedEffect
        // Or they are the tabs that the computer kept.
        val first = fresh && client.kept == 0
        sides?.opening(l, sides.computer, first)
        client.input(if (first || !s.has("tabs") || tabs.size >= BrowserTab.MOST) "navigate" else "tab-new", extra = { put("url", l.url) })
        // The browser was already open, with copies of the pages: this one tab turns to pictures once it is there.
        // Not in this effect: it ends as soon as the link was taken.
        if (l.picture && st.copy != null) scope.launch {
            delay(1200)
            client.input("live", extra = { put("on", false) })
        }
    }

    LaunchedEffect(client, openNext) {
        val url = openNext ?: return@LaunchedEffect
        snapshotFlow { tabs.isNotEmpty() || version > 0 }.first { it }
        openNext = null
        // The computer kept the tabs: this one gets its own, or is there already.
        if (client.kept > 0 && url == pageUrl) return@LaunchedEffect
        client.input(if (client.kept > 0 && tabs.size < BrowserTab.MOST) "tab-new" else "navigate", extra = { put("url", url) })
    }

    // The phone turned, its keyboard opened, or the bar was hidden: the page gets the new size. Not for what only covers it.
    val covered = editing || scanning || tabsOpen || pages != null || !shown

    // What the other half of the browser may ask for.
    if (sides != null) SideEffect {
        val side = sides.computer
        // Until the computer tells which tabs there are, they are those that were here before.
        if (tabs.isEmpty() && (version == 0 && over !== client || s.closed)) side.away()
        else {
            side.tabs = tabs
            side.pick = { id -> if (tabs.none { it.id == id && it.active }) client.input("tab-select", extra = { put("tab", id) }) }
            side.close = { id -> if (tabs.size > 1 || !sides.closeComputer()) client.input("tab-close", extra = { put("tab", id) }) }
        }
        side.open = { url, _ ->
            when {
                over === client -> openAgain(url)
                // Still opening: nobody is listening there yet.
                tabs.isEmpty() && version == 0 -> openNext = url
                s.has("tabs") && tabs.size < BrowserTab.MOST -> client.input("tab-new", extra = { if (url != null) put("url", url) })
                url != null -> client.input("navigate", extra = { put("url", url) })
            }
        }
        side.leaving = {
            keepPicture(tabs.firstOrNull { it.active }?.id)
            keyboard = false
            tabsOpen = false
            scanning = false
            editing = false
            menu = ""
        }
        sides.settle(side)
    }
    if (sides != null) KeptHalf(sides.computer, tabs.isNotEmpty())
    // Nobody sees the computer's tabs: they go on there, and the link is free for the phone's own browser.
    if (web && s.has("live")) LaunchedEffect(client, shown, st.asked == null) {
        if (st.asked != null) client.input("rest", extra = { put("on", !shown) })
    }

    // The next page after one that was seen as pictures because of a film: a copy again. And what is missing in the copy of this one?
    val seenTab = tabs.firstOrNull { it.active }
    val seenPage = (seenTab?.id ?: "") to (seenTab?.address ?: "")
    fun asPicture() {
        st.pictureFor[seenPage.first] = seenPage.second
        client.input("live", extra = { put("on", false) })
    }

    /** The page of another site: this one belongs in the phone's own browser. Not within a site: whoever has it open here chose that. */
    fun belongsFast(from: String, to: String) = sides?.canFast == true && target?.pc == null && !b.store.fastBroken &&
        b.store.siteRules.way(to) == BrowserWay.FAST && WebAddress.siteOf(from) != WebAddress.siteOf(to)

    /** An address that was typed or picked: false when it opened in the phone's own browser. */
    fun opensHere(typed: String): Boolean {
        val to = WebAddress.of(typed)
        if (sides == null || !belongsFast(pageUrl, to)) return true
        sides.openFast(to, seenPage.first)
        return false
    }

    LaunchedEffect(client, seenPage) {
        st.missing = null
        val (tab, address) = seenPage
        if (sides != null && shown && BrowserPages.isWeb(address)) {
            // A tab that a link opened came from the page that was seen before it.
            val from = st.pageBefore.put(tab, address) ?: if (seenTab?.child == true) st.pageBefore[""] ?: "" else ""
            st.pageBefore[""] = address
            val now = System.currentTimeMillis()
            val here = tab to WebAddress.siteOf(address)
            // Going back may lead to a page that sends on to this one again at once: then it stays here.
            if (BrowserPages.isWeb(from) && belongsFast(from, address) && now - (st.wentFast[here] ?: 0L) > 10_000) {
                st.wentFast[here] = now
                val only = seenTab?.child == true && tabs.size > 1
                // The list of tabs has only the beginning of a long address.
                sides.openFast(pageUrl.takeIf { it.startsWith(address) } ?: seenTab?.url ?: address, tab.takeIf { !only })
                Toast.makeText(ctx, "האתר נפתח במצב מהיר, " + whyThisWay(address), Toast.LENGTH_SHORT).show()
                // This tab stays where it was. One that only led there has nothing to show.
                if (only) client.input("tab-close", extra = { put("tab", tab) }) else client.input("back")
                return@LaunchedEffect
            }
        }
        when {
            st.copy != null && BrowserPages.isWeb(address) && b.store.siteRules.picture(address) -> asPicture()
            st.pictureFor[tab].let { it != null && it != address } -> {
                st.pictureFor.remove(tab)
                client.input("live", extra = { put("on", true) })
            }
        }
    }

    LaunchedEffect(client, seenPage, st.copyState.missing) {
        val what = st.copyState.missing ?: return@LaunchedEffect
        if (sides == null || seenPage in st.offered) return@LaunchedEffect
        delay(700) // it may be passing by, or belong to the page before this one
        st.offered += seenPage
        val site = WebAddress.siteOf(seenPage.second)
        when (b.store.filmWay(site)) {
            BrowserWay.PICTURE -> {
                asPicture()
                Toast.makeText(ctx, "הדף מוצג כתמונה, כמו שבחרת באתר הזה", Toast.LENGTH_SHORT).show()
            }
            BrowserWay.FAST -> if (sides.canFast) {
                sides.openFast(pageUrl, seenPage.first)
                Toast.makeText(ctx, "הדף נפתח במצב מהיר, כמו שבחרת באתר הזה", Toast.LENGTH_SHORT).show()
            } else st.missing = what
            else -> st.missing = what
        }
    }
    LaunchedEffect(client, viewSize, covered, st.asked == null) {
        if (!web || covered || st.asked == null || viewSize.width <= 0 || viewSize.height <= 0) return@LaunchedEffect
        delay(150) // the keyboard is still sliding
        val size = pageSize()
        if (size == st.asked) return@LaunchedEffect
        st.asked = size
        client.input("size", extra = { put("vw", size.first).put("vh", size.second) })
    }

    // The phone keyboard opens for a field that was tapped, and closes when the field lost the focus.
    LaunchedEffect(fieldNews) {
        if (fieldNews == 0) return@LaunchedEffect
        if (field.isEmpty()) {
            delay(200) // going from field to field: the next one is on its way
            if (keyboardOfField) keyboard = false
        } else if (!covered && !finding) {
            keyboardOfField = true
            val v = keysHolder.view
            if (keyboard && v != null) v.renew(field) else keyboard = true
        }
    }

    // What else is open in the everyday browser: read again each time that the tabs are shown.
    LaunchedEffect(s, tabsOpen) {
        val pc = target?.pc
        if (pc == null || !tabsOpen) return@LaunchedEffect
        everyday.tabs = null
        everyday.error = null
        try {
            val all = withContext(Dispatchers.IO) { EverydayTabs.of(s) }
            everyday.tabs = all.browsers.firstOrNull { it.id == pc }?.tabs.orEmpty()
        } catch (e: Exception) {
            everyday.error = com.btbridge.app.core.Heb.of(e)
        }
    }

    fun pickOnComputer(t: EverydayTab) {
        tabsOpen = false
        when {
            // Its page again, in the background, as the one that is shown now was opened.
            !takes -> sides?.openComputer(t.url) ?: client.input("tab-new", extra = { put("url", t.url) })
            over !== client && s.has("pctab") -> { st.taken += t.id; client.input("tab-take", extra = { put("tab", t.id.toString()) }) }
            // Nothing is open any more, or an older computer: it can take a tab only when it opens.
            else -> { openAgain(null); everyday.tab = t.id }
        }
    }

    // What was asked about the page that isn't there any more.
    LaunchedEffect(page.away) {
        if (!page.away) return@LaunchedEffect
        choices = null
        st.dateAsk = null
        st.fileAsk = null
        keyboard = false
        if (finding) closeFind()
    }

    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        withTimeoutOrNull(2000) { snapshotFlow { page.loading }.first { it } }
        withTimeoutOrNull(20_000) { snapshotFlow { page.loading }.first { !it } }
        refreshing = false
    }

    LaunchedEffect(arrived) {
        if (arrived == null) return@LaunchedEffect
        delay(12_000)
        arrived = null
    }

    /**
     * Where the picture is in a space of [w]×[h]: its scale, left and top. A page that follows the size of this screen
     * always fills the width from the top, so until its new size arrives it is only cut, and doesn't shrink for a moment.
     */
    fun place(bmp: Bitmap, w: Float, h: Float): Triple<Float, Float, Float> {
        if (web) {
            val k = w / bmp.width * scale
            return Triple(k, (w - bmp.width * k) / 2 + pan.x, (h - h * scale) / 2 + pan.y)
        }
        val k = minOf(w / bmp.width, h / bmp.height) * scale
        return Triple(k, (w - bmp.width * k) / 2 + pan.x, (h - bmp.height * k) / 2 + pan.y)
    }

    /** Screen point → frame pixel. */
    fun toFrame(p: Offset): Offset? {
        val bmp = bitmap ?: return null
        if (viewSize.width == 0) return null
        val (k, left, top) = place(bmp, viewSize.width.toFloat(), viewSize.height.toFloat())
        return Offset(((p.x - left) / k).coerceIn(0f, bmp.width - 1f), ((p.y - top) / k).coerceIn(0f, bmp.height - 1f))
    }

    fun send(type: String, p: Offset?, extra: (org.json.JSONObject.() -> Unit)? = null) {
        // Nothing is shown yet, or the copy just gave way to pictures: there is nothing that was meant.
        val f = if (p == null) Offset.Zero else toFrame(p) ?: return
        client.input(type, f.x.toDouble(), f.y.toDouble(), extra)
    }

    fun key(k: String, mods: List<String>) = client.input("key", extra = { put("k", k).put("mods", JSONArray(mods)) })

    /** The zoomed picture may move only as far as it still covers the screen (or stays centred where it is smaller). */
    fun clampPan(p: Offset, sc: Float): Offset {
        val bmp = bitmap ?: return Offset.Zero
        if (viewSize.width == 0) return Offset.Zero
        if (web) {
            val x = viewSize.width * (sc - 1) / 2
            val y = viewSize.height * (sc - 1) / 2
            return Offset(p.x.coerceIn(-x, x), p.y.coerceIn(-y, y))
        }
        val base = minOf(viewSize.width / bmp.width.toFloat(), viewSize.height / bmp.height.toFloat())
        val mx = maxOf(0f, (bmp.width * base * sc - viewSize.width) / 2)
        val my = maxOf(0f, (bmp.height * base * sc - viewSize.height) / 2)
        return Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
    }

    /** Zooms by [z], keeping the point under [c] (the fingers) in place. */
    fun zoomBy(z: Float, c: Offset) {
        val ns = (scale * z).coerceIn(1f, 6f)
        if (ns < 1.02f) { scale = 1f; pan = Offset.Zero; return }
        val zr = ns / scale
        val center = Offset(viewSize.width / 2f, viewSize.height / 2f)
        pan = clampPan((c - center) * (1 - zr) + pan * zr, ns)
        scale = ns
    }

    fun resetZoom() { scale = 1f; pan = Offset.Zero }

    /** Finger travel (screen pixels) for one wheel notch: about 100 pixels of the computer, so the content follows the finger. */
    fun notchPx(): Float {
        val bmp = bitmap
        if (bmp == null || viewSize.width == 0) return 30 * density
        val k = minOf(viewSize.width / bmp.width.toFloat(), viewSize.height / bmp.height.toFloat()) * scale
        val ms = client.monitors
        val m = ms.firstOrNull { it.optInt("i") == monitor } ?: ms.firstOrNull { it.optBoolean("primary") } ?: ms.firstOrNull()
        val realW = m?.optInt("w")?.takeIf { it >= bmp.width } ?: bmp.width
        return (100f * bmp.width / realW * k).coerceIn(12 * density, 60 * density)
    }

    /** A short buzz: the long press turned into a mouse drag / right click. */
    fun buzz() {
        runCatching {
            val v = ctx.service<Vibrator>() ?: return@runCatching
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(30)
        }
    }

    val keysMenu: @Composable () -> Unit = {
        DropdownMenu(menu == "keys", { menu = "" }) {
            keys.forEach { (label, k) -> DropdownMenuItem(text = { Text(label) }, onClick = { menu = ""; key(k.first, k.second) }) }
        }
    }
    val qualityMenu: @Composable () -> Unit = {
        DropdownMenu(menu == "quality", { menu = "" }) {
            listOf("auto" to "איכות אוטומטית (לפי החיבור)", "sharp" to "חד", "fast" to "מהיר").forEach { (p, label) ->
                DropdownMenuItem(text = { Text((if (profile == p) "✓ " else "") + label) }, onClick = {
                    menu = ""; profile = p; client.configure(profile = p, key = true)
                })
            }
            // The other bar shows this in its line.
            if (isBrowser) Text((if (copyShown() != null) "הדף מצויר בטלפון" else "$fps תמונות/ש'") + " · ${s.linkText}", Modifier.padding(16.dp, 8.dp), fontSize = 12.sp)
        }
    }

    /** Opens or closes the phone keyboard by its button. */
    fun toggleKeyboard() {
        keyboardOfField = false
        // The phone keyboard was closed some other way: one tap opens it again.
        val v = keysHolder.view
        if (keyboard && v != null && !v.imeVisible()) v.show() else keyboard = !keyboard
    }

    /** The bar of the computer's screen and of one program: drawn over the picture. Touches on it never reach the computer. */
    val bars: @Composable (Modifier) -> Unit = { m ->
        Column(m.fillMaxWidth().pointerInput(Unit) {
            // Only here so a touch on an empty part of a bar stops at the bar.
            awaitEachGesture { do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed }) }
        }) {
            if (bar) Row(
                Modifier.fillMaxWidth().background(Color(0xCC111827)).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "סגור", tint = Color.White) }
                // On a narrow phone the buttons scroll sideways; close and hide always stay in view.
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { toggleKeyboard() }) { Icon(Icons.Filled.Keyboard, "מקלדת", tint = Color.White) }
                    IconButton(onClick = {
                        mouseMode = !mouseMode
                        b.store.remoteMouseMode = mouseMode
                        Toast.makeText(ctx, if (mouseMode) "מצב עכבר: גרירה מזיזה את העכבר, החזקה היא קליק ימני"
                            else "גרירה גוללת. החזקה וגרירה מזיזות את העכבר", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Filled.Mouse, if (mouseMode) "מצב עכבר פועל" else "מצב עכבר כבוי",
                            tint = if (mouseMode) Color(0xFF60A5FA) else Color(0xFF9CA3AF))
                    }
                    Box {
                        IconButton(onClick = { menu = "keys" }) { Icon(Icons.Filled.KeyboardCommandKey, "מקשים", tint = Color.White) }
                        keysMenu()
                    }
                    Box {
                        IconButton(onClick = { menu = "quality" }) { Icon(Icons.Filled.HighQuality, "איכות", tint = Color.White) }
                        qualityMenu()
                    }
                    if (target == null) Box {
                        IconButton(onClick = { menu = "monitor" }) { Icon(Icons.Filled.DesktopWindows, "מסך", tint = Color.White) }
                        DropdownMenu(menu == "monitor", { menu = "" }) {
                            client.monitors.forEach { m ->
                                val i = m.optInt("i")
                                DropdownMenuItem(text = { Text("${m.optString("name")}  ${m.optInt("w")}×${m.optInt("h")}") }, onClick = {
                                    menu = ""; monitor = i; client.configure(monitor = i, key = true)
                                })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text((if (restoreCursor) "✓ " else "") + "אל תזיז לי את העכבר במחשב (למסך וירטואלי)") },
                                leadingIcon = { Icon(Icons.Filled.Mouse, null) },
                                onClick = { menu = ""; restoreCursor = !restoreCursor; bitmap = null; reopen++ },
                            )
                        }
                    }
                    if (onList != null) IconButton(onClick = onList) { Icon(Icons.AutoMirrored.Filled.ViewList, "הצג כרשימה", tint = Color.White) }
                    if (onBrowse != null && target?.isWebWindow == true && s.has("pcweb")) IconButton(onClick = {
                        scope.launch {
                            val url = withContext(Dispatchers.IO) {
                                runCatching { s.request(org.json.JSONObject().put("op", "window-url").put("h", target.window)).optString("url") }.getOrDefault("")
                            }
                            if (url.isNotEmpty()) onBrowse(url)
                            else Toast.makeText(ctx, "הכתובת של הדף לא נקראה. אפשר לפתוח את הדפדפן הנפרד ולהקליד אותה.", Toast.LENGTH_LONG).show()
                        }
                    }) { Icon(Icons.Filled.OpenInBrowser, "פתח בדפדפן הנפרד", tint = Color.White) }
                    if (scale > 1.01f) IconButton(onClick = { resetZoom() }) { Icon(Icons.Filled.ZoomOutMap, "גודל רגיל", tint = Color.White) }
                    // How taps reach the program: through accessibility, or as messages straight to its window.
                    val how = when (mode) {
                        "uia" -> " · דרך נגישות"
                        "window" -> " · ישירות לחלון"
                        else -> ""
                    }
                    Text((target?.title?.let { "$it · " } ?: "") + "$fps תמונות/ש' · ${s.linkText}$how" +
                        if (scale > 1.01f) " · ×${"%.1f".format(scale)}" else "",
                        Modifier.padding(horizontal = 6.dp), color = Color(0xFFD1D5DB), fontSize = 12.sp, maxLines = 1)
                }
                IconButton(onClick = { bar = false }) { Icon(Icons.Filled.ExpandLess, "הסתר", tint = Color.White) }
            }
            // Without the bar, the button that brings it back stands over the end of this line.
            st.blocked?.let { AdminNote(it, if (bar) Modifier else Modifier.padding(end = 48.dp)) { st.blocked = null } }
        }
    }

    fun act(a: BrowserAction) {
        when (a) {
            BrowserAction.BACK -> client.input("back")
            BrowserAction.FORWARD -> client.input("forward")
            BrowserAction.RELOAD -> if (over === client) openAgain(pageUrl.ifEmpty { null }) else client.input("reload")
            BrowserAction.STOP -> client.input("stop")
            BrowserAction.STAR -> {
                val (url, title) = pageUrl to pageTitle
                scope.launch {
                    val said = withContext(Dispatchers.IO) {
                        runCatching { if (BrowserPages.add(s, url, title)) "נוסף לסימניות" else "הדף כבר נמצא בסימניות" }
                            .getOrElse { com.btbridge.app.core.Heb.of(it) }
                    }
                    Toast.makeText(ctx, said, Toast.LENGTH_SHORT).show()
                }
            }
            BrowserAction.INFO -> info = true
            BrowserAction.NEW_TAB -> sides?.newTab() ?: client.input("tab-new")
            BrowserAction.BOOKMARKS, BrowserAction.HISTORY, BrowserAction.RECENT, BrowserAction.DOWNLOADS -> {
                keyboard = false
                pages = when (a) {
                    BrowserAction.HISTORY -> PAGES_HISTORY
                    BrowserAction.RECENT -> PAGES_RECENT
                    BrowserAction.DOWNLOADS -> PAGES_DOWNLOADS
                    else -> PAGES_BOOKMARKS
                }
            }
            BrowserAction.SHARE -> sharePage(ctx, pageUrl, pageTitle)
            BrowserAction.HOME_SCREEN ->
                if (HomeSites.supported(ctx)) homeSite = pageUrl to pageTitle
                else Toast.makeText(ctx, "מסך הבית בטלפון הזה לא מקבל סמלים מאפליקציות", Toast.LENGTH_LONG).show()
            BrowserAction.FIND -> { found = null; finding = true }
            BrowserAction.MOBILE -> client.input("mobile", extra = { put("on", !page.mobile) })
            BrowserAction.KEYBOARD -> toggleKeyboard()
            BrowserAction.KEYS -> menu = "keys"
            BrowserAction.QUALITY -> menu = "quality"
            BrowserAction.ZOOM -> copyShown()?.normalSize() ?: resetZoom()
            BrowserAction.HIDE_BAR -> bar = false
            // Chosen by hand: the tab stays a picture on its next pages too.
            BrowserAction.AS_PICTURE -> { st.missing = null; st.pictureFor.remove(seenPage.first); client.input("live", extra = { put("on", false) }) }
            BrowserAction.AS_COPY -> {
                // Whoever goes back from pictures doesn't want them by themselves the next time either.
                b.store.setFilmWay(WebAddress.siteOf(pageUrl), null)
                st.pictureFor.remove(seenPage.first)
                st.offered += seenPage
                client.input("live", extra = { put("on", true) })
            }
            BrowserAction.FAST -> {
                // Whoever goes there by hand doesn't want this site here by itself any more.
                b.store.siteMoved(WebAddress.siteOf(pageUrl), toComputer = false)
                sides?.openFast(pageUrl, seenPage.first)
            }
            BrowserAction.COMPUTER -> {} // it is
            BrowserAction.ALWAYS -> always = pageUrl
            BrowserAction.SIGN_IN -> ctx.startActivity(android.content.Intent(ctx, AppLoginActivity::class.java))
            BrowserAction.EXIT -> exit()
            BrowserAction.CLOSE_ALL -> sides?.closeAll?.invoke()
        }
    }

    if (!shown) return

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            // The separate browser's bar takes its own space, so it doesn't hide the top of the page.
            if (isBrowser && finding) FindBar(found, onFind = { q, step -> client.input("find", extra = { put("s", q).put("step", step) }) }, onClose = { closeFind() })
            else if (isBrowser && bar && !bare) BrowserBar(
                pageUrl, page, if (s.has("tabs")) maxOf(sides?.tabs?.size ?: tabs.size, 1) else null, editing, { editing = it },
                onGo = { if (over === client) openAgain(it) else if (opensHere(it)) client.input("navigate", extra = { put("url", it) }) },
                onScan = if (hasCamera(ctx)) ({ scanning = true }) else null, onInfo = { info = true },
                onTabs = { keyboard = false; keepPicture(tabs.firstOrNull { it.active }?.id); tabsOpen = true },
                onMenu = { menu = "browser" },
                menu = {
                    BrowserMenu(menu == "browser", { menu = "" }, pageUrl, page, web, s.has("pages") && target?.pc == null, s.has("tabs"), sides?.canAdd() ?: (tabs.size < BrowserTab.MOST),
                        zoomed = if (copyShown() != null) st.copyLarge else scale > 1.01f, downloads = target?.pc == null, ways = buildList {
                            if (st.copy != null && st.copyState.possible) add(if (st.copyState.on) BrowserAction.AS_PICTURE else BrowserAction.AS_COPY)
                            if (sides?.canFast == true && BrowserPages.isWeb(pageUrl)) add(BrowserAction.FAST)
                            if (sides != null && target?.pc == null) add(BrowserAction.ALWAYS)
                            if (target?.pc == null && s.has("app")) add(BrowserAction.SIGN_IN)
                        }, home = target?.pc == null, closeAll = sides?.stays == true, act = { act(it) })
                    keysMenu()
                    qualityMenu()
                },
                // An older computer doesn't say when a text field is tapped, so the keyboard has a button.
                extra = { if (!web) IconButton(onClick = { toggleKeyboard() }) { Icon(Icons.Filled.Keyboard, "מקלדת") } },
            )
            st.missing?.let { what ->
                fun chosen(way: BrowserWay) {
                    st.missing = null
                    b.store.setFilmWay(WebAddress.siteOf(seenPage.second), way)
                }
                MissingNote(what, onFast = if (sides?.canFast == true && !b.store.fastBroken) { { chosen(BrowserWay.FAST); sides.openFast(pageUrl, seenPage.first) } } else null,
                    onPicture = { chosen(BrowserWay.PICTURE); asPicture() }, onDismiss = { st.missing = null })
            }
            // Cut at its edges: an enlarged page must not cover the bar.
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { viewSize = it; sides?.area = it; pan = clampPan(pan, scale) }) {
                // Always here while it exists, also under a picture: a component that isn't on the screen doesn't draw.
                st.copy?.let { w ->
                    key(w) {
                        AndroidView({ c -> FrameLayout(c).apply { addView(w, FrameLayout.LayoutParams(-1, -1)) } }, Modifier.fillMaxSize(), onRelease = { it.removeAllViews() })
                    }
                }
                if (copyShown() == null) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Canvas(
                        Modifier.fillMaxSize().background(Color.Black)
                            .pointerInput(client) {
                                val slop = viewConfiguration.touchSlop
                                // The last single tap, for double taps: when it ended, where it was on the phone and on the computer.
                                var tapUp = 0L
                                var tapAt = Offset.Zero
                                var tapFrame: Offset? = null
                                // The last two-finger tap.
                                var twoTapAt = 0L
                                awaitEachGesture {
                                    if (isBrowser && !browserTouch) {
                                        // The separate browser on a computer without touches: as before 0.5.
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val start = down.position
                                        val t0 = System.currentTimeMillis()
                                        var lm = 0 // 0 = undecided, 1 = mouse drag, 2 = two fingers
                                        var held = false
                                        var lastMove = 0L
                                        var wheelAcc = 0f
                                        while (true) {
                                            val waitLong = lm == 0 && !held
                                            val ev = if (waitLong) withTimeoutOrNull(maxOf(1L, 550 - (System.currentTimeMillis() - t0))) { awaitPointerEvent() }
                                            else awaitPointerEvent()
                                            if (ev == null) {
                                                // Held without moving: right click.
                                                held = true
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                send("click", start) { put("b", 1).put("n", 1) }
                                                continue
                                            }
                                            val pressed = ev.changes.filter { it.pressed }
                                            if (pressed.size >= 2 || lm == 2) {
                                                if (lm == 1) send("up", pressed.firstOrNull()?.position ?: start) { put("b", 0) }
                                                lm = 2
                                                if (pressed.isEmpty()) break
                                                val zoom = ev.calculateZoom()
                                                val move = ev.calculatePan()
                                                if (abs(zoom - 1f) > 0.01f || scale > 1.01f) {
                                                    scale = (scale * zoom).coerceIn(1f, 6f)
                                                    pan = if (scale <= 1.01f) Offset.Zero else pan + move
                                                } else {
                                                    // Two fingers at normal size: scroll.
                                                    wheelAcc += move.y
                                                    while (abs(wheelAcc) >= 60f) {
                                                        val dir = if (wheelAcc > 0) 1 else -1
                                                        send("wheel", pressed[0].position) { put("dy", dir) }
                                                        wheelAcc -= 60f * dir
                                                    }
                                                }
                                                ev.changes.forEach { it.consume() }
                                                continue
                                            }
                                            if (pressed.isEmpty()) {
                                                val up = ev.changes.firstOrNull()?.position ?: start
                                                when {
                                                    lm == 1 -> send("up", up) { put("b", 0) }
                                                    !held -> send("click", start) { put("b", 0).put("n", 1) }
                                                }
                                                break
                                            }
                                            val p = pressed[0].position
                                            if (lm == 0 && !held && (p - start).getDistance() > viewConfiguration.touchSlop) {
                                                lm = 1
                                                send("down", start) { put("b", 0) }
                                            }
                                            if (lm == 1 && System.currentTimeMillis() - lastMove > 30) {
                                                send("move", p)
                                                lastMove = System.currentTimeMillis()
                                            }
                                            pressed[0].consume()
                                        }
                                        return@awaitEachGesture
                                    }

                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val start = down.position
                                    val t0 = System.currentTimeMillis()
                                    val mouse = mouseMode && !isBrowser
                                    // 0 = undecided, 1 = mouse drag, 2 = two fingers, 3 = scroll, 4 = touch drag (browser)
                                    var g = 0
                                    var held = false
                                    var last = start
                                    var sentAt = start
                                    var lastSent = 0L
                                    var wheelAcc = 0f
                                    var lastWheel = 0L
                                    // Two fingers.
                                    var t2 = 0L
                                    var zoomAcc = 1f
                                    var zooming = false
                                    var noZoom = false
                                    var twoMoved = 0f
                                    var twoTap = true
                                    // One finger straight down, at normal size: may be pulling the page to refresh it.
                                    var pulling = false

                                    /** Sends what was scrolled so far: in parts of a notch, or whole notches for one program. */
                                    fun wheel(final: Boolean) {
                                        val v = if (target?.window != null) wheelAcc.toInt().toFloat() else wheelAcc
                                        if (abs(v) < (if (final) 0.01f else 0.02f)) return
                                        send("wheel", start) { put("dy", (v * 1000).roundToInt() / 1000.0) }
                                        wheelAcc -= v
                                        lastWheel = System.currentTimeMillis()
                                    }

                                    /** A short tap: a click, or the second half of a double click. */
                                    fun tap() {
                                        val now = System.currentTimeMillis()
                                        val first = tapFrame
                                        if (first != null && t0 - tapUp < DOUBLE_MS && now - tapUp < 500 && (start - tapAt).getDistance() < slop * 3) {
                                            // At the first tap's point, so a slightly moved finger still opens what the first tap hit.
                                            client.input("click", first.x.toDouble(), first.y.toDouble()) {
                                                put("b", 0)
                                                if (dbl) put("n", 2).put("after", true) else put("n", 1)
                                                if (browserTouch) put("touch", true)
                                            }
                                            tapFrame = null
                                            tapUp = 0L
                                        } else {
                                            send("click", start) { put("b", 0).put("n", 1); if (browserTouch) put("touch", true) }
                                            tapFrame = toFrame(start)
                                            tapUp = now
                                            tapAt = start
                                        }
                                    }

                                    while (true) {
                                        val waitLong = g == 0 && !held && !isBrowser
                                        val ev = if (waitLong) withTimeoutOrNull(maxOf(1L, LONG_MS - (System.currentTimeMillis() - t0))) { awaitPointerEvent() }
                                        else awaitPointerEvent()
                                        if (ev == null) {
                                            // Held without moving: right click (mouse mode: now; otherwise on release, or a drag if the finger moves).
                                            held = true
                                            buzz()
                                            if (mouse) send("click", start) { put("b", 1).put("n", 1) }
                                            continue
                                        }
                                        val pressed = ev.changes.filter { it.pressed }
                                        val now = System.currentTimeMillis()
                                        if (pressed.size >= 2 || g == 2) {
                                            if (g != 2) {
                                                // A second finger: end what the first one was doing.
                                                when (g) {
                                                    1 -> send("up", last) { put("b", 0) }
                                                    3 -> wheel(true)
                                                    4 -> send("up", last) { put("touch", true) }
                                                }
                                                g = 2
                                                pulling = false
                                                pulled = 0f
                                                t2 = now
                                                wheelAcc = 0f
                                            }
                                            if (pressed.isEmpty()) {
                                                wheel(true)
                                                // Two quick two-finger taps: back to normal size.
                                                if (twoTap && now - t2 < 300) {
                                                    if (now - twoTapAt < 500) { resetZoom(); twoTapAt = 0L } else twoTapAt = now
                                                }
                                                break
                                            }
                                            val z = ev.calculateZoom()
                                            val move = ev.calculatePan()
                                            val c = ev.calculateCentroid(useCurrent = true)
                                            twoMoved += move.getDistance()
                                            zoomAcc *= z
                                            if (twoMoved > slop || abs(zoomAcc - 1f) > 0.04f) twoTap = false
                                            if (zooming) zoomBy(z, c)
                                            else if (!noZoom && abs(zoomAcc - 1f) > 0.08f) { zooming = true; zoomBy(zoomAcc, c) }
                                            if (zooming || scale > 1.01f) {
                                                pan = clampPan(pan + move, scale)
                                            } else {
                                                // Two fingers at normal size: scroll, as with one. A clear scroll doesn't turn into a zoom.
                                                if (twoMoved > slop * 3) noZoom = true
                                                wheelAcc += move.y / notchPx()
                                                if (now - lastWheel >= EVERY_MS) wheel(false)
                                            }
                                            ev.changes.forEach { it.consume() }
                                            continue
                                        }
                                        if (pressed.isEmpty()) {
                                            val up = ev.changes.firstOrNull()?.position ?: last
                                            when (g) {
                                                1 -> { if (up != sentAt) send("move", up); send("up", up) { put("b", 0) } }
                                                3 -> wheel(true)
                                                4 -> {
                                                    if (up != sentAt) send("move", up) { put("touch", true) }
                                                    send("up", up) { put("touch", true) }
                                                    if (pulling && pullAllowed && pulled >= PULL_DP * density) {
                                                        client.input("reload")
                                                        refreshing = true
                                                    }
                                                    pulled = 0f
                                                    pullAllowed = false
                                                }
                                                else -> when {
                                                    held && mouse -> {} // the right click already went out
                                                    held -> send("click", start) { put("b", 1).put("n", 1) }
                                                    else -> tap()
                                                }
                                            }
                                            break
                                        }
                                        val p = pressed[0].position
                                        if (g == 0 && !(held && mouse) && (p - start).getDistance() > slop) {
                                            pulling = web && scale <= 1.01f && !refreshing && p.y - start.y > abs(p.x - start.x)
                                            pullAllowed = false // the computer answers for each finger that comes down
                                            g = when {
                                                browserTouch -> { send("down", start) { put("touch", true) }; 4 }
                                                held || mouse -> { send("down", start) { put("b", 0) }; 1 }
                                                else -> 3
                                            }
                                            last = p
                                        }
                                        if (pulling) pulled = if (pullAllowed) maxOf(0f, p.y - start.y) else 0f
                                        when (g) {
                                            1, 4 -> if (now - lastSent >= EVERY_MS) {
                                                if (g == 4) send("move", p) { put("touch", true) } else send("move", p)
                                                sentAt = p
                                                lastSent = now
                                            }
                                            3 -> {
                                                // Finger down = the content moves down with it = wheel up (dy positive).
                                                wheelAcc += (p.y - last.y) / notchPx()
                                                if (now - lastWheel >= EVERY_MS) wheel(false)
                                            }
                                        }
                                        last = p
                                        pressed[0].consume()
                                    }
                                }
                            }
                    ) {
                        version.let { }
                        val bmp = bitmap ?: return@Canvas
                        val (k, left, top) = place(bmp, size.width, size.height)
                        drawImage(
                            bmp.asImageBitmap(),
                            dstOffset = IntOffset(left.toInt(), top.toInt()),
                            dstSize = IntSize((bmp.width * k).toInt(), (bmp.height * k).toInt()),
                        )
                    }
                }

                if (page.away && over !== client) AwayNote { client.input("back") }
                else if (status.isNotEmpty()) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (st.stopped && over === client) "הצפייה נעצרה בדפדפן שבמחשב." else status, color = Color.White)
                    if (isBrowser && over === client) Row {
                        TextButton(onClick = { openAgain(pageUrl.ifEmpty { null }) }) { Text("פתח שוב") }
                        TextButton(onClick = { leave() }) { Text("סגור") }
                    }
                }
                if (pulled > 8 * density || refreshing) PullArrow(pulled / (PULL_DP * density), refreshing, Modifier.align(Alignment.TopCenter))
                // A tap outside the address closes it, and doesn't reach the page.
                if (editing) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { editing = false } })
                if (web && target?.pc == null) DownloadStrip(Modifier.align(Alignment.BottomCenter))
                arrived?.let { d ->
                    DownloadNote(d, Modifier.align(Alignment.BottomCenter), onOpen = { arrived = null; openDownload(ctx, s, d) },
                        onSave = { arrived = null; saveDownload(ctx, scope, s, d) }, onDismiss = { arrived = null })
                }

                if (!isBrowser) bars(Modifier.align(Alignment.TopCenter))
                if (bare && !finding) BareTop(page.loading, Modifier.align(Alignment.TopCenter)) { bar = true; sides?.bare = false }
                else if (!bar) IconButton(onClick = { bar = true }, Modifier.align(Alignment.TopEnd).background(Color(0x88111827))) {
                    Icon(Icons.Filled.ExpandMore, "הצג", tint = Color.White)
                }
            }
        }

        if (keyboard) RemoteKeyboard(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp), keysHolder,
            onText = { client.input("text", extra = { put("s", it) }) },
            onKey = { k, mods -> key(k, mods) },
            onHidden = { keyboard = false },
            kind = if (keyboardOfField && field.isNotEmpty()) field else "area",
        )

        pages?.let { start ->
            BrowserPagesScreen(s, start, pageUrl, pageTitle, onOpen = { url, newTab ->
                pages = null
                if (over === client) openAgain(url)
                else if (opensHere(url)) client.input(if (newTab && s.has("tabs") && tabs.size < BrowserTab.MOST) "tab-new" else "navigate", extra = { put("url", url) })
            }, onClose = { pages = null })
        }
        if (scanning) CodeScanScreen(onBack = { scanning = false }, computer = s, onOpen = { url ->
            scanning = false
            if (over === client) openAgain(url) else if (opensHere(url)) client.input("navigate", extra = { put("url", url) })
        })
        if (tabsOpen) BrowserTabs(
            sides?.tabs ?: tabs, sides?.pictures ?: pictures, canAdd = sides?.canAdd() ?: (tabs.size < BrowserTab.MOST),
            onPick = { t -> tabsOpen = false; sides?.pick(t) }, onCloseTab = { t -> sides?.close(t) },
            onNew = { tabsOpen = false; act(BrowserAction.NEW_TAB) }, onDone = { tabsOpen = false },
            onCloseAll = if (sides?.stays == true) ({ sides.closeAll() }) else null,
            others = if (target?.pc == null) null else OtherTabs(everyday.tabs?.filter { t -> tabs.none { it.id == t.id.toString() } }, everyday.error, takes) { pickOnComputer(it) },
        )
        if (info) PageInfoDialog(pageUrl, pageTitle, page) { info = false }
        homeSite?.let { (at, name) -> HomeSiteDialog(s, s.peerFp, at, name, there = true) { homeSite = null } }
        always?.let { at ->
            SiteWayDialog(WebAddress.siteOf(at), onDismiss = { always = null }) { way ->
                always = null
                st.missing = null
                when (way) {
                    BrowserWay.FAST -> if (sides?.canFast == true) sides.openFast(at, seenPage.first)
                    BrowserWay.PICTURE -> if (st.copy != null) asPicture()
                    BrowserWay.LIVE -> if (st.copy != null && !st.copyState.on) { st.pictureFor.remove(seenPage.first); client.input("live", extra = { put("on", true) }) }
                    BrowserWay.AUTO -> {}
                }
            }
        }
        st.fileAsk?.let { ask ->
            key(ask.id) {
                FileAskDialog(s, ask) { files ->
                    if (st.fileAsk === ask) st.fileAsk = null
                    client.input("file-pick", extra = { put("ask", ask.id).put("files", JSONArray(files)) })
                }
            }
        }
        st.dateAsk?.let { ask ->
            DateAskDialog(ask) { v ->
                st.dateAsk = null
                if (v != null) client.input("date", extra = { put("v", v) })
            }
        }
        choices?.let { list ->
            ChoicesDialog(list, onPick = { i -> choices = null; client.input("pick", extra = { put("i", i) }) }, onDismiss = { choices = null })
        }
    }
}
