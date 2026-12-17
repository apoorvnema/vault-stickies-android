package app.vaultstickies.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTest {
    private fun preview(s: String, cursor: Int?) = LivePreview(Color.Black, Color.Gray, cursor).filter(AnnotatedString(s))

    @Test
    fun markersAreHiddenAwayFromTheCursor() {
        val t = preview("a **bold** and ~~gone~~ ==hl== [[Hub|Alias]] [site](https://x.io) *it*", null)
        assertEquals("a bold and gone hl Alias site it", t.text.text)
        // Offsets map both ways and stay in range.
        val s = "a **bold** b"
        val m = preview(s, null)
        assertEquals("a bold b", m.text.text)
        assertEquals(2, m.offsetMapping.originalToTransformed(2))
        assertEquals(2, m.offsetMapping.originalToTransformed(4)) // inside the hidden "**"
        assertEquals(6, m.offsetMapping.originalToTransformed(10))
        for (o in 0..s.length) {
            val tt = m.offsetMapping.originalToTransformed(o)
            assertTrue(tt in 0..m.text.length)
        }
        for (tt in 0..m.text.length) assertTrue(m.offsetMapping.transformedToOriginal(tt) in 0..s.length)
    }

    @Test
    fun markersShowAtTheCursor() {
        assertEquals("a **bold** b", preview("a **bold** b", 5).text.text)
        assertEquals("a bold b", preview("a **bold** b", 11).text.text)
    }

    private fun type(st: EditorState, i: Int, text: String) = st.onChange(i, TextFieldValue(text, TextRange(text.length)))

    @Test
    fun roundTripKeepsLinesUnchanged() {
        val body = "# Title\n- [ ] milk\n  - [x] eggs\n* star bullet\n---\nhttps://example.com\n[Site](https://x.io)\nplain **b**"
        val st = EditorState()
        st.load(body)
        assertEquals(body, st.body())
        assertEquals(Kind.HEADING, st.lines[0].kind)
        assertEquals(Kind.RULE, st.lines[4].kind)
        assertEquals(Kind.LINK, st.lines[5].kind)
        assertEquals(Kind.TEXT, st.lines.last().kind) // a text line after the link card
    }

    @Test
    fun blockShortcuts() {
        val st = EditorState()
        st.load("")
        type(st, 0, "[] ")
        assertEquals(Kind.TASK, st.lines[0].kind)
        assertEquals("", st.lines[0].text)
        type(st, 0, "milk")
        assertEquals("- [ ] milk", st.body())

        st.load("")
        type(st, 0, "## ")
        assertEquals(Kind.HEADING, st.lines[0].kind)
        type(st, 0, "Plan")
        assertEquals("## Plan", st.body())

        st.load("")
        type(st, 0, "- ")
        assertEquals(Kind.BULLET, st.lines[0].kind)

        st.load("")
        type(st, 0, "---")
        assertEquals(Kind.RULE, st.lines[0].kind)
        assertEquals("---", st.body())
    }

    @Test
    fun enterContinuesAndEndsLists() {
        val st = EditorState()
        st.load("- [ ] milk")
        st.onChange(0, TextFieldValue("- [ ] milk".removePrefix("- [ ] ") + "\n", TextRange(5)))
        assertEquals(Kind.TASK, st.lines[1].kind)
        assertEquals("- [ ] milk\n- [ ] ", st.lines.joinToString("\n") { it.markdown() })
        // Enter on the empty item ends the list.
        st.onChange(1, TextFieldValue("\n", TextRange(1)))
        assertEquals(Kind.TEXT, st.lines[1].kind)
        assertEquals("- [ ] milk", st.body())
    }

    @Test
    fun backspaceDropsMarkerThenJoins() {
        val st = EditorState()
        st.load("one\n- [ ] two")
        assertTrue(st.backspaceAtStart(1))
        assertEquals("one\ntwo", st.body())
        assertTrue(st.backspaceAtStart(1))
        assertEquals("onetwo", st.body())
        assertFalse(st.backspaceAtStart(0))
    }

    @Test
    fun slashMenuAndMarks() {
        val st = EditorState()
        st.load("")
        st.focused = st.lines[0].key
        type(st, 0, "/che")
        assertEquals(listOf(SlashItem.TASK), st.slashItems())
        st.applySlash(SlashItem.TASK)
        assertEquals(Kind.TASK, st.lines[0].kind)
        type(st, 0, "word")
        st.lines[0].value = TextFieldValue("word", TextRange(0, 4))
        st.toggleMark("**")
        assertEquals("- [ ] **word**", st.body())
        st.toggleMark("**")
        assertEquals("- [ ] word", st.body())
        st.indent(2)
        assertEquals("  - [ ] word", st.body())
    }

    @Test
    fun pastedLinkBecomesCard() {
        val st = EditorState()
        st.load("")
        st.onChange(0, TextFieldValue("https://example.com/page", TextRange(24)))
        assertEquals(Kind.LINK, st.lines[0].kind)
        assertEquals("https://example.com/page", st.body())
    }
}
