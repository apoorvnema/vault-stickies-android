package app.vaultstickies.note

import app.vaultstickies.note.NoteFormat.AL_START
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoteFormatTest {

    private val autoLinks = "%% auto-links:start %%\n\n---\n**Topics:** [[Hubs/A|A]]\n%% auto-links:end %%"

    private val sample = "---\n" +
        "color: blue\n" +
        "cssclasses: [sticky, sticky-blue]\n" +
        "created: 2026-01-02 09:10\n" +
        "updated: 2026-01-02 09:10\n" +
        "aliases:\n" +
        "  - X\n" +
        "custom-key: keep me\n" +
        "tags: [sticky]\n" +
        "---\n\n" +
        "Hello\n- [ ] task\n\n" +
        autoLinks + "\n"

    @Test
    fun parseThenComposeIsUnchanged() {
        val p = NoteFormat.parse(sample)
        assertEquals("Hello\n- [ ] task", p.body)
        assertTrue(p.tail.startsWith(AL_START))
        assertEquals(sample, NoteFormat.compose(p))
    }

    @Test
    fun savingKeepsOtherFrontmatterAndAutoLinks() {
        // Same case as the desktop app's round_trip test.
        val p = NoteFormat.parse(sample)
        NoteFormat.applySave(p, "Changed", "pink", ts = "2026-12-17 10:00")
        val out = NoteFormat.compose(p)
        assertTrue(out.contains("color: pink\n"))
        assertTrue(out.contains("cssclasses: [sticky, sticky-pink]\n"))
        assertTrue(out.contains("created: 2026-01-02 09:10\n"))
        assertTrue(out.contains("updated: 2026-12-17 10:00\n"))
        assertTrue(out.contains("aliases:\n  - X\n"))
        assertTrue(out.contains("custom-key: keep me\n"))
        assertTrue(out.contains("Changed\n\n%% auto-links:start %%"))
        assertTrue(out.endsWith("%% auto-links:end %%\n"))
        // Key order is kept: unknown keys stay where they were.
        val fm = NoteFormat.parse(out).fm
        assertEquals(listOf("color", "cssclasses", "created", "updated", "aliases"), fm.take(5).map { it.substringBefore(':') })
        assertEquals(autoLinks, NoteFormat.parse(out).tail)
    }

    @Test
    fun pinningAddsAndRemovesOnlyThatKey() {
        val p = NoteFormat.parse(sample)
        NoteFormat.setPinned(p, true)
        assertTrue(NoteFormat.isPinned(p.fm))
        assertTrue(NoteFormat.compose(p).contains("tags: [sticky]\npinned: true\n---"))
        NoteFormat.setPinned(p, false)
        assertFalse(NoteFormat.isPinned(p.fm))
        assertEquals(sample, NoteFormat.compose(p))
    }

    @Test
    fun windowsLineEndingsAndNoFrontmatter() {
        val p = NoteFormat.parse("---\r\ncolor: green\r\n---\r\n\r\nHi\r\n")
        assertEquals(listOf("color: green"), p.fm)
        assertEquals("Hi", p.body)
        val q = NoteFormat.parse("just text\n")
        assertTrue(q.fm.isEmpty())
        assertEquals("just text", q.body)
        assertEquals("just text\n", NoteFormat.compose(q))
    }

    @Test
    fun newNoteMatchesDesktopLayout() {
        val p = NoteFormat.newNote("green", "- [ ] milk", ts = "2026-12-17 10:00")
        assertEquals(
            "---\ncolor: green\ncssclasses: [sticky, sticky-green]\ncreated: 2026-12-17 10:00\n" +
                "updated: 2026-12-17 10:00\ntags: [sticky]\n---\n\n- [ ] milk\n",
            NoteFormat.compose(p),
        )
        assertEquals("yellow", NoteFormat.colorOf(NoteFormat.newNote("nope", "").fm))
    }

    @Test
    fun titlesAndNames() {
        assertEquals("LHR", NoteFormat.titleOf("\n**LHR**\nmore", "x.md"))
        assertEquals("buy milk", NoteFormat.titleOf("- [ ] buy milk", "x.md"))
        assertEquals("Note", NoteFormat.titleOf("", "Note.md"))
        assertEquals("ab c", NoteFormat.safeName("a/b: c?"))
        assertEquals("a.md", NoteFormat.uniqueName(setOf(), "a"))
        assertEquals("a 3.md", NoteFormat.uniqueName(setOf("a.md", "a 2.md"), "a"))
    }

    @Test
    fun toggleTask() {
        val body = "Shop\n- [ ] milk\n  - [x] eggs\nplain"
        assertEquals("Shop\n- [x] milk\n  - [x] eggs\nplain", NoteFormat.toggleTask(body, 1))
        assertEquals("Shop\n- [ ] milk\n  - [ ] eggs\nplain", NoteFormat.toggleTask(body, 2))
        assertEquals(body, NoteFormat.toggleTask(body, 3))
        assertEquals(body, NoteFormat.toggleTask(body, 99))
    }

    /**
     * Optional check against real notes: set VAULT_STICKY_DIR to a folder of
     * sticky notes. Only counts are printed, never file names or contents.
     */
    @Test
    fun realNotesSurviveRoundTrip() {
        val dir = System.getenv("VAULT_STICKY_DIR")?.let(::File) ?: return
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }.orEmpty()
        var exact = 0
        for (f in files) {
            val src = f.readText()
            val p = NoteFormat.parse(src)
            val out = NoteFormat.compose(p)
            val again = NoteFormat.parse(out)
            assertEquals(p.fm, again.fm)
            assertEquals(p.body, again.body)
            assertEquals(p.tail, again.tail)
            assertEquals(out, NoteFormat.compose(again))
            // A no-change save must not alter anything but `updated`.
            val saved = NoteFormat.parse(src)
            NoteFormat.applySave(saved, saved.body, null, ts = "X")
            assertEquals(p.tail, saved.tail)
            for (line in p.fm) {
                val key = line.substringBefore(':')
                if (key !in setOf("updated", "color", "cssclasses") && line.contains(':')) {
                    assertTrue(saved.fm.contains(line))
                }
            }
            if (out == src.replace("\r\n", "\n")) exact++
        }
        println("Real notes checked: ${files.size}, unchanged byte-for-byte: $exact")
    }
}
