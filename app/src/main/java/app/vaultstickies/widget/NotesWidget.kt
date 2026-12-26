package app.vaultstickies.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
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
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.vaultstickies.ConfigureActivity
import app.vaultstickies.MainActivity
import app.vaultstickies.data.Vault
import app.vaultstickies.ui.paperOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val WIDGET_BG = Color(0xFFFBFAF6)
private val MUTED = Color(0x99202124)

/** What a widget shows: notes, one note, or why there are none. */
sealed interface WidgetData {
    /** [sync] is the "Synced 5 min ago" line, when the vault has a sync report. */
    data class Notes(val notes: WidgetFit.Tiles, val sync: String? = null) : WidgetData
    data class One(val id: String, val color: String, val lines: WidgetFit.Lines) : WidgetData
    data class Message(val text: String) : WidgetData
}

private const val NO_FOLDER = "Open Vault Stickies to choose where notes are kept."

/** What both widgets share: loading before showing, and noticing what changed. */
abstract class StickyWidget : GlanceAppWidget() {
    // One size: neither layout depends on it, and Android gets a full copy of
    // the widget for every size.
    override val sizeMode = SizeMode.Single

    /** The part of a widget's state that decides what it shows. */
    protected abstract fun choice(state: Preferences): String?
    protected abstract suspend fun load(vault: Vault, choice: String?): WidgetData

    @Composable
    protected abstract fun Content(context: Context, data: WidgetData, choice: String?, configure: Intent)

    private suspend fun loadNow(context: Context, choice: String?): WidgetData = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val v = Vault.get(context)
        val data = if (!v.hasFolder()) WidgetData.Message(NO_FOLDER) else try {
            load(v, choice)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(Widgets.TAG, "Couldn't read notes", e)
            WidgetData.Message("Couldn't read notes.")
        }
        Log.i(Widgets.TAG, "${this@StickyWidget.javaClass.simpleName} loaded in ${System.currentTimeMillis() - start} ms")
        data
    }

    private suspend fun state(context: Context, id: GlanceId): Preferences =
        getAppWidgetState(context, PreferencesGlanceStateDefinition, id)

    private fun content(data: WidgetData, choice: String?) = (data to choice).hashCode()

    /** Whether the widget would show something else than it does now. */
    suspend fun changed(context: Context, id: GlanceId): Boolean {
        val shown = Widgets.shown(context, GlanceAppWidgetManager(context).getAppWidgetId(id)) ?: return true
        val choice = choice(state(context, id))
        return shown != content(loadNow(context, choice), choice)
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val configure = Intent(context, ConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .setData(android.net.Uri.parse("vaultstickies://configure/$appWidgetId"))
        // Loaded before anything is shown: until then the launcher keeps what
        // the widget showed last.
        val (firstChoice, firstRev) = state(context, id).let { choice(it) to it[Widgets.REV] }
        val first = loadNow(context, firstChoice)
        provideContent {
            val choice = choice(currentState())
            val rev = currentState(Widgets.REV)
            val data by produceState(first, choice, rev) {
                if (choice != firstChoice || rev != firstRev) value = loadNow(context, choice)
            }
            Content(context, data, choice, configure)
            val content = content(data, choice)
            SideEffect { Widgets.setShown(context, appWidgetId, content) }
        }
    }

    override fun onCompositionError(context: Context, glanceId: GlanceId, appWidgetId: Int, throwable: Throwable) {
        Log.e(Widgets.TAG, "Couldn't show ${javaClass.simpleName}", throwable)
        Widgets.setShown(context, appWidgetId, null)
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        Widgets.setShown(context, GlanceAppWidgetManager(context).getAppWidgetId(glanceId), null)
    }
}

/** Keep-style list widget: pinned and recent notes in their colors. */
class NotesWidget : StickyWidget() {
    override fun choice(state: Preferences) = state[Widgets.FILTER]

    override suspend fun load(vault: Vault, choice: String?): WidgetData {
        val filter = Widgets.Filter.of(choice)
        return WidgetData.Notes(WidgetFit.tiles(vault.list().filter(filter::keep)), vault.syncStatus()?.text(System.currentTimeMillis()))
    }

