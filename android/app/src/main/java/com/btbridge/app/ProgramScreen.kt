package com.btbridge.app

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.btbridge.app.core.Heb
import com.btbridge.app.core.Outline
import com.btbridge.app.core.OutlineItem
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One program on the computer. When the program tells what is in its window, that is a list here, easy to read and to press; otherwise, or
 * when the user asks, its picture (RemoteScreen.kt). A browser begins with the picture: for its pages there are better ways. Word begins
 * with the document that is open in it (WordScreen.kt), Claude with its conversation (ClaudeScreen.kt), and a window
 * of commands with what is written in it (ConsoleScreen.kt).
 */
@Composable
fun ProgramScreen(s: Session, target: RemoteTarget, onBrowse: (String) -> Unit, onClose: () -> Unit) {
    var picture by remember { mutableStateOf(target.isWebWindow) }
    /** The user chose the list: it stays, also when there is little in it. */
    var asked by remember { mutableStateOf(false) }
    /** This program has a screen that was made for it. */
    val special = target.isWord && s.has("word") || target.isClaude && s.has("chat") || target.console && s.has("console")
    var own by remember { mutableStateOf(special) }
    /** What was written to Claude and not sent yet stays while the picture or the list is shown. */
    val kept = rememberSaveableStateHolder()
    // The picture is only over the screen that it was opened from, and goes back to it.
    if (picture) RemoteScreen(s, target, onBrowse = onBrowse, onList = { asked = true; picture = false }, onClose = onClose)
    else if (own && target.isWord) WordScreen(s, target, onList = { own = false }, onPicture = { picture = true }, onClose = onClose)
    else if (own && target.console) kept.SaveableStateProvider("console") { ConsoleScreen(s, target, onList = { own = false }, onPicture = { picture = true }, onClose = onClose) }
    else if (own) kept.SaveableStateProvider("chat") { ClaudeScreen(s, target, onList = { own = false }, onPicture = { picture = true }, onClose = onClose) }
    else OutlineScreen(s, target, asked, onPicture = { picture = true }, onOwn = if (special) ({ own = true }) else null, onClose = onClose)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OutlineScreen(s: Session, target: RemoteTarget, asked: Boolean, onPicture: () -> Unit, onOwn: (() -> Unit)?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val window = target.window ?: return
    var list by remember { mutableStateOf<Outline?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }
    /** Something was pressed, and its answer didn't come yet. */
    var busy by remember { mutableStateOf(false) }
    /** The field that is being written in. */
    var editing by remember { mutableStateOf<Pair<String, OutlineItem>?>(null) }
    /** The headings whose lines aren't shown, by the keys of their rows. */
    var folded by remember { mutableStateOf(emptySet<String>()) }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    BackHandler(onBack = onClose)

    LaunchedEffect(Unit) {
        var first = true
        while (true) {
            val began = System.currentTimeMillis()
            // Not while nobody looks.
            if ((ctx as? ComponentActivity)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) try {
                val got = withContext(Dispatchers.IO) { Outline.read(s, window, list?.tag, first) }
                first = false
                if (got != null) {
                    if (list == null && !asked && !got.good) { onPicture(); return@LaunchedEffect }
                    list = got
                }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is RemoteException && e.code == "notfound" -> { gone = true; return@LaunchedEffect }
                    // It doesn't answer such questions at all.
                    list == null && !asked -> { onPicture(); return@LaunchedEffect }
                    else -> error = Heb.of(e)
                }
            }
            // A program that needs long to answer is asked less.
            val took = System.currentTimeMillis() - began
            withTimeoutOrNull((took * 3).coerceIn(if (s.hasWifi) 1500L else 2500L, 10_000L)) { wake.receive() }
        }
    }

    fun act(tag: String, i: OutlineItem, what: String, text: String? = null, link: Int = -1) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Outline.act(s, window, tag, i.at, what, text, link) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, Heb.of(e), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
            // Once when it did something, and once more for what comes after that.
            delay(150)
            wake.trySend(Unit)
            delay(900)
            wake.trySend(Unit)
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(list?.title?.ifBlank { null } ?: target.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = {
                if (!gone && onOwn != null) IconButton(onClick = onOwn) { Icon(if (target.isWord) Icons.Filled.Description else Icons.Filled.Forum, if (target.isWord) "המסמך" else "השיחה") }
                if (!gone) IconButton(onClick = onPicture) { Icon(Icons.Filled.Image, "הצג כתמונה") }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (list == null && !gone && error == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (gone) {
                Text("החלון נסגר במחשב.", Modifier.padding(16.dp))
                TextButton(onClick = onClose, Modifier.padding(horizontal = 8.dp)) { Text("חזרה לרשימת התוכנות") }
                return@Column
            }
            error?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val now = list ?: return@Column
            if (now.admin) AdminNote(ADMIN_PROGRAM)
            if (now.items.isEmpty()) Text("התוכנה לא מספרת מה יש בחלון שלה. אפשר לראות אותו כתמונה, בכפתור למעלה.", Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(now.rows(folded), key = { it.key }) { row ->
                    if (row.items[0].isSmall) SmallOnes(row.items, row.bar) { act(now.tag, it, "press") }
                    else if (row.items[0].under > 0) Heading(row.items[0].text, row.key !in folded) { folded = if (row.key in folded) folded - row.key else folded + row.key }
                    else if (row.items[0].kind in WRITTEN) row.items[0].let { i -> WrittenLine(i.kind, i.runs, i.text, i.mark, i.level) { link -> act(now.tag, i, "press", link = link) } }
                    else Line(row.items[0], onAct = { what -> act(now.tag, row.items[0], what) }, onEdit = { editing = now.tag to row.items[0] })
                }
                if (now.more) item(key = "more") {
                    Text("יש בחלון עוד, אבל זה יותר מדי לרשימה. את השאר אפשר לראות בתמונה.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    editing?.let { (tag, field) ->
        FieldDialog(field, onDone = { editing = null; act(tag, field, "set", it) }, onDismiss = { editing = null })
    }
}

/** Why nothing happens when this program is touched. */
internal const val ADMIN_PROGRAM = "התוכנה הזו רצה כמנהל, ולכן ווינדוס לא מאפשר לשלוט בה מכאן."

/** A line at the top of a program, or of the computer's screen, that can't be controlled now. */
@Composable
internal fun AdminNote(text: String, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) =
    Row(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = MaterialTheme.colorScheme.onErrorContainer
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp), color = color, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (onDismiss != null) IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "סגור", tint = color) }
    }

/** A heading that folds what is under it. */
@Composable
private fun Heading(text: String, open: Boolean, onFold: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onFold).padding(16.dp, 10.dp, 16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Icon(if (open) Icons.Filled.ArrowDropUp else Icons.Filled.ArrowDropDown, if (open) "קפל" else "פתח", tint = MaterialTheme.colorScheme.primary)
}

/** Buttons, tabs and links that come one after the other. [bar]: in one line, that moves to the side, as in the program. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmallOnes(items: List<OutlineItem>, bar: Boolean, onPress: (OutlineItem) -> Unit) {
    if (bar) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Small(items, onPress) }
    else FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Small(items, onPress) }
}

@Composable
private fun Small(items: List<OutlineItem>, onPress: (OutlineItem) -> Unit) {
    for (i in items) {
        val inside: @Composable () -> Unit = {
            Text(i.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (i.open != null) Icon(if (i.open) Icons.Filled.ArrowDropUp else Icons.Filled.ArrowDropDown, null)
        }
        val space = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        if (i.on == true) FilledTonalButton(onClick = { onPress(i) }, enabled = i.enabled, contentPadding = space) { inside() }
        else OutlinedButton(onClick = { onPress(i) }, enabled = i.enabled, contentPadding = space) { inside() }
    }
}

@Composable
private fun Line(i: OutlineItem, onAct: (String) -> Unit, onEdit: () -> Unit) {
    val wide = Modifier.fillMaxWidth()
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    when (i.kind) {
        "head" -> Text(i.text, wide.padding(16.dp, 14.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        "check", "radio" -> Row(wide.clickable(enabled = i.enabled) { onAct("press") }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (i.kind == "check") Checkbox(i.on == true, onCheckedChange = { onAct("press") }, enabled = i.enabled)
            else RadioButton(i.on == true, onClick = { onAct("press") }, enabled = i.enabled)
            Text(i.text, Modifier.weight(1f))
        }
        "field" -> {
            val can = i.enabled && !i.readOnly
            Column(wide.clickable(enabled = can, onClick = onEdit).padding(16.dp, 8.dp)) {
                if (i.text.isNotEmpty()) Text(i.text, style = MaterialTheme.typography.labelMedium, color = dim)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when { i.secret -> "סיסמה"; i.value.isEmpty() -> "(ריק)"; else -> i.value }, Modifier.weight(1f).padding(vertical = 4.dp),
                        maxLines = if (i.readOnly) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
                        color = if (i.secret || i.value.isEmpty()) dim else MaterialTheme.colorScheme.onSurface)
                    if (can) Icon(Icons.Filled.Edit, "כתוב", tint = dim)
                }
                HorizontalDivider()
            }
        }
        "combo" -> Row(wide.clickable(enabled = i.enabled) { onAct("press") }.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (i.text.isNotEmpty()) Text(i.text, style = MaterialTheme.typography.labelMedium, color = dim)
                Text(i.value.ifEmpty { "בחירה מרשימה" })
            }
            Icon(if (i.open == true) Icons.Filled.ArrowDropUp else Icons.Filled.ArrowDropDown, null)
        }
        "item" -> Row(
            wide.background(if (i.on == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                .clickable(enabled = i.enabled) { onAct("press") }.heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (i.open != null) Icon(if (i.open) Icons.Filled.ArrowDropUp else Icons.Filled.ArrowDropDown, null)
            Text(i.text, Modifier.weight(1f), maxLines = 4, overflow = TextOverflow.Ellipsis)
            // As a double click there: for the line that was chosen, so that it isn't pressed by mistake.
            if (i.on == true && i.canOpen) TextButton(onClick = { onAct("open") }) { Text("פתח") }
        }
        "scroll" -> if (i.up || i.down) Row(wide.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = { onAct("up") }, enabled = i.up) { Text("הקודמים") }
            TextButton(onClick = { onAct("down") }, enabled = i.down) { Text("עוד ברשימה") }
        }
        else -> SelectionContainer(wide.padding(16.dp, 4.dp)) {
            Text(listOf(i.text, i.value).filter { it.isNotEmpty() }.joinToString(": "))
        }
    }
}

@Composable
private fun FieldDialog(field: OutlineItem, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(field.value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(field.text.ifEmpty { if (field.secret) "סיסמה" else "מה לכתוב בשדה" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = !field.lines, maxLines = if (field.lines) 8 else 1,
                visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None)
        },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text("כתוב במחשב") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}
