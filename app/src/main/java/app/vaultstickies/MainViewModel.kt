package app.vaultstickies

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.vaultstickies.data.Note
import app.vaultstickies.data.SyncStatus
import app.vaultstickies.update.Release
import app.vaultstickies.update.Updater
import app.vaultstickies.data.Vault
import app.vaultstickies.sync.CloudSettings
import app.vaultstickies.sync.CloudSync
import app.vaultstickies.sync.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Notes : Screen
    data object Trash : Screen
    data object Settings : Screen
    /** [id] is null for a new note. */
    data class Editor(val id: String?, val checklist: Boolean = false, val key: Long = System.nanoTime()) : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val vault = Vault.get(app)

    var hasFolder by mutableStateOf(vault.hasFolder())
        private set
    /** The app's own sync status, or the Obsidian plugin's report; null hides the Sync button. */
    var sync by mutableStateOf<SyncStatus?>(null)
    /** When Sync was tapped (0 = not waiting). */
    var syncAsked by mutableLongStateOf(0L)
    fun loadSync() = viewModelScope.launch {
        sync = vault.syncStatus()
        val s = sync
        if (syncAsked != 0L && (s == null || !s.waiting(syncAsked, System.currentTimeMillis()))) syncAsked = 0L
    }

    init {
        // The app's own sync: show its progress at once, and reload notes it changed.
        viewModelScope.launch { CloudSync.status.collect { st -> if (st != null || sync?.app == true) sync = st } }
        viewModelScope.launch { CloudSync.changes.drop(1).collect { refresh() } }
    }

    /** A computer's pairing link (its QR code), waiting for the user to confirm. */
    var pairRequest by mutableStateOf<uniffi.vault_stickies_ffi.PairInfo?>(null)

    fun askPair(link: String) {
        runCatching { uniffi.vault_stickies_ffi.parsePairLink(link) }
            .onSuccess { pairRequest = it }
            .onFailure { error = (it as? uniffi.vault_stickies_ffi.SyncException)?.text ?: "That pairing link doesn't work." }
    }

    fun confirmPair() {
        val p = pairRequest ?: return
        pairRequest = null
        CloudSync.pair(getApplication(), p)
        error = "Paired with ${p.name}. Syncing…"
        syncAsked = System.currentTimeMillis()
    }

    /** Sync button / pull to refresh, with the app's own sync. */
    fun syncNow() {
        syncAsked = System.currentTimeMillis()
        viewModelScope.launch {
            val o = CloudSync.sync(getApplication(), retryComputer = true)
            if (o is CloudSync.Outcome.Failed) error = "Sync failed: ${o.message}"
            syncAsked = 0L
        }
    }

    /**
     * While the app is in front: sync once, then ask the server every 30 s
     * whether anything changed (one cheap request).
     */
    suspend fun syncWhileOpen() {
        val app = getApplication<Application>()
        if (!CloudSync.enabled(app)) return
        CloudSync.sync(app)
        // A paired computer tells us about its changes at once.
        if (CloudSettings.load(app).usesPeer) CloudSync.watchPeer(app)
        while (true) {
            delay(CloudSync.POLL_MS)
            CloudSync.poll(app)
        }
    }

    // ------------------------------------------------------------ updates

    /** A newer release with an APK, once a check found one. */
    var update by mutableStateOf<Release?>(null)
        private set
    /** Last result of a manual check, for Settings ("You're up to date", errors). */
    var updateMessage by mutableStateOf<String?>(null)
    var checkingUpdate by mutableStateOf(false)
        private set
    /** Download progress 0..1 while an update downloads, else null. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** Set when Android must first allow installs from this app. */
    var needsInstallPermission by mutableStateOf(false)
    var updateBannerHidden by mutableStateOf(false)

    fun checkForUpdates(auto: Boolean = false) {
        if (checkingUpdate) return
        if (auto && !Updater.due(getApplication())) return
        viewModelScope.launch {
            checkingUpdate = true
            if (!auto) updateMessage = null
            when (val r = Updater.check(getApplication(), BuildConfig.VERSION_NAME)) {
                is Updater.Result.Available -> { update = r.release; updateBannerHidden = false }
                Updater.Result.UpToDate -> { update = null; if (!auto) updateMessage = "You're up to date." }
                is Updater.Result.Failed -> if (!auto || !r.offline) updateMessage = r.message
            }
            checkingUpdate = false
        }
    }

    /** Downloads the update and opens the system installer. */
    fun installUpdate() {
        val r = update ?: return
        if (updateProgress != null) return
        val app = getApplication<Application>()
        if (!Updater.canInstall(app)) { needsInstallPermission = true; return }
        viewModelScope.launch {
            updateProgress = 0f
            runCatching { Updater.download(app, r) { p -> updateProgress = p } }
                .onSuccess { f -> runCatching { Updater.install(app, f) }.onFailure { updateMessage = "Couldn't open the installer: ${it.message}" } }
                .onFailure { updateMessage = "Download failed: ${it.message ?: "network error"}" }
            updateProgress = null
        }
    }

    var folderLabel by mutableStateOf(vault.folderLabel)
        private set
    var notes by mutableStateOf<List<Note>>(emptyList())
        private set
    var trash by mutableStateOf<List<Note>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var screen by mutableStateOf<Screen>(Screen.Notes)

    /** A request to open floating stickies, handled by the activity (it may need to ask for permission). */
    data class FloatRequest(val id: String?, val showAll: Boolean = false, val fromLink: Boolean = false)
    var floatRequest by mutableStateOf<FloatRequest?>(null)
    fun float(id: String?) { floatRequest = FloatRequest(id) }
    /** "Note moved to Trash" with Undo: the note's name in the trash. */
    var undoTrash by mutableStateOf<String?>(null)

    private var purged = false

    fun pickedFolder(uri: Uri) = viewModelScope.launch {
        runCatching { vault.setFolder(uri) }
            .onSuccess { folderLabel = it; hasFolder = true; refresh(); Widgets.refreshAll(getApplication()) }
            .onFailure { error = "Couldn't use that folder: ${it.message}" }
    }

    /** Keeps notes in the app's own storage (no Obsidian needed). */
    fun useAppStorage() = viewModelScope.launch {
        runCatching { vault.useAppStorage() }
            .onSuccess { folderLabel = it; hasFolder = true; screen = Screen.Notes; refresh(); Widgets.refreshAll(getApplication()) }
            .onFailure { error = "Couldn't use app storage: ${it.message}" }
    }

    fun refresh() {
        if (!vault.hasFolder()) { hasFolder = false; return }
        viewModelScope.launch {
            loading = true
            runCatching {
                if (!purged) { purged = true; vault.purgeOldTrash(); vault.ensureMarker() }
                notes = vault.list()
                sync = vault.syncStatus()
                if (screen == Screen.Trash) trash = vault.listTrash()
            }.onFailure { error = "Couldn't read notes: ${it.message}" }
            loading = false
        }
    }

    fun visibleNotes(): List<Note> {
        val q = query.trim()
        if (q.isEmpty()) return notes
        return notes.filter { it.body.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) }
    }

    /**
     * Runs a change, then reloads the list and the widgets. Survives leaving
     * the screen. While [typing], the widgets wait until the typing stops.
     */
    private fun mutate(typing: Boolean = false, block: suspend () -> Unit) = viewModelScope.launch {
        withContext(NonCancellable) {
            runCatching { block() }.onFailure { error = it.message ?: "Something went wrong" }
            runCatching { notes = vault.list(); if (screen == Screen.Trash) trash = vault.listTrash() }
            if (typing) Widgets.refreshSoon(getApplication()) else Widgets.refreshAll(getApplication())
        }
    }

    /** Shows the latest notes in the widgets now, e.g. when the app is left. */
    fun refreshWidgets() = viewModelScope.launch { withContext(NonCancellable) { Widgets.refreshAll(getApplication()) } }

    fun openTrash() {
        screen = Screen.Trash
        viewModelScope.launch { runCatching { trash = vault.listTrash() } }
    }

    fun setPinned(id: String, pinned: Boolean) = mutate { vault.setPinned(id, pinned) }

    /**
     * Saves the board after a drag: the new card order, and the moved note's
     * pin state when it was dropped in the other section.
     */
    fun reorder(board: List<Note>, moved: String, pinned: Boolean) {
        vault.saveOrder(board.map { it.id })
        val before = notes.firstOrNull { it.id == moved }?.pinned
        notes = board
        if (before != null && before != pinned) setPinned(moved, pinned)
        else viewModelScope.launch { Widgets.refreshAll(getApplication()) }
    }
    fun toggleTask(id: String, line: Int, text: String) = mutate { vault.toggleTask(id, line, text) }
    fun delete(id: String) = mutate { undoTrash = vault.delete(id) }
    fun setColor(id: String, color: String) = mutate { vault.setColor(id, color) }
    fun undoDelete() {
        val t = undoTrash ?: return
        undoTrash = null
        mutate { vault.restore(t) }
    }
    fun restore(id: String) = mutate { vault.restore(id) }
    fun deleteForever(id: String) = mutate { vault.deleteForever(id) }
    fun emptyTrash() = mutate { vault.emptyTrash() }

    /** The note an editor is showing; its id changes when the note is created or renamed. */
    class EditorHandle(@Volatile var id: String?) {
        @Volatile var createdHere = id == null
    }

    private val saveLock = Mutex()

    /**
     * Saves an editor's note. Creates the file for a new note once it has text;
     * on [finalize] (leaving the editor) a note created here and left empty is removed.
     */
    fun saveNote(h: EditorHandle, body: String, color: String, pinned: Boolean, finalize: Boolean, typing: Boolean = false) = mutate(typing) {
        saveLock.withLock {
            val id = h.id
            if (id == null) {
                if (NoteFormat.isEffectivelyEmpty(body)) return@withLock
                val nid = vault.create(color, body)
                if (pinned) vault.setPinned(nid, true)
                h.id = nid
            } else if (finalize && h.createdHere && NoteFormat.isEffectivelyEmpty(body)) {
                vault.delete(id, discardIfEmpty = true)
                h.id = null
            } else {
                h.id = vault.save(id, body, color, finalize)
            }
        }
    }

    fun setPinned(h: EditorHandle, pinned: Boolean) = mutate { saveLock.withLock { h.id?.let { vault.setPinned(it, pinned) } } }

    fun delete(h: EditorHandle) = mutate {
        saveLock.withLock { h.id?.let { undoTrash = vault.delete(it, discardIfEmpty = h.createdHere) }; h.id = null }
    }
}
