package com.moonreader.app.data.importer

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

/*
 * Reads backups made by the "Archive Reader" app (.ao3 files).
 *
 * The file is a zip of Hive database boxes (a Flutter storage format) plus user_settings.json.
 * This file has no Android dependencies so it can be unit-tested on a plain JVM.
 *
 * Record layouts (field indexes) were worked out from a real backup:
 *   Work (type 0):      0 id, 1 title, 2 summary html, 3 language, 4 chapters posted, 5 chapter list,
 *                       7 gifted to, 8 tags, 9 published, 10 updated, 11 words, 12 comments, 13 kudos,
 *                       14 bookmarks, 15 hits, 16 complete, 17 series, 18 collections, 19/20 notes,
 *                       21 expected chapter total (0 = unknown), 24 authors {username: pseud}
 *   Chapter (type 2):   0 id (0 = unknown), 1 title, 4 number
 *   Tag (type 5):       1 name, 2 kind (AO3_RATINGTAG, AO3_FANDOMTAG, …)
 *   Series (type 3):    0 id, 1 title, 10 part number
 *   Collection (type 4):0 id, 1 title
 *   ReadingInfo (11):   0 work, 2 chapter numbers marked read, 3 reading sessions (type 12: y, m, d, h, …)
 *   Position (type 8):  0 work id, 1 current chapter (1-based, 0 = first), 3 paragraph index per chapter
 *   Search (type 1):    1 included tags, 2 excluded tags, 3 languages, 10 author, 11 new works only,
 *                       13 completion, 14/15 word count from/to, 18 search within results, 19 sort direction,
 *                       21 exclude reader-insert, 22 max fandoms, 26 name
 */

// ------------------------------------------------------------------ result model

data class ArAuthor(val username: String, val pseud: String)
data class ArSeries(val id: Long, val title: String, val position: Int)
data class ArChapter(val id: Long, val title: String, val number: Int)

data class ArWork(
    val id: Long,
    val title: String,
    val summary: String,
    val language: String,
    val chaptersPosted: Int,
    val chaptersTotal: Int?,
    val complete: Boolean,
    val words: Int,
    val comments: Int,
    val kudos: Int,
    val bookmarks: Int,
    val hits: Int,
    val publishedMs: Long?,
    val updatedMs: Long?,
    val rating: String,
    val warnings: List<String>,
    val categories: List<String>,
    val fandoms: List<String>,
    val relationships: List<String>,
    val characters: List<String>,
    val freeforms: List<String>,
    val authors: List<ArAuthor>,
    val series: List<ArSeries>,
    val collections: List<String>,
    val chapters: List<ArChapter>,
)

data class ArReading(val workId: Long, val readChapters: List<Int>, val lastReadMs: Long?)
data class ArPosition(val workId: Long, val chapter: Int, val paragraph: Int)

data class ArSearch(
    val includedTags: List<String>,
    val excludedTags: List<String>,
    val languages: List<String>,
    val author: String,
    val completion: String,
    val wordsFrom: Int,
    val wordsTo: Int,
    val searchInResults: String,
    val sortDirection: String,
    val excludeReader: Boolean,
    val maxFandoms: Int,
    val name: String,
)

class ArBackup(
    val works: Map<Long, ArWork>,
    val reading: List<ArReading>,
    val toRead: List<Long>,
    val positions: List<ArPosition>,
    val searches: List<ArSearch>,
    val downloaded: List<Long>,
    val settingsJson: String?,
)

// ------------------------------------------------------------------ Hive decoding

/** A custom Hive object: adapter type id + indexed fields. */
class HObj(val type: Int, val f: Map<Int, Any?>)

/** A Hive DateTime (milliseconds since epoch; Dart's "year 0" placeholders come out negative). */
class HDate(val ms: Long)

