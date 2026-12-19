package app.vaultstickies.sync

import app.vaultstickies.data.SyncStatus
import app.vaultstickies.data.Vault
import kotlinx.coroutines.delay

/**
 * Takes turns with Obsidian when it syncs the same folder on this phone
 * (Remotely Sync or Remotely Save, through the Vault Stickies Bridge plugin),
 * so the two never sync at once and make needless conflict copies.
 *
 * The bridge writes `.stickies-sync.json` with `syncing` while Obsidian
 * syncs; the app writes `.stickies-app-sync.json` while it syncs. Each waits
 * while the other's flag is up. If both start at the same moment the app
 * gives way. A flag not refreshed for 3 minutes is from a run that died.
 * Same rules as the desktop app (sync-core's `turns` module).
 */
object ObsidianTurns {
    const val APP_FLAG = ".stickies-app-sync.json"
    const val STALE_MS = 3 * 60_000L

    data class AppFlag(
        val backend: String,
        val device: String,
        val syncing: Boolean = false,
        val updated: Long = 0,
        val lastOk: Long? = null,
        val lastError: Long? = null,
        val enabled: Boolean = true,
    ) {
        fun json(): String {
            fun str(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            return """{
  "app": "Vault Stickies",
  "enabled": $enabled,
  "backend": ${str(backend)},
  "device": ${str(device)},
  "syncing": $syncing,
  "updated": $updated,
  "last_ok": ${lastOk ?: "null"},
  "last_error": ${lastError ?: "null"}
}"""
        }
    }

    /** True while the bridge's flag says Obsidian is syncing. */
    fun obsidianSyncing(bridgeFlag: String?, now: Long): Boolean {
        val s = bridgeFlag?.let { SyncStatus.parse(it) } ?: return false
        val u = s.updated ?: return false
        return s.syncing && now - u < STALE_MS && u <= now + 60_000
    }

    fun obsidianSyncing(vault: Vault, now: Long = System.currentTimeMillis()) =
        obsidianSyncing(vault.readFlag(SyncStatus.FILE), now)

    /**
     * Waits until Obsidian isn't syncing, then raises the app's flag. False
     * when Obsidian was still syncing after [maxWaitMs]: skip this run.
     */
    suspend fun take(vault: Vault, flag: AppFlag, pollMs: Long = 2_000, maxWaitMs: Long = 90_000): Boolean {
        val start = System.currentTimeMillis()
        fun late() = System.currentTimeMillis() - start >= maxWaitMs
        while (true) {
            while (obsidianSyncing(vault)) {
                if (late()) return false
                delay(pollMs)
            }
            vault.writeFlag(APP_FLAG, flag.copy(syncing = true, updated = System.currentTimeMillis()).json())
            if (!obsidianSyncing(vault)) return true
            // Both started at once: the app gives way.
            vault.writeFlag(APP_FLAG, flag.copy(syncing = false, updated = System.currentTimeMillis()).json())
            if (late()) return false
            delay(pollMs)
        }
    }

    fun end(vault: Vault, flag: AppFlag) =
        vault.writeFlag(APP_FLAG, flag.copy(syncing = false, updated = System.currentTimeMillis()).json())

    /** Built-in sync was turned off: Obsidian no longer needs to wait for the app. */
    fun clear(vault: Vault) = vault.deleteFlag(APP_FLAG)
}
