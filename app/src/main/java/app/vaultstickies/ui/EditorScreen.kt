package app.vaultstickies.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vaultstickies.MainViewModel
import app.vaultstickies.Screen
import app.vaultstickies.note.NoteFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import androidx.compose.runtime.mutableIntStateOf
import app.vaultstickies.sync.CloudSync

@Composable
fun EditorScreen(vm: MainViewModel, screen: Screen.Editor) {
    val handle = remember(screen.key) { MainViewModel.EditorHandle(screen.id) }
    val state = remember(screen.key) { EditorState() }
    var loaded by remember(screen.key) { mutableStateOf(false) }
    var color by remember(screen.key) { mutableStateOf("yellow") }
    var pinned by remember(screen.key) { mutableStateOf(false) }
    var updated by remember(screen.key) { mutableStateOf("") }
    var rawMode by remember(screen.key) { mutableStateOf(false) }
    var rawText by remember(screen.key) { mutableStateOf(TextFieldValue("")) }
    var showColors by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var saved by remember(screen.key) { mutableStateOf("" to "") }
    /** The note as it was last seen in its file, to notice changes made elsewhere. */
    var disk by remember(screen.key) { mutableStateOf<Pair<String, String>?>(null) }
    /** Saves started here whose result isn't in [disk] yet. */
    var ownWrites by remember(screen.key) { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()

    fun body() = if (rawMode) rawText.text.trimEnd() else state.body()

    fun save(finalize: Boolean, typing: Boolean = false): Job? {
        if (!loaded) return null
        val b = body()
        if (!finalize && saved == (b to color)) return null
        saved = b to color
        val job = vm.saveNote(handle, b, color, pinned, finalize, typing)
        if (!finalize) {
            ownWrites++
            scope.launch {
                try {
                    job.join()
                    val id = handle.id
                    val n = if (id != null) runCatching { vm.vault.read(id) }.getOrNull() else null
                    if (n != null) disk = n.body to n.color
                } finally { ownWrites-- }
            }
        }
        return job
    }

    fun setSource(on: Boolean) {
        if (on == rawMode) return
        if (on) rawText = TextFieldValue(state.body()) else state.load(rawText.text)
        rawMode = on
    }

    // Leaving the editor (back, or a widget opening another note) saves the note
    // for good: a new note left empty is dropped, a placeholder name is replaced.
    fun close() {
        vm.screen = Screen.Notes
    }
    DisposableEffect(screen.key) {
        onDispose { save(finalize = true) }
    }

    LaunchedEffect(screen.key) {
        val id = screen.id
        if (id != null) {
            val n = runCatching { vm.vault.read(id) }.getOrNull()
            if (n == null) {
                vm.error = "Couldn't find that note."
                vm.screen = Screen.Notes
                return@LaunchedEffect
            }
            state.load(n.body)
            color = n.color; pinned = n.pinned; updated = n.updated
            saved = n.body to n.color
            disk = saved
        } else {
            state.load(if (screen.checklist) "- [ ] " else "")
            saved = "" to color
            state.focusEnd()
        }
        loaded = true
    }

    // Autosave shortly after typing stops.
    LaunchedEffect(screen.key, loaded) {
        if (!loaded) return@LaunchedEffect
        snapshotFlow { body() to color }.collectLatest {
            delay(800)
            save(finalize = false, typing = true)
        }
    }

    // Changes made elsewhere (the desktop, Obsidian, a sync) show up while the
    // note is open: checked when a sync finishes and every 2 s.
    LaunchedEffect(screen.key, loaded) {
        if (!loaded) return@LaunchedEffect
        val ticks = flow { while (true) { emit(Unit); delay(2_000) } }
        merge(ticks, CloudSync.changes.drop(1).map { }).collect {
            if (ownWrites > 0) return@collect
            val id = handle.id ?: return@collect
            val n = runCatching { vm.vault.read(id) }.getOrNull() ?: return@collect
            if (ownWrites > 0 || handle.id != id) return@collect
            val now = n.body to n.color
            val seen = disk
            disk = now
            if (seen == null || now == seen) return@collect
            val local = body() to color
            if (local == now) { saved = now; return@collect }
            if (local == saved) {
                // Nothing typed here since the last save: show the new version.
                if (rawMode) rawText = TextFieldValue(n.body) else state.load(n.body)
                color = n.color; pinned = n.pinned; updated = n.updated
                saved = now
            } else {
                // Edited on both sides: keep typing here, save theirs as its own note.
                runCatching { vm.vault.create(n.color, n.body) }
                vm.refresh()
                vm.error = "This note was also changed on another device. That version was saved as a separate note."
            }
        }
    }

    // Save when the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, screen.key) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && save(finalize = false) == null) vm.refreshWidgets() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    BackHandler { if (state.slash != null) state.slash = null else close() }

    val p = paperOf(color)
    // The note's color runs behind the status bar: light icons on a charcoal note.
    val view = LocalView.current
    DisposableEffect(view, p) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = p.paper.luminance() > 0.5f
        onDispose { bars?.isAppearanceLightStatusBars = true }
    }
    Column(Modifier.fillMaxSize().background(p.paper).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(p.bar).padding(horizontal = 4.dp)) {
            IconButton(onClick = { close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = p.ink) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                pinned = !pinned
                if (handle.id != null) vm.setPinned(handle, pinned)
            }) {
                Icon(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (pinned) "Unpin" else "Pin", tint = p.ink)
            }
            IconButton(onClick = { showColors = !showColors }) { Icon(Icons.Outlined.Palette, "Color", tint = p.ink) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More", tint = p.ink) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (rawMode) "Live preview" else "Markdown source") }, onClick = { menu = false; setSource(!rawMode) })
                    DropdownMenuItem(text = { Text("Open as sticky") }, onClick = {
                        menu = false
                        // Save first, so the sticky opens with this text.
                        val job = save(finalize = true)
                        loaded = false
                        scope.launch {
                            job?.join()
                            val id = handle.id
                            vm.screen = Screen.Notes
                            if (id != null) vm.float(id)
                        }
                    })
                    DropdownMenuItem(text = { Text("Notes list") }, onClick = { menu = false; close() })
                    DropdownMenuItem(text = { Text("Delete note") }, onClick = {
                        menu = false
                        loaded = false // nothing more to save
                        vm.delete(handle)
                        vm.screen = Screen.Notes
                    })
                }
            }
        }

        if (showColors) {
            Row(Modifier.fillMaxWidth().background(p.bar).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NoteFormat.COLORS.forEach { c ->
                    val cp = paperOf(c)
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(cp.swatch)
                            .border(if (c == color) 2.dp else 1.dp, if (c == color) p.ink else p.faint.copy(alpha = 0.3f), CircleShape)
                            .clickable { color = c; showColors = false },
                    )
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (!loaded) return@Column
            val textStyle = TextStyle(fontSize = 16.sp, color = p.ink, lineHeight = 23.sp)
            if (rawMode) {
                BasicTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    textStyle = textStyle.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                    cursorBrush = SolidColor(p.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 300.dp),
                )
            } else {
                state.lines.forEachIndexed { i, l ->
                    key(l.key) { LineEditor(state, l, p, textStyle, onSource = { setSource(true) }) }
                }
                // Tapping below the text puts the cursor at the end.
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 160.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.focusEnd() },
                )
            }
        }

        FormatBar(state, p, rawMode, onSource = { setSource(!rawMode) })
        Text(
            if (updated.isNotEmpty()) "Edited $updated" else "",
            color = p.faint, fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().background(p.bar).padding(bottom = 4.dp),
        )
    }
}

