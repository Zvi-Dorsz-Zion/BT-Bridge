package com.btbridge.app

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.Release
import kotlinx.coroutines.delay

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
