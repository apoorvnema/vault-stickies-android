package app.vaultstickies.float

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Floating stickies: notes shown in small windows over other apps, like the
 * desktop app's sticky windows. They need Android's "Display over other apps"
 * permission ("Display pop-up windows" on MIUI).
 */
object Stickies {
    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    /** The system screen where the user grants the permission. */
    fun permissionIntent(ctx: Context) =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens [id] as a floating sticky, or a new sticky when [id] is null. */
    fun open(ctx: Context, id: String?, color: String = "yellow") = start(
        ctx, Intent(ctx, StickyService::class.java).setAction(StickyService.ACTION_OPEN)
            .putExtra(StickyService.EXTRA_ID, id).putExtra(StickyService.EXTRA_COLOR, color),
    )

    /** Shows again the stickies that were open (desktop: "Show stickies"). */
    fun showAll(ctx: Context) = start(ctx, Intent(ctx, StickyService::class.java).setAction(StickyService.ACTION_SHOW))

    /** Notes that were open as stickies. */
    fun openIds(ctx: Context) = FloatPrefs(ctx).open

    private fun start(ctx: Context, i: Intent) {
        if (allowed(ctx)) ContextCompat.startForegroundService(ctx, i)
    }
}

/** Which notes are open as stickies, and where each one sits. */
class FloatPrefs(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("float", Context.MODE_PRIVATE)

    data class Geom(val x: Int, val y: Int, val w: Int, val h: Int)

    var open: List<String>
        get() = prefs.getString("open", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString("open", v.distinct().joinToString("\n")).apply()

    fun add(id: String) { if (id !in open) open = open + id }
    fun remove(id: String) { open = open - id; prefs.edit().remove("g:$id").remove("c:$id").apply() }

    fun rename(id: String, nid: String) {
        open = open.map { if (it == id) nid else it }
        geom(id)?.let { geom(nid, it) }
        collapsed(nid, collapsed(id))
        prefs.edit().remove("g:$id").remove("c:$id").apply()
    }

    fun geom(id: String): Geom? = prefs.getString("g:$id", null)?.split(',')?.mapNotNull { it.toIntOrNull() }
        ?.takeIf { it.size == 4 }?.let { Geom(it[0], it[1], it[2], it[3]) }

    fun geom(id: String, g: Geom) = prefs.edit().putString("g:$id", "${g.x},${g.y},${g.w},${g.h}").apply()

    fun collapsed(id: String) = prefs.getBoolean("c:$id", false)
    fun collapsed(id: String, v: Boolean) = prefs.edit().putBoolean("c:$id", v).apply()
}
