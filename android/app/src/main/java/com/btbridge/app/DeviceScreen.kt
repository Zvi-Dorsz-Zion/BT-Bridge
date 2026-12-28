package com.btbridge.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.RemoteFs
import com.btbridge.app.core.Session
import com.btbridge.app.core.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private class Tile(val icon: ImageVector, val title: String, val detail: String, val onClick: () -> Unit)

/** What can be done with the computer that is connected: the first screen after connecting to one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    s: Session, onBack: () -> Unit, onTransfers: () -> Unit, onFiles: () -> Unit, onBrowse: () -> Unit,
    onApps: () -> Unit, onScreen: () -> Unit, onEveryday: () -> Unit, onScanCode: () -> Unit,
) {
    val b = App.bridge
    val sessions by b.sessions.collectAsState()
    val live = sessions.firstOrNull { it === s }
    val sendFiles = rememberInboxPicker(s)
    var menu by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)

    // Only what this computer's version can do.
    val tiles = buildList {
        add(Tile(Icons.Filled.Folder, "קבצים", "עיון, הורדה והעלאה", onFiles))
        if (s.has("browser") || FastWeb.offered(s)) add(Tile(Icons.Filled.Language, "גלישה", when (val n = KeptTabs.count(s.peerFp)) {
            0 -> "אינטרנט דרך המחשב"
            1 -> "כרטיסייה אחת פתוחה"
            else -> "$n כרטיסיות פתוחות"
        }, onBrowse))
        if (s.has("window") || s.has("browser")) add(Tile(Icons.Filled.Apps, "תוכנות", "תוכנה אחת, בלי להשתלט על המסך", onApps))
        add(Tile(Icons.Filled.DesktopWindows, "מסך המחשב", "צפייה ושליטה", onScreen))
    }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                Column {
                    Text(b.displayName(s), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(live?.let { "מחובר · " + it.linkText } ?: "מנותק", style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (live != null) MaterialTheme.colorScheme.success else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = {
                IconButton(onClick = onTransfers) { Icon(Icons.Filled.SwapVert, "העברות") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "עוד") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("נתק") }, leadingIcon = { Icon(Icons.Filled.LinkOff, null) },
                            onClick = { menu = false; b.disconnect(s) })
                    }
                }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            ActiveTransferRow(onTransfers)
            if (live != null && computerHasNewer(live)) NewerOnComputer(live)
            BoxWithConstraints(Modifier.padding(12.dp, 8.dp)) {
                // On a very small screen only the names, so all four fit on it.
                val details = maxWidth >= 290.dp
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    tiles.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { TileCard(it, details, Modifier.weight(1f).fillMaxHeight()) }
                            if (pair.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                }
            }
            HorizontalDivider()
            ListItem(
                headlineContent = { Text("שלח קבצים למחשב") },
                supportingContent = { Text("ישר לתיקיית ההורדות שלו") },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.Send, null) },
                modifier = Modifier.clickable(onClick = sendFiles),
            )
            if ((s.has("browser") || FastWeb.offered(s)) && hasCamera(LocalContext.current)) {
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("סרוק קוד") },
                    supportingContent = { Text("קישור בקוד QR נפתח דרך המחשב") },
                    leadingContent = { Icon(Icons.Filled.QrCodeScanner, null) },
                    modifier = Modifier.clickable(onClick = onScanCode),
                )
            }
            if (s.has("pcweb")) {
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("הדפדפן הרגיל של המחשב") },
                    supportingContent = { Text("הכרטיסיות שפתוחות בו עכשיו") },
                    leadingContent = { Icon(Icons.Filled.Tab, null) },
                    modifier = Modifier.clickable(onClick = onEveryday),
                )
            }
        }
    }
}

@Composable
private fun TileCard(t: Tile, details: Boolean, modifier: Modifier) {
    Card(t.onClick, modifier, colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
        Column(Modifier.padding(12.dp, 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(t.icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Text(t.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            if (details) Text(t.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** "Send to computer": the files go straight into its downloads folder, wherever we are. */
@Composable
fun rememberInboxPicker(s: Session): () -> Unit {
    val b = App.bridge
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val files = uris.mapNotNull { runCatching { LocalFiles.fromUri(ctx, it) }.getOrNull() }
            if (files.sumOf { it.size } > BIG) b.ensureFastFiles(s)
            files.forEach { f ->
                b.queue(Transfer(f.name, upload = true, s.peerFp) { ss, t -> RemoteFs.upload(ss, f.open, f.size, f.mtime, f.name, t, inbox = true) })
            }
        }
    }
    return { pick.launch(arrayOf("*/*")) }
}
