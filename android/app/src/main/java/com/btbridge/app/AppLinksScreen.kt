package com.btbridge.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.btbridge.app.core.AccountState
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The colors and the direction of the app, for its small windows. */
@Composable
private fun SmallWindow(content: @Composable () -> Unit) {
    BridgeTheme { Surface { content() } }
}

/**
 * "Another app wants to work through the bridge": the user approves it once, seeing the sites and everything else that it
 * declared. Android tells who is asking, so an app can't ask in the name of another.
 */
class AppApproveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val pkg = callingPackage
        val ask = pkg?.let { AppLinks.declared(it) }
        if (pkg == null || ask == null) {
            Toast.makeText(this, "האפליקציה שביקשה להתחבר לא הצהירה מה היא צריכה", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        if (AppLinks.approved(pkg) != null) { done(); return }
        // A window of another app over this one must not make the user approve something they don't see.
        window.decorView.filterTouchesWhenObscured = true
        setContent { SmallWindow { Ask(pkg, ask) } }
    }

    private fun done() {
        setResult(Activity.RESULT_OK)
        finish()
    }

    @Composable
    private fun Ask(pkg: String, ask: AppAsk) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(pkg)
                Column {
                    Text(AppLinks.label(pkg), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    Text("רוצה לעבוד דרך גשר בלוטוס והמחשב", style = MaterialTheme.typography.bodySmall)
                }
            }
            // It scrolls, so the buttons stay in view on a small screen.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AskLines(ask)
                Text("אפשר לבטל את האישור בכל רגע: גשר בלוטוס, הגדרות, \"אפליקציות דרך הגשר\".", style = MaterialTheme.typography.bodySmall)
                Text(pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (AppLinks.approve(pkg)) done()
                    else { Toast.makeText(this@AppApproveActivity, "האישור לא נשמר", Toast.LENGTH_SHORT).show(); finish() }
                }) { Text("אשר") }
                TextButton(onClick = { finish() }) { Text("לא עכשיו") }
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val icon = remember(pkg) { runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    if (icon != null) Image(icon, null, Modifier.size(40.dp))
}

/** What was asked for, in words. */
@Composable
private fun AskLines(ask: AppAsk) {
    for (use in ask.uses) AppLinks.describe(use)?.let { Text("• $it") }
    if (ask.sites.isEmpty()) return
    Text("• לפעול בשמך באתרים האלה, עם ההתחברות שיש אליהם בדפדפן הנפרד שבמחשב:")
    for (site in ask.sites) Text(site, Modifier.padding(start = 20.dp), fontWeight = FontWeight.SemiBold)
}

/** Signing in to an account in the computer's separate browser, asked for by an app that works through the bridge or by the browser itself. */
class AppLoginActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = Links.webAddress(intent.getStringExtra("url"))
        setContent {
            SmallWindow {
                Column(Modifier.padding(16.dp)) {
                    Text("התחברות לחשבון", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { AccountContent(url) { finish() } }
                    TextButton(onClick = { finish() }) { Text("סגור") }
                }
            }
        }
    }
}

/**
 * The two ways to sign in to an account in the separate browser: in a window that is shown on the computer this once, or from the
 * phone, as a picture (Google refuses a sign-in in the other ways). After that the browser is never seen on the computer.
 * [url]: the page to sign in on. [onLeave]: the sign-in goes on in another screen.
 */
