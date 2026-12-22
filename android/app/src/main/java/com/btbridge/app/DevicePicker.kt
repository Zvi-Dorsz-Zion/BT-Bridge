package com.btbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Which device? The connected and known ones, the other paired ones, and ways to add a new one. For the small screens
 * that open from other apps: "share" ([ShareActivity]) and a link ([LinkActivity]).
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
