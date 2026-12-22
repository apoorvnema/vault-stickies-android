package app.vaultstickies.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration

/** One rendered line of a note body. */
sealed interface MdLine {
    val index: Int
    data class Task(override val index: Int, val indent: Int, val done: Boolean, val text: String) : MdLine
    data class Bullet(override val index: Int, val indent: Int, val text: String) : MdLine
    data class Numbered(override val index: Int, val number: String, val text: String) : MdLine
    data class Heading(override val index: Int, val level: Int, val text: String) : MdLine
    data class Link(override val index: Int, val title: String, val url: String) : MdLine
    data class Rule(override val index: Int) : MdLine
    data class Blank(override val index: Int) : MdLine
    data class Text(override val index: Int, val text: String) : MdLine
}

val TASK_LINE = Regex("""^(\s*)([-*+]) \[( |x|X)\] ?(.*)$""")
val BULLET_LINE = Regex("""^(\s*)([-*+]) (.*)$""")
private val NUMBERED = Regex("""^\s*(\d+)[.)] (.*)$""")
val HEADING_LINE = Regex("""^(#{1,6}) (.*)$""")
val RULE_LINE = Regex("""^\s*(---|\*\*\*|___)\s*$""")
val LINK_LINE = Regex("""^\s*(?:\[([^\]]+)]\((https?://[^)\s]+)\)|<?(https?://[^\s>]+)>?)\s*$""")

/** Splits a body into lines the way the desktop's `render` does. */
fun mdLines(body: String): List<MdLine> = body.split("\n").mapIndexed { i, ln ->
    TASK_LINE.matchEntire(ln)?.let { return@mapIndexed MdLine.Task(i, it.groupValues[1].length, it.groupValues[3] != " ", it.groupValues[4]) }
    BULLET_LINE.matchEntire(ln)?.let { return@mapIndexed MdLine.Bullet(i, it.groupValues[1].length, it.groupValues[3]) }
    NUMBERED.matchEntire(ln)?.let { return@mapIndexed MdLine.Numbered(i, it.groupValues[1], it.groupValues[2]) }
    LINK_LINE.matchEntire(ln)?.let {
        val url = it.groupValues[2].ifEmpty { it.groupValues[3] }
        return@mapIndexed MdLine.Link(i, it.groupValues[1], url)
    }
    HEADING_LINE.matchEntire(ln)?.let { return@mapIndexed MdLine.Heading(i, it.groupValues[1].length, it.groupValues[2]) }
    when {
        RULE_LINE.matches(ln) -> MdLine.Rule(i)
        ln.isBlank() -> MdLine.Blank(i)
        else -> MdLine.Text(i, ln)
    }
}

/** For [doneLast]: a list line's indent, and whether it is ticked (null for a plain bullet). */
class ListInfo(val indent: Int, val done: Boolean?)

/**
 * The order to show [n] lines in: within each run of checklist items, ticked
 * ones go after those still to do, like the desktop's `doneLast`. An item keeps
 * the lines nested under it. [info] is null for anything but a list line.
 */
fun doneLast(n: Int, info: (Int) -> ListInfo?): List<Int> {
    fun sort(from: Int, to: Int): List<Int> {
        val out = mutableListOf<Int>()
        var i = from
        while (i < to) {
            val first = info(i)
            if (first?.done == null) { out += i++; continue }
            val todo = mutableListOf<Int>()
            val done = mutableListOf<Int>()
            while (i < to) {
                val it = info(i)
                if (it?.done == null || it.indent != first.indent) break
                val start = i++
                while (i < to && (info(i)?.indent ?: -1) > first.indent) i++
                val group = if (it.done) done else todo
                group += start
                group += sort(start + 1, i)
            }
            out += todo
            out += done
        }
        return out
    }
    return sort(0, n)
}

/**
 * A body's lines as cards and widgets show them: ticked items last. The file
 * keeps its order, and each line its index, so ticking finds the right line.
 */
fun shownLines(body: String): List<MdLine> {
    val lines = mdLines(body)
    return doneLast(lines.size) { i ->
        when (val l = lines[i]) {
            is MdLine.Task -> ListInfo(l.indent, l.done)
            is MdLine.Bullet -> ListInfo(l.indent, null)
            else -> null
        }
    }.map { lines[it] }
}

fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.")

