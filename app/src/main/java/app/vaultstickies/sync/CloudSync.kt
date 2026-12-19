package app.vaultstickies.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.vaultstickies.data.SyncStatus
import app.vaultstickies.data.Vault
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.vault_stickies_ffi.PairInfo
import uniffi.vault_stickies_ffi.RemoteSettings
import uniffi.vault_stickies_ffi.SyncException
import uniffi.vault_stickies_ffi.SyncOptions
import uniffi.vault_stickies_ffi.peerWait
import uniffi.vault_stickies_ffi.remoteHasChanges
import uniffi.vault_stickies_ffi.syncFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** The text of an error from the sync engine, without the bindings' "msg=" prefix. */
val SyncException.text: String
    get() = when (this) {
        is SyncException.Offline -> msg
        is SyncException.Auth -> msg
        is SyncException.Settings -> msg
        is SyncException.Failed -> msg
    }

/**
 * Syncs the notes folder with a WebDAV or S3 server, in Remotely Sync's
 * format, without Obsidian:
 *
 * - a note edited in the app syncs 2 s later (debounced, through WorkManager);
 * - while the app is open, the server is checked every 30 s;
 * - in the background, every 15 min when there is a network.
 *
 * Only one sync runs at a time in the process.
 */
object CloudSync {
    private const val NOW = "cloud-sync-now"
    private const val PERIODIC = "cloud-sync-periodic"
    const val DEBOUNCE_MS = 2_000L
    const val POLL_MS = 30_000L
    private const val STANDALONE_VAULT = "Vault Stickies"
    private const val STANDALONE_PATH = "Sticky"

    private val mutex = Mutex()

    private val _changes = MutableStateFlow(0L)
    /** Bumps when a sync changed notes on this device: reload the board. */
    val changes: StateFlow<Long> = _changes

    private val _status = MutableStateFlow<SyncStatus?>(null)
    /** The last sync's result, for the Sync button; null when sync is off. */
    val status: StateFlow<SyncStatus?> = _status

    /** Sets up the hooks and background schedule. Called once per process. */
    fun init(c: Context) {
        val app = c.applicationContext
        Vault.onLocalChange = { ctx -> if (enabled(ctx)) schedule(ctx) }
        Vault.cloudStatus = { _status.value }
        _status.value = loadStatus(app)
        if (enabled(app)) schedulePeriodic(app) else WorkManager.getInstance(app).cancelUniqueWork(PERIODIC)
    }

    fun enabled(c: Context): Boolean = CloudSettings.prefs(c).getBoolean("enabled", false)

    /** After the settings were saved: start, restart or stop syncing. */
    fun settingsChanged(c: Context) {
        val app = c.applicationContext
        val wm = WorkManager.getInstance(app)
        if (enabled(app)) {
            schedulePeriodic(app)
            schedule(app, 0)
        } else {
            wm.cancelUniqueWork(PERIODIC)
            wm.cancelUniqueWork(NOW)
            Thread { ObsidianTurns.clear(Vault.get(app)) }.start()
        }
        _status.value = loadStatus(app)
    }

