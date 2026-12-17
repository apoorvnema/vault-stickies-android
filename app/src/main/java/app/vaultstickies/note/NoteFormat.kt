package app.vaultstickies.note

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The sticky-note file format, kept byte-compatible with the desktop app
 * (Vault Stickies, `src-tauri/src/lib.rs`: `parse`, `compose`, `fm_set`, ...).
 *
 * A note is one `<title>.md` file: YAML frontmatter, a Markdown body, and an
 * optional trailing `%% auto-links:start %% … %% auto-links:end %%` block.
 * Frontmatter keys this app does not own, and the auto-links block, are kept
 * exactly as they are.
 */
object NoteFormat {
    const val AL_START = "%% auto-links:start %%"
    const val PLACEHOLDER = "Sticky 20"
    val COLORS = listOf("yellow", "green", "pink", "purple", "blue", "gray", "charcoal")

    class Parsed(val fm: MutableList<String>, var body: String, val tail: String)

    fun parse(src: String): Parsed {
        val text = src.replace("\r\n", "\n")
        var fm = mutableListOf<String>()
        var rest = text
        if (text.startsWith("---\n")) {
            val after = text.substring(4)
            val end = after.indexOf("\n---")
            if (end >= 0) {
                val nl = after.indexOf('\n', end + 4)
                val closeEnd = if (nl >= 0) nl + 1 else after.length
                val block = after.substring(0, end)
                fm = if (block.isEmpty()) mutableListOf() else block.split("\n").toMutableList()
                rest = after.substring(closeEnd)
            }
        }
        val i = rest.indexOf(AL_START)
        val body = if (i >= 0) rest.substring(0, i) else rest
        val tail = if (i >= 0) rest.substring(i) else ""
        return Parsed(fm, body.trim('\n').trimEnd(), tail.trim())
    }

    fun compose(p: Parsed): String {
        val s = StringBuilder()
        if (p.fm.isNotEmpty()) {
            s.append("---\n").append(p.fm.joinToString("\n")).append("\n---\n\n")
        }
        s.append(p.body.trimEnd()).append('\n')
        if (p.tail.isNotEmpty()) s.append('\n').append(p.tail).append('\n')
        return s.toString()
    }

    fun fmGet(fm: List<String>, key: String): String? {
        val k = "$key:"
        return fm.firstOrNull { it.startsWith(k) }?.substring(k.length)?.trim()
    }

    fun fmSet(fm: MutableList<String>, key: String, value: String) {
        val k = "$key:"
        val line = "$key: $value"
        val i = fm.indexOfFirst { it.startsWith(k) }
        if (i >= 0) {
            fm[i] = line
            // Drop a YAML block list that belonged to the old value.
            while (i + 1 < fm.size && (fm[i + 1].startsWith("  ") || fm[i + 1].startsWith("- "))) {
                fm.removeAt(i + 1)
            }
        } else {
            fm.add(line)
        }
    }

    fun fmRemove(fm: MutableList<String>, key: String) {
        val k = "$key:"
        val i = fm.indexOfFirst { it.startsWith(k) }
        if (i >= 0) {
            fm.removeAt(i)
            while (i < fm.size && (fm[i].startsWith("  ") || fm[i].startsWith("- "))) fm.removeAt(i)
        }
    }

    fun isPinned(fm: List<String>) = fmGet(fm, "pinned") == "true"

    fun colorOf(fm: List<String>): String = fmGet(fm, "color")?.takeIf { it in COLORS } ?: "yellow"

    fun titleOf(body: String, fallback: String): String {
        for (line in body.split("\n")) {
            var t = line.trim().trimStart { it in "#->* " }
            for (p in listOf("[ ] ", "[x] ", "[X] ")) t = t.removePrefix(p)
            t = t.replace("**", "").replace("~~", "").replace("==", "").trim()
            if (t.isNotEmpty()) return t
        }
        var f = fallback
        while (f.endsWith(".md")) f = f.removeSuffix(".md")
        return f
    }

    /** A file-name-safe version of a title (same rules as the desktop app). */
    fun safeName(s: String): String {
        val bad = "\\/:*?\"<>|#^[]"
        val n = s.filter { it !in bad && !it.isISOControl() }.trim().trim('.')
        val cut = n.codePoints().limit(60).toArray().let { String(it, 0, it.size) }
        return cut.trim().trimEnd('.')
    }

    private val TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val NAME_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss")

    fun now(): String = LocalDateTime.now().format(TS)

    fun fallbackBaseName(): String = "Sticky ${LocalDateTime.now().format(NAME_TS)}"

    fun stem(id: String) = id.removeSuffix(".md")

    /** `base.md`, or `base 2.md`, `base 3.md` … if the name is taken. */
    fun uniqueName(existing: Set<String>, base: String): String {
        var name = "$base.md"
        var i = 2
        while (name in existing) {
            name = "$base $i.md"
            i++
        }
        return name
    }

    /** Frontmatter and body for a brand-new note, like the desktop's `new_note_file`. */
    fun newNote(color: String, body: String, ts: String = now()): Parsed {
        val c = if (color in COLORS) color else "yellow"
        return Parsed(
            mutableListOf(
                "color: $c",
                "cssclasses: [sticky, sticky-$c]",
                "created: $ts",
                "updated: $ts",
                "tags: [sticky]",
            ),
            body,
            "",
        )
    }

    /** Applies an edit like the desktop's `save_note`: new body, color, and timestamps. */
    fun applySave(p: Parsed, body: String, color: String?, ts: String = now()): Parsed {
        p.body = body
        val c = color?.takeIf { it in COLORS }
            ?: fmGet(p.fm, "color")?.takeIf { it in COLORS }
            ?: "yellow"
        fmSet(p.fm, "color", c)
        fmSet(p.fm, "cssclasses", "[sticky, sticky-$c]")
        if (fmGet(p.fm, "created") == null) fmSet(p.fm, "created", ts)
        fmSet(p.fm, "updated", ts)
        if (fmGet(p.fm, "tags") == null) fmSet(p.fm, "tags", "[sticky]")
        return p
    }

    fun setPinned(p: Parsed, pinned: Boolean): Parsed {
        if (pinned) fmSet(p.fm, "pinned", "true") else fmRemove(p.fm, "pinned")
        return p
    }

    private val LIST_MARKER = Regex("""(?m)^\s*[-*+] (\[[ xX]\] ?)?""")

    /** True when a body has no text besides empty list or checkbox markers. */
    fun isEffectivelyEmpty(body: String) = LIST_MARKER.replace(body, "").isBlank()

    private val TASK = Regex("""^(\s*)([-*+]) \[( |x|X)\] ?(.*)$""")

    fun isTask(line: String) = TASK.matches(line)

    fun taskText(line: String): String? = TASK.matchEntire(line)?.groupValues?.get(4)

    /** Ticks or unticks the task on `line` (0-based body line), like the desktop's `toggleTask`. */
    fun toggleTask(body: String, line: Int): String {
        val lines = body.split("\n").toMutableList()
        val l = lines.getOrNull(line) ?: return body
        if (!isTask(l)) return body
        lines[line] = if (l.contains("[ ]")) l.replaceFirst("[ ]", "[x]")
        else l.replaceFirst(Regex("""\[[xX]\]"""), "[ ]")
        return lines.joinToString("\n")
    }
}
