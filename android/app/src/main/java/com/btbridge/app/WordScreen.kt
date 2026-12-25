@file:Suppress("DEPRECATION") // the icons of the sides must not turn over from right to left

package com.btbridge.app

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.FormatAlignRight
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import com.btbridge.app.core.Heb
import com.btbridge.app.core.RemoteException
import com.btbridge.app.core.Session
import com.btbridge.app.core.WordDoc
import com.btbridge.app.core.WordPage
import com.btbridge.app.core.WordPara
import com.btbridge.app.core.WordRow
import com.btbridge.app.core.WordRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The paragraph that is being changed. [sent] is its text as Word has it, [mark] the computer's sign for that, and [runs] how it looks;
 * [value] is what is written here meanwhile. [failed]: why it couldn't be written in Word. [id] is a new one for every time.
 */
private data class WordEdit(val id: Int, val at: Int, val mark: String, val sent: String, val runs: List<WordRun>, val value: TextFieldValue, val fixed: Boolean, val failed: String? = null) {
    /** Something was written that Word doesn't have yet. */
    val waits: Boolean get() = !fixed && value.text != sent
}

/**
 * A document that is open in Word on the computer (PROTOCOL.md section 7, "word"): on the width of the phone, with its looks. A tap on a
 * paragraph opens it for writing, and the bar below changes what is marked in it. Word does it all, and saves only when that is asked for.
 * [onList]: all of Word's buttons, as in any other program.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WordScreen(s: Session, target: RemoteTarget, onList: () -> Unit, onPicture: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val window = target.window ?: return
    /** They follow each other, from the beginning of the document as far as the user scrolled. */
    var pages by remember { mutableStateOf<List<WordPage>>(emptyList()) }
    /** What was read last: the state of the document as a whole. */
    var newest by remember { mutableStateOf<WordPage?>(null) }
    var edit by remember { mutableStateOf<WordEdit?>(null) }
    var ids by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    /** A new paragraph is being opened: what is typed now would get lost. */
    var hold by remember { mutableStateOf(false) }
    /** Something was changed from here since it was saved. */
    var touched by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    /** One request after the other, in the order in which the user did things. */
    val turn = remember { Mutex() }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    val place = rememberLazyListState()
    val rows = remember(pages) { WordDoc.rows(pages) }
    val rowsNow by rememberUpdatedState(rows)

    // ---- reading. All of these are called in turn.

    suspend fun read(at: Int, n: Int = WordDoc.PAGE, have: String? = null, first: Boolean = false): WordPage? =
        withContext(Dispatchers.IO) { WordDoc.read(s, window, at, n, have, first) }?.also { newest = it }

    fun paraAt(at: Int): WordPara? = pages.firstOrNull { at >= it.at && at < it.end }?.let { it.paras[at - it.at] }

    /** Where a paragraph with this sign is now, when there is only one. */
    fun find(at: Int, mark: String): Int? = if (paraAt(at)?.mark == mark) at
        else pages.flatMap { p -> p.paras.mapIndexedNotNull { i, x -> if (x.mark == mark && !x.rowEnd && !x.hidden) p.at + i else null } }.singleOrNull()

    /** The paragraph that is being changed, in what came now. */
    fun follow() {
        val e = edit ?: return
        val at = find(e.at, e.mark)
        val p = at?.let { paraAt(it) }
        edit = when {
            // Somebody changed it on the computer. What was written here isn't thrown away: Word will say that it can't be put there.
            p == null -> if (e.waits) e else null
            p.text == e.sent -> e.copy(at = at, runs = p.runs)
            e.waits -> e.copy(at = at)
            else -> e.copy(at = at, sent = p.text, runs = p.runs, value = TextFieldValue(p.text, TextRange(e.value.selection.end.coerceAtMost(p.text.length))))
        }
    }

    /** Everything that was shown, once more: it is no longer known what moved where. */
    suspend fun reload() {
        val want = pages.lastOrNull()?.end ?: 1
        var got = listOf<WordPage>()
        var tries = 0
        while (true) {
            val p = read(got.lastOrNull()?.end ?: 0) ?: return
            if (got.isNotEmpty() && (p.count != got[0].count || p.at != got.last().end) && tries++ < 3) { got = emptyList(); continue }
            got = got + p
            if (p.paras.isEmpty() || p.end >= minOf(want, p.count)) break
        }
        pages = got
        follow()
    }

    /** One page again. [more]: how many paragraphs were added in it from here. */
    suspend fun refresh(page: WordPage, more: Int = 0) {
        val n = page.paras.size + more
        if (n < 1) return reload()
        val p = read(page.at, n, if (more == 0) page.tag else null) ?: return
        if (p.at != page.at || p.paras.size != n || p.count != page.count + more) return reload()
        pages = pages.map { if (it === page) p else if (it.at > page.at) it.movedBy(more) else it }
        follow()
    }

    fun pageOf(at: Int) = pages.firstOrNull { at >= it.at && at < it.end }

    // ---- changing

    fun openAt(at: Int, cursor: Int?) {
        val p = paraAt(at) ?: return
        if (p.rowEnd || p.hidden) return
        edit = WordEdit(++ids, at, p.mark, p.text, p.runs, TextFieldValue(p.text, TextRange((cursor ?: p.text.length).coerceIn(0, p.text.length))), p.fixed)
    }

    /** Puts in Word what was written here. False: it couldn't, and the text stays here. */
    suspend fun send(): Boolean = turn.withLock {
        val e = edit ?: return@withLock true
        if (!e.waits) return@withLock true
        val text = e.value.text
        val c = WordDoc.change(e.sent, text) ?: return@withLock true
        try {
            val done = withContext(Dispatchers.IO) { WordDoc.change(s, window, "text", e.at, e.mark, c.from, c.len, c.text) }
            touched = true
            val lines = c.text.count { it == '\n' }
            // The user may have written more meanwhile: that waits for the next time.
            if (lines == 0) edit = edit?.let { if (it.id == e.id) it.copy(at = done.at, mark = done.mark, sent = text, runs = WordDoc.after(e.runs, c), failed = null) else it }
            val page = pageOf(e.at)
            // It is written there already. That the new look of it doesn't come isn't a failure of that.
            try {
                if (page == null || done.at != e.at || done.count != page.count + lines) reload() else refresh(page, lines)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                error = Heb.of(x)
            }
            if (lines > 0) openAt(done.at + lines, c.text.length - 1 - c.text.lastIndexOf('\n'))
            true
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            edit = edit?.let { if (it.id == e.id) it.copy(failed = Heb.of(x)) else it }
            false
        }
    }

    fun tell(x: Exception) = Toast.makeText(ctx, Heb.of(x), Toast.LENGTH_LONG).show()

    /** After what was written: something of the bar, or of the document. */
    fun then(what: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (send()) turn.withLock { what() }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                tell(x)
            } finally {
                busy = false
                wake.trySend(Unit)
            }
        }
    }

    /** On what is marked in the paragraph, and without a mark on all of it. [whole]: it is always on all of it. */
    fun format(what: String, value: String, whole: Boolean = false) = then {
        val e = edit ?: return@then
        val mark = e.value.selection
        val part = !whole && !e.fixed && !mark.collapsed
        val done = withContext(Dispatchers.IO) { WordDoc.change(s, window, what, e.at, e.mark, if (part) mark.min else 0, if (part) mark.length else 0, value) }
        touched = true
        if (what == "remove") edit = null
        val page = pageOf(e.at)
        if (page == null || done.at != e.at) reload() else refresh(page, done.count - page.count)
    }

    fun command(what: String) = then {
        withContext(Dispatchers.IO) { WordDoc.command(s, window, what) }
        if (what == "save") {
            touched = false
            Toast.makeText(ctx, "המסמך נשמר במחשב", Toast.LENGTH_SHORT).show()
        } else {
            touched = true
            reload()
        }
    }

    fun open(at: Int, p: WordPara) {
        if (newest?.why != null || edit?.at == at || hold) return
        scope.launch {
            // Sending may move the paragraphs.
            if (send()) find(at, p.mark)?.let { openAt(it, null) }
        }
    }

    fun write(v: TextFieldValue) {
        val e = edit ?: return
        if (hold) return
        val clean = v.text.replace("\r\n", "\n").replace('\r', '\n')
        val now = if (clean == v.text) v else TextFieldValue(clean, TextRange(clean.length))
        edit = e.copy(value = now, failed = if (now.text == e.value.text) e.failed else null)
        // A new paragraph: Word opens it, and the writing goes on in it.
        if (now.text != e.value.text && WordDoc.change(e.sent, now.text)?.text?.contains('\n') == true) {
            hold = true
            scope.launch { try { send() } finally { hold = false } }
        }
    }

    fun leave() {
        scope.launch {
            // Written, and Word doesn't have it: it isn't left without the user seeing that.
            if (!send()) return@launch
            // Somebody may have saved it on the computer meanwhile.
            if (touched && newest?.saved != true) leaving = true else onClose()
        }
    }

    // ---- in the background

    LaunchedEffect(Unit) {
        while (true) {
            val began = System.currentTimeMillis()
            // Not while nobody looks.
            if ((ctx as? ComponentActivity)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) try {
                turn.withLock {
                    if (pages.isEmpty()) read(0, first = true)?.let { pages = listOf(it) }
                    else if (edit?.waits != true) {
                        val seen = place.layoutInfo.visibleItemsInfo
                        for (at in listOfNotNull(seen.firstOrNull(), seen.lastOrNull()).mapNotNull { rowsNow.getOrNull(it.index)?.first }.distinct())
                            pageOf(at)?.let { refresh(it) }
                    }
                }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when {
                    e is RemoteException && e.code == "notfound" -> { gone = true; return@LaunchedEffect }
                    // Word is there, but no document that can be shown so.
                    pages.isEmpty() && (e as? RemoteException)?.code != "busy" -> { onList(); return@LaunchedEffect }
                    else -> error = Heb.of(e)
                }
            }
            // A document that needs long is asked for less.
            val took = System.currentTimeMillis() - began
            withTimeoutOrNull((took * 3).coerceIn(if (s.hasWifi) 2000L else 3000L, 12_000L)) { wake.receive() }
        }
    }

    val nearEnd by remember { derivedStateOf { place.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - 8 } } }
    val end = pages.lastOrNull()
    LaunchedEffect(nearEnd, end?.end, again) {
        if (!nearEnd || end == null || end.end >= end.count) return@LaunchedEffect
        try {
            turn.withLock {
                val last = pages.last()
                val p = read(last.end) ?: return@withLock
                if (p.at != last.end || p.count != last.count) reload() else pages = pages + p
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            delay(3000)
            again++
        }
    }

    // What was written goes to Word also when the user only stops for a moment: the connection may fall.
    LaunchedEffect(edit?.value?.text, edit?.id) {
        delay(2000)
        // Not here itself: one more letter would stop it in the middle.
        if (edit?.waits == true && edit?.failed == null) scope.launch { send() }
    }

    BackHandler { if (edit != null) scope.launch { if (send()) edit = null } else leave() }

    // ---- the screen

    var menu by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(newest?.title?.ifBlank { null } ?: target.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { if (gone) onClose() else leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "חזור") } },
            actions = {
                if (!gone) Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "עוד") }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("כל הכפתורים של וורד") }, onClick = { menu = false; scope.launch { if (send()) onList() } })
                        DropdownMenuItem(text = { Text("הצג כתמונה") }, onClick = { menu = false; scope.launch { if (send()) onPicture() } })
                    }
                }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            if (gone) {
                Text("המסמך נסגר במחשב.", Modifier.padding(16.dp))
                // What didn't get there is still here.
                edit?.takeIf { it.waits }?.let { e ->
                    TextButton(onClick = { clipboard.setText(AnnotatedString(e.value.text)) }, Modifier.padding(horizontal = 8.dp)) { Text("העתק את מה שנכתב ולא נשלח") }
                }
                TextButton(onClick = onClose, Modifier.padding(horizontal = 8.dp)) { Text("חזרה") }
                return@Column
            }
            if (pages.isEmpty() && error == null || busy || hold) LinearProgressIndicator(Modifier.fillMaxWidth())
            newest?.why?.let { AdminNote(it) }
            error?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            /** Rows with the same number of cells move together to the side, so a wide table moves as one. */
            val sides = remember { HashMap<Int, ScrollState>() }
            val e = edit
            LazyColumn(Modifier.weight(1f).fillMaxWidth().background(Paper), state = place, contentPadding = PaddingValues(vertical = 12.dp)) {
                items(rows, key = { r -> if (e != null && r.cells.any { c -> c.any { it.first == e.at } }) "edit" else r.key }) { row ->
                    if (row.table) TableRow(row, e, sides, ::open, ::write)
                    else row.cells[0][0].let { (at, p) -> Paragraph(p, e?.takeIf { it.at == at }, Modifier.padding(horizontal = 14.dp), { open(at, p) }, ::write) }
                    if (e?.failed != null && row.cells.any { c -> c.any { it.first == e.at } }) NotSent(e.failed,
                        onAgain = { edit = e.copy(failed = null); scope.launch { send() } },
                        onCopy = { clipboard.setText(AnnotatedString(e.value.text)) },
                        onDrop = { edit = null })
                }
                if (end != null && end.end < end.count) item(key = "more") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
            }
            if (pages.isNotEmpty() && newest?.why == null) WordBar(e, unsaved = newest?.saved == false || touched || e?.waits == true, enabled = !busy && !hold,
                onFormat = { what, value, whole -> format(what, value, whole) }, onCommand = ::command, onDone = { scope.launch { if (send()) edit = null } })
        }
    }

    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("השינויים עוד לא נשמרו") },
        text = { Text("המסמך נשאר פתוח בוורד שבמחשב, עם השינויים. אפשר לשמור אותו עכשיו, או אחר כך.") },
        confirmButton = {
            TextButton(onClick = {
                leaving = false
                then { withContext(Dispatchers.IO) { WordDoc.command(s, window, "save") }; touched = false; onClose() }
            }) { Text("שמור וצא") }
        },
        dismissButton = { TextButton(onClick = { leaving = false; onClose() }) { Text("צא בלי לשמור") } },
    )
}

