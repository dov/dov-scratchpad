package com.dovgro.dovscratchpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dovgro.dovscratchpad.data.Block
import com.dovgro.dovscratchpad.data.Markdown
import com.dovgro.dovscratchpad.data.Run

/** A message's text, rendered from Markdown. Each line / list item takes its direction from its first strong character. */
@Composable
fun MarkdownText(text: String, onLongClick: (String?) -> Unit = {}) {
    val blocks = remember(text) { Markdown.parse(text) }
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    Column(Modifier.fillMaxWidth()) {
        var n = 0                                           // position inside a numbered list
        for ((i, b) in blocks.withIndex()) {
            if (b !is Block.Numbered) n = 0
            when (b) {
                is Block.Heading -> Line(b.runs, linkColor, codeBg, onLongClick, size = when (b.level) { 1 -> 24.sp; 2 -> 21.sp; 3 -> 18.sp; else -> 16.sp }, bold = true)
                is Block.Para -> Line(b.runs, linkColor, codeBg, onLongClick)
                is Block.Bullet -> ListItem("•", b.runs, linkColor, codeBg, onLongClick)
                is Block.Numbered -> { n++; ListItem("${blocks.numberOf(i) + n - 1}.", b.runs, linkColor, codeBg, onLongClick) }
                is Block.Pre -> Text(
                    b.text.ifEmpty { " " },
                    Modifier.padding(vertical = 3.dp).fillMaxWidth().background(codeBg, RoundedCornerShape(6.dp))
                        .horizontalScroll(rememberScrollState()).padding(8.dp),
                    fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 19.sp, softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface, style = TextStyle(textDirection = TextDirection.Ltr),
                )
            }
        }
    }
}

/** The number a numbered item is shown with: the first of a run counts from its own number, the rest follow on. */
private fun List<Block>.numberOf(i: Int): Int {
    var first = i
    while (first > 0 && this[first - 1] is Block.Numbered) first--
    return (this[first] as Block.Numbered).number
}

@Composable
private fun ListItem(marker: String, runs: List<Run>, linkColor: androidx.compose.ui.graphics.Color, codeBg: androidx.compose.ui.graphics.Color, onLongClick: (String?) -> Unit) {
    // The marker goes on the side the item's text starts from, so Hebrew/Arabic items get it on the right.
    val dir = if (startsRtl(runs)) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides dir) {
        Row(Modifier.fillMaxWidth()) {
            Text(marker, Modifier.widthIn(min = 22.dp), fontSize = 16.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface,
                style = TextStyle(textDirection = TextDirection.Ltr, textAlign = if (dir == LayoutDirection.Rtl) TextAlign.End else TextAlign.Start))
            Box(Modifier.weight(1f)) { Line(runs, linkColor, codeBg, onLongClick) }
        }
    }
}

/** True when the first strong (letter) character of the runs is right-to-left. */
private fun startsRtl(runs: List<Run>): Boolean {
    for (r in runs) for (c in r.text) {
        when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        }
    }
    return false
}

@Composable
private fun Line(
    runs: List<Run>, linkColor: androidx.compose.ui.graphics.Color, codeBg: androidx.compose.ui.graphics.Color, onLongClick: (String?) -> Unit,
    size: androidx.compose.ui.unit.TextUnit = 16.sp, bold: Boolean = false,
) {
    val styled = remember(runs, linkColor, codeBg) {
        if (runs.isEmpty()) AnnotatedString(" ") else buildAnnotatedString {
            for (r in runs) {
                val deco = buildList {
                    if (r.underline || r.url != null) add(TextDecoration.Underline)
                    if (r.strike) add(TextDecoration.LineThrough)
                }
                val style = SpanStyle(
                    fontWeight = if (r.bold) FontWeight.Bold else null,
                    fontStyle = if (r.italic) FontStyle.Italic else null,
                    textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
                    fontFamily = if (r.code) FontFamily.Monospace else null,
                    background = if (r.code) codeBg else androidx.compose.ui.graphics.Color.Unspecified,
                    color = if (r.url != null) linkColor else androidx.compose.ui.graphics.Color.Unspecified,
                )
                if (r.url != null) { pushStringAnnotation("url", r.url); withStyle(style) { append(r.text) }; pop() }
                else withStyle(style) { append(r.text) }
            }
        }
    }
    val uriHandler = LocalUriHandler.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    // Links are handled here (not by LinkAnnotation) so a long press opens the message menu instead of the link.
    Text(
        styled,
        Modifier.fillMaxWidth().pointerInput(styled) {
            detectTapGestures(
                onLongPress = { pos ->
                    val off = layout?.getOffsetForPosition(pos)
                    onLongClick(off?.let { o -> styled.getStringAnnotations("url", o, o).firstOrNull()?.item })
                },
                onTap = { pos ->
                    val l = layout ?: return@detectTapGestures
                    val off = l.getOffsetForPosition(pos)
                    styled.getStringAnnotations("url", off, off).firstOrNull()?.let { runCatching { uriHandler.openUri(it.item) } }
                },
            )
        },
        onTextLayout = { layout = it },
        style = TextStyle(fontSize = size, lineHeight = size * 1.4f, textDirection = TextDirection.Content,
            fontWeight = if (bold) FontWeight.Bold else null),
        color = MaterialTheme.colorScheme.onSurface,
    )
}
