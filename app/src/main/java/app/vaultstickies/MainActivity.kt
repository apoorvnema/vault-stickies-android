package app.vaultstickies

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.vaultstickies.float.Stickies
import app.vaultstickies.ui.EditorScreen
import app.vaultstickies.ui.NotesScreen
import app.vaultstickies.ui.SetupScreen
import app.vaultstickies.ui.StickiesTheme
import app.vaultstickies.ui.TrashScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_NEW = "new_note"
        const val EXTRA_CHECKLIST = "new_checklist"
    }

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        vm.checkForUpdates(auto = true) // at most once a day; silent when offline

        // Reload whenever the app comes back (Obsidian may have synced new files).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.refresh() }
        }
        // The app's own sync (when set up): at once, then a quick check every 30 s.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.syncWhileOpen() }
        }

        setContent {
            StickiesTheme {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) vm.pickedFolder(uri)
                }
                LaunchedEffect(vm.error) {
                    vm.error?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show(); vm.error = null }
                }
                FloatHandler()
                app.vaultstickies.ui.PairDialog(vm)
                if (!vm.hasFolder) {
                    SetupScreen(onAppStorage = { vm.useAppStorage() }, onPick = { picker.launch(null) })
                } else {
                    when (val s = vm.screen) {
                        Screen.Notes -> NotesScreen(vm, onPickFolder = { picker.launch(null) })
                        Screen.Trash -> TrashScreen(vm)
                        Screen.Settings -> app.vaultstickies.ui.SettingsScreen(vm)
                        is Screen.Editor -> EditorScreen(vm, s)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /**
     * Opens a note, a new note, or the list when started from a widget or a
     * `vaultstickies://` link (see [DeepLink]). A note that isn't found falls
     * back to the list.
     */
    private fun handle(intent: Intent?) {
        intent ?: return
        val id = intent.getStringExtra(EXTRA_NOTE_ID)
        when {
            id != null -> vm.screen = Screen.Editor(id)
            intent.getBooleanExtra(EXTRA_NEW, false) -> vm.screen = Screen.Editor(null, checklist = intent.getBooleanExtra(EXTRA_CHECKLIST, false))
            // Like the desktop app, links open floating stickies.
            else -> when (val link = intent.dataString?.let(DeepLink::parse)) {
                DeepLink.Board -> { vm.screen = Screen.Notes; vm.loadSync() } // also where Obsidian returns after a sync
                DeepLink.Show -> vm.floatRequest = MainViewModel.FloatRequest(null, showAll = true, fromLink = true)
                DeepLink.New -> vm.floatRequest = MainViewModel.FloatRequest(null, fromLink = true)
                is DeepLink.Open -> vm.floatRequest = MainViewModel.FloatRequest(link.note, fromLink = true)
                is DeepLink.Pair -> vm.askPair(link.link)
                null -> {}
            }
        }
    }

    private var resumed by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumed++ // re-check the overlay permission after the settings screen
    }

    /**
     * Opens floating stickies, asking first for "Display over other apps".
     * Without it, a note opens in the app's editor instead.
     */
    @Composable
    private fun FloatHandler() {
        val req = vm.floatRequest ?: return
        var asked by remember(req) { mutableStateOf(false) }
        val allowed = remember(req, resumed) { Stickies.allowed(this) }
        LaunchedEffect(req, allowed) {
            if (!allowed) return@LaunchedEffect
            vm.floatRequest = null
            if (req.showAll) {
                if (Stickies.openIds(this@MainActivity).isEmpty()) {
                    Toast.makeText(this@MainActivity, "No stickies are open. Use \"Open as sticky\" on a note.", Toast.LENGTH_LONG).show()
                    vm.screen = Screen.Notes
                    return@LaunchedEffect
                }
                Stickies.showAll(this@MainActivity)
            } else {
                Stickies.open(this@MainActivity, req.id)
            }
            // From Obsidian: go back there, with the sticky floating on top.
            if (req.fromLink) moveTaskToBack(true)
        }
        if (allowed) return
        fun fallback() {
            vm.floatRequest = null
            if (!req.showAll) vm.screen = Screen.Editor(req.id) else vm.screen = Screen.Notes
        }
        AlertDialog(
            onDismissRequest = { fallback() },
            title = { Text("Show stickies over other apps?") },
            text = {
                Text(
                    if (asked) "Turn on \"Display over other apps\" (on Xiaomi phones: \"Display pop-up windows\") for Vault Stickies, then come back."
                    else "Floating stickies stay on screen over other apps, like the desktop sticky windows. Android needs the \"Display over other apps\" permission for this.",
                )
            },
            confirmButton = {
                TextButton(onClick = { asked = true; startActivity(Stickies.permissionIntent(this@MainActivity)) }) { Text("Open settings") }
            },
            dismissButton = {
                TextButton(onClick = { fallback() }) { Text(if (req.showAll) "Not now" else "Open in app") }
            },
        )
    }
}
