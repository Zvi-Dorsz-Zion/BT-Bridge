package com.btbridge.app

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.btbridge.app.core.ChatItem
import com.btbridge.app.core.ClaudeChat
import com.btbridge.app.core.Heb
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
 * The conversation that is open in the Claude program on the computer (PROTOCOL.md section 7, "chat"): what was said, a place to write, and
 * what waits for an answer. It is always the one that is on the computer's screen. [onList]: the program as any other one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClaudeScreen(s: Session, target: RemoteTarget, onList: () -> Unit, onPicture: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val window = target.window ?: return
    var now by remember { mutableStateOf<ClaudeChat?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    /** What is being written here. It goes to the computer only with "send". */
    var draft by rememberSaveable(window) { mutableStateOf("") }
    /** The conversation in which the writing began: another one may be opened on the computer meanwhile. */
    var draftFor by rememberSaveable(window) { mutableStateOf("") }
    var elsewhere by remember { mutableStateOf(false) }
    var chats by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    /** The place of a field that is being written in, and the list that it is of. */
    var field by remember { mutableStateOf<Pair<String, Int>?>(null) }
    /** The end of the conversation is what is looked at, also when it grows. */
    var follow by remember { mutableStateOf(true) }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    val place = rememberLazyListState()

    LaunchedEffect(Unit) {
        var first = true
        while (true) {
            val began = System.currentTimeMillis()
            // Not while nobody looks.
            if ((ctx as? ComponentActivity)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) try {
                val old = now
                val got = withContext(Dispatchers.IO) { ClaudeChat.read(s, window, old, first) }
                first = false
                if (got != null) {
                    if (old != null && got.chat != old.chat) follow = true
                    now = got
                }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is RemoteException && e.code == "notfound" -> { gone = true; return@LaunchedEffect }
                    // Not a conversation that is known, or a version of Claude that looks different: the plain list always works.
                    e is RemoteException && e.code == "nochat" && now == null -> { onList(); return@LaunchedEffect }
                    else -> error = Heb.of(e)
                }
            }
            val took = System.currentTimeMillis() - began
            val least = if (now?.writing == true) 1200L else 2500L
            withTimeoutOrNull((took * 3).coerceIn(if (s.hasWifi) least else least + 1000, 10_000L)) { wake.receive() }
        }
    }

    /** Something on the computer. [done] is called when it was done there. */
    fun act(done: () -> Unit = {}, what: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { what() }
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, Heb.of(e), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
            wake.trySend(Unit)
            delay(1000)
            wake.trySend(Unit)
        }
    }

    fun send() {
        val c = now ?: return
        val text = draft
        // Only what was really sent goes from here.
        act(done = { if (draft == text) draft = ""; draftFor = ""; follow = true }) { ClaudeChat.send(s, window, c.chat, text) }
    }

    if (chats) {
        ChatList(s, window, onBack = { chats = false },
            onOpen = { e -> chats = false; follow = true; act { ClaudeChat.open(s, window, e) } },
            onNew = { chats = false; follow = true; act { ClaudeChat.new(s, window) } })
        return
    }
    BackHandler(onBack = onClose)

    // Whether the end is seen is asked only when the user moved the list, and not when it grew by itself.
    LaunchedEffect(place.isScrollInProgress) { if (!place.isScrollInProgress && place.layoutInfo.totalItemsCount > 0) follow = !place.canScrollForward }
    LaunchedEffect(now, follow) { if (follow && place.layoutInfo.totalItemsCount > 0) place.scrollToItem(place.layoutInfo.totalItemsCount - 1, 100_000) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(now?.title?.ifBlank { null } ?: target.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = {
                if (!gone) {
                    IconButton(onClick = { chats = true }) { Icon(Icons.Filled.Forum, "שיחות") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "עוד") }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("כל הכפתורים של קלוד") }, onClick = { menu = false; onList() })
                            DropdownMenuItem(text = { Text("הצג כתמונה") }, onClick = { menu = false; onPicture() })
                        }
                    }
                }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            if (gone) {
                Text("החלון של קלוד נסגר במחשב.", Modifier.padding(16.dp))
                if (draft.isNotBlank()) SelectionContainer(Modifier.padding(horizontal = 16.dp)) { Text(draft) }
                TextButton(onClick = onClose, Modifier.padding(horizontal = 8.dp)) { Text("חזרה לרשימת התוכנות") }
                return@Column
            }
            if (now == null && error == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val c = now
            if (c == null) return@Column
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = place, contentPadding = PaddingValues(vertical = 8.dp)) {
                if (c.cut) item(key = "cut") { Small("תחילת השיחה לא מוצגת כאן, כי היא ארוכה.") }
                if (c.empty) item(key = "empty") { Small("אין הודעות בשיחה הזו, או שהן מוצגות במחשב בצורה שלא מוכרת כאן.") }
                itemsIndexed(c.items, key = { i, _ -> c.keys[i] }) { i, x ->
                    // The question comes under its own heading.
                    if (x.asks && (i == 0 || !c.items[i - 1].asks)) Text("מחכה לתשובה שלך", Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp),
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Line(x, enabled = !busy, onPress = { if (x.kind == "earlier") follow = false; act { ClaudeChat.press(s, window, c.tag, i) } }, onWrite = { field = c.tag to i })
                }
                if (c.writing) item(key = "writing") { Small("קלוד עונה…") }
            }
            HorizontalDivider()
            if (c.readOnly) Small("אין עכשיו בחלון של קלוד מקום לכתוב בו.")
            else Row(Modifier.fillMaxWidth().padding(8.dp, 6.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(draft, { if (draft.isBlank()) draftFor = c.chat; draft = it }, Modifier.weight(1f).heightIn(max = 180.dp), placeholder = { Text("הודעה לקלוד") }, maxLines = 7)
                if (c.writing) IconButton(onClick = { act { ClaudeChat.stop(s, window, c.chat) } }, enabled = !busy) { Icon(Icons.Filled.Stop, "עצור את התשובה", tint = MaterialTheme.colorScheme.error) }
                IconButton(onClick = { if (draftFor.isNotEmpty() && draftFor != c.chat) elsewhere = true else send() }, enabled = !busy && draft.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, "שלח")
                }
            }
        }
    }

    if (elsewhere) AlertDialog(
        onDismissRequest = { elsewhere = false },
        title = { Text("השיחה במחשב התחלפה") },
        text = { Text("התחלת לכתוב בשיחה אחרת. עכשיו פתוחה במחשב: ${now?.title?.ifBlank { null } ?: "שיחה בלי שם"}. לשלוח לשם?") },
        confirmButton = { TextButton(onClick = { elsewhere = false; send() }) { Text("שלח לשיחה הזו") } },
        dismissButton = { TextButton(onClick = { elsewhere = false }) { Text("ביטול") } },
    )
    field?.let { (tag, at) ->
        // The list may be a newer one already, where this isn't in the same place: then only its name isn't shown. The computer checks by itself.
        val x = now?.takeIf { it.tag == tag }?.items?.getOrNull(at)
        FieldText(x?.text.orEmpty(), x?.value.orEmpty(), onDone = { t -> field = null; act { ClaudeChat.press(s, window, tag, at, t) } }, onDismiss = { field = null })
    }
}

