package com.moonreader.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.moonreader.app.data.model.CATEGORIES
import com.moonreader.app.data.model.RATINGS
import com.moonreader.app.data.model.WARNINGS
import com.moonreader.app.data.model.AO3_LANGUAGES
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.allLanguages
import com.moonreader.app.data.net.TagKind

enum class FilterKind { KEYWORD, TAG, BOOKMARKS, LOCAL }

private fun triState(id: Int, inc: List<Int>, exc: List<Int>) = when (id) {
    in inc -> 1
    in exc -> -1
    else -> 0
}

private fun cycle(id: Int, inc: List<Int>, exc: List<Int>): Pair<List<Int>, List<Int>> = when (id) {
    in inc -> (inc - id) to (exc + id)
    in exc -> inc to (exc - id)
    else -> (inc + id) to exc
}

fun sortOptions(kind: FilterKind): List<Pair<String, String>> = when (kind) {
    FilterKind.BOOKMARKS -> listOf("created_at" to "Date bookmarked", "bookmarkable_date" to "Date updated")
    FilterKind.LOCAL -> listOf(
        "added" to "Date added", "revised_at" to "Date updated", "title_to_sort_on" to "Title",
        "authors_to_sort_on" to "Author", "word_count" to "Word count", "kudos_count" to "Kudos",
    )
    else -> (if (kind == FilterKind.KEYWORD) listOf("_score" to "Best match") else emptyList()) + listOf(
        "revised_at" to "Date updated", "created_at" to "Date posted", "authors_to_sort_on" to "Author",
        "title_to_sort_on" to "Title", "word_count" to "Word count", "hits" to "Hits",
        "kudos_count" to "Kudos", "comments_count" to "Comments", "bookmarks_count" to "Bookmarks",
    )
}

@Composable
private fun Field(label: String, value: String, number: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth(), onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(if (number) it.filter(Char::isDigit) else it) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = modifier,
    )
}

