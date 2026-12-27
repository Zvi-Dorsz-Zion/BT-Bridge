package com.btbridge.app

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.Download
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Mark
import com.btbridge.app.core.Marks
import com.btbridge.app.core.RecentTabs
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.Visit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Which list of [BrowserPagesScreen] opens first. */
const val PAGES_BOOKMARKS = 0
const val PAGES_HISTORY = 1
const val PAGES_RECENT = 2
const val PAGES_DOWNLOADS = 3

/**
 * The separate browser's bookmarks, history, recent tabs and downloads, over the page (which stays open behind).
 * [pageUrl] and [pageTitle]: the page being shown, to add it to the bookmarks. [onOpen] gets an address, and whether it
 * deserves a tab of its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPagesScreen(s: Session, start: Int, pageUrl: String, pageTitle: String, onOpen: (url: String, newTab: Boolean) -> Unit, onClose: () -> Unit) {
    var tab by remember { mutableIntStateOf(start) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    /** The folders entered, the innermost last. */
    var path by remember { mutableStateOf(emptyList<Mark>()) }
    var q by remember { mutableStateOf("") }
    fun back() { if (q.isNotEmpty()) q = "" else if (tab == 0 && path.isNotEmpty()) path = path.dropLast(1) else onClose() }
    BackHandler { back() }

    Scaffold(topBar = {
        Column {
            TopAppBar(
                title = {
                    Text(if (tab == 0 && q.isEmpty() && path.isNotEmpty()) path.last().title.ifBlank { "תיקייה" } else "סימניות והיסטוריה",
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
                actions = {
                    IconButton(onClick = { reload++ }) { Icon(Icons.Filled.Refresh, "רענן") }
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "חזרה לדף") }
                },
            )
            // Scrolls sideways where a narrow phone has no room for all of them.
            ScrollableTabRow(tab, edgePadding = 0.dp) {
                listOfNotNull("סימניות", "היסטוריה", "אחרונות", if (s.has("web")) "הורדות" else null).forEachIndexed { i, label ->
                    Tab(tab == i, onClick = { if (tab != i) { tab = i; q = ""; error = null; loading = false } }, text = { Text(label, maxLines = 1) })
                }
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (tab <= PAGES_HISTORY) OutlinedTextField(
                q, { q = it }, Modifier.fillMaxWidth().padding(12.dp, 8.dp), singleLine = true,
                placeholder = { Text(if (tab == 0) "חיפוש בסימניות" else "חיפוש בהיסטוריה") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { Icon(Icons.Filled.Close, "נקה") } },
            )
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            when (tab) {
                0 -> BookmarksList(s, pageUrl, pageTitle, q.trim(), path, { path = it }, reload, { loading = it }, { error = it }) { onOpen(it, false) }
                1 -> HistoryList(s, q.trim(), reload, { loading = it }, { error = it }) { onOpen(it, false) }
                2 -> RecentList(s, reload, { loading = it }, { error = it }) { onOpen(it, true) }
                else -> DownloadsList(s, reload, { loading = it }, { error = it })
            }
        }
    }
}

/** Runs [work] (blocking) for a list, with the progress line and the error text. A load that was replaced changes nothing. */
private suspend fun <T> load(loading: (Boolean) -> Unit, error: (String?) -> Unit, work: () -> T): T? {
    loading(true)
    error(null)
    val res = withContext(Dispatchers.IO) { runCatching(work) } // throws here if this load was replaced meanwhile
    loading(false)
    return res.getOrElse { error(Heb.of(it)); null }
}

@Composable
private fun BookmarksList(
    s: Session, pageUrl: String, pageTitle: String, q: String, path: List<Mark>, onPath: (List<Mark>) -> Unit, reload: Int,
    loading: (Boolean) -> Unit, error: (String?) -> Unit, onOpen: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var marks by remember { mutableStateOf<Marks?>(null) }
    var changed by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Mark?>(null) }

    LaunchedEffect(reload, changed) {
        val m = load(loading, error) { BrowserPages.bookmarks(s) } ?: return@LaunchedEffect
        // Stay in the same folder of the new list, as far as it still exists.
        var level = m.folders
        val same = ArrayList<Mark>()
        for (f in path) {
            val now = level.firstOrNull { it.url == null && it.id == f.id } ?: break
            same.add(now)
            level = now.items
        }
        marks = m
        onPath(same)
    }

    /** Changes the bookmarks on the computer, and then reads them again. */
    fun change(work: () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val said = withContext(Dispatchers.IO) { work() }
                Toast.makeText(ctx, said, Toast.LENGTH_SHORT).show()
                changed++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error(Heb.of(e))
            } finally {
                busy = false
            }
        }
    }

    val m = marks
    val shown = when {
        m == null -> emptyList()
        q.isNotEmpty() -> remember(m, q) { BrowserPages.find(m.folders, q) }
        path.isEmpty() -> m.folders
        else -> path.last().items
    }
    // Every folder, and the search, starts from its top.
    LazyColumn(Modifier.fillMaxSize(), remember(path.lastOrNull()?.id, q.isEmpty()) { LazyListState() }) {
        if (q.isEmpty() && BrowserPages.isWeb(pageUrl)) item {
            ListItem(
                headlineContent = { Text("הוסף את הדף הנוכחי לסימניות") },
                supportingContent = { Text(pageTitle.ifBlank { BrowserPages.site(pageUrl) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Icon(Icons.Filled.BookmarkAdd, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable(enabled = !busy) {
                    change { if (BrowserPages.add(s, pageUrl, pageTitle)) "נוסף לסימניות" else "הדף כבר נמצא בסימניות" }
                },
            )
            HorizontalDivider()
        }
        items(shown) { x ->
            if (x.url == null) ListItem(
                headlineContent = { Text(x.title.ifBlank { "תיקייה" } + if (x.local) " (במחשב בלבד)" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Icon(Icons.Filled.Folder, null) },
                modifier = Modifier.clickable { onPath(path + x) },
            ) else PageRow(x.url, x.title, "", onOpen) {
                IconButton(onClick = { removing = x }, enabled = !busy) { Icon(Icons.Filled.Close, "הסר מהסימניות") }
            }
        }
        if (m != null) {
            if (shown.isEmpty()) hint(if (q.isNotEmpty()) "לא נמצאו סימניות מתאימות." else if (path.isEmpty()) "עוד אין סימניות." else "התיקייה ריקה.")
            if (m.more) hint("יש יותר מדי סימניות, ולכן חלק מהן לא מוצגות.")
            if (!m.account && path.isEmpty() && q.isEmpty()) hint("כדי לראות כאן את הסימניות של החשבון שלך: בגשר בלוטוס שבמחשב, הגדרות ← דפדפן ← הדפדפן הנפרד, ושם להתחבר לחשבון.")
        }
    }

    removing?.let { x ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("להסיר מהסימניות?") },
            text = { Text(x.title.ifBlank { BrowserPages.site(x.url ?: "") } + if (m?.account == true) "\nהסימנייה תוסר מהחשבון, בכל המכשירים שלך." else "") },
            confirmButton = { TextButton(onClick = { removing = null; change { BrowserPages.remove(s, x); "הסימנייה הוסרה" } }) { Text("הסר") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("ביטול") } },
        )
    }
}

@Composable
private fun HistoryList(s: Session, q: String, reload: Int, loading: (Boolean) -> Unit, error: (String?) -> Unit, onOpen: (String) -> Unit) {
    val scroll = rememberLazyListState()
    var items by remember { mutableStateOf<List<Visit>?>(null) }
    /** How many the computer has sent: pages that repeat are shown once, but still count for the next part. */
    var got by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    /** Grows to ask for the next part; what is shown stays. */
    var part by remember { mutableIntStateOf(0) }

    LaunchedEffect(q, reload) {
        if (items != null) delay(400) // still typing
        more = false
        val v = load(loading, error) { BrowserPages.history(s, q, 0) } ?: return@LaunchedEffect
        items = v.items
        got = v.items.size
        more = v.more
        scroll.scrollToItem(0)
    }
    LaunchedEffect(part) {
        if (part == 0 || !more) return@LaunchedEffect
        val before = items
        val v = load(loading, error) { BrowserPages.history(s, q, got) } ?: return@LaunchedEffect
        if (items !== before) return@LaunchedEffect // another search began
        items = (before.orEmpty() + v.items).distinctBy { it.url }
        got += v.items.size
        more = v.more && v.items.isNotEmpty()
    }

    val list = items ?: return
    val rows = remember(list) {
        // The interface is in Hebrew also on a phone set to another language.
        val day = SimpleDateFormat("EEEE, d בMMMM yyyy", Locale("he"))
        val time = SimpleDateFormat("HH:mm", Locale.US)
        val today = day.format(Date())
        val yesterday = day.format(Date(System.currentTimeMillis() - 24 * 3600_000L))
        list.map { v ->
            val d = day.format(Date(v.at))
            Triple(v, if (d == today) "היום" else if (d == yesterday) "אתמול" else d, time.format(Date(v.at)))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), scroll) {
        rows.forEachIndexed { i, (v, day, time) ->
            if (i == 0 || rows[i - 1].second != day) header(day)
            item { PageRow(v.url, v.title, time, onOpen) }
        }
        if (list.isEmpty()) hint(if (q.isEmpty()) "ההיסטוריה ריקה." else "לא נמצאו דפים מתאימים.")
        if (more) item { TextButton(onClick = { part++ }, Modifier.fillMaxWidth().padding(8.dp)) { Text("הצג עוד") } }
    }
}

@Composable
private fun RecentList(s: Session, reload: Int, loading: (Boolean) -> Unit, error: (String?) -> Unit, onOpen: (String) -> Unit) {
    var recent by remember { mutableStateOf<RecentTabs?>(null) }
    LaunchedEffect(reload) { load(loading, error) { BrowserPages.recent(s) }?.let { recent = it } }

    val r = recent ?: return
    fun ago(at: Long) = BrowserPages.ago(at, System.currentTimeMillis())
    LazyColumn(Modifier.fillMaxSize()) {
        header("נסגרו לאחרונה")
        items(r.closed) { PageRow(it.url, it.title, ago(it.at), onOpen) }
        if (r.closed.isEmpty()) hint("אין כרטיסיות שנסגרו מאז שגשר בלוטוס הופעל במחשב. דפים קודמים נמצאים בהיסטוריה.")
        r.devices.forEach { d ->
            header(d.name.ifBlank { "מכשיר אחר" } + ago(d.at).let { if (it.isEmpty()) "" else " · $it" })
            items(d.tabs) { PageRow(it.url, it.title, "", onOpen) }
        }
        if (r.devices.isEmpty()) hint("כאן יופיעו גם הכרטיסיות שפתוחות במכשירים האחרים שלך, כשהדפדפן הנפרד מחובר לחשבון שלך (במחשב: הגדרות ← דפדפן ← הדפדפן הנפרד).")
    }
}

@Composable
private fun DownloadsList(s: Session, reload: Int, loading: (Boolean) -> Unit, error: (String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<Download>?>(null) }
    LaunchedEffect(reload) {
        files = load(loading, error) { BrowserPages.downloads(s) } ?: return@LaunchedEffect
        // The numbers move while something is still on its way.
        while (files.orEmpty().any { it.state == "run" }) {
            delay(2000)
            files = withContext(Dispatchers.IO) { runCatching { BrowserPages.downloads(s) }.getOrNull() } ?: return@LaunchedEffect
        }
    }

    val list = files ?: return
    LazyColumn(Modifier.fillMaxSize()) {
        if (list.isEmpty()) hint("עוד לא ירדו קבצים בדפדפן הנפרד.")
        else hint("הקבצים נמצאים במחשב. הקשה פותחת בטלפון, והחץ שומר בטלפון.")
        items(list) { d ->
            val done = d.state == "done"
            val how = when (d.state) {
                "run" -> "יורד למחשב: " + Transfer.formatSize(d.got) + (if (d.size > 0) " מתוך " + Transfer.formatSize(d.size) else "") +
                    (if (d.speed > 0) " · " + Transfer.formatSize(d.speed) + " בשנייה" else "")
                "done" -> Transfer.formatSize(d.size)
                "gone" -> "הקובץ כבר לא נמצא במחשב"
                else -> "ההורדה לא הושלמה"
            }
            ListItem(
                headlineContent = { Text(d.name.ifBlank { "קובץ" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(listOf(how, BrowserPages.ago(d.at, System.currentTimeMillis())).filter { it.isNotEmpty() }.joinToString(" · ")) },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                trailingContent = if (done) ({ IconButton(onClick = { saveDownload(ctx, scope, s, d) }) { Icon(Icons.Filled.Download, "שמור בטלפון") } }) else null,
                modifier = Modifier.clickable(enabled = done) { openDownload(ctx, s, d) },
            )
        }
    }
}

/** A file the browser downloaded to the computer: brought here to look at, and opened. */
fun openDownload(ctx: Context, s: Session, d: Download) {
    Toast.makeText(ctx, "מביא את הקובץ לטלפון…", Toast.LENGTH_SHORT).show()
    openRemote(s, d.item)
}

/** The same file, kept in the phone's downloads. */
fun saveDownload(ctx: Context, scope: CoroutineScope, s: Session, d: Download) {
    val store = App.bridge.store
    Toast.makeText(ctx, "יורד אל: ${store.downloadLabel}", Toast.LENGTH_SHORT).show()
    download(scope, s, listOf(d.item), store.downloadDir, null) { why -> why?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() } }
}

@Composable
private fun PageRow(url: String, title: String, time: String, onOpen: (String) -> Unit, action: (@Composable () -> Unit)? = null) {
    val site = BrowserPages.site(url)
    ListItem(
        headlineContent = { Text(title.ifBlank { site }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(site + if (time.isEmpty()) "" else " · $time", maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
        },
        trailingContent = action,
        modifier = Modifier.clickable { onOpen(url) },
    )
}

private fun LazyListScope.header(text: String) = item {
    Text(text, Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

private fun LazyListScope.hint(text: String) = item {
    Text(text, Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
