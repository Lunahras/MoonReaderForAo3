package com.moonreader.app.data.repo

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Works with something new you haven't looked at yet: new chapters in a subscribed work, or a new
 * work in a followed series / from a followed creator. Shown as a "New" marker until you open the
 * work (marks also fade after 30 days).
 */
class NewMarks(context: Context) {
    private val prefs = context.getSharedPreferences("new_marks", Context.MODE_PRIVATE)
    private val maxAge = 30L * 24 * 60 * 60 * 1000

    private fun read(): MutableMap<Long, Long> = runCatching {
        val o = JSONObject(prefs.getString("m", "{}"))
        o.keys().asSequence().associate { it.toLong() to o.getLong(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private val _marks = MutableStateFlow<Set<Long>>(prune(read()).keys.toSet())
    val marks: StateFlow<Set<Long>> = _marks

    private fun prune(m: MutableMap<Long, Long>): MutableMap<Long, Long> {
        val cutoff = System.currentTimeMillis() - maxAge
        m.values.removeAll { it < cutoff }
        return m
    }

    private fun write(m: Map<Long, Long>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k.toString(), v) }
        prefs.edit().putString("m", o.toString()).apply()
        _marks.value = m.keys.toSet()
    }

    @Synchronized
    fun mark(workId: Long) {
        val m = prune(read())
        m[workId] = System.currentTimeMillis()
        write(m)
    }

    @Synchronized
    fun clear(workId: Long) {
        if (workId !in _marks.value) return
        val m = read()
        m.remove(workId)
        write(m)
    }

    @Synchronized
    fun clearAll() = write(emptyMap())
}
