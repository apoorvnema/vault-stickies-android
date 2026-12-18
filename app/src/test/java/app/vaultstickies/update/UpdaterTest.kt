package app.vaultstickies.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun comparesNumberByNumber() {
        assertTrue(Updater.compare("v0.2.4", "0.2.3") > 0)
        assertTrue(Updater.compare("0.2.10", "0.2.9") > 0)
        assertTrue(Updater.compare("0.3", "0.2.9") > 0)
        assertTrue(Updater.compare("1.0.0", "0.9.9") > 0)
        assertTrue(Updater.compare("0.2.3", "0.2.4") < 0)
        assertEquals(0, Updater.compare("v0.2", "0.2.0"))
        assertEquals(0, Updater.compare("0.2.4-beta", "0.2.4"))
    }

    @Test fun picksReleaseApkNotDebug() {
        val a = listOf(
            Updater.Asset("vault-stickies-v0.2.1-debug.apk", "d", 1),
            Updater.Asset("notes.txt", "t", 1),
            Updater.Asset("vault-stickies-v0.2.4.apk", "r", 2),
        )
        assertEquals("r", Updater.pickApk(a)?.url)
        assertNull(Updater.pickApk(listOf(Updater.Asset("vault-stickies-v0.2.1-debug.apk", "d", 1))))
        assertNull(Updater.pickApk(emptyList()))
    }
}
