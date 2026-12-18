package app.vaultstickies.data

import app.vaultstickies.note.NoteFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The note operations, run over the app-storage backend in a temp folder. */
class VaultFileStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun vault(dir: File) = Vault.forTesting(FileStore(dir))

    @Test
    fun createSaveToggleTrashRestore() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)

        val id = v.create("green", "Groceries\n- [ ] milk\n- [ ] eggs")
        assertEquals("Groceries.md", id)
        assertEquals("Groceries 2.md", v.create("yellow", "Groceries"))

        val text = File(dir, id).readText()
        assertTrue(text.startsWith("---\ncolor: green\ncssclasses: [sticky, sticky-green]\ncreated: "))
        assertTrue(text.contains("tags: [sticky]\n---\n\nGroceries\n- [ ] milk"))

        assertTrue(v.toggleTask(id, 2, "eggs"))
        assertTrue(File(dir, id).readText().contains("- [x] eggs"))
        // A stale line number still finds the task by its text.
        assertTrue(v.toggleTask(id, 1, "eggs"))
        assertTrue(File(dir, id).readText().contains("- [ ] milk\n- [ ] eggs"))
        assertFalse(v.toggleTask(id, 0, "nope"))

        v.setPinned(id, true)
        val list = v.list()
        assertEquals(id, list.first().id)
        assertTrue(list.first().pinned)

        v.delete(id)
        assertFalse(File(dir, id).exists())
        assertTrue(File(dir, ".trash/$id").exists())
        assertEquals(listOf(id), v.listTrash().map { it.id })
        assertEquals(id, v.restore(id))
        assertTrue(File(dir, id).exists())
        assertTrue(v.listTrash().isEmpty())
    }

    @Test
    fun savingAnExistingNoteKeepsItsExtras() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val src = "---\ncolor: blue\naliases:\n  - X\nupdated: 2026-01-01 10:00\n---\n\nHello\n\n" +
            "%% auto-links:start %%\n**Topics:** [[Hubs/A|A]]\n%% auto-links:end %%\n"
        File(dir, "Hello.md").writeText(src)
        val v = vault(dir)

        // Saving the same text and color changes nothing on disk.
        v.save("Hello.md", "Hello", null)
        assertEquals(src, File(dir, "Hello.md").readText())

        v.save("Hello.md", "Hello again", "pink")
        val out = File(dir, "Hello.md").readText()
        assertTrue(out.contains("aliases:\n  - X\n"))
        assertTrue(out.contains("color: pink\n"))
        assertTrue(out.endsWith("Hello again\n\n%% auto-links:start %%\n**Topics:** [[Hubs/A|A]]\n%% auto-links:end %%\n"))
    }

    @Test
    fun placeholderNamesAreReplacedOnFinalize() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        File(dir, "Sticky 2026-12-17 101010.md").writeText(NoteFormat.compose(NoteFormat.newNote("yellow", "")))
        val v = vault(dir)
        assertEquals("Call mom.md", v.save("Sticky 2026-12-17 101010.md", "Call mom", null, finalize = true))
        assertTrue(File(dir, "Call mom.md").exists())
    }

    @Test
    fun emptyNotesAreDiscardedNotTrashed() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)
        val id = v.create("yellow", "- [ ] ")
        v.delete(id, discardIfEmpty = true)
        assertFalse(File(dir, id).exists())
        assertFalse(File(dir, ".trash/$id").exists())
    }

    @Test
    fun boardOrderLikeDesktop() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)
        val a = v.create("yellow", "A"); val b = v.create("yellow", "B"); val c = v.create("yellow", "C")
        File(dir, a).setLastModified(1_000_000L); File(dir, b).setLastModified(2_000_000L); File(dir, c).setLastModified(3_000_000L)
        // Unordered notes: newest first.
        assertEquals(listOf(c, b, a), v.list().map { it.id })
        // A dragged order is kept.
        v.saveOrder(listOf(a, c, b))
        assertEquals(listOf(a, c, b), v.list().map { it.id })
        // A new note goes first.
        val d = v.create("yellow", "D")
        assertEquals(listOf(d, a, c, b), v.list().map { it.id })
        // Editing a note moves it to the top; a color change alone does not.
        v.save(b, "B edited", null)
        v.save(c, "C", "green")
        assertEquals(b, v.list().first().id)
        assertEquals(listOf(a, c), v.order)
        // Deleting forgets it.
        v.delete(a)
        assertEquals(listOf(c), v.order)
    }

    @Test
    fun readsSyncReportAndSkipsItAsANote() = runBlocking {
        val dir = tmp.newFolder("sync")
        val v = vault(dir)
        assertEquals(null, v.syncStatus())
        File(dir, SyncStatus.FILE).writeText("""{"vault":"Vault","syncing":false,"last_ok":5,"last_error":null,"updated":5}""")
        assertEquals(5L, v.syncStatus()?.lastOk)
        assertTrue(v.list().isEmpty())
    }
}
