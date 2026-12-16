package com.moonreader.app.data.net

import com.moonreader.app.data.model.Author
import com.moonreader.app.data.model.ChapterContent
import com.moonreader.app.data.model.ChapterInfo
import com.moonreader.app.data.model.NavigateResult
import com.moonreader.app.data.model.Page
import com.moonreader.app.data.model.SeriesDetail
import com.moonreader.app.data.model.SeriesRef
import com.moonreader.app.data.model.SeriesSummary
import com.moonreader.app.data.model.UserProfile
import com.moonreader.app.data.model.WorkDetail
import com.moonreader.app.data.model.WorkSummary
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.net.URLDecoder

/** Turns AO3 HTML into app models. All selectors live here so site changes are easy to fix. */
object Ao3Parser {
    private val WORK_HREF = Regex("/works/(\\d+)$")
    private val SERIES_HREF = Regex("/series/(\\d+)")
    private val CHAPTER_HREF = Regex("/chapters/(\\d+)")
    private val USER_HREF = Regex("/users/([^/?#]+)(?:/pseuds/([^/?#]+))?")

    fun num(s: String?): Int = s?.replace(",", "")?.trim()?.toIntOrNull() ?: 0

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    fun authorFrom(a: Element): Author {
        val m = USER_HREF.find(a.attr("href"))
        val user = m?.groupValues?.get(1)?.let(::decode) ?: ""
        val pseud = m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.let(::decode) ?: user
        return Author(a.text(), user, pseud)
    }

    private fun summaryText(el: Element?): String {
        if (el == null) return ""
        val ps = el.select("p")
        return if (ps.isEmpty()) el.text() else ps.joinToString("\n\n") { it.text() }
    }

    private fun parseChapters(s: String?): Pair<Int, Int?> {
        val parts = s?.split("/") ?: return 0 to null
        return num(parts.getOrNull(0)) to parts.getOrNull(1)?.trim()?.toIntOrNull()
    }

    fun loggedInUser(doc: Document): String? {
        val body = doc.body() ?: return null
        if (!body.hasClass("logged-in")) return null
        return doc.select("#greeting a").firstNotNullOfOrNull { a ->
            Regex("^/users/([^/]+)$").find(a.attr("href"))?.groupValues?.get(1)
        } ?: ""
    }

    fun unavailableMessage(doc: Document): String {
        val loc = doc.location()
        val text = doc.text()
        return when {
            loc.contains("/users/login") -> "This work is only available to logged-in AO3 users. Please log in."
            text.contains("adult content", true) -> "AO3 is showing an adult content warning that couldn't be bypassed."
            else -> "Couldn't read this work. It may have been deleted or hidden."
        }
    }

    fun totalPages(doc: Document): Int {
        val pag = doc.selectFirst("ol.pagination") ?: return 1
        return pag.select("li").mapNotNull { it.text().trim().toIntOrNull() }.maxOrNull() ?: 1
    }

    // ------------------------------------------------------------------ listings

    fun parseWorkBlurbs(doc: Document): List<WorkSummary> =
        doc.select("li.blurb").mapNotNull { runCatching { parseBlurb(it) }.getOrNull() }

