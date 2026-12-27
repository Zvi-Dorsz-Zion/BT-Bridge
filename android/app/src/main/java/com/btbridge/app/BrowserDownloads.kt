package com.btbridge.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.BrowserPages
import com.btbridge.app.core.Download
import com.btbridge.app.core.Log
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import com.btbridge.app.core.TransferJob
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * The files that pages give in the browser. One that the computer's separate browser downloads (PROTOCOL.md section 7, "dl") is one line
 * in the list of transfers from its beginning: first it comes to the computer, and then from there to the phone, by itself or after a
 * question. It doesn't depend on the browser's screen, and goes on after a connection that dropped.
 */
class BrowserDownloads(private val b: Bridge) {
    /** What the browser's screens show at the bottom now. */
    val strip = MutableStateFlow<Transfer?>(null)

    /** A file began to come in the browser. */
    fun show(t: Transfer) {
        t.web = true
        strip.value = t
    }

    /** The user closed the strip, or it was there long enough. Another file that is still on its way takes the place. */
    fun hide(t: Transfer) {
        t.web = false
        strip.value = b.transfers.value.firstOrNull { it.web && it.active }
    }

    /** News of one, from the computer. */
    fun onEvent(s: Session, ev: JSONObject) = take(s, BrowserPages.download(ev))

