package com.moonreader.app.data.sync

import android.content.Context
import com.moonreader.app.data.db.MoonDao
import com.moonreader.app.data.net.BackgroundRequests
import com.moonreader.app.data.net.DataCategory
import com.moonreader.app.data.net.DataTag
import com.moonreader.app.data.net.DataUsage
import com.moonreader.app.data.net.KeystoreCrypto
import com.moonreader.app.data.repo.LibraryRepository
import com.moonreader.app.data.repo.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/*
 * Sync with the MoonReader Firefox extension through two secret GitHub Gists, designed to use
 * as little mobile data as possible.
 *
 * "MoonReader sync" – written ONLY by the app:
 *   lists.json     queue (ordered), to-read (newest first), queue limit, which browser changes were applied
 *   snapshot.json  titles [title, creators, fandom] for listed works, progress {id: [read, chapters, flags]},
 *                  readMap {id: "1-12,15"}  – rewritten at most once a week
 *   changes.json   what changed since the snapshot (small; null = removed)
 *   current.json   the work you're reading in the app ("Keep reading"), with chapter and time
 * "MoonReader sync inbox" – written ONLY by browsers:
 *   devices.json, inbox-<device>.json  (changes: toread/queue add/remove, chapter.read, work.position)
 *
 * Checking for changes uses /gists/{id}/commits?per_page=1 with an ETag: ~1 KB, and an unchanged
 * gist costs almost nothing. Files are then read at that exact revision from gist.githubusercontent.com,
 * so the full gist response (which includes its whole revision history) is never downloaded.
 */

/** GitHub token, encrypted with a Keystore key. Never included in backups. */
class SyncTokenStore(context: Context) {
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val crypto = KeystoreCrypto("moonreader_sync_key")
    fun get(): String? = prefs.getString("token", null)?.let { runCatching { crypto.decrypt(it) }.getOrNull() }
    fun set(token: String?) {
        prefs.edit().apply { if (token == null) remove("token") else putString("token", crypto.encrypt(token)) }.apply()
    }
}

class SyncException(message: String) : Exception(message)

private class GistApi(private val http: OkHttpClient) {
    private val api = "https://api.github.com"
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun req(token: String, path: String) = Request.Builder().url(api + path)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")

    private fun fail(code: Int, body: String? = null): Nothing {
        // GitHub explains validation errors: {"message":"Validation Failed","errors":[{"field":"files","code":"missing_field"}]}
        val detail = runCatching {
            val o = json.parseToJsonElement(body.orEmpty()).jsonObject
            val msg = o["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val errs = (o["errors"] as? JsonArray)?.joinToString("; ") { e ->
                (e as? JsonObject)?.let { eo ->
                    eo["message"]?.jsonPrimitive?.contentOrNull
                        ?: listOfNotNull(eo["field"]?.jsonPrimitive?.contentOrNull, eo["code"]?.jsonPrimitive?.contentOrNull).joinToString(" ")
                } ?: e.toString()
            }.orEmpty()
            listOf(msg, errs).filter { it.isNotBlank() }.joinToString(": ")
        }.getOrNull().orEmpty()
        throw when (code) {
            401 -> SyncException("GitHub rejected the token. It may have expired – create a new one and reconnect.")
            403 -> SyncException("The GitHub token isn't allowed to use gists. Give it the \"Gists: read and write\" permission." +
                if (detail.isNotBlank()) " ($detail)" else "")
            404 -> SyncException("A sync gist wasn't found (deleted?). Disconnect and connect again.")
            else -> SyncException("GitHub error $code" + if (detail.isNotBlank()) ": $detail" else "")
        }
    }

