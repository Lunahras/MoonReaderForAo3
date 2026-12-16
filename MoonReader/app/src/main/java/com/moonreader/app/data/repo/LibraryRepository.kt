package com.moonreader.app.data.repo

import android.content.Context
import com.moonreader.app.data.db.ChapterEntity
import com.moonreader.app.data.db.LocalHistoryEntity
import com.moonreader.app.data.db.MoonDao
import com.moonreader.app.data.db.QueueEntity
import com.moonreader.app.data.db.ToReadEntity
import com.moonreader.app.data.db.WorkLocalState
import com.moonreader.app.data.db.toEntity
import com.moonreader.app.data.model.ChapterContent
import com.moonreader.app.data.model.ChapterInfo
import com.moonreader.app.data.model.Page
import com.moonreader.app.data.model.SeriesDetail
import com.moonreader.app.data.model.WorkDetail
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.WorkSummary
import com.moonreader.app.data.net.Ao3Service
import com.moonreader.app.data.net.ContentFilter
import com.moonreader.app.work.Scheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.jsoup.Jsoup
import java.security.MessageDigest

/** Glue between AO3 and the local library (works, chapters, lists, history). */
class LibraryRepository(
    private val context: Context,
    val dao: MoonDao,
    private val ao3: Ao3Service,
    private val ao3Client: com.moonreader.app.data.net.Ao3Client,
    private val settings: SettingsRepository,
    val chapterStore: ChapterStore,
) {
    /** Subscribed series & creators, and the new works found in them. */
    val follows = FollowStore(context)
    /** "New" markers on works with unseen updates. */
    val newMarks = NewMarks(context)

    private fun now() = System.currentTimeMillis()

    fun localStates(): Flow<Map<Long, WorkLocalState>> = dao.localStates().map { list -> list.associateBy { it.workId } }

    // ------------------------------------------------------------ remote listings (filtered on-device too)

    private suspend fun filtered(p: Page<WorkSummary>, f: WorkFilter?): Page<WorkSummary> {
        val s = settings.current()
        val blocked = dao.blockedTags().map { it.lowercase() }.toSet()
        val kept = p.items.distinctBy { it.id }.filter { ContentFilter.passes(it, s, blocked, f) }
        return p.copy(items = kept, hidden = p.items.size - kept.size)
    }

    suspend fun search(mode: String, tag: String, f: WorkFilter, page: Int): Page<WorkSummary> {
        val s = settings.current()
        val blocked = dao.blockedTags()
        val p = if (mode == "tag") ao3.tagWorks(tag, f, page, s, blocked) else ao3.searchWorks(f, page, blocked)
        return filtered(p, f)
    }

    suspend fun bookmarks(f: WorkFilter, page: Int) = filtered(ao3.bookmarks(null, f, page, settings.current(), dao.blockedTags()), f)
    suspend fun userBookmarks(user: String, f: WorkFilter, page: Int) = filtered(ao3.bookmarks(user, f, page, settings.current(), dao.blockedTags()), f)
    suspend fun ao3History(page: Int) = filtered(ao3.history(page), null)
    suspend fun authorWorks(user: String, page: Int) = filtered(ao3.authorWorks(user, page), null)
    suspend fun series(id: Long, page: Int): SeriesDetail = ao3.series(id, page).let { it.copy(works = filtered(it.works, null)) }

    // ------------------------------------------------------------ works

    suspend fun upsertSummary(s: WorkSummary) = dao.upsertWork(s.toEntity(dao.work(s.id)))

    suspend fun saveDetail(d: WorkDetail, subscribed: Boolean? = null) {
        val existing = dao.work(d.summary.id)
        val sub = subscribed ?: if (ao3.isLoggedIn) d.subscribed else existing?.subscribed ?: false
        // new chapters noticed by any refresh (update check, download…) of a subscribed work
        if (existing != null && existing.subscribed && d.summary.chaptersPosted > existing.chaptersPosted) newMarks.mark(existing.id)
        dao.upsertWork(
            d.summary.toEntity(existing).copy(
                published = d.published,
                statusLabel = d.statusLabel,
                series = d.series,
                collections = d.collections,
                subscribed = sub,
                lastFetched = now(),
            )
        )
    }

    suspend fun mergeChapters(workId: Long, infos: List<ChapterInfo>) {
        if (infos.isEmpty()) return
        val existing = dao.chapters(workId).associateBy { it.id }
        // Imported chapters known only by number (negative ids) hand their progress to the real ones.
        val placeholders = existing.values.filter { it.id < 0 }.associateBy { it.position }
        val merged = infos.map { i ->
            existing[i.id]?.copy(position = i.position, title = i.title, date = i.date)
                ?: placeholders[i.position].let { ph ->
                    ChapterEntity(
                        i.id, workId, i.position, i.title, i.date,
                        read = ph?.read ?: false, scrollItem = ph?.scrollItem ?: 0, scrollOffset = ph?.scrollOffset ?: 0,
                    )
                }
        }
        dao.upsertChapters(merged)
        dao.deleteChaptersExcept(workId, infos.map { it.id })
    }

    /** Fetches work info + chapter list. Downloaded works automatically fetch any new chapters. */
    /** Called when the user opens a work (info page, chapter list, reader). */
    suspend fun refreshWork(id: Long): WorkDetail {
        val d = ao3.workDetail(id)
        saveDetail(d)
        mergeChapters(id, ao3.chapterList(id))
        // keep chapter 1's text from the work page, so the reader doesn't fetch it a second time
        d.firstChapter?.let { fc ->
            val first = dao.chapters(id).firstOrNull()
            if (first != null && first.id > 0 && !first.downloaded && (fc.chapterId == 0L || fc.chapterId == first.id)) {
                chapterStore.save(fc.copy(chapterId = first.id))
                dao.setChapterDownloaded(first.id, true)
            }
        }
        val w = dao.work(id)
        // the user has this work open, so new chapters of logged-in-only works may be downloaded too
        if (w?.downloaded == true && dao.chapters(id).any { !it.downloaded }) Scheduler.download(context, id, allowHistory = true, userInitiated = true)
        return d
    }

    suspend fun chapterContent(workId: Long, ch: ChapterEntity): ChapterContent {
        if (ch.id <= 0) throw com.moonreader.app.data.net.Ao3Exception("This chapter list came from an import – go online once so it can be loaded from AO3.")
        if (ch.downloaded) chapterStore.load(ch.id)?.let { return it }
        val c = ao3.chapter(workId, ch.id).copy(chapterId = ch.id)
        chapterStore.save(c)
        dao.setChapterDownloaded(ch.id, true)
        return c
    }

    /**
     * Downloads every chapter (and its images) for offline reading.
     * Uses logged-out requests where possible so downloads don't show up in your AO3 history;
     * works restricted to logged-in users have to be fetched while logged in.
     */
    suspend fun downloadWork(id: Long) {
        val existing = dao.work(id)
        val anon = ao3.workDetailAnonymous(id)
        if (anon != null) saveDetail(anon, subscribed = existing?.subscribed ?: false) else saveDetail(ao3.workDetail(id))
        mergeChapters(id, ao3.chapterList(id))
        val chapters = dao.chapters(id)
        val missing = chapters.filter { !it.downloaded }
        val anonymous = anon != null
        if (missing.size > 1) {
            val contents = ao3.fullWork(id, anonymous)
            val byId = contents.filter { it.chapterId != 0L }.associateBy { it.chapterId }
            chapters.forEachIndexed { i, ch ->
                if (!ch.downloaded) {
                    val c = byId[ch.id] ?: contents.getOrNull(i)
                    if (c != null) {
                        chapterStore.save(localizeImages(id, c.copy(chapterId = ch.id)))
                        dao.setChapterDownloaded(ch.id, true)
                    }
                }
            }
        } else {
            missing.forEach { ch ->
                chapterStore.save(localizeImages(id, ao3.chapter(id, ch.id, anonymous).copy(chapterId = ch.id)))
                dao.setChapterDownloaded(ch.id, true)
            }
        }
        dao.setDownloaded(id, true)
    }

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    private fun ext(mime: String) = when {
        mime.contains("png") -> "png"
        mime.contains("gif") -> "gif"
        mime.contains("webp") -> "webp"
        mime.contains("svg") -> "svg"
        else -> "jpg"
    }

    /** Saves the chapter's images next to it and points the HTML at the saved copies. */
    private suspend fun localizeImages(workId: Long, c: ChapterContent): ChapterContent {
        suspend fun fix(html: String): String {
            if (!html.contains("<img", ignoreCase = true)) return html
            val body = Jsoup.parseBodyFragment(html).body()
            var changed = false
            for (img in body.select("img[src]")) {
                val src = img.attr("src")
                if (src.startsWith(ChapterStore.IMAGE_SCHEME) || src.startsWith("data:")) continue
                val url = if (src.startsWith("//")) "https:$src" else src
                val (bytes, mime) = ao3Client.fetchBytes(url) ?: continue
                img.attr("src", chapterStore.saveImage(workId, "${hash(url)}.${ext(mime)}", bytes, mime))
                changed = true
            }
            return if (changed) body.html() else html
        }
        return c.copy(
            paragraphs = c.paragraphs.map { fix(it) },
            notesBefore = c.notesBefore?.let { fix(it) },
            notesAfter = c.notesAfter?.let { fix(it) },
        )
    }

    /**
     * Makes sure a work added from elsewhere (e.g. the Firefox extension) has a row to show.
     * Fetches its info logged-out (no AO3 history entry); falls back to the title we were given.
     */
    suspend fun ensureWork(id: Long, title: String?, author: String?) {
        if (dao.work(id) != null) return
        val d = runCatching { ao3.workDetailAnonymous(id) }.getOrNull()
        if (d != null) {
            saveDetail(d, subscribed = false)
            return
        }
        dao.upsertWork(
            com.moonreader.app.data.db.WorkEntity(
                id = id, title = title?.takeIf { it.isNotBlank() } ?: "Work $id",
                authors = author?.takeIf { it.isNotBlank() }?.let { listOf(com.moonreader.app.data.model.Author(it, it, it)) } ?: emptyList(),
                fandoms = emptyList(), rating = "", warnings = emptyList(), categories = emptyList(), relationships = emptyList(),
                characters = emptyList(), freeforms = emptyList(), summary = "", words = 0, chaptersPosted = 0, chaptersTotal = null,
                updated = "", updatedEpoch = 0L, kudos = 0, bookmarks = 0, hits = 0, comments = 0, complete = false, language = "",
            )
        )
    }

    /**
     * Marks a chapter read/unread from the Firefox extension. Chapters the app doesn't have yet are
     * created as numbered placeholders; their mark moves to the real chapter when the list is loaded.
     */
    suspend fun markChapterFromBrowser(workId: Long, chapterId: Long?, position: Int, read: Boolean) {
        if (position < 1) return
        val chapters = dao.chapters(workId)
        val ch = chapters.firstOrNull { chapterId != null && chapterId > 0 && it.id == chapterId }
            ?: chapters.firstOrNull { it.position == position }
        if (ch != null) {
            dao.setChapterRead(ch.id, read)
        } else {
            dao.upsertChapters(listOf(ChapterEntity(-(workId * 10_000 + position), workId, position, "", "", read = read)))
        }
        dao.setReaderOpened(workId)
    }

    /** "Keep reading" follows the browser if that's where the work was read most recently. */
    suspend fun setPositionFromBrowser(workId: Long, position: Int, at: Long) {
        if (position < 1) return
        val lastInApp = dao.allHistory().firstOrNull { it.workId == workId }?.openedAt ?: 0L
        if (at < lastInApp) return
        dao.setLastChapter(workId, position - 1)
        dao.setReaderOpened(workId)
    }

    // ------------------------------------------------------------ to-read / queue / history

    /** [fromWorkPage]: added on the work's own info page, so logged-in-only works can be downloaded too. */
    suspend fun addToRead(summary: WorkSummary?, id: Long, fromWorkPage: Boolean = false, userInitiated: Boolean = true) {
        summary?.let { upsertSummary(it) }
        dao.addToRead(ToReadEntity(id, now()))
        Scheduler.download(context, id, allowHistory = fromWorkPage, userInitiated = userInitiated)
    }

    /** Removing a work from the to-read list also deletes its downloaded copy to free space. */
    suspend fun removeToRead(id: Long) {
        dao.removeToRead(id)
        Scheduler.cancelDownload(context, id)
        deleteDownload(id)
    }

    suspend fun deleteDownload(id: Long) {
        for (ch in dao.chapters(id)) {
            if (ch.downloaded) {
                chapterStore.delete(ch.id)
                dao.setChapterDownloaded(ch.id, false)
            }
        }
        chapterStore.deleteImages(id)
        dao.setDownloaded(id, false)
    }

    /**
     * Deletes chapters cached while reading online for works that aren't on the to-read list.
     * Returns how many works were cleaned up. Reading progress is kept.
     */
    suspend fun clearReadingCache(): Int {
        val keep = dao.allToRead().map { it.workId }.toSet()
        val works = dao.allChapters().filter { it.downloaded && it.workId !in keep }.map { it.workId }.toSet()
        works.forEach { deleteDownload(it) }
        return works.size
    }

    /** Returns false when the queue is full. */
    suspend fun addToQueue(summary: WorkSummary?, id: Long): Boolean {
        val limit = settings.current().queueLimit.coerceIn(1, 50)
        if (dao.queue().any { it.workId == id }) return true
        if (dao.queueCount() >= limit) return false
        summary?.let { upsertSummary(it) }
        dao.addQueue(QueueEntity(id, dao.queueMaxPos() + 1))
        return true
    }

    suspend fun removeFromQueue(id: Long) = dao.removeQueue(id)

    suspend fun reorderQueue(ids: List<Long>) = dao.reorderQueue(ids)

    /** Removes [currentId] from the queue and returns the next work's id, if any. */
    suspend fun nextInQueue(currentId: Long): Long? {
        dao.removeQueue(currentId)
        return dao.queue().firstOrNull()?.workId
    }

    suspend fun addHistory(id: Long) {
        if (dao.work(id) == null) return
        dao.upsertHistory(LocalHistoryEntity(id, now()))
        dao.trimHistory()
    }
}
