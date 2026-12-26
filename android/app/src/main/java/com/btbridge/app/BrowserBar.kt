package com.btbridge.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.BrowserTab
import com.btbridge.app.core.Choices
import com.btbridge.app.core.Download
import com.btbridge.app.core.EverydayTab
import com.btbridge.app.core.Found
import com.btbridge.app.core.Missing
import com.btbridge.app.core.PageState
import com.btbridge.app.core.Safety
import kotlinx.coroutines.delay

// The screen around the separate browser's page, laid out as in Chrome on a phone. The page itself is in RemoteScreen.

private val barHeight = 56.dp

/**
 * The bar above the page: the address with its lock, the number of tabs and the menu. A tap on the address opens it for
 * typing ([editing]), over the whole bar. [tabs]: how many there are, or null when the computer has no tabs.
 * [extra]: more buttons, before the menu. [onScan]: scans a code instead of typing.
 */
@Composable
fun BrowserBar(
    url: String, page: PageState, tabs: Int?, editing: Boolean, onEditing: (Boolean) -> Unit, onGo: (String) -> Unit,
    onInfo: () -> Unit, onTabs: () -> Unit, onMenu: () -> Unit, menu: @Composable () -> Unit, extra: @Composable () -> Unit = {}, onScan: (() -> Unit)? = null,
) = Surface(color = MaterialTheme.colorScheme.surface) {
    Box(Modifier.fillMaxWidth().height(barHeight)) {
        if (editing) AddressField(url, onCancel = { onEditing(false) }, onGo = { onEditing(false); onGo(it) }, onScan = onScan?.let { { onEditing(false); it() } })
        else Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).padding(horizontal = 4.dp).height(40.dp).clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onEditing(true) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val site = BrowserPages.site(url).takeIf { BrowserPages.isWeb(url) } ?: ""
                if (site.isEmpty()) Icon(Icons.Filled.Search, null, Modifier.padding(horizontal = 10.dp).size(20.dp))
                else IconButton(onClick = onInfo, Modifier.size(40.dp)) { SafetyIcon(page.safety(url)) }
                if (site.isEmpty()) Text("חיפוש או הקלדת כתובת", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // The address reads from left to right, and stands next to its lock.
                else Text(site, Modifier.weight(1f).padding(end = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Right, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
            }
            if (tabs != null) Box(
                Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onTabs).semantics { contentDescription = "כרטיסיות: $tabs" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(22.dp).border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                    Text("$tabs", fontSize = 11.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            extra()
            Box {
                IconButton(onClick = onMenu) { Icon(Icons.Filled.MoreVert, "תפריט") }
                menu()
            }
        }
        if (page.loading) LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp))
    }
}

/** An address, or words to search. It starts with the whole address marked, so typing replaces it. */
@Composable
private fun AddressField(url: String, onCancel: () -> Unit, onGo: (String) -> Unit, onScan: (() -> Unit)?) {
    var text by remember { mutableStateOf(TextFieldValue(url, TextRange(0, url.length))) }
    TypingRow(text, { text = it }, "חיפוש או הקלדת כתובת", ImeAction.Go, onDone = { if (text.text.isNotBlank()) onGo(text.text) else onCancel() }, onCancel) {
        // As long as nothing was typed. On a narrow phone it takes the place of the other button: typing replaces the address anyway.
        val scan = onScan != null && text.text.let { it.isEmpty() || it == url }
        val wide = LocalConfiguration.current.screenWidthDp >= 360
        if (text.text.isNotEmpty() && (wide || !scan)) IconButton(onClick = { text = TextFieldValue("") }) { Icon(Icons.Filled.Close, "נקה") }
        if (scan) IconButton(onClick = { onScan?.invoke() }) { Icon(Icons.Filled.QrCodeScanner, "סרוק קוד") }
    }
}

/** A text field that takes the place of the bar, with the phone keyboard open at once. */
@Composable
private fun TypingRow(
    text: TextFieldValue, onText: (TextFieldValue) -> Unit, hint: String, action: ImeAction, onDone: () -> Unit, onCancel: () -> Unit,
    buttons: @Composable () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onCancel) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזרה לדף") }
        val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.text.isEmpty()) Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BasicTextField(
                text, onText, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, textStyle = style,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = action, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { onDone() }, onSearch = { onDone() }),
            )
        }
        buttons()
    }
}

