package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

/** The few Markdown pieces notes use. Anything else is shown as a plain paragraph. */
private sealed interface NotesBlock {
    data class Heading(val level: Int, val text: String) : NotesBlock
    data class Bullet(val marker: String, val text: String) : NotesBlock
    data class Paragraph(val text: String) : NotesBlock
}

private val ORDERED = Regex("""^(\d+)[.)]\s+(.*)$""")
private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")

private fun parseNotes(markdown: String): List<NotesBlock> {
    val out = ArrayList<NotesBlock>()
    val paragraph = ArrayList<String>()
    fun flush() {
        if (paragraph.isNotEmpty()) out += NotesBlock.Paragraph(paragraph.joinToString(" "))
        paragraph.clear()
    }
    for (raw in markdown.lines()) {
        val line = raw.trim()
        when {
            line.isEmpty() -> flush()
            HEADING.matches(line) -> {
                flush()
                val m = HEADING.find(line)!!
                out += NotesBlock.Heading(m.groupValues[1].length, m.groupValues[2].trimEnd('#', ' '))
            }
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ") -> {
                flush()
                out += NotesBlock.Bullet("•", line.drop(2).trim())
            }
            ORDERED.matches(line) -> {
                flush()
                val m = ORDERED.find(line)!!
                out += NotesBlock.Bullet("${m.groupValues[1]}.", m.groupValues[2])
            }
            else -> paragraph += line
        }
    }
    flush()
    return out
}

/** `**bold**` becomes semibold; a stray `**` is left as it is. */
private fun inline(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val open = text.indexOf("**", i)
        val close = if (open >= 0) text.indexOf("**", open + 2) else -1
        if (open < 0 || close < 0) {
            append(text.substring(i))
            break
        }
        append(text.substring(i, open))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(open + 2, close)) }
        i = close + 2
    }
}

/** Renders a target's `details` Markdown: `#`/`##` headings, `-` and `1.` lists, paragraphs, **bold**. */
@Composable
internal fun NotesMarkdown(markdown: String, modifier: Modifier = Modifier) {
    val type = MellowTheme.type
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parseNotes(markdown).forEachIndexed { index, block ->
            when (block) {
                is NotesBlock.Heading -> Text(
                    inline(block.text),
                    style = if (block.level <= 1) type.headlineSmall else type.title,
                    modifier = Modifier.padding(top = if (index == 0) 0.dp else 8.dp)
                )
                is NotesBlock.Bullet -> Row {
                    Text(block.marker, style = type.bodyLarge.copy(color = MellowColors.Sage), modifier = Modifier.width(22.dp))
                    Text(inline(block.text), style = type.bodyLarge)
                }
                is NotesBlock.Paragraph -> Text(inline(block.text), style = type.bodyLarge)
            }
        }
    }
}
