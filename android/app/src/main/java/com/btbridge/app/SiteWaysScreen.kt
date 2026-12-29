package com.btbridge.app

import android.content.Context
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.SiteWay
import com.btbridge.app.core.SiteWays
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// Sites with a way of their own (core/SiteWays.kt): choosing one from the browser, and the list of them in the settings.

fun wayName(w: BrowserWay) = when (w) {
    BrowserWay.AUTO -> "אוטומטי"
    BrowserWay.LIVE -> "העתק חי"
    BrowserWay.PICTURE -> "תמונה"
    BrowserWay.FAST -> "מצב מהיר"
}

/** The end of "the site opened in …, ". */
fun whyThisWay(url: String): String {
    val store = App.bridge.store
    val site = WebAddress.siteOf(url)
    return when {
        store.siteRules.isOwn(url) -> "כמו שבחרת באתר הזה"
        store.sites.of(site)?.way == null && !WebAddress.isGoogleAccount(url) && site in store.sharedSites -> "לפי רשימת האתרים"
        else -> "בגלל ההתחברות"
    }
}

/** What a line of the list says about its site. */
private fun about(w: SiteWay): String = listOfNotNull(
    when {
        w.way == null -> null
        w.own -> "תמיד: " + wayName(w.way)
        else -> "עבר לדפדפן שבמחשב"
    },
    w.film?.let { "בדף עם וידאו או ציור: " + wayName(it) },
).joinToString("\n")

/**
 * How all the pages of [site] open from now on. The choice is saved here, and [onPick] shows this page that way now. Between the two,
 * if the user wants that, it is offered for the shared list.
 */
