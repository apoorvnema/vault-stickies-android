package app.vaultstickies.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The newest release on GitHub that has an APK for this app. */
data class Release(val version: String, val notes: String, val apkName: String, val apkUrl: String, val apkSize: Long, val page: String)

/**
 * In-app updates from the GitHub releases, like the desktop app: check the
 * latest release, download its signed APK into the cache, and hand it to the
 * system installer. Releases from v0.2.2 on share one key, so they install in place.
 */
object Updater {
    const val API = "https://api.github.com/repos/apoorvnema/vault-stickies-android/releases/latest"
    private const val UA = "vault-stickies-android"
    private const val DAY = 24 * 60 * 60 * 1000L

    data class Asset(val name: String, val url: String, val size: Long)

    sealed interface Result {
        data class Available(val release: Release) : Result
        data object UpToDate : Result
        /** [offline] failures are not shown after the automatic check. */
        data class Failed(val message: String, val offline: Boolean = false) : Result
    }

    /** Compares dotted versions number by number ("v0.2.10" > "0.2.9"); a missing part counts as 0. */
    fun compare(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
            .split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /** The release APK: ends in .apk and isn't a debug build. */
    fun pickApk(assets: List<Asset>): Asset? =
        assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && !it.name.contains("debug", ignoreCase = true) }

    // ---------------------------------------------------------------- check

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** True when the automatic check hasn't run in the last 24 hours. */
    fun due(ctx: Context, now: Long = System.currentTimeMillis()) = now - prefs(ctx).getLong("checked", 0L) >= DAY

    suspend fun check(ctx: Context, current: String): Result = withContext(Dispatchers.IO) {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 10_000; readTimeout = 15_000
        }
        try {
            val code = conn.responseCode
            when {
                code == 403 || code == 429 -> return@withContext Result.Failed("GitHub is limiting update checks. Try again later.")
                code == 404 -> return@withContext Result.Failed("No releases found.")
                code !in 200..299 -> return@withContext Result.Failed("Update check failed (HTTP $code).")
            }
            val json = JSONObject(conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            prefs(ctx).edit().putLong("checked", System.currentTimeMillis()).apply()
            val version = json.optString("tag_name").removePrefix("v")
            if (version.isEmpty()) return@withContext Result.Failed("The latest release has no version.")
            if (compare(version, current) <= 0) return@withContext Result.UpToDate
            val arr = json.optJSONArray("assets")
            val assets = (0 until (arr?.length() ?: 0)).map { i ->
                val a = arr!!.getJSONObject(i)
                Asset(a.optString("name"), a.optString("browser_download_url"), a.optLong("size"))
            }
            val apk = pickApk(assets) ?: return@withContext Result.Failed("Version $version has no APK to install yet.")
            Result.Available(Release(version, json.optString("body").trim(), apk.name, apk.url, apk.size, json.optString("html_url")))
        } catch (e: IOException) {
            Result.Failed("Couldn't reach GitHub. Check your connection.", offline = true)
        } catch (e: Exception) {
            Result.Failed("Update check failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    // ---------------------------------------------------------------- download

    private fun dir(ctx: Context) = File(ctx.cacheDir, "updates").apply { mkdirs() }

    /** Downloads the APK into the cache (reusing a finished one); [progress] gets 0..1. */
    suspend fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val out = File(dir(ctx), r.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        if (out.exists() && r.apkSize > 0 && out.length() == r.apkSize) return@withContext out
        dir(ctx).listFiles()?.forEach { it.delete() } // older downloads
        val part = File(out.path + ".part")
        val conn = (URL(r.apkUrl).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", UA)
            instanceFollowRedirects = true
            connectTimeout = 15_000; readTimeout = 30_000
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        // Only hand over a package that really is this app.
        val info = ctx.packageManager.getPackageArchiveInfo(part.path, 0)
        if (info?.packageName != ctx.packageName) { part.delete(); throw IOException("The download isn't a Vault Stickies APK.") }
        if (!part.renameTo(out)) throw IOException("Couldn't save the update.")
        out
    }

    // ---------------------------------------------------------------- install

    /** Android 8+ asks the user once to allow installs from this app. */
    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun installSettings(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }
}