    /** The connection is back: what happened meanwhile. Blocking. */
    fun sync(s: Session) {
        if (!s.has("dl")) return
        val all = try {
            val a = s.request(JSONObject().put("op", "downloads")).optJSONArray("items")
            (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.map { BrowserPages.download(it) }
        } catch (e: Exception) { Log.w("downloads: ${e.message}"); return }
        // The first time (also after the app was installed again): what was downloaded until now isn't news.
        if (b.store.downloadsSeen == null) b.store.sawDownloads(all.filter { it.state != "run" }.map { it.id })
        all.reversed().forEach { take(s, it) }
        val there = all.map { it.id }.toSet()
        for (t in b.transfers.value) if (t.active && t.onComputer && t.peerFp == s.peerFp && t.pc !in there) end(t, "נקטע: התוכנה במחשב נסגרה באמצע")
    }

    /** No connection to this computer now. */
    fun away(fp: String) {
        for (t in b.transfers.value) if (t.active && t.onComputer && t.peerFp == fp) { t.speed = 0; t.status = AWAY }
        b.tick.value++
    }

    @Synchronized
    private fun take(s: Session, d: Download) {
        if (d.id.isEmpty() || b.store.downloadsSeen?.contains(d.id) == true) return
        val t = b.transfers.value.firstOrNull { it.pc == d.id } ?: run {
            if (d.state != "run" && d.state != "done") { b.store.sawDownloads(listOf(d.id)); return }
            line(d.name, s.peerFp, d.id).also { b.add(it); show(it) }
        }
        if (!t.active || !t.onComputer) return
        when (d.state) {
            "run" -> {
                t.total = d.size
                t.setDone(d.got)
                t.speed = d.speed
                t.status = COMING
            }
            "done" -> arrived(s, t, d)
            else -> end(t, "ההורדה למחשב לא הושלמה")
        }
        b.tick.value++
    }

    /** A file on its way to the computer. */
    fun line(name: String, fp: String, id: String): Transfer {
        val shown = name.ifBlank { "קובץ" }
        val t = Transfer(shown, upload = false, peerFp = fp) { ss, tr ->
            val j = tr.job ?: throw IOException("הקובץ עוד לא ירד במחשב")
            fetch(fp, RemoteItem(File(j.local).name, j.remote, false, j.size, j.mtime), File(j.local)).work!!(ss, tr)
        }
        t.pc = id
        t.status = COMING
        t.cancel.onCancel {
            // Later on it is a transfer like all the others, and stops like them.
            if (!t.onComputer || !t.active) return@onCancel
            end(t, "בוטל")
            b.runInBackground {
                runCatching { b.sessionFor(fp)?.request(JSONObject().put("op", "download-stop").put("id", id)) }.onFailure { Log.w("download-stop: ${it.message}") }
            }
        }
        return t
    }

    private fun end(t: Transfer, why: String) {
        t.active = false
        t.speed = 0
        t.status = why
        t.pc?.let { b.store.sawDownloads(listOf(it)) }
        b.tick.value++
        b.saveTransfers()
    }

    /** The whole file is on the computer. */
    private fun arrived(s: Session, t: Transfer, d: Download) {
        b.store.sawDownloads(listOf(d.id))
        val name = File(d.name).name.ifBlank { t.name }
        val local = LocalFiles.unique(File(b.store.downloadDir, name))
        t.total = d.size
        t.setDone(0)
        t.speed = 0
        val way = b.store.browserFiles
        val slow = d.size > SLOW && !com.btbridge.app.core.Usb.usable(s, d.size) && runCatching { !s.dataLink.isWifi }.getOrDefault(true)
        val go = way == "auto" && !slow
        if (!go) {
            t.asks = true
            t.active = false
            t.status = if (way == "auto") "הקובץ ירד למחשב. החיבור עכשיו בבלוטוס, וההעברה לטלפון תהיה איטית." else "הקובץ ירד למחשב."
        }
        t.job = TransferJob(d.path, local.path, d.size, d.mtime)
        if (go) b.queue(t)
        else {
            b.saveTransfers()
            if (way != "never") b.notices.tryEmit(Bridge.Notice(App.CHANNEL_FILES, "$name ירד למחשב. להעברה לטלפון: העברות."))
        }
    }

    companion object {
        const val COMING = "יורד למחשב"
        const val AWAY = "החיבור נותק. ההורדה ממשיכה במחשב."
        /** Over Bluetooth alone more than this takes many minutes, so it is asked about. */
        private const val SLOW = 20L * 1024 * 1024
    }
}

/** At the bottom of the browser: the file that comes now, in one low line. */
@Composable
fun DownloadStrip(modifier: Modifier) {
    val b = App.bridge
    val t = b.browserDownloads.strip.collectAsState().value ?: return
    val tick by b.tick.collectAsState()
    tick.let { }
    val ctx = LocalContext.current
    // Waits for an answer, unless the user chose that files stay on the computer.
    val stays = t.active || t.interrupted || t.asks && b.store.browserFiles != "never"
    LaunchedEffect(t, stays) { if (!stays) { delay(12_000); b.browserDownloads.hide(t) } }
    val percent = t.percent
    val more = b.transfers.collectAsState().value.count { it !== t && it.web && it.active }
    Surface(modifier.fillMaxWidth().padding(8.dp), shape = RoundedCornerShape(12.dp), tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column {
            if (t.active && t.total > 0) LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth().height(3.dp))
            else if (t.active) LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                    Text(howFar(t) + if (more > 0) " · ועוד $more" else "", maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    t.active -> TextButton(onClick = { t.cancel.cancel() }) { Text("בטל") }
                    t.canResume -> TextButton(onClick = { b.resume(t) }) { Text(if (t.asks) "העבר" else "המשך") }
                    t.succeeded && t.resultPath != null -> TextButton(onClick = { LocalFiles.open(ctx, File(t.resultPath!!)); b.browserDownloads.hide(t) }) { Text("פתח") }
                }
                IconButton(onClick = { b.browserDownloads.hide(t) }, Modifier.size(40.dp)) { Icon(Icons.Filled.Close, "הסתר", Modifier.size(18.dp)) }
            }
        }
    }
}

/** "עובר לטלפון · 12 מתוך 40 מ״ב · 3 מ״ב בשנייה" */
private fun howFar(t: Transfer): String {
    if (!t.active) return t.status
    val what = when {
        t.onComputer -> t.status
        t.running && t.pc != null -> "עובר לטלפון"
        t.running -> "יורד לטלפון"
        else -> t.status
    }
    val done = t.done.get()
    val size = if (t.total > 0) Transfer.formatSize(done) + " מתוך " + Transfer.formatSize(t.total) else if (done > 0) Transfer.formatSize(done) else ""
    return listOf(what, size, if (t.speed > 0) Transfer.formatSize(t.speed) + " בשנייה" else "").filter { it.isNotEmpty() }.joinToString(" · ")
}
