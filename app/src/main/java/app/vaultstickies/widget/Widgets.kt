package app.vaultstickies.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.CheckboxDefaults
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.vaultstickies.MainActivity
import app.vaultstickies.data.Vault
import app.vaultstickies.ui.MdLine
import app.vaultstickies.ui.Paper
import app.vaultstickies.ui.hostOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared pieces for both widgets. */
object Widgets {
    /** Bumped to make widgets reload their notes. */
    val REV = longPreferencesKey("rev")
    /** The note a single-note widget shows. */
    val NOTE_ID = stringPreferencesKey("note_id")
    /** Which notes a list widget shows: [Filter] name. */
    val FILTER = stringPreferencesKey("filter")

    enum class Filter(val title: String, val label: String, val empty: String) {
        ALL("Stickies", "All notes", "No notes yet. Tap + to add one."),
        PINNED("Pinned", "Pinned notes only", "No pinned notes."),
        OTHERS("Stickies", "Unpinned notes only", "No unpinned notes.");

        fun keep(n: app.vaultstickies.data.Note) = when (this) { ALL -> true; PINNED -> n.pinned; OTHERS -> !n.pinned }

        companion object {
            fun of(s: String?) = entries.firstOrNull { it.name == s } ?: ALL
        }
    }

    /** Rounded backgrounds that also work before Android 12. */
    fun paperRes(color: String) = when (color) {
        "green" -> app.vaultstickies.R.drawable.paper_green
        "pink" -> app.vaultstickies.R.drawable.paper_pink
        "purple" -> app.vaultstickies.R.drawable.paper_purple
        "blue" -> app.vaultstickies.R.drawable.paper_blue
        "gray" -> app.vaultstickies.R.drawable.paper_gray
        "charcoal" -> app.vaultstickies.R.drawable.paper_charcoal
        else -> app.vaultstickies.R.drawable.paper_yellow
    }

    const val TAG = "VaultStickiesWidget"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null

    /** How long typing must pause before widgets show it. */
    private const val TYPING_PAUSE_MS = 3_000L

    /** Refreshes the widgets once no further call came for a moment: for saves while typing. */
    @Synchronized
    fun refreshSoon(context: Context) {
        val app = context.applicationContext
        pending?.cancel()
        pending = scope.launch {
            delay(TYPING_PAUSE_MS)
            refreshAll(app)
        }
    }

    /**
     * Updates the widgets whose content changed, e.g. after the app or a
     * widget changed a note, and the [force]d one in any case.
     */
    suspend fun refreshAll(context: Context, force: GlanceId? = null) {
        val mgr = GlanceAppWidgetManager(context)
        for (w in listOf(NotesWidget(), SingleNoteWidget())) {
            val ids = attempt("find widgets") { mgr.getGlanceIds(w.javaClass) } ?: continue
            for (id in ids) attempt("refresh a widget") {
                if (id != force && !w.changed(context, id)) return@attempt
                updateAppWidgetState(context, id) { it[REV] = System.currentTimeMillis() }
                w.update(context, id)
            }
        }
    }

    /** One widget's failure must not stop the others, but it is logged. */
    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't $what", e)
        null
    }

    // What each widget shows now, to leave it alone when that didn't change.

    private fun shownPrefs(c: Context) = c.getSharedPreferences("widgets_shown", Context.MODE_PRIVATE)

    fun shown(c: Context, appWidgetId: Int): Int? =
        shownPrefs(c).run { if (contains("$appWidgetId")) getInt("$appWidgetId", 0) else null }

    /** [content] is null when it isn't known what the widget shows. */
    fun setShown(c: Context, appWidgetId: Int, content: Int?) {
        if (shown(c, appWidgetId) == content) return
        shownPrefs(c).edit().run { if (content == null) remove("$appWidgetId") else putInt("$appWidgetId", content) }.apply()
    }

    fun openNote(context: Context, id: String): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            // A distinct data URI per note keeps each tap's intent separate.
            .setData(Uri.parse("vaultstickies://note/" + Uri.encode(id)))
            .putExtra(MainActivity.EXTRA_NOTE_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** The app's note board, for a tap on a widget's empty space. */
    fun openBoard(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("vaultstickies://board"))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun newNote(context: Context, checklist: Boolean = false): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("vaultstickies://new/" + if (checklist) "checklist" else "note"))
            .putExtra(MainActivity.EXTRA_NEW, true)
            .putExtra(MainActivity.EXTRA_CHECKLIST, checklist)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun color(c: Color) = ColorProvider(c)
}

val KEY_NOTE = ActionParameters.Key<String>("note")
val KEY_LINE = ActionParameters.Key<Int>("line")
val KEY_TEXT = ActionParameters.Key<String>("text")

