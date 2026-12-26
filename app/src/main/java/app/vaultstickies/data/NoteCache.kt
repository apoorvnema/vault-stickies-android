package app.vaultstickies.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Remembers the notes read from a folder, so listing it again only reads the
 * files that changed. Opening a file in a picked folder is slow (each one goes
 * through Android's document provider), and a widget often starts in a new
 * process, so the notes are also kept in [file], in the app's private storage.
 */
class NoteCache(private val file: File?, private val now: () -> Long = System::currentTimeMillis) {
    private class Cached(val size: Long, val note: Note)

    private var byRef: Map<String, Cached>? = null

    /**
     * The notes for [entries], in the same order, without those [read] can't
     * read. One listing at a time: a second one started meanwhile (another
     * widget, the board) waits, then finds the notes here.
     */
    @Synchronized
    fun notes(entries: List<Store.Entry>, read: (Store.Entry) -> Note?): List<Note> {
        val old = byRef ?: load()
        val next = LinkedHashMap<String, Cached>()
        var changed = false
        val out = entries.mapNotNull { e ->
            val hit = old[e.ref]?.takeIf { it.size == e.size && it.note.modified == e.modified && it.note.id == e.name }
            if (hit != null) {
                next[e.ref] = hit
                return@mapNotNull hit.note
            }
            // Taken before reading: a write during the read must not look settled.
            val settled = e.modified > 0 && now() - e.modified > SETTLE_MS
            read(e)?.also { if (settled) { next[e.ref] = Cached(e.size, it); changed = true } }
        }
        byRef = next
        if (changed || next.size != old.size) save(next)
        return out
    }

    private fun load(): Map<String, Cached> = runCatching {
        val file = file?.takeIf { it.exists() } ?: return emptyMap()
        DataInputStream(file.inputStream().buffered()).use { d ->
            if (d.readInt() != VERSION) return emptyMap()
            buildMap {
                repeat(d.readInt()) {
                    val ref = d.text()
                    val size = d.readLong()
                    put(ref, Cached(size, Note(d.text(), d.text(), d.text(), d.text(), d.text(), d.readLong(), d.readBoolean())))
                }
            }
        }
    }.getOrDefault(emptyMap())

    /** Losing this file only costs time, so a failed write is ignored. */
    private fun save(m: Map<String, Cached>) {
        val file = file ?: return
        runCatching {
            val tmp = File(file.path + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { d ->
                d.writeInt(VERSION)
                d.writeInt(m.size)
                for ((ref, c) in m) {
                    d.text(ref); d.writeLong(c.size)
                    val n = c.note
                    d.text(n.id); d.text(n.title); d.text(n.body); d.text(n.color); d.text(n.updated)
                    d.writeLong(n.modified); d.writeBoolean(n.pinned)
                }
            }
            tmp.renameTo(file)
        }
    }

    private fun DataOutputStream.text(s: String) = s.toByteArray(Charsets.UTF_8).let { writeInt(it.size); write(it) }

    private fun DataInputStream.text() = ByteArray(readInt()).also { readFully(it) }.toString(Charsets.UTF_8)

    companion object {
        /** Bump when [Note] or how it is parsed changes. */
        private const val VERSION = 1

        /**
         * A file changed this recently is read again next time: a second change
         * could leave the same time and size (ticking a box keeps the size).
         */
        const val SETTLE_MS = 3_000L
    }
}