@Composable
fun SiteWayDialog(site: String, onDismiss: () -> Unit, onPick: (BrowserWay) -> Unit) {
    val store = App.bridge.store
    var asking by remember { mutableStateOf<BrowserWay?>(null) }
    fun chosen(way: BrowserWay) {
        val before = store.sites.of(site)?.takeIf { it.own }?.way ?: BrowserWay.AUTO
        store.setSiteWay(site, way)
        val can = way != before && store.offersWork && store.offerSites != "never" && SiteWays.isPublic(site) && !WebAddress.isGoogleAccount("https://$site/")
        when {
            !can -> onPick(way)
            way == BrowserWay.AUTO -> { App.bridge.offerSite(site, null); onPick(way) }
            store.offerSites == "auto" -> { App.bridge.offerSite(site, way); onPick(way) }
            else -> asking = way
        }
    }
    asking?.let { way ->
        OfferDialog(site, way) { yes -> if (yes) App.bridge.offerSite(site, way); onPick(way) }
        return
    }
    val now = store.sites.of(site)?.takeIf { it.own }?.way ?: BrowserWay.AUTO
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("איך לפתוח את האתר תמיד") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(site, Modifier.padding(bottom = 8.dp), fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))

                @Composable
                fun choice(way: BrowserWay, detail: String) = Row(
                    Modifier.fillMaxWidth().clickable { chosen(way) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(way == now, null, Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(wayName(way))
                        Text(detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
                choice(BrowserWay.AUTO, "כמו שאר האתרים, לפי ההגדרות")
                if (FastWeb.supported) choice(BrowserWay.FAST, "בטלפון עצמו, בלי ההתחברויות מהמחשב")
                if (FastWeb.copies) choice(BrowserWay.LIVE, "בדפדפן שבמחשב, עם ההתחברויות שלו")
                choice(BrowserWay.PICTURE, "בדפדפן שבמחשב, והדף מגיע כתמונה")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}

/** May this choice be sent for the shared list? Closing the question in any other way is a no. */
@Composable
private fun OfferDialog(site: String, way: BrowserWay, onAnswer: (Boolean) -> Unit) {
    val store = App.bridge.store
    var always by remember { mutableStateOf(false) }
    fun answer(yes: Boolean) {
        if (always) store.offerSites = if (yes) "auto" else "never"
        onAnswer(yes)
    }
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("לשתף את הבחירה?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("אפשר להציע אותה לרשימה המשותפת, כדי שהאתר ייפתח כך גם אצל אחרים. ההצעה נבדקת לפני שהיא נכנסת.")
                Text("יישלחו רק שם האתר והדרך שבחרת, בלי כתובת הדף ובלי פרטים עליך:", style = MaterialTheme.typography.bodySmall)
                Text(site, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
                Text(wayName(way), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth().clickable { always = !always }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(always, null, Modifier.padding(end = 12.dp))
                    Text("לענות כך תמיד, בלי לשאול", Modifier.weight(1f))
                }
            }
        },
        confirmButton = { TextButton(onClick = { answer(true) }) { Text("שתף") } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text("לא") } },
    )
}

/** Settings ← browser: all of those sites, to look for one, change it or remove it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteWaysScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val store = App.bridge.store
    val version by store.version.collectAsState()
    var look by rememberSaveable { mutableStateOf("") }
    var changing by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val all = remember(version) { store.sites.list() }
    val q = look.trim()
    val shown = if (q.isEmpty()) all else all.filter { it.first.contains(q, ignoreCase = true) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("אתרים קבועים", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (all.size > 5 || q.isNotEmpty()) OutlinedTextField(look, { look = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), label = { Text("חיפוש אתר") }, singleLine = true)
            if (shown.isEmpty()) Text(if (all.isEmpty()) "אין אתרים ברשימה." else "לא נמצא אתר כזה.", Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.first }) { (site, w) ->
                    Row(Modifier.fillMaxWidth().clickable { changing = site }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(site, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
                            Text(about(w), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { removing = site }) { Icon(Icons.Filled.Close, "הסר את $site") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    changing?.let { site -> SiteWayDialog(site, onDismiss = { changing = null }) { changing = null } }
    removing?.let { site ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("הסרה מהרשימה") },
            text = { Text("האתר $site ייפתח כמו שאר האתרים, לפי ההגדרות.") },
            confirmButton = { TextButton(onClick = {
                store.removeSite(site)
                if (store.offersWork) App.bridge.offerSite(site, null)
                removing = null
            }) { Text("הסר") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("ביטול") } },
        )
    }
}

// ---------------------------------------------------------------------- the space that the browser takes

/** What is kept on the phone only to save time, and can always come again from the computer. */
private object PhoneSpace {
    private fun size(f: File): Long = f.walk().filter { it.isFile }.sumOf { it.length() }
    private fun live(ctx: Context) = File(ctx.cacheDir, "העתק חי")

    /** Pages of both browsers (the component keeps its own under one of two names), and files that were opened for viewing. */
    fun pages(ctx: Context): Long = listOf(live(ctx), File(ctx.cacheDir, "WebView"), File(ctx.cacheDir, "org.chromium.android_webview")).sumOf { size(it) }
    fun files(ctx: Context): Long = size(File(ctx.cacheDir, "צפייה"))

    /** Not on the main thread. The sign-ins to sites aren't here, and stay. The folders of the computers stay too: without them nothing is kept again. */
    fun clear(ctx: Context) {
        live(ctx).listFiles()?.forEach { computer -> computer.listFiles()?.forEach { it.delete() } }
        App.bridge.clearViewFiles()
    }
}

private fun megabytes(n: Long) = if (n < 100_000) "פחות מ-0.1 מ״ב" else "%.1f מ״ב".format(n / 1_000_000.0)

/** How much of the phone the browser takes, and a button that empties it. */
@Composable
fun PhoneSpaceRow() {
    val ctx = LocalContext.current
    var again by remember { mutableIntStateOf(0) }
    var sizes by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(again) {
        if (clearing) {
            // The component's own pages; one of them is enough for all.
            runCatching { WebView(ctx).apply { clearCache(true); destroy() } }
            withContext(Dispatchers.IO) { runCatching { PhoneSpace.clear(ctx) } }
            // It deletes on a thread of its own.
            kotlinx.coroutines.delay(500)
        }
        sizes = withContext(Dispatchers.IO) { runCatching { PhoneSpace.pages(ctx) to PhoneSpace.files(ctx) }.getOrNull() }
        clearing = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("מקום בטלפון", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
        val s = sizes
        Text(if (s == null) "בודק…" else "דפים שנשמרו כדי שייפתחו מהר: ${megabytes(s.first)}\nקבצים שנפתחו לצפייה: ${megabytes(s.second)}\nהיסטוריה של המצב המהיר: ${megabytes(App.bridge.phoneHistory.bytes)}",
            style = MaterialTheme.typography.bodySmall)
        Text("הניקוי לא מוחק הורדות, היסטוריה, התחברויות לאתרים והגדרות. לגשר צ'אט יש ניקוי משלו, בהגדרות שלו.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = !clearing && s != null && s.first + s.second > 0, onClick = { clearing = true; again++ }) { Text(if (clearing) "מנקה…" else "נקה") }
    }
}
