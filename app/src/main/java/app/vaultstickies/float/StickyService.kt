package app.vaultstickies.float

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.vaultstickies.MainActivity
import app.vaultstickies.R
import app.vaultstickies.data.Vault
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.ui.EditorState
import app.vaultstickies.ui.keepOwnColors
import app.vaultstickies.ui.StickiesTheme
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

/**
 * Keeps floating stickies on screen. Each sticky is a window over other apps
 * holding the same live editor as the app. A notification lets the user hide
 * them all; "Show stickies" brings them back where they were.
 */
class StickyService : LifecycleService(), SavedStateRegistryOwner, ViewModelStoreOwner {
    companion object {
        const val ACTION_OPEN = "app.vaultstickies.float.OPEN"
        const val ACTION_SHOW = "app.vaultstickies.float.SHOW"
        const val ACTION_HIDE = "app.vaultstickies.float.HIDE"
        const val EXTRA_ID = "id"
        const val EXTRA_COLOR = "color"
        private const val CHANNEL = "stickies"
        private const val NOTIFICATION = 1

        /** Saves outlive the service, so closing a sticky never loses text. */
        private val saves = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val saveLock = Mutex()
    }

    private val ssrc = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = ssrc.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    private lateinit var wm: WindowManager
    private lateinit var prefs: FloatPrefs
    private val vault by lazy { Vault.get(this) }
    private val windows = mutableListOf<Sticky>()
    private var newCount = 0

    override fun onCreate() {
        ssrc.performAttach()
        ssrc.performRestore(null)
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = FloatPrefs(this)
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!Stickies.allowed(this)) { stopSelf(); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_OPEN -> open(intent.getStringExtra(EXTRA_ID), intent.getStringExtra(EXTRA_COLOR) ?: "yellow")
            ACTION_SHOW -> {
                val ids = prefs.open
                if (ids.isEmpty() && windows.isEmpty()) toast("No stickies are open. Use \"Open as sticky\" on a note.")
                ids.forEach { open(it, "yellow") }
            }
            ACTION_HIDE -> { hideAll(); return START_NOT_STICKY }
        }
        if (windows.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        windows.toList().forEach { it.detach() }
        windows.clear()
        viewModelStore.clear()
        super.onDestroy()
    }

    // ------------------------------------------------------------ windows

    private fun open(id: String?, color: String) {
        if (id != null) {
            windows.firstOrNull { it.id == id }?.let { it.bringToFront(); return }
        }
        val s = Sticky(id, color, cascade = windows.size)
        windows += s
        s.attach()
        if (id != null) prefs.add(id)
    }

    private fun close(s: Sticky, forget: Boolean) {
        s.save(finalize = true)
        s.id?.let { if (forget) prefs.remove(it) }
        s.detach()
        windows.remove(s)
        if (windows.isEmpty()) stopSelf()
    }

    /** Takes every sticky off screen but remembers them for "Show stickies". */
    private fun hideAll() {
        windows.toList().forEach { close(it, forget = false) }
        stopSelf()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    /** One floating sticky: its window, its note and its editor. */
    inner class Sticky(@Volatile var id: String?, initialColor: String, cascade: Int) {
        val createdHere = id == null
        val state = EditorState()
        var color by mutableStateOf(initialColor)
        var pinned by mutableStateOf(false)
        var loaded by mutableStateOf(false)
        var collapsed by mutableStateOf(id?.let { prefs.collapsed(it) } ?: false)
        var editing by mutableStateOf(false)
        var rawMode by mutableStateOf(false)
        var raw by mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(""))
        /** The note as last read or written, to save only real changes. */
        private var saved = "" to initialColor
        private val key = id ?: "new-${newCount++}"

        val params = WindowManager.LayoutParams(
            dp(280), dp(320),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            val g = id?.let { prefs.geom(it) }
            if (g != null) { x = g.x; y = g.y; width = g.w; height = g.h } else {
                x = dp(24 + 24 * (cascade % 6)); y = dp(120 + 32 * (cascade % 6))
            }
            if (collapsed) height = WindowManager.LayoutParams.WRAP_CONTENT
        }
        /** Height to restore after rolling up. */
        private var fullHeight = id?.let { prefs.geom(it)?.h } ?: dp(320)

        private val frame = OverlayFrame(this@StickyService).apply {
            // Only a touch below the title bar starts typing; the bar moves the sticky.
            barHeight = dp(46)
            onInside = { if (!collapsed) changeEditing(true) }
            onOutside = { changeEditing(false) }
        }

        fun attach() {
            frame.setViewTreeLifecycleOwner(this@StickyService)
            frame.setViewTreeSavedStateRegistryOwner(this@StickyService)
            frame.setViewTreeViewModelStoreOwner(this@StickyService)
            val cv = ComposeView(this@StickyService).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent { StickiesTheme { FloatingSticky(this@Sticky) } }
            }
            frame.keepOwnColors()
            frame.addView(cv)
            wm.addView(frame, params)
            load()
        }

        fun detach() = runCatching { wm.removeView(frame) }

        fun bringToFront() {
            // Re-adding a window puts it above the others.
            runCatching { wm.removeView(frame); wm.addView(frame, params) }
            if (collapsed) toggleCollapsed()
        }

        private fun load() {
            val nid = id
            if (nid == null) {
                state.load(""); state.focusEnd(); loaded = true
                changeEditing(true)
                return
            }
            saves.launch {
                val n = runCatching { vault.read(nid) }.getOrNull()
                if (n == null) {
                    toast("Couldn't find \"${NoteFormat.stem(nid)}\".")
                    close(this@Sticky, forget = true)
                    return@launch
                }
                state.load(n.body); color = n.color; pinned = n.pinned
                saved = n.body to n.color
                loaded = true
            }
        }

