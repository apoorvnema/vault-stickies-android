package app.vaultstickies.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import app.vaultstickies.note.NoteFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class Note(
    /** The file name, e.g. `Groceries.md` (same id the desktop app uses). */
    val id: String,
    val title: String,
    val body: String,
    val color: String,
    val updated: String,
    val modified: Long,
    val pinned: Boolean,
)

/**
 * Reads and writes sticky notes, either in the app's own storage (works
 * without Obsidian) or in a folder the user picked through the Storage Access
 * Framework, such as an Obsidian vault's `Sticky` folder. The file format is
 * the same either way. Deleted notes go to `<folder>/.trash`, as on the desktop.
 */
class Vault private constructor(private val context: Context?, private val fixed: Store? = null) {

    companion object {
        private const val TRASH = ".trash"
        const val MARKER = ".stickies.json"
        private const val TRASH_DAYS = 30L
        private const val MODE_APP = "app"
        private const val MODE_SAF = "saf"

        @Volatile private var inst: Vault? = null
        private val writeLock = Mutex()

        fun get(c: Context): Vault = inst ?: synchronized(this) {
            inst ?: Vault(c.applicationContext).also { inst = it }
        }

        /** A vault over a given store, for tests. */
        internal fun forTesting(store: Store) = Vault(null, store)

        /** Called after the app changes a note (the cloud sync schedules itself here). */
        @Volatile var onLocalChange: ((Context) -> Unit)? = null

        /** The app's own sync status, when it syncs by itself; takes the place of the plugin's report. */
        @Volatile var cloudStatus: (() -> SyncStatus?)? = null
    }

    private val ctx: Context get() = context ?: error("No context")
    private val prefs by lazy { ctx.getSharedPreferences("vault", Context.MODE_PRIVATE) }
    private val resolver get() = ctx.contentResolver

    private val mode: String? get() = prefs.getString("mode", if (prefs.contains("tree")) MODE_SAF else null)
    private val tree: Uri? get() = prefs.getString("tree", null)?.let(Uri::parse)
    private val folderId: String? get() = prefs.getString("folder", null)

    /** What was read before, so a listing only opens files that changed. */
    private val cache by lazy { NoteCache(context?.let { File(it.filesDir, "notes.cache") }) }

    /** The app's own notes folder (`Android/data/<app>/files/Sticky`, or internal storage). */
    private val appDir: File get() = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Sticky")

    val usesAppStorage: Boolean get() = mode == MODE_APP

    /** Where notes are kept, for display. */
    val folderLabel: String
        get() = when (mode) {
            MODE_APP -> "App storage"
            MODE_SAF -> folderId?.substringAfter(':')?.ifEmpty { "/" } ?: ""
            else -> ""
        }

    /** True once a storage location was chosen (and, for a folder, access is still granted). */
    fun hasFolder(): Boolean = when (mode) {
        MODE_APP -> true
        MODE_SAF -> {
            val t = tree
            t != null && folderId != null && resolver.persistedUriPermissions.any { it.uri == t && it.isWritePermission }
        }
        else -> false
    }

    private fun store(): Store = fixed ?: when (mode) {
        MODE_APP -> FileStore(appDir)
        MODE_SAF -> SafStore(resolver, tree ?: error("No folder chosen"), folderId ?: error("No folder chosen"))
        else -> error("No storage chosen")
    }

    /** Keeps notes in the app's own storage. */
    suspend fun useAppStorage(): String = withContext(Dispatchers.IO) {
        appDir.mkdirs()
        prefs.edit().putString("mode", MODE_APP).apply()
        folderLabel
    }

