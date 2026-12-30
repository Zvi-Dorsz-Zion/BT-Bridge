package com.btbridge.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.btbridge.app.core.BrowserProfile
import com.btbridge.app.core.Heb
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.Scanned
import com.btbridge.app.core.Session
import com.btbridge.app.core.WifiConnect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Scan a code": what the code says is shown first, and nothing opens by itself. A link opens with [onOpen]. The code of a computer
 * connects to it, and then [onConnected]; null where another computer has no place (in the middle of browsing). A link can also open on
 * the screen of [computer], in its everyday browser; null when it isn't connected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeScanScreen(onBack: () -> Unit, onOpen: (String) -> Unit, computer: Session? = null, onConnected: ((Session) -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun allowed() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var camera by remember { mutableStateOf(allowed()) }
    var seen by remember { mutableStateOf<Scanned?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera = true else message = "בלי הרשאת מצלמה אי אפשר לסרוק קוד. אפשר לאשר אותה בהגדרות של אנדרואיד, בפרטי האפליקציה."
    }
    fun start() {
        seen = null
        message = null
        if (allowed()) camera = true else ask.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (!camera) ask.launch(Manifest.permission.CAMERA) }

    fun connect(t: WifiConnect.Target) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { App.bridge.connectWifi(t) }
                onConnected?.invoke(s)
            } catch (_: java.util.concurrent.CancellationException) {
            } catch (e: Exception) {
                message = Heb.of(e)
            } finally {
                busy = false
            }
        }
    }

    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text("סריקת קוד") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (camera) {
                Text("כוון את המצלמה אל קוד QR.")
                AndroidView(modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f), factory = { c ->
                    QrScanView(c, onText = { text ->
                        val s = Scanned.of(text)
                        if (s != null && camera) {
                            camera = false
                            seen = s
                            if (s is Scanned.Computer && onConnected != null) connect(s.target)
                        }
                        s != null
                    }, onFail = { camera = false; message = "המצלמה לא נפתחה." })
                })
                return@Column
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            /** The text of the code, as it is. An address reads from left to right. */
            @Composable
            fun words(t: String, ltr: Boolean) = SelectionContainer {
                Text(t, style = MaterialTheme.typography.bodyLarge.copy(textDirection = if (ltr) TextDirection.Ltr else TextDirection.Content))
            }

            @Composable
            fun copy(t: String) = OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                ctx.service<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("קוד", t))
                Toast.makeText(ctx, "הועתק", Toast.LENGTH_SHORT).show()
            }) { Text("העתק") }

            when (val s = seen) {
                null -> {}
                is Scanned.Link -> {
                    Text("בקוד יש קישור:", fontWeight = FontWeight.SemiBold)
                    words(s.url, ltr = true)
                    Button(modifier = Modifier.fillMaxWidth(), onClick = { onOpen(s.url) }) { Text("פתח") }
                    if (computer?.has("open") == true) OpenThere(computer, s.url)
                    copy(s.url)
                }
                is Scanned.Words -> {
                    Text("בקוד יש טקסט, ולא קישור:", fontWeight = FontWeight.SemiBold)
                    words(s.text, ltr = false)
                    copy(s.text)
                }
                is Scanned.Computer ->
                    if (onConnected == null) Text("זה קוד לחיבור מחשב. כדי להתחבר, סרוק אותו מהמסך של המחשב באפליקציה, ב\"סרוק קוד\".")
                    else if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text("קוד של מחשב. מתחבר…", Modifier.padding(horizontal = 8.dp))
                    }
                    else TextButton(onClick = { connect(s.target) }) { Text("נסה להתחבר שוב") }
            }
            if (!busy) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { start() }) { Text(if (seen == null) "סרוק" else "סרוק קוד אחר") }
        }
    }
}

/** "Open in the browser on the computer": when there is more than one profile there, the user picks where. */
@Composable
private fun OpenThere(s: Session, url: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(url) { mutableStateOf(false) }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var profiles by remember(url) { mutableStateOf<List<BrowserProfile>?>(null) }

    fun run(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                work()
            } catch (_: java.util.concurrent.CancellationException) {
            } catch (e: Exception) {
                error = Heb.of(e)
            } finally {
                busy = false
            }
        }
    }

    suspend fun open(p: BrowserProfile?) {
        withContext(Dispatchers.IO) { RemoteFs.openLink(s, url, p) }
        Toast.makeText(ctx, "הקישור נפתח במחשב", Toast.LENGTH_SHORT).show()
    }

    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
        run {
            // An older version there knows only its usual browser.
            val all = if (s.has("profiles")) withContext(Dispatchers.IO) { RemoteFs.browserProfiles(s) } else emptyList()
            if (all.size > 1) profiles = all else open(null)
        }
    }) { Text("פתח בדפדפן במחשב") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    profiles?.let { all ->
        fun pick(p: BrowserProfile?) {
            profiles = null
            run { open(p) }
        }

        @Composable
        fun choice(title: String, detail: String, p: BrowserProfile?) = Column(Modifier.fillMaxWidth().clickable { pick(p) }.padding(vertical = 8.dp)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        AlertDialog(
            onDismissRequest = { profiles = null },
            title = { Text("באיזה פרופיל לפתוח?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (p in all) choice(p.name, if (p.mail.isEmpty()) p.browser else "${p.browser} · ${p.mail}", p)
                    choice("ברירת המחדל של המחשב", "כמו לחיצה על קישור במחשב", null)
                }
            },
            confirmButton = { TextButton(onClick = { profiles = null }) { Text("ביטול") } },
        )
    }
}
