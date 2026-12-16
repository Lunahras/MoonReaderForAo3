package com.moonreader.app.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.moonreader.app.data.model.Author
import com.moonreader.app.data.model.DateUtil
import com.moonreader.app.data.model.SeriesRef
import com.moonreader.app.data.model.WorkSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
@Entity(tableName = "works")
data class WorkEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val authors: List<Author>,
    val fandoms: List<String>,
    val rating: String,
    val warnings: List<String>,
    val categories: List<String>,
    val relationships: List<String>,
    val characters: List<String>,
    val freeforms: List<String>,
    val summary: String,
    val words: Int,
    val chaptersPosted: Int,
    val chaptersTotal: Int?,
    val updated: String,
    val updatedEpoch: Long,
    val published: String = "",
    val statusLabel: String = "",
    val kudos: Int,
    val bookmarks: Int,
    val hits: Int,
    val comments: Int,
    val complete: Boolean,
    val language: String,
    val series: List<SeriesRef> = emptyList(),
    val collections: List<String> = emptyList(),
    // local state
    val readerOpened: Boolean = false,
    val downloaded: Boolean = false,
    val lastChapterIndex: Int = 0,
    val subscribed: Boolean = false,
    val lastFetched: Long = 0,
) {
    fun toSummary() = WorkSummary(
        id, title, authors, fandoms, rating, warnings, categories, relationships, characters, freeforms,
        summary, words, chaptersPosted, chaptersTotal, updated, kudos, bookmarks, hits, comments, complete, language
    )
}

fun WorkSummary.toEntity(existing: WorkEntity?) = WorkEntity(
    id = id, title = title, authors = authors, fandoms = fandoms, rating = rating, warnings = warnings,
    categories = categories, relationships = relationships, characters = characters, freeforms = freeforms,
    summary = summary, words = words, chaptersPosted = chaptersPosted, chaptersTotal = chaptersTotal,
    updated = updated, updatedEpoch = DateUtil.toEpoch(updated), kudos = kudos, bookmarks = bookmarks,
    hits = hits, comments = comments, complete = complete, language = language,
    published = existing?.published ?: "",
    statusLabel = existing?.statusLabel ?: "",
    series = existing?.series ?: emptyList(),
    collections = existing?.collections ?: emptyList(),
    readerOpened = existing?.readerOpened ?: false,
    downloaded = existing?.downloaded ?: false,
    lastChapterIndex = existing?.lastChapterIndex ?: 0,
    subscribed = existing?.subscribed ?: false,
    lastFetched = existing?.lastFetched ?: 0,
)

@Serializable
@Entity(tableName = "chapters", indices = [Index("workId")])
data class ChapterEntity(
    @PrimaryKey val id: Long,
    val workId: Long,
    val position: Int,
    val title: String,
    val date: String,
    val downloaded: Boolean = false,
    val read: Boolean = false,
    val scrollItem: Int = 0,
    val scrollOffset: Int = 0,
) {
    val label: String
        get() = when {
            title.isBlank() -> "Chapter $position"
            title.startsWith("Chapter ", ignoreCase = true) -> title
            else -> "Chapter $position: $title"
        }
}

@Serializable
@Entity(tableName = "to_read")
data class ToReadEntity(@PrimaryKey val workId: Long, val addedAt: Long)

@Serializable
@Entity(tableName = "queue")
data class QueueEntity(@PrimaryKey val workId: Long, val position: Int)

@Serializable
@Entity(tableName = "local_history")
data class LocalHistoryEntity(@PrimaryKey val workId: Long, val openedAt: Long)

@Serializable
@Entity(tableName = "saved_searches")
data class SavedSearchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val mode: String,       // "keyword" or "tag"
    val tag: String,
    val filterJson: String,
    val createdAt: Long,
)

@Entity(tableName = "blocked_tags")
data class BlockedTagEntity(@PrimaryKey val tag: String)

/** Per-work local state used for the moon / circle indicator on listings. */
data class WorkLocalState(
    val workId: Long,
    val downloaded: Boolean,
    val readerOpened: Boolean,
    val readCount: Int,
    val chapterCount: Int,
)

class Converters {
    private val json = Json { ignoreUnknownKeys = true }

    @TypeConverter fun stringsToJson(v: List<String>): String = json.encodeToString(v)
    @TypeConverter fun jsonToStrings(v: String): List<String> = runCatching { json.decodeFromString<List<String>>(v) }.getOrDefault(emptyList())

    @TypeConverter fun authorsToJson(v: List<Author>): String = json.encodeToString(v)
    @TypeConverter fun jsonToAuthors(v: String): List<Author> = runCatching { json.decodeFromString<List<Author>>(v) }.getOrDefault(emptyList())

    @TypeConverter fun seriesToJson(v: List<SeriesRef>): String = json.encodeToString(v)
    @TypeConverter fun jsonToSeries(v: String): List<SeriesRef> = runCatching { json.decodeFromString<List<SeriesRef>>(v) }.getOrDefault(emptyList())
}
