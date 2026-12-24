package com.btbridge.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Share → גשר בלוטוס" and "open with → גשר בלוטוס": asks which computer, connects (or pairs a new one) if needed,
 * and sends the files to its downloads folder.
 * Stays open until the files went out (Android lets us read shared files only while this screen lives).
 */
class ShareActivity : ComponentActivity() {
    /** Bumped in onResume, so the list is read again after returning from the system's Bluetooth question. */
    private val resumed = mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumed.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeService.start(this)
        val uris = sharedUris(intent)
        // Shared text (not a file): it goes to the computer's clipboard.
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val link = if (uris.isEmpty()) Links.inText(text) else null
        val computers = if (link == null) emptyList() else App.bridge.sessions.value.filter { it.peerOs == "windows" && it.has("open") }
        if (link != null && computers.isNotEmpty()) {
            setContent { BridgeTheme { Surface { SharedLink(link, text!!, computers) } } }
            return
        }
        if (uris.isEmpty() && !text.isNullOrEmpty()) {
            android.widget.Toast.makeText(this, ClipSend.send(text), android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        setContent {
            BridgeTheme {
                Surface { ShareContent(uris, resumed.intValue) }
                IdentityPrompt()
                PasswordPrompt()
            }
        }
    }

    /** A link: it opens in the everyday browser of the computer, or goes to its clipboard like any other text. */
    @Composable
    private fun SharedLink(link: String, text: String, computers: List<Session>) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        fun done(what: String) {
            android.widget.Toast.makeText(this, what, android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
        Column(Modifier.padding(16.dp)) {
            Text("מה לעשות עם הקישור?", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text(link, Modifier.padding(bottom = 8.dp), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            for (s in computers) TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { RemoteFs.openLink(s, link) }
                        done("הקישור נפתח במחשב")
                    } catch (e: Exception) {
                        if (e !is java.util.concurrent.CancellationException) error = com.btbridge.app.core.Heb.of(e)
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (computers.size == 1) "פתח בדפדפן של המחשב" else "פתח בדפדפן של ${App.bridge.displayName(s)}") }
            TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { done(ClipSend.send(text)) }) { Text("העתק ללוח של המחשב") }
            TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("ביטול") }
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(i: Intent): List<Uri> = when (i.action) {
        // "Open with": the file is the intent's own address.
        Intent.ACTION_VIEW -> listOfNotNull(i.data)
        Intent.ACTION_SEND -> listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE ->
            (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
        else -> emptyList()
    }

    /** A shared file copied into the app's own folder ([dir], deleted once its transfer is done). */
    private class Copied(val dir: File, val file: File, val name: String, val mtime: Long)

    /**
     * Android lets us read shared files only while this screen lives, so each one is copied into the app's own
     * folder first: the queue, a resume after a dropped connection, and closing this screen all keep working.
     * Blocking. Returns the copies, and the names of the files that could not be read.
     */
    private fun copyShared(uris: List<Uri>, made: MutableList<File>, progress: (Int) -> Unit): Pair<List<Copied>, List<String>> {
        val ok = mutableListOf<Copied>()
        val failed = mutableListOf<String>()
        uris.forEachIndexed { idx, uri ->
            progress(idx)
            var name = uri.lastPathSegment ?: "קובץ"
            var dir: File? = null
            try {
                val src = LocalFiles.fromUri(this, uri)
                name = src.name
                val d = App.bridge.newShareDir().also { dir = it; made += it }
                if (src.size > 0 && src.size > d.usableSpace - 50L * 1024 * 1024) throw java.io.IOException("ENOSPC")
                val local = File(d, name.replace('/', '_').take(100).ifBlank { "file" })
                src.open().use { input -> local.outputStream().use { out -> input.copyTo(out, 256 * 1024) } }
                ok += Copied(d, local, name, src.mtime)
            } catch (e: Exception) {
                com.btbridge.app.core.Log.w("share: could not copy $name: $e")
                dir?.let { made -= it; runCatching { it.deleteRecursively() } }
                failed += name
            }
        }
        progress(uris.size)
        return ok to failed
    }

    @Composable
    private fun ShareContent(uris: List<Uri>, resumed: Int) {
        val b = App.bridge
        val scope = rememberCoroutineScope()
        val list by b.transfers.collectAsState()
        val tick by b.tick.collectAsState()
        var busy by remember { mutableStateOf<String?>(null) }
        var sent by remember { mutableStateOf<List<Transfer>>(emptyList()) }
        var error by remember { mutableStateOf<String?>(null) }
        /** While copying: how many files were copied so far (-1 = not copying). */
        var copying by remember { mutableIntStateOf(-1) }
        /** The files went to the queue. Kept if this screen is ever created again, so nothing is sent twice. */
        var queued by rememberSaveable { mutableStateOf(false) }
        /** Searching for a new computer to pair with; the files wait here meanwhile. */
        var scanning by rememberSaveable { mutableStateOf(false) }
        /** Connecting a computer over Wi-Fi; the files wait here meanwhile. */
        var wifi by rememberSaveable { mutableStateOf(false) }
        tick.let { }
        // A touch outside the window must not close it in the middle of pairing, copying or sending.
        val locked = busy != null || scanning || wifi || sent.any { it.active }
        SideEffect { setFinishOnTouchOutside(!locked) }

        /** Sends the files to the device [key], connecting first ([open], blocking) when needed. */
        fun sendTo(key: String, open: () -> Session) {
            if (busy != null || queued || uris.isEmpty()) return
            busy = key
            error = null
            scope.launch {
                val made = mutableListOf<File>()
                try {
                    val s = withContext(Dispatchers.IO) { open() }
                    copying = 0
                    val (ok, failed) = withContext(Dispatchers.IO) { copyShared(uris, made) { copying = it } }
                    copying = -1
                    if (failed.isNotEmpty()) error = "לא ניתן היה לקרוא " +
                        (if (failed.size == 1) "את הקובץ ${failed[0]}, והוא לא נשלח." else "את הקבצים האלה, והם לא נשלחו: ${failed.joinToString(", ")}")
                    if (ok.isEmpty()) return@launch
                    if (ok.sumOf { it.file.length() } > 5L * 1024 * 1024) withContext(Dispatchers.IO) { b.ensureFastFiles(s) }
                    sent = ok.map { c ->
                        val size = c.file.length()
                        val tr = Transfer(c.name, upload = true, s.peerFp) { ss, tr ->
                            RemoteFs.upload(ss, { c.file.inputStream() }, size, c.mtime, c.name, tr, inbox = true)
                        }
                        tr.job = com.btbridge.app.core.TransferJob(c.name, c.file.path, size, c.mtime, inbox = true)
                        // The copy stays for "continue" after an error; it goes once sent or cancelled.
                        b.queue(tr) { done -> if (done || tr.cancel.isCancelled) runCatching { c.dir.deleteRecursively() } }
                        tr
                    }
                    made.clear()
                    queued = true
                } catch (e: Exception) {
                    if (e !is java.util.concurrent.CancellationException) error = com.btbridge.app.core.Heb.of(e)
                } finally {
                    // Copies that never reached the queue (an error, or this screen closed in the middle).
                    made.forEach { runCatching { it.deleteRecursively() } }
                    copying = -1
                    busy = null
                }
            }
        }

        if (scanning) {
            // Once the new computer is paired and connected, the files go to it.
            ScanScreen(onBack = { scanning = false }, onConnected = { s ->
                scanning = false
                sendTo(s.peerAddress) { s }
            })
            return
        }

        if (wifi) {
            WifiConnectScreen(onBack = { wifi = false }, onConnected = { s ->
                wifi = false
                sendTo(s.peerFp) { s }
            })
            return
        }

        Column(Modifier.padding(16.dp)) {
            Text(if (sent.isNotEmpty()) "שולח…" else if (uris.size == 1) "לאן לשלוח את הקובץ?" else "לאן לשלוח ${uris.size} קבצים?",
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text("הקבצים יישמרו בתיקיית ההורדות של המכשיר שתבחר.", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 8.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (uris.isEmpty()) Text("לא התקבלו קבצים לשליחה.")
            if (copying >= 0) Text("מכין את הקבצים לשליחה… (${minOf(copying + 1, uris.size)} מתוך ${uris.size})",
                style = MaterialTheme.typography.bodySmall)
            if (queued && sent.isEmpty()) {
                // This screen was created again after the files already went to the queue.
                Text("הקבצים כבר נשלחו לתור. אפשר לראות אותם במסך ההעברות של גשר בלוטוס.")
                TextButton(onClick = { finish() }) { Text("סגור") }
            } else if (sent.isEmpty()) {
                // The list gives way on a small screen, so "cancel" below it always stays in view.
                DevicePicker(resumed, busy, enabled = busy == null && uris.isNotEmpty(),
                    onPick = { d -> sendTo(d.key) { d.session ?: b.connectTo(d.device, d.fp) } },
                    onScan = { error = null; scanning = true }, onWifi = { error = null; wifi = true },
                    modifier = Modifier.weight(1f, fill = false))
            } else {
                list.let { }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { sent.forEach { TransferRow(it) } }
                // The files were copied to the app, so the sending goes on also after this screen closes.
                if (sent.any { it.active }) Text("אפשר לסגור את המסך הזה. השליחה תמשיך ברקע.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { finish() }) { Text("סגור") }
            }
            if (sent.isEmpty() && !queued) TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("ביטול") }
        }
    }
}
