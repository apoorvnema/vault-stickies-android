package app.vaultstickies.sync

import app.vaultstickies.data.FileStore
import app.vaultstickies.data.Vault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.vault_stickies_ffi.RemoteSettings
import uniffi.vault_stickies_ffi.SyncException
import uniffi.vault_stickies_ffi.SyncOptions
import uniffi.vault_stickies_ffi.importRemotelySyncLink
import uniffi.vault_stickies_ffi.remoteHasChanges
import uniffi.vault_stickies_ffi.standalonePlace
import uniffi.vault_stickies_ffi.syncFolder
import java.io.File
import java.util.UUID

/**
 * The Rust engine through the generated bindings and JNA, built for this
 * machine. The two-device test runs against a WebDAV server when
 * VS_WEBDAV_URL is set (for example WsgiDAV with anonymous access).
 */
class NativeSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun webdav(url: String, dir: String) = RemoteSettings(
        backend = "webdav", webdavUrl = url, webdavUser = "", webdavPassword = "", webdavDir = dir,
        s3Endpoint = "", s3Region = "", s3Bucket = "", s3KeyId = "", s3Secret = "", s3PathStyle = false,
        peerAddrs = "", peerFingerprint = "", peerToken = "",
    )

    private fun opts(device: String, local: String) = SyncOptions("Sticky", "", device, local, "")

    @Test
    fun readsARemotelySyncLink() {
        val data = """{"serviceType":"webdav","webdav":{"address":"https://dav.example.com/files","username":"me","password":"pw","authType":"basic","remoteBaseDir":""},"password":"secret"}"""
        val link = "obsidian://remotely-sync?func=settings&vault=My%20Vault&data=" + java.net.URLEncoder.encode(data, "UTF-8").replace("+", "%20")
        val i = importRemotelySyncLink(link)
        assertEquals("webdav", i.remote.backend)
        assertEquals("https://dav.example.com/files", i.remote.webdavUrl)
        assertEquals("pw", i.remote.webdavPassword)
        assertEquals("My Vault", i.remote.webdavDir)
        assertEquals("secret", i.e2ePassword)
        assertEquals(listOf("Vault Stickies", "Sticky"), standalonePlace())
        try { importRemotelySyncLink("https://example.com"); fail() } catch (e: SyncException.Settings) { assertTrue(e.text.isNotEmpty()) }
    }

    @Test
    fun noServerIsOffline() {
        val v = Vault.forTesting(FileStore(tmp.newFolder("Sticky")))
        val state = File(tmp.root, "state.json").path
        try {
            syncFolder(VaultFolder(v), webdav("http://127.0.0.1:9/", "V"), opts("Phone", "a"), state)
            fail("synced without a server")
        } catch (e: SyncException.Offline) {
            assertTrue(e.text.isNotEmpty())
        }
    }

    @Test
    fun twoPhonesShareNotesThroughWebdav() = runBlocking {
        val url = System.getenv("VS_WEBDAV_URL")
        assumeTrue("VS_WEBDAV_URL not set", !url.isNullOrEmpty())
        val remote = webdav(url!!, "jvm-" + UUID.randomUUID())

        val dirA = tmp.newFolder("A", "Sticky"); val a = Vault.forTesting(FileStore(dirA))
        val dirB = tmp.newFolder("B", "Sticky"); val b = Vault.forTesting(FileStore(dirB))
        val stateA = File(tmp.root, "a.json").path; val stateB = File(tmp.root, "b.json").path
        fun syncA() = syncFolder(VaultFolder(a), remote, opts("Phone A", "a"), stateA)
        fun syncB() = syncFolder(VaultFolder(b), remote, opts("Phone B", "b"), stateB)

        val id = a.create("green", "Groceries\n- [ ] milk")
        assertEquals(listOf(id), syncA().uploaded)
        assertTrue(remoteHasChanges(remote, opts("Phone B", "b"), stateB))
        val r = syncB()
        assertEquals(listOf(id), r.downloaded)
        assertTrue(r.changedLocal)
        assertEquals("Groceries\n- [ ] milk", b.read(id)!!.body.trimEnd())
        assertFalse(remoteHasChanges(remote, opts("Phone B", "b"), stateB))

        // Edits on both phones to different lines merge.
        a.save(id, "Groceries\n- [ ] milk\n- [ ] eggs", null)
        syncA()
        b.save(id, "Shopping\n- [ ] milk", null)
        assertEquals(listOf(id), syncB().merged)
        syncA()
        assertEquals("Shopping\n- [ ] milk\n- [ ] eggs", a.read(id)!!.body.trimEnd())

        // A delete on one phone moves the note to the other's trash.
        a.delete(id)
        assertEquals(listOf(id), syncA().deletedRemote)
        assertEquals(listOf(id), syncB().trashed)
        assertTrue(b.list().isEmpty())
        assertEquals(1, b.listTrash().size)
    }
}