    // ------------------------------------------------------------ scheduling

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Syncs soon; a later call within [delayMs] replaces this one (debounce). */
    fun schedule(c: Context, delayMs: Long = DEBOUNCE_MS) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(c.applicationContext).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
    }

    private fun schedulePeriodic(c: Context) {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    // ------------------------------------------------------------ the job

    /** What one sync needs, from the saved settings. */
    data class Job(val remote: RemoteSettings, val opts: SyncOptions, val statePath: String)

    private const val STATE = "sync-state.json"
    /** The computer's own state when the phone also syncs with a server. */
    private const val PEER_STATE = "sync-state-peer.json"

    /**
     * [peer]: sync with the paired computer rather than the server (only
     * differs from the settings' backend when the phone uses both).
     */
    fun job(
        c: Context,
        s: CloudSettings = CloudSettings.load(c),
        secrets: (String) -> String = { Secrets.get(c, it) },
        peer: Boolean = s.backend == "peer",
    ): Job {
        val vault = Vault.get(c)
        val place = vault.vaultPlace()
        val vaultName = place?.first ?: STANDALONE_VAULT
        val remote = RemoteSettings(
            backend = if (peer) "peer" else s.backend,
            webdavUrl = s.webdavUrl,
            webdavUser = s.webdavUser,
            webdavPassword = secrets(Secrets.WEBDAV),
            webdavDir = s.remoteDir.ifBlank { vaultName },
            s3Endpoint = s.s3Endpoint,
            s3Region = s.s3Region,
            s3Bucket = s.s3Bucket,
            s3KeyId = s.s3KeyId,
            s3Secret = secrets(Secrets.S3),
            s3PathStyle = s.s3PathStyle,
            peerAddrs = s.peerAddrs.joinToString(","),
            peerFingerprint = s.peerFingerprint,
            peerToken = secrets(Secrets.PEER),
        )
        val opts = SyncOptions(
            vaultPath = s.vaultPath.ifBlank { place?.second ?: STANDALONE_PATH },
            e2ePassword = secrets(Secrets.E2E),
            e2eMethod = s.e2eMethod,
            device = s.device.ifBlank { CloudSettings.defaultDevice() },
            localId = vault.localId,
            siblingStatePath = "",
        )
        // Each route keeps its own state; a phone with both lets each one see the other's.
        val two = s.dual
        val mine = File(c.filesDir, if (two && peer) PEER_STATE else STATE)
        val other = File(c.filesDir, if (two && peer) STATE else PEER_STATE)
        return Job(remote, opts.copy(siblingStatePath = if (two) other.absolutePath else ""), mine.absolutePath)
    }

    // ------------------------------------------------------------ running

    sealed interface Outcome {
        data class Done(val changedLocal: Boolean, val summary: String?) : Outcome
        data class Failed(val message: String, val offline: Boolean) : Outcome
        data object Off : Outcome
        /** Obsidian was syncing this folder the whole time; try again soon. */
        data object Busy : Outcome
    }

    const val WAITING = "Waiting for Obsidian to finish syncing…"

    /**
     * Runs a sync now, after any sync already running. [retryComputer]: try
     * the paired computer even if it wasn't reachable a moment ago (Sync button).
     */
    suspend fun sync(c: Context, retryComputer: Boolean = false): Outcome = withContext(Dispatchers.IO + NonCancellable) {
        val app = c.applicationContext
        mutex.withLock { runLocked(app, retryComputer) }
    }

    /** After the computer didn't answer, the server is used for this long without asking it again. */
    private const val COMPUTER_DOWN_MS = 60_000L
    @Volatile private var computerDownUntil = 0L

    /**
     * Which ways to sync, in order: true for the paired computer, false for
     * the server. A phone with both tries the computer first when it's on
     * Wi-Fi (or Ethernet) and the computer answered lately, else the server.
     */
    fun routes(s: CloudSettings, onLan: Boolean, computerDown: Boolean): List<Boolean> = when {
        s.backend == "peer" -> listOf(true)
        !s.dual -> listOf(false)
        !onLan || computerDown -> listOf(false)
        else -> listOf(true, false)
    }

    /** On Wi-Fi or Ethernet, where the computer could be. */
    fun onLocalNetwork(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private suspend fun runLocked(c: Context, retryComputer: Boolean = false): Outcome {
        val vault = Vault.get(c)
        if (!enabled(c) || !vault.hasFolder()) return Outcome.Off
        // Take turns with Obsidian syncing the same folder on this phone.
        val settings = CloudSettings.load(c)
        val flag = ObsidianTurns.AppFlag(
            backend = settings.backend,
            device = runCatching { job(c, settings).opts.device }.getOrDefault(""),
            lastOk = _status.value?.lastOk, lastError = _status.value?.lastError,
        )
        if (ObsidianTurns.obsidianSyncing(vault)) setStatus(c) { it.copy(message = WAITING, updated = now()) }
        if (!ObsidianTurns.take(vault, flag)) return Outcome.Busy
        setStatus(c) { it.copy(syncing = true, updated = now(), message = it.message.takeIf { m -> m != WAITING }) }
        val routes = routes(settings, onLocalNetwork(c), !retryComputer && now() < computerDownUntil)
        var out: Outcome = Outcome.Off
        var computerError: String? = null
        for (peer in routes) {
            out = attempt(c, vault, peer)
            // The paired computer moved to another address: look for it on the network, then retry once.
            if (peer && out is Outcome.Failed && out.offline && rediscover(c)) out = attempt(c, vault, true)
            if (peer && settings.dual) {
                computerDownUntil = if (out is Outcome.Failed && out.offline) now() + COMPUTER_DOWN_MS else 0L
                if (out is Outcome.Failed && !out.offline) computerError = out.message
            }
            if (out !is Outcome.Failed) break
        }
        // Synced through the server, but the computer refused (e.g. unpaired there): say so.
        if (out is Outcome.Done && computerError != null) {
            out = out.copy(summary = listOfNotNull("Couldn't sync with ${settings.peerName.ifEmpty { "your computer" }}: $computerError", out.summary).joinToString(". "))
        }
        when (out) {
            is Outcome.Done -> {
                setStatus(c) { it.copy(syncing = false, lastOk = now(), updated = now(), message = out.summary) }
                if (out.changedLocal) {
                    _changes.value = _changes.value + 1
                    runCatching { Widgets.refreshAll(c) }
                }
            }
            is Outcome.Failed -> {
                val offline = if (settings.backend == "peer") "Computer not reachable (same Wi-Fi? app running?)" else "No connection"
                setStatus(c) { it.copy(syncing = false, lastError = now(), updated = now(), message = if (out.offline) offline else out.message) }
            }
            Outcome.Off, Outcome.Busy -> {}
        }
        ObsidianTurns.end(vault, if (out is Outcome.Done) flag.copy(lastOk = now(), lastError = null) else flag.copy(lastError = now()))
        return out
    }

    private fun attempt(c: Context, vault: Vault, peer: Boolean): Outcome = try {
        val j = job(c, peer = peer)
        val r = syncFolder(VaultFolder(vault), j.remote, j.opts, j.statePath)
        if (peer) r.peerAddr?.let { rememberAddr(c, it) }
        Outcome.Done(r.changedLocal, r.summary)
    } catch (e: SyncException) {
        Outcome.Failed(e.text, e is SyncException.Offline)
    } catch (e: Throwable) {
        // UnsatisfiedLinkError and the like: say so rather than crash a worker.
        Outcome.Failed(e.message ?: e.javaClass.simpleName, false)
    }

    /** Puts the computer's address that answered first in line. */
    private fun rememberAddr(c: Context, addr: String) {
        val s = CloudSettings.load(c)
        if (s.peerAddrs.firstOrNull() == addr) return
        s.copy(peerAddrs = (listOf(addr) + s.peerAddrs.filter { it != addr }).take(6)).save(c)
    }

    /** Finds the paired computer on the network; true when it was found at a new address. */
    private suspend fun rediscover(c: Context): Boolean {
        val s = CloudSettings.load(c)
        val addr = PeerFinder.find(c, s.peerId) ?: return false
        if (s.peerAddrs.firstOrNull() == addr) return false
        rememberAddr(c, addr)
        return true
    }

    // ------------------------------------------------------------ the paired computer

    /**
     * Saves a pairing from the computer's QR code and starts syncing with it.
     * A phone already syncing with a server keeps it, for when it's away from
     * the computer, unless [peerOnly].
     */
    fun pair(c: Context, p: PairInfo, base: CloudSettings = CloudSettings.load(c), peerOnly: Boolean = !base.enabled || base.backend == "peer") {
        val app = c.applicationContext
        Secrets.set(app, Secrets.PEER, p.token)
        if (base.peerFingerprint != p.fingerprint) File(app.filesDir, PEER_STATE).delete()
        base.copy(
            enabled = true, backend = if (peerOnly) "peer" else base.backend, peerNearby = !peerOnly,
            peerAddrs = p.addrs, peerFingerprint = p.fingerprint, peerName = p.name, peerId = p.id,
        ).save(app)
        computerDownUntil = 0L
        settingsChanged(app)
    }

    /** Forgets the paired computer. A phone that also used a server keeps syncing with it. */
    fun unpair(c: Context, base: CloudSettings = CloudSettings.load(c)): CloudSettings {
        val app = c.applicationContext
        Secrets.set(app, Secrets.PEER, "")
        File(app.filesDir, PEER_STATE).delete()
        val s = base.copy(
            enabled = base.enabled && base.backend != "peer", peerNearby = false,
            peerAddrs = emptyList(), peerFingerprint = "", peerName = "", peerId = "",
        )
        s.save(app)
        settingsChanged(app)
        return s
    }

    /**
     * While the app is open with a paired computer: waits on the computer for
     * changes (a long request it answers as soon as its notes change), and
     * syncs then. A phone that also has a server checks the server every
     * 30 s while the computer isn't reachable. Returns when the computer is
     * no longer used.
     */
    suspend fun watchPeer(c: Context) = withContext(Dispatchers.IO) {
        val app = c.applicationContext
        var since = ""
        var wasAway = false
        while (true) {
            val s = CloudSettings.load(app)
            if (!s.usesPeer) return@withContext
            if (s.dual && !onLocalNetwork(app)) {
                since = ""; wasAway = true
                poll(app)
                kotlinx.coroutines.delay(POLL_MS)
                continue
            }
            val j = runCatching { job(app, s, peer = true) }.getOrNull() ?: return@withContext
            val token = try {
                peerWait(j.remote, j.opts.device, since, if (since.isEmpty()) 0uL else 25_000uL)
            } catch (e: SyncException) {
                since = ""; wasAway = true
                if (e is SyncException.Offline) rediscover(app)
                if (s.dual) poll(app)
                kotlinx.coroutines.delay(POLL_MS)
                continue
            }
            // Back near the computer: sync with it at once.
            if (wasAway && s.dual) { wasAway = false; sync(app, retryComputer = true) }
            if (since.isNotEmpty() && token != since) sync(app)
            since = token
        }
    }

    /**
     * The open app's poll: one cheap request, then a full sync only when the
     * server has something new.
     */
    suspend fun poll(c: Context) = withContext(Dispatchers.IO) {
        val app = c.applicationContext
        if (!enabled(app) || mutex.isLocked || !Vault.get(app).hasFolder()) return@withContext
        val changed = runCatching { job(app).let { remoteHasChanges(it.remote, it.opts, it.statePath) } }.getOrDefault(false)
        if (changed) sync(app)
    }

    // ------------------------------------------------------------ status

    private fun now() = System.currentTimeMillis()

    private fun statusPrefs(c: Context) = c.getSharedPreferences("cloud_status", Context.MODE_PRIVATE)

    private fun loadStatus(c: Context): SyncStatus? {
        if (!enabled(c)) return null
        val p = statusPrefs(c)
        fun t(k: String) = p.getLong(k, 0L).takeIf { it > 0 }
        // A sync that was running when the process died isn't running now.
        return SyncStatus(null, false, t("last_ok"), t("last_error"), t("updated"), app = true, message = p.getString("message", null))
    }

    private fun setStatus(c: Context, f: (SyncStatus) -> SyncStatus) {
        val cur = _status.value ?: SyncStatus(null, false, null, null, null, app = true)
        val s = f(cur)
        _status.value = s
        statusPrefs(c).edit()
            .putLong("last_ok", s.lastOk ?: 0L)
            .putLong("last_error", s.lastError ?: 0L)
            .putLong("updated", s.updated ?: 0L)
            .putString("message", s.message)
            .apply()
    }
}

/** Runs [CloudSync.sync] for WorkManager: the debounced sync after an edit, and the periodic one. */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = when (val o = CloudSync.sync(applicationContext)) {
        is CloudSync.Outcome.Failed -> if (o.offline && runAttemptCount < 5) Result.retry() else Result.failure()
        CloudSync.Outcome.Busy -> if (runAttemptCount < 5) Result.retry() else Result.failure()
        else -> Result.success()
    }
}
