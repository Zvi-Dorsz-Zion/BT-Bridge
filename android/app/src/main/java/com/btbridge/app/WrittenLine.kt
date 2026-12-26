package com.btbridge.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.btbridge.app.core.ChatRun

// The lines of a page that is on the computer: a program (ProgramScreen.kt), or a conversation (ClaudeScreen.kt).

/** The kinds of lines that [WrittenLine] draws. */
internal val WRITTEN = setOf("p", "h", "li", "row", "code")

/**
 * A paragraph, a heading, a line of a list or of a table, or a block of code. [text]: what there is when there are no [runs]. [mark] is what
 * stands before a line of a list. [onLink]: a link that is pressed on the computer, by its number; links with an address open here.
 */
@Composable
internal fun WrittenLine(
    kind: String, runs: List<ChatRun>, text: String, mark: String?, level: Int, modifier: Modifier = Modifier,
    ink: Color = MaterialTheme.colorScheme.onSurface, onLink: (Int) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    // English and Hebrew each from its own side.
    val body = MaterialTheme.typography.bodyLarge.copy(color = ink, textDirection = TextDirection.Content, textAlign = TextAlign.Start)
    val wide = modifier.fillMaxWidth()
    when (kind) {
        "h" -> SelectionContainer(wide) { Text(words(runs, text, onLink), Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 4.dp), style = body.copy(fontWeight = FontWeight.Bold, fontSize = MaterialTheme.typography.titleMedium.fontSize)) }
        "li" -> Row(wide.padding(start = (16 + 14 * (level - 1).coerceIn(0, 5)).dp, end = 16.dp, top = 3.dp, bottom = 3.dp)) {
            Text(mark.orEmpty(), Modifier.padding(end = 8.dp), style = body)
            SelectionContainer(Modifier.weight(1f)) { Text(words(runs, text, onLink), Modifier.fillMaxWidth(), style = body) }
        }
        "code" -> Box(wide.padding(12.dp, 4.dp)) {
            SelectionContainer(Modifier.fillMaxWidth().background(colors.surfaceVariant).horizontalScroll(rememberScrollState())) {
                Text(text, Modifier.padding(10.dp, 8.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr, color = colors.onSurfaceVariant), softWrap = false)
            }
        }
        else -> SelectionContainer(wide) { Text(words(runs, text, onLink), Modifier.fillMaxWidth().padding(16.dp, 4.dp), style = if (kind == "row") body.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize) else body) }
    }
}

@Composable
private fun words(runs: List<ChatRun>, text: String, onLink: (Int) -> Unit): AnnotatedString {
    val code = MaterialTheme.colorScheme.surfaceVariant
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    // The list may be replaced while the line looks the same: a press goes to the one that is shown.
    val press by rememberUpdatedState(onLink)
    return remember(runs, text, code, link) {
        buildAnnotatedString {
            if (runs.isEmpty()) append(text)
            for (r in runs) withStyle(SpanStyle(
                fontWeight = if (r.bold) FontWeight.Bold else null, fontStyle = if (r.slanted) FontStyle.Italic else null,
                fontFamily = if (r.code) FontFamily.Monospace else null, background = if (r.code) code else Color.Unspecified,
            )) {
                when {
                    r.press >= 0 -> withLink(LinkAnnotation.Clickable(r.press.toString(), link) { press(r.press) }) { append(r.text) }
                    r.link != null -> withLink(LinkAnnotation.Url(r.link, link)) { append(r.text) }
                    else -> append(r.text)
                }
            }
        }
    }
}