/** Every AO3 filter option, adapted to the listing type, plus MoonReader's extras. */
@Composable
fun FilterForm(filter: WorkFilter, kind: FilterKind, onChange: (WorkFilter) -> Unit) {
    val f = filter
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // fandom first in keyword search: it's what most searches start with
        // (tag search starts from a tag already, so there it stays with the other tags)
        if (kind != FilterKind.TAG) TagField(f.fandoms, { onChange(f.copy(fandoms = it)) }, "Fandoms", kind = TagKind.FANDOM)

        SectionLabel("Sort")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val opts = sortOptions(kind)
            SimpleDropdown("Sort by", opts, f.sortColumn.takeIf { s -> opts.any { it.first == s } } ?: opts.first().first) {
                onChange(f.copy(sortColumn = it))
            }
        }
        if (kind != FilterKind.BOOKMARKS) {
            ChoiceChips(listOf("desc" to "Descending", "asc" to "Ascending"), f.sortDirection) { onChange(f.copy(sortDirection = it)) }
        }

        if (kind != FilterKind.KEYWORD) {
            Field(if (kind == FilterKind.LOCAL) "Search title, summary, tags" else "Search within results", f.query) { onChange(f.copy(query = it)) }
        }
        if (kind == FilterKind.KEYWORD) {
            Field("Title", f.title) { onChange(f.copy(title = it)) }
            Field("Creator(s)", f.creators) { onChange(f.copy(creators = it)) }
        }

        SectionLabel("Rating")
        FlowRowCompat {
            RATINGS.forEach { (id, name) ->
                TriChip(name, triState(id, f.ratingIds, f.excludeRatingIds)) {
                    val (i, e) = cycle(id, f.ratingIds, f.excludeRatingIds)
                    onChange(f.copy(ratingIds = i, excludeRatingIds = e))
                }
            }
        }
        if (kind == FilterKind.KEYWORD) {
            Text(
                "Tap once to include, twice to exclude. Keyword search only sends one included rating to AO3; the rest is filtered on your device.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        SectionLabel("Archive warnings")
        FlowRowCompat {
            WARNINGS.forEach { (id, name) ->
                TriChip(name, triState(id, f.warningIds, f.excludeWarningIds)) {
                    val (i, e) = cycle(id, f.warningIds, f.excludeWarningIds)
                    onChange(f.copy(warningIds = i, excludeWarningIds = e))
                }
            }
        }

        SectionLabel("Categories")
        FlowRowCompat {
            CATEGORIES.forEach { (id, name) ->
                TriChip(name, triState(id, f.categoryIds, f.excludeCategoryIds)) {
                    val (i, e) = cycle(id, f.categoryIds, f.excludeCategoryIds)
                    onChange(f.copy(categoryIds = i, excludeCategoryIds = e))
                }
            }
        }

        if (kind != FilterKind.BOOKMARKS) {
            SectionLabel("Completion")
            ChoiceChips(listOf("" to "All", "T" to "Complete only", "F" to "In progress only"), f.complete) { onChange(f.copy(complete = it)) }
        }
        SectionLabel("Crossovers")
        ChoiceChips(listOf("" to "Include", "F" to "Exclude", "T" to "Only crossovers"), f.crossover) { onChange(f.copy(crossover = it)) }
        if (kind == FilterKind.KEYWORD || kind == FilterKind.LOCAL) {
            SwitchRow("Single chapter works only", f.singleChapter) { onChange(f.copy(singleChapter = it)) }
        }

        SectionLabel("Word count")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Minimum words", f.wordsFrom, number = true, modifier = Modifier.weight(1f)) { onChange(f.copy(wordsFrom = it)) }
            Field("Maximum words", f.wordsTo, number = true, modifier = Modifier.weight(1f)) { onChange(f.copy(wordsTo = it)) }
        }

        if (kind == FilterKind.TAG) {
            SectionLabel("Date updated")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("From (YYYY-MM-DD)", f.dateFrom, modifier = Modifier.weight(1f)) { onChange(f.copy(dateFrom = it)) }
                Field("To (YYYY-MM-DD)", f.dateTo, modifier = Modifier.weight(1f)) { onChange(f.copy(dateTo = it)) }
            }
        }
        if (kind == FilterKind.KEYWORD) {
            Field("Date updated (e.g. \"< 2 weeks\", \"> 1 year\")", f.revisedAt) { onChange(f.copy(revisedAt = it)) }
        }

        SectionLabel(if (kind == FilterKind.TAG) "Tags (comma separated)" else "More tags (comma separated)")
        if (kind == FilterKind.TAG) TagField(f.fandoms, { onChange(f.copy(fandoms = it)) }, "Fandoms", kind = TagKind.FANDOM)
        TagField(f.characters, { onChange(f.copy(characters = it)) }, "Characters", kind = TagKind.CHARACTER)
        TagField(f.relationships, { onChange(f.copy(relationships = it)) }, "Relationships", kind = TagKind.RELATIONSHIP)
        TagField(f.freeforms, { onChange(f.copy(freeforms = it)) }, "Additional tags", kind = TagKind.FREEFORM)
        TagField(f.excludedTags, { onChange(f.copy(excludedTags = it)) }, "Exclude tags")

        LanguagePicker(f.allLanguages()) { onChange(f.copy(languages = it, language = "")) }



        if (kind == FilterKind.KEYWORD) {
            SectionLabel("Stats (e.g. \">1000\", \"100-500\")")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Hits", f.hits, modifier = Modifier.weight(1f)) { onChange(f.copy(hits = it)) }
                Field("Kudos", f.kudos, modifier = Modifier.weight(1f)) { onChange(f.copy(kudos = it)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Comments", f.comments, modifier = Modifier.weight(1f)) { onChange(f.copy(comments = it)) }
                Field("Bookmarks", f.bookmarksCount, modifier = Modifier.weight(1f)) { onChange(f.copy(bookmarksCount = it)) }
            }
        }

        if (kind == FilterKind.BOOKMARKS) {
            SectionLabel("Bookmark")
            Field("Search bookmarker's notes & tags", f.bookmarkQuery) { onChange(f.copy(bookmarkQuery = it)) }
            TagField(f.bookmarkerTags, { onChange(f.copy(bookmarkerTags = it)) }, "Bookmarker's tags")
            SwitchRow("Recs only", f.recOnly) { onChange(f.copy(recOnly = it)) }
            SwitchRow("With notes only", f.withNotes) { onChange(f.copy(withNotes = it)) }
        }

        SectionLabel("MoonReader extras")
        SwitchRow("Exclude */Reader works", f.excludeReader, "Hides reader-insert relationships and the Reader character tag") {
            onChange(f.copy(excludeReader = it))
        }
        Field("Maximum number of fandom tags", f.maxFandoms, number = true) { onChange(f.copy(maxFandoms = it)) }
    }
}

/**
 * Language filter: pick any number of languages; works in ANY of them are shown.
 * Shows the common ones first, "More" for the rest, plus a box for codes not in the list.
 */
@Composable
fun LanguagePicker(selected: List<String>, onChange: (List<String>) -> Unit) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var other by remember { mutableStateOf("") }
    val shown = if (expanded) AO3_LANGUAGES else AO3_LANGUAGES.take(8) + AO3_LANGUAGES.drop(8).filter { it.first in selected }
    val extra = selected.filter { code -> AO3_LANGUAGES.none { it.first.equals(code, true) } }
    Column {
        Text(
            if (selected.isEmpty()) "Languages: any" else "Languages: works in any of ${selected.size} selected",
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
        FlowRowCompat {
            shown.forEach { (code, name) ->
                FilterChip(
                    selected = code in selected,
                    onClick = { onChange(if (code in selected) selected - code else selected + code) },
                    label = { Text(name) },
                )
            }
            extra.forEach { code -> FilterChip(selected = true, onClick = { onChange(selected - code) }, label = { Text(code) }) }
            AssistChip(onClick = { expanded = !expanded }, label = { Text(if (expanded) "Fewer" else "More…") })
        }
        if (expanded) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    other, { other = it.trim() }, singleLine = true, modifier = Modifier.weight(1f),
                    label = { Text("Another language code (from AO3's language list)") },
                )
                TextButton(enabled = other.isNotBlank(), onClick = {
                    if (other !in selected) onChange(selected + other)
                    other = ""
                }) { Text("Add") }
            }
        }
    }
}
