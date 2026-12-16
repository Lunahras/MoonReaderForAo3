package com.moonreader.app.data.net

import com.moonreader.app.data.model.ChapterContent
import com.moonreader.app.data.model.ChapterInfo
import com.moonreader.app.data.model.FormData
import com.moonreader.app.data.model.NavigateResult
import com.moonreader.app.data.model.Page
import com.moonreader.app.data.model.SeriesDetail
import com.moonreader.app.data.model.SeriesSummary
import com.moonreader.app.data.model.UserProfile
import com.moonreader.app.data.model.WorkDetail
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.WorkSummary
import com.moonreader.app.data.net.FormHelper.setField
import com.moonreader.app.data.repo.AppSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** AO3 autocomplete endpoints (/autocomplete/<path>?term=…). */
enum class TagKind(val path: String) { ANY("tag"), FANDOM("fandom"), CHARACTER("character"), RELATIONSHIP("relationship"), FREEFORM("freeform") }

data class BookmarkForm(
    val action: String,
    val fields: List<Pair<String, String>>,
    val notes: String,
    val tags: String,
    val isPrivate: Boolean,
    val rec: Boolean,
    val existing: Boolean,
)

/** High-level AO3 operations (reading, searching and logged-in actions). */
class Ao3Service(private val client: Ao3Client, private val session: SessionStore) {

    val isLoggedIn: Boolean get() = session.username.value != null

    private fun requireUser(action: String): String =
        session.username.value?.takeIf { it.isNotEmpty() } ?: throw Ao3Exception("Please log in to $action.")

    /** If AO3 says we're logged out (expired session), reflect that in the app. */
    private fun syncLogin(doc: Document) {
        val body = doc.body() ?: return
        if (session.username.value != null && body.hasClass("logged-out")) session.setUsername(null)
    }

    private suspend fun get(path: String): Document = client.getDocument(path).also { syncLogin(it) }

    // ------------------------------------------------------------ status / account

    suspend fun fetchNotice(): String? {
        val doc = get("/")
        return doc.select("div.announcement blockquote.userstuff, div.announcement .userstuff")
            .firstOrNull()?.text()?.takeIf { it.isNotBlank() }
    }

    /**
     * Logs in. The password is only held in memory for this single HTTPS request and the
     * char array is wiped afterwards. Only AO3's session cookie is persisted (encrypted).
     */
    suspend fun login(username: String, password: CharArray): String {
        val fields = mutableListOf<Pair<String, String>>()
        try {
            val page = client.getDocument("/users/login")
            Ao3Parser.loggedInUser(page)?.takeIf { it.isNotEmpty() }?.let { session.setUsername(it); return it }
            val form = page.selectFirst("form#new_user")
                ?: page.select("form").firstOrNull { it.attr("action").contains("/users/login") }
                ?: throw Ao3Exception("Couldn't find AO3's login form.")
            fields += FormHelper.collect(form).filterNot { it.first.startsWith("user[") }
            fields += "user[login]" to username.trim()
            fields += "user[password]" to String(password)
            fields += "user[remember_me]" to "1"
            client.post(form.absUrl("action").ifBlank { "/users/login" }, fields)
        } finally {
            password.fill('\u0000')
            fields.clear()
        }
        val home = client.getDocument("/")
        val user = Ao3Parser.loggedInUser(home) ?: throw Ao3Exception("Login failed – check your username and password.")
        val name = user.ifEmpty { username.trim() }
        session.setUsername(name)
        return name
    }

    suspend fun logout() {
        runCatching {
            val doc = client.getDocument("/users/logout")
            doc.select("form").firstOrNull { it.attr("action").contains("/users/logout") }?.let { form ->
                client.post(form.absUrl("action"), FormHelper.collect(form))
            }
        }
        client.cookieJar.clear()
        session.setUsername(null)
    }

    // ------------------------------------------------------------ works & chapters

    /** Logged-in work page. AO3 adds this visit to your reading history (used when YOU open a work). */
    suspend fun workDetail(id: Long): WorkDetail = withExtras(get("/works/$id?view_adult=true"), id)