@Composable
private fun SafetyIcon(safety: Safety) = when (safety) {
    Safety.Secure -> Icon(Icons.Filled.Lock, "חיבור מאובטח", Modifier.size(18.dp))
    Safety.NotSecure -> Icon(Icons.Filled.Warning, "חיבור לא מאובטח", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
    Safety.Unknown -> Icon(Icons.Filled.Info, "פרטי האתר", Modifier.size(18.dp))
}

// ---------------------------------------------------------------------- the menu

enum class BrowserAction {
    BACK, FORWARD, STAR, INFO, RELOAD, STOP, NEW_TAB, BOOKMARKS, HISTORY, RECENT, DOWNLOADS, SHARE, HOME_SCREEN, FIND, MOBILE,
    KEYBOARD, KEYS, QUALITY, ZOOM, HIDE_BAR, EXIT,
    /** Every tab closes. Leaving alone keeps them. */
    CLOSE_ALL,
    /** The same page another way: as pictures or as a copy in the same tab, or in the other browser (the phone's own, the computer's). */
    AS_PICTURE, AS_COPY, FAST, COMPUTER,
    /** A way for all the pages of this site, also the next time. */
    ALWAYS,
    /** Signing in to an account, once, in a window on the computer or from here. */
    SIGN_IN,
}

/**
 * The ⋮ menu. [web], [pages], [newTab]: what this computer's version can do; the rest isn't offered. [picture]: the page is a
 * picture from the computer, and not drawn by the phone. [ways]: other ways to see this page now. [home]: an icon of the home
 * screen can open this page again. [closeAll]: the tabs stay when the browser is left, so closing them is a choice of its own.
 */
@Composable
fun BrowserMenu(
    open: Boolean, onDismiss: () -> Unit, url: String, page: PageState, web: Boolean, pages: Boolean, tabs: Boolean, newTab: Boolean,
    zoomed: Boolean, picture: Boolean = true, downloads: Boolean = true, ways: List<BrowserAction> = emptyList(), home: Boolean = true, closeAll: Boolean = false,
    act: (BrowserAction) -> Unit,
) = DropdownMenu(open, onDismiss) {
    fun go(a: BrowserAction) { onDismiss(); act(a) }
    val site = BrowserPages.isWeb(url)

    @Composable
    fun button(icon: ImageVector, label: String, a: BrowserAction, enabled: Boolean = true) =
        IconButton(onClick = { go(a) }, enabled = enabled) { Icon(icon, label) }

    @Composable
    fun line(icon: ImageVector, label: String, a: BrowserAction, enabled: Boolean = true) =
        DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, enabled = enabled, onClick = { go(a) })

    Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        // The app is right to left, so these arrows already point the Hebrew way. Without "web" it isn't known where they lead.
        button(Icons.AutoMirrored.Filled.ArrowBack, "אחורה", BrowserAction.BACK, !web || page.back)
        button(Icons.AutoMirrored.Filled.ArrowForward, "קדימה", BrowserAction.FORWARD, !web || page.forward)
        if (pages) button(Icons.Filled.StarBorder, "הוסף לסימניות", BrowserAction.STAR, site)
        button(Icons.Filled.Info, "פרטי האתר", BrowserAction.INFO, site)
        if (page.loading) button(Icons.Filled.Close, "עצור", BrowserAction.STOP)
        else button(Icons.Filled.Refresh, "רענן", BrowserAction.RELOAD)
    }
    HorizontalDivider()
    if (tabs) line(Icons.Filled.Add, "כרטיסייה חדשה", BrowserAction.NEW_TAB, newTab)
    if (pages) {
        line(Icons.Filled.Bookmarks, "סימניות", BrowserAction.BOOKMARKS)
        line(Icons.Filled.History, "היסטוריה", BrowserAction.HISTORY)
        line(Icons.Filled.Devices, "כרטיסיות אחרונות", BrowserAction.RECENT)
    }
    if (web && picture && downloads) line(Icons.Filled.Download, "הורדות", BrowserAction.DOWNLOADS)
    line(Icons.Filled.Share, "שיתוף…", BrowserAction.SHARE, site)
    if (home) line(Icons.AutoMirrored.Filled.AddToHomeScreen, "הוסף למסך הבית", BrowserAction.HOME_SCREEN, site)
    if (web) {
        line(Icons.Filled.FindInPage, "חיפוש בדף", BrowserAction.FIND)
        DropdownMenuItem(
            text = { Text("בקש אתר לטלפון") }, leadingIcon = { Icon(Icons.Filled.PhoneAndroid, null) },
            trailingIcon = { Checkbox(page.mobile, null, enabled = site) }, enabled = site, onClick = { go(BrowserAction.MOBILE) },
        )
    }
    HorizontalDivider()
    for (w in ways) when (w) {
        BrowserAction.AS_PICTURE -> line(Icons.Filled.Image, "הצג את הדף כתמונה", w)
        BrowserAction.AS_COPY -> line(Icons.AutoMirrored.Filled.Article, "חזרה להעתק חי", w)
        BrowserAction.FAST -> line(Icons.Filled.Bolt, "פתח במצב מהיר", w)
        BrowserAction.COMPUTER -> line(Icons.Filled.Computer, "פתח בדפדפן שבמחשב", w)
        BrowserAction.ALWAYS -> line(Icons.Filled.PushPin, "פתח את האתר הזה תמיד ב…", w, site)
        BrowserAction.SIGN_IN -> line(Icons.Filled.AccountCircle, "התחברות לחשבון…", w)
        else -> {}
    }
    if (web && picture) line(Icons.Filled.Keyboard, "מקלדת", BrowserAction.KEYBOARD)
    if (picture) {
        line(Icons.Filled.KeyboardCommandKey, "מקשים…", BrowserAction.KEYS)
        line(Icons.Filled.HighQuality, "איכות התמונה…", BrowserAction.QUALITY)
    }
    if (zoomed) line(Icons.Filled.ZoomOutMap, "חזרה לגודל רגיל", BrowserAction.ZOOM)
    line(Icons.Filled.ExpandLess, "הסתר את הסרגל", BrowserAction.HIDE_BAR)
    if (closeAll) line(Icons.Filled.Close, "סגור את כל הכרטיסיות", BrowserAction.CLOSE_ALL)
    line(Icons.AutoMirrored.Filled.ExitToApp, if (closeAll) "יציאה מהדפדפן" else "סגור את הדפדפן", BrowserAction.EXIT)
}

