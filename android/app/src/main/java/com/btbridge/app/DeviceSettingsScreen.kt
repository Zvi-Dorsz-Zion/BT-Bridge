package com.btbridge.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.BrowserWay
import com.btbridge.app.core.DeviceSettings
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Setting
import com.btbridge.app.core.SettingGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The settings of this phone that a computer may see and change (PROTOCOL.md section 4, "settings"). Not among them, on purpose: the
 * password, the known devices, the approved apps, and "let known devices control this phone". Android's permissions are only shown.
 */
fun ownSettings(b: Bridge, ctx: Context): List<SettingGroup> {
    val st = b.store
    fun toggle(id: String, title: String, detail: String, now: Boolean, ask: String = "", set: (Boolean) -> Unit) =
        Setting(id, title, DeviceSettings.SWITCH, now, detail, ask = ask, set = { set(it as Boolean) })
    fun choice(id: String, title: String, detail: String, options: List<Pair<String, String>>, now: String, set: (String) -> Unit) =
        Setting(id, title, DeviceSettings.CHOICE, if (options.any { it.first == now }) now else options[0].first, detail, options, set = { set(it as String) })
    fun allowed(title: String, detail: String, ok: Boolean) = Setting("", title, DeviceSettings.INFO, ok, if (ok) "" else detail)

    return listOfNotNull(
        SettingGroup("כללי", listOf(
            Setting("name", "שם הטלפון", DeviceSettings.TEXT, st.deviceName, "השם החדש יופיע במכשירים האחרים מהחיבור הבא.", set = { st.setDeviceName(it as String) }),
            choice("cleanup", "מחיקת קבצים שנפתחו בטלפון רק לצפייה", "קבצים שהורדו לטלפון נשמרים ולא נמחקים.",
                viewCleanupChoices.map { (h, label) -> h.toString() to "אחרי $label" }, st.viewCleanupHours.toString()) { st.viewCleanupHours = it.toInt() },
        )),
        SettingGroup("חיבור", listOfNotNull(
            if (DirectHotspot.supported) toggle("direct", "רשת ישירה, כשאין רשת משותפת", "הטלפון פותח נקודה חמה זמנית למחשב, להעברות גדולות ולשליטה.",
                st.directMode != "off") { st.directMode = if (it) "auto" else "off" } else null,
            toggle("wifionly", "וויפי בלבד: לא להשתמש בבלוטוס", "שני המכשירים צריכים להיות באותה רשת.", st.wifiOnly,
                ask = "הטלפון יפסיק לקבל חיבורים בבלוטוס. אם המכשירים לא באותה רשת וויפי, החיבור עלול להתנתק, ואז אפשר יהיה להחזיר את ההגדרה רק בטלפון עצמו.") {
                st.wifiOnly = it
                b.applyWifiOnly()
            },
        )),
        SettingGroup("שיתוף", listOf(
            toggle("clipboard", "לוח הדבקה משותף", "טקסט שמעתיקים באחד המכשירים אפשר להדביק בשני. צריך שיהיה דלוק בשניהם.", st.shareClipboard) { st.shareClipboard = it },
            toggle("notifications", "התראות הטלפון במחשב", "התראות שמופיעות בטלפון יופיעו גם במחשב, ליד השעון." +
                (if (BridgeNotifications.isEnabled(ctx)) "" else " צריך לאשר בטלפון \"גישה להתראות\"."), st.forwardNotifications) { st.forwardNotifications = it },
        )),
        SettingGroup("דפדפן", listOfNotNull(
            choice("browserway", "איך הדפדפן שבטלפון מציג דפים", "במצב המהיר הדף רץ בטלפון עצמו, בלי ההתחברויות של המחשב. בשאר הוא רץ בדפדפן הנפרד שבמחשב.",
                BrowserWay.entries.filter { (it != BrowserWay.FAST || FastWeb.supported) && (it != BrowserWay.LIVE || FastWeb.copies) }.map { it.id to wayName(it) }, st.browserWay.id) { st.browserWay = BrowserWay.of(it) },
            choice("browserfiles", "קובץ שירד בדפדפן שבמחשב", "קובץ מעל 20 מ״ב, כשיש רק בלוטוס: הטלפון שואל קודם. הקובץ נשאר גם במחשב.",
                listOf("auto" to "להעביר לטלפון לבד", "ask" to "לשאול", "never" to "להשאיר במחשב"), st.browserFiles) { st.browserFiles = it },
            if (st.offersWork) choice("offersites", "הצעת הבחירות שלך לרשימת האתרים המשותפת", "נשלחים רק שם האתר והדרך שנבחרה.",
                listOf("ask" to "לשאול כל פעם", "auto" to "לשלוח אוטומטית", "never" to "לא לשלוח"), st.offerSites) { st.offerSites = it } else null,
        )),
        SettingGroup("הרשאות של אנדרואיד. אפשר לשנות אותן רק בטלפון", listOfNotNull(
            allowed("גישה לכל הקבצים", "בלי זה המחשב לא רואה את כל הקבצים.", st.allFiles),
            if (BridgeAccessibility.gesturesSupported) allowed("שליטה מהמחשב (נגישות)", "בלי זה המחשב רק רואה את המסך.", BridgeAccessibility.isEnabled(ctx)) else null,
            allowed(if (DirectHotspot.supported) "מיקום (לרשת ישירה ולחיפוש מכשירים)" else "מיקום (לחיפוש מכשירים)", "", nearbyGranted(ctx)),
            allowed("התראות של גשר בלוטוס", "בלי זה הטלפון לא מודיע כשמגיע קובץ.", androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()),
            allowed("גישה להתראות", "בלי זה התראות הטלפון לא מופיעות במחשב.", BridgeNotifications.isEnabled(ctx)),
            if (Build.VERSION.SDK_INT >= 23) allowed("פעולה ברקע בלי הגבלה", "בלי זה החיבור עלול להתנתק כשהמסך כבוי.", batteryUnrestricted(ctx)) else null,
            allowed("התקנת אפליקציות", "בלי זה אי אפשר להתקין אפליקציות שנשלחו מהמחשב.", LocalFiles.canInstallApps(ctx)),
        )),
    )
}