/** Bold, italic, strike, highlight, code, lists, indent and Markdown source, like the desktop format bar. */
@Composable
internal fun FormatBar(state: EditorState, p: Paper, rawMode: Boolean, onSource: () -> Unit) {
    @Composable
    fun TextBtn(label: String, style: TextStyle, onClick: () -> Unit) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = !rawMode, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = style.copy(color = if (rawMode) p.faint else p.ink, fontSize = 17.sp)) }
    }

    @Composable
    fun IconBtn(icon: ImageVector, desc: String, on: Boolean = false, enabled: Boolean = !rawMode, onClick: () -> Unit) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (on) p.ink.copy(alpha = 0.12f) else Color.Transparent)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, desc, tint = if (enabled) p.ink else p.faint, modifier = Modifier.size(22.dp)) }
    }
    Row(
        Modifier.fillMaxWidth().background(p.bar).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextBtn("B", TextStyle(fontWeight = FontWeight.Bold)) { state.toggleMark("**") }
        TextBtn("I", TextStyle(fontStyle = FontStyle.Italic)) { state.toggleMark("*") }
        TextBtn("S", TextStyle(textDecoration = TextDecoration.LineThrough)) { state.toggleMark("~~") }
        TextBtn("H", TextStyle(background = Highlight)) { state.toggleMark("==") }
        TextBtn("<>", TextStyle(fontFamily = FontFamily.Monospace)) { state.toggleMark("`") }
        IconBtn(Icons.AutoMirrored.Filled.FormatListBulleted, "Bulleted list") { state.toggleKind(Kind.BULLET) }
        IconBtn(Icons.Outlined.CheckBox, "Checklist") { state.toggleKind(Kind.TASK) }
        IconBtn(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Outdent") { state.indent(-2) }
        IconBtn(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Indent") { state.indent(2) }
        Spacer(Modifier.width(8.dp))
        IconBtn(Icons.Filled.Code, "Markdown source", on = rawMode, enabled = true, onClick = onSource)
    }
}

@Composable
internal fun LineEditor(state: EditorState, l: EdLine, p: Paper, style: TextStyle, onSource: () -> Unit) {
    when (l.kind) {
        Kind.RULE -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                HorizontalDivider(Modifier.weight(1f), thickness = 1.5.dp, color = p.faint.copy(alpha = 0.5f))
                Icon(
                    Icons.Filled.Close, "Remove divider", tint = p.faint,
                    modifier = Modifier.padding(start = 6.dp).size(18.dp).clickable { state.remove(state.index(l.key)) },
                )
            }
            return
        }
        Kind.LINK -> {
            val (url, title) = l.link()
            LinkCard(
                url, title, p, compact = false,
                onTitle = { pv ->
                    // A pasted bare link is saved as [Page title](url) once its title is known.
                    if (l.fresh && pv.title.isNotEmpty()) {
                        l.fresh = false
                        val md = "[${pv.title.replace(Regex("[\\[\\]]"), "")}]($url)"
                        l.raw = md
                        l.value = TextFieldValue(md)
                    }
                },
                onRemove = { state.remove(state.index(l.key)) },
            )
            return
        }
        else -> {}
    }

    val fr = remember(l.key) { FocusRequester() }
    LaunchedEffect(state.pendingFocus) {
        if (state.pendingFocus == l.key) {
            runCatching { fr.requestFocus() }
            state.pendingFocus = null
        }
    }
    val isFocused = state.focused == l.key
    val done = l.kind == Kind.TASK && l.checked
    val lineStyle = when {
        l.kind == Kind.HEADING -> style.copy(
            fontWeight = FontWeight.Bold,
            fontSize = when (l.level) { 1 -> 22.sp; 2 -> 19.sp; else -> 17.sp },
            lineHeight = when (l.level) { 1 -> 30.sp; 2 -> 26.sp; else -> 24.sp },
        )
        done -> style.copy(color = p.faint, textDecoration = TextDecoration.LineThrough)
        else -> style
    }
    Box {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().padding(start = (l.indent.length * 8).dp, top = if (l.kind == Kind.HEADING) 4.dp else 0.dp),
        ) {
            when (l.kind) {
                Kind.TASK -> Icon(
                    if (l.checked) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                    if (l.checked) "Mark not done" else "Mark done",
                    tint = p.faint,
                    modifier = Modifier.padding(top = 1.dp, end = 8.dp).size(21.dp).clip(RoundedCornerShape(4.dp))
                        .clickable { state.toggleChecked(state.index(l.key)) },
                )
                Kind.BULLET -> Text("•", color = p.ink, fontSize = 17.sp, modifier = Modifier.width(18.dp))
                else -> {}
            }
            BasicTextField(
                value = l.value,
                onValueChange = { state.onChange(state.index(l.key), it) },
                textStyle = lineStyle,
                cursorBrush = SolidColor(p.ink),
                visualTransformation = LivePreview(p.ink, p.faint, if (isFocused) l.value.selection.start else null),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 2.dp)
                    .focusRequester(fr)
                    .onFocusChanged { if (it.isFocused) state.focused = l.key else if (state.focused == l.key) state.focused = null }
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            e.key == Key.Backspace && l.value.selection.collapsed && l.value.selection.start == 0 ->
                                state.backspaceAtStart(state.index(l.key))
                            e.key == Key.Tab -> { state.indent(if (e.isShiftPressed) -2 else 2); true }
                            e.isCtrlPressed && e.key == Key.B -> { state.toggleMark("**"); true }
                            e.isCtrlPressed && e.key == Key.I -> { state.toggleMark("*"); true }
                            e.isCtrlPressed && e.key == Key.T -> { state.toggleMark("~~"); true }
                            e.isCtrlPressed && e.key == Key.H -> { state.toggleMark("=="); true }
                            e.isCtrlPressed && e.key == Key.L -> { state.toggleKind(Kind.TASK); true }
                            e.isCtrlPressed && e.key == Key.M -> { onSource(); true }
                            else -> false
                        }
                    },
            )
            if (isFocused && l.kind == Kind.TASK) {
                Icon(
                    Icons.Filled.Close, "Remove item", tint = p.faint,
                    modifier = Modifier.padding(start = 6.dp, top = 2.dp).size(20.dp).clickable { state.remove(state.index(l.key)) },
                )
            }
        }
        val items = if (state.slash?.first == l.key) state.slashItems() else emptyList()
        DropdownMenu(
            expanded = items.isNotEmpty(),
            onDismissRequest = { state.slash = null },
            properties = PopupProperties(focusable = false),
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.label, modifier = Modifier.weight(1f))
                            Text(item.hint, fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(start = 16.dp))
                        }
                    },
                    onClick = { if (state.applySlash(item)) onSource() },
                )
            }
        }
    }
}
