package com.moonreader.app.data.net

import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.allLanguages
import com.moonreader.app.data.model.splitTags
import com.moonreader.app.data.repo.AppSettings
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Builds AO3 listing URLs from a [WorkFilter]. */
object SearchUrls {
    private const val B = Ao3Client.BASE

    /** AO3's escaping for tag names used as ids. */
    fun escapeTag(t: String) = t
        .replace("/", "*s*").replace("&", "*a*").replace(".", "*d*").replace("?", "*q*").replace("#", "*h*")

    /** "(language_id:en OR language_id:es)" – AO3's search box accepts this, so several languages work on AO3's side. */
    private fun languageQuery(f: WorkFilter): String {
        val langs = f.allLanguages()
        return if (langs.size > 1) langs.joinToString(" OR ", "(", ")") { "language_id:$it" } else ""
    }

    private fun singleLanguage(f: WorkFilter) = f.allLanguages().singleOrNull().orEmpty()

    private fun wordRange(from: String, to: String): String {
        val f = from.trim().toIntOrNull()
        val t = to.trim().toIntOrNull()
        return when {
            f != null && t != null -> "$f-$t"
            f != null -> ">${(f - 1).coerceAtLeast(0)}"
            t != null -> "<${t + 1}"
            else -> ""
        }
    }

    private fun excluded(f: WorkFilter, blocked: List<String>, includeReader: Boolean = true): String =
        (splitTags(f.excludedTags) + blocked + (if (f.excludeReader && includeReader) listOf("Reader") else emptyList()))
            .distinct().joinToString(",")

    private fun included(f: WorkFilter) =
        (splitTags(f.fandoms) + splitTags(f.characters) + splitTags(f.relationships) + splitTags(f.freeforms)).joinToString(",")

    private fun excludedRatings(f: WorkFilter, s: AppSettings) =
        (f.excludeRatingIds + (if (!s.showMature) listOf(12) else emptyList()) + (if (!s.showExplicit) listOf(13) else emptyList())).distinct()

    fun keyword(f: WorkFilter, page: Int, blocked: List<String>): HttpUrl {
        val b = "$B/works/search".toHttpUrl().newBuilder()
        fun p(k: String, v: String) { if (v.isNotBlank()) b.addQueryParameter("work_search[$k]", v.trim()) }
        // AO3's advanced search has no "exclude tag" field, so exclusions go into the query
        // (and are re-checked on-device by ContentFilter).
        val exclusions = (splitTags(f.excludedTags) + blocked).distinct()
        val query = listOf(f.query, languageQuery(f), exclusions.joinToString(" ") { "-\"${it.replace("\"", "")}\"" })
            .filter { it.isNotBlank() }.joinToString(" ").trim()
        p("query", query)
        p("title", f.title)
        p("creators", f.creators)
        p("revised_at", f.revisedAt)
        p("complete", f.complete)
        p("crossover", f.crossover)
        if (f.singleChapter) p("single_chapter", "1")
        p("word_count", wordRange(f.wordsFrom, f.wordsTo))
        p("language_id", singleLanguage(f))
        p("fandom_names", f.fandoms)
        p("character_names", f.characters)
        p("relationship_names", f.relationships)
        p("freeform_names", f.freeforms)
        f.ratingIds.firstOrNull()?.let { p("rating_ids", it.toString()) }
        f.warningIds.forEach { b.addQueryParameter("work_search[archive_warning_ids][]", "$it") }
        f.categoryIds.forEach { b.addQueryParameter("work_search[category_ids][]", "$it") }
        p("hits", f.hits)
        p("kudos_count", f.kudos)
        p("comments_count", f.comments)
        p("bookmarks_count", f.bookmarksCount)
        p("sort_column", f.sortColumn.ifBlank { "_score" })
        p("sort_direction", f.sortDirection)
        b.addQueryParameter("commit", "Search")
        b.addQueryParameter("page", "$page")
        return b.build()
    }

    fun tag(tag: String, f: WorkFilter, page: Int, s: AppSettings, blocked: List<String>): HttpUrl {
        val b = "$B/works".toHttpUrl().newBuilder()
        fun p(k: String, v: String) { if (v.isNotBlank()) b.addQueryParameter("work_search[$k]", v.trim()) }
        b.addQueryParameter("tag_id", escapeTag(tag.trim()))
        p("sort_column", f.sortColumn.takeIf { it.isNotBlank() && it != "_score" } ?: "revised_at")
        p("sort_direction", f.sortDirection)
        f.ratingIds.forEach { b.addQueryParameter("include_work_search[rating_ids][]", "$it") }
        excludedRatings(f, s).forEach { b.addQueryParameter("exclude_work_search[rating_ids][]", "$it") }
        f.warningIds.forEach { b.addQueryParameter("include_work_search[archive_warning_ids][]", "$it") }
        f.excludeWarningIds.forEach { b.addQueryParameter("exclude_work_search[archive_warning_ids][]", "$it") }
        f.categoryIds.forEach { b.addQueryParameter("include_work_search[category_ids][]", "$it") }
        f.excludeCategoryIds.forEach { b.addQueryParameter("exclude_work_search[category_ids][]", "$it") }
        p("other_tag_names", included(f))
        p("excluded_tag_names", excluded(f, blocked))
        p("crossover", f.crossover)
        p("complete", f.complete)
        p("words_from", f.wordsFrom)
        p("words_to", f.wordsTo)
        p("date_from", f.dateFrom)
        p("date_to", f.dateTo)
        p("query", listOf(f.query, languageQuery(f)).filter { it.isNotBlank() }.joinToString(" "))
        p("language_id", singleLanguage(f))
        b.addQueryParameter("commit", "Sort and Filter")
        b.addQueryParameter("page", "$page")
        return b.build()
    }

    fun bookmarks(user: String, f: WorkFilter, page: Int, s: AppSettings, blocked: List<String>): HttpUrl {
        val b = "$B/users".toHttpUrl().newBuilder().addPathSegment(user).addPathSegment("bookmarks")
        fun p(k: String, v: String) { if (v.isNotBlank()) b.addQueryParameter("bookmark_search[$k]", v.trim()) }
        p("sort_column", if (f.sortColumn == "bookmarkable_date") "bookmarkable_date" else "created_at")
        f.ratingIds.forEach { b.addQueryParameter("include_bookmark_search[rating_ids][]", "$it") }
        excludedRatings(f, s).forEach { b.addQueryParameter("exclude_bookmark_search[rating_ids][]", "$it") }
        f.warningIds.forEach { b.addQueryParameter("include_bookmark_search[archive_warning_ids][]", "$it") }
        f.excludeWarningIds.forEach { b.addQueryParameter("exclude_bookmark_search[archive_warning_ids][]", "$it") }
        f.categoryIds.forEach { b.addQueryParameter("include_bookmark_search[category_ids][]", "$it") }
        f.excludeCategoryIds.forEach { b.addQueryParameter("exclude_bookmark_search[category_ids][]", "$it") }
        p("other_tag_names", included(f))
        p("excluded_tag_names", excluded(f, blocked))
        p("bookmarkable_query", listOf(f.query, languageQuery(f)).filter { it.isNotBlank() }.joinToString(" "))
        p("bookmark_query", f.bookmarkQuery)
        p("other_bookmark_tag_names", f.bookmarkerTags)
        p("language_id", singleLanguage(f))
        if (f.recOnly) p("rec", "1")
        if (f.withNotes) p("with_notes", "1")
        b.addQueryParameter("commit", "Sort and Filter")
        b.addQueryParameter("page", "$page")
        return b.build()
    }
}
