package com.moonreader.app.data.model

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
data class Author(val name: String, val username: String, val pseud: String)

@Serializable
data class SeriesRef(val id: Long, val title: String, val position: Int)

/** Everything a work listing ("blurb") shows. */
@Serializable
data class WorkSummary(
    val id: Long,
    val title: String,
    val authors: List<Author> = emptyList(),
    val fandoms: List<String> = emptyList(),
    val rating: String = "",
    val warnings: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val freeforms: List<String> = emptyList(),
    val summary: String = "",
    val words: Int = 0,
    val chaptersPosted: Int = 0,
    val chaptersTotal: Int? = null,
    val updated: String = "",
    val kudos: Int = 0,
    val bookmarks: Int = 0,
    val hits: Int = 0,
    val comments: Int = 0,
    val complete: Boolean = false,
    val language: String = "",
) {
    val authorLine: String get() = authors.joinToString(", ") { it.name }
    val chapterLine: String get() = "$chaptersPosted/${chaptersTotal ?: "?"}"
}

data class WorkDetail(
    val summary: WorkSummary,
    val published: String,
    val statusLabel: String,
    val series: List<SeriesRef>,
    val collections: List<String>,
    val subscribed: Boolean,
    val bookmarked: Boolean,
    /** Chapter 1's text – AO3 includes it on the work page, so the reader doesn't need to fetch it again. */
    val firstChapter: ChapterContent? = null,
    /** The kudos/subscribe forms from the same page, so those buttons need one request instead of two. */
    val kudosForm: FormData? = null,
    val subscribeForm: FormData? = null,
)

/** A ready-to-send HTML form (action URL + fields, including AO3's security token). */
data class FormData(val action: String, val fields: List<Pair<String, String>>)

data class ChapterInfo(val id: Long, val position: Int, val title: String, val date: String)

@Serializable
data class ChapterContent(
    val chapterId: Long,
    val title: String,
    val paragraphs: List<String>,
    val notesBefore: String? = null,
    val notesAfter: String? = null,
    /** The work skin's CSS (creator's styles), used for colours, sizes and alignment. */
    val css: String = "",
)

/** Result of a work's chapter index page (doesn't count as a visit in AO3 history). */
data class NavigateResult(val title: String, val authors: List<Author>, val chapters: List<ChapterInfo>)

data class Page<T>(val items: List<T>, val page: Int, val totalPages: Int, val hidden: Int = 0)

data class SeriesSummary(
    val id: Long,
    val title: String,
    val authors: List<String>,
    val fandoms: List<String>,
    val summary: String,
    val words: Int,
    val works: Int,
    val updated: String,
)

data class SeriesDetail(
    val id: Long,
    val title: String,
    val authors: List<Author>,
    val begun: String,
    val updated: String,
    val description: String,
    val notes: String,
    val words: Int,
    val worksCount: Int,
    val complete: String,
    val bookmarks: Int,
    val subscribed: Boolean,
    val bookmarked: Boolean,
    val works: Page<WorkSummary>,
)

data class UserProfile(
    val username: String,
    val heading: String,
    val fields: List<Pair<String, String>>,
    val bio: String,
)

/** Filters shared by keyword search, tag search, bookmarks and the local to-read list. */
@Serializable
data class WorkFilter(
    val query: String = "",
    val title: String = "",
    val creators: String = "",
    val sortColumn: String = "revised_at",
    val sortDirection: String = "desc",
    val ratingIds: List<Int> = emptyList(),
    val excludeRatingIds: List<Int> = emptyList(),
    val warningIds: List<Int> = emptyList(),
    val excludeWarningIds: List<Int> = emptyList(),
    val categoryIds: List<Int> = emptyList(),
    val excludeCategoryIds: List<Int> = emptyList(),
    val fandoms: String = "",
    val characters: String = "",
    val relationships: String = "",
    val freeforms: String = "",
    val excludedTags: String = "",
    val complete: String = "",      // "" all, "T" complete only, "F" WIP only
    val crossover: String = "",     // "" include, "F" exclude, "T" only
    val singleChapter: Boolean = false,
    val wordsFrom: String = "",
    val wordsTo: String = "",
    val dateFrom: String = "",
    val dateTo: String = "",
    val revisedAt: String = "",
    val language: String = "",       // older saved searches: a single language code
    val languages: List<String> = emptyList(), // AO3 language codes; several = any of them (OR)
    val hits: String = "",
    val kudos: String = "",
    val comments: String = "",
    val bookmarksCount: String = "",
    // bookmarks page only
    val bookmarkQuery: String = "",
    val bookmarkerTags: String = "",
    val recOnly: Boolean = false,
    val withNotes: Boolean = false,
    // MoonReader extras
    val excludeReader: Boolean = false,
    val maxFandoms: String = "",
)

/** All languages chosen (newer list, or the single code older saved searches used). */
fun WorkFilter.allLanguages(): List<String> =
    (languages + listOfNotNull(language.trim().takeIf { it.isNotEmpty() })).distinct()

/** Common AO3 languages: code → the name AO3 shows on works. Other codes can be typed in. */
val AO3_LANGUAGES = listOf(
    "en" to "English", "es" to "Español", "fr" to "Français", "de" to "Deutsch", "it" to "Italiano",
    "ptBR" to "Português brasileiro", "ptPT" to "Português europeu", "ru" to "Русский", "zh" to "中文-普通话 國語",
    "ja" to "日本語", "ko" to "한국어", "pl" to "Polski", "nl" to "Nederlands", "tr" to "Türkçe",
    "vi" to "Tiếng Việt", "id" to "Bahasa Indonesia", "sv" to "Svenska", "cs" to "Čeština", "fi" to "Suomi",
    "da" to "Dansk", "no" to "Norsk", "hu" to "Magyar", "th" to "ไทย", "ar" to "العربية", "uk" to "Українська",
    "ca" to "Català", "el" to "Ελληνικά", "he" to "עברית", "ro" to "Română",
)

val RATINGS = listOf(
    9 to "Not Rated", 10 to "General Audiences", 11 to "Teen And Up Audiences", 12 to "Mature", 13 to "Explicit"
)
val WARNINGS = listOf(
    14 to "Creator Chose Not To Use Archive Warnings",
    16 to "No Archive Warnings Apply",
    17 to "Graphic Depictions Of Violence",
    18 to "Major Character Death",
    19 to "Rape/Non-Con",
    20 to "Underage Sex",
)
val CATEGORIES = listOf(116 to "F/F", 22 to "F/M", 21 to "Gen", 23 to "M/M", 2246 to "Multi", 24 to "Other")

fun splitTags(s: String): List<String> = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

fun WorkSummary.allTags(): List<String> = fandoms + warnings + relationships + characters + freeforms

object DateUtil {
    private val iso = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH)
    private val blurb = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    fun toEpoch(s: String): Long {
        val t = s.trim()
        for (f in listOf(iso, blurb)) {
            try {
                return LocalDate.parse(t, f).atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