/** Ticks a checklist item from a widget, then refreshes all widgets. */
class ToggleTaskAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[KEY_NOTE] ?: return
        val line = parameters[KEY_LINE] ?: return
        runCatching { Vault.get(context).toggleTask(id, line, parameters[KEY_TEXT]) }
        // Forced: the launcher has already flipped the box, also when the note didn't change.
        Widgets.refreshAll(context, force = glanceId)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Widgets.refreshAll(context, force = glanceId)
    }
}

/**
 * One Markdown line in a widget. Tasks get a real checkbox that can be ticked;
 * its text is separate, so a tap there opens the note like the rest of the card.
 */
@Composable
fun WidgetLine(noteId: String, line: MdLine, p: Paper, size: Float = 13f) {
    val ink = Widgets.color(p.ink)
    val faint = Widgets.color(p.faint)
    val style = TextStyle(color = ink, fontSize = size.sp)
    when (line) {
        is MdLine.Task -> if (line.text.length > WidgetFit.MAX_TASK) {
            Text((if (line.done) "☑ " else "☐ ") + WidgetFit.text(line.text), style = style, maxLines = 3)
        } else Row(
            GlanceModifier.fillMaxWidth().padding(start = (line.indent * 6).dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckBox(
                checked = line.done,
                onCheckedChange = actionRunCallback<ToggleTaskAction>(
                    actionParametersOf(KEY_NOTE to noteId, KEY_LINE to line.index, KEY_TEXT to line.text),
                ),
                colors = CheckboxDefaults.colors(checkedColor = faint, uncheckedColor = faint),
            )
            Text(
                WidgetFit.text(line.text),
                style = TextStyle(
                    color = if (line.done) faint else ink,
                    fontSize = size.sp,
                    textDecoration = if (line.done) TextDecoration.LineThrough else TextDecoration.None,
                ),
                maxLines = 3,
                modifier = GlanceModifier.defaultWeight(),
            )
        }
        is MdLine.Bullet -> Text("•  " + WidgetFit.text(line.text), style = style, maxLines = 3, modifier = GlanceModifier.padding(start = (line.indent * 6).dp))
        is MdLine.Numbered -> Text("${line.number}. " + WidgetFit.text(line.text), style = style, maxLines = 3)
        is MdLine.Heading -> Text(WidgetFit.text(line.text), style = TextStyle(color = ink, fontSize = (size + 2).sp, fontWeight = FontWeight.Bold), maxLines = 2)
        is MdLine.Link -> Text("🔗 " + line.title.ifEmpty { hostOf(line.url) }.take(WidgetFit.MAX_TEXT), style = TextStyle(color = ink, fontSize = size.sp, textDecoration = TextDecoration.Underline), maxLines = 1)
        is MdLine.Rule -> Spacer(GlanceModifier.height(6.dp))
        is MdLine.Blank -> Spacer(GlanceModifier.height(4.dp))
        is MdLine.Text -> Text(WidgetFit.text(line.text), style = style, maxLines = 4)
    }
}

/** The widget header: title, refresh, and "+" for a new note. */
@Composable
fun WidgetHeader(context: Context, title: String, onTitle: Intent? = null, subtitle: String? = null) {
    val ink = Widgets.color(Color(0xFF202124))
    Row(GlanceModifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // Only the title itself picks which notes to show; the rest of the
        // header, like the widget's other empty space, opens the board.
        Column(GlanceModifier.defaultWeight().clickable(actionStartActivity(Widgets.openBoard(context)))) {
            Text(
                title + if (onTitle != null) "  ▾" else "",
                style = TextStyle(color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
                modifier = if (onTitle != null) GlanceModifier.clickable(actionStartActivity(onTitle)) else GlanceModifier,
            )
            if (subtitle != null) Text(subtitle, style = TextStyle(color = Widgets.color(Color(0xFF5F6368)), fontSize = 11.sp), maxLines = 1)
        }
        IconBox(app.vaultstickies.R.drawable.ic_refresh, "Refresh", GlanceModifier.clickable(actionRunCallback<RefreshAction>()))
        Spacer(GlanceModifier.width(4.dp))
        IconBox(app.vaultstickies.R.drawable.ic_checklist, "New checklist", GlanceModifier.clickable(actionStartActivity(Widgets.newNote(context, checklist = true))))
        Spacer(GlanceModifier.width(4.dp))
        IconBox(app.vaultstickies.R.drawable.ic_add, "New note", GlanceModifier.clickable(actionStartActivity(Widgets.newNote(context))))
    }
}

@Composable
private fun IconBox(res: Int, desc: String, modifier: GlanceModifier) {
    Box(modifier.size(36.dp), contentAlignment = Alignment.Center) {
        androidx.glance.Image(ImageProvider(res), desc, modifier = GlanceModifier.size(22.dp))
    }
}

