package com.moonreader.app.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

open class Ao3Exception(message: String, val code: Int = 0, val siteDown: Boolean = false) : IOException(message)

/** Thrown instead of loading a work page logged in from background work (it would add the work to AO3 history). */
class HistoryGuardException(workId: Long) :
    Ao3Exception("Skipped work $workId: loading it while logged in would add it to your AO3 history.")

/** Lets one specific background job load work pages logged in (only when the user allowed it in settings). */
object AllowHistory : AbstractCoroutineContextElement(AllowHistory.Key) {
    object Key : CoroutineContext.Key<AllowHistory>
}

data class PostResult(val code: Int, val body: String, val finalUrl: String)

/**
 * Add this to a coroutine context (withContext(BackgroundRequests)) to mark AO3 requests as
 * low priority: they always wait while something the user is looking at is loading.
 */
object BackgroundRequests : AbstractCoroutineContextElement(BackgroundRequests.Key) {
    object Key : CoroutineContext.Key<BackgroundRequests>
}

/**
 * HTTP layer.
 * - Requests are spaced ~0.9 s apart (polite to AO3) by a fair coroutine queue. The waiting
 *   happens *before* the network call, so queueing never counts towards timeouts.
 * - Foreground requests jump ahead of background work (update checks, downloads).
 * - [anonymous] requests carry no login cookie, so AO3 doesn't add them to your reading history.
 */
class Ao3Client(session: SessionStore, private val historyLog: HistoryVisitLog? = null, private val usage: DataUsage? = null) {
    companion object {
        const val BASE = "https://archiveofourown.org"
        private const val MIN_GAP_MS = 900L
        private const val UA = "MoonReader/1.1 (Android; personal AO3 reader)"
    }

    val cookieJar = PersistentCookieJar(session)
    private val gate = Mutex()
    private var lastRequest = 0L
    private val foregroundWaiting = AtomicInteger(0)

    private val _siteDown = MutableStateFlow(false)
    val siteDown: StateFlow<Boolean> = _siteDown

