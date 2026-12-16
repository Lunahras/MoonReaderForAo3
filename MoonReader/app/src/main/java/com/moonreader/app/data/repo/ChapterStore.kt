package com.moonreader.app.data.repo

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.moonreader.app.data.model.ChapterContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Where downloaded chapters and their images live: app storage, or a folder the user picked. */
private interface Backend {
    fun read(dir: String, name: String): ByteArray?
    fun write(dir: String, name: String, bytes: ByteArray, mime: String)
    fun exists(dir: String, name: String): Boolean
    fun delete(dir: String, name: String)
    fun list(dir: String): List<String>
    /** Something Coil can load (File or content Uri). */
    fun model(dir: String, name: String): Any?
    fun deleteDir(path: String)
    /** Total bytes under [dir] (recursive). */
    fun bytes(dir: String): Long
}

private class InternalBackend(private val root: File) : Backend {
    private fun f(dir: String, name: String) = File(File(root, dir), name)
    override fun read(dir: String, name: String) = f(dir, name).takeIf { it.exists() }?.readBytes()
    override fun write(dir: String, name: String, bytes: ByteArray, mime: String) {
        val target = f(dir, name)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$name.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(target)
    }
    override fun exists(dir: String, name: String) = f(dir, name).exists()
    override fun delete(dir: String, name: String) { f(dir, name).delete() }
    override fun list(dir: String): List<String> = File(root, dir).list()?.toList().orEmpty()
    override fun model(dir: String, name: String): Any? = f(dir, name).takeIf { it.exists() }
    override fun deleteDir(path: String) { File(root, path).deleteRecursively() }
    override fun bytes(dir: String): Long = File(root, dir).walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/**
 * Storage Access Framework folder (e.g. Downloads/MoonReader). Folder listings are cached
 * in memory so lookups stay fast even with thousands of chapters.
 */
private class SafBackend(context: Context, private val tree: Uri) : Backend {
    private val cr = context.contentResolver
    private val dirs = HashMap<String, Uri>()
    private val index = HashMap<String, HashMap<String, Uri>>()

    private fun rootDoc(): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun children(parent: Uri): HashMap<String, Uri> {
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val out = HashMap<String, Uri>()
        cr.query(q, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return out
    }

    @Synchronized
    private fun dir(path: String): Uri = dirs.getOrPut(path) {
        var cur = rootDoc()
        for (seg in "MoonReader/$path".split('/').filter { it.isNotEmpty() }) {
            cur = children(cur)[seg] ?: DocumentsContract.createDocument(cr, cur, Document.MIME_TYPE_DIR, seg)
                ?: error("Couldn't create folder $seg")
        }
        cur
    }

    @Synchronized
    private fun idx(path: String): HashMap<String, Uri> = index.getOrPut(path) { children(dir(path)) }

    /**
     * On normal phone storage (the ExternalStorage provider) a file's id is just "folderId/name", so a
     * file can be opened directly instead of listing a folder of thousands of chapters first.
     */
    private val directIds = tree.authority == "com.android.externalstorage.documents"

    private fun directUri(dirPath: String, name: String): Uri? =
        if (!directIds) null
        else runCatching { DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(dir(dirPath)) + "/" + name) }.getOrNull()

    override fun read(dir: String, name: String): ByteArray? {
        directUri(dir, name)?.let { uri ->
            return try {
                cr.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: java.io.FileNotFoundException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        val uri = synchronized(this) { idx(dir)[name] } ?: return null
        return cr.openInputStream(uri)?.use { it.readBytes() }
    }

    override fun write(dir: String, name: String, bytes: ByteArray, mime: String) {
        directUri(dir, name)?.let { uri ->
            val ok = try {
                cr.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
            } catch (e: java.io.FileNotFoundException) {
                false
            } catch (e: IllegalArgumentException) {
                false
            }
            if (ok) return
            synchronized(this) {
                val created = DocumentsContract.createDocument(cr, dir(dir), mime, name) ?: error("Couldn't create $name")
                cr.openOutputStream(created, "wt")?.use { it.write(bytes) } ?: error("Couldn't write $name")
            }
            return
        }
        writeListed(dir, name, bytes, mime)
    }

    @Synchronized
    private fun writeListed(dir: String, name: String, bytes: ByteArray, mime: String) {
        val map = idx(dir)
        val uri = map[name] ?: (DocumentsContract.createDocument(cr, dir(dir), mime, name) ?: error("Couldn't create $name")).also { map[name] = it }
        cr.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("Couldn't write $name")
    }

    override fun exists(dir: String, name: String): Boolean {
        directUri(dir, name)?.let { uri ->
            return runCatching { cr.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } ?: false }.getOrDefault(false)
        }
        return synchronized(this) { idx(dir).containsKey(name) }
    }

    @Synchronized
    override fun delete(dir: String, name: String) {
        idx(dir).remove(name)?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
    }

    @Synchronized
    override fun list(dir: String): List<String> = idx(dir).keys.toList()

    override fun model(dir: String, name: String): Any? = directUri(dir, name) ?: synchronized(this) { idx(dir)[name] }

    @Synchronized
    override fun deleteDir(path: String) {
        val parent = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        children(dir(parent))[name]?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
        dirs.keys.removeAll { it == path || it.startsWith("$path/") }
        index.keys.removeAll { it == path || it.startsWith("$path/") }
    }

    private fun sizeOf(doc: Uri): Long {
        var total = 0L
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(doc))
        cr.query(q, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                total += if (c.getString(1) == Document.MIME_TYPE_DIR) sizeOf(child) else c.getLong(2)
            }
        }
        return total
    }

