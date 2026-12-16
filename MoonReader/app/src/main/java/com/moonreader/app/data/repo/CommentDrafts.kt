package com.moonreader.app.data.repo

import android.content.Context
import org.json.JSONObject

/**
 * Unsent comments, one per chapter. A draft is kept when the comment box is closed and removed when:
 *  - it's posted,
 *  - you're 3 chapters further on in that work, or
 *  - for the last chapters of a work (where you can't get 3 ahead): [GRACE_MS] after that chapter is finished.
 */
class CommentDrafts(context: Context) {
    companion object {
        const val GRACE_MS = 2L * 24 * 60 * 60 * 1000 // two days
    }

    private data class Draft(val workId: Long, val position: Int, val text: String, val expiresAt: Long)

    private val prefs = context.getSharedPreferences("comment_drafts", Context.MODE_PRIVATE)

    private fun readAll(): MutableMap<Long, Draft> = runCatching {
        val o = JSONObject(prefs.getString("d", "{}"))
        o.keys().asSequence().associate { k ->
            val d = o.getJSONObject(k)
            k.toLong() to Draft(d.getLong("w"), d.getInt("p"), d.getString("t"), d.optLong("e"))
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun writeAll(m: Map<Long, Draft>) {
        val o = JSONObject()
        m.forEach { (k, d) -> o.put(k.toString(), JSONObject().put("w", d.workId).put("p", d.position).put("t", d.text).put("e", d.expiresAt)) }
        prefs.edit().putString("d", o.toString()).apply()
    }

    private fun pruned(): MutableMap<Long, Draft> {
        val m = readAll()
        val now = System.currentTimeMillis()
        if (m.values.removeAll { it.expiresAt in 1 until now }) writeAll(m)
        return m
    }

    @Synchronized
    fun get(chapterId: Long): String = pruned()[chapterId]?.text.orEmpty()

    @Synchronized
    fun set(chapterId: Long, workId: Long, position: Int, text: String) {
        val m = pruned()
        if (text.isBlank()) m.remove(chapterId) else m[chapterId] = Draft(workId, position, text, m[chapterId]?.expiresAt ?: 0L)
        writeAll(m)
    }

    @Synchronized
    fun remove(chapterId: Long) {
        val m = readAll()
        if (m.remove(chapterId) != null) writeAll(m)
    }

    /** You're on chapter [position] of [workId]: drafts 3 or more chapters back are dropped. */
    @Synchronized
    fun readerAt(workId: Long, position: Int) {
        val m = pruned()
        if (m.values.removeAll { it.workId == workId && it.position <= position - 3 }) writeAll(m)
    }

    /** A chapter was finished. Among the last 3 chapters (you can't get 3 ahead there) its draft expires after a while. */
    @Synchronized
    fun chapterFinished(chapterId: Long, position: Int, totalChapters: Int) {
        val m = pruned()
        val d = m[chapterId] ?: return
        if (position > totalChapters - 3 && d.expiresAt == 0L) {
            m[chapterId] = d.copy(expiresAt = System.currentTimeMillis() + GRACE_MS)
            writeAll(m)
        }
    }
}
