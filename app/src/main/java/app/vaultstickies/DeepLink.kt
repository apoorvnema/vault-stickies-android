package app.vaultstickies

import java.net.URLDecoder

/**
 * `vaultstickies://` links, as sent by the Vault Stickies Bridge Obsidian plugin:
 * - `vaultstickies://board`: the note list
 * - `vaultstickies://show`: the floating stickies that were open
 * - `vaultstickies://new`: a new sticky
 * - `vaultstickies://open?note=My%20Note.md`: that note as a sticky
 * - `vaultstickies://pair?...`: pair with a computer (the desktop app's QR code)
 * Like the desktop app, notes open as floating stickies when Android allows it,
 * and in the app's editor otherwise.
 */
sealed interface DeepLink {
    data object Board : DeepLink
    data object Show : DeepLink
    data object New : DeepLink
    data class Open(val note: String) : DeepLink
    /** The whole link, read by the sync engine. */
    data class Pair(val link: String) : DeepLink

    companion object {
        const val SCHEME = "vaultstickies"

        fun parse(link: String): DeepLink? {
            val s = link.trim()
            if (!s.startsWith("$SCHEME:", ignoreCase = true)) return null
            val rest = s.substring(SCHEME.length + 1).removePrefix("//")
            val host = rest.takeWhile { it !in "/?#" }.lowercase()
            val query = rest.substringAfter('?', "").substringBefore('#')
            val params = query.split('&').filter { it.isNotEmpty() }.associate {
                val k = it.substringBefore('=')
                val v = it.substringAfter('=', "")
                decode(k) to decode(v)
            }
            return when (host) {
                "board", "" -> Board
                "show" -> Show
                "pair" -> Pair(s)
                "new" -> New
                "open" -> {
                    val n = params["note"]?.trim().orEmpty().substringAfterLast('/')
                    if (n.isEmpty()) Board else Open(if (n.endsWith(".md", ignoreCase = true)) n else "$n.md")
                }
                else -> null
            }
        }

        private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}