/** What was written here and isn't in Word, and what can be done with it. */
@Composable
private fun NotSent(why: String, onAgain: () -> Unit, onCopy: () -> Unit, onDrop: () -> Unit) =
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 14.dp, vertical = 6.dp)) {
        val color = MaterialTheme.colorScheme.onErrorContainer
        Text("הטקסט עוד לא נכתב במסמך. $why", color = color, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(remember { ScrollState(0) })) {
            TextButton(onClick = onAgain) { Text("נסה שוב", color = color) }
            TextButton(onClick = onCopy) { Text("העתק", color = color) }
            TextButton(onClick = onDrop) { Text("ותר עליו", color = color) }
        }
    }

// ---------------------------------------------------------------- the paper

/** Points of the paper to letters of the phone. A huge heading would take the whole width of it. */
private fun letters(points: Float) = (points * 1.25f).coerceIn(11f, 32f).sp

private fun paint(rgb: Int) = Color(0xFF000000 or rgb.toLong())

private fun styled(runs: List<WordRun>): AnnotatedString = buildAnnotatedString {
    for (r in runs) withStyle(SpanStyle(
        color = r.color?.let(::paint) ?: Color.Unspecified,
        background = r.marker?.let(::paint) ?: Color.Unspecified,
        fontSize = letters(r.size),
        fontWeight = if (r.bold) FontWeight.Bold else null,
        fontStyle = if (r.italic) FontStyle.Italic else null,
        textDecoration = listOfNotNull(if (r.underline || r.link != null) TextDecoration.Underline else null, if (r.strike) TextDecoration.LineThrough else null)
            .ifEmpty { null }?.let { TextDecoration.combine(it) },
    )) { append(WordDoc.shown(r.text)) }
}