private class HiveReader(private val buf: ByteBuffer) {
    fun u8(): Int = buf.get().toInt() and 0xFF
    fun u32(): Int = buf.int
    fun f64(): Double = buf.double
    fun str(n: Int): String {
        val b = ByteArray(n); buf.get(b); return String(b, Charsets.UTF_8)
    }

    private fun num(d: Double): Any = if (d == Math.floor(d) && !d.isInfinite() && kotlin.math.abs(d) < 9e15) d.toLong() else d

    fun value(): Any? = when (val t = u8()) {
        0 -> null
        1 -> num(f64())
        2 -> f64()
        3 -> u8() != 0
        4 -> str(u32())
        5 -> { val n = u32(); buf.position(buf.position() + n); null }
        6 -> List(u32()) { num(f64()) }
        7 -> List(u32()) { f64() }
        8 -> List(u32()) { u8() != 0 }
        9 -> List(u32()) { str(u32()) }
        10 -> List(u32()) { value() }
        11 -> { val n = u32(); val m = LinkedHashMap<Any?, Any?>(); repeat(n) { m[value()] = value() }; m }
        16 -> HDate(f64().toLong())
        18 -> { val ms = f64().toLong(); u8(); HDate(ms) }
        else -> if (t >= 32) {
            val n = u8()
            val fields = HashMap<Int, Any?>()
            repeat(n) { val idx = u8(); fields[idx] = value() }
            HObj(t - 32, fields)
        } else error("Unknown Hive type $t")
    }

    /** Returns the live (non-deleted) entries of a box, in insertion order. */
    fun frames(): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        while (buf.remaining() >= 8) {
            val start = buf.position()
            val len = buf.int
            if (len < 8 || start + len > buf.limit()) break
            val key = if (u8() == 0) (u32().toLong() and 0xFFFFFFFFL).toString() else str(u8())
            val end = start + len - 4 // last 4 bytes are a CRC
            if (buf.position() < end) {
                try { out[key] = value() } catch (e: Exception) { /* skip a corrupt record */ }
            } else {
                out.remove(key) // deletion frame
            }
            buf.position(start + len)
        }
        return out
    }
}

private fun box(bytes: ByteArray?): LinkedHashMap<String, Any?> =
    if (bytes == null || bytes.isEmpty()) LinkedHashMap() else HiveReader(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)).frames()

// ------------------------------------------------------------------ field helpers

private fun HObj.long(i: Int): Long = (f[i] as? Number)?.toLong() ?: 0L
private fun HObj.int(i: Int): Int = (f[i] as? Number)?.toInt() ?: 0
private fun HObj.str(i: Int): String = f[i] as? String ?: ""
private fun HObj.bool(i: Int): Boolean = f[i] as? Boolean ?: false
private fun HObj.list(i: Int): List<Any?> = f[i] as? List<*> ?: emptyList()
private fun HObj.strings(i: Int): List<String> = list(i).filterIsInstance<String>()
private fun HObj.date(i: Int): Long? = (f[i] as? HDate)?.ms?.takeIf { it > 0 }

// ------------------------------------------------------------------ parsing

object ArchiveReaderParser {