    /**
     * Keeps access to the picked folder. When it is an Obsidian vault root that
     * has a `Sticky` folder, that folder is used.
     */
    suspend fun setFolder(picked: Uri): String = withContext(Dispatchers.IO) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        tree?.let { old -> if (old != picked) runCatching { resolver.releasePersistableUriPermission(old, flags) } }
        resolver.takePersistableUriPermission(picked, flags)
        val root = DocumentsContract.getTreeDocumentId(picked)
        val kids = SafStore(resolver, picked, root).children(root)
        val sticky = kids.firstOrNull { it.isDir && it.name == "Sticky" }
        val isVault = kids.any { it.isDir && it.name == ".obsidian" }
        val folder = if (isVault && sticky != null) sticky.ref else root
        prefs.edit().putString("mode", MODE_SAF).putString("tree", picked.toString()).putString("folder", folder).apply()
        ensureMarker()
        folderLabel
    }

    // ------------------------------------------------------------ helpers

    private fun notes(s: Store, dir: String) = s.children(dir).filter { !it.isDir && it.name.endsWith(".md") && !it.name.startsWith(".") }

    private fun find(s: Store, dir: String, name: String) = s.children(dir).firstOrNull { it.name == name && !it.isDir }

    private fun names(s: Store, dir: String) = s.children(dir).map { it.name }.toSet()

    private fun trashDir(s: Store, create: Boolean): String? {
        s.children(s.root).firstOrNull { it.isDir && it.name == TRASH }?.let { return it.ref }
        return if (create) s.createDir(s.root, TRASH) else null
    }

    private fun toNote(s: Store, e: Store.Entry): Note? = runCatching {
        val p = NoteFormat.parse(s.read(e.ref))
        Note(
            id = e.name,
            title = NoteFormat.titleOf(p.body, e.name),
            body = p.body,
            color = NoteFormat.colorOf(p.fm),
            updated = NoteFormat.fmGet(p.fm, "updated").orEmpty(),
            modified = e.modified,
            pinned = NoteFormat.isPinned(p.fm),
        )
    }.getOrNull()

    private suspend fun <R> io(block: (Store) -> R): R = withContext(Dispatchers.IO) { block(store()) }

    private suspend fun <R> write(block: (Store) -> R): R {
        val r = withContext(Dispatchers.IO) { writeLock.withLock { block(store()) } }
        context?.let { c -> onLocalChange?.invoke(c) }
        return r
    }

    // ------------------------------------------------------------ for the sync engine
    //
    // Blocking calls made from the sync thread, one write at a time with the
    // app's own edits. They don't report a local change: the sync made them.

    /** One file in the notes folder, as the sync engine sees it. */
    data class SyncFile(val name: String, val size: Long, val mtime: Long)

    private fun <R> locked(block: (Store) -> R): R = runBlocking { writeLock.withLock { block(store()) } }

    private fun Store.Entry.toSync() = SyncFile(name, size, modified)

    /** Top-level files (the engine keeps only notes). */
    /**
     * Notes only, like the desktop's list: hidden files (the board order, the
     * flags for taking turns with Obsidian) stay on this device. A flag that
     * changes on every sync would otherwise be uploaded every time and wake
     * the paired computer into another sync, forever.
     */
    fun syncList(): List<SyncFile> = store().let { s -> notes(s, s.root).map { it.toSync() } }

    fun syncStat(name: String): SyncFile? = store().let { s -> find(s, s.root, name)?.toSync() }

    fun syncRead(name: String): ByteArray = store().let { s ->
        s.readBytes((find(s, s.root, name) ?: error("$name is gone")).ref)
    }

    fun syncWrite(name: String, data: ByteArray): SyncFile = locked { s ->
        val ref = find(s, s.root, name)?.ref ?: s.createFile(s.root, name)
        s.writeBytes(ref, data)
        (find(s, s.root, name) ?: error("Could not write $name")).toSync()
    }

    /** Moves a note deleted on another device to `.trash`, as deleting it here does. */
    fun syncTrash(name: String): Unit = locked { s ->
        val e = find(s, s.root, name) ?: return@locked
        forget(name)
        val trash = trashDir(s, create = true) ?: error("Could not create .trash")
        val to = NoteFormat.uniqueName(names(s, trash), NoteFormat.stem(name))
        s.writeBytes(s.createFile(trash, to), s.readBytes(e.ref))
        s.delete(e.ref)
    }

    /**
     * Small flag files that stay on this device (dot-files never sync), used
     * to take turns with Obsidian syncing the same folder. Only a picked
     * folder can be in an Obsidian vault, so app storage has none.
     */
    private fun sharedWithObsidian() = fixed != null || (mode == MODE_SAF && hasFolder())

    fun readFlag(name: String): String? = if (!sharedWithObsidian()) null else runCatching {
        store().let { s -> find(s, s.root, name)?.let { s.read(it.ref) } }
    }.getOrNull()

    fun writeFlag(name: String, text: String) {
        if (!sharedWithObsidian()) return
        runCatching { locked { s -> s.write(find(s, s.root, name)?.ref ?: s.createFile(s.root, name), text) } }
    }

    fun deleteFlag(name: String) {
        if (!sharedWithObsidian()) return
        runCatching { locked { s -> find(s, s.root, name)?.let { s.delete(it.ref) } } }
    }

    /** Names this notes folder; a sync starts over when it changes. */
    val localId: String
        get() = when (mode) {
            MODE_APP -> "app:" + appDir.absolutePath
            MODE_SAF -> "saf:$tree|$folderId"
            else -> fixed?.root ?: ""
        }

    /**
     * Where this folder probably sits in an Obsidian vault, as (vault, path):
     * a picked `MyVault/Sticky` gives ("MyVault", "Sticky"). Null when it
     * can't be told, e.g. for app storage.
     */
    fun vaultPlace(): Pair<String, String>? {
        if (mode != MODE_SAF) return null
        val path = folderId?.substringAfter(':')?.trim('/') ?: return null
        val parts = path.split('/').filter { it.isNotEmpty() }
        return if (parts.size >= 2) parts[parts.size - 2] to parts.last() else null
    }

    // ------------------------------------------------------------ notes

    // ------------------------------------------------------------ board order

    private var memOrder: List<String> = emptyList()

    /**
     * The board's manual card order (file names), kept on this device like the
     * desktop app keeps it in its settings: it is not written into the notes.
     */
    var order: List<String>
        get() = if (context == null) memOrder
        else prefs.getString("order", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        private set(v) {
            if (context == null) memOrder = v else prefs.edit().putString("order", v.joinToString("\n")).apply()
        }

    /** Saves the board order after a drag. */
    fun saveOrder(ids: List<String>) { order = ids }

    private fun forget(id: String) { if (id in order) order = order - id }
    private fun renamed(id: String, nid: String) { if (id in order) order = order.map { if (it == id) nid else it } }

    /**
     * All notes in board order: notes placed by hand keep their place; the rest
     * (new or just edited) come first, newest first, like Keep and the desktop app.
     */
    suspend fun list(): List<Note> = io { s ->
        val o = order
        val pos = o.withIndex().associate { it.value to it.index }
        cache.notes(notes(s, s.root)) { toNote(s, it) }
            .sortedWith { a, b ->
                val x = pos[a.id]; val y = pos[b.id]
                when {
                    x != null && y != null -> x.compareTo(y)
                    x == null && y != null -> -1
                    x != null && y == null -> 1
                    else -> b.modified.compareTo(a.modified)
                }
            }
    }

    suspend fun read(id: String): Note? = io { s -> find(s, s.root, id)?.let { toNote(s, it) } }

    /** Creates a note named after its first line. Returns its id. */
    suspend fun create(color: String, body: String): String = write { s ->
        val title = NoteFormat.safeName(NoteFormat.titleOf(body, ""))
        val base = title.ifEmpty { NoteFormat.fallbackBaseName() }
        val id = NoteFormat.uniqueName(names(s, s.root), base)
        s.write(s.createFile(s.root, id), NoteFormat.compose(NoteFormat.newNote(color, body)))
        id
    }

    /**
     * Saves a note's body and color. With [finalize], a note that still has a
     * placeholder name (`Sticky 20…`) is renamed after its first line.
     * Returns the (possibly new) id.
     */
    suspend fun save(id: String, body: String, color: String?, finalize: Boolean = false): String = write { s ->
        val e = find(s, s.root, id)
        val ref = e?.ref ?: s.createFile(s.root, id)
        val p = if (e != null) NoteFormat.parse(s.read(ref)) else NoteFormat.Parsed(mutableListOf(), "", "")
        val unchanged = p.body.trimEnd() == body.trimEnd() && (color == null || color == NoteFormat.colorOf(p.fm))
        if (!unchanged || e == null) {
            // An edited note jumps back to the top of the board.
            if (p.body.trimEnd() != body.trimEnd()) forget(id)
            NoteFormat.applySave(p, body, color)
            s.write(ref, NoteFormat.compose(p))
        }
        if (finalize && id.startsWith(NoteFormat.PLACEHOLDER)) {
            val title = NoteFormat.safeName(NoteFormat.titleOf(p.body, ""))
            if (title.isNotEmpty()) {
                val nid = NoteFormat.uniqueName(names(s, s.root), title)
                if (s.rename(ref, nid)) { renamed(id, nid); return@write nid }
            }
        }
        id
    }

    suspend fun setPinned(id: String, pinned: Boolean) = write { s ->
        val e = find(s, s.root, id) ?: return@write
        val p = NoteFormat.parse(s.read(e.ref))
        s.write(e.ref, NoteFormat.compose(NoteFormat.setPinned(p, pinned)))
    }

    /**
     * Ticks or unticks a task. [expected] is the task's text as it was shown;
     * if the file changed meanwhile, the matching task line is found again,
     * and nothing happens when there is none.
     */
    suspend fun toggleTask(id: String, line: Int, expected: String?): Boolean = write { s ->
        val e = find(s, s.root, id) ?: return@write false
        val p = NoteFormat.parse(s.read(e.ref))
        val lines = p.body.split("\n")
        val at = when {
            expected == null -> line
            NoteFormat.taskText(lines.getOrElse(line) { "" }) == expected -> line
            else -> lines.indexOfFirst { NoteFormat.taskText(it) == expected }
        }
        if (at < 0 || !NoteFormat.isTask(lines.getOrElse(at) { "" })) return@write false
        NoteFormat.applySave(p, NoteFormat.toggleTask(p.body, at), null)
        s.write(e.ref, NoteFormat.compose(p))
        true
    }

    /**
     * Moves a note to `.trash` and returns its name there (for Undo); an empty
     * note is removed outright when [discardIfEmpty], and null is returned.
     */
    suspend fun delete(id: String, discardIfEmpty: Boolean = false): String? = write { s ->
        val e = find(s, s.root, id) ?: return@write null
        forget(id)
        val text = s.read(e.ref)
        if (discardIfEmpty && NoteFormat.isEffectivelyEmpty(NoteFormat.parse(text).body)) {
            s.delete(e.ref)
            return@write null
        }
        val trash = trashDir(s, create = true) ?: error("Could not create .trash")
        val name = NoteFormat.uniqueName(names(s, trash), NoteFormat.stem(id))
        // Copy, then delete: the new file's time records when it was trashed.
        s.write(s.createFile(trash, name), text)
        s.delete(e.ref)
        name
    }

    /** Saves a note's color only (the board's palette). */
    suspend fun setColor(id: String, color: String) = write { s ->
        val e = find(s, s.root, id) ?: return@write
        val p = NoteFormat.parse(s.read(e.ref))
        if (NoteFormat.colorOf(p.fm) == color) return@write
        s.write(e.ref, NoteFormat.compose(NoteFormat.applySave(p, p.body, color)))
    }

    /**
     * Leaves `.stickies.json` in a picked folder, like the desktop app, so the
     * Vault Stickies Bridge Obsidian plugin knows which folder is managed. An
     * existing marker is kept: it holds the desktop app's location.
     */
    suspend fun ensureMarker() = write { s ->
        if (mode != MODE_SAF) return@write
        if (s.children(s.root).any { it.name == MARKER }) return@write
        val json = "{\n  \"app\": \"Vault Stickies\",\n  \"exe\": \"\",\n  \"version\": \"0.2.0\"\n}"
        runCatching { s.write(s.createFile(s.root, MARKER), json) }
    }

    /**
     * The app's own sync status when it syncs with a server; otherwise the
     * bridge plugin's report of the last Remotely Save run. Only a picked
     * folder in an Obsidian vault has that; app storage never does.
     */
    suspend fun syncStatus(): SyncStatus? {
        if (context != null) cloudStatus?.invoke()?.let { return it }
        if (fixed == null && (mode != MODE_SAF || !hasFolder())) return null
        return runCatching { io { s -> find(s, s.root, SyncStatus.FILE)?.let { SyncStatus.parse(s.read(it.ref)) } } }.getOrNull()
    }

    // ------------------------------------------------------------ trash

    suspend fun listTrash(): List<Note> = io { s ->
        val trash = trashDir(s, create = false) ?: return@io emptyList()
        notes(s, trash).mapNotNull { toNote(s, it) }.sortedByDescending { it.modified }
    }

    suspend fun restore(id: String): String = write { s ->
        val trash = trashDir(s, create = false) ?: error("No trash")
        val e = find(s, trash, id) ?: error("Not in trash")
        val nid = NoteFormat.uniqueName(names(s, s.root), NoteFormat.stem(id))
        s.write(s.createFile(s.root, nid), s.read(e.ref))
        s.delete(e.ref)
        nid
    }

    suspend fun deleteForever(id: String) = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        find(s, trash, id)?.let { s.delete(it.ref) }
    }

    suspend fun emptyTrash() = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        notes(s, trash).forEach { s.delete(it.ref) }
    }

    /** Removes notes that have been in the trash for over 30 days. */
    suspend fun purgeOldTrash() = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        val cutoff = System.currentTimeMillis() - TRASH_DAYS * 86_400_000L
        notes(s, trash).filter { it.modified in 1 until cutoff }.forEach { runCatching { s.delete(it.ref) } }
    }
}