// ---------------------------------------------------------------------- tabs

/**
 * What else is open in the computer's everyday browser, under the tabs that are shown here. [tabs] is null while they are read, and
 * [error] says why they weren't. [take]: a tap goes on in the tab itself, and not in a copy of its page.
 */
class OtherTabs(val tabs: List<EverydayTab>?, val error: String?, val take: Boolean, val onPick: (EverydayTab) -> Unit)

/** All the tabs, each with a small picture of how it looked last ([pictures], by the tab's id). [others] can't be closed from here: they are the user's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserTabs(
    tabs: List<BrowserTab>, pictures: Map<String, Bitmap>, canAdd: Boolean,
    onPick: (BrowserTab) -> Unit, onCloseTab: (BrowserTab) -> Unit, onNew: () -> Unit, onDone: () -> Unit, others: OtherTabs? = null,
    onCloseAll: (() -> Unit)? = null,
) {
    BackHandler(onBack = onDone)
    var sure by remember { mutableStateOf(false) }
    if (sure && onCloseAll != null) AlertDialog(
        onDismissRequest = { sure = false },
        title = { Text(if (tabs.size == 1) "לסגור את הכרטיסייה?" else "לסגור את כל ${tabs.size} הכרטיסיות?") },
        confirmButton = { TextButton(onClick = { sure = false; onCloseAll() }) { Text("סגור") } },
        dismissButton = { TextButton(onClick = { sure = false }) { Text("ביטול") } },
    )
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (tabs.size == 1) "כרטיסייה אחת" else "${tabs.size} כרטיסיות") },
            navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזרה לדף") } },
            actions = {
                if (onCloseAll != null) IconButton(onClick = { sure = true }) { Icon(Icons.Filled.ClearAll, "סגור את כל הכרטיסיות") }
                IconButton(onClick = onNew, enabled = canAdd) { Icon(Icons.Filled.Add, "כרטיסייה חדשה") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!canAdd) Text("זה מספר הכרטיסיות הגדול ביותר. כדי לפתוח עוד אחת צריך לסגור כרטיסייה.",
                Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall)
            LazyVerticalGrid(
                GridCells.Adaptive(140.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(tabs, key = { it.id }) { t ->
                    val shape = RoundedCornerShape(14.dp)
                    val edge = if (t.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    Column(
                        Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
                            .border(if (t.active) 3.dp else 1.dp, edge, shape).clickable { onPick(t) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t.title.ifBlank { BrowserPages.site(t.url).ifBlank { "כרטיסייה ריקה" } }, Modifier.weight(1f).padding(start = 12.dp),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = { onCloseTab(t) }) { Icon(Icons.Filled.Close, "סגור כרטיסייה", Modifier.size(18.dp)) }
                        }
                        // The phone's own browser: another one, without the sign-ins of the computer's.
                        if (t.fast) Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Bolt, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("מצב מהיר", Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.primary, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                        Box(Modifier.fillMaxWidth().height(170.dp).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                            val pic = pictures[t.id]
                            if (pic != null) Image(pic.asImageBitmap(), null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
                            else Icon(Icons.Filled.Language, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
                if (others != null) {
                    item(key = "pc", span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth().padding(4.dp, 8.dp)) {
                            Text("פתוחות במחשב", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                when {
                                    others.error != null -> others.error
                                    others.tabs == null -> "טוען…"
                                    others.tabs.isEmpty() -> "אין שם כרטיסיות נוספות של אתרים."
                                    others.take -> "הקשה ממשיכה באותה כרטיסייה. בזמן הצפייה היא תיראה צרה גם במחשב."
                                    else -> "הקשה פותחת את הדף שוב, ברקע. מה שפתוח במחשב לא משתנה."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (others.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(others.tabs.orEmpty(), key = { "pc ${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { t ->
                        ListItem(
                            headlineContent = { Text(t.title.ifBlank { t.url }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(BrowserPages.site(t.url) + if (t.active) " · מוצגת במחשב" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable(enabled = canAdd) { others.onPick(t) },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- find in the page

/** In place of the bar. [onFind] gets the text and how many places to move: 0 when the text is new. */
@Composable
fun FindBar(found: Found?, onFind: (String, Int) -> Unit, onClose: () -> Unit) = Surface(color = MaterialTheme.colorScheme.surface) {
    var text by remember { mutableStateOf(TextFieldValue("")) }
    val q = text.text
    LaunchedEffect(q) {
        delay(300) // still typing
        onFind(q, 0)
    }
    Box(Modifier.fillMaxWidth().height(barHeight)) {
        TypingRow(text, { text = it }, "חיפוש בדף", ImeAction.Search, onDone = { if (q.isNotBlank()) onFind(q, 1) }, onClose) {
            val f = found?.takeIf { it.text == q && q.isNotBlank() }
            if (f != null) Text(if (f.count == 0) "אין" else "${f.at}/${f.count}${if (f.more) "+" else ""}",
                Modifier.padding(horizontal = 4.dp), maxLines = 1, color = if (f.count == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
            val any = (f?.count ?: 0) > 0
            IconButton(onClick = { onFind(q, -1) }, Modifier.size(40.dp), enabled = any) { Icon(Icons.Filled.KeyboardArrowUp, "הקודם") }
            IconButton(onClick = { onFind(q, 1) }, Modifier.size(40.dp), enabled = any) { Icon(Icons.Filled.KeyboardArrowDown, "הבא") }
        }
    }
}

// ---------------------------------------------------------------------- small windows over the page

/** What the lock opens: is the connection safe, and the whole address. */
@Composable
fun PageInfoDialog(url: String, title: String, page: PageState, way: String = "בין המחשב לאתר", onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { SafetyIcon(page.safety(url)) },
        title = { Text(BrowserPages.site(url), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when (page.safety(url)) {
                    Safety.Secure -> "החיבור $way מאובטח."
                    Safety.NotSecure -> "החיבור $way לא מאובטח. לא כדאי להקליד כאן סיסמה או פרטי תשלום."
                    Safety.Unknown -> "הדפדפן לא אישר שהחיבור לאתר מאובטח."
                })
                if (title.isNotBlank()) Text(title, fontWeight = FontWeight.SemiBold)
                SelectionContainer { Text(url, maxLines = 6, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("סגור") } },
        dismissButton = {
            TextButton(onClick = {
                ctx.service<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("קישור", url))
                Toast.makeText(ctx, "הקישור הועתק", Toast.LENGTH_SHORT).show()
                onDismiss()
            }) { Text("העתק קישור") }
        },
    )
}

/** A list of the page, shown by the phone. */
@Composable
fun ChoicesDialog(list: Choices, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val shown = remember(list) { list.items.withIndex().filter { !it.value.hidden } }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            LazyColumn(state = rememberLazyListState(shown.indexOfFirst { it.index == list.selected }.coerceAtLeast(0))) {
                itemsIndexed(shown) { _, (i, c) ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = c.enabled) { onPick(i) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(i == list.selected, null, enabled = c.enabled)
                        Text(c.text, Modifier.padding(start = 12.dp),
                            color = if (c.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}

/** Under the bar: the page has something that a live copy can't show. Two ways to see it ([onFast] is null where that one can't work). */
@Composable
fun MissingNote(what: Missing, onFast: (() -> Unit)?, onPicture: () -> Unit, onDismiss: () -> Unit) =
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 12.dp)) {
        val color = MaterialTheme.colorScheme.onSecondaryContainer
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (what == Missing.VIDEO) "יש בדף וידאו, והוא לא מוצג כאן." else "יש בדף ציור או מפה, והם לא מתעדכנים כאן.",
                Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = onDismiss, Modifier.size(40.dp)) { Icon(Icons.Filled.Close, "סגור", Modifier.size(18.dp), tint = color) }
        }
        // One under the other: side by side they don't fit on a narrow phone.
        if (onFast != null) WayButton("מצב מהיר", if (what == Missing.VIDEO) "עם קול, בלי ההתחברות לאתר" else "מגיב מיד, בלי ההתחברות לאתר", onFast)
        WayButton("תמונה", if (what == Missing.VIDEO) "עם ההתחברות לאתר, בלי קול" else "עם ההתחברות לאתר", onPicture)
    }

@Composable
private fun WayButton(name: String, about: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
        Text(about, Modifier.weight(1f).padding(start = 10.dp), color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodySmall)
    }

/** In place of the page: the tab went, on the computer, to one that can't be shown here. Covers what was seen before, which is no longer true. */
@Composable
fun AwayNote(onBack: () -> Unit) =
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("הדף שפתוח עכשיו במחשב לא ניתן להצגה כאן", textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
            Text("הדפדפן לא מרשה לתוספים לגשת אליו (למשל דף הגדרות, או חנות התוספים). כשהכרטיסייה תעבור לאתר רגיל, הצפייה תמשיך לבד.",
                Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onBack, Modifier.padding(top = 8.dp)) { Text("חזור לדף הקודם") }
        }
    }

