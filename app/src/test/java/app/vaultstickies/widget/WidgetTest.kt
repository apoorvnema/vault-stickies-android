package app.vaultstickies.widget

import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.runComposition
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.work.Configuration
import androidx.work.WorkManager
import app.vaultstickies.data.Vault
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.util.ReflectionHelpers

/** The widgets as Android gets them: what they show first, and how large they are. */
@OptIn(ExperimentalGlanceApi::class)
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34], application = Application::class)
class WidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vault get() = Vault.get(app)

    @Before fun setUp() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        runBlocking { 
            vault.useAppStorage()
            vault.list().forEach { vault.delete(it.id) }
        }
    }

    private fun add(receiver: Class<out GlanceAppWidgetReceiver>): GlanceId {
        val info = AppWidgetProviderInfo().apply {
            provider = ComponentName(app, receiver)
            ReflectionHelpers.setField(this, "providerInfo", app.packageManager.getReceiverInfo(provider, 0))
        }
        val id = nextId++
        shadowOf(AppWidgetManager.getInstance(app)).run { addInstalledProvider(info); addBoundWidget(id, info) }
        return GlanceAppWidgetManager(app).getGlanceIdBy(id)
    }

    private suspend fun single(note: String) =
        add(SingleNoteWidgetReceiver::class.java).also { id -> updateAppWidgetState(app, id) { it[Widgets.NOTE_ID] = note } }

    /** The first thing the widget shows. */
    private suspend fun GlanceAppWidget.show(id: GlanceId): RemoteViews = withTimeout(20_000) { runComposition(app, id).first() }

    private fun bytes(rv: RemoteViews): Int {
        val p = Parcel.obtain()
        try { rv.writeToParcel(p, 0); return p.dataSize() } finally { p.recycle() }
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ListView -> (0 until (v.adapter?.count ?: 0)).flatMap { texts(v.adapter.getView(it, null, v)) }
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun texts(rv: RemoteViews) = texts(rv.apply(app, AppWidgetHostView(app)))

    private fun checklist(name: String, n: Int) = "$name\n" + (1..n).joinToString("\n") { "- [ ] item number $it to buy" }

    @Test
    fun manyChecklistsFitInOneMessage() = runBlocking {
        repeat(60) { vault.create("yellow", checklist("Note $it", 10)) }
        val rv = NotesWidget().show(add(NotesWidgetReceiver::class.java))
        assertTrue("${bytes(rv)} bytes", bytes(rv) < LIMIT)
        assertTrue(texts(rv).last(), texts(rv).last().endsWith("more notes in the app"))
    }

    @Test
    fun manyShortNotesFitInOneMessage() = runBlocking {
        repeat(60) { vault.create("yellow", "Note $it\n" + (1..5).joinToString("\n") { "- line $it" }) }
        val rv = NotesWidget().show(add(NotesWidgetReceiver::class.java))
        assertTrue("${bytes(rv)} bytes", bytes(rv) < LIMIT)
    }

    @Test
    fun longNotesFitInOneMessage() = runBlocking {
        for (body in listOf(
            checklist("Tasks", 500),
            "Bullets\n" + (1..2000).joinToString("\n") { "- line $it" },
            "Text\n" + "word ".repeat(60_000),
            "Task\n- [ ] " + "word ".repeat(60_000),
            "Long tasks\n" + (1..100).joinToString("\n") { "- [ ] " + "word ".repeat(300) },
        )) {
            val rv = SingleNoteWidget().show(single(vault.create("blue", body)))
            assertTrue("${body.lines().first()}: ${bytes(rv)} bytes", bytes(rv) < LIMIT)
        }
    }

    @Test
    fun singleNoteShowsItsNoteFirst() = runBlocking {
        val rv = SingleNoteWidget().show(single(vault.create("green", "Groceries\n- [ ] milk")))
        assertEquals(listOf("Groceries", "milk"), texts(rv).filter { it.isNotEmpty() })
    }

    @Test
    fun oneCopyPerWidget() {
        assertEquals(SizeMode.Single, NotesWidget().sizeMode)
        assertEquals(SizeMode.Single, SingleNoteWidget().sizeMode)
    }

    @Test
    fun onlyWidgetsThatChangedAreRefreshed() = runBlocking {
        val milk = vault.create("green", "Groceries\n- [ ] milk")
        val other = vault.create("blue", "Other")
        val id = single(milk)
        suspend fun rev() = getAppWidgetState(app, PreferencesGlanceStateDefinition, id)[Widgets.REV]
        SingleNoteWidget().show(id)

        vault.save(other, "Other, changed", null)
        Widgets.refreshAll(app)
        assertEquals(null, rev())

        vault.toggleTask(milk, 1, "milk")
        Widgets.refreshAll(app)
        assertNotEquals(null, rev())

        val before = rev()
        Thread.sleep(5)
        Widgets.refreshAll(app, force = id)
        assertNotEquals(before, rev())
    }

    private companion object {
        var nextId = 1

        /** Half of Android's 1 MB limit goes to messages on their way to the launcher; stay well below. */
        const val LIMIT = 400_000
    }
}
