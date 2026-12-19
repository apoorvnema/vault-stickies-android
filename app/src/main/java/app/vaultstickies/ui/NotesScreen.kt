package app.vaultstickies.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import app.vaultstickies.data.Note
import kotlinx.coroutines.delay
import app.vaultstickies.MainViewModel
import app.vaultstickies.Screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(vm: MainViewModel, onPickFolder: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val drag = remember { BoardDrag() }
    // While a card is dragged the board shows the drag's working order.
    val visible = drag.board ?: vm.visibleNotes()
    val pinned = visible.filter { it.pinned }
    val others = visible.filter { !it.pinned }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val gridState = rememberLazyStaggeredGridState()
    val haptic = LocalHapticFeedback.current
    val canDrag = vm.query.isEmpty()
    var menu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.undoTrash) {
        if (vm.undoTrash == null) return@LaunchedEffect
        val r = snack.showSnackbar("Note moved to Trash", actionLabel = "Undo", duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) vm.undoDelete() else vm.undoTrash = null
    }
    fun actions(id: String) = CardActions(
        onPin = { vm.setPinned(id, it) },
        onColor = { vm.setColor(id, it) },
        onDelete = { vm.delete(id) },
        onFloat = { vm.float(id) },
        menuOpen = menuFor == id,
        onMenu = { menuFor = if (it) id else null },
    )

    // Long-press a card and move it to reorder, or into the other section to
    // pin or unpin it, like the desktop board. A long press without moving
    // opens the card's menu instead.
    fun Modifier.draggableCard(n: Note): Modifier = if (!canDrag) this else this
        .zIndex(if (drag.id == n.id) 1f else 0f)
        .graphicsLayer {
            if (drag.id == n.id) {
                val cur = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == n.id }?.offset
                if (cur != null) {
                    translationX = drag.start.x + drag.total.x - cur.x
                    translationY = drag.start.y + drag.total.y - cur.y
                }
                scaleX = 1.04f; scaleY = 1.04f
                shadowElevation = 16f
                shape = RoundedCornerShape(12.dp)
                clip = false
            }
        }
        .pointerInput(n.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { touch ->
                    val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == n.id } ?: return@detectDragGesturesAfterLongPress
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    drag.begin(n.id, info.offset.toOffset(), touch, vm.notes)
                },
                onDrag = { change, amount ->
                    change.consume()
                    drag.total += amount
                    drag.hover(gridState)
                },
                onDragEnd = {
                    val board = drag.board
                    val id = drag.id
                    if (board != null && id != null) {
                        if (drag.total.getDistance() < 24f && drag.order == vm.notes.map { it.id to it.pinned }) {
                            menuFor = id
                        } else {
                            vm.reorder(board, id, board.first { it.id == id }.pinned)
                        }
                    }
                    drag.end()
                },
                onDragCancel = { drag.end() },
            )
        }

    // Scroll when a dragged card is held near the top or bottom edge.
    LaunchedEffect(drag.id) {
        if (drag.id == null) return@LaunchedEffect
        while (drag.id != null) {
            val li = gridState.layoutInfo
            // Follow the finger, not the card: a tall card can reach both edges.
            val finger = drag.start.y + drag.touch.y + drag.total.y
            val edge = 140f
            val step = when {
                drag.total.getDistance() < 24f -> 0f
                finger < li.viewportStartOffset + edge -> -18f
                finger > li.viewportEndOffset - edge -> 18f
                else -> 0f
            }
            if (step != 0f && gridState.scrollBy(step) != 0f) drag.hover(gridState)
            delay(16)
        }
    }


    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        floatingActionButton = {
            FloatingActionButton(onClick = { vm.screen = Screen.Editor(null) }, containerColor = MaterialTheme.colorScheme.primaryContainer) {
                Icon(Icons.Filled.Add, "New note")
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // Keep-style rounded search bar.
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).height(52.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                    if (searching) {
                        IconButton(onClick = { searching = false; vm.query = "" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") }
                    } else {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Search") }
                    }
                    Box(Modifier.weight(1f)) {
                        if (vm.query.isEmpty()) {
                            Text(
                                "Search your stickies",
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                modifier = Modifier.clickable { searching = true },
                            )
                        }
                        BasicTextField(
                            value = vm.query,
                            onValueChange = { vm.query = it; searching = true },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (vm.query.isNotEmpty()) {
                        IconButton(onClick = { vm.query = "" }) { Icon(Icons.Filled.Close, "Clear") }
                    } else if (!searching) {
                        vm.sync?.let { SyncButton(vm, it) }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Refresh") }, onClick = { menu = false; vm.refresh() })
                            DropdownMenuItem(text = { Text("Show stickies") }, onClick = { menu = false; vm.floatRequest = MainViewModel.FloatRequest(null, showAll = true) })
                            DropdownMenuItem(text = { Text("New sticky") }, onClick = { menu = false; vm.float(null) })
                            DropdownMenuItem(text = { Text("Trash") }, onClick = { menu = false; vm.openTrash() })
                            DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; vm.screen = Screen.Settings })
                            DropdownMenuItem(text = { Text("Pick a folder") }, onClick = { menu = false; onPickFolder() })
                            if (!vm.vault.usesAppStorage) {
                                DropdownMenuItem(text = { Text("Use app storage") }, onClick = { menu = false; vm.useAppStorage() })
                            }
                            DropdownMenuItem(
                                text = { Text("Notes in: ${vm.folderLabel}", style = MaterialTheme.typography.bodySmall) },
                                onClick = { menu = false },
                                enabled = false,
                            )
                        }
                    }
                }
            }

            vm.update?.let { r ->
                if (!vm.updateBannerHidden) UpdateBanner(vm, r.version)
            }
            PullToRefreshBox(isRefreshing = vm.loading, onRefresh = {
                vm.refresh()
                // Pulling also syncs, like tapping Sync (even over a stalled "Syncing…").
                vm.sync?.let { startSync(ctx, vm, it) }
            }, modifier = Modifier.fillMaxSize()) {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Adaptive(160.dp),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 96.dp),
                    verticalItemSpacing = 8.dp,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (vm.query.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "composer") {
                            Composer(
                                onText = { vm.screen = Screen.Editor(null) },
                                onChecklist = { vm.screen = Screen.Editor(null, checklist = true) },
                            )
                        }
                    }
                    val dragging = drag.id != null
                    if (pinned.isNotEmpty() || dragging) {
                        item(span = StaggeredGridItemSpan.FullLine, key = H_PINNED) {
                            if (pinned.isEmpty()) PinZone() else SectionLabel("PINNED")
                        }
                        items(pinned, key = { it.id }) { n ->
                            NoteCard(
                                n, onOpen = { vm.screen = Screen.Editor(n.id) }, onToggle = { l, t -> vm.toggleTask(n.id, l, t) },
                                actions = actions(n.id),
                                modifier = (if (drag.id == n.id) Modifier else Modifier.animateItem()).draggableCard(n),
                            )
                        }
                        if (others.isNotEmpty() || dragging) item(span = StaggeredGridItemSpan.FullLine, key = H_OTHERS) { SectionLabel("OTHERS") }
                    }
                    items(others, key = { it.id }) { n ->
                        NoteCard(
                            n, onOpen = { vm.screen = Screen.Editor(n.id) }, onToggle = { l, t -> vm.toggleTask(n.id, l, t) },
                            actions = actions(n.id),
                            modifier = (if (drag.id == n.id) Modifier else Modifier.animateItem()).draggableCard(n),
                        )
                    }
                    if (visible.isEmpty() && !vm.loading) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "empty") {
                            Text(
                                if (vm.query.isEmpty()) "Notes you add appear here" else "No matching notes",
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                modifier = Modifier.padding(32.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val H_PINNED = "h-pinned"
private const val H_OTHERS = "h-others"

/** A card being dragged on the board, and the order the board would have if it were dropped now. */
private class BoardDrag {
    var id by mutableStateOf<String?>(null)
    /** The card's position when the drag began, in grid viewport coordinates. */
    var start = Offset.Zero
    /** Where the finger is on the card. */
    var touch = Offset.Zero
    var total by mutableStateOf(Offset.Zero)
    var board by mutableStateOf<List<Note>?>(null)
    /** The order before the drag, to tell a plain long press from a move. */
    var order: List<Pair<String, Boolean>> = emptyList()

    fun begin(id: String, at: Offset, touch: Offset, notes: List<Note>) {
        this.id = id; start = at; this.touch = touch; total = Offset.Zero
        board = notes; order = notes.map { it.id to it.pinned }
    }

    private var lastHit: Any? = null

    fun end() { id = null; board = null; total = Offset.Zero; lastHit = null }

    /** Moves the dragged card to the place under its center. */
    fun hover(grid: LazyStaggeredGridState) {
        val id = id ?: return
        val list = board ?: return
        val items = grid.layoutInfo.visibleItemsInfo
        // The place under the finger (a tall card's center can be off screen).
        val c = start + total + touch
        val hit = items.firstOrNull {
            it.key != id && c.x >= it.offset.x && c.x < it.offset.x + it.size.width &&
                c.y >= it.offset.y && c.y < it.offset.y + it.size.height
        }
        // Swap once per card entered: after a swap the displaced card can land
        // under the finger, and swapping back would make the cards flicker.
        if (hit?.key == lastHit) return
        lastHit = hit?.key
        if (hit == null) return
        val moving = list.first { it.id == id }
        val rest = list.filter { it.id != id }
        val next = when (val k = hit.key) {
            // Over a section label: go to the start of that section.
            H_PINNED -> listOf(moving.copy(pinned = true)) + rest
            H_OTHERS -> rest.filter { it.pinned } + moving.copy(pinned = false) + rest.filter { !it.pinned }
            else -> {
                val target = rest.firstOrNull { it.id == k } ?: return
                val ti = rest.indexOf(target)
                // Take the target's place: before it when coming from later in the list.
                val from = list.indexOf(moving)
                val at = if (from > list.indexOf(target)) ti else ti + 1
                rest.subList(0, at) + moving.copy(pinned = target.pinned) + rest.subList(at, rest.size)
            }
        }
        // Pinned notes stay first, as on the board.
        val sorted = next.filter { it.pinned } + next.filter { !it.pinned }
        if (sorted.map { it.id to it.pinned } != list.map { it.id to it.pinned }) board = sorted
    }
}

/** Shown while dragging when nothing is pinned: drop a card here to pin it. */
@Composable
private fun PinZone() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(64.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("Drop here to pin", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 2.dp),
    )
}

/** The "Take a note…" bar. */
@Composable
private fun Composer(onText: () -> Unit, onChecklist: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Row(Modifier.clickable(onClick = onText).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Take a note…", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), modifier = Modifier.weight(1f))
            IconButton(onClick = onChecklist) { Icon(Icons.Outlined.CheckBox, "New checklist") }
        }
    }
}

@Composable
fun SetupScreen(onAppStorage: () -> Unit, onPick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Vault Stickies", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Where should your notes live? They are plain Markdown files either way.",
            modifier = Modifier.padding(vertical = 16.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        )
        androidx.compose.material3.Button(onClick = onAppStorage, modifier = Modifier.fillMaxWidth()) { Text("Use app storage") }
        Text(
            "Notes stay in this app. No other app needed.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
        )
        androidx.compose.material3.OutlinedButton(onClick = onPick, modifier = Modifier.fillMaxWidth()) { Text("Pick a folder") }
        Text(
            "For example your Obsidian vault's Sticky folder, to share notes with the desktop app through your vault sync. " +
                "Picking the vault itself uses its Sticky folder.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text("You can change this later from the ⋮ menu.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 20.dp))
    }
}


