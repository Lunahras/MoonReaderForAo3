package com.moonreader.app.data.repo

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A subscribed series as last seen: which works it had, and how active it is. */
@Serializable
data class FollowedSeries(
    val id: Long,
    val title: String = "",
    val workIds: List<Long> = emptyList(),
    val count: Int = 0,
    val updatedEpoch: Long = 0L,
    val complete: Boolean = false,
    val lastChecked: Long = 0L,
)

/** A subscribed creator as last seen: the newest work id, and when they last posted or updated. */
@Serializable
data class FollowedCreator(
    val name: String,
    val maxWorkId: Long = 0L,
    val activityEpoch: Long = 0L,
    val lastChecked: Long = 0L,
)

/** A work that newly appeared in a subscribed series or from a subscribed creator. */
@Serializable
data class Arrival(
    val workId: Long,
    val kind: String,   // "series" or "creator"
    val source: String, // series title or creator name
    val sourceId: String, // series id or creator username (for opening it)
    val at: Long,
    val title: String = "",
)

@Serializable
private data class FollowData(
    val series: Map<String, FollowedSeries> = emptyMap(),
    val creators: Map<String, FollowedCreator> = emptyMap(),
    val arrivals: List<Arrival> = emptyList(),
)

/**
 * Tracking for subscribed series and creators, kept in a file of its own (not the database, so the
 * app's library is never touched by this). New works found by update checks are listed as arrivals
 * for 30 days, or until cleared.
 */
class FollowStore(context: Context) {
    private val prefs = context.getSharedPreferences("follows", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var data: FollowData = runCatching { json.decodeFromString<FollowData>(prefs.getString("d", "{}")!!) }.getOrDefault(FollowData())
    private val _arrivals = MutableStateFlow(fresh(data.arrivals))
    val arrivals: StateFlow<List<Arrival>> = _arrivals

    private fun fresh(list: List<Arrival>): List<Arrival> {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        return list.filter { it.at >= cutoff }.sortedByDescending { it.at }.take(100)
    }

    private fun save() {
        data = data.copy(arrivals = fresh(data.arrivals))
        prefs.edit().putString("d", json.encodeToString(data)).apply()
        _arrivals.value = data.arrivals
    }

    @Synchronized fun series(id: Long): FollowedSeries? = data.series[id.toString()]
    @Synchronized fun creator(name: String): FollowedCreator? = data.creators[name.lowercase()]

    @Synchronized
    fun putSeries(s: FollowedSeries) { data = data.copy(series = data.series + (s.id.toString() to s)); save() }

    @Synchronized
    fun putCreator(c: FollowedCreator) { data = data.copy(creators = data.creators + (c.name.lowercase() to c)); save() }

    /** Forgets series/creators you've unsubscribed from on AO3. */
    @Synchronized
    fun keepOnly(seriesIds: Collection<Long>, creatorNames: Collection<String>) {
        val sKeep = seriesIds.map { it.toString() }.toSet()
        val cKeep = creatorNames.map { it.lowercase() }.toSet()
        data = data.copy(series = data.series.filterKeys { it in sKeep }, creators = data.creators.filterKeys { it in cKeep })
        save()
    }

    @Synchronized fun seriesIds(): List<Long> = data.series.values.map { it.id }
    @Synchronized fun creatorNames(): List<String> = data.creators.values.map { it.name }

    @Synchronized
    fun addArrivals(list: List<Arrival>) {
        if (list.isEmpty()) return
        val known = data.arrivals.map { it.workId }.toSet()
        data = data.copy(arrivals = data.arrivals + list.filter { it.workId !in known })
        save()
    }

    @Synchronized
    fun dismissArrival(workId: Long) { data = data.copy(arrivals = data.arrivals.filter { it.workId != workId }); save() }

    @Synchronized
    fun clearArrivals() { data = data.copy(arrivals = emptyList()); save() }
}