/**
 * Inline marks, as the desktop renders them. Groups: 1 `**b**`, 2 `__b__`,
 * 3 `==hl==`, 4 `~~s~~`, 5 `` `code` ``, 6/7 `[[target|alias]]`,
 * 8/9 `[text](url)`, 10 `*italic*`.
 */
private val INLINE = Regex(
    """\*\*(.+?)\*\*|__(.+?)__|==(.+?)==|~~(.+?)~~|`([^`]+)`|\[\[([^\]|]+)(?:\|([^\]]+))?]]|\[([^\]]+)]\((https?:[^)\s]+)\)|(?<![*\w])\*([^*\s](?:[^*]*?[^*\s])?)\*(?![*\w])""",
)

private fun styleFor(m: MatchResult, ink: Color): SpanStyle {
    val g = m.groups
    return when {
        g[1] != null || g[2] != null -> SpanStyle(fontWeight = FontWeight.Bold)
        g[3] != null -> SpanStyle(background = Highlight, color = Color(0xFF202124))
        g[4] != null -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        g[5] != null -> SpanStyle(fontFamily = FontFamily.Monospace, background = ink.copy(alpha = 0.08f))
        g[6] != null -> SpanStyle(color = Color(0xFF5B3FB0), textDecoration = TextDecoration.Underline)
        g[8] != null -> SpanStyle(color = Color(0xFF1A5FB4), textDecoration = TextDecoration.Underline)
        else -> SpanStyle(fontStyle = FontStyle.Italic)
    }
}

/** The part of a match that stays visible (the rest are Markdown markers). */
private fun visibleRange(m: MatchResult): IntRange {
    val g = m.groups
    return (g[1] ?: g[2] ?: g[3] ?: g[4] ?: g[5] ?: g[7] ?: g[6] ?: g[8] ?: g[10])?.range ?: m.range
}

/** Inline Markdown with the markers hidden, for cards. */
fun inlineMd(text: String, ink: Color): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in INLINE.findAll(text)) {
        append(text.substring(at, m.range.first))
        val start = length
        append(text.substring(visibleRange(m)))
        addStyle(styleFor(m, ink), start, length)
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/** Plain text with the inline markers removed (for widget text). */
fun plainMd(text: String): String = INLINE.replace(text) { it.value.substring(visibleRange(it).first - it.range.first, visibleRange(it).last + 1 - it.range.first) }

/**
 * Live preview while editing, like Obsidian and the desktop app: Markdown
 * markers are hidden and their text styled. Markers around the cursor
 * ([cursor] is null when the line isn't focused) are shown faded, so they can
 * be edited. The stored text is unchanged.
 */
class LivePreview(private val ink: Color, private val faint: Color, private val cursor: Int?) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val hidden = BooleanArray(s.length)
        val styles = ArrayList<Triple<SpanStyle, Int, Int>>()
        for (m in INLINE.findAll(s)) {
            val vis = visibleRange(m)
            styles += Triple(styleFor(m, ink), vis.first, vis.last + 1)
            val reveal = cursor != null && cursor >= m.range.first && cursor <= m.range.last + 1
            val markers = listOf(m.range.first until vis.first, vis.last + 1..m.range.last)
            for (r in markers) {
                if (r.isEmpty()) continue
                if (reveal) styles += Triple(SpanStyle(color = faint, fontWeight = FontWeight.Normal), r.first, r.last + 1)
                else for (i in r) hidden[i] = true
            }
        }
        val o2t = IntArray(s.length + 1)
        val out = StringBuilder()
        for (i in s.indices) {
            o2t[i] = out.length
            if (!hidden[i]) out.append(s[i])
        }
        o2t[s.length] = out.length
        val t2o = IntArray(out.length + 1)
        for (i in 0..s.length) t2o[o2t[i]] = i
        val annotated = buildAnnotatedString {
            append(out.toString())
            for ((st, a, b) in styles) {
                val ta = o2t[a]
                val tb = o2t[b]
                if (tb > ta) addStyle(st, ta, tb)
            }
        }
        return TransformedText(
            annotated,
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = o2t[offset.coerceIn(0, s.length)]
                override fun transformedToOriginal(offset: Int) = t2o[offset.coerceIn(0, out.length)]
            },
        )
    }

    override fun equals(other: Any?) = other is LivePreview && other.cursor == cursor && other.ink == ink
    override fun hashCode() = (cursor ?: -1) * 31 + ink.hashCode()
}
