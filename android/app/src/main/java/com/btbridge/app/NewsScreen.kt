package com.btbridge.app

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.AppInfo
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Release
import com.btbridge.app.core.RemoteItem
import com.btbridge.app.core.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What is new in these versions. */
@Composable
fun NewsDialog(releases: List<Release>, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("מה חדש") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (r in releases) {
                Text("גרסה ${r.version}", fontWeight = FontWeight.SemiBold)
                for (n in r.notes) Row {
                    Text("•", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(n, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("סגור") } },
)

/** Once after an update, on the home screen ([home]), and not when the user already saw it on the computer. */
@Composable
fun NewsAfterUpdate(home: Boolean) {
    val b = App.bridge
    var shown by remember { mutableStateOf<List<Release>?>(null) }
    LaunchedEffect(home) {
        if (!home || b.unseenNews().isEmpty()) return@LaunchedEffect
        // A computer that showed it says so as soon as it is connected.
        delay(6000)
        shown = b.unseenNews().ifEmpty { return@LaunchedEffect }
        b.sawNews()
    }
    shown?.let { NewsDialog(it) { shown = null } }
}

/** The program on the computer is newer than this app, and it carries the app of its own version. */
fun computerHasNewer(s: Session): Boolean = s.peerOs == "windows" && s.has("apk") && AppInfo.compare(s.peerApp, AppInfo.version) > 0

/** Says so, with a button that brings the app from the computer and opens it, for Android to install (PROTOCOL.md section 4, "apk"). */
@Composable
fun NewerOnComputer(s: Session) {
    val b = App.bridge
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember(s) { mutableStateOf(false) }
    val list by b.transfers.collectAsState()
    val tick by b.tick.collectAsState()
    tick.let { }
    val name = "גשר בלוטוס ${s.peerApp}.apk"
    val coming = asking || list.any { it.active && it.name == name }
    fun install() {
        asking = true
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { s.request(JSONObject().put("op", "apk")) }
                openRemote(s, RemoteItem(name, r.getString("path"), false, r.getLong("size"), r.getLong("mtime")))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, Heb.of(e), Toast.LENGTH_LONG).show()
            } finally {
                asking = false
            }
        }
    }
    // The button is under the text: beside it there is no room on a narrow phone.
    Card(Modifier.fillMaxWidth().padding(16.dp, 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("במחשב מותקנת גרסה חדשה, ${s.peerApp}. בטלפון מותקנת ${AppInfo.version}.")
            Button(onClick = { install() }, enabled = !coming) { Text(if (coming) "מגיע מהמחשב…" else "התקן את הגרסה החדשה") }
        }
    }
}

/** The buttons of the notification that a newer version is out. The computer remembers the answer. */
class NewsReceiver : BroadcastReceiver() {
    companion object {
        const val NOTIFICATION = 11
        const val LATER = "later"
        const val SKIP = "skip"
    }

    override fun onReceive(context: Context, intent: Intent) {
        context.service<NotificationManager>()?.cancel(NOTIFICATION)
        val version = intent.getStringExtra("version") ?: return
        val answer = intent.action ?: return
        App.bridge.runInBackground { App.bridge.answerNews(version, answer) }
    }
}
