package app.vaultstickies.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NoteCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 100_000L
    private val read = mutableListOf<String>()
    private val file by lazy { File(tmp.root, "notes.cache") }

    private fun entry(name: String, modified: Long, size: Long = 5) = Store.Entry("ref/$name", name, false, modified, size)

    private fun list(c: NoteCache, vararg e: Store.Entry) = c.notes(e.toList()) {
        read += it.name
        Note(it.name, "t", "body é ${it.modified}", "blue", "", it.modified, true)
    }

    private fun reads() = read.toList().also { read.clear() }

    @Test
    fun readsOnlyChangedNotes() {
        val c = NoteCache(null) { now }
        val first = list(c, entry("a", 1000), entry("b", 2000))
        assertEquals(listOf("a", "b"), reads())
        assertEquals(first, list(c, entry("a", 1000), entry("b", 2000)))
        assertEquals(emptyList<String>(), reads())
        assertEquals("body é 3000", list(c, entry("b", 2000), entry("a", 3000))[1].body)
        assertEquals(listOf("a"), reads())
        list(c, entry("a", 3000), entry("b", 2000, size = 6))
        assertEquals(listOf("b"), reads())
    }

    @Test
    fun readsJustChangedNotesAgain() {
        val c = NoteCache(null) { now }
        // Ticking a box twice within the file system's time step changes neither time nor size.
        list(c, entry("a", now - 500))
        list(c, entry("a", now - 500))
        assertEquals(listOf("a", "a"), reads())
        // Some folders don't tell when a file changed.
        list(c, entry("b", 0)); list(c, entry("b", 0))
        assertEquals(listOf("b", "b"), reads())
    }

    @Test
    fun survivesANewProcess() {
        val first = list(NoteCache(file) { now }, entry("a", 1000), entry("b", 2000))
        reads()
        assertEquals(first, list(NoteCache(file) { now }, entry("a", 1000), entry("b", 2000)))
        assertEquals(emptyList<String>(), reads())
    }

    @Test
    fun startsOverWhenTheFileIsDamaged() {
        list(NoteCache(file) { now }, entry("a", 1000))
        file.writeBytes(file.readBytes().copyOf(20))
        reads()
        assertEquals(1, list(NoteCache(file) { now }, entry("a", 1000)).size)
        assertEquals(listOf("a"), reads())
    }
}