    fun parse(input: InputStream): ArBackup {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory && (e.name.endsWith(".hive") || e.name.endsWith(".json"))) files[e.name.substringAfterLast('/')] = zip.readBytes()
            }
        }
        if (files.keys.none { it.startsWith("box_") }) error("This doesn't look like an Archive Reader backup.")

        val works = LinkedHashMap<Long, ArWork>()
        val reading = mutableListOf<ArReading>()
        for (v in box(files["box_reading_info.hive"]).values) {
            val ri = v as? HObj ?: continue
            val w = (ri.f[0] as? HObj)?.let(::work) ?: continue
            works[w.id] = w
            val sessions = ri.list(3).filterIsInstance<HObj>()
            val last = sessions.mapNotNull { s ->
                runCatching {
                    java.time.LocalDateTime.of(s.int(0), s.int(1), s.int(2), s.int(3).coerceIn(0, 23), 0)
                        .toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
            }.maxOrNull()
            reading += ArReading(w.id, ri.list(2).mapNotNull { (it as? Number)?.toInt() }, last)
        }

        val toRead = mutableListOf<Long>()
        for ((k, v) in box(files["box_works_toread.hive"])) {
            val w = (v as? HObj)?.let(::work)
            if (w != null) {
                works.putIfAbsent(w.id, w)
                toRead += w.id
            } else k.toLongOrNull()?.let { toRead += it }
        }

        val positions = box(files["box_work_positions.hive"]).values.mapNotNull { v ->
            val p = v as? HObj ?: return@mapNotNull null
            val chapter = p.int(1).coerceAtLeast(1)
            val paragraphs = p.list(3).mapNotNull { (it as? Number)?.toInt() }
            ArPosition(p.long(0), chapter, paragraphs.getOrNull(chapter - 1) ?: 0)
        }

        val searches = box(files["box_searches.hive"]).values.mapNotNull { v ->
            val s = v as? HObj ?: return@mapNotNull null
            ArSearch(
                includedTags = s.strings(1),
                excludedTags = s.strings(2),
                languages = s.strings(3),
                author = s.str(10),
                completion = s.str(13),
                wordsFrom = s.int(14),
                wordsTo = s.int(15),
                searchInResults = s.str(18),
                sortDirection = s.str(19).ifBlank { "desc" },
                excludeReader = s.bool(21),
                maxFandoms = s.int(22),
                name = s.str(26),
            )
        }.filter { it.includedTags.isNotEmpty() || it.author.isNotBlank() || it.searchInResults.isNotBlank() }

        val downloaded = box(files["box_work_ids_downloaded_chapters.hive"]).keys.mapNotNull { it.toLongOrNull() }

        return ArBackup(works, reading, toRead, positions, searches, downloaded, files["user_settings.json"]?.toString(Charsets.UTF_8))
    }

    private fun work(o: HObj): ArWork? {
        val id = o.long(0)
        if (id <= 0) return null
        val tags = o.list(8).filterIsInstance<HObj>()
        fun tags(kind: String) = tags.filter { it.str(2) == kind }.map { it.str(1) }.filter { it.isNotBlank() }
        val authors = (o.f[24] as? Map<*, *>)?.map { (u, p) -> ArAuthor(u.toString(), (p as? String)?.ifBlank { null } ?: u.toString()) }.orEmpty()
        val total = o.int(21)
        return ArWork(
            id = id,
            title = o.str(1),
            summary = o.str(2),
            language = o.str(3),
            chaptersPosted = o.int(4),
            chaptersTotal = total.takeIf { it > 0 },
            complete = o.bool(16),
            words = o.int(11),
            comments = o.int(12),
            kudos = o.int(13),
            bookmarks = o.int(14),
            hits = o.int(15),
            publishedMs = o.date(9),
            updatedMs = o.date(10),
            rating = tags("AO3_RATINGTAG").firstOrNull().orEmpty(),
            warnings = tags("AO3_WARNINGTAG"),
            categories = tags("AO3_CATEGORYTAG"),
            fandoms = tags("AO3_FANDOMTAG"),
            relationships = tags("AO3_RELATIONSHIPTAG"),
            characters = tags("AO3_CHARACTERTAG"),
            freeforms = tags("AO3_NORMALTAG"),
            authors = authors,
            series = o.list(17).filterIsInstance<HObj>().map { ArSeries(it.long(0), it.str(1), it.int(10)) }.filter { it.id > 0 },
            collections = o.list(18).filterIsInstance<HObj>().map { it.str(1).ifBlank { it.str(0) } }.filter { it.isNotBlank() },
            chapters = o.list(5).filterIsInstance<HObj>().map { ArChapter(it.long(0), it.str(1).trim(), it.int(4)) },
        )
    }
}