@Composable
private fun Paragraph(p: WordPara, e: WordEdit?, modifier: Modifier, onTap: () -> Unit, onWrite: (TextFieldValue) -> Unit) {
    val style = TextStyle(
        color = Ink, fontSize = letters(p.runs.firstOrNull()?.size ?: 12f), lineHeight = 1.35.em,
        textDirection = if (p.rtl) TextDirection.Rtl else TextDirection.Ltr,
        textAlign = when (p.side) { "l" -> TextAlign.Left; "c" -> TextAlign.Center; "j" -> TextAlign.Justify; else -> TextAlign.Right },
    )
    // The number of a list is on the side where the paragraph begins, which isn't always the side of the phone's language.
    CompositionLocalProvider(LocalLayoutDirection provides if (p.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().then(if (e != null) Modifier.background(PaperMark) else Modifier.clickable(onClick = onTap)).then(modifier)
                .padding(top = if (p.kind.isNotEmpty()) 12.dp else 3.dp, bottom = 3.dp).padding(start = (p.level * 16).dp),
        ) {
            if (p.list != null) Text(p.list, Modifier.padding(end = 8.dp), style = style.copy(textAlign = TextAlign.Start))
            if (e == null || e.fixed) Text(remember(p.runs) { styled(p.runs) }, Modifier.weight(1f), style = style)
            else {
                val focus = remember { FocusRequester() }
                LaunchedEffect(e.id) { runCatching { focus.requestFocus() } }
                val looks = remember(e.runs, e.sent) {
                    VisualTransformation { t ->
                        val c = WordDoc.change(e.sent, t.text)
                        TransformedText(styled(if (c == null) e.runs else WordDoc.after(e.runs, c)), OffsetMapping.Identity)
                    }
                }
                BasicTextField(e.value, onWrite, Modifier.weight(1f).focusRequester(focus), textStyle = style, visualTransformation = looks, cursorBrush = SolidColor(Ink))
            }
        }
    }
}

