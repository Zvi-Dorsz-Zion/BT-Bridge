package com.btbridge.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.Session

/**
 * An approved app asks the user to pick files on the computer, or a folder that it may work with from now on. The picked files are given
 * as addresses that only that app can read, and only while its screen is there. Nothing else of the computer reaches it.
 */
class AppPickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val pkg = callingPackage
        val me = pkg?.let { AppLinks.approved(it) }
        val folder = intent.getBooleanExtra("folder", false)
        val s = AppLinks.computer()
        val why = when {
            pkg == null || me == null -> "צריך לאשר קודם את האפליקציה בגשר בלוטוס"
            folder && !AppLinks.reachesFolders(me) -> "האפליקציה לא הצהירה שהיא צריכה תיקיות במחשב"
            s == null -> "אין מחשב מחובר"
            !s.has("files") -> "צריך לעדכן את גשר בלוטוס במחשב"
            else -> null
        }
        if (why != null) {
            Toast.makeText(this, why, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // A window of another app over this one must not make the user approve something they don't see.
        window.decorView.filterTouchesWhenObscured = true
        setContent { BridgeTheme { Surface { Pick(me!!, s!!, folder, intent.getBooleanExtra("many", false)) } } }
    }

    @Composable
    private fun Pick(me: LinkedApp, s: Session, folder: Boolean, many: Boolean) {
        var chosen by remember { mutableStateOf<String?>(null) }
        ComputerFilePicker(s, many && !folder, onBack = { finish() }, onPick = { l ->
            if (folder) chosen = l.first().path else give(s, l.map { it.path })
        }, folder = folder, title = if (folder) "תיקייה בשביל ${me.name}" else "קובץ בשביל ${me.name}")
        chosen?.let { path ->
            AlertDialog(onDismissRequest = { chosen = null }, title = { Text("לתת ל${me.name} גישה לתיקייה?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(path, fontWeight = FontWeight.SemiBold)
                        if (AppAsk.FILES_READ in me.ask.uses) Text("האפליקציה תוכל לקרוא את כל הקבצים שבתיקייה הזו ובתיקיות שבתוכה, גם בלי לשאול שוב.")
                        if (AppAsk.FILES_WRITE in me.ask.uses) Text("האפליקציה תוכל לשמור שם קבצים חדשים. היא לא תוכל לשנות, להחליף או למחוק קבצים.")
                        Text("אפשר לבטל בכל רגע: גשר בלוטוס, הגדרות, \"אפליקציות דרך הגשר\".")
                    }
                },
                confirmButton = { TextButton(onClick = {
                    if (AppLinks.addFolder(me.pkg, AppFolder(s.peerFp, path))) {
                        setResult(Activity.RESULT_OK, Intent().putExtra("folder", path))
                        finish()
                    } else chosen = null
                }) { Text("אשר") } },
                dismissButton = { TextButton(onClick = { chosen = null }) { Text("ביטול") } })
        }
    }

    private fun give(s: Session, paths: List<String>) {
        val uris = paths.map { ComputerFiles.pick(this, s, it) }
        val clip = ClipData.newRawUri("", uris.first())
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        setResult(Activity.RESULT_OK, Intent().apply {
            data = uris.first()
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        finish()
    }
}