    private fun builder() = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)   // big creator pages can be slow on AO3's side
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(Interceptor { chain -> intercept(chain) })
        .apply { usage?.let { addNetworkInterceptor(it.interceptor(DataCategory.READING)) } }

    private val http: OkHttpClient = builder().cookieJar(cookieJar).build()
    private val anonHttp: OkHttpClient = builder().cookieJar(CookieJar.NO_COOKIES).build()
    /** For images on other hosts. */
    val plainHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(Interceptor { it.proceed(it.request().newBuilder().header("User-Agent", UA).build()) })
        .apply { usage?.let { addNetworkInterceptor(it.interceptor(DataCategory.DOWNLOADS)) } }
        .build()

    /** Category for the data counter, taken from the calling coroutine (default: reading). */
    private suspend fun category(): DataCategory = currentCoroutineContext()[DataTag]?.category ?: DataCategory.READING

    private fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request().newBuilder().header("User-Agent", UA).build()
        var resp = chain.proceed(req)
        var tries = 0
        while (resp.code == 429 && tries < 2) {
            val wait = (resp.header("Retry-After")?.toLongOrNull() ?: 10L).coerceIn(1, 60)
            resp.close()
            Thread.sleep(wait * 1000)
            resp = chain.proceed(req)
            tries++
        }
        return resp
    }

    /**
     * Reserves the next request slot (one every MIN_GAP_MS). Foreground requests (what you're looking
     * at) always get the very next slot; background ones only take a slot when no foreground request
     * is waiting, so they can never queue up in front of you. The lock is only held for a moment.
     */
    private suspend fun throttle() {
        val background = currentCoroutineContext()[BackgroundRequests.Key] != null
        if (!background) foregroundWaiting.incrementAndGet()
        try {
            while (true) {
                val wait = gate.withLock {
                    val now = System.currentTimeMillis()
                    when {
                        background && foregroundWaiting.get() > 0 -> 250L
                        lastRequest + MIN_GAP_MS <= now -> { lastRequest = now; 0L }
                        else -> lastRequest + MIN_GAP_MS - now
                    }
                }
                if (wait == 0L) return
                delay(wait.coerceAtMost(250L)) // re-check often, so foreground can step in
            }
        } finally {
            if (!background) foregroundWaiting.decrementAndGet()
        }
    }

    fun absolute(pathOrUrl: String) = if (pathOrUrl.startsWith("http")) pathOrUrl else BASE + pathOrUrl

    private fun execute(client: OkHttpClient, req: Request): Response = try {
        client.newCall(req).execute()
    } catch (e: SocketTimeoutException) {
        throw Ao3Exception("AO3 took too long to respond. It may be busy – try again in a bit.", siteDown = true)
    } catch (e: IOException) {
        throw Ao3Exception("Couldn't connect to AO3. Check your internet connection.")
    }

    private fun check(resp: Response) {
        val code = resp.code
        when {
            code in 500..599 -> {
                _siteDown.value = true
                throw Ao3Exception("AO3 is unavailable right now (HTTP $code) – it may be down for maintenance.", code, true)
            }
            code == 404 -> throw Ao3Exception("Not found – it may have been deleted.", code)
            code == 429 -> throw Ao3Exception("AO3 is rate-limiting requests. Please wait a minute.", code)
            code == 403 -> throw Ao3Exception("AO3 refused the request (403).", code)
            !resp.isSuccessful -> throw Ao3Exception("AO3 returned an error (HTTP $code).", code)
        }
        _siteDown.value = false
    }

    /**
     * Pages that AO3 records in your reading history when loaded logged in: the work page and
     * chapter pages (confirmed in AO3's source: WorksController#show and ChaptersController#show).
     * The chapter index (/navigate), listings, bookmarks etc. are not recorded.
     */
    private val historyPage = Regex("^(?:https://archiveofourown\\.org)?(?:/collections/[^/]+)?/works/(\\d+)(?:/chapters/\\d+)?/?(?:\\?|$)")

    /** GETs an AO3 page. Retries once if AO3 is slow. */
    suspend fun getDocument(pathOrUrl: String, anonymous: Boolean = false): Document {
        if (!anonymous) {
            historyPage.find(pathOrUrl)?.let { m ->
                val ctx = currentCoroutineContext()
                val background = ctx[BackgroundRequests.Key] != null
                val workId = m.groupValues[1].toLong()
                // Background work (update checks, downloads, sync) may never touch your history.
                if (background && ctx[AllowHistory.Key] == null) throw HistoryGuardException(workId)
                historyLog?.record(workId, background)
            }
        }
        var attempt = 0
        val cat = category()
        while (true) {
            throttle()
            try {
                return withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(absolute(pathOrUrl)).tag(DataCategory::class.java, cat).get().build()
                    execute(if (anonymous) anonHttp else http, req).use { resp ->
                        check(resp)
                        Jsoup.parse(resp.body?.string().orEmpty(), resp.request.url.toString())
                    }
                }
            } catch (e: Ao3Exception) {
                if (attempt++ == 0 && e.siteDown && e.code == 0) continue // timeout → one retry
                throw e
            }
        }
    }

    /** Small JSON endpoints (tag autocomplete). Not throttled – callers debounce instead. */
    suspend fun getText(pathOrUrl: String): String {
        val cat = category()
        return withContext(Dispatchers.IO) { getTextBlocking(pathOrUrl, cat) }
    }

    private fun getTextBlocking(pathOrUrl: String, cat: DataCategory): String {
        val req = Request.Builder().url(absolute(pathOrUrl)).tag(DataCategory::class.java, cat).header("Accept", "application/json").get().build()
        return execute(http, req).use { resp ->
            if (!resp.isSuccessful) throw Ao3Exception("HTTP ${resp.code}", resp.code)
            resp.body?.string().orEmpty()
        }
    }

    /** Downloads an image (or any small file). Returns bytes + mime type, or null. */
    suspend fun fetchBytes(url: String, maxBytes: Long = 15L * 1024 * 1024): Pair<ByteArray, String>? {
        val full = absolute(url)
        if (full.contains("archiveofourown.org")) throttle()
        val cat = currentCoroutineContext()[DataTag]?.category ?: DataCategory.DOWNLOADS
        return withContext(Dispatchers.IO) {
            runCatching {
                plainHttp.newCall(Request.Builder().url(full).tag(DataCategory::class.java, cat).get().build()).execute().use { resp ->
                    val body = resp.body ?: return@use null
                    if (!resp.isSuccessful || body.contentLength() > maxBytes) return@use null
                    body.bytes() to (resp.header("Content-Type") ?: "application/octet-stream")
                }
            }.getOrNull()
        }
    }

    suspend fun post(
        pathOrUrl: String,
        fields: List<Pair<String, String>>,
        ajax: Boolean = false,
        referer: String? = null,
    ): PostResult {
        throttle()
        val cat = category()
        return withContext(Dispatchers.IO) {
            val form = FormBody.Builder().apply { fields.forEach { add(it.first, it.second) } }.build()
            val b = Request.Builder().url(absolute(pathOrUrl)).tag(DataCategory::class.java, cat).post(form)
            if (ajax) b.header("X-Requested-With", "XMLHttpRequest").header("Accept", "application/json, text/javascript, */*")
            referer?.let { b.header("Referer", it) }
            execute(http, b.build()).use { resp ->
                if (resp.code in 500..599) _siteDown.value = true
                PostResult(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
            }
        }
    }
}
