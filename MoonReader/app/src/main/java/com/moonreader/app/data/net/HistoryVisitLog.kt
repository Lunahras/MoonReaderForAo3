package com.moonreader.app.data.net

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One logged-in load of a work/chapter page – i.e. something that adds to AO3 reading history. */
data class HistoryVisit(val at: Long, val workId: Long, val background: Boolean)

/**
 * Remembers the last 200 times MoonReader loaded a work page while logged in, so you can check
 * whether entries in your AO3 history came from this app (Settings → AO3 history).
 */
class HistoryVisitLog(context: Context) {
    private val prefs = context.getSharedPreferences("history_visits", Context.MODE_PRIVATE)
    private val _visits = MutableStateFlow(read())
    val visits: StateFlow<List<HistoryVisit>> = _visits

    private fun read(): List<HistoryVisit> = prefs.getString("v", "").orEmpty().lines().mapNotNull { line ->
        val p = line.split('|')
        if (p.size == 3) HistoryVisit(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: return@mapNotNull null, p[2] == "1") else null
    }

    @Synchronized
    fun record(workId: Long, background: Boolean) {
        val list = (listOf(HistoryVisit(System.currentTimeMillis(), workId, background)) + _visits.value).take(200)
        _visits.value = list
        prefs.edit().putString("v", list.joinToString("\n") { "${it.at}|${it.workId}|${if (it.background) 1 else 0}" }).apply()
    }

    @Synchronized
    fun clear() {
        _visits.value = emptyList()
        prefs.edit().remove("v").apply()
    }
}