/**
 * Asks Obsidian to run Remotely Save. With `back=1` the bridge plugin (1.2.0+)
 * opens Vault Stickies again when the sync ends, so Obsidian only flashes by.
 * Returns false if nothing was started.
 */
private fun startSync(ctx: android.content.Context, vm: MainViewModel, s: app.vaultstickies.data.SyncStatus): Boolean {
    if (s.app) {
        // The app syncs by itself: no Obsidian needed.
        vm.syncNow()
        return true
    }
    val vault = s.vault
    if (vault.isNullOrEmpty()) {
        android.widget.Toast.makeText(ctx, "Sync needs Obsidian with the Vault Stickies Bridge plugin.", android.widget.Toast.LENGTH_LONG).show()
        return false
    }
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(app.vaultstickies.data.SyncStatus.syncLink(vault)))
    return try {
        ctx.startActivity(intent)
        vm.syncAsked = System.currentTimeMillis()
        true
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(ctx, "Obsidian isn't installed.", android.widget.Toast.LENGTH_LONG).show()
        false
    }
}

/**
 * Shows when the notes last synced. With the app's own sync, a tap syncs now;
 * otherwise it opens Obsidian to run Remotely Save, as on the desktop
 * (Android won't let Obsidian sync in the background).
 */
@Composable
private fun SyncButton(vm: MainViewModel, s: app.vaultstickies.data.SyncStatus) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    val busy = s.running(now) || s.waiting(vm.syncAsked, now)
    // Re-read the report: often while a sync is awaited, otherwise to keep "N min ago" current.
    LaunchedEffect(busy) {
        while (true) {
            kotlinx.coroutines.delay(if (busy) 4_000 else 30_000)
            vm.loadSync().join()
            now = System.currentTimeMillis()
        }
    }
    val failed = !busy && s.failed()
    val spin = if (busy) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "sync")
        t.animateFloat(
            0f, 360f,
            androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1200, easing = androidx.compose.animation.core.LinearEasing)),
            label = "spin",
        ).value
    } else 0f
    val tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            // Always tappable: a sync Obsidian started in the background stalls there
            // (Android pauses it), and opening Obsidian is what lets it finish.
            .clickable { if (startSync(ctx, vm, s)) now = vm.syncAsked }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Icon(
            if (failed) Icons.Filled.SyncProblem else Icons.Filled.Sync,
            if (s.app) "Sync now" else "Sync with Obsidian",
            tint = tint,
            modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = -spin },
        )
        Spacer(Modifier.width(4.dp))
        Text(s.text(now, vm.syncAsked), style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
    }
}


/** "Version X is available" under the search bar, like the desktop's update notice. */
@Composable
private fun UpdateBanner(vm: MainViewModel, version: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Version $version is available", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (vm.updateProgress == null) {
                    androidx.compose.material3.TextButton(onClick = { vm.updateBannerHidden = true }) { Text("Later") }
                    androidx.compose.material3.TextButton(onClick = { vm.installUpdate() }) { Text("Update") }
                }
            }
            vm.updateProgress?.let { p ->
                androidx.compose.material3.LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 6.dp))
            }
            vm.updateMessage?.takeIf { vm.updateProgress == null && (it.startsWith("Download") || it.startsWith("Couldn't open")) }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
    }
    InstallPermissionDialog(vm)
}
