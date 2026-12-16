package com.moonreader.app

import android.content.Context
import com.moonreader.app.data.db.AppDatabase
import com.moonreader.app.data.net.Ao3Client
import com.moonreader.app.data.net.Ao3Service
import com.moonreader.app.data.net.SessionStore
import com.moonreader.app.data.repo.BackupManager
import com.moonreader.app.data.repo.ChapterStore
import com.moonreader.app.data.repo.LibraryRepository
import com.moonreader.app.data.repo.SettingsRepository
import com.moonreader.app.work.UpdateChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Simple manual dependency container. */
class AppContainer(val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = AppDatabase.build(context)
    val dao = db.dao()
    val settings = SettingsRepository(context)
    val session = SessionStore(context)
    val historyLog = com.moonreader.app.data.net.HistoryVisitLog(context)
    val dataUsage = com.moonreader.app.data.net.DataUsage(context)
    val client = Ao3Client(session, historyLog, dataUsage)
    val ao3 = Ao3Service(client, session)
    /** A link or screen to open, set when the app is started from outside (AO3 link, notification). */
    val pendingLink = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val commentDrafts = com.moonreader.app.data.repo.CommentDrafts(context)
    val downloadQueue = com.moonreader.app.work.DownloadQueue(context)
    val chapterStore = ChapterStore(context, settings)
    val library = LibraryRepository(context, dao, ao3, client, settings, chapterStore)
    val updates = UpdateChecker(ao3, library, settings, context)
    val backup = BackupManager(context, dao, settings, chapterStore)
    val gistSync = com.moonreader.app.data.sync.GistSync(context, dao, library, settings, dataUsage)
    val archiveReaderImporter = com.moonreader.app.data.importer.ArchiveReaderImporter(context, dao, settings)
}
