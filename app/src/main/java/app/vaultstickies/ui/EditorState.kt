package app.vaultstickies.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

enum class Kind { TEXT, TASK, BULLET, HEADING, RULE, LINK }

/** One line of the editor; mirrors one Markdown line, like the desktop's `<div class="ln">`. */
class EdLine(
    val key: Long,
    kind: Kind,
    indent: String,
    val marker: String,
    checked: Boolean,
    level: Int,
    value: TextFieldValue,
    raw: String?,
) {
    var kind by mutableStateOf(kind)
    var indent by mutableStateOf(indent)
    var checked by mutableStateOf(checked)
    var level by mutableStateOf(level)
    var value by mutableStateOf(value)
    /** The line exactly as read from the file, until it is edited. For links and rules, the whole line. */
    var raw: String? = raw
    /** A link pasted just now: its Markdown becomes `[Page title](url)` once the title is known. */
    var fresh = false

    val text get() = value.text

    fun markdown(): String {
        raw?.let { return it }
        return when (kind) {
            Kind.TASK -> "$indent$marker [${if (checked) "x" else " "}] ${value.text}"
            Kind.BULLET -> "$indent$marker ${value.text}"
            Kind.HEADING -> "#".repeat(level) + " " + value.text
            Kind.RULE -> "---"
            Kind.LINK -> value.text
            Kind.TEXT -> value.text
        }
    }

    /** The link's url and title (for [Kind.LINK]). */
    fun link(): Pair<String, String> {
        val m = LINK_LINE.matchEntire(raw ?: value.text) ?: return value.text to ""
        return m.groupValues[2].ifEmpty { m.groupValues[3] } to m.groupValues[1]
    }
}

/** Slash-menu entries, as on the desktop. */
enum class SlashItem(val label: String, val hint: String) {
    TEXT("Text", "Plain text"),
    H1("Heading 1", "#"),
    H2("Heading 2", "##"),
    H3("Heading 3", "###"),
    BULLET("Bulleted list", "-"),
    TASK("Checklist", "[ ]"),
    RULE("Divider", "---"),
    SOURCE("Markdown source", "Edit raw Markdown"),
}

/**
 * The line editor behind a note: live Markdown shortcuts, Keep-style lists,
 * dividers and link cards. Same rules as the desktop sticky editor.
 */
class EditorState {
    val lines = mutableStateListOf<EdLine>()
    var focused by mutableStateOf<Long?>(null)
    /** Line to focus next (its value already carries the cursor). */
    var pendingFocus by mutableStateOf<Long?>(null)
    /** The line showing the slash menu, and the menu's filter text. */
    var slash by mutableStateOf<Pair<Long, String>?>(null)
    private var nextKey = 0L
    /** The loaded body, and the same lines as sorted for display, to tell an unedited note. */
    private var original = "" to ""

    private fun mk(kind: Kind, text: String, raw: String? = null, indent: String = "", marker: String = "-", checked: Boolean = false, level: Int = 1, cursor: Int = text.length) =
        EdLine(nextKey++, kind, indent, marker, checked, level, TextFieldValue(text, TextRange(cursor)), raw)

    private fun parseLine(s: String): EdLine {
        if (LINK_LINE.matches(s)) return mk(Kind.LINK, s, raw = s)
        if (RULE_LINE.matches(s)) return mk(Kind.RULE, "", raw = s)
        TASK_LINE.matchEntire(s)?.let { val g = it.groupValues; return mk(Kind.TASK, g[4], s, g[1], g[2], g[3] != " ") }
        BULLET_LINE.matchEntire(s)?.let { val g = it.groupValues; return mk(Kind.BULLET, g[3], s, g[1], g[2]) }
        Regex("""^(#{1,3}) (.*)$""").matchEntire(s)?.let { return mk(Kind.HEADING, it.groupValues[2], s, level = it.groupValues[1].length) }
        return mk(Kind.TEXT, s, s)
    }

    fun load(body: String) {
        lines.clear()
        lines.addAll(body.split("\n").map(::parseLine))
        val before = markdown()
        sortDone()
        original = before to markdown()
        ensureTrailingText()
        slash = null
    }

    private fun markdown() = lines.joinToString("\n") { it.markdown() }.trimEnd()

    /** The note's Markdown. Until something is edited it is the text as loaded, so opening a note never reorders its file. */
    fun body(): String = markdown().let { if (it == original.second) original.first else it }

    /** Moves ticked items below the ones still to do, like the desktop. */
    private fun sortDone() {
        val order = doneLast(lines.size) { i ->
            val l = lines[i]
            when (l.kind) {
                Kind.TASK -> ListInfo(l.indent.length, l.checked)
                Kind.BULLET -> ListInfo(l.indent.length, null)
                else -> null
            }
        }
        if (order.withIndex().all { (i, x) -> i == x }) return
        val sorted = order.map { lines[it] }
        lines.clear()
        lines.addAll(sorted)
    }

