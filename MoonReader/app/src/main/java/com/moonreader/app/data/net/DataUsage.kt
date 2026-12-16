package com.moonreader.app.data.net

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class DataCategory(val label: String) {
    UPDATES("Update checks"),
    SYNC("Firefox sync"),
    READING("Reading & browsing"),
    DOWNLOADS("Downloads"),
}

/** Put on a coroutine (withContext(DataTag(...))) so the requests it makes are counted under that category. */
class DataTag(val category: DataCategory) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DataTag>
}

/**
 * Counts bytes actually sent/received (compressed, as on the network) per category for the
 * current calendar month. Shown in Settings → Data usage.
 */
class DataUsage(context: Context) {
    private val prefs = context.getSharedPreferences("data_usage", Context.MODE_PRIVATE)
    private val counts = LongArray(DataCategory.entries.size)
    private var month: String
    private var lastPersist = 0L

    private val _flow: MutableStateFlow<Pair<String, Map<DataCategory, Long>>>
    val usage: StateFlow<Pair<String, Map<DataCategory, Long>>> get() = _flow

    init {
        month = prefs.getString("month", null) ?: currentMonth()
        DataCategory.entries.forEach { counts[it.ordinal] = prefs.getLong(it.name, 0L) }
        rollIfNewMonth()
        _flow = MutableStateFlow(snapshot())
    }

    private fun currentMonth() = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
    private fun snapshot() = month to DataCategory.entries.associateWith { counts[it.ordinal] }

    private fun rollIfNewMonth() {
        val now = currentMonth()
        if (now != month) {
            month = now
            counts.fill(0L)
            persist()
        }
    }

    private fun persist() {
        prefs.edit().apply {
            putString("month", month)
            DataCategory.entries.forEach { putLong(it.name, counts[it.ordinal]) }
        }.apply()
        lastPersist = System.currentTimeMillis()
    }

    @Synchronized
    fun add(category: DataCategory, bytes: Long) {
        if (bytes <= 0) return
        rollIfNewMonth()
        counts[category.ordinal] += bytes
        if (System.currentTimeMillis() - lastPersist > 3000) {
            persist()
            _flow.value = snapshot()
        }
    }

    @Synchronized
    fun refresh() {
        rollIfNewMonth()
        persist()
        _flow.value = snapshot()
    }

    /** OkHttp *network* interceptor: sees compressed bytes, exactly what goes over the air. */
    fun interceptor(default: DataCategory) = Interceptor { chain ->
        val req = chain.request()
        val cat = req.tag(DataCategory::class.java) ?: default
        add(cat, req.headers.byteCount() + (req.body?.contentLength() ?: 0L).coerceAtLeast(0L) + 64)
        val resp = chain.proceed(req)
        add(cat, resp.headers.byteCount() + 32)
        val body = resp.body ?: return@Interceptor resp
        resp.newBuilder().body(CountingBody(body) { add(cat, it) }).build()
    }
}

private class CountingBody(private val delegate: ResponseBody, private val onRead: (Long) -> Unit) : ResponseBody() {
    private val counted: BufferedSource by lazy {
        object : ForwardingSource(delegate.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = super.read(sink, byteCount)
                if (n > 0) onRead(n)
                return n
            }
        }.buffer()
    }
    override fun contentType(): MediaType? = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun source(): BufferedSource = counted
}
