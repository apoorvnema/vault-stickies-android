package app.vaultstickies.data

import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToLong

/**
 * How the last sync went. Either `.stickies-sync.json`, written by the Vault
 * Stickies Bridge Obsidian plugin after every Remotely Save run, or ([app])
 * the app's own sync with a server. Times are epoch milliseconds.
 */
data class SyncStatus(
    val vault: String?,
    val syncing: Boolean,
    val lastOk: Long?,
    val lastError: Long?,
    val updated: Long?,
    /** The app syncs by itself (no Obsidian involved). */
    val app: Boolean = false,
    /** The last error, or a note such as "Kept both versions…". */
    val message: String? = null,
) {
    companion object {
        const val FILE = ".stickies-sync.json"
        /** How long "Syncing…" shows after a tap with no news from the plugin. */
        const val ASK_WINDOW = 90_000L

        /** Reads the few flat fields we need; null if the text isn't the status file. */
        fun parse(text: String): SyncStatus? {
            if (!text.trimStart().startsWith("{")) return null
            fun raw(key: String) = Regex("\"" + key + "\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\s]+)").find(text)?.groupValues?.get(1)
            fun num(key: String) = raw(key)?.toDoubleOrNull()?.toLong()
            val vault = raw("vault")?.takeIf { it.startsWith("\"") }?.let { unescape(it.substring(1, it.length - 1)) }
            return SyncStatus(vault, raw("syncing") == "true", num("last_ok"), num("last_error"), num("updated"))
        }

        private fun unescape(s: String) = buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (val n = s[i + 1]) {
                        'n' -> append('\n'); 't' -> append('\t'); 'r' -> append('\r')
                        'u' -> if (i + 5 < s.length) { append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                        else -> append(n)
                    }
                    i += 2
                } else { append(c); i++ }
            }
        }

        /** The bridge plugin's link that runs Remotely Save in [vault], then comes back here (`back=1`). */
        fun syncLink(vault: String): String {
            val enc = vault.toByteArray(Charsets.UTF_8).joinToString("") { b ->
                val c = (b.toInt() and 0xFF).toChar()
                if (c.isLetterOrDigit() && c.code < 128 || c in "-_.~") c.toString() else "%%%02X".format(b.toInt() and 0xFF)
            }
            return "obsidian://vault-stickies?vault=$enc&run=sync&back=1"
        }

        /** "just now", "N min ago", "N h ago" or "on <date>", as on the desktop. */
        fun ago(ms: Long, now: Long, date: (Long) -> String = { DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it)) }): String {
            val s = ((now - ms) / 1000.0).roundToLong()
            if (s < 45) return "just now"
            val m = (s / 60.0).roundToLong()
            if (m < 60) return "$m min ago"
            val h = (m / 60.0).roundToLong()
            if (h < 24) return "$h h ago"
            return "on ${date(ms)}"
        }
    }

    /** True while the tap at [asked] (0 = none) still waits for a newer result. */
    fun waiting(asked: Long, now: Long): Boolean {
        if (asked == 0L) return false
        val fresh = { t: Long? -> t != null && t > asked }
        return !(fresh(lastOk) || fresh(lastError) || now - asked > ASK_WINDOW)
    }

    fun running(now: Long) = syncing && now - (updated ?: 0L) < 5 * 60_000L

    fun failed() = lastError != null && (lastOk == null || lastError > lastOk)

    fun text(now: Long, asked: Long = 0L, date: (Long) -> String = { DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it)) }): String = when {
        running(now) || waiting(asked, now) -> "Syncing…"
        failed() -> "Sync failed ${ago(lastError!!, now, date)}"
        lastOk != null -> "Synced ${ago(lastOk, now, date)}"
        else -> "Sync"
    }
}