    fun index(key: Long?) = lines.indexOfFirst { it.key == key }

    private fun focus(l: EdLine, cursor: Int = l.text.length) {
        l.value = l.value.copy(selection = TextRange(cursor.coerceIn(0, l.text.length)))
        pendingFocus = l.key
    }

    /** Always leave a text line at the end, so you can type after a card or divider. */
    private fun ensureTrailingText() {
        val last = lines.lastOrNull()
        if (last == null || last.kind == Kind.RULE || last.kind == Kind.LINK) lines.add(mk(Kind.TEXT, ""))
    }

    private fun insertAfter(i: Int, l: EdLine): EdLine {
        lines.add(i + 1, l)
        return l
    }

    fun onChange(i: Int, v: TextFieldValue) {
        val l = lines.getOrNull(i) ?: return
        val old = l.text
        if (v.text == old) { l.value = v; updateSlash(l); return }
        l.raw = null

        if ('\n' in v.text) return enter(i, l, v)

        // A link pasted on an empty line becomes a preview card.
        val single = v.text.trim()
        if (l.kind == Kind.TEXT && old.isEmpty() && v.text.length > 1 && Regex("""^https?://\S+$""").matches(single)) {
            l.kind = Kind.LINK; l.value = TextFieldValue(single); l.raw = single; l.fresh = true
            val next = lines.getOrNull(i + 1)
            if (next != null && next.kind == Kind.TEXT) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
            return
        }

        val cur = v.selection.start
        // Block shortcuts typed at the start of a line: "[] ", "# ", "- ", "---".
        if (l.kind == Kind.TEXT || l.kind == Kind.BULLET) {
            Regex("""^(?:[-*+] )?\[( |x|X)?] """).find(v.text)?.let { m ->
                if (cur == m.value.length && !Regex("""^(?:[-*+] )?\[( |x|X)?] """).containsMatchIn(old)) {
                    l.kind = Kind.TASK
                    l.checked = m.groupValues[1].isNotEmpty() && m.groupValues[1] != " "
                    l.value = TextFieldValue(v.text.substring(m.value.length), TextRange(0))
                    return
                }
            }
        }
        if (l.kind == Kind.TEXT) {
            Regex("""^(#{1,3}) """).find(v.text)?.let { m ->
                if (cur == m.value.length && !old.startsWith(m.value)) {
                    l.kind = Kind.HEADING; l.level = m.groupValues[1].length
                    l.value = TextFieldValue(v.text.substring(m.value.length), TextRange(0))
                    return
                }
            }
            Regex("""^([-*+]) """).find(v.text)?.let { m ->
                if (cur == 2 && !old.startsWith(m.value)) {
                    l.kind = Kind.BULLET
                    l.indent = ""
                    l.value = TextFieldValue(v.text.substring(2), TextRange(0))
                    return
                }
            }
            if (v.text == "---" && cur == 3) {
                l.kind = Kind.RULE; l.value = TextFieldValue(""); l.raw = "---"
                val next = lines.getOrNull(i + 1)
                if (next != null && next.kind == Kind.TEXT && next.text.isEmpty()) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
                return
            }
        }
        l.value = v
        updateSlash(l)
    }

    private fun enter(i: Int, l: EdLine, v: TextFieldValue) {
        val parts = v.text.split("\n")
        val rest = parts.drop(1)
        slash = null
        val listy = l.kind == Kind.TASK || l.kind == Kind.BULLET
        if (rest.size == 1 && listy && parts[0].isEmpty() && rest[0].isEmpty()) {
            // Enter on an empty item ends the list.
            l.kind = Kind.TEXT; l.indent = ""
            l.value = TextFieldValue("")
            return
        }
        l.value = TextFieldValue(parts[0], TextRange(parts[0].length))
        if (rest.size == 1) {
            // Enter: the new line continues a list, carrying the text after the cursor.
            val n = if (listy) mk(l.kind, rest[0], indent = l.indent, marker = l.marker, cursor = 0) else mk(Kind.TEXT, rest[0], cursor = 0)
            insertAfter(i, n)
            pendingFocus = n.key
        } else {
            // Pasted lines keep their Markdown.
            var at = i
            var last = l
            for (s in rest) { last = parseLine(s).also { it.raw = null }; insertAfter(at++, last) }
            ensureTrailingText()
            focus(last)
        }
    }

    private fun updateSlash(l: EdLine) {
        val m = Regex("""^/([\w ]{0,20})$""").matchEntire(l.text)
        slash = if (l.kind == Kind.TEXT && m != null && l.value.selection.start == l.text.length) l.key to m.groupValues[1].trim() else null
    }

