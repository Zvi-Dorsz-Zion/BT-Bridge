package com.btbridge.app

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A link from another app, on its way to the separate browser of the computer [fp].
 * [picture]: always as a picture, because a sign-in to Google works only like that.
 * [home]: from an icon of the home screen, so it is seen like an app, without the bar. [there]: that icon was made in the computer's
 * browser, and opens there also when other pages open in the phone's own.
 */
class PendingLink(val fp: String, val url: String, val picture: Boolean = false, val home: Boolean = false, val there: Boolean = false)

object Links {
    /** Set by [LinkActivity]; the main screen opens the browser, and the browser screen takes the link. */
    val pending = MutableStateFlow<PendingLink?>(null)

    /** Only web addresses: any app can hand us a link, and others (file:, javascript:) could reach into the computer. */
    fun webAddress(text: String?): String? = text?.trim()?.takeIf {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    }

    /** The first web address inside a shared text. */
    fun inText(text: String?): String? =
        webAddress(text?.let { Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(it)?.value }?.trimEnd('.', ',', ')', ']', '"', '\'', '>'))
}

/**
 * This app as a browser: a link tapped in another app (or "share" of a link) opens in the computer's separate browser.
 * With one connected computer it goes there at once; otherwise the same list of devices as in "share" is shown.
 */
open class LinkActivity : ComponentActivity() {
    /** The computer that is meant. Empty: any. */
    protected open val computer: String get() = ""
    /** That one, or the only one there is, is connected without asking. */
    protected open val byItself get() = false
    protected open fun link(fp: String, url: String) = PendingLink(fp, url)

    /** Bumped in onResume, so the list is read again after returning from the system's Bluetooth question. */
    private val resumed = mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumed.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeService.start(this)
        val url = if (intent.action == Intent.ACTION_SEND) Links.inText(intent.getStringExtra(Intent.EXTRA_TEXT)) else Links.webAddress(intent.dataString)
        if (url == null) {
            Toast.makeText(this, "לא נמצא כאן קישור לאתר", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val able = App.bridge.sessions.value.filter { it.has("browser") }
        (able.firstOrNull { it.peerFp == computer } ?: able.singleOrNull())?.let {
            show(it, url)
            return
        }
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF60A5FA)) else lightColorScheme(primary = Color(0xFF2563EB))) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface { LinkContent(url, resumed.intValue) }
                    IdentityPrompt()
                    PasswordPrompt()
                }
            }
        }
    }

    private fun show(s: Session, url: String) {
        Links.pending.value = link(s.peerFp, url)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    @Composable
    private fun LinkContent(url: String, resumed: Int) {
        val b = App.bridge
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        /** Adding a new computer; the link waits here meanwhile. */
        var scanning by rememberSaveable { mutableStateOf(false) }
        var wifi by rememberSaveable { mutableStateOf(false) }
        /** The computer that is meant was already tried by itself. */
        var tried by rememberSaveable { mutableStateOf(false) }
        // A touch outside the window must not close it in the middle of connecting.
        val locked = busy != null || scanning || wifi
        SideEffect { setFinishOnTouchOutside(!locked) }

        /** Opens the link on the device [key], connecting first ([open], blocking) when needed. */
        fun openOn(key: String, open: () -> Session) {
            if (busy != null) return
            busy = key
            error = null
            scope.launch {
                try {
                    val s = withContext(Dispatchers.IO) { open() }
                    if (s.has("browser")) show(s, url)
                    else error = "אין דפדפן נפרד במכשיר הזה. צריך לבחור מחשב שמותקנת בו גרסה חדשה של גשר בלוטוס."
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
            Text(if (byItself) "באיזה מחשב לפתוח את האתר?" else "באיזה מחשב לפתוח את הקישור?", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text(url, Modifier.padding(bottom = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            // The list gives way on a small screen, so "cancel" below it always stays in view.
            DevicePicker(resumed, busy, enabled = busy == null,
                onPick = { d -> openOn(d.key) { d.session ?: b.connectTo(d.device, d.fp) } },
                onScan = { error = null; scanning = true }, onWifi = { error = null; wifi = true },
                modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("ביטול") }
        }
    }
}

/**
 * What an icon of the home screen opens ([HomeSites]): the same, for one site and with the computer that it was made with.
 * Also what an app of a site opens (android/site), when it was made for a site with the computer's sign-ins; it knows no computer.
 * When that one isn't connected, it is connected first, and the list of devices is there in case it can't be.
 */
class SiteActivity : LinkActivity() {
    override val byItself get() = true
    override val computer: String get() = intent.getStringExtra(HomeSites.COMPUTER) ?: ""
    override fun link(fp: String, url: String) = PendingLink(fp, url, home = true, there = intent.getBooleanExtra(HomeSites.THERE, false))
}

// ---------------------------------------------------------------------- the default browser (only if the user wants it)

fun isDefaultBrowser(ctx: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 29) ctx.service<RoleManager>()?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
    else ctx.packageManager.resolveActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.packageName == ctx.packageName

/** From Android 7.0 the system has a page of default apps; before it, "always" is chosen when a link is opened. */
val hasDefaultAppsPage = Build.VERSION.SDK_INT >= 24

/** Opens the system's question (Android 10+) or its page of default apps. The user decides there. */
@Composable
fun rememberBrowserAsk(): () -> Unit {
    val ctx = LocalContext.current
    val askedAt = remember { longArrayOf(0) }
    fun page() { if (Build.VERSION.SDK_INT >= 24) runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Refused before: Android doesn't show the question any more and answers at once. The settings page still works.
        if (!isDefaultBrowser(ctx) && System.currentTimeMillis() - askedAt[0] < 400) page()
    }
    return {
        askedAt[0] = System.currentTimeMillis()
        val roles = if (Build.VERSION.SDK_INT >= 29) ctx.service<RoleManager>() else null
        if (Build.VERSION.SDK_INT >= 29 && roles?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true)
            launcher.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
        else page()
    }
}