@Composable
private fun TableRow(row: WordRow, e: WordEdit?, sides: HashMap<Int, ScrollState>, onOpen: (Int, WordPara) -> Unit, onWrite: (TextFieldValue) -> Unit) {
    val many = row.cells.size
    CompositionLocalProvider(LocalLayoutDirection provides if (row.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        // Up to three share the width of the phone. More of them are moved to the side.
        val wide = many > 3
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).then(if (wide) Modifier.horizontalScroll(sides.getOrPut(many) { ScrollState(0) }) else Modifier).height(IntrinsicSize.Min)) {
            for (cell in row.cells) Column((if (wide) Modifier.width(120.dp) else Modifier.weight(1f)).fillMaxHeight().border(0.5.dp, PaperLine)) {
                for ((at, p) in cell) Paragraph(p, e?.takeIf { it.at == at }, Modifier.padding(horizontal = 6.dp), { onOpen(at, p) }, onWrite)
            }
        }
    }
}

// ---------------------------------------------------------------- the bar

private val SIZES = listOf(10, 11, 12, 14, 16, 18, 20, 24, 28, 36)

/** Small, and moves to the side: it has to fit on a narrow phone, above the keyboard. */
@Composable
private fun WordBar(e: WordEdit?, unsaved: Boolean, enabled: Boolean, onFormat: (String, String, Boolean) -> Unit, onCommand: (String) -> Unit, onDone: () -> Unit) =
    Surface(tonalElevation = 3.dp) {
        val look = remember(e?.runs, e?.sent, e?.value) {
            if (e == null) null else {
                val runs = WordDoc.change(e.sent, e.value.text)?.let { WordDoc.after(e.runs, it) } ?: e.runs
                WordDoc.look(runs, e.value.selection.min, e.value.selection.length)
            }
        }
        var open by remember { mutableStateOf("") }
        val on = enabled && e != null

        @Composable
        fun button(icon: ImageVector, what: String, can: Boolean = on, chosen: Boolean = false, onClick: () -> Unit) = IconButton(
            onClick = onClick, enabled = can,
            modifier = if (chosen) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, CircleShape) else Modifier,
        ) { Icon(icon, what) }

        @Composable
        fun choice(icon: ImageVector, what: String, items: @Composable () -> Unit) = Box {
            button(icon, what) { open = what }
            DropdownMenu(open == what, onDismissRequest = { open = "" }) { items() }
        }

        @Composable
        fun line(text: String, chosen: Boolean = false, icon: (@Composable () -> Unit)? = null, onClick: () -> Unit) = DropdownMenuItem(
            text = { Text(text) }, leadingIcon = icon, trailingIcon = if (chosen) ({ Icon(Icons.Filled.Check, "נבחר") }) else null, onClick = { open = ""; onClick() })

        Column(Modifier.fillMaxWidth()) {
            if (e == null) Text("כדי לערוך, מקישים על פסקה.", Modifier.padding(horizontal = 14.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(remember { ScrollState(0) }), verticalAlignment = Alignment.CenterVertically) {
                button(Icons.Filled.Save, "שמור במחשב", can = enabled && unsaved) { onCommand("save") }
                button(Icons.AutoMirrored.Filled.Undo, "בטל את השינוי האחרון", can = enabled) { onCommand("undo") }
                button(Icons.AutoMirrored.Filled.Redo, "החזר את מה שבוטל", can = enabled) { onCommand("redo") }
                if (e != null) {
                    button(Icons.Filled.Check, "סיום העריכה") { onDone() }
                    button(Icons.Filled.FormatBold, "הדגשה", chosen = look?.bold == true) { onFormat("bold", if (look?.bold == true) "0" else "1", false) }
                    button(Icons.Filled.FormatItalic, "הטיה", chosen = look?.italic == true) { onFormat("italic", if (look?.italic == true) "0" else "1", false) }
                    button(Icons.Filled.FormatUnderlined, "קו תחתון", chosen = look?.underline == true) { onFormat("underline", if (look?.underline == true) "0" else "1", false) }
                    choice(Icons.Filled.FormatColorText, "צבע") {
                        for ((name, rgb) in LetterColors) line(name, look != null && look.color == rgb, { Box(Modifier.size(20.dp).background(rgb?.let(::paint) ?: Ink, CircleShape)) }) {
                            onFormat("color", if (rgb == null) "" else "%06X".format(java.util.Locale.ROOT, rgb), false)
                        }
                    }
                    choice(Icons.Filled.FormatSize, "גודל") { for (z in SIZES) line("$z", look?.size == z.toFloat()) { onFormat("size", "$z", false) } }
                    choice(Icons.Filled.Title, "סגנון") {
                        for ((name, id) in listOf("רגיל" to "", "כותרת ראשית" to "title", "כותרת 1" to "h1", "כותרת 2" to "h2", "כותרת 3" to "h3")) line(name) { onFormat("style", id, true) }
                    }
                    choice(Icons.Filled.FormatAlignRight, "יישור") {
                        line("לימין", icon = { Icon(Icons.Filled.FormatAlignRight, null) }) { onFormat("align", "r", true) }
                        line("למרכז", icon = { Icon(Icons.Filled.FormatAlignCenter, null) }) { onFormat("align", "c", true) }
                        line("לשמאל", icon = { Icon(Icons.Filled.FormatAlignLeft, null) }) { onFormat("align", "l", true) }
                        line("לשני הצדדים", icon = { Icon(Icons.Filled.FormatAlignJustify, null) }) { onFormat("align", "j", true) }
                    }
                    choice(Icons.Filled.FormatListBulleted, "רשימה") {
                        line("בלי רשימה") { onFormat("list", "", true) }
                        line("נקודות") { onFormat("list", "dots", true) }
                        line("מספרים") { onFormat("list", "numbers", true) }
                    }
                    button(Icons.Filled.Delete, "מחק את הפסקה") { onFormat("remove", "", true) }
                }
            }
        }
    }
