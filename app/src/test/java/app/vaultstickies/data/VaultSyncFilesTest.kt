package app.vaultstickies.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The calls the sync engine makes on the notes folder. */
class VaultSyncFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun writeListStatReadTrash() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = Vault.forTesting(FileStore(dir))
        val bytes = "---\ncolor: blue\n---\n\nHéllo".toByteArray()

        val f = v.syncWrite("Hello.md", bytes)
        assertEquals("Hello.md", f.name)
        assertEquals(bytes.size.toLong(), f.size)
        assertEquals(File(dir, "Hello.md").lastModified(), f.mtime)
        assertEquals(f, v.syncStat("Hello.md"))
        assertArrayEquals(bytes, v.syncRead("Hello.md"))
        // Replacing keeps one file.
        v.syncWrite("Hello.md", "two".toByteArray())
        assertEquals(listOf("Hello.md"), v.syncList().map { it.name })
        assertEquals("two", File(dir, "Hello.md").readText())

        // Hidden files and non-notes stay on this device.
        File(dir, ".stickies-app-sync.json").writeText("{}")
        File(dir, ".stickies.json").writeText("{}")
        File(dir, "image.png").writeText("x")
        assertEquals(listOf("Hello.md"), v.syncList().map { it.name })

        // Folders aren't listed; .trash is where trashed notes go.
        v.create("yellow", "Other")
        v.syncTrash("Hello.md")
        assertNull(v.syncStat("Hello.md"))
        assertEquals("two", File(dir, ".trash/Hello.md").readText())
        assertEquals(listOf("Other.md"), v.syncList().map { it.name })
        // A second trashed note with the same name gets its own file.
        v.syncWrite("Hello.md", "three".toByteArray())
        v.syncTrash("Hello.md")
        assertTrue(File(dir, ".trash").list()!!.toSet().containsAll(setOf("Hello.md", "Hello 2.md")))
        assertEquals(2, v.listTrash().size)
        // Trashing what's gone is fine.
        v.syncTrash("Nope.md")
    }
}