        /** Picks up changes made elsewhere (the app, Obsidian sync) when nothing is unsaved here. */
        private fun reloadIfClean() {
            val nid = id ?: return
            if (!loaded || (body() to color) != saved) return
            val before = saved
            saves.launch {
                val n = runCatching { vault.read(nid) }.getOrNull() ?: return@launch
                // Only if nothing changed here meanwhile (typing, a color picked).
                if ((body() to color) != before || saved != before) return@launch
                if (n.body != before.first) {
                    state.load(n.body); if (rawMode) raw = androidx.compose.ui.text.input.TextFieldValue(n.body)
                }
                color = n.color; pinned = n.pinned
                saved = n.body to n.color
            }
        }

        fun body() = if (rawMode) raw.text.trimEnd() else state.body()

        /** Writes the note. A new sticky becomes a note once it has text. */
        fun save(finalize: Boolean, typing: Boolean = false) {
            if (!loaded) return
            val b = body(); val c = color
            if (!finalize && saved == (b to c)) return
            saved = b to c
            saves.launch {
                saveLock.withLock {
                    runCatching {
                        val cur = id
                        if (cur == null) {
                            if (NoteFormat.isEffectivelyEmpty(b)) return@runCatching
                            val nid = vault.create(c, b)
                            if (pinned) vault.setPinned(nid, true)
                            id = nid
                            prefs.add(nid)
                            prefs.geom(nid, geom())
                        } else if (finalize && createdHere && NoteFormat.isEffectivelyEmpty(b)) {
                            vault.delete(cur, discardIfEmpty = true)
                            prefs.remove(cur)
                            id = null
                        } else {
                            val nid = vault.save(cur, b, c, finalize)
                            if (nid != cur) { prefs.rename(cur, nid); id = nid }
                        }
                    }.onFailure { toast("Couldn't save: ${it.message}") }
                }
                if (typing) Widgets.refreshSoon(this@StickyService) else Widgets.refreshAll(this@StickyService)
            }
        }

        /** Typing needs a focusable window; other apps get the keyboard back when you tap outside. */
        fun changeEditing(on: Boolean) {
            if (on == editing) return
            editing = on
            params.flags = if (on) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            runCatching { wm.updateViewLayout(frame, params) }
            if (on) reloadIfClean() else {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(frame.windowToken, 0)
                frame.clearFocus()
                state.focused = null
                state.slash = null
                save(finalize = false)
            }
        }

        fun moveBy(dx: Float, dy: Float, fromX: Int, fromY: Int) {
            val m = resources.displayMetrics
            params.x = (fromX + dx).roundToInt().coerceIn(-params.width / 2, m.widthPixels - dp(80))
            params.y = (fromY + dy).roundToInt().coerceIn(0, m.heightPixels - dp(48))
            runCatching { wm.updateViewLayout(frame, params) }
        }

        fun resizeBy(dx: Float, dy: Float, fromW: Int, fromH: Int) {
            params.width = (fromW + dx).roundToInt().coerceAtLeast(dp(180))
            params.height = (fromH + dy).roundToInt().coerceAtLeast(dp(140))
            fullHeight = params.height
            runCatching { wm.updateViewLayout(frame, params) }
        }

        fun geom() = FloatPrefs.Geom(params.x, params.y, params.width, fullHeight)

        fun keepGeom() { id?.let { prefs.geom(it, geom()) } }

        /** Rolls the sticky up to its title bar and back, like double-clicking the desktop sticky's bar. */
        fun toggleCollapsed() {
            collapsed = !collapsed
            if (collapsed) changeEditing(false)
            params.height = if (collapsed) WindowManager.LayoutParams.WRAP_CONTENT else fullHeight
            runCatching { wm.updateViewLayout(frame, params) }
            id?.let { prefs.collapsed(it, collapsed) }
        }

        fun close() = close(this, forget = true)

        fun newSticky() = open(null, color)

        fun togglePin(on: Boolean) {
            pinned = on
            val nid = id ?: return
            saves.launch { runCatching { vault.setPinned(nid, on) }; Widgets.refreshAll(this@StickyService) }
        }

        fun delete() {
            val nid = id
            loaded = false // nothing more to save
            if (nid != null) saves.launch {
                runCatching { vault.delete(nid) }
                Widgets.refreshAll(this@StickyService)
            }
            nid?.let { prefs.remove(it) }
            detach()
            windows.remove(this)
            if (windows.isEmpty()) stopSelf()
        }

        fun openApp() {
            changeEditing(false)
            startActivity(
                Intent(this@StickyService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    // ------------------------------------------------------------ notification

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Floating stickies", NotificationManager.IMPORTANCE_MIN))
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val hide = PendingIntent.getService(this, 1, Intent(this, StickyService::class.java).setAction(ACTION_HIDE), flags)
        val app = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), flags)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_checklist)
            .setContentTitle("Stickies are on screen")
            .setContentText("Tap Hide to put them away; \"Show stickies\" brings them back.")
            .setContentIntent(app)
            .addAction(0, "Hide stickies", hide)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        ServiceCompat.startForeground(
            this, NOTIFICATION, n,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
    }
}

/**
 * The root of a sticky's window. Tells the sticky when a touch lands inside
 * (start editing) or outside it (stop, and hand the keyboard back).
 */
@SuppressLint("ViewConstructor")
class OverlayFrame(ctx: Context) : FrameLayout(ctx) {
    var onInside: () -> Unit = {}
    var barHeight = 0
    var onOutside: () -> Unit = {}

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> { onOutside(); return true }
            MotionEvent.ACTION_DOWN -> if (ev.y > barHeight) onInside()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { onOutside(); return true }
        return super.dispatchKeyEvent(event)
    }
}
