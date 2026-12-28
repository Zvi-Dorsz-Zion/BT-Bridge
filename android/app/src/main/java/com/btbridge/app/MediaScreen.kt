package com.btbridge.app

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.btbridge.app.core.Heb
import com.btbridge.app.core.MediaNow
import com.btbridge.app.core.Player
import com.btbridge.app.core.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What plays on the computer, in any program, also one whose window isn't seen, and the computer's volume (PROTOCOL.md section 7, "media"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaScreen(s: Session, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableStateOf<MediaNow?>(null) }
    /** When [now] came, to go on counting from it. */
    var since by remember { mutableLongStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    /** Where the finger holds the volume. Null: what the computer says. */
    var level by remember { mutableStateOf<Float?>(null) }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    BackHandler(onBack = onBack)

    LaunchedEffect(Unit) {
        while (true) {
            // Not while nobody looks.
            if ((ctx as? ComponentActivity)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) try {
                now = withContext(Dispatchers.IO) { MediaNow.read(s) }
                since = System.currentTimeMillis()
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = Heb.of(e)
            }
            withTimeoutOrNull(if (s.hasWifi) 2000L else 3500L) { wake.receive() }
        }
    }

    fun act(done: () -> Unit = {}, what: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { what() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, Heb.of(e), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
            // A program needs a moment until it tells of the change.
            delay(300)
            wake.trySend(Unit)
            delay(500)
            done()
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("נגנים במחשב") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (now == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error) }
            val c = now ?: return@Column
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                if (c.players.isEmpty()) item(key = "none") {
                    Text("שום דבר לא מתנגן עכשיו במחשב. כשנגן או אתר יתחילו לנגן, הם יופיעו כאן.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(c.players, key = { it.id }) { p ->
                    PlayerRow(p, since, !busy, onDo = { what -> act { MediaNow.act(s, p, what) } }, onSeek = { to, done -> act(done) { MediaNow.act(s, p, "seek", to) } })
                    HorizontalDivider()
                }
            }
            if (c.volume != null) {
                HorizontalDivider()
                // Louder is to the right, also in Hebrew.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { act { MediaNow.mute(s, !c.mute) } }, enabled = !busy) {
                            Icon(if (c.mute) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, if (c.mute) "החזר את הקול" else "השתק")
                        }
                        Slider(level ?: c.volume.toFloat(), { level = it }, Modifier.weight(1f), valueRange = 0f..100f, onValueChangeFinished = {
                            val to = level?.toInt()
                            if (to == null || busy) level = null else act(done = { level = null }) { MediaNow.volume(s, to) }
                        })
                        Text("${(level ?: c.volume.toFloat()).toInt()}", Modifier.padding(start = 8.dp, end = 4.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerRow(p: Player, since: Long, enabled: Boolean, onDo: (String) -> Unit, onSeek: (Int, () -> Unit) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var hold by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(p.playing) { while (p.playing) { delay(1000); tick++ } }
    Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(p.app, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.title.ifBlank { "בלי שם" }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (p.artist.isNotBlank()) Text(p.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Time and its buttons go from left to right everywhere.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            if (p.length > 0) {
                val passed = if (p.playing && tick >= 0) ((System.currentTimeMillis() - since) / 1000).toInt() else 0
                val at = hold ?: (p.at + passed).coerceIn(0, p.length).toFloat()
                if ("seek" in p.can) Slider(at, { hold = it }, Modifier.fillMaxWidth(), enabled = enabled, valueRange = 0f..p.length.toFloat(),
                    onValueChangeFinished = { hold?.let { onSeek(it.toInt()) { hold = null } } })
                else LinearProgressIndicator(progress = { at / p.length }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(MediaNow.clock(at.toInt()), style = MaterialTheme.typography.bodySmall)
                    Text(MediaNow.clock(p.length), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onDo("prev") }, enabled = enabled && "prev" in p.can) { Icon(Icons.Filled.SkipPrevious, "הקודם") }
                FilledIconButton(onClick = { onDo(if (p.playing) "pause" else "play") }, Modifier.padding(horizontal = 8.dp).size(52.dp), enabled = enabled && (if (p.playing) "pause" else "play") in p.can) {
                    Icon(if (p.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (p.playing) "השהה" else "נגן")
                }
                IconButton(onClick = { onDo("next") }, enabled = enabled && "next" in p.can) { Icon(Icons.Filled.SkipNext, "הבא") }
                if ("stop" in p.can) IconButton(onClick = { onDo("stop") }, enabled = enabled) { Icon(Icons.Filled.Stop, "עצור") }
            }
        }
    }
}