    @Synchronized
    override fun bytes(dir: String): Long = runCatching { sizeOf(dir(dir)) }.getOrDefault(0L)
}

/**
 * Downloaded chapter texts (one JSON file per chapter) and images.
 * Stored as files rather than in Room so long chapters never hit SQLite's row-size limit.
 */
class ChapterStore(private val context: Context, private val settings: SettingsRepository) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var backendKey: String? = null
    private var backend: Backend? = null

    private fun create(uri: String): Backend =
        if (uri.isBlank()) InternalBackend(context.filesDir) else SafBackend(context, Uri.parse(uri))

    private suspend fun be(): Backend = lock.withLock {
        val uri = settings.current().downloadTreeUri
        if (backend == null || backendKey != uri) {
            backend = create(uri)
            backendKey = uri
        }
        backend!!
    }

    private fun chapterName(id: Long) = "$id.json"

    suspend fun exists(id: Long): Boolean = withContext(Dispatchers.IO) { runCatching { be().exists(CHAPTERS, chapterName(id)) }.getOrDefault(false) }

    suspend fun save(c: ChapterContent) = withContext(Dispatchers.IO) {
        synchronized(memory) { if (memory.containsKey(c.chapterId)) memory[c.chapterId] = c }
        be().write(CHAPTERS, chapterName(c.chapterId), json.encodeToString(c).toByteArray(), "application/json")
    }

    /** The last few chapters opened, so the reader can show them instantly (e.g. pre-loaded by the info page). */
    private val memory = object : LinkedHashMap<Long, ChapterContent>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ChapterContent>?) = size > 8
    }

    fun cached(id: Long): ChapterContent? = synchronized(memory) { memory[id] }

    suspend fun load(id: Long): ChapterContent? {
        cached(id)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { be().read(CHAPTERS, chapterName(id))?.decodeToString()?.let { json.decodeFromString<ChapterContent>(it) } }.getOrNull()
        }?.also { synchronized(memory) { memory[id] = it } }
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        synchronized(memory) { memory.remove(id) }
        runCatching { be().delete(CHAPTERS, chapterName(id)) }
    }

    suspend fun deleteImages(workId: Long) = withContext(Dispatchers.IO) { runCatching { be().deleteDir("$IMAGES/$workId") } }

    /** Space used by downloaded/cached chapters and images. */
    suspend fun usageBytes(): Long = withContext(Dispatchers.IO) {
        val b = be()
        runCatching { b.bytes(CHAPTERS) }.getOrDefault(0L) + runCatching { b.bytes(IMAGES) }.getOrDefault(0L)
    }

    /** Saves an image and returns the reference to put in the chapter's HTML. */
    suspend fun saveImage(workId: Long, name: String, bytes: ByteArray, mime: String): String = withContext(Dispatchers.IO) {
        be().write("$IMAGES/$workId", name, bytes, mime)
        "$IMAGE_SCHEME$workId/$name"
    }

    /** Turns an <img src> into something Coil can load. */
    suspend fun imageModel(src: String): Any? = withContext(Dispatchers.IO) {
        when {
            src.startsWith(IMAGE_SCHEME) -> {
                val ref = src.removePrefix(IMAGE_SCHEME)
                runCatching { be().model("$IMAGES/${ref.substringBefore('/')}", ref.substringAfter('/')) }.getOrNull()
            }
            src.startsWith("//") -> "https:$src"
            src.startsWith("/") -> "https://archiveofourown.org$src"
            else -> src
        }
    }

    /**
     * Copies every stored chapter + image to a new location, then removes the old copies.
     * [onProgress] receives (done, total).
     */
    suspend fun migrate(newUri: String, onProgress: (Int, Int) -> Unit) = withContext(Dispatchers.IO) {
        val from = be()
        val to = create(newUri)
        val chapterFiles = from.list(CHAPTERS).filter { it.endsWith(".json") }
        val imageDirs = from.list(IMAGES)
        val total = chapterFiles.size + imageDirs.size
        var done = 0
        for (name in chapterFiles) {
            from.read(CHAPTERS, name)?.let { to.write(CHAPTERS, name, it, "application/json") }
            done++
            if (done % 10 == 0) onProgress(done, total)
        }
        for (d in imageDirs) {
            for (img in from.list("$IMAGES/$d")) from.read("$IMAGES/$d", img)?.let { to.write("$IMAGES/$d", img, it, "application/octet-stream") }
            done++
            onProgress(done, total)
        }
        // only delete once everything has been copied
        chapterFiles.forEach { runCatching { from.delete(CHAPTERS, it) } }
        imageDirs.forEach { d -> from.list("$IMAGES/$d").forEach { runCatching { from.delete("$IMAGES/$d", it) } } }
        lock.withLock { backend = to; backendKey = newUri }
        onProgress(total, total)
    }

    companion object {
        private const val CHAPTERS = "chapters"
        private const val IMAGES = "images"
        const val IMAGE_SCHEME = "moonimg:"
    }
}