/** "The file is on the computer": open it here, or keep it on the phone. */
@Composable
fun DownloadNote(d: Download, modifier: Modifier, onOpen: () -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) =
    Surface(modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(12.dp), tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column(Modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("הקובץ ירד למחשב: ${d.name}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "סגור") }
            }
            Row {
                TextButton(onClick = onOpen) { Text("פתח בטלפון") }
                TextButton(onClick = onSave) { Text("שמור בטלפון") }
            }
        }
    }

/** For a site that is seen like an app: that it is loading, and a small tab at the top that brings the bar. In the middle, where sites have the fewest buttons. */
@Composable
fun BareTop(loading: Boolean, modifier: Modifier, onBar: () -> Unit) = Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    Box(Modifier.size(64.dp, 28.dp).clickable(onClick = onBar).semantics { contentDescription = "הצג את הסרגל" }, contentAlignment = Alignment.TopCenter) {
        Box(Modifier.size(44.dp, 16.dp).background(Color(0x66111827), RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(16.dp), tint = Color.White)
        }
    }
}

/** The round arrow that comes down with the finger. [part]: how much of the way was pulled, 1 = letting go refreshes. */
@Composable
fun PullArrow(part: Float, refreshing: Boolean, modifier: Modifier) {
    val down: Dp = if (refreshing) 24.dp else (minOf(part, 1.4f) * 48).dp - 24.dp
    Surface(modifier.offset(y = down).size(40.dp), shape = CircleShape, shadowElevation = 4.dp) {
        Box(contentAlignment = Alignment.Center) {
            if (refreshing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Refresh, null, Modifier.size(24.dp).rotate(part * 270),
                tint = if (part >= 1f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        }
    }
}

/** Hands the page's address to another app. */
fun sharePage(ctx: Context, url: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    if (title.isNotBlank()) send.putExtra(Intent.EXTRA_SUBJECT, title)
    runCatching { ctx.startActivity(Intent.createChooser(send, "שיתוף הקישור")) }
        .onFailure { Toast.makeText(ctx, "אין אפליקציה לשיתוף", Toast.LENGTH_SHORT).show() }
}
