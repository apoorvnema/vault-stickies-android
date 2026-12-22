package app.vaultstickies.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.vaultstickies.ConfigureActivity
import app.vaultstickies.MainActivity
import app.vaultstickies.data.Note
import app.vaultstickies.data.Vault
import app.vaultstickies.ui.MdLine
import app.vaultstickies.ui.shownLines
import app.vaultstickies.ui.paperOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val WIDGET_BG = Color(0xFFFBFAF6)
private val MUTED = Color(0x99202124)

/** What a widget shows: notes, or why there are none. */
sealed interface WidgetData {
    /** [sync] is the "Synced 5 min ago" line, when the vault has a sync report. */
    data class Notes(val notes: List<Note>, val sync: String? = null) : WidgetData
    data class Message(val text: String) : WidgetData
}

private suspend fun loadNotes(context: Context): WidgetData = withContext(Dispatchers.IO) {
    val v = Vault.get(context)
    if (!v.hasFolder()) return@withContext WidgetData.Message("Open Vault Stickies to choose where notes are kept.")
    runCatching { WidgetData.Notes(v.list(), v.syncStatus()?.text(System.currentTimeMillis())) }.getOrElse { WidgetData.Message("Couldn't read notes.") }
}

/** Keep-style list widget: pinned and recent notes in their colors. */
class NotesWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val first = loadNotes(context)
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val settings = Intent(context, ConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .setData(android.net.Uri.parse("vaultstickies://configure/$appWidgetId"))
        provideContent {
            val rev = currentState(Widgets.REV) ?: 0L
            val filter = Widgets.Filter.of(currentState(Widgets.FILTER))
            val data by produceState(first, rev) { if (rev != 0L) value = loadNotes(context) }
            val board = actionStartActivity(Widgets.openBoard(context))
            // A tap on empty space (borders, gaps, below the notes) opens the board.
            Column(
                GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(app.vaultstickies.R.drawable.widget_bg))
                    .clickable(board),
            ) {
                WidgetHeader(context, filter.title, onTitle = settings, subtitle = (data as? WidgetData.Notes)?.sync)
                when (val d = data) {
                    is WidgetData.Message -> MessageBox(d.text, GlanceModifier.clickable(actionStartActivity(Intent(context, MainActivity::class.java))))
                    is WidgetData.Notes -> {
                        val shown = d.notes.filter(filter::keep)
                        if (shown.isEmpty()) {
                            MessageBox(filter.empty, GlanceModifier.clickable(board))
                        } else LazyColumn(GlanceModifier.fillMaxSize().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                            items(shown.take(40), itemId = { it.id.hashCode().toLong() }) { n ->
                                Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp).clickable(board)) { NoteTile(context, n, maxLines = 6) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MessageBox(text: String, modifier: GlanceModifier) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = TextStyle(color = Widgets.color(MUTED), fontSize = 13.sp))
    }
}

/** A colored note in a widget; tapping it opens the note in the app. */
@Composable
fun NoteTile(context: Context, n: Note, maxLines: Int) {
    val p = paperOf(n.color)
    val lines = shownLines(n.body).dropWhile { it is MdLine.Blank }
    Column(
        GlanceModifier.fillMaxWidth().background(ImageProvider(Widgets.paperRes(n.color))).padding(horizontal = 10.dp, vertical = 8.dp)
            .clickable(actionStartActivity(Widgets.openNote(context, n.id))),
    ) {
        if (n.pinned) Text("📌 Pinned", style = TextStyle(color = Widgets.color(p.faint), fontSize = 10.sp))
        if (lines.isEmpty()) Text("Empty note", style = TextStyle(color = Widgets.color(p.faint), fontSize = 13.sp))
        lines.take(maxLines).forEach { WidgetLine(n.id, it, p) }
        if (lines.size > maxLines) Text("…", style = TextStyle(color = Widgets.color(p.faint), fontSize = 13.sp))
    }
}

class NotesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NotesWidget()
}

/** Keep-style single-note widget. The note is picked when the widget is added. */
class SingleNoteWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    private suspend fun load(context: Context, noteId: String?): Pair<Note?, String?> = withContext(Dispatchers.IO) {
        val v = Vault.get(context)
        when {
            !v.hasFolder() -> null to "Open Vault Stickies to choose where notes are kept."
            noteId == null -> null to "Tap to choose a note."
            else -> runCatching { v.read(noteId) }.getOrNull()?.let { it to null } ?: (null to "This note was moved or deleted. Tap to choose another.")
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val chooser = Intent(context, ConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .setData(android.net.Uri.parse("vaultstickies://configure/$appWidgetId"))
        provideContent {
            val noteId = currentState(Widgets.NOTE_ID)
            val rev = currentState(Widgets.REV) ?: 0L
            val data by produceState<Pair<Note?, String?>>(null to "Loading…", noteId, rev) { value = load(context, noteId) }
            val (note, message) = data
            if (note == null) {
                Box(GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(app.vaultstickies.R.drawable.widget_bg))) {
                    MessageBox(message ?: "", GlanceModifier.clickable(actionStartActivity(chooser)))
                }
            } else {
                val p = paperOf(note.color)
                val lines = shownLines(note.body).dropWhile { it is MdLine.Blank }
                LazyColumn(
                    GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(Widgets.paperRes(note.color))).padding(12.dp),
                ) {
                    items(lines, itemId = { it.index.toLong() }) { l ->
                        Box(GlanceModifier.fillMaxWidth().clickable(actionStartActivity(Widgets.openNote(context, note.id)))) {
                            WidgetLine(note.id, l, p, size = 14f)
                        }
                    }
                }
            }
        }
    }
}

class SingleNoteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SingleNoteWidget()
}
