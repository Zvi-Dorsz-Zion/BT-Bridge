package com.btbridge.app

import android.app.AlertDialog as SystemDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.net.Uri
import android.view.ContextThemeWrapper
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.DateAsk
import com.btbridge.app.core.FileAsk
import com.btbridge.app.core.Heb
import com.btbridge.app.core.PageDate
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.RemoteListing
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

// A page in the computer's browser asks for a file or a date, and the phone asks its user (core/PageAsks.kt).

/**
 * Files for the page: of this phone (they go to the computer first), or of the computer. [onDone] gets their paths on the computer;
 * an empty list tells the page that nothing was chosen.
 */
@Composable
fun FileAskDialog(s: Session, ask: FileAsk, onDone: (List<String>) -> Unit) {
    val b = App.bridge
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var there by remember { mutableStateOf(false) }
    /** On their way to the computer. */
    val sending = remember { mutableStateListOf<Transfer>() }
    val tick by b.tick.collectAsState()

    fun send(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val files = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { LocalFiles.fromUri(ctx, it) }.getOrNull() } }
            if (files.size < uris.size) Toast.makeText(ctx, "חלק מהקבצים לא נפתחו", Toast.LENGTH_LONG).show()
            if (files.isEmpty()) return@launch
            val waits = files.map { f ->
                val arrived = CompletableDeferred<Boolean>()
                val t = Transfer(f.name, upload = true, s.peerFp) { ss, t ->
                    if (f.size > BIG) b.ensureFastFiles(ss)
                    RemoteFs.upload(ss, f.open, f.size, f.mtime, RemoteFs.join(ss, ask.to, FileAsk.plainName(f.name)), t)
                }
                sending += t
                b.queue(t) { ok -> arrived.complete(ok) }
                t to arrived
            }
            val all = waits.map { (t, arrived) -> (if (arrived.await()) t.resultPath else null) to t }
            val missing = all.count { it.first == null }
            if (missing > 0 && all.none { it.second.cancel.isCancelled }) Toast.makeText(ctx, "הקובץ לא עבר למחשב", Toast.LENGTH_LONG).show()
            // Some of them would look to the page like all of them.
            onDone(if (missing > 0) emptyList() else all.mapNotNull { (_, t) -> t.resultPath })
        }
    }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { send(listOfNotNull(it)) }
    val several = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { send(it) }

    if (there) {
        ComputerFilePicker(s, ask.many, onBack = { there = false }, onPick = { l -> onDone(l.map { it.path }) })
        return
    }
    val busy = sending.isNotEmpty()
    AlertDialog(
        // While files are on their way a touch beside the window doesn't stop them.
        onDismissRequest = { if (!busy) onDone(emptyList()) },
        title = { Text(if (busy) "מעביר למחשב" else if (ask.many) "האתר מבקש קבצים" else "האתר מבקש קובץ") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ask.folder) Text("האתר מבקש תיקייה שלמה. את זה אפשר לעשות רק במחשב עצמו.")
                else if (busy) {
                    tick.let { }
                    val total = sending.sumOf { it.total }
                    val done = sending.sumOf { it.done.get() }
                    Text(if (sending.size == 1) sending[0].name else "${sending.size} קבצים", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (total > 0) LinearProgressIndicator({ (done.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("כשהקובץ יגיע הוא יימסר לאתר.", style = MaterialTheme.typography.bodySmall)
                } else {
                    ListItem(headlineContent = { Text("מהטלפון") }, leadingContent = { Icon(Icons.Filled.PhoneAndroid, null) }, modifier = Modifier.clickable {
                        val kinds = ask.mimes { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
                        runCatching { if (ask.many) several.launch(kinds) else one.launch(kinds) }
                            .onFailure { Toast.makeText(ctx, "אין בטלפון אפליקציה לבחירת קבצים", Toast.LENGTH_LONG).show() }
                    })
                    ListItem(headlineContent = { Text("מהמחשב") }, leadingContent = { Icon(Icons.Filled.Computer, null) }, modifier = Modifier.clickable { there = true })
                }
            }
        },
        confirmButton = {
            // Each of them then ends as not sent, and the page hears of it above.
            TextButton(onClick = { if (busy) sending.forEach { it.cancel.cancel() } else onDone(emptyList()) }) { Text(if (ask.folder) "סגור" else "ביטול") }
        },
    )
}

/** Files of the computer, over the whole screen. With [many] they are marked, and otherwise a tap on one is the choice. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComputerFilePicker(s: Session, many: Boolean, onBack: () -> Unit, onPick: (List<RemoteItem>) -> Unit,
                       /** One folder is picked, and not files. Not a whole drive. */
                       folder: Boolean = false, title: String = "קובץ מהמחשב") {
    /** The folder that is shown ("": the drives and the usual folders). */
    var path by remember { mutableStateOf("") }
    var again by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<RemoteListing?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    /** Also of folders that were left. */
    val chosen = remember { mutableStateListOf<RemoteItem>() }
    LaunchedEffect(path, again) {
        list = null
        error = null
        try { list = withContext(Dispatchers.IO) { RemoteFs.list(s, path) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = Heb.of(e) }
    }
    /** After an error too: the folder above isn't known then, and the beginning always is. */
    fun up() { if (path.isEmpty()) onBack() else path = list?.parent ?: "" }
    BackHandler { up() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (path.isEmpty()) title else path.trimEnd('\\', '/').substringAfterLast('\\').substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
                actions = { IconButton(onClick = onBack) { Icon(Icons.Filled.Close, "ביטול") } },
            )
        },
        bottomBar = {
            val name = path.trimEnd('\\').substringAfterLast('\\')
            if (folder && list != null && name.isNotEmpty() && !name.endsWith(':'))
                Button(modifier = Modifier.fillMaxWidth().padding(12.dp), onClick = { onPick(listOf(RemoteItem(name, path, true, 0, 0))) }) { Text("בחר את התיקייה הזו") }
            if (many && chosen.isNotEmpty()) Button(modifier = Modifier.fillMaxWidth().padding(12.dp), onClick = { onPick(chosen.toList()) }) {
                Text(if (chosen.size == 1) "בחר קובץ אחד" else "בחר ${chosen.size} קבצים")
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val now = list
            error?.let {
                Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { again++ }) { Text("נסה שוב") }
            }
            if (now == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (now != null && now.items.isEmpty()) Text("התיקייה ריקה.", Modifier.padding(16.dp))
            if (now != null) LazyColumn(Modifier.fillMaxSize()) {
                // Folders first, as the computer sorted them.
                items(now.items.sortedBy { !it.isDir }, key = { it.path }) { i ->
                    val marked = chosen.any { it.path == i.path }
                    ListItem(
                        headlineContent = { Text(i.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = if (i.isDir) null else ({ Text(Transfer.formatSize(i.size)) }),
                        leadingContent = { Icon(if (i.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                        trailingContent = if (many && !i.isDir) ({ Checkbox(marked, null) }) else null,
                        modifier = Modifier.clickable {
                            when {
                                i.isDir -> path = i.path
                                folder -> {}
                                !many -> onPick(listOf(i))
                                marked -> chosen.removeAll { it.path == i.path }
                                else -> chosen += i
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Android's own windows for a date and for a time. [onDone] gets the value as the page's field writes it: "" clears it, null leaves it. */
@Composable
fun DateAskDialog(ask: DateAsk, onDone: (String?) -> Unit) {
    val ctx = LocalContext.current
    val done by rememberUpdatedState(onDone)
    DisposableEffect(ask) {
        var open: SystemDialog? = null
        var over = false
        fun end(v: String?) { if (!over) { over = true; done(v) } }
        val win = inHebrew(ctx)
        val today = Calendar.getInstance().run {
            PageDate(get(Calendar.YEAR), get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH), get(Calendar.HOUR_OF_DAY), get(Calendar.MINUTE))
        }
        val start = PageDate.of(ask.kind, ask.value, today) ?: PageDate.of(ask.kind, ask.min, today)?.takeIf { it.text(ask.kind) > today.text(ask.kind) } ?: today

        /** In Hebrew, whatever the phone's language is. */
        fun show(d: SystemDialog, click: DialogInterface.OnClickListener) {
            d.setButton(DialogInterface.BUTTON_POSITIVE, "אישור", click)
            d.setButton(DialogInterface.BUTTON_NEGATIVE, "ביטול") { x, _ -> x.cancel() }
            if (!ask.need && ask.value.isNotEmpty()) d.setButton(DialogInterface.BUTTON_NEUTRAL, "נקה") { _, _ -> end("") }
            d.setOnCancelListener { end(null) }
            open = d
            d.show()
        }
        fun time(day: PageDate) = TimePickerDialog(win, { _, h, m -> end(day.copy(hour = h, minute = m).text(ask.kind)) }, day.hour, day.minute, true).let { show(it, it) }
        fun date() = DatePickerDialog(win, { _, y, m, d ->
            val day = PageDate(y, m + 1, d, start.hour, start.minute)
            if (ask.kind == "datetime-local") time(day) else end(day.text(ask.kind))
        }, start.year, start.month - 1, start.day).let { d ->
            PageDate.of(ask.kind, ask.min, today)?.let { d.datePicker.minDate = millis(it) }
            PageDate.of(ask.kind, ask.max, today)?.let { m ->
                val last = Calendar.getInstance().apply { timeInMillis = millis(m); set(Calendar.HOUR_OF_DAY, 23) }
                // The limit is the whole month, or the whole week.
                if (ask.kind == "month") last.set(Calendar.DAY_OF_MONTH, last.getActualMaximum(Calendar.DAY_OF_MONTH))
                if (ask.kind == "week") last.add(Calendar.DAY_OF_MONTH, 6)
                if (last.timeInMillis > d.datePicker.minDate) d.datePicker.maxDate = last.timeInMillis
            }
            show(d, d)
            // The window itself doesn't show a title next to its calendar.
            when (ask.kind) { "month" -> "בחר יום כלשהו בחודש"; "week" -> "בחר יום כלשהו בשבוע"; else -> null }?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        }
        if (ask.kind == "time") time(start) else date()
        onDispose {
            over = true
            runCatching { open?.dismiss() }
        }
    }
}

/** For Android's own windows: names of days and months in Hebrew, from right to left, also on a phone in another language, and the app's color. */
private fun inHebrew(ctx: Context): Context = ContextThemeWrapper(ctx, R.style.SystemWindows).apply {
    applyOverrideConfiguration(Configuration(ctx.resources.configuration).apply { setLocale(Locale("he")); setLayoutDirection(Locale("he")) })
}

/** The beginning of that day here. */
private fun millis(d: PageDate): Long = Calendar.getInstance().apply { clear(); set(d.year, d.month - 1, d.day) }.timeInMillis
