package app.vaultstickies.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Title, description and image of a web page, for link cards (same rules as the desktop app). */
data class Preview(val url: String, val title: String, val description: String, val image: String, val site: String)

object LinkPreviews {
    private const val UA = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val mem = ConcurrentHashMap<String, Preview>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val images = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    @Volatile private var diskLoaded = false

    private fun cacheFile(ctx: Context) = File(ctx.cacheDir, "previews.json")

    private fun loadDisk(ctx: Context) {
        if (diskLoaded) return
        diskLoaded = true
        runCatching {
            val o = JSONObject(cacheFile(ctx).readText())
            for (k in o.keys()) {
                val p = o.getJSONObject(k)
                mem[k] = Preview(k, p.optString("title"), p.optString("description"), p.optString("image"), p.optString("site"))
            }
        }
    }

    private fun saveDisk(ctx: Context) {
        runCatching {
            val o = JSONObject()
            for ((k, p) in mem) {
                o.put(k, JSONObject().put("title", p.title).put("description", p.description).put("image", p.image).put("site", p.site))
            }
            cacheFile(ctx).writeText(o.toString())
        }
    }

    /** A preview already known, without going to the network. */
    fun cached(url: String): Preview? = mem[url]

    suspend fun get(ctx: Context, url: String): Preview? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        loadDisk(ctx)
        mem[url]?.let { return@withContext it }
        if (url in failed) return@withContext null
        val p = runCatching { fetch(url) }.getOrNull()
        if (p == null) { failed += url; return@withContext null }
        mem[url] = p
        saveDisk(ctx)
        p
    }

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: return c
                c.disconnect()
                u = URL(u, loc)
            } else {
                return c
            }
        }
        error("Too many redirects")
    }

    private fun fetch(url: String): Preview {
        val c = open(url)
        try {
            val finalUrl = c.url.toString()
            val ctype = (c.contentType ?: "").lowercase()
            if (!ctype.contains("html")) {
                val name = finalUrl.trimEnd('/').substringAfterLast('/')
                return Preview(url, name.ifEmpty { hostOf(finalUrl) }, "", if (ctype.startsWith("image/")) finalUrl else "", hostOf(finalUrl))
            }
            val bytes = c.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (buf.size() < 800_000) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                }
                buf.toByteArray()
            }
            return parseMeta(String(bytes, Charsets.UTF_8), url, finalUrl)
        } finally {
            c.disconnect()
        }
    }

    fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').removePrefix("www.")

    fun absolutize(link: String, base: String): String {
        if (link.startsWith("http://") || link.startsWith("https://")) return link
        val scheme = if (base.startsWith("http://")) "http" else "https"
        if (link.startsWith("//")) return "$scheme:$link"
        return runCatching { URL(URL(base), link).toString() }.getOrDefault(link)
    }

    private fun decode(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#x27;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    private val META = Regex("(?is)<meta\\b[^>]*>")
    private fun attr(name: String) = Regex("(?is)\\b$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
    private val PROP = attr("property")
    private val NAME = attr("name")
    private val CONTENT = attr("content")
    private val TITLE = Regex("(?is)<title[^>]*>(.*?)</title>")

    fun parseMeta(html: String, url: String, finalUrl: String): Preview {
        fun get(re: Regex, tag: String) = re.find(tag)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        val meta = HashMap<String, String>()
        for (m in META.findAll(html)) {
            val tag = m.value
            val key = (get(PROP, tag) ?: get(NAME, tag))?.lowercase() ?: continue
            val content = get(CONTENT, tag) ?: continue
            meta.putIfAbsent(key, decode(content))
        }
        fun pick(vararg keys: String) = keys.firstNotNullOfOrNull { k -> meta[k]?.takeIf { it.isNotEmpty() } }
        val titleTag = TITLE.find(html)?.groupValues?.get(1)?.let(::decode)?.takeIf { it.isNotEmpty() }
        val host = hostOf(finalUrl)
        return Preview(
            url = url,
            title = pick("og:title", "twitter:title") ?: titleTag ?: host,
            description = (pick("og:description", "twitter:description", "description") ?: "").take(220),
            image = pick("og:image", "og:image:url", "og:image:secure_url", "twitter:image", "twitter:image:src")?.let { absolutize(it, finalUrl) } ?: "",
            site = pick("og:site_name") ?: host,
        )
    }

    /** A downscaled copy of a preview image, or null. */
    suspend fun image(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isEmpty()) return@withContext null
        images.get(url)?.let { return@withContext it }
        runCatching {
            val c = open(url)
            val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()?.also { images.put(url, it) }
    }
}
