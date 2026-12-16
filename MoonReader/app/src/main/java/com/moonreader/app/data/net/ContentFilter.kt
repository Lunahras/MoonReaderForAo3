package com.moonreader.app.data.net

import com.moonreader.app.data.model.CATEGORIES
import com.moonreader.app.data.model.RATINGS
import com.moonreader.app.data.model.WARNINGS
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.WorkSummary
import com.moonreader.app.data.model.allLanguages
import com.moonreader.app.data.model.allTags
import com.moonreader.app.data.model.splitTags
import com.moonreader.app.data.repo.AppSettings

/** On-device filtering applied on top of AO3's own results. */
object ContentFilter {

    /** True for X/Reader, Reader/X, "X x Reader", X/You style relationships or a Reader character tag. */
    fun isReaderInsert(w: WorkSummary): Boolean {
        val rel = w.relationships.any { r ->
            r.split('/', '&').map { it.trim().lowercase() }.any { part ->
                part == "reader" || part == "you" || part.startsWith("reader ") || part.startsWith("you (") ||
                    part.endsWith(" x reader") || part.endsWith(" x you") || part.startsWith("reader x ")
            }
        }
        val chr = w.characters.any {
            val c = it.trim().lowercase()
            c == "reader" || c == "you" || c.startsWith("reader (") || c.startsWith("you (")
        }
        return rel || chr
    }

    private fun ratingName(id: Int) = RATINGS.firstOrNull { it.first == id }?.second.orEmpty()

    fun passes(w: WorkSummary, s: AppSettings, blocked: Set<String>, f: WorkFilter?): Boolean {
        if (!s.showMature && w.rating.equals("Mature", true)) return false
        if (!s.showExplicit && w.rating.equals("Explicit", true)) return false
        if (blocked.isNotEmpty() && w.allTags().any { it.lowercase() in blocked }) return false
        if (f == null) return true
        if (f.excludeReader && isReaderInsert(w)) return false
        f.maxFandoms.trim().toIntOrNull()?.let { if (w.fandoms.size > it) return false }
        f.wordsFrom.trim().toIntOrNull()?.let { if (w.words < it) return false }
        f.wordsTo.trim().toIntOrNull()?.let { if (w.words > it) return false }
        if (f.ratingIds.isNotEmpty() && f.ratingIds.none { ratingName(it).equals(w.rating, true) }) return false
        if (f.excludeRatingIds.any { ratingName(it).equals(w.rating, true) }) return false
        val excl = splitTags(f.excludedTags).map { it.lowercase() }.toSet()
        if (excl.isNotEmpty() && w.allTags().any { it.lowercase() in excl }) return false
        return true
    }

    private fun firstWord(s: String) = s.lowercase().substringBefore(' ')

    /** Full filtering + sorting for the offline to-read list. */
    fun applyLocal(list: List<WorkSummary>, f: WorkFilter, s: AppSettings, blocked: Set<String>): List<WorkSummary> {
        val q = f.query.trim().lowercase()
        fun names(ids: List<Int>, table: List<Pair<Int, String>>) = ids.mapNotNull { id -> table.firstOrNull { it.first == id }?.second }
        val incW = names(f.warningIds, WARNINGS).map(::firstWord)
        val excW = names(f.excludeWarningIds, WARNINGS).map(::firstWord)
        val incC = names(f.categoryIds, CATEGORIES)
        val excC = names(f.excludeCategoryIds, CATEGORIES)
        val langNames = f.allLanguages().mapNotNull { code -> com.moonreader.app.data.model.AO3_LANGUAGES.firstOrNull { it.first.equals(code, true) }?.second?.lowercase() }
        val incTags = (splitTags(f.fandoms) + splitTags(f.characters) + splitTags(f.relationships) + splitTags(f.freeforms)).map { it.lowercase() }
        val filtered = list.filter { w ->
            val all = w.allTags().map { it.lowercase() }
            passes(w, s, blocked, f) &&
                (q.isEmpty() || w.title.lowercase().contains(q) || w.summary.lowercase().contains(q) ||
                    w.authors.any { it.name.lowercase().contains(q) } || all.any { it.contains(q) }) &&
                incW.all { iw -> w.warnings.any { firstWord(it) == iw } } &&
                excW.none { ew -> w.warnings.any { firstWord(it) == ew } } &&
                (incC.isEmpty() || w.categories.any { it in incC }) &&
                w.categories.none { it in excC } &&
                incTags.all { t -> all.any { it.contains(t) } } &&
                (f.complete != "T" || w.complete) && (f.complete != "F" || !w.complete) &&
                (f.crossover != "T" || w.fandoms.size > 1) && (f.crossover != "F" || w.fandoms.size <= 1) &&
                (!f.singleChapter || w.chaptersTotal == 1) &&
                (langNames.isEmpty() || w.language.lowercase() in langNames)
        }
        val sorted = when (f.sortColumn) {
            "title_to_sort_on" -> filtered.sortedBy { it.title.lowercase() }
            "authors_to_sort_on" -> filtered.sortedBy { it.authorLine.lowercase() }
            "word_count" -> filtered.sortedBy { it.words }
            "kudos_count" -> filtered.sortedBy { it.kudos }
            "revised_at" -> filtered.sortedBy { com.moonreader.app.data.model.DateUtil.toEpoch(it.updated) }
            else -> filtered.reversed() // "added": incoming list is newest-first
        }
        return if (f.sortDirection == "desc") sorted.reversed() else sorted
    }
}