@Composable
private fun Small(text: String) = Text(text, Modifier.fillMaxWidth().padding(16.dp, 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun FieldText(name: String, value: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name.ifEmpty { "מה לכתוב בשדה" }, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), maxLines = 6) },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text("כתוב במחשב") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}

// ---------------------------------------------------------------- what was said

@Composable
private fun words(x: ChatItem): AnnotatedString {
    val code = MaterialTheme.colorScheme.surfaceVariant
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return remember(x, code, link) {
        buildAnnotatedString {
            for (r in x.runs) withStyle(SpanStyle(
                fontWeight = if (r.bold) FontWeight.Bold else null, fontStyle = if (r.slanted) FontStyle.Italic else null,
                fontFamily = if (r.code) FontFamily.Monospace else null, background = if (r.code) code else Color.Unspecified,
            )) { if (r.link != null) withLink(LinkAnnotation.Url(r.link, link)) { append(r.text) } else append(r.text) }
        }
    }
}

@Composable
private fun Line(x: ChatItem, enabled: Boolean, onPress: () -> Unit, onWrite: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val can = enabled && x.enabled
    // Each side of the conversation by its own color, along the whole width: on a narrow phone there is none to give away.
    val base = Modifier.fillMaxWidth().padding(top = if (x.first) 10.dp else 0.dp).background(if (x.asks) colors.tertiaryContainer else if (x.mine) colors.primaryContainer else colors.surface)
    val ink = if (x.asks) colors.onTertiaryContainer else if (x.mine) colors.onPrimaryContainer else colors.onSurface
    // English and Hebrew each from its own side.
    val body = MaterialTheme.typography.bodyLarge.copy(color = ink, textDirection = TextDirection.Content, textAlign = TextAlign.Start)
    when (x.kind) {
        "p", "row" -> SelectionContainer(base) { Text(words(x), Modifier.fillMaxWidth().padding(16.dp, 4.dp), style = if (x.kind == "row") body.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize) else body) }
        "h" -> SelectionContainer(base) { Text(words(x), Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp), style = body.copy(fontWeight = FontWeight.Bold, fontSize = MaterialTheme.typography.titleMedium.fontSize)) }
        "li" -> Row(base.padding(start = (16 + 14 * (x.level - 1).coerceIn(0, 5)).dp, end = 16.dp, top = 3.dp, bottom = 3.dp)) {
            Text(x.mark.orEmpty(), Modifier.padding(end = 8.dp), style = body)
            SelectionContainer(Modifier.weight(1f)) { Text(words(x), Modifier.fillMaxWidth(), style = body) }
        }
        "code" -> Box(base.padding(12.dp, 4.dp)) {
            SelectionContainer(Modifier.fillMaxWidth().background(colors.surfaceVariant).horizontalScroll(rememberScrollState())) {
                Text(x.text, Modifier.padding(10.dp, 8.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, color = colors.onSurfaceVariant), softWrap = false)
            }
        }
        // What Claude did there. A press opens its details, on the computer and here.
        "step" -> Text(x.text, base.clickable(enabled = can, onClick = onPress).padding(16.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        "button" -> Box(base.padding(16.dp, 2.dp)) { FilledTonalButton(onClick = onPress, enabled = can) { Text(x.text, maxLines = 3, overflow = TextOverflow.Ellipsis) } }
        "check", "radio" -> Row(base.clickable(enabled = can, onClick = onPress).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (x.kind == "check") Checkbox(x.on == true, onCheckedChange = { onPress() }, enabled = can) else RadioButton(x.on == true, onClick = onPress, enabled = can)
            Text(x.text, Modifier.weight(1f).padding(vertical = 6.dp), style = body)
        }
        "field" -> Row(base.clickable(enabled = can, onClick = onWrite).padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (x.text.isNotEmpty()) Text(x.text, style = MaterialTheme.typography.labelMedium, color = ink)
                Text(x.value.ifEmpty { "(ריק)" }, style = body)
            }
            Icon(Icons.Filled.Edit, "כתוב", tint = ink)
        }
        "earlier", "later" -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onPress, enabled = can) { Text(if (x.kind == "earlier") "הודעות קודמות" else "ההודעות שבהמשך") }
        }
        "img" -> Text("תמונה: ${x.text}", base.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = ink)
        // From a newer computer.
        else -> if (x.text.isNotEmpty()) Text(x.text, base.padding(16.dp, 4.dp), style = body)
    }
}

