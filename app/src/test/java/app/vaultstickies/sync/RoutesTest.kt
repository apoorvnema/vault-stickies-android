package app.vaultstickies.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The computer when it's nearby, the server when away. */
class RoutesTest {
    private val paired = CloudSettings(enabled = true, peerAddrs = listOf("192.168.1.5:47321"), peerFingerprint = "ab")
    private val server = paired.copy(backend = "s3")
    private val both = server.copy(peerNearby = true)

    @Test
    fun oneWayOnly() {
        assertEquals(listOf(false), CloudSync.routes(server, onLan = true, computerDown = false))
        assertEquals(listOf(true), CloudSync.routes(paired.copy(backend = "peer"), onLan = false, computerDown = true))
        // Turned on but never paired: the server only.
        assertEquals(listOf(false), CloudSync.routes(both.copy(peerFingerprint = ""), onLan = true, computerDown = false))
    }

    @Test
    fun computerFirstThenServer() {
        assertTrue(both.dual && both.usesPeer)
        assertEquals(listOf(true, false), CloudSync.routes(both, onLan = true, computerDown = false))
        // Mobile data, or the computer didn't answer a moment ago: straight to the server.
        assertEquals(listOf(false), CloudSync.routes(both, onLan = false, computerDown = false))
        assertEquals(listOf(false), CloudSync.routes(both, onLan = true, computerDown = true))
        assertFalse(both.copy(enabled = false).usesPeer)
    }
}