    private suspend fun call(r: Request): JsonElement? = withContext(Dispatchers.IO) {
        try {
            http.newCall(r).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) fail(resp.code, body)
                if (body.isBlank()) null else json.parseToJsonElement(body)
            }
        } catch (e: java.io.IOException) {
            throw SyncException("Couldn't reach GitHub. Check your connection.")
        }
    }

    suspend fun login(token: String): String =
        call(req(token, "/user").get().build())?.jsonObject?.get("login")?.jsonPrimitive?.contentOrNull
            ?: throw SyncException("Couldn't read your GitHub account.")

    suspend fun findGist(token: String, description: String): String? {
        for (page in 1..10) {
            val list = call(req(token, "/gists?per_page=100&page=$page").get().build()) as? JsonArray ?: return null
            list.firstOrNull { it.jsonObject["description"]?.jsonPrimitive?.contentOrNull == description }
                ?.let { return it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
            if (list.size < 100) return null
        }
        return null
    }

    suspend fun create(token: String, description: String, files: Map<String, String>): String {
        val body = buildJsonObject {
            put("description", description)
            put("public", false)
            putJsonObject("files") { files.forEach { (n, c) -> putJsonObject(n) { put("content", c) } } }
        }.toString().toRequestBody(jsonType)
        return call(req(token, "/gists").post(body).build())?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
            ?: throw SyncException("Couldn't create the gist.")
    }

    data class Version(val changed: Boolean, val sha: String?, val etag: String?)

    /** Latest revision of a gist; with [etag], an unchanged gist answers 304 (no body, no rate-limit cost). */
    suspend fun latestVersion(token: String, id: String, etag: String?): Version = withContext(Dispatchers.IO) {
        val b = req(token, "/gists/$id/commits?per_page=1").get()
        if (!etag.isNullOrBlank()) b.header("If-None-Match", etag)
        try {
            http.newCall(b.build()).execute().use { resp ->
                if (resp.code == 304) return@use Version(false, null, etag)
                if (!resp.isSuccessful) fail(resp.code, resp.body?.string())
                val arr = json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonArray
                val sha = arr?.firstOrNull()?.jsonObject?.get("version")?.jsonPrimitive?.contentOrNull
                Version(true, sha, resp.header("ETag"))
            }
        } catch (e: java.io.IOException) {
            throw SyncException("Couldn't reach GitHub. Check your connection.")
        }
    }

    /** A file at an exact revision (immutable URL, so no stale caches). Null if it doesn't exist. */
    suspend fun raw(owner: String, id: String, sha: String, file: String): String? = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url("https://gist.githubusercontent.com/$owner/$id/raw/$sha/$file").get().build()).execute().use { resp ->
                if (resp.code == 404) null else if (!resp.isSuccessful) fail(resp.code) else resp.body?.string()
            }
        } catch (e: java.io.IOException) {
            throw SyncException("Couldn't reach GitHub. Check your connection.")
        }
    }

    /** Full gist (only used once, to move over from the old single-gist layout). */
    suspend fun allFiles(token: String, id: String): Map<String, String> {
        val g = call(req(token, "/gists/$id").get().build())?.jsonObject ?: return emptyMap()
        val files = g["files"]?.jsonObject ?: return emptyMap()
        return files.mapValues { (_, v) ->
            val f = v.jsonObject
            if (f["truncated"]?.jsonPrimitive?.contentOrNull == "true") {
                val raw = f["raw_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                withContext(Dispatchers.IO) { http.newCall(Request.Builder().url(raw).build()).execute().use { it.body?.string().orEmpty() } }
            } else f["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }

    /** Updates files; a null value deletes that file. */
    suspend fun write(token: String, id: String, files: Map<String, String?>) {
        val body = buildJsonObject {
            putJsonObject("files") {
                files.forEach { (n, c) -> if (c == null) put(n, JsonNull) else putJsonObject(n) { put("content", c) } }
            }
        }.toString().toRequestBody(jsonType)
        call(req(token, "/gists/$id").patch(body).build())
    }
}

class GistSync(
    context: Context,
    private val dao: MoonDao,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
    usage: DataUsage,
) {
    companion object {
        const val STATE_DESCRIPTION = "MoonReader sync"
        const val INBOX_DESCRIPTION = "MoonReader sync inbox"
        const val LISTS = "lists.json"
        const val SNAPSHOT = "snapshot.json"
        const val CHANGES = "changes.json"
        const val DEVICES = "devices.json"
        const val CURRENT = "current.json"
        private const val SNAPSHOT_MAX_AGE = 7 * 24 * 60 * 60 * 1000L
        private const val MAX_CHANGES = 1500
    }

    val tokens = SyncTokenStore(context)
    private val api = GistApi(
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS)
            .addNetworkInterceptor(usage.interceptor(DataCategory.SYNC))
            .build()
    )
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("sync_state", Context.MODE_PRIVATE)
    private val snapshotFile = File(context.filesDir, "sync_snapshot.json")

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun resetLocal() {
        prefs.edit().clear().apply()
        snapshotFile.delete()
    }

    /** Checks the token, finds or creates both gists, then syncs. Returns the GitHub username. */
    suspend fun connect(token: String): String {
        val t = token.trim()
        val login = api.login(t)
        val stateId = api.findGist(t, STATE_DESCRIPTION)
            ?: api.create(t, STATE_DESCRIPTION, mapOf(LISTS to """{"version":2,"queue":[],"queueLimit":20,"toRead":[],"applied":{}}"""))
        val inboxId = api.findGist(t, INBOX_DESCRIPTION) ?: api.create(t, INBOX_DESCRIPTION, mapOf(DEVICES to "[]"))
        tokens.set(t)
        resetLocal()
        settings.update {
            it.copy(syncEnabled = true, syncGistId = stateId, syncInboxId = inboxId, syncLogin = login, syncLastError = "", syncVersion = 0)
        }
        sync()
        return login
    }

    suspend fun disconnect() {
        tokens.set(null)
        resetLocal()
        settings.update { it.copy(syncEnabled = false, syncGistId = "", syncInboxId = "", syncLogin = "", syncLastError = "") }
    }

    /** Applies changes made in Firefox, then uploads what changed here. Returns how many changes were applied. */
    suspend fun sync(): Int = withContext(BackgroundRequests + DataTag(DataCategory.SYNC)) { mutex.withLock { syncLocked() } }

    private suspend fun syncLocked(): Int {
        var s = settings.current()
        if (!s.syncEnabled) return 0
        val token = tokens.get() ?: throw SyncException("Not connected to GitHub.")
        try {
            if (s.syncInboxId.isBlank()) {
                val inboxId = api.findGist(token, INBOX_DESCRIPTION) ?: api.create(token, INBOX_DESCRIPTION, mapOf(DEVICES to "[]"))
                settings.update { it.copy(syncInboxId = inboxId) }
                s = settings.current()
            }
            val applied = s.syncApplied.toMutableMap()
            var count = 0
            if (s.syncVersion < 2) count += migrateFromSingleGist(token, s.syncGistId, applied)

            // ---- 1. changes from browsers (usually a 304: nothing new)
            val v = api.latestVersion(token, s.syncInboxId, prefs.getString("inboxEtag", null))
            if (v.changed && v.sha != null) {
                val devices = api.raw(s.syncLogin, s.syncInboxId, v.sha, DEVICES)
                    ?.let { runCatching { json.parseToJsonElement(it).jsonArray.mapNotNull { d -> d.jsonPrimitive.contentOrNull } }.getOrNull() }
                    .orEmpty()
                for (device in devices) {
                    val content = api.raw(s.syncLogin, s.syncInboxId, v.sha, "inbox-$device.json") ?: continue
                    count += applyInbox(device, content, applied)
                }
            }
            if (applied != s.syncApplied) settings.update { it.copy(syncApplied = applied) }

            // ---- 2. upload only what changed
            publish(token, s.syncGistId, applied)
            if (v.changed) prefs.edit().putString("inboxEtag", v.etag).apply()
            settings.update { it.copy(syncLastAt = System.currentTimeMillis(), syncLastError = "", syncVersion = 2) }
            return count
        } catch (e: Exception) {
            settings.update { it.copy(syncLastError = e.message ?: "Sync failed") }
            throw e
        }
    }

    /** One-time move from the 1.3.x layout (state.json + inbox files in a single gist). */
    private suspend fun migrateFromSingleGist(token: String, stateId: String, applied: MutableMap<String, Long>): Int {
        val files = api.allFiles(token, stateId)
        var count = 0
        for ((name, content) in files) {
            if (!name.startsWith("inbox-")) continue
            count += applyInbox(name.removePrefix("inbox-").removeSuffix(".json"), content, applied)
        }
        val legacy = files.keys.filter { it == "state.json" || it.startsWith("inbox-") }
        if (legacy.isNotEmpty()) {
            // A gist must always contain at least one file (GitHub answers 422 otherwise), so the
            // old files are removed in the same change that adds the new lists.json.
            val change = LinkedHashMap<String, String?>()
            legacy.forEach { change[it] = null }
            change[LISTS] = listsJson(applied)
            api.write(token, stateId, change)
        }
        resetLocal()
        return count
    }

    private suspend fun applyInbox(defaultDevice: String, content: String, applied: MutableMap<String, Long>): Int {
        val inbox = runCatching { json.parseToJsonElement(content).jsonObject }.getOrNull() ?: return 0
        val device = inbox["device"]?.jsonPrimitive?.contentOrNull ?: defaultDevice
        val ops = (inbox["ops"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            .sortedBy { it["seq"]?.jsonPrimitive?.longOrNull ?: 0L }
        var count = 0
        for (o in ops) {
            val seq = o["seq"]?.jsonPrimitive?.longOrNull ?: continue
            if (seq <= (applied[device] ?: 0L)) continue
            apply(o)
            applied[device] = seq
            count++
        }
        return count
    }

    private suspend fun apply(o: JsonObject) {
        val work = o["work"]?.jsonPrimitive?.longOrNull ?: return
        val title = o["title"]?.jsonPrimitive?.contentOrNull
        val author = o["author"]?.jsonPrimitive?.contentOrNull
        when (o["op"]?.jsonPrimitive?.contentOrNull) {
            "toread.add" -> { library.ensureWork(work, title, author); library.addToRead(null, work, userInitiated = false) }
            "toread.remove" -> library.removeToRead(work)
            "queue.add" -> { library.ensureWork(work, title, author); library.addToQueue(null, work) }
            "queue.remove" -> library.removeFromQueue(work)
            // opened on AO3 in Firefox: no longer new
            "work.seen" -> library.newMarks.clear(work)
            "chapter.read" -> {
                library.newMarks.clear(work)
                library.ensureWork(work, title, author)
                library.markChapterFromBrowser(
                    work,
                    o["chapterId"]?.jsonPrimitive?.longOrNull,
                    o["position"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0,
                    o["read"]?.jsonPrimitive?.contentOrNull != "false",
                )
            }
            "work.position" -> {
                library.newMarks.clear(work)
                library.ensureWork(work, title, author)
                library.setPositionFromBrowser(
                    work,
                    o["position"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0,
                    o["at"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis(),
                )
            }
        }
    }

    // ------------------------------------------------------------ building & uploading state

    private class Maps(
        val titles: Map<String, JsonElement>,
        val progress: Map<String, JsonElement>,
        val readMap: Map<String, JsonElement>,
    )

    private suspend fun currentMaps(queue: List<Long>, toRead: List<Long>): Maps {
        val works = dao.allWorks().associateBy { it.id }
        val local = dao.localStates().first()
        val chaptersByWork = dao.allChapters().groupBy { it.workId }
        val titles = LinkedHashMap<String, JsonElement>()
        for (id in (queue + toRead).distinct()) {
            val w = works[id] ?: continue
            titles[id.toString()] = buildJsonArray {
                add(JsonPrimitive(w.title))
                add(JsonPrimitive(w.authors.joinToString(", ") { it.name }))
                add(JsonPrimitive(w.fandoms.firstOrNull().orEmpty()))
            }
        }
        val progress = LinkedHashMap<String, JsonElement>()
        for (st in local) {
            val w = works[st.workId] ?: continue
            val opened = st.readerOpened || st.readCount > 0
            if (!opened && !st.downloaded) continue
            val flags = (if (opened) 1 else 0) or (if (st.downloaded) 2 else 0)
            progress[st.workId.toString()] = buildJsonArray {
                add(JsonPrimitive(st.readCount))
                add(JsonPrimitive(maxOf(st.chapterCount, w.chaptersPosted)))
                add(JsonPrimitive(flags))
            }
        }
        val readMap = LinkedHashMap<String, JsonElement>()
        for ((workId, list) in chaptersByWork) {
            val read = list.filter { it.read }.map { it.position }.sorted()
            if (read.isNotEmpty()) readMap[workId.toString()] = JsonPrimitive(ranges(read))
        }
        return Maps(titles, progress, readMap)
    }

    private fun diff(old: Map<String, JsonElement>, new: Map<String, JsonElement>, keepRemoved: Boolean): JsonObject =
        buildJsonObject {
            for ((k, v) in new) if (old[k] != v) put(k, v)
            if (keepRemoved) for (k in old.keys) if (k !in new) put(k, JsonNull)
        }

    private fun obj(m: Map<String, JsonElement>) = JsonObject(m)

    private suspend fun listsJson(applied: Map<String, Long>): String {
        val queue = dao.queue().map { it.workId }
        val toRead = dao.allToRead().sortedByDescending { it.addedAt }.map { it.workId }
        return buildJsonObject {
            put("version", 2)
            putJsonArray("queue") { queue.forEach { add(JsonPrimitive(it)) } }
            put("queueLimit", settings.current().queueLimit)
            put("statusScheme", settings.current().statusScheme) // the extension uses the same colours
            // works marked New in the app: opening one on AO3 tells the app it's been seen
            putJsonArray("newMarks") { library.newMarks.marks.value.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("toRead") { toRead.forEach { add(JsonPrimitive(it)) } }
            putJsonObject("applied") { applied.forEach { (k, v) -> put(k, v) } }
        }.toString()
    }

    private suspend fun publish(token: String, stateId: String, applied: Map<String, Long>) {
        val queue = dao.queue().map { it.workId }
        val toRead = dao.allToRead().sortedByDescending { it.addedAt }.map { it.workId }
        val lists = listsJson(applied)
        val cur = currentMaps(queue, toRead)
        val files = LinkedHashMap<String, String?>()
        if (hash(lists) != prefs.getString("listsHash", null)) files[LISTS] = lists
        currentJson()?.let { if (hash(it) != prefs.getString("currentHash", null)) files[CURRENT] = it }

        val snap = loadSnapshot()
        val now = System.currentTimeMillis()
        var newSnapshot: String? = null
        if (snap == null) {
            newSnapshot = snapshotJson(cur, now)
        } else {
            val titles = diff(snap.titles, cur.titles, keepRemoved = false)
            val progress = diff(snap.progress, cur.progress, keepRemoved = true)
            val readMap = diff(snap.readMap, cur.readMap, keepRemoved = true)
            val size = titles.size + progress.size + readMap.size
            if (size > MAX_CHANGES || (size > 0 && now - snap.at > SNAPSHOT_MAX_AGE)) {
                newSnapshot = snapshotJson(cur, now)
            } else {
                val changes = buildJsonObject {
                    put("snapshotAt", snap.at)
                    put("titles", titles)
                    put("progress", progress)
                    put("readMap", readMap)
                }.toString()
                if (hash(changes) != prefs.getString("changesHash", null)) files[CHANGES] = changes
            }
        }
        var emptyChanges: String? = null
        if (newSnapshot != null) {
            files[SNAPSHOT] = newSnapshot
            emptyChanges = """{"snapshotAt":$now,"titles":{},"progress":{},"readMap":{}}"""
            files[CHANGES] = emptyChanges
        }
        if (files.isEmpty()) return

        api.write(token, stateId, files)
        prefs.edit().apply {
            files[LISTS]?.let { putString("listsHash", hash(it)) }
            files[CHANGES]?.let { putString("changesHash", hash(it)) }
            files[CURRENT]?.let { putString("currentHash", hash(it)) }
        }.apply()
        if (newSnapshot != null) snapshotFile.writeText(newSnapshot)
    }

    /** The app's "Keep reading" work: id, title, creators, fandom, chapter number + id, when read. */
    private suspend fun currentJson(): String? {
        val s = settings.current()
        if (s.lastWorkId <= 0) return null
        val w = dao.work(s.lastWorkId) ?: return null
        val chapter = dao.chapters(w.id).getOrNull(w.lastChapterIndex)
        return buildJsonObject {
            put("id", w.id)
            put("title", w.title)
            put("author", w.authors.joinToString(", ") { it.name })
            put("fandom", w.fandoms.firstOrNull().orEmpty())
            put("chapter", w.lastChapterIndex + 1)
            put("chapterId", chapter?.id?.takeIf { it > 0 } ?: 0L)
            put("at", s.lastReadAt)
        }.toString()
    }

    private fun snapshotJson(m: Maps, at: Long) = buildJsonObject {
        put("at", at)
        put("titles", obj(m.titles))
        put("progress", obj(m.progress))
        put("readMap", obj(m.readMap))
    }.toString()

    private class Snapshot(val at: Long, val titles: Map<String, JsonElement>, val progress: Map<String, JsonElement>, val readMap: Map<String, JsonElement>)

    private fun loadSnapshot(): Snapshot? = runCatching {
        if (!snapshotFile.exists()) return null
        val o = json.parseToJsonElement(snapshotFile.readText()).jsonObject
        Snapshot(
            o["at"]?.jsonPrimitive?.longOrNull ?: 0L,
            o["titles"]?.jsonObject.orEmpty(),
            o["progress"]?.jsonObject.orEmpty(),
            o["readMap"]?.jsonObject.orEmpty(),
        )
    }.getOrNull()

    private fun ranges(sorted: List<Int>): String {
        val out = StringBuilder()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
            if (out.isNotEmpty()) out.append(',')
            out.append(if (i == j) "${sorted[i]}" else "${sorted[i]}-${sorted[j]}")
            i = j + 1
        }
        return out.toString()
    }
}
