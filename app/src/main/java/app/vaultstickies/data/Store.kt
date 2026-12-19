package app.vaultstickies.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File

/** A folder tree the notes live in: the app's own storage, or a folder picked through SAF. */
interface Store {
    /** [ref] identifies a file or folder within the store. */
    data class Entry(val ref: String, val name: String, val isDir: Boolean, val modified: Long, val size: Long = 0)

    /** The notes folder. */
    val root: String
    fun children(dir: String): List<Entry>
    fun read(ref: String): String
    fun write(ref: String, text: String)
    fun readBytes(ref: String): ByteArray
    fun writeBytes(ref: String, data: ByteArray)
    /** Creates an empty file with exactly [name]; returns its ref. */
    fun createFile(dir: String, name: String): String
    fun createDir(dir: String, name: String): String
    fun delete(ref: String)
    /** Renames in place; returns false if the store can't. */
    fun rename(ref: String, newName: String): Boolean
}

/** Notes in an ordinary directory, e.g. the app's own storage. */
class FileStore(dir: File) : Store {
    override val root: String = dir.absolutePath

    init { dir.mkdirs() }

    override fun children(dir: String): List<Store.Entry> =
        File(dir).listFiles().orEmpty().map { Store.Entry(it.absolutePath, it.name, it.isDirectory, it.lastModified(), it.length()) }

    override fun read(ref: String) = File(ref).readText(Charsets.UTF_8)

    override fun write(ref: String, text: String) = File(ref).writeText(text, Charsets.UTF_8)

    override fun readBytes(ref: String) = File(ref).readBytes()

    override fun writeBytes(ref: String, data: ByteArray) = File(ref).writeBytes(data)

    override fun createFile(dir: String, name: String): String {
        val f = File(dir, name)
        check(f.createNewFile()) { "Could not create $name" }
        return f.absolutePath
    }

    override fun createDir(dir: String, name: String): String = File(dir, name).also { it.mkdirs() }.absolutePath

    override fun delete(ref: String) {
        File(ref).delete()
    }

    override fun rename(ref: String, newName: String): Boolean {
        val f = File(ref)
        val to = File(f.parentFile, newName)
        return !to.exists() && f.renameTo(to)
    }
}

/** Notes in a folder the user picked through the Storage Access Framework. */
class SafStore(private val resolver: ContentResolver, private val tree: Uri, override val root: String) : Store {
    companion object {
        private const val ANY = "application/octet-stream" // keeps the exact ".md" name
    }

    private fun uri(docId: String) = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    override fun children(dir: String): List<Store.Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        val out = mutableListOf<Store.Entry>()
        resolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Store.Entry(
                    c.getString(0), c.getString(1) ?: "", c.getString(2) == Document.MIME_TYPE_DIR,
                    if (c.isNull(3)) 0L else c.getLong(3),
                    if (c.isNull(4)) 0L else c.getLong(4),
                )
            }
        }
        return out
    }

    override fun read(ref: String): String = readBytes(ref).toString(Charsets.UTF_8)

    override fun write(ref: String, text: String) = writeBytes(ref, text.toByteArray(Charsets.UTF_8))

    override fun readBytes(ref: String): ByteArray =
        resolver.openInputStream(uri(ref))!!.use { it.readBytes() }

    override fun writeBytes(ref: String, data: ByteArray) {
        val bytes = data
        val out = runCatching { resolver.openOutputStream(uri(ref), "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri(ref), "w")!!
        out.use { it.write(bytes) }
    }

    override fun createFile(dir: String, name: String): String {
        val u = DocumentsContract.createDocument(resolver, uri(dir), ANY, name) ?: error("Could not create $name")
        return DocumentsContract.getDocumentId(u)
    }

    override fun createDir(dir: String, name: String): String {
        val u = DocumentsContract.createDocument(resolver, uri(dir), Document.MIME_TYPE_DIR, name) ?: error("Could not create $name")
        return DocumentsContract.getDocumentId(u)
    }

    override fun delete(ref: String) {
        DocumentsContract.deleteDocument(resolver, uri(ref))
    }

    override fun rename(ref: String, newName: String): Boolean =
        runCatching { DocumentsContract.renameDocument(resolver, uri(ref), newName) }.getOrNull() != null
}