/** After how many hours a file that was only viewed is deleted. */
val viewCleanupChoices = listOf(1 to "שעה", 6 to "6 שעות", 24 to "יום", 24 * 7 to "שבוע")

/** Settings ← the computer's settings: what the connected computer says that can be changed in it. Inside a column that scrolls. */
@Composable
fun ComputerSettings() {
    val b = App.bridge
    val scope = rememberCoroutineScope()
    val sessions by b.sessions.collectAsState()
    val able = sessions.filter { it.peerOs == "windows" && it.has("settings") }
    var chosen by rememberSaveable { mutableStateOf("") }
    val s = able.firstOrNull { it.peerFp == chosen } ?: able.firstOrNull()
    if (s == null) {
        Text("אין עכשיו מחשב מחובר שאפשר לשנות את ההגדרות שלו מכאן. במחשב צריכה להיות גרסה 0.16 ומעלה.")
        return
    }
    if (able.size > 1) {
        able.forEach { x ->
            Row(Modifier.fillMaxWidth().clickable { chosen = x.peerFp }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(x === s, null, Modifier.padding(end = 12.dp))
                Text(b.displayName(x), Modifier.weight(1f))
            }
        }
        HorizontalDivider()
    }

    // Another connection, also of the same computer, is asked anew.
    var groups by remember(s) { mutableStateOf<List<SettingGroup>?>(null) }
    var failed by remember(s) { mutableStateOf<String?>(null) }
    var again by remember(s) { mutableIntStateOf(0) }
    /** The setting that is being changed now. */
    var busy by remember(s) { mutableStateOf<String?>(null) }
    var asking by remember(s) { mutableStateOf<Setting?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s, again) {
        failed = null
        try { groups = withContext(Dispatchers.IO) { DeviceSettings.parse(s.request(JSONObject().put("op", "settings-get"))) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = Heb.of(e) }
    }

    fun change(x: Setting, to: Any) {
        if (busy != null) return
        busy = x.id
        scope.launch {
            try {
                withContext(Dispatchers.IO) { s.request(JSONObject().put("op", "settings-set").put("id", x.id).put("value", to)) }
                groups = groups?.map { g -> SettingGroup(g.title, g.items.map { if (it.id == x.id && it.kind != DeviceSettings.INFO) it.copy(value = to) else it }) }
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = "\"${x.title}\" לא השתנה.\n\n${Heb.of(e)}" }
            finally { busy = null }
        }
    }

    val all = groups
    when {
        failed != null -> {
            Text(failed!!, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { again++ }) { Text("נסה שוב") }
        }
        all == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> {
            Text("שינוי כאן נשמר מיד ב\"${b.displayName(s)}\".", style = MaterialTheme.typography.bodySmall)
            all.forEachIndexed { i, g ->
                if (i > 0) HorizontalDivider()
                Text(g.title, fontWeight = FontWeight.SemiBold)
                g.items.forEach { x ->
                    // A key for each: what is being typed in one of them stays when another one changes.
                    androidx.compose.runtime.key(x.kind, x.id, x.title) {
                        SettingRow(x, enabled = busy == null) { to -> if (to == true && x.ask.isNotEmpty()) asking = x else change(x, to) }
                    }
                }
            }
        }
    }
    asking?.let { x ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(x.title) },
            text = { Text(x.ask) },
            confirmButton = { TextButton(onClick = { asking = null; change(x, true) }) { Text("הדלק בכל זאת") } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("ביטול") } },
        )
    }
    message?.let { MessageDialog(it) { message = null } }
}

@Composable
private fun SettingRow(x: Setting, enabled: Boolean, change: (Any) -> Unit) {
    when (x.kind) {
        DeviceSettings.SWITCH -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(x.title)
                Detail(x)
            }
            Switch(x.value == true, { change(it) }, enabled = enabled)
        }
        // The choice stands under its title, and not beside it: a small screen has no room for both.
        DeviceSettings.CHOICE -> Column(Modifier.fillMaxWidth()) {
            var menu by remember { mutableStateOf(false) }
            Text(x.title)
            Detail(x)
            Box {
                OutlinedButton(onClick = { menu = true }, enabled = enabled) { Text(x.options.firstOrNull { it.first == x.value }?.second ?: "בחר") }
                DropdownMenu(menu, { menu = false }) {
                    x.options.forEach { (v, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; if (v != x.value) change(v) }) }
                }
            }
        }
        DeviceSettings.TEXT -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var typed by remember(x.value) { mutableStateOf(x.value as String) }
            val style = MaterialTheme.typography.bodyLarge
            OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(x.title) }, singleLine = true,
                textStyle = if (x.ltr) style.copy(textDirection = TextDirection.Ltr) else style)
            Detail(x)
            Button(enabled = enabled && typed.isNotBlank() && typed.trim() != x.value, onClick = { change(typed.trim()) }) { Text("שמור") }
        }
        DeviceSettings.INFO -> Column(Modifier.fillMaxWidth()) {
            val ok = x.value == true
            Text((if (ok) "✓ " else "✗ ") + x.title, color = if (ok) MaterialTheme.colorScheme.success else MaterialTheme.colorScheme.error)
            Detail(x)
        }
    }
}

@Composable
private fun Detail(x: Setting) {
    if (x.detail.isNotEmpty()) Text(x.detail, style = MaterialTheme.typography.bodySmall)
}
