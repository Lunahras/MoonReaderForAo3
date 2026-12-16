package com.moonreader.app.data.repo

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.moonreader.app.data.db.ChapterEntity
import com.moonreader.app.data.db.LocalHistoryEntity
import com.moonreader.app.data.db.MoonDao
import com.moonreader.app.data.db.QueueEntity
import com.moonreader.app.data.db.SavedSearchEntity
import com.moonreader.app.data.db.ToReadEntity
import com.moonreader.app.data.db.BlockedTagEntity
import com.moonreader.app.data.db.WorkEntity
import com.moonreader.app.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BackupFile(
    val version: Int = 1,
    val createdAt: Long,
    val settings: AppSettings,
    val works: List<WorkEntity>,
    val chapters: List<ChapterEntity>,
    val toRead: List<ToReadEntity>,
    val queue: List<QueueEntity>,
    val history: List<LocalHistoryEntity>,
    val savedSearches: List<SavedSearchEntity>,
    val blockedTags: List<String>,
)

/**
 * Backs up lists, reading progress, saved searches, blocked tags and settings.
 * Login data is NEVER included. Chapter texts aren't either – to-read works re-download on restore.
 */
class BackupManager(
    private val context: Context,
    private val dao: MoonDao,
    private val settings: SettingsRepository,
    private val chapterStore: ChapterStore,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Writes a dated backup file into the folder chosen in settings. Returns the file name. */
    suspend fun exportToFolder(treeUri: String): String = withContext(Dispatchers.IO) {
        val tree = Uri.parse(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = "moonreader-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".json"
        val doc = DocumentsContract.createDocument(context.contentResolver, parent, "application/json", name)
            ?: error("Couldn't create a file in the backup folder.")
        export(doc)
        name
    }

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val data = BackupFile(
            createdAt = System.currentTimeMillis(),
            settings = settings.current(),
            works = dao.allWorks(),
            chapters = dao.allChapters(),
            toRead = dao.allToRead(),
            queue = dao.queue(),
            history = dao.allHistory(),
            savedSearches = dao.allSavedSearches(),
            blockedTags = dao.blockedTags(),
        )
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.encodeToString(data).toByteArray()) }
            ?: error("Couldn't write the backup file.")
    }

    /** Returns the number of works restored. */
    suspend fun import(uri: Uri): Int = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            ?: error("Couldn't read the backup file.")
        val data = json.decodeFromString<BackupFile>(text)
        dao.upsertWorks(data.works.map { it.copy(downloaded = false) })
        dao.upsertChapters(data.chapters.map { it.copy(downloaded = chapterStore.exists(it.id)) })
        dao.upsertToRead(data.toRead)
        dao.upsertQueue(data.queue)
        dao.upsertHistory(data.history)
        dao.upsertSavedSearches(data.savedSearches)
        data.blockedTags.forEach { dao.addBlocked(BlockedTagEntity(it)) }
        settings.replace(data.settings)
        data.toRead.forEach { Scheduler.download(context, it.workId) }
        data.works.size
    }
}
