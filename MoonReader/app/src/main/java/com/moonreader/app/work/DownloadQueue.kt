package com.moonreader.app.work

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Works waiting to be downloaded, in order, kept on disk so the list survives the app being closed.
 * One [DownloadQueueWorker] works through it, one work at a time.
 */
class DownloadQueue(context: Context) {
    data class Entry(val workId: Long, val allowHistory: Boolean, val userInitiated: Boolean, val attempts: Int = 0)

    private val prefs = context.getSharedPreferences("download_queue", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<Entry> = runCatching {
        val arr = JSONArray(prefs.getString("q", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Entry(o.getLong("id"), o.optBoolean("h"), o.optBoolean("u"), o.optInt("a"))
        }
    }.getOrDefault(emptyList())

    private fun write(list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.workId).put("h", it.allowHistory).put("u", it.userInitiated).put("a", it.attempts)) }
        prefs.edit().putString("q", arr.toString()).apply()
    }

    /** Adds a work (or upgrades its flags if it's already waiting). Things you asked for go to the front. */
    @Synchronized
    fun add(workId: Long, allowHistory: Boolean, userInitiated: Boolean) {
        val list = all().toMutableList()
        val i = list.indexOfFirst { it.workId == workId }
        if (i >= 0) {
            val e = list[i]
            list[i] = e.copy(allowHistory = e.allowHistory || allowHistory, userInitiated = e.userInitiated || userInitiated, attempts = 0)
        } else {
            val e = Entry(workId, allowHistory, userInitiated)
            // a single work you just asked for goes ahead of a big batch import
            if (userInitiated && allowHistory) list.add(0, e) else list.add(e)
        }
        write(list)
    }

    @Synchronized
    fun remove(workId: Long) = write(all().filterNot { it.workId == workId })

    @Synchronized
    fun contains(workId: Long) = all().any { it.workId == workId }

    /** A failed attempt goes to the back of the line (so one broken work can't block the rest). */
    @Synchronized
    fun retryLater(e: Entry) = write(all().filterNot { it.workId == e.workId } + e.copy(attempts = e.attempts + 1))

    @Synchronized
    fun size() = all().size

    /** Total that was queued when the current run started, for "12 of 974" in the notification. */
    var batchTotal: Int
        get() = prefs.getInt("batch", 0)
        set(v) = prefs.edit().putInt("batch", v).apply()
    var batchDone: Int
        get() = prefs.getInt("done", 0)
        set(v) = prefs.edit().putInt("done", v).apply()
}
