package app.vaultstickies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkTest {
    @Test
    fun bridgeLinks() {
        assertEquals(DeepLink.Board, DeepLink.parse("vaultstickies://board"))
        assertEquals(DeepLink.Show, DeepLink.parse("vaultstickies://show"))
        assertEquals(DeepLink.Show, DeepLink.parse("vaultstickies://show/"))
        assertEquals(DeepLink.New, DeepLink.parse("vaultstickies://new"))
        assertEquals(DeepLink.Open("My Note.md"), DeepLink.parse("vaultstickies://open?note=My%20Note.md"))
        assertEquals(DeepLink.Open("C++ & me.md"), DeepLink.parse("vaultstickies://open?note=C%2B%2B%20%26%20me.md"))
        assertEquals(DeepLink.Open("Ideas.md"), DeepLink.parse("vaultstickies://open?x=1&note=Ideas"))
        assertEquals(DeepLink.Open("Ünïcode ✓.md"), DeepLink.parse("vaultstickies://open?note=%C3%9Cn%C3%AFcode%20%E2%9C%93.md"))
        assertEquals(DeepLink.Board, DeepLink.parse("vaultstickies://open"))
        assertEquals(DeepLink.New, DeepLink.parse("VaultStickies://NEW"))
    }

    @Test
    fun pairingLinkIsKeptWhole() {
        val link = "vaultstickies://pair?n=LAPTOP&id=ab&fp=${"0".repeat(64)}&t=tok&a=192.168.1.5%3A47321"
        assertEquals(DeepLink.Pair(link), DeepLink.parse(link))
        // The engine reads it.
        val p = uniffi.vault_stickies_ffi.parsePairLink(link)
        assertEquals("LAPTOP", p.name)
        assertEquals(listOf("192.168.1.5:47321"), p.addrs)
    }

    @Test
    fun otherLinksAreIgnored() {
        assertNull(DeepLink.parse("https://example.com"))
        assertNull(DeepLink.parse("vaultstickies://unknown"))
    }
}
