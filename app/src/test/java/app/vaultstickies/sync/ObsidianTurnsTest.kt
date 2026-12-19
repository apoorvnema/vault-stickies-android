package app.vaultstickies.sync

import app.vaultstickies.data.FileStore
import app.vaultstickies.data.SyncStatus
import app.vaultstickies.data.Vault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The app and Obsidian take turns syncing the same folder. */
class ObsidianTurnsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun bridge(dir: File, syncing: Boolean, updated: Long = System.currentTimeMillis()) =
        File(dir, SyncStatus.FILE).writeText("""{"vault":"V","device":"phone","syncing":$syncing,"last_ok":null,"updated":$updated}""")

    private fun appFlag(dir: File) = File(dir, ObsidianTurns.APP_FLAG).readText()

    @Test
    fun readsTheBridgeFlag() {
        val now = System.currentTimeMillis()
        assertFalse(ObsidianTurns.obsidianSyncing(null, now))
        assertFalse(ObsidianTurns.obsidianSyncing("""{"syncing":false,"updated":$now}""", now))
        assertTrue(ObsidianTurns.obsidianSyncing("""{"syncing":true,"updated":$now}""", now))
        // Left over from a run that died.
        assertFalse(ObsidianTurns.obsidianSyncing("""{"syncing":true,"updated":${now - ObsidianTurns.STALE_MS - 1}}""", now))
        assertFalse(ObsidianTurns.obsidianSyncing("garbage", now))
    }

    @Test
    fun goesWhenObsidianIsIdleAndWritesItsFlag() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = Vault.forTesting(FileStore(dir))
        val flag = ObsidianTurns.AppFlag(backend = "s3", device = "Pixel \"9\"")
        assertTrue(ObsidianTurns.take(v, flag, pollMs = 10, maxWaitMs = 200))
        assertTrue(appFlag(dir).contains("\"syncing\": true"))
        ObsidianTurns.end(v, flag.copy(lastOk = 5))
        val text = appFlag(dir)
        assertTrue(text.contains("\"syncing\": false") && text.contains("\"last_ok\": 5") && text.contains("\"enabled\": true"))
        assertTrue(text.contains("\"device\": \"Pixel \\\"9\\\"\""))
        // The note list doesn't show flag files.
        assertEquals(emptyList<String>(), v.list().map { it.id })
        ObsidianTurns.clear(v)
        assertFalse(File(dir, ObsidianTurns.APP_FLAG).exists())
    }

    @Test
    fun waitsWhileObsidianSyncs() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = Vault.forTesting(FileStore(dir))
        val flag = ObsidianTurns.AppFlag(backend = "webdav", device = "P")
        bridge(dir, syncing = true)
        assertFalse("gives up after maxWait", ObsidianTurns.take(v, flag, pollMs = 10, maxWaitMs = 150))
        assertFalse(File(dir, ObsidianTurns.APP_FLAG).exists())

        val t = Thread { Thread.sleep(150); bridge(dir, syncing = false) }.also { it.start() }
        val start = System.currentTimeMillis()
        assertTrue(ObsidianTurns.take(v, flag, pollMs = 10, maxWaitMs = 5_000))
        assertTrue(System.currentTimeMillis() - start >= 140)
        t.join()
    }
}
