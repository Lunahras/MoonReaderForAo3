package com.moonreader.app.data.importer

import android.content.Context
import android.net.Uri
import com.moonreader.app.data.db.BlockedTagEntity
import com.moonreader.app.data.db.ChapterEntity
import com.moonreader.app.data.db.LocalHistoryEntity
import com.moonreader.app.data.db.MoonDao
import com.moonreader.app.data.db.SavedSearchEntity
import com.moonreader.app.data.db.ToReadEntity
import com.moonreader.app.data.db.WorkEntity
import com.moonreader.app.data.model.Author
import com.moonreader.app.data.model.SeriesRef
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.repo.SettingsRepository
import com.moonreader.app.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jsoup.Jsoup
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class ImportResult(
    val works: Int,
    val toRead: Int,
    val chaptersRead: Int,
    val positions: Int,
    val history: Int,
    val searches: Int,
    val blockedTags: Int,
    val toReadIds: List<Long>,
    val notes: List<String>,
)

/** Merges an Archive Reader backup into MoonReader. Existing MoonReader data is kept. */
class ArchiveReaderImporter(
    private val context: Context,
    private val dao: MoonDao,
    private val settings: SettingsRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

    private fun day(ms: Long?) = ms?.let { dateFmt.format(Instant.ofEpochMilli(it)) }.orEmpty()

    private fun htmlToText(html: String): String {
        if (!html.contains('<')) return html
        val doc = Jsoup.parseBodyFragment(html)
        val ps = doc.select("p")
        return if (ps.isEmpty()) doc.text() else ps.joinToString("\n\n") { it.text() }
    }

    /** Chapters we know only by number get a temporary negative id until AO3's list is loaded. */
    private fun placeholderId(workId: Long, n: Int) = -(workId * 10_000 + n)

    suspend fun import(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val backup = context.contentResolver.openInputStream(uri)?.use { ArchiveReaderParser.parse(it) }
            ?: error("Couldn't open the file.")
        val notes = mutableListOf<String>()
        val now = System.currentTimeMillis()
        val readingById = backup.reading.associateBy { it.workId }
        val posById = backup.positions.associateBy { it.workId }
        val existingWorks = dao.allWorks().associateBy { it.id }
        val existingChapters = dao.allChapters().groupBy { it.workId }

        // ---------------------------------------------------------------- works + chapters
        val workEntities = ArrayList<WorkEntity>()
        val chapterEntities = ArrayList<ChapterEntity>()
        var chaptersRead = 0
        for (w in backup.works.values) {
            val ex = existingWorks[w.id]
            val readSet = readingById[w.id]?.readChapters?.toSet().orEmpty()
            val pos = posById[w.id]
            val opened = pos != null || readSet.isNotEmpty() || readingById[w.id]?.lastReadMs != null

            val meta = if (ex != null && ex.lastFetched > 0) ex else WorkEntity(
                id = w.id,
                title = w.title,
                authors = w.authors.map { a ->
                    Author(if (a.pseud == a.username) a.username else "${a.pseud} (${a.username})", a.username, a.pseud)
                },
                fandoms = w.fandoms, rating = w.rating, warnings = w.warnings, categories = w.categories,
                relationships = w.relationships, characters = w.characters, freeforms = w.freeforms,
                summary = htmlToText(w.summary), words = w.words,
                chaptersPosted = w.chaptersPosted, chaptersTotal = w.chaptersTotal,
                updated = day(w.updatedMs ?: w.publishedMs), updatedEpoch = w.updatedMs ?: w.publishedMs ?: 0L,
                published = day(w.publishedMs), statusLabel = if (w.complete) "Completed" else "Updated",
                kudos = w.kudos, bookmarks = w.bookmarks, hits = w.hits, comments = w.comments,
                complete = w.complete, language = w.language,
                series = w.series.map { SeriesRef(it.id, it.title, it.position) },
                collections = w.collections,
            )
            workEntities += meta.copy(
                readerOpened = (ex?.readerOpened ?: false) || opened,
                downloaded = ex?.downloaded ?: false,
                subscribed = ex?.subscribed ?: false,
                lastChapterIndex = pos?.let { it.chapter - 1 } ?: ex?.lastChapterIndex ?: 0,
                lastFetched = ex?.lastFetched ?: 0L,
            )

            // chapters: keep MoonReader's own if it has them, otherwise build from the backup
            val exChapters = existingChapters[w.id].orEmpty().associateBy { it.position }
            val count = maxOf(w.chaptersPosted, w.chapters.size, readSet.maxOrNull() ?: 0, pos?.chapter ?: 0, exChapters.size)
            if (count == 0 || (readSet.isEmpty() && pos == null && exChapters.isEmpty())) continue
            val ids = w.chapters.map { it.id }
            val idsUsable = w.chapters.size == w.chaptersPosted && ids.all { it > 0 } && ids.toSet().size == ids.size
            for (n in 1..count) {
                val e = exChapters[n]
                val ar = if (idsUsable) w.chapters.firstOrNull { it.number == n } ?: w.chapters.getOrNull(n - 1) else null
                val read = (e?.read ?: false) || n in readSet
                if (n in readSet) chaptersRead++
                val atPos = pos != null && pos.chapter == n && pos.paragraph > 0
                chapterEntities += ChapterEntity(
                    id = e?.id ?: ar?.id ?: placeholderId(w.id, n),
                    workId = w.id,
                    position = n,
                    title = e?.title ?: ar?.title.orEmpty(),
                    date = e?.date.orEmpty(),
                    downloaded = e?.downloaded ?: false,
                    read = read,
                    // Archive Reader stores the paragraph; MoonReader's list has a header item first
                    scrollItem = if (atPos) pos!!.paragraph + 1 else e?.scrollItem ?: 0,
                    scrollOffset = if (atPos) 0 else e?.scrollOffset ?: 0,
                )
            }
        }
        workEntities.chunked(300).forEach { dao.upsertWorks(it) }
        chapterEntities.chunked(500).forEach { dao.upsertChapters(it) }

        // ---------------------------------------------------------------- to-read list (order kept)
        val alreadyToRead = dao.allToRead().map { it.workId }.toSet()
        val newToRead = backup.toRead.filter { it in backup.works && it !in alreadyToRead }
        dao.upsertToRead(newToRead.mapIndexed { i, id -> ToReadEntity(id, now - (newToRead.size - i) * 1000L) })

        // ---------------------------------------------------------------- in-app history (100 most recent)
        val recent = backup.reading.filter { it.lastReadMs != null }.sortedByDescending { it.lastReadMs }.take(100)
        val existingHistory = dao.allHistory().associateBy { it.workId }
        dao.upsertHistory(recent.map { r -> LocalHistoryEntity(r.workId, maxOf(r.lastReadMs!!, existingHistory[r.workId]?.openedAt ?: 0L)) })
        dao.trimHistory()

        // ---------------------------------------------------------------- settings
        var blocked = 0
        val followed = mutableListOf<String>()
        backup.settingsJson?.let { raw ->
            val s = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@let
            fun bool(k: String) = s[k]?.jsonPrimitive?.booleanOrNull
            fun strings(k: String) = runCatching { s[k]!!.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
            strings("neverSeeTags").forEach { dao.addBlocked(BlockedTagEntity(it)); blocked++ }
            followed += runCatching { s["bookmarkedAuthors"]!!.jsonArray.mapNotNull { el ->
                (el as? JsonObject)?.let { o -> (o["username"] ?: o["name"] ?: o["id"])?.jsonPrimitive?.contentOrNull } ?: el.jsonPrimitive.contentOrNull
            } }.getOrDefault(emptyList())
            if (strings("authorsBlocked").isNotEmpty()) notes += "Blocked creators aren't supported in MoonReader, so those weren't imported."
            val lastWork = s["lastWorkOpenedId"]?.jsonPrimitive?.longOrNull
            settings.update { cur ->
                var n = cur
                if (lastWork != null && lastWork > 0 && cur.lastWorkId == 0L) n = n.copy(lastWorkId = lastWork)
                bool("preventLockScreenInReader")?.let { n = n.copy(reader = n.reader.copy(keepScreenOn = it)) }
                bool("hideStatusBarWhenFullscreen")?.let { n = n.copy(reader = n.reader.copy(statusBarInFullscreen = !it)) }
                s["mainColor"]?.jsonPrimitive?.longOrNull?.let { n = n.copy(accentColor = it and 0xFFFFFFFFL) }
                if (bool("nsfwOnAndroidEnabled") == false) n = n.copy(showMature = false, showExplicit = false)
                n
            }
        }

        // ---------------------------------------------------------------- saved searches
        val existingSearches = dao.allSavedSearches()
        val usedNames = existingSearches.map { it.name }.toMutableSet()
        fun unique(name: String): String {
            if (usedNames.add(name)) return name
            var i = 2
            while (!usedNames.add("$name ($i)")) i++
            return "$name ($i)"
        }
        var searches = 0
        suspend fun save(mode: String, tag: String, filter: WorkFilter, name: String) {
            val fj = json.encodeToString(filter)
            if (existingSearches.any { it.mode == mode && it.tag == tag && it.filterJson == fj }) return
            dao.upsertSavedSearch(SavedSearchEntity(name = unique(name), mode = mode, tag = tag, filterJson = fj, createdAt = now))
            searches++
        }
        for (s in backup.searches) {
            val base = WorkFilter(
                sortColumn = "revised_at",
                sortDirection = s.sortDirection,
                query = s.searchInResults,
                excludedTags = s.excludedTags.joinToString(", "),
                wordsFrom = s.wordsFrom.takeIf { it > 0 }?.toString().orEmpty(),
                wordsTo = s.wordsTo.takeIf { it > 0 }?.toString().orEmpty(),
                excludeReader = s.excludeReader,
                maxFandoms = s.maxFandoms.takeIf { it > 0 }?.toString().orEmpty(),
                languages = s.languages.mapNotNull { name ->
                    com.moonreader.app.data.model.AO3_LANGUAGES.firstOrNull { it.second.equals(name, true) || it.first.equals(name, true) }?.first
                },
                complete = when {
                    s.completion.contains("progress", true) || s.completion.contains("wip", true) -> "F"
                    s.completion.contains("complete", true) -> "T"
                    else -> ""
                },
            )
            if (s.includedTags.isEmpty()) {
                // an author "search" in Archive Reader = following that creator
                save("keyword", "", base.copy(creators = s.author, sortColumn = "revised_at"), s.name.ifBlank { "Works by ${s.author}" })
            } else {
                val tag = s.includedTags.first()
                val name = s.name.ifBlank { listOf(tag, s.searchInResults).filter { it.isNotBlank() }.joinToString(" · ") }
                save("tag", tag, base.copy(freeforms = s.includedTags.drop(1).joinToString(", ")), name)
            }
        }
        for (a in followed.distinct()) save("keyword", "", WorkFilter(creators = a, sortColumn = "revised_at"), "Works by $a")
        if (followed.isNotEmpty()) notes += "Followed creators were added as saved searches (\"Works by …\")."

        // works Archive Reader had downloaded: fetch them again (small number)
        backup.downloaded.filter { it in backup.works }.forEach { Scheduler.download(context, it) }

        notes += "Reading positions land on the right paragraph; the exact spot within it may differ slightly."
        notes += "Works will refresh their info from AO3 the first time you open them."

        ImportResult(
            works = backup.works.size,
            toRead = newToRead.size,
            chaptersRead = chaptersRead,
            positions = backup.positions.size,
            history = recent.size,
            searches = searches,
            blockedTags = blocked,
            toReadIds = dao.allToRead().map { it.workId },
            notes = notes,
        )
    }
}