@Composable
private fun AccountContent(url: String?, onLeave: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessions by App.bridge.sessions.collectAsState()
    val s: Session? = remember(sessions) { AppLinks.computer() }
    var state by remember(s) { mutableStateOf<AccountState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val page = url ?: "https://accounts.google.com/"

    // The window on the computer opens and closes there, so it is asked about while this is seen.
    LaunchedEffect(s) {
        while (s != null) {
            if (!busy) try { state = withContext(Dispatchers.IO) { AccountState.read(s) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = Heb.of(e) }
            delay(3000)
        }
    }

    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s == null) {
            Text(if (sessions.isEmpty()) "אין מחשב מחובר." else "צריך לעדכן את גשר בלוטוס במחשב.")
            return@Column
        }
        val st = state
        if (st?.browser == "") {
            Text("לא נמצא במחשב דפדפן כרום או אדג'.")
            return@Column
        }
        if (st?.window == true) {
            Text("החלון פתוח עכשיו במחשב ${App.bridge.displayName(s)}.", fontWeight = FontWeight.SemiBold)
            Text("התחבר בו לחשבון, חכה כמה שניות וסגור את החלון. כל עוד הוא פתוח, הגלישה מהטלפון והאפליקציות שעובדות דרך הגשר מחכות.")
            return@Column
        }
        Text("מתחברים פעם אחת. אחר כך הדפדפן הזה עובד ברקע במחשב, ולא מוצג בו.", style = MaterialTheme.typography.bodySmall)
        Text("במחשב", fontWeight = FontWeight.SemiBold)
        Text("ייפתח במחשב חלון של הדפדפן הנפרד, רק הפעם. מתחברים בו לחשבון, וסוגרים אותו.", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try { state = withContext(Dispatchers.IO) { AccountState.showWindow(s, page) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = Heb.of(e) }
                    finally { busy = false }
                }
            }) { Text("הצג את החלון במחשב") }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        Text("מהטלפון", fontWeight = FontWeight.SemiBold)
        Text("דף ההתחברות ייפתח כאן כתמונה, כי גוגל לא מאפשרת להתחבר בדרכים האחרות.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = !busy, onClick = {
            Links.pending.value = PendingLink(s.peerFp, page, picture = true)
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onLeave()
        }) { Text("התחבר מהטלפון") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/** The apps that were approved: what each may do, whether it works in the background, and taking the approval back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkedAppsScreen(onBack: () -> Unit) {
    val b = App.bridge
    val ctx = LocalContext.current
    val v by b.store.version.collectAsState()
    val apps = remember(v) { b.store.linkedApps() }
    val computers = remember(v) { b.store.trusted().filter { it.os == "windows" } }
    val behind by AppLinks.behind.collectAsState()
    var removing by remember { mutableStateOf<LinkedApp?>(null) }
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text("אפליקציות דרך הגשר") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } })
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("אפליקציות אחרות בטלפון שעובדות דרך החיבור למחשב. כל אחת מבקשת אישור פעם אחת, מתוך האפליקציה עצמה.", style = MaterialTheme.typography.bodySmall)
            if (apps.isEmpty()) Text("עוד לא אושרה אף אפליקציה.")
            for (a in apps) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppIcon(a.pkg)
                    Column(Modifier.weight(1f)) {
                        Text(a.name, fontWeight = FontWeight.SemiBold)
                        if (AppLinks.approved(a.pkg) == null) Text(if (AppLinks.signature(a.pkg).isEmpty()) "לא מותקנת עכשיו" else "השתנתה מאז האישור, ותבקש אישור חדש",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { removing = a }) { Text("בטל אישור") }
                }
                AskLines(a.ask)
                for (f in a.folders) Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.path)
                        if (computers.size > 1) computers.firstOrNull { it.fp == f.fp }?.let { Text(b.store.nameFor(it.fp, it.name), style = MaterialTheme.typography.bodySmall) }
                    }
                    TextButton(onClick = { AppLinks.removeFolder(a.pkg, f) }) { Text("הסר") }
                }
                if (AppAsk.BACKGROUND in a.ask.uses) Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("פעולה ברקע")
                        Text("כל עוד מחשב מחובר. כשזה כבוי, היא עובדת רק כשהיא פתוחה.", style = MaterialTheme.typography.bodySmall)
                        behind[a.pkg]?.let { now ->
                            now.text?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (now.wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                    Switch(a.background, { AppLinks.setBackground(a.pkg, it) })
                }
                HorizontalDivider()
            }
            if (computers.size > 1) {
                Text("כשכמה מחשבים מחוברים, לעבוד עם:", fontWeight = FontWeight.SemiBold)
                for ((fp, name) in listOf("" to "הראשון שמחובר") + computers.map { it.fp to b.store.nameFor(it.fp, it.name) })
                    Row(Modifier.fillMaxWidth().clickable { b.store.appComputer = fp }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(b.store.appComputer == fp, null, Modifier.padding(end = 12.dp))
                        Text(name)
                    }
                HorizontalDivider()
            }
            Text("קובצי המחשב באפליקציות אחרות", fontWeight = FontWeight.SemiBold)
            val picker = b.store.computerInPicker
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("המחשב בבוחר הקבצים")
                    Text("כשאפליקציה מבקשת לבחור קובץ או לשמור אותו, המחשב יופיע בתפריט הצד של הבוחר, ליד \"הורדות\", כל עוד הוא מחובר. " +
                        "האפליקציה מקבלת רק את הקובץ שבחרת, ויכולה לשמור רק קבצים חדשים.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(picker, { b.store.computerInPicker = it; ComputerFiles.changed(ctx, b) })
            }
            val connected by b.sessions.collectAsState()
            if (picker && connected.any { it.peerOs == "windows" && !it.has("files") })
                Text("צריך לעדכן את גשר בלוטוס במחשב כדי שהוא יופיע.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Text("חשבון בדפדפן הנפרד", fontWeight = FontWeight.SemiBold)
            Text("אפליקציות שפועלות בשמך באתר משתמשות בהתחברות שיש אליו בדפדפן הנפרד שבמחשב.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { ctx.startActivity(Intent(ctx, AppLoginActivity::class.java)) }) { Text("התחברות לחשבון…") }
        }
    }
    removing?.let { a ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("לבטל את האישור של ${a.name}?") },
            text = { Text("היא לא תוכל לעבוד דרך המחשב עד שתאשר אותה שוב.") },
            confirmButton = { TextButton(onClick = { AppLinks.remove(a.pkg); removing = null }) { Text("בטל אישור") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("חזרה") } })
    }
}
