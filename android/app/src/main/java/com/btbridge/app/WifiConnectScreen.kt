package com.btbridge.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Session
import com.btbridge.app.core.WifiConnect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Connect over Wi-Fi", without Bluetooth (PROTOCOL.md section 9): scan the computer's code, pick it from the network, or type its address. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WifiConnectScreen(onBack: () -> Unit, onConnected: (Session) -> Unit) {
    val b = App.bridge
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var camera by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var searches by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<List<WifiConnect.Found>>(emptyList()) }
    var address by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    fun connect(t: WifiConnect.Target) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                onConnected(withContext(Dispatchers.IO) { b.connectWifi(t) })
            } catch (_: java.util.concurrent.CancellationException) {
            } catch (e: Exception) {
                message = Heb.of(e)
            } finally {
                busy = false
            }
        }
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera = true else message = "בלי הרשאת מצלמה אי אפשר לסרוק את הקוד. אפשר להקליד את הכתובת שמופיעה במחשב."
    }

    LaunchedEffect(searches) {
        searching = true
        found = runCatching { withContext(Dispatchers.IO) { b.findComputers() } }.getOrDefault(emptyList())
        searching = false
    }

    BackHandler { if (camera) camera = false else onBack() }

    Scaffold(topBar = {
        TopAppBar(title = { Text("התחבר בוויפי") }, navigationIcon = {
            IconButton(onClick = { if (camera) camera = false else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") }
        })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (camera) {
                Text("כוון את המצלמה אל הקוד שבמסך המחשב.")
                AndroidView(modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f), factory = { c ->
                    QrScanView(c, onText = { text ->
                        val t = WifiConnect.parseQr(text)
                        // Some other code in front of the camera: keep looking.
                        if (t != null && camera) { camera = false; connect(t) }
                        t != null
                    }, onFail = {
                        camera = false
                        message = "המצלמה לא נפתחה. אפשר להקליד את הכתובת שמופיעה במחשב."
                    })
                })
                return@Column
            }
            Text("במחשב: פתח את גשר בלוטוס ולחץ \"הוסף מכשיר\" ואז \"חיבור בוויפי\". שני המכשירים צריכים להיות באותה רשת. אין צורך באינטרנט.")
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text("מתחבר…", Modifier.padding(horizontal = 8.dp))
            }
            if (hasCamera(ctx)) Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera = true
                else askCamera.launch(Manifest.permission.CAMERA)
            }) { Text("סרוק את הקוד שבמחשב") }

            HorizontalDivider()
            Text("מחשבים ברשת הזו", fontWeight = FontWeight.SemiBold)
            if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
            // A computer we don't know tells its name only while its window is open; without it there is nothing to connect to.
            val shown = found.mapNotNull { f ->
                val known = b.store.findByFp(f.fp)
                val name = known?.let { b.store.nameFor(it.fp, it.name) } ?: f.name
                if (name == null) null else Triple(f, name, known != null)
            }
            shown.forEach { (f, name, known) ->
                ListItem(
                    headlineContent = { Text(name) },
                    supportingContent = { Text((if (known) "מוכר · " else "") + f.ip) },
                    leadingContent = { Icon(Icons.Filled.Computer, null) },
                    // The answer to the search isn't proven: only the fingerprint of a computer we know is held against it.
                    modifier = Modifier.combinedClick(onClick = { connect(WifiConnect.Target(listOf(f.ip), f.port, f.fp.takeIf { known })) }, onLongClick = {}),
                )
            }
            if (!searching && shown.isEmpty()) Text(
                if (found.isEmpty()) "לא נמצאו מחשבים. יש רשתות שחוסמות חיפוש: אפשר לסרוק את הקוד או להקליד את הכתובת."
                else "גשר בלוטוס פתוח במחשב ברשת הזו, אבל צריך לפתוח בו את \"חיבור בוויפי\".",
                style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = !searching, onClick = { searches++ }) { Text("חפש שוב") }

            HorizontalDivider()
            Text("או הקלד את הכתובת שמופיעה במחשב", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(address, { address = it }, label = { Text("לדוגמה 192.168.1.5") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            OutlinedButton(enabled = !busy && address.isNotBlank(), onClick = {
                val t = WifiConnect.parseAddress(address)
                if (t == null) message = "הכתובת לא נכונה. היא בנויה מארבעה מספרים עם נקודות ביניהם, כמו 192.168.1.5." else connect(t)
            }) { Text("התחבר לכתובת") }
        }
    }
    message?.let { MessageDialog(it) { message = null } }
}

private fun hasCamera(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

/** A first connection to an address or a search result: nothing vouches for the computer except the user's comparison. */
@Composable
fun IdentityPrompt() {
    val req by App.bridge.identityRequest.collectAsState()
    val r = req ?: return
    AlertDialog(
        onDismissRequest = { r.answer.complete(false) },
        title = { Text("זה המחשב שלך?") },
        text = {
            Column {
                Text("השווה את המספר הזה למספר שבחלון \"חיבור בוויפי\" במחשב \"${r.peerName}\":")
                Text(r.digits, Modifier.padding(vertical = 10.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("אם המספרים שונים, מישהו אחר ברשת מתחזה למחשב. אל תמשיך.")
            }
        },
        confirmButton = { TextButton(onClick = { r.answer.complete(true) }) { Text("המספרים זהים") } },
        dismissButton = { TextButton(onClick = { r.answer.complete(false) }) { Text("ביטול") } },
    )
}