    fun slashItems(): List<SlashItem> {
        val q = slash?.second?.lowercase() ?: return emptyList()
        return SlashItem.entries.filter { it.label.lowercase().contains(q) }
    }

    /** Applies a slash-menu choice; returns true for "Markdown source". */
    fun applySlash(item: SlashItem): Boolean {
        val i = index(slash?.first)
        slash = null
        val l = lines.getOrNull(i) ?: return false
        l.value = TextFieldValue(""); l.raw = null
        when (item) {
            SlashItem.SOURCE -> return true
            SlashItem.RULE -> {
                l.kind = Kind.RULE; l.raw = "---"
                val next = lines.getOrNull(i + 1)
                if (next != null && next.kind == Kind.TEXT && next.text.isEmpty()) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
                return false
            }
            SlashItem.TEXT -> l.kind = Kind.TEXT
            SlashItem.H1, SlashItem.H2, SlashItem.H3 -> { l.kind = Kind.HEADING; l.level = item.ordinal }
            SlashItem.BULLET -> l.kind = Kind.BULLET
            SlashItem.TASK -> { l.kind = Kind.TASK; l.checked = false }
        }
        focus(l, 0)
        return false
    }

    /** Backspace with the cursor at the start of a line. Returns true if handled. */
    fun backspaceAtStart(i: Int): Boolean {
        val l = lines.getOrNull(i) ?: return false
        if (l.kind == Kind.TASK || l.kind == Kind.BULLET || l.kind == Kind.HEADING) {
            // The first Backspace drops the checkbox, bullet or heading, like Keep.
            l.kind = Kind.TEXT; l.indent = ""; l.raw = null
            return true
        }
        if (i == 0) return false
        val prev = lines[i - 1]
        if (prev.kind == Kind.RULE || prev.kind == Kind.LINK) {
            lines.removeAt(i - 1) // remove the card or divider above in one go
            return true
        }
        val join = prev.text.length
        prev.value = TextFieldValue(prev.text + l.text, TextRange(join))
        prev.raw = null
        lines.removeAt(i)
        pendingFocus = prev.key
        return true
    }

    fun toggleChecked(i: Int) {
        val l = lines.getOrNull(i) ?: return
        l.checked = !l.checked
        l.raw = null
        sortDone()
    }

    fun remove(i: Int) {
        if (i !in lines.indices) return
        lines.removeAt(i)
        ensureTrailingText()
        val f = lines[(i - 1).coerceAtLeast(0)]
        if (f.kind != Kind.RULE && f.kind != Kind.LINK) focus(f)
    }

    private fun target(): EdLine? = lines.getOrNull(index(focused))?.takeIf { it.kind != Kind.RULE && it.kind != Kind.LINK }

    /** Turns the focused line into [kind] or back to text (the format bar's list buttons). */
    fun toggleKind(kind: Kind) {
        val l = target()
        if (l == null) {
            val last = lines.last()
            if (last.kind == Kind.TEXT && last.text.isEmpty()) { last.kind = kind; focus(last) }
            else { val n = mk(kind, ""); lines.add(n); focus(n) }
            return
        }
        l.kind = if (l.kind == kind) Kind.TEXT else kind
        if (l.kind == Kind.TEXT) l.indent = ""
        l.checked = false
        l.raw = null
        pendingFocus = l.key
    }

    /** Tab / Shift+Tab: indents or outdents a list item by two spaces. */
    fun indent(by: Int) {
        val l = target() ?: return
        if (l.kind != Kind.TASK && l.kind != Kind.BULLET) return
        l.indent = " ".repeat((l.indent.length + by).coerceAtLeast(0))
        l.raw = null
        pendingFocus = l.key
    }

    /** Bold, italic, strike, highlight or code: wraps the selection, or unwraps it when already marked. */
    fun toggleMark(mark: String) {
        val l = target() ?: return
        val t = l.text
        val sel = l.value.selection
        val a = minOf(sel.start, sel.end)
        val b = maxOf(sel.start, sel.end)
        val n = mark.length
        val v = when {
            a >= n && b + n <= t.length && t.substring(a - n, a) == mark && t.substring(b, b + n) == mark ->
                TextFieldValue(t.removeRange(b, b + n).removeRange(a - n, a), TextRange(a - n, b - n))
            b - a >= 2 * n && t.substring(a, a + n) == mark && t.substring(b - n, b) == mark ->
                TextFieldValue(t.removeRange(b - n, b).removeRange(a, a + n), TextRange(a, b - 2 * n))
            else -> TextFieldValue(t.substring(0, a) + mark + t.substring(a, b) + mark + t.substring(b), TextRange(a + n, b + n))
        }
        l.value = v
        l.raw = null
        pendingFocus = l.key
    }

    fun focusEnd() {
        val last = lines.lastOrNull() ?: return
        focus(last)
    }
}