    @Composable
    override fun Content(context: Context, data: WidgetData, choice: String?, configure: Intent) {
        val filter = Widgets.Filter.of(choice)
        val board = actionStartActivity(Widgets.openBoard(context))
        // A tap on empty space (borders, gaps, below the notes) opens the board.
        Column(
            GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(app.vaultstickies.R.drawable.widget_bg))
                .clickable(board),
        ) {
            WidgetHeader(context, filter.title, onTitle = configure, subtitle = (data as? WidgetData.Notes)?.sync)
            when (data) {
                is WidgetData.Message -> MessageBox(data.text, GlanceModifier.clickable(actionStartActivity(Intent(context, MainActivity::class.java))))
                is WidgetData.Notes -> if (data.notes.tiles.isEmpty()) {
                    MessageBox(filter.empty, GlanceModifier.clickable(board))
                } else LazyColumn(GlanceModifier.fillMaxSize().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                    items(data.notes.tiles, itemId = { it.id.hashCode().toLong() }) { n ->
                        Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp).clickable(board)) { NoteTile(context, n) }
                    }
                    if (data.notes.hidden > 0) item(itemId = MORE_ID) {
                        MoreLine(data.notes.hidden, "note", GlanceModifier.clickable(board))
                    }
                }
                is WidgetData.One -> {}
            }
        }
    }
}

/** An id no note or line has: theirs fit in an Int. */
private const val MORE_ID = Long.MAX_VALUE

/** "3 more notes in the app", for what doesn't fit in a widget. */
@Composable
private fun MoreLine(count: Int, what: String, modifier: GlanceModifier, color: Color = MUTED) {
    Text(
        "$count more $what${if (count == 1) "" else "s"} in the app",
        style = TextStyle(color = Widgets.color(color), fontSize = 12.sp),
        modifier = modifier.fillMaxWidth().padding(6.dp),
    )
}

@Composable
fun MessageBox(text: String, modifier: GlanceModifier) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = TextStyle(color = Widgets.color(MUTED), fontSize = 13.sp))
    }
}

/** A colored note in a widget; tapping it opens the note in the app. */
@Composable
fun NoteTile(context: Context, n: WidgetFit.Tile) {
    val p = paperOf(n.color)
    Column(
        GlanceModifier.fillMaxWidth().background(ImageProvider(Widgets.paperRes(n.color))).padding(horizontal = 10.dp, vertical = 8.dp)
            .clickable(actionStartActivity(Widgets.openNote(context, n.id))),
    ) {
        if (n.pinned) Text("📌 Pinned", style = TextStyle(color = Widgets.color(p.faint), fontSize = 10.sp))
        if (n.lines.isEmpty()) Text("Empty note", style = TextStyle(color = Widgets.color(p.faint), fontSize = 13.sp))
        n.lines.forEach { WidgetLine(n.id, it, p) }
        if (n.more) Text("…", style = TextStyle(color = Widgets.color(p.faint), fontSize = 13.sp))
    }
}

class NotesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NotesWidget()
}

/** Keep-style single-note widget. The note is picked when the widget is added. */
class SingleNoteWidget : StickyWidget() {
    override fun choice(state: Preferences) = state[Widgets.NOTE_ID]

    override suspend fun load(vault: Vault, choice: String?): WidgetData {
        if (choice == null) return WidgetData.Message("Tap to choose a note.")
        val n = vault.read(choice) ?: return WidgetData.Message("This note was moved or deleted. Tap to choose another.")
        return WidgetData.One(n.id, n.color, WidgetFit.lines(n.body))
    }

    @Composable
    override fun Content(context: Context, data: WidgetData, choice: String?, configure: Intent) {
        when (data) {
            is WidgetData.Message -> Box(GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(app.vaultstickies.R.drawable.widget_bg))) {
                MessageBox(data.text, GlanceModifier.clickable(actionStartActivity(configure)))
            }
            is WidgetData.One -> {
                val p = paperOf(data.color)
                val open = actionStartActivity(Widgets.openNote(context, data.id))
                LazyColumn(
                    GlanceModifier.fillMaxSize().appWidgetBackground().background(ImageProvider(Widgets.paperRes(data.color))).padding(12.dp),
                ) {
                    items(data.lines.lines, itemId = { it.index.toLong() }) { l ->
                        Box(GlanceModifier.fillMaxWidth().clickable(open)) { WidgetLine(data.id, l, p, size = 14f) }
                    }
                    if (data.lines.hidden > 0) item(itemId = MORE_ID) {
                        MoreLine(data.lines.hidden, "line", GlanceModifier.clickable(open), p.faint)
                    }
                }
            }
            is WidgetData.Notes -> {}
        }
    }
}

class SingleNoteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SingleNoteWidget()
}
