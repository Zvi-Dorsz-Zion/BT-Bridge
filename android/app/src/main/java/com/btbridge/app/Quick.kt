package com.btbridge.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import com.btbridge.app.core.Session
import kotlinx.coroutines.flow.MutableStateFlow

/** What the widget ([BridgeWidget]) and a long press on the app's icon (xml/shortcuts.xml) open. The names are part of the actions there. */
enum class QuickWhat(val title: String) {
    FILES("קבצים"), BROWSE("גלישה"), APPS("תוכנות"), SCREEN("מסך המחשב"), SCAN("סריקת קוד");

    /** Why it can't be done with this device, or null. The same as what the computer's own screen offers ([DeviceScreen]). */
    fun refuse(s: Session): String? {
        val able = s.peerOs == "windows" && when (this) {
            FILES, SCREEN -> true
            BROWSE, SCAN -> s.has("browser") || FastWeb.offered(s)
            APPS -> s.has("window") || s.has("browser")
        }
        return when {
            able -> null
            s.peerOs != "windows" -> "זה לא מחשב. צריך לבחור מחשב שמותקן בו גשר בלוטוס."
            else -> "צריך לעדכן את גשר בלוטוס במחשב הזה."
        }
    }
}

class QuickGo(val fp: String, val what: QuickWhat)

object Quick {
    private const val ACTION = "com.btbridge.app.quick."

    /** Set by [QuickActivity], and taken by the main screen. */
    val pending = MutableStateFlow<QuickGo?>(null)

    fun intent(ctx: Context, what: QuickWhat): Intent =
        Intent(ACTION + what.name).setClass(ctx, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun of(intent: Intent): QuickWhat? = QuickWhat.entries.firstOrNull { ACTION + it.name == intent.action }
}

/**
 * Opens the app at what was asked for. With one connected computer at once; when none is connected, the last one is connected first,
 * and with several the user picks.
 */
class QuickActivity : ComponentActivity() {
    /** Bumped in onResume, so the list is read again after returning from the system's Bluetooth question. */
    private val resumed = mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumed.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeService.start(this)
        val b = App.bridge
        val what = Quick.of(intent)
        // Before the first password there is nothing to connect with, and the app begins by asking for it.
        if (what == null || !b.store.hasPassword) {
            openApp()
            return
        }
        if (what == QuickWhat.SCAN && !hasCamera(this)) {
            Toast.makeText(this, "אין מצלמה במכשיר הזה", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val able = b.sessions.value.filter { what.refuse(it) == null }
        able.singleOrNull()?.let {
            show(it, what)
            return
        }
        setContent {
            BridgeTheme {
                Surface {
                    ConnectFirst("${what.title}: באיזה מחשב?", null, b.store.lastDevice, byItself = able.isEmpty(), resumed.intValue,
                        refuse = { what.refuse(it) }, onLocked = { setFinishOnTouchOutside(!it) }, onReady = { show(it, what) }, onCancel = { finish() })
                }
                IdentityPrompt()
                PasswordPrompt()
            }
        }
    }

    private fun show(s: Session, what: QuickWhat) {
        Quick.pending.value = QuickGo(s.peerFp, what)
        openApp()
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