    /** Work info plus chapter 1's text and the kudos/subscribe forms from the same page. */
    private fun withExtras(doc: Document, id: Long): WorkDetail {
        val d = Ao3Parser.parseWork(doc, id)
        val first = runCatching { Ao3Parser.parseChapterDoc(doc, firstChapterId(doc)) }.getOrNull()
        val kudos = doc.selectFirst("form#new_kudo")?.let { FormData(it.absUrl("action"), FormHelper.collect(it)) }
        val sub = doc.select("form").firstOrNull { it.attr("action").contains("/subscriptions") }
            ?.let { FormData(it.absUrl("action"), FormHelper.collect(it)) }
        return d.copy(firstChapter = first, kudosForm = kudos, subscribeForm = sub)
    }

    /** The first chapter's id on a work page (0 for one-shots: filled in from the chapter list later). */
    private fun firstChapterId(doc: Document): Long =
        doc.selectFirst("#chapters > div.chapter h3.title a")?.attr("href")
            ?.let { Regex("/chapters/(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            ?: doc.selectFirst("#selected_id option")?.attr("value")?.toLongOrNull()
            ?: 0L

    /**
     * Logged-out fetch of the work page: no reading-history entry. Returns null for works that
     * are restricted to logged-in users.
     */
    suspend fun workDetailAnonymous(id: Long): WorkDetail? {
        val doc = client.getDocument("/works/$id?view_adult=true", anonymous = true)
        if (doc.location().contains("/users/login") || doc.selectFirst("dl.work.meta") == null) return null
        return withExtras(doc, id).copy(kudosForm = null, subscribeForm = null) // logged-out forms are no use
    }

    /** The chapter index page. Unlike the work page it isn't recorded in AO3 reading history. */
    suspend fun navigate(id: Long): NavigateResult {
        val doc = get("/works/$id/navigate?view_adult=true")
        val r = Ao3Parser.parseNavigateResult(doc)
        if (r.chapters.isEmpty()) throw Ao3Exception(Ao3Parser.unavailableMessage(doc))
        return r
    }

    suspend fun chapterList(id: Long): List<ChapterInfo> = navigate(id).chapters

    suspend fun chapter(workId: Long, chapterId: Long, anonymous: Boolean = false): ChapterContent {
        val path = "/works/$workId/chapters/$chapterId?view_adult=true"
        if (anonymous) {
            val doc = client.getDocument(path, anonymous = true)
            if (!doc.location().contains("/users/login")) return Ao3Parser.parseChapterDoc(doc, chapterId)
        }
        return Ao3Parser.parseChapterDoc(get(path), chapterId)
    }

    /** Whole work in one page. Tries logged-out first (no history entry) when [anonymous]. */
    suspend fun fullWork(id: Long, anonymous: Boolean = false): List<ChapterContent> {
        val path = "/works/$id?view_adult=true&view_full_work=true"
        if (anonymous) {
            val doc = client.getDocument(path, anonymous = true)
            if (!doc.location().contains("/users/login") && doc.selectFirst("#chapters") != null) return Ao3Parser.parseFullWork(doc)
        }
        return Ao3Parser.parseFullWork(get(path))
    }

    /** Tag suggestions as you type, like the site's own fields. */
    suspend fun autocomplete(kind: TagKind, term: String): List<String> {
        if (term.isBlank()) return emptyList()
        val url = "${Ao3Client.BASE}/autocomplete/${kind.path}".toHttpUrl().newBuilder().addQueryParameter("term", term.trim()).build()
        return runCatching {
            Json.parseToJsonElement(client.getText(url.toString())).jsonArray.mapNotNull { el ->
                val o = el.jsonObject
                (o["name"] ?: o["id"])?.jsonPrimitive?.contentOrNull
            }.distinct()
        }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------ listings

    private suspend fun workPage(url: String, page: Int): Page<WorkSummary> {
        val doc = get(url)
        return Page(Ao3Parser.parseWorkBlurbs(doc), page, Ao3Parser.totalPages(doc).coerceAtLeast(page))
    }

    private suspend fun workPage(url: HttpUrl, page: Int) = workPage(url.toString(), page)

    suspend fun searchWorks(f: WorkFilter, page: Int, blocked: List<String>) =
        workPage(SearchUrls.keyword(f, page, blocked), page)

    suspend fun tagWorks(tag: String, f: WorkFilter, page: Int, s: AppSettings, blocked: List<String>) =
        workPage(SearchUrls.tag(tag, f, page, s, blocked), page)

    /** Bookmarks of [user], or of the logged-in user when null. */
    suspend fun bookmarks(user: String?, f: WorkFilter, page: Int, s: AppSettings, blocked: List<String>) =
        workPage(SearchUrls.bookmarks(user ?: requireUser("see your bookmarks"), f, page, s, blocked), page)

    suspend fun history(page: Int) = workPage("/users/${requireUser("see your AO3 history")}/readings?page=$page", page)

    suspend fun authorWorks(user: String, page: Int) = workPage("/users/$user/works?page=$page", page)

    suspend fun authorSeries(user: String, page: Int): Page<SeriesSummary> {
        val doc = get("/users/$user/series?page=$page")
        return Page(Ao3Parser.parseSeriesBlurbs(doc), page, Ao3Parser.totalPages(doc).coerceAtLeast(page))
    }

    suspend fun profile(user: String): UserProfile = Ao3Parser.parseProfile(get("/users/$user/profile"), user)

    suspend fun series(id: Long, page: Int): SeriesDetail = Ao3Parser.parseSeries(get("/series/$id?page=$page"), id, page)

    /** Every page of one kind of subscription (works / series / users). */
    private suspend fun <T> subscriptionPages(type: String, parse: (Document) -> List<T>): List<T> {
        val user = requireUser("check subscriptions")
        val out = mutableListOf<T>()
        var page = 1
        while (page <= 50) {
            val doc = get("/users/$user/subscriptions?type=$type&page=$page")
            out += parse(doc)
            if (page >= Ao3Parser.totalPages(doc)) break
            page++
        }
        return out.distinct()
    }

    suspend fun subscribedWorkIds(): List<Long> = subscriptionPages("works", Ao3Parser::parseSubscriptionWorkIds)

    /** (series id, series title) for every subscribed series. */
    suspend fun subscribedSeries(): List<Pair<Long, String>> =
        subscriptionPages("series", Ao3Parser::parseSubscriptionSeries).distinctBy { it.first }

    /** Usernames of subscribed creators. */
    suspend fun subscribedCreators(): List<String> = subscriptionPages("users", Ao3Parser::parseSubscriptionUsers)

    // ------------------------------------------------------------ actions

    /** [cached]: the kudos form from a work page loaded moments ago (saves a whole page load). */
    suspend fun kudos(workId: Long, cached: FormData? = null): String {
        val form = cached ?: run {
            val doc = get("/works/$workId?view_adult=true")
            doc.selectFirst("form#new_kudo")?.let { FormData(it.absUrl("action"), FormHelper.collect(it)) }
                ?: throw Ao3Exception("Kudos can't be left on this work.")
        }
        val res = client.post(form.action, form.fields, ajax = true, referer = "${Ao3Client.BASE}/works/$workId")
        return when {
            res.code in 200..299 -> "Kudos left ♥"
            res.body.contains("already", ignoreCase = true) -> "You've already left kudos here."
            res.code == 422 -> "AO3 didn't accept the kudos."
            else -> throw Ao3Exception("Kudos failed (HTTP ${res.code}).")
        }
    }

    /** Posts a comment on a specific chapter. */
    suspend fun comment(workId: Long, chapterId: Long, text: String): String {
        requireUser("comment")
        val doc = get("/works/$workId/chapters/$chapterId?view_adult=true&show_comments=true")
        val form = doc.select("form").firstOrNull { f ->
            f.attr("action").contains("/comments") && f.select("textarea").any { it.attr("name") == "comment[comment_content]" }
        } ?: throw Ao3Exception("Comments are closed or unavailable on this work.")
        val fields = FormHelper.collect(form)
        fields.setField("comment[comment_content]", text)
        val res = client.post(form.absUrl("action"), fields, referer = doc.location())
        if (res.code >= 400) throw Ao3Exception("Comment failed (HTTP ${res.code}).")
        Jsoup.parse(res.body).selectFirst("div.error, #error")?.text()?.takeIf { it.isNotBlank() }?.let { throw Ao3Exception(it) }
        return "Comment posted."
    }

    /** Toggles the subscription on a work ("/works/1") or series ("/series/1"). Returns the new state. */
    /** [cached]: the subscribe form from a page loaded moments ago (one request instead of two). */
    suspend fun toggleSubscription(path: String, cached: FormData? = null): Boolean {
        requireUser("subscribe")
        val form = cached ?: run {
            val doc = get("$path?view_adult=true")
            doc.select("form").firstOrNull { it.attr("action").contains("/subscriptions") }
                ?.let { FormData(it.absUrl("action"), FormHelper.collect(it)) }
                ?: throw Ao3Exception("Subscribing isn't available here.")
        }
        val wasSubscribed = form.fields.any { it.first == "_method" && it.second.equals("delete", true) }
        val res = client.post(form.action, form.fields, referer = Ao3Client.BASE + path)
        if (res.code >= 400) throw Ao3Exception("Subscription change failed (HTTP ${res.code}).")
        return !wasSubscribed
    }

    private fun findBookmarkForm(doc: Document): Element? = doc.select("form").firstOrNull { f ->
        f.select("textarea").any { it.attr("name") == "bookmark[bookmarker_notes]" }
    }

    private fun checked(form: Element, name: String) =
        form.select("input").any { it.attr("name") == name && it.attr("type") == "checkbox" && it.hasAttr("checked") }

    /** Loads the new-or-edit bookmark form for a work or series path. */
    suspend fun loadBookmarkForm(path: String): BookmarkForm {
        requireUser("bookmark")
        val doc = get("$path?view_adult=true")
        var form = findBookmarkForm(doc)
        if (form == null) {
            val edit = doc.select("a").firstOrNull { Regex("^/bookmarks/\\d+/edit$").matches(it.attr("href")) }
            form = findBookmarkForm(get(edit?.attr("href") ?: "$path/bookmarks/new"))
                ?: throw Ao3Exception("Couldn't open the bookmark form.")
        }
        val fields = FormHelper.collect(form)
        return BookmarkForm(
            action = form.absUrl("action"),
            fields = fields,
            notes = form.select("textarea").firstOrNull { it.attr("name") == "bookmark[bookmarker_notes]" }?.`val`().orEmpty(),
            tags = fields.lastOrNull { it.first == "bookmark[tag_string]" }?.second.orEmpty(),
            isPrivate = checked(form, "bookmark[private]"),
            rec = checked(form, "bookmark[rec]"),
            existing = fields.any { it.first == "_method" && (it.second == "put" || it.second == "patch") },
        )
    }

    suspend fun saveBookmark(form: BookmarkForm, notes: String, tags: String, isPrivate: Boolean, rec: Boolean): String {
        val editable = setOf("bookmark[bookmarker_notes]", "bookmark[tag_string]", "bookmark[private]", "bookmark[rec]")
        val f = form.fields.filterNot { it.first in editable }.toMutableList()
        f += "bookmark[bookmarker_notes]" to notes
        f += "bookmark[tag_string]" to tags
        f += "bookmark[private]" to "0"
        if (isPrivate) f += "bookmark[private]" to "1"
        f += "bookmark[rec]" to "0"
        if (rec) f += "bookmark[rec]" to "1"
        val res = client.post(form.action, f)
        if (res.code >= 400) throw Ao3Exception("Saving the bookmark failed (HTTP ${res.code}).")
        Jsoup.parse(res.body).selectFirst("div.error")?.text()?.takeIf { it.isNotBlank() }?.let { throw Ao3Exception(it) }
        return if (form.existing) "Bookmark updated." else "Bookmarked!"
    }
}
