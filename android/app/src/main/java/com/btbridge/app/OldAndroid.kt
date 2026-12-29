package com.btbridge.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * What Android 4.4 does in another way. Everything here runs only there: whoever calls it asks [here] first, and from
 * Android 5.0 on goes the way that it always went. (What Compose needs there: com.btbridge.old and android/oldcalls.)
 */
object OldAndroid {
    /** This phone has Android 4.4. */
    val here: Boolean get() = Build.VERSION.SDK_INT < 21

    /** The whole screen for the app; a swipe from the edge shows the bars for a moment. The library does this only from 5.0 on. */
    fun fullScreen(win: Window, on: Boolean) {
        val v = win.decorView
        // A menu, a dialog or the keyboard brings the bars back, and they would stay after it.
        val away = Runnable { if (v.hasWindowFocus()) bars(v, true) }
        again?.let { v.viewTreeObserver.removeOnWindowFocusChangeListener(it) }
        again = if (on) ViewTreeObserver.OnWindowFocusChangeListener { if (it) away.run() } else null
        again?.let { v.viewTreeObserver.addOnWindowFocusChangeListener(it) }
        v.setOnSystemUiVisibilityChangeListener(if (!on) null else View.OnSystemUiVisibilityChangeListener {
            if (it and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) { v.removeCallbacks(away); v.postDelayed(away, 300) }
        })
        bars(v, on)
    }
    private var again: ViewTreeObserver.OnWindowFocusChangeListener? = null

    @Suppress("DEPRECATION")
    private fun bars(v: View, away: Boolean) {
        val flags = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        v.systemUiVisibility = if (away) v.systemUiVisibility or flags else v.systemUiVisibility and flags.inv()
    }

    /** Runs [f] when the phone joins a Wi-Fi network, and at once when it is in one already. */
    fun onWifi(ctx: Context, f: () -> Unit) {
        val r = object : BroadcastReceiver() {
            private var on = false
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION")
                val now = i.getParcelableExtra<NetworkInfo>(WifiManager.EXTRA_NETWORK_INFO)?.isConnected == true
                // It is told again and again about the same network.
                if (now && !on) f()
                on = now
            }
        }
        ctx.applicationContext.registerReceiver(r, IntentFilter(WifiManager.NETWORK_STATE_CHANGED_ACTION))
    }

    /** What a notification is known by: Android itself puts these together from 5.0 on. */
    fun key(n: StatusBarNotification): String = "${n.packageName}|${n.tag ?: ""}|${n.id}"

    /**
     * An APK for the installer, which takes only a file that it can read by itself. One in the app's own folder is copied first
     * to where that is possible; the copy before it is deleted.
     */
    fun installerUri(ctx: Context, apk: File): Uri {
        if (apk.canonicalPath.startsWith(Environment.getExternalStorageDirectory().canonicalPath)) return Uri.fromFile(apk)
        val dir = File(ctx.externalCacheDir ?: return Uri.fromFile(apk), "apk")
        dir.deleteRecursively()
        return Uri.fromFile(apk.copyTo(File(dir.apply { mkdirs() }, apk.name), overwrite = true))
    }

    /** The phone's storage, and a memory card when there is one that can be read. */
    fun storages(): List<File> = (listOf(Environment.getExternalStorageDirectory().path) + System.getenv("SECONDARY_STORAGE").orEmpty().split(':'))
        .filter { it.isNotEmpty() }.map(::File).filter { it.isDirectory && it.list() != null }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
}

/** Android's own window for picking a folder exists from 5.0 on. This one takes its place in 4.4: call what it returns to open it. */
@Composable
fun rememberOldFolderPicker(onPick: (File) -> Unit): () -> Unit {
    var open by remember { mutableStateOf(false) }
    if (open) FolderDialog(onDismiss = { open = false }) { open = false; onPick(it) }
    return { open = true }
}

@Composable
private fun FolderDialog(onDismiss: () -> Unit, onPick: (File) -> Unit) {
    val places = remember { OldAndroid.storages() }
    // Null: the list of the storages, when there is more than one.
    var at by remember { mutableStateOf(places.singleOrNull()) }
    val inside = remember(at) {
        at?.let { d -> d.listFiles().orEmpty().filter { it.isDirectory && !it.isHidden }.sortedBy { it.name.lowercase() } } ?: places
    }
    fun name(f: File) = if (f == places.firstOrNull()) "זיכרון פנימי" else if (f in places) "כרטיס זיכרון" else f.name
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(at?.let { name(it) } ?: "בחירת תיקייה", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                val up = at?.takeIf { it !in places || places.size > 1 }
                if (up != null) TextButton(onClick = { at = if (up in places) null else up.parentFile }) { Text("↑ לתיקייה שמעל") }
                if (inside.isEmpty()) Text(if (at == null) "אין גישה לאחסון של הטלפון." else "אין כאן תיקיות נוספות.", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(inside, key = { it.path }) { f ->
                        Text(name(f), Modifier.fillMaxWidth().clickable { at = f }.padding(vertical = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = at != null, onClick = { at?.let(onPick) }) { Text("בחר תיקייה זו") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}
