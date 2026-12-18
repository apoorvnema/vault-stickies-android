package app.vaultstickies.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStatusTest {
    private val now = 1_766_050_000_000L
    private val date: (Long) -> String = { "DATE" }
    private fun st(syncing: Boolean = false, ok: Long? = null, err: Long? = null, updated: Long? = now) =
        SyncStatus("Vault", syncing, ok, err, updated)

    @Test fun parsesPluginFile() {
        val s = SyncStatus.parse("""{"vault":"My \"Vault\"","device":"phone","syncing":false,"last_ok":1766050000000,"last_error":null,"updated":1766050000000}""")!!
        assertEquals("My \"Vault\"", s.vault)
        assertFalse(s.syncing)
        assertEquals(1766050000000L, s.lastOk)
        assertNull(s.lastError)
        assertEquals(1766050000000L, s.updated)
    }

    @Test fun parsesPrettyAndMissingFields() {
        val s = SyncStatus.parse("{\n  \"vault\": \"V\",\n  \"syncing\": true\n}")!!
        assertTrue(s.syncing); assertNull(s.lastOk); assertNull(s.updated)
        assertNull(SyncStatus.parse("not json"))
    }

    @Test fun agoSteps() {
        assertEquals("just now", SyncStatus.ago(now - 44_000, now, date))
        assertEquals("1 min ago", SyncStatus.ago(now - 46_000, now, date))
        assertEquals("59 min ago", SyncStatus.ago(now - 59 * 60_000L, now, date))
        assertEquals("1 h ago", SyncStatus.ago(now - 60 * 60_000L, now, date))
        assertEquals("23 h ago", SyncStatus.ago(now - 23 * 3_600_000L, now, date))
        assertEquals("on DATE", SyncStatus.ago(now - 24 * 3_600_000L, now, date))
    }

    @Test fun textRules() {
        assertEquals("Synced 5 min ago", st(ok = now - 5 * 60_000L).text(now, date = date))
        assertEquals("Sync failed just now", st(ok = now - 600_000, err = now - 1_000).text(now, date = date))
        assertEquals("Sync failed 2 min ago", st(err = now - 120_000).text(now, date = date))
        assertEquals("Synced just now", st(ok = now, err = now - 600_000).text(now, date = date))
        assertEquals("Sync", st().text(now, date = date))
        // Plugin says syncing: only while its report is fresh.
        assertEquals("Syncing…", st(syncing = true, ok = now - 600_000, updated = now - 60_000).text(now, date = date))
        assertEquals("Synced 10 min ago", st(syncing = true, ok = now - 600_000, updated = now - 6 * 60_000L).text(now, date = date))
    }

    @Test fun tapShowsSyncingUntilNewsOrTimeout() {
        val asked = now - 10_000
        assertEquals("Syncing…", st(ok = now - 600_000).text(now, asked, date))
        assertEquals("Synced just now", st(ok = now - 1_000).text(now, asked, date))
        assertEquals("Sync failed just now", st(ok = now - 600_000, err = now - 1_000).text(now, asked, date))
        assertEquals("Synced 12 min ago", st(ok = now - 720_000).text(now, now - 91_000, date))
    }

    @Test fun syncLinkEncodesVault() {
        assertEquals("obsidian://vault-stickies?vault=My%20Vault%C3%A9&run=sync&back=1", SyncStatus.syncLink("My Vaulté"))
        assertEquals("obsidian://vault-stickies?vault=Vault&run=sync&back=1", SyncStatus.syncLink("Vault"))
    }
}
