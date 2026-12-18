package app.vaultstickies.sync

import app.vaultstickies.data.Vault
import uniffi.vault_stickies_ffi.LocalFile
import uniffi.vault_stickies_ffi.NoteFolder
import uniffi.vault_stickies_ffi.SyncException

/** The notes folder handed to the Rust sync engine; writes share the app's write lock. */
class VaultFolder(private val vault: Vault) : NoteFolder {
    private fun Vault.SyncFile.ffi() = LocalFile(name, size.toULong(), mtime)

    private inline fun <R> guard(block: () -> R): R =
        try { block() } catch (e: SyncException) { throw e } catch (e: Exception) {
            throw SyncException.Failed(e.message ?: e.javaClass.simpleName)
        }

    override fun list(): List<LocalFile> = guard { vault.syncList().map { it.ffi() } }
    override fun read(name: String): ByteArray = guard { vault.syncRead(name) }
    override fun write(name: String, data: ByteArray): LocalFile = guard { vault.syncWrite(name, data).ffi() }
    override fun trash(name: String) = guard { vault.syncTrash(name) }
    override fun stat(name: String): LocalFile? = runCatching { vault.syncStat(name)?.ffi() }.getOrNull()
}
