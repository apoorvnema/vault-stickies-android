package app.vaultstickies.float

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.ui.FormatBar
import app.vaultstickies.ui.LineEditor
import app.vaultstickies.ui.Paper
import app.vaultstickies.ui.paperOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** A floating sticky: title bar (drag to move, double-tap to roll up), live editor, resize grip. */
@Composable
internal fun FloatingSticky(s: StickyService.Sticky) {
    val p = paperOf(s.color)
    var menu by remember { mutableStateOf(false) }

    // Autosave shortly after typing stops.
    LaunchedEffect(s.loaded) {
        if (!s.loaded) return@LaunchedEffect
        snapshotFlow { s.body() to s.color }.collectLatest {
            delay(800)
            s.save(finalize = false, typing = true)
        }
    }

    val shape = RoundedCornerShape(10.dp)
    Column(
        // Rolled up, the window wraps its content: fill only the width then.
        Modifier.padding(6.dp).then(if (s.collapsed) Modifier.fillMaxWidth() else Modifier.fillMaxSize()).shadow(8.dp, shape).clip(shape).background(p.paper)
            .border(1.dp, p.bar, shape),
    ) {
        Bar(s, p, onMenu = { menu = !menu })
        if (s.collapsed) return@Column
        if (menu) Menu(s, p, close = { menu = false })

        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (!s.loaded) return@Column
                val style = TextStyle(fontSize = 15.sp, color = p.ink, lineHeight = 21.sp)
                if (s.rawMode) {
                    BasicTextField(
                        value = s.raw, onValueChange = { s.raw = it },
                        textStyle = style.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        cursorBrush = SolidColor(p.ink), modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    s.state.lines.forEach { l ->
                        key(l.key) { LineEditor(s.state, l, p, style, onSource = { setSource(s, true) }) }
                    }
                    Box(Modifier.fillMaxWidth().height(60.dp).clickable { s.state.focusEnd() })
                }
            }
            ResizeGrip(s, p, Modifier.align(Alignment.BottomEnd))
        }
        if (s.editing) FormatBar(s.state, p, s.rawMode, onSource = { setSource(s, !s.rawMode) })
    }
}

private fun setSource(s: StickyService.Sticky, on: Boolean) {
    if (on == s.rawMode) return
    if (on) s.raw = androidx.compose.ui.text.input.TextFieldValue(s.state.body()) else s.state.load(s.raw.text)
    s.rawMode = on
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Bar(s: StickyService.Sticky, p: Paper, onMenu: () -> Unit) {
    // Raw screen coordinates: the window moves under the finger, so local ones would drift.
    var start by remember { mutableStateOf(Offset.Zero) }
    var from by remember { mutableStateOf(0 to 0) }
    var lastUp by remember { mutableStateOf(0L) }
    var moved by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(p.bar).height(40.dp).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarButton(Icons.Filled.Add, "New sticky", p) { s.newSticky() }
        Box(
            Modifier.weight(1f).fillMaxSize().pointerInteropFilter { e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { start = Offset(e.rawX, e.rawY); from = s.params.x to s.params.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val d = Offset(e.rawX, e.rawY) - start
                        if (d.getDistance() > 12f) moved = true
                        if (moved) s.moveBy(d.x, d.y, from.first, from.second)
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) s.keepGeom()
                        else if (e.eventTime - lastUp < 350) { s.toggleCollapsed(); lastUp = 0 } else lastUp = e.eventTime
                    }
                }
                true
            },
            contentAlignment = Alignment.CenterStart,
        ) {
            val title = NoteFormat.titleOf(s.body(), "")
            Text(
                title.ifEmpty { if (s.id == null) "New sticky" else NoteFormat.stem(s.id!!) },
                color = p.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        BarButton(if (s.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (s.pinned) "Unpin" else "Pin", p) { s.togglePin(!s.pinned) }
        BarButton(Icons.Filled.Remove, if (s.collapsed) "Expand" else "Roll up", p) { s.toggleCollapsed() }
        BarButton(Icons.Filled.MoreVert, "Menu", p, onMenu)
        BarButton(Icons.Filled.Close, "Close sticky", p) { s.close() }
    }
}

@Composable
private fun BarButton(icon: ImageVector, desc: String, p: Paper, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = p.ink, modifier = Modifier.size(18.dp))
    }
}

/** The ⋮ menu, drawn inside the sticky: colors, Notes list, Delete. */
@Composable
private fun Menu(s: StickyService.Sticky, p: Paper, close: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(p.bar).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NoteFormat.COLORS.forEach { c ->
                Box(
                    Modifier.size(24.dp).clip(CircleShape).background(paperOf(c).swatch)
                        .border(if (c == s.color) 2.dp else 1.dp, if (c == s.color) p.ink else p.faint.copy(alpha = 0.3f), CircleShape)
                        .clickable { s.color = c; close() },
                )
            }
        }
        MenuRow(Icons.AutoMirrored.Outlined.List, "Notes list", p) { close(); s.openApp() }
        MenuRow(Icons.Outlined.Delete, "Delete note", p) { close(); s.delete() }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, p: Paper, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.ink, modifier = Modifier.size(18.dp))
        Text(label, color = p.ink, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ResizeGrip(s: StickyService.Sticky, p: Paper, modifier: Modifier) {
    var start by remember { mutableStateOf(Offset.Zero) }
    var from by remember { mutableStateOf(0 to 0) }
    Canvas(
        modifier.size(28.dp).pointerInteropFilter { e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { start = Offset(e.rawX, e.rawY); from = s.params.width to s.params.height }
                MotionEvent.ACTION_MOVE -> { val d = Offset(e.rawX, e.rawY) - start; s.resizeBy(d.x, d.y, from.first, from.second) }
                MotionEvent.ACTION_UP -> s.keepGeom()
            }
            true
        },
    ) {
        val c = p.faint.copy(alpha = 0.6f)
        val w = size.width; val h = size.height
        for (i in 1..3) {
            val d = i * w / 4.5f
            drawLine(c, Offset(w - d, h - 4f), Offset(w - 4f, h - d), strokeWidth = 2.5f)
        }
    }
}
