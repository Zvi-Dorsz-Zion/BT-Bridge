package com.btbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Which device? The connected and known ones, the other paired ones, and ways to add a new one. For the small screens
 * that open from other apps: "share" ([ShareActivity]) and whatever goes through [ConnectFirst].
 * [resumed] changes when the screen comes back, so the list is read again. [busy] is the key of the row being connected.
 */
@SuppressLint("MissingPermission")
@Composable
fun DevicePicker(
    resumed: Int, busy: String?, enabled: Boolean, onPick: (DeviceRow) -> Unit, onScan: () -> Unit, onWifi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val b = App.bridge
    val ctx = LocalContext.current
    val sessions by b.sessions.collectAsState()
    val status by b.listenStatus.collectAsState()
    val storeVersion by b.store.version.collectAsState()
    val finding by b.findingFastLink.collectAsState()
    var showOthers by rememberSaveable { mutableStateOf(false) }
    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    // A known device that isn't paired any more can still be reached over Wi-Fi.
    val (mine, others) = remember(sessions, status, storeVersion, resumed) { deviceRows(b) }

    @Composable
    fun DeviceItem(d: DeviceRow) {
        ListItem(
            headlineContent = { Text(d.name) },
            supportingContent = {
                Text(when {
                    busy == d.key && finding > 0 -> "מחפש חיבור מהיר…"
                    d.session != null -> "מחובר"
                    busy == d.key -> "מתחבר…"
                    d.trusted -> "לא מחובר · יתחבר עכשיו"
                    else -> "מזווג · הקש כדי להתחבר"
                })
            },
            leadingContent = { Icon(if (d.trusted) Icons.Filled.Computer else Icons.Filled.Bluetooth, null) },
            trailingContent = { if (busy == d.key) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) },
            modifier = Modifier.clickable(enabled = enabled) { onPick(d) },
        )
    }

    LazyColumn(modifier) {
        val wifiOnly = b.store.wifiOnly
        if (!wifiOnly && !b.hasBtPermission()) item {
            Notice("צריך לאשר הרשאת בלוטוס.", "אשר") { btPermission.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT)) }
        } else if (!wifiOnly && b.adapter()?.isEnabled == false) item {
            Notice("הבלוטוס כבוי.", "הדלק") { ctx.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        }
        items(mine, key = { "m" + it.key }) { DeviceItem(it) }
        if (others.isNotEmpty()) {
            val show = showOthers || mine.isEmpty()
            if (mine.isNotEmpty()) item {
                TextButton(onClick = { showOthers = !showOthers }) {
                    Text(if (show) "הסתר מזווגים נוספים" else "מזווגים נוספים (${others.size})")
                }
            }
            if (show) items(others, key = { "o" + it.key }) { DeviceItem(it) }
        }
        item {
            Column {
                if (!wifiOnly) TextButton(enabled = enabled, onClick = onScan) { Text("חפש וצמד מכשיר חדש") }
                TextButton(enabled = enabled, onClick = onWifi) { Text("התחבר בוויפי") }
            }
        }
    }
}

/**
 * A small window for what needs a connected computer: the list of devices, connecting to the one that was picked, and then [onReady].
 * [byItself]: [computer], or the only one there is, is connected without asking, and the list is there in case it can't be.
 * [refuse]: why this device won't do, or null. [onLocked]: a touch outside the window must not close it in the middle of connecting.
 */
@Composable
fun ConnectFirst(
    title: String, detail: String?, computer: String, byItself: Boolean, resumed: Int, refuse: (Session) -> String?,
    onLocked: (Boolean) -> Unit, onReady: (Session) -> Unit, onCancel: () -> Unit,
) {
    val b = App.bridge
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    /** Adding a new computer; what was asked for waits here meanwhile. */
    var scanning by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(false) }
    /** The computer that is meant was already tried by itself. */
    var tried by rememberSaveable { mutableStateOf(false) }
    val locked = busy != null || scanning || wifi
    SideEffect { onLocked(locked) }

    /** Goes on with the device [key], connecting first ([open], blocking) when needed. */
    fun openOn(key: String, open: () -> Session) {
        if (busy != null) return
        busy = key
        error = null
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { open() }
                val why = refuse(s)
                if (why == null) onReady(s) else error = why
            } catch (e: Exception) {
                if (e !is java.util.concurrent.CancellationException) error = com.btbridge.app.core.Heb.of(e)
            } finally {
                busy = null
            }
        }
    }

    LaunchedEffect(Unit) {
        if (tried || !byItself) return@LaunchedEffect
        tried = true
        val known = deviceRows(b).first
        (known.firstOrNull { it.fp == computer } ?: known.singleOrNull())?.let { d -> openOn(d.key) { d.session ?: b.connectTo(d.device, d.fp) } }
    }

    if (scanning) {
        ScanScreen(onBack = { scanning = false }, onConnected = { s ->
            scanning = false
            openOn(s.peerAddress) { s }
        })
        return
    }
    if (wifi) {
        WifiConnectScreen(onBack = { wifi = false }, onConnected = { s ->
            wifi = false
            openOn(s.peerFp) { s }
        })
        return
    }

    Column(Modifier.padding(16.dp)) {
        Text(title, Modifier.padding(bottom = if (detail == null) 8.dp else 0.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
        detail?.let { Text(it, Modifier.padding(bottom = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        // The list gives way on a small screen, so "cancel" below it always stays in view.
        DevicePicker(resumed, busy, enabled = busy == null,
            onPick = { d -> openOn(d.key) { d.session ?: b.connectTo(d.device, d.fp) } },
            onScan = { error = null; scanning = true }, onWifi = { error = null; wifi = true },
            modifier = Modifier.weight(1f, fill = false))
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("ביטול") }
    }
}