    fun parseBlurb(li: Element): WorkSummary? {
        val heading = li.selectFirst("h4.heading") ?: return null
        val titleA = heading.select("a").firstOrNull { WORK_HREF.containsMatchIn(it.attr("href")) } ?: return null
        val id = WORK_HREF.find(titleA.attr("href"))!!.groupValues[1].toLong()
        var authors = heading.select("a[rel=author]").map(::authorFrom)
        if (authors.isEmpty()) authors = listOf(Author(if (heading.text().contains("Anonymous")) "Anonymous" else "Orphaned / Unknown", "", ""))
        val req = li.selectFirst("ul.required-tags")
        val categories = req?.selectFirst("span.category")?.attr("title")
            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() && !it.equals("No category", true) }.orEmpty()
        val tags = li.selectFirst("ul.tags")
        fun t(cls: String) = tags?.select("li.$cls a.tag")?.map { it.text() }.orEmpty()
        val stats = li.selectFirst("dl.stats")
        fun s(cls: String) = stats?.selectFirst("dd.$cls")?.text()
        val (posted, total) = parseChapters(s("chapters"))
        return WorkSummary(
            id = id,
            title = titleA.text(),
            authors = authors,
            fandoms = li.select("h5.fandoms a.tag").map { it.text() },
            rating = req?.selectFirst("span.rating")?.attr("title").orEmpty(),
            warnings = t("warnings"),
            categories = categories,
            relationships = t("relationships"),
            characters = t("characters"),
            freeforms = t("freeforms"),
            summary = summaryText(li.selectFirst("blockquote.summary")),
            words = num(s("words")),
            chaptersPosted = posted,
            chaptersTotal = total,
            updated = li.selectFirst("p.datetime")?.text().orEmpty(),
            kudos = num(s("kudos")),
            bookmarks = num(s("bookmarks")),
            hits = num(s("hits")),
            comments = num(s("comments")),
            complete = total != null && posted >= total,
            language = s("language").orEmpty(),
        )
    }

    fun parseSeriesBlurbs(doc: Document): List<SeriesSummary> = doc.select("li.series.blurb").mapNotNull { li ->
        val a = li.select("h4.heading a").firstOrNull { SERIES_HREF.containsMatchIn(it.attr("href")) } ?: return@mapNotNull null
        val stats = li.selectFirst("dl.stats")
        SeriesSummary(
            id = SERIES_HREF.find(a.attr("href"))!!.groupValues[1].toLong(),
            title = a.text(),
            authors = li.select("a[rel=author]").map { it.text() },
            fandoms = li.select("h5.fandoms a.tag").map { it.text() },
            summary = summaryText(li.selectFirst("blockquote.summary")),
            words = num(stats?.selectFirst("dd.words")?.text()),
            works = num(stats?.selectFirst("dd.works")?.text()),
            updated = li.selectFirst("p.datetime")?.text().orEmpty(),
        )
    }

    fun parseSubscriptionWorkIds(doc: Document): List<Long> =
        doc.select("dl.subscription dt").mapNotNull { dt ->
            dt.select("a").firstNotNullOfOrNull { a -> Regex("^/works/(\\d+)$").find(a.attr("href"))?.groupValues?.get(1)?.toLong() }
        }.distinct()

    /** Series subscriptions: each entry's first link is the series itself (the byline comes after). */
    fun parseSubscriptionSeries(doc: Document): List<Pair<Long, String>> =
        doc.select("dl.subscription dt").mapNotNull { dt ->
            dt.select("a").firstNotNullOfOrNull { a ->
                Regex("^/series/(\\d+)$").find(a.attr("href"))?.groupValues?.get(1)?.toLong()?.let { it to a.text() }
            }
        }.distinctBy { it.first }

    /** Creator subscriptions: the entry's link is /users/NAME. */
    fun parseSubscriptionUsers(doc: Document): List<String> =
        doc.select("dl.subscription dt").mapNotNull { dt ->
            dt.select("a").firstNotNullOfOrNull { a ->
                Regex("^/users/([^/?#]+)$").find(a.attr("href"))?.groupValues?.get(1)?.let { decode(it) }
            }
        }.distinct()

    // ------------------------------------------------------------------ work page

    fun isSubscribed(doc: Document) = doc.select("form").any { f ->
        f.attr("action").contains("/subscriptions") &&
            f.select("input").any { it.attr("name") == "_method" && it.attr("value").equals("delete", true) }
    }

    fun hasBookmark(doc: Document) =
        doc.select("a").any { Regex("^/bookmarks/\\d+/edit$").matches(it.attr("href")) } ||
            doc.select("form").any { Regex("/bookmarks/\\d+$").containsMatchIn(it.attr("action")) }

    fun parseWork(doc: Document, id: Long): WorkDetail {
        val meta = doc.selectFirst("dl.work.meta") ?: throw Ao3Exception(unavailableMessage(doc))
        fun tags(cls: String) = meta.select("dd.$cls a.tag").map { it.text() }
        val stats = meta.selectFirst("dl.stats")
        fun s(cls: String) = stats?.selectFirst("dd.$cls")?.text()
        val preface = doc.selectFirst("div.preface.group")
        val title = (preface?.selectFirst("h2.title") ?: doc.selectFirst("h2.title"))?.text().orEmpty()
        val byline = preface?.selectFirst("h3.byline") ?: doc.selectFirst("h3.byline")
        var authors = byline?.select("a[rel=author]")?.map(::authorFrom).orEmpty()
        if (authors.isEmpty()) authors = listOf(Author(byline?.text()?.ifBlank { null } ?: "Anonymous", "", ""))
        val (posted, total) = parseChapters(s("chapters"))
        val published = s("published").orEmpty()
        val statusDate = s("status") ?: published
        val statusLabel = stats?.selectFirst("dt.status")?.text()?.trimEnd(':') ?: "Published"
        val series = meta.select("dd.series span.position").mapNotNull { span ->
            val a = span.select("a").firstOrNull { SERIES_HREF.containsMatchIn(it.attr("href")) } ?: return@mapNotNull null
            SeriesRef(
                SERIES_HREF.find(a.attr("href"))!!.groupValues[1].toLong(), a.text(),
                Regex("Part (\\d+)").find(span.text())?.groupValues?.get(1)?.toIntOrNull() ?: 0
            )
        }
        val summary = WorkSummary(
            id = id,
            title = title,
            authors = authors,
            fandoms = tags("fandom"),
            rating = tags("rating").firstOrNull().orEmpty(),
            warnings = tags("warning"),
            categories = tags("category"),
            relationships = tags("relationship"),
            characters = tags("character"),
            freeforms = tags("freeform"),
            summary = summaryText(preface?.selectFirst("div.summary blockquote.userstuff")),
            words = num(s("words")),
            chaptersPosted = posted,
            chaptersTotal = total,
            updated = statusDate,
            kudos = num(s("kudos")),
            bookmarks = num(s("bookmarks")),
            hits = num(s("hits")),
            comments = num(s("comments")),
            complete = total != null && posted >= total,
            language = meta.selectFirst("dd.language")?.text().orEmpty(),
        )
        return WorkDetail(
            summary = summary,
            published = published,
            statusLabel = statusLabel,
            series = series,
            collections = meta.select("dd.collections a").map { it.text() },
            subscribed = isSubscribed(doc),
            bookmarked = hasBookmark(doc),
        )
    }

    fun parseNavigate(doc: Document): List<ChapterInfo> =
        doc.select("ol.chapter.index li").mapIndexedNotNull { i, li ->
            val a = li.selectFirst("a") ?: return@mapIndexedNotNull null
            val cid = CHAPTER_HREF.find(a.attr("href"))?.groupValues?.get(1)?.toLongOrNull() ?: return@mapIndexedNotNull null
            ChapterInfo(
                id = cid,
                position = i + 1,
                title = a.text().replace(Regex("^\\d+\\.\\s*"), ""),
                date = li.selectFirst("span.datetime")?.text()?.trim('(', ')', ' ').orEmpty(),
            )
        }

    fun parseNavigateResult(doc: Document): NavigateResult {
        val heading = doc.selectFirst("h2.heading")
        val title = heading?.select("a")?.firstOrNull { WORK_HREF.containsMatchIn(it.attr("href")) }?.text().orEmpty()
        val authors = heading?.select("a[rel=author]")?.map(::authorFrom).orEmpty()
        return NavigateResult(title, authors, parseNavigate(doc))
    }

    /** The creator's work skin, if any (AO3 scopes every rule to #workskin). */
    fun workSkinCss(doc: Document): String =
        doc.select("style").map { it.data() }.filter { it.contains("#workskin") }.joinToString("\n")

    // ------------------------------------------------------------------ chapter text

    private val INLINE = setOf(
        "a", "b", "strong", "i", "em", "u", "s", "strike", "span", "sub", "sup", "small", "big",
        "font", "code", "abbr", "del", "ins", "img", "cite", "q", "mark"
    )

    /** Splits a chapter body into paragraph-sized HTML blocks for a lazily rendered list. */
    fun splitBlocks(el: Element): List<String> {
        val out = mutableListOf<String>()
        val pending = StringBuilder()
        fun flush() {
            if (pending.isNotBlank()) out += "<p>$pending</p>"
            pending.clear()
        }
        for (node in el.childNodes()) {
            when (node) {
                is TextNode -> if (!node.isBlank) pending.append(node.outerHtml())
                is Element -> {
                    val tag = node.tagName().lowercase()
                    when {
                        tag == "br" -> pending.append("<br>")
                        tag in INLINE -> pending.append(node.outerHtml())
                        else -> {
                            flush()
                            when {
                                tag == "hr" -> out += "<hr>"
                                tag == "div" && node.children().size > 3 -> {
                                    // keep the wrapper's alignment / skin classes on each piece
                                    val attrs = node.attributes().html()
                                    val inner = splitBlocks(node)
                                    out += if (attrs.isBlank()) inner else inner.map { if (it == "<hr>") it else "<div$attrs>$it</div>" }
                                }
                                else -> out += node.outerHtml()
                            }
                        }
                    }
                }
            }
        }
        flush()
        return out.filter { it == "<hr>" || it.contains("<img", ignoreCase = true) || Jsoup.parseBodyFragment(it).text().isNotBlank() }
    }

    private fun notesHtml(label: String, el: Element?): String? =
        el?.html()?.takeIf { it.isNotBlank() }?.let { "<p><b>$label</b></p>$it" }

    fun parseChapterDiv(div: Element, chapterId: Long): ChapterContent {
        val start = div.select("> div.chapter.preface").firstOrNull()
        val body = div.selectFirst("> div.userstuff") ?: div.selectFirst("div.userstuff[role=article]")
            ?: div.selectFirst("div.userstuff") ?: throw Ao3Exception("Couldn't find the chapter text.")
        body.select("h3.landmark").remove()
        val before = listOfNotNull(
            notesHtml("Chapter summary", start?.selectFirst("div.summary blockquote.userstuff")),
            notesHtml("Notes", start?.selectFirst("div.notes blockquote.userstuff")),
        ).joinToString("").ifBlank { null }
        return ChapterContent(
            chapterId = chapterId,
            title = start?.selectFirst("h3.title")?.text().orEmpty(),
            paragraphs = splitBlocks(body),
            notesBefore = before,
            notesAfter = notesHtml("End notes", div.selectFirst("div.end.notes blockquote.userstuff")),
        )
    }

    private fun parseSingle(doc: Document, chapterId: Long): ChapterContent {
        val body = doc.selectFirst("#chapters > div.userstuff") ?: doc.selectFirst("#chapters div.userstuff")
            ?: throw Ao3Exception(unavailableMessage(doc))
        body.select("h3.landmark").remove()
        return ChapterContent(
            chapterId = chapterId,
            title = "",
            paragraphs = splitBlocks(body),
            notesBefore = notesHtml("Notes", doc.selectFirst("div.preface.group div.notes blockquote.userstuff")),
            notesAfter = notesHtml("End notes", doc.selectFirst("#work_endnotes blockquote.userstuff")
                ?: doc.selectFirst("div.afterword div.end.notes blockquote.userstuff")),
        )
    }

    fun parseChapterDoc(doc: Document, chapterId: Long): ChapterContent {
        val div = doc.selectFirst("#chapters > div.chapter")
        val c = if (div != null) parseChapterDiv(div, chapterId) else parseSingle(doc, chapterId)
        return c.copy(css = workSkinCss(doc))
    }

    fun parseFullWork(doc: Document): List<ChapterContent> {
        val css = workSkinCss(doc)
        val divs = doc.select("#chapters > div.chapter")
        if (divs.isEmpty()) return listOf(parseSingle(doc, 0L).copy(css = css))
        return divs.map { d ->
            val cid = d.selectFirst("h3.title a")?.let { CHAPTER_HREF.find(it.attr("href"))?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
            parseChapterDiv(d, cid).copy(css = css)
        }
    }

    // ------------------------------------------------------------------ series & users

    fun parseSeries(doc: Document, id: Long, page: Int): SeriesDetail {
        val meta = doc.selectFirst("dl.series.meta")
        val fields = mutableMapOf<String, Element>()
        meta?.select("> dt")?.forEach { dt -> dt.nextElementSibling()?.let { fields[dt.text().trimEnd(':').lowercase()] = it } }
        val stats = meta?.selectFirst("dl.stats")
        fun s(cls: String) = stats?.selectFirst("dd.$cls")?.text()
        return SeriesDetail(
            id = id,
            title = doc.selectFirst("h2.heading")?.text().orEmpty(),
            authors = meta?.select("a[rel=author]")?.map(::authorFrom).orEmpty(),
            begun = fields["series begun"]?.text().orEmpty(),
            updated = fields["series updated"]?.text().orEmpty(),
            description = fields["description"]?.let { summaryText(it.selectFirst("blockquote") ?: it) }.orEmpty(),
            notes = fields["notes"]?.let { summaryText(it.selectFirst("blockquote") ?: it) }.orEmpty(),
            words = num(s("words")),
            worksCount = num(s("works")),
            complete = s("complete").orEmpty(),
            bookmarks = num(s("bookmarks")),
            subscribed = isSubscribed(doc),
            bookmarked = hasBookmark(doc),
            works = Page(parseWorkBlurbs(doc), page, totalPages(doc).coerceAtLeast(page)),
        )
    }

    fun parseProfile(doc: Document, username: String): UserProfile {
        val meta = doc.selectFirst("div.profile dl.meta") ?: doc.selectFirst("dl.meta")
        val fields = meta?.select("> dt")?.mapNotNull { dt ->
            val dd = dt.nextElementSibling() ?: return@mapNotNull null
            dt.text().trimEnd(':') to dd.text()
        }.orEmpty()
        return UserProfile(
            username = username,
            heading = doc.selectFirst("div.user.home h2.heading")?.text() ?: username,
            fields = fields,
            bio = summaryText(doc.selectFirst("div.bio blockquote.userstuff")),
        )
    }
}

/** Collects the submittable fields of an HTML form (like a browser would). */
object FormHelper {
    fun collect(form: Element): MutableList<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var submitAdded = false
        for (el in form.select("input, textarea, select")) {
            val name = el.attr("name")
            if (name.isBlank() || el.hasAttr("disabled")) continue
            when (el.tagName().lowercase()) {
                "textarea" -> out += name to el.`val`()
                "select" -> {
                    val opt = el.selectFirst("option[selected]") ?: el.selectFirst("option")
                    if (opt != null) out += name to opt.attr("value")
                }
                else -> when (el.attr("type").lowercase()) {
                    "checkbox", "radio" -> if (el.hasAttr("checked")) out += name to el.attr("value").ifEmpty { "on" }
                    "submit" -> if (!submitAdded) {
                        out += name to el.attr("value"); submitAdded = true
                    }
                    "button", "image", "file", "reset" -> Unit
                    else -> out += name to el.attr("value")
                }
            }
        }
        return out
    }

    fun MutableList<Pair<String, String>>.setField(name: String, value: String) {
        removeAll { it.first == name }
        add(name to value)
    }
}