// ---------------------------------------------------------------- the other conversations

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatList(s: Session, window: Long, onBack: () -> Unit, onOpen: (ClaudeChat.Entry) -> Unit, onNew: () -> Unit) {
    var all by remember { mutableStateOf<List<ClaudeChat.Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableIntStateOf(0) }
    BackHandler(onBack = onBack)
    LaunchedEffect(again) {
        error = null
        try {
            all = withContext(Dispatchers.IO) { ClaudeChat.list(s, window) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = Heb.of(e)
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("שיחות") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (all == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            Small("השיחה שתיפתח כאן תוצג גם בחלון של קלוד במחשב.")
            error?.let {
                Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { again++ }, Modifier.padding(horizontal = 8.dp)) { Text("נסה שוב") }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.Top) {
                item(key = "new") { TextButton(onClick = onNew, Modifier.padding(horizontal = 8.dp)) { Text("שיחה חדשה") } }
                val list = all.orEmpty()
                if (all != null && list.none { !it.head }) item(key = "none") { Small("הרשימה סגורה בחלון של קלוד. פותחים אותה שם, בצד החלון.") }
                items(list, key = { it.at }) { e ->
                    if (e.head) Text(e.name, Modifier.fillMaxWidth().padding(16.dp, 14.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    else {
                        Text(e.name, Modifier.fillMaxWidth().clickable { onOpen(e) }.padding(16.dp, 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
