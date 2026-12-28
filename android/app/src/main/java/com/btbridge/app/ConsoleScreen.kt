package com.btbridge.app

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.btbridge.app.core.ConsoleNow
import com.btbridge.app.core.Heb
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A window of commands on the computer (PROTOCOL.md section 7, "console"): the end of what is written there, and a line to write. A command
 * goes only after it was shown once more. [onList]: the window as any other one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConsoleScreen(s: Session, target: RemoteTarget, onList: () -> Unit, onPicture: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val window = target.window ?: return
    var now by remember { mutableStateOf<ConsoleNow?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var draft by rememberSaveable(window) { mutableStateOf("") }
    /** What waits for a yes: the command, and the tab that it is for. */
    var asked by remember { mutableStateOf<Pair<String, String>?>(null) }
    var menu by remember { mutableStateOf(false) }
    /** The end is what is looked at, also when it grows. */
    var follow by remember { mutableStateOf(true) }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    val place = rememberLazyListState()
    BackHandler(onBack = onClose)

    LaunchedEffect(Unit) {
        var first = true
        while (true) {
            val began = System.currentTimeMillis()
            // Not while nobody looks.
            if ((ctx as? ComponentActivity)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) try {
                val got = withContext(Dispatchers.IO) { ConsoleNow.read(s, window, now?.tag, first) }
                first = false
                if (got != null) now = got
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is RemoteException && e.code == "notfound" -> { gone = true; return@LaunchedEffect }
                    e is RemoteException && e.code == "noconsole" && now == null -> { onList(); return@LaunchedEffect }
                    else -> error = Heb.of(e)
                }
            }
            val took = System.currentTimeMillis() - began
            withTimeoutOrNull((took * 3).coerceIn(if (s.hasWifi) 1000L else 2500L, 10_000L)) { wake.receive() }
        }
    }

    fun act(done: () -> Unit = {}, what: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { what() }
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, Heb.of(e), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
            delay(300)
            wake.trySend(Unit)
        }
    }

    // Whether the end is seen is asked only when the user moved the list, and not when it grew by itself.
    LaunchedEffect(place.isScrollInProgress) { if (!place.isScrollInProgress && place.layoutInfo.totalItemsCount > 0) follow = !place.canScrollForward }
    LaunchedEffect(now, follow) { if (follow && now?.lines?.isNotEmpty() == true) place.scrollToItem(now!!.lines.size - 1, 100_000) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(now?.title?.ifBlank { null } ?: target.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = {
                if (!gone) Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "עוד") }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("הצג כרשימה") }, onClick = { menu = false; onList() })
                        DropdownMenuItem(text = { Text("הצג כתמונה") }, onClick = { menu = false; onPicture() })
                    }
                }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            if (gone) {
                Text("החלון נסגר במחשב.", Modifier.padding(16.dp))
                TextButton(onClick = onClose, Modifier.padding(horizontal = 8.dp)) { Text("חזרה לרשימת התוכנות") }
                return@Column
            }
            if (now == null && error == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val c = now ?: return@Column
            // Commands and what they answer are from left to right, also with Hebrew in them.
            val look = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, textAlign = TextAlign.Left)
            SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize(), state = place, contentPadding = PaddingValues(8.dp)) {
                    items(c.lines) { Text(it.ifEmpty { " " }, Modifier.fillMaxWidth(), style = look) }
                }
            }
            HorizontalDivider()
            if (c.admin) Text("החלון הזה פועל כמנהל, ולכן ווינדוס לא מאפשר לכתוב בו מכאן.", Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.bodySmall)
            else Row(Modifier.fillMaxWidth().padding(8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(draft, { draft = it.replace("\n", " ") }, Modifier.weight(1f), placeholder = { Text("פקודה") }, maxLines = 4, textStyle = look,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Text))
                IconButton(onClick = { act { ConsoleNow.stop(s, window, c.id) } }, enabled = !busy) { Icon(Icons.Filled.Stop, "עצור (Ctrl+C)", tint = MaterialTheme.colorScheme.error) }
                IconButton(onClick = { asked = draft to c.id }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.Send, "שלח") }
            }
        }
    }

    asked?.let { (line, id) ->
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(if (line.isEmpty()) "ללחוץ אנטר במחשב?" else "להריץ במחשב?") },
            text = { if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, textAlign = TextAlign.Left)) },
            confirmButton = { TextButton(onClick = { asked = null; follow = true; act(done = { if (draft == line) draft = "" }) { ConsoleNow.send(s, window, id, line) } }) { Text("הרץ") } },
            dismissButton = { TextButton(onClick = { asked = null }) { Text("ביטול") } },
        )
    }
}
