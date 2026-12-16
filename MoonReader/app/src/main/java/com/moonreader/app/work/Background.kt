package com.moonreader.app.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.moonreader.app.MainActivity
import com.moonreader.app.MoonReaderApp
import com.moonreader.app.R
import com.moonreader.app.data.db.WorkEntity
import com.moonreader.app.data.model.DateUtil
import com.moonreader.app.data.model.WorkSummary
import com.moonreader.app.data.net.ContentFilter
import com.moonreader.app.data.repo.Arrival
import com.moonreader.app.data.repo.FollowedCreator
import com.moonreader.app.data.repo.FollowedSeries
import com.moonreader.app.data.net.Ao3Exception
import com.moonreader.app.data.net.AllowHistory
import com.moonreader.app.data.net.BackgroundRequests
import com.moonreader.app.data.net.DataCategory
import com.moonreader.app.data.net.DataTag
import com.moonreader.app.data.net.HistoryGuardException
import com.moonreader.app.data.net.Ao3Service
import com.moonreader.app.data.repo.LibraryRepository
import com.moonreader.app.data.repo.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Checks subscribed works for new chapters – without touching your AO3 history and with as little
 * data as possible.
 *
 * History: AO3 only records work/chapter pages loaded while logged in. This uses each work's chapter
 * index (/navigate, never recorded) and loads work pages logged out.
 *
 * Data: each work is checked on a schedule that fits how active it is –
 *   updated in the last 90 days → every check (2 hours)
 *   updated in the last year    → once a day
 *   quiet for over a year       → twice a week
 *   complete                    → once a week
 * The subscription list itself is re-read twice a day; work info is only re-fetched when a work
 * actually changed; and automatic checks are skipped if one ran in the last 30 minutes.
 */
class UpdateChecker(
    private val ao3: Ao3Service,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
    private val context: Context,
) {
    private val mutex = Mutex()
    private val checkTimes = context.getSharedPreferences("update_check_times", Context.MODE_PRIVATE)

    companion object {
        /** Trigger names, shown in the summary. */
        const val SCHEDULED = "scheduled background check"
        private const val MIN = 60_000L
        private const val HOUR = 60 * MIN
        private const val DAY = 24 * HOUR
    }

    /** What the last run did, shown at the top of Updates. */
    @kotlinx.serialization.Serializable
    data class Summary(
        val at: Long = 0L,
        val trigger: String = "",
        val worksTotal: Int = 0,
        val worksChecked: Int = 0,
        val worksUpdated: Int = 0,
        val seriesTotal: Int = 0,
        val seriesChecked: Int = 0,
        val creatorsTotal: Int = 0,
        val creatorsChecked: Int = 0,
        val newWorks: Int = 0,
        val stopped: String = "",
        /** Last run started by Android's 2-hour schedule – shows whether background checks really run. */
        val lastScheduledAt: Long = 0L,
    )

    private val summaryJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val _summary = kotlinx.coroutines.flow.MutableStateFlow(
        runCatching { summaryJson.decodeFromString(Summary.serializer(), checkTimes.getString("__summary", "")!!) }.getOrDefault(Summary())
    )
    val summary: kotlinx.coroutines.flow.StateFlow<Summary> = _summary

    // counters for the run in progress (only one run at a time: mutex)
    private var seriesChecked = 0
    private var creatorsChecked = 0
    private var worksChecked = 0

    private fun saveSummary(s: Summary) {
        _summary.value = s
        checkTimes.edit().putString("__summary", summaryJson.encodeToString(Summary.serializer(), s)).apply()
    }

    /** What a check found: subscribed works with new chapters, and new works in subscribed series / from creators. */
    data class CheckResult(val works: List<WorkEntity>, val arrivals: List<Arrival>) {
        fun isEmpty() = works.isEmpty() && arrivals.isEmpty()
    }

    /**
     * [force] = the user asked (refresh button): ignores the 30-minute gate, and checks every
     * subscription unless "Refresh button checks every work" is off.
     */
    suspend fun check(force: Boolean = false, trigger: String = "automatic"): CheckResult = mutex.withLock {
        withContext(BackgroundRequests + DataTag(DataCategory.UPDATES)) {
            seriesChecked = 0; creatorsChecked = 0; worksChecked = 0
            try {
                runCheck(force, trigger)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val stopped = (e as? Ao3Exception)?.takeIf { it.siteDown }?.let { "AO3 didn't respond – will try again later" }
                    ?: (e.message ?: "Check failed")
                saveSummary(_summary.value.copy(at = System.currentTimeMillis(), trigger = trigger, stopped = stopped,
                    lastScheduledAt = if (trigger == SCHEDULED) System.currentTimeMillis() else _summary.value.lastScheduledAt))
                throw e
            }
        }
    }

    /** How long a work may go unchecked: recently updated works every check, quieter ones less often. */
    private fun interval(w: WorkEntity, now: Long): Long {
        val age = now - w.updatedEpoch
        return when {
            w.updatedEpoch <= 0L -> 0L
            w.complete -> 7 * DAY
            age < 90 * DAY -> 0L
            age < 365 * DAY -> DAY
            else -> 84 * HOUR // on hiatus: twice a week
        }
    }

    private fun onUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }

    /** Same activity tiers as works, from a series' or creator's last update. */
    private fun activityInterval(updatedEpoch: Long, complete: Boolean, now: Long): Long {
        val age = now - updatedEpoch
        return when {
            updatedEpoch <= 0L -> 0L
            complete -> 7 * DAY
            age < 90 * DAY -> 0L
            age < 365 * DAY -> DAY
            else -> 84 * HOUR // on hiatus: twice a week
        }
    }

    private suspend fun runCheck(force: Boolean, trigger: String): CheckResult {
        if (!ao3.isLoggedIn) return CheckResult(emptyList(), emptyList())
        val s = settings.current()
        val now = System.currentTimeMillis()
        if (!force && now - s.lastUpdateCheck < 30 * MIN) return CheckResult(emptyList(), emptyList())
        // check every subscribed work: on the refresh button (unless turned off), or on Wi-Fi if chosen
        val checkAll = (force && s.manualCheckAll) || (s.wifiCheckAll && onUnmeteredNetwork())
        val dao = library.dao

        val follows = library.follows
        val refreshLists = force || now - s.lastSubsListFetch > 12 * HOUR || dao.subscribedIds().isEmpty()
        val ids = if (refreshLists) {
            ao3.subscribedWorkIds().also { list ->
                dao.unsubscribeExcept(list)
                list.forEach { if (dao.work(it)?.subscribed == false) dao.setSubscribed(it, true) }
            }
        } else dao.subscribedIds()
        // subscribed series and creators: their lists are re-read on the same schedule as works
        val seriesList: List<Pair<Long, String>>
        val creatorList: List<String>
        if (refreshLists) {
            seriesList = ao3.subscribedSeries()
            creatorList = ao3.subscribedCreators()
            follows.keepOnly(seriesList.map { it.first }, creatorList)
            settings.update { it.copy(lastSubsListFetch = now) }
        } else {
            seriesList = follows.seriesIds().map { it to (follows.series(it)?.title.orEmpty()) }
            creatorList = follows.creatorNames()
        }

        val updated = mutableListOf<WorkEntity>()
        for (id in ids) {
            val before = dao.work(id)
            val lastChecked = checkTimes.getLong(id.toString(), 0L)
            if (before != null && before.title.isNotBlank() && now - lastChecked < (if (checkAll) 0L else interval(before, now)) - 10 * MIN) continue

            worksChecked++
            val nav = try {
                ao3.navigate(id)
            } catch (e: Ao3Exception) {
                if (e.siteDown) throw e else continue
            }
            checkTimes.edit().putLong(id.toString(), now).apply()
            library.mergeChapters(id, nav.chapters)
            val posted = nav.chapters.size
            val changed = before == null || before.title.isBlank() || posted != before.chaptersPosted
            if (changed) {
                // only fetch the work page when something actually changed (logged out: no history entry)
                val detail = runCatching { ao3.workDetailAnonymous(id) }.getOrNull()
                if (detail != null) {
                    library.saveDetail(detail, subscribed = true)
                } else {
                    val lastDate = nav.chapters.lastOrNull()?.date.orEmpty()
                    val base = before ?: WorkEntity(
                        id = id, title = nav.title, authors = nav.authors, fandoms = emptyList(), rating = "",
                        warnings = emptyList(), categories = emptyList(), relationships = emptyList(), characters = emptyList(),
                        freeforms = emptyList(), summary = "", words = 0, chaptersPosted = posted, chaptersTotal = null,
                        updated = lastDate, updatedEpoch = 0L, kudos = 0, bookmarks = 0, hits = 0, comments = 0,
                        complete = false, language = "",
                    )
                    dao.upsertWork(
                        base.copy(
                            title = nav.title.ifBlank { base.title },
                            chaptersPosted = posted,
                            updated = lastDate.ifBlank { base.updated },
                            updatedEpoch = DateUtil.toEpoch(lastDate).takeIf { it > 0 } ?: base.updatedEpoch,
                            subscribed = true,
                        )
                    )
                }
            }
            if (before != null && before.subscribed && posted > before.chaptersPosted) {
                library.newMarks.mark(id)
                dao.work(id)?.let { updated += it }
                if (before.downloaded) Scheduler.download(context, id)
            }
        }
        // a new work by a followed creator in a followed series is reported once (as the series)
        val directly = ids.toSet()
        val arrivals = (checkSeries(seriesList, checkAll, now) + checkCreators(creatorList, checkAll, now))
            .distinctBy { it.workId }
            .filter { it.workId !in directly }
        follows.addArrivals(arrivals)
        arrivals.forEach { library.newMarks.mark(it.workId) }
        val end = System.currentTimeMillis()
        settings.update { it.copy(lastUpdateCheck = end) }
        saveSummary(
            Summary(
                at = end, trigger = trigger,
                worksTotal = ids.size, worksChecked = worksChecked, worksUpdated = updated.size,
                seriesTotal = seriesList.size, seriesChecked = seriesChecked,
                creatorsTotal = creatorList.size, creatorsChecked = creatorsChecked,
                newWorks = arrivals.size,
                lastScheduledAt = if (trigger == SCHEDULED) end else _summary.value.lastScheduledAt,
            )
        )
        return CheckResult(updated, arrivals)
    }

    /** Only report works you'd see in a listing (Mature/Explicit settings, blocked tags). */
    private suspend fun visible(w: WorkSummary): Boolean {
        val blocked = library.dao.blockedTags().map { it.lowercase() }.toSet()
        return ContentFilter.passes(w, settings.current(), blocked, null)
    }

    /**
     * Series: page 1 tells how many works it has. New parts are added at the end, so when the count
     * grew, the last page is loaded too and works not seen before are new. The first time a series is
     * seen, it's only recorded (nothing reported).
     */
    private suspend fun checkSeries(list: List<Pair<Long, String>>, checkAll: Boolean, now: Long): List<Arrival> {
        val follows = library.follows
        val out = mutableListOf<Arrival>()
        for ((sid, listedTitle) in list) {
            val prev = follows.series(sid)
            if (prev != null && !checkAll && now - prev.lastChecked < activityInterval(prev.updatedEpoch, prev.complete, now) - 10 * MIN) continue
            seriesChecked++
            val first = try {
                ao3.series(sid, 1)
            } catch (e: Ao3Exception) {
                if (e.siteDown) throw e else continue
            }
            val total = first.works.totalPages
            val seen = first.works.items.toMutableList()
            val grew = prev != null && first.worksCount > prev.count
            // first look, or it grew: the end of the series is on the last page
            if (total > 1 && (prev == null || grew)) {
                runCatching { ao3.series(sid, total) }.getOrNull()?.let { seen += it.works.items }
            }
            if (prev != null && grew && prev.workIds.isNotEmpty()) {
                val fresh = seen.filter { it.id !in prev.workIds }.takeLast(first.worksCount - prev.count)
                for (w in fresh) {
                    if (!visible(w)) continue
                    library.upsertSummary(w)
                    out += Arrival(w.id, "series", first.title.ifBlank { listedTitle }, sid.toString(), now, w.title)
                }
            }
            follows.putSeries(
                FollowedSeries(
                    id = sid,
                    title = first.title.ifBlank { listedTitle },
                    workIds = ((prev?.workIds.orEmpty()) + seen.map { it.id }).distinct(),
                    count = first.worksCount,
                    updatedEpoch = DateUtil.toEpoch(first.updated),
                    complete = first.complete.equals("Yes", ignoreCase = true),
                    lastChecked = now,
                )
            )
        }
        return out
    }

    /**
     * Creators: the first page of their works (most recently updated first). AO3 numbers works in the
     * order they're posted, so any work with a higher number than the newest one seen before is new.
     */
    private suspend fun checkCreators(list: List<String>, checkAll: Boolean, now: Long): List<Arrival> {
        val follows = library.follows
        val out = mutableListOf<Arrival>()
        for (name in list) {
            val prev = follows.creator(name)
            if (prev != null && !checkAll && now - prev.lastChecked < activityInterval(prev.activityEpoch, false, now) - 10 * MIN) continue
            creatorsChecked++
            val page = try {
                ao3.authorWorks(name, 1)
            } catch (e: Ao3Exception) {
                if (e.siteDown) throw e else continue
            }
            val items = page.items
            val maxId = items.maxOfOrNull { it.id } ?: 0L
            if (prev != null && prev.maxWorkId > 0) {
                for (w in items.filter { it.id > prev.maxWorkId }.sortedBy { it.id }) {
                    if (!visible(w)) continue
                    library.upsertSummary(w)
                    out += Arrival(w.id, "creator", name, name, now, w.title)
                }
            }
            follows.putCreator(
                FollowedCreator(
                    name = name,
                    maxWorkId = maxOf(maxId, prev?.maxWorkId ?: 0L),
                    activityEpoch = items.maxOfOrNull { DateUtil.toEpoch(it.updated) } ?: (prev?.activityEpoch ?: 0L),
                    lastChecked = now,
                )
            )
        }
        return out
    }
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MoonReaderApp).container
        return try {
            val result = c.updates.check(trigger = inputData.getString("trigger") ?: UpdateChecker.SCHEDULED)
            val foreground = withContext(Dispatchers.Main) {
                ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }
            if (!result.isEmpty() && !foreground && c.settings.current().notifications) {
                Notifications.showUpdates(applicationContext, result.works, result.arrivals)
            }
            Result.success()
        } catch (e: Ao3Exception) {
            if (e.siteDown) Result.retry() else Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

/**
 * Downloads queued works one after another. Runs as a foreground (data sync) job with a progress
 * notification, so Android doesn't stop it after 10 minutes. Respects "background work only on Wi-Fi"
 * for works you didn't ask for directly: those wait, and the worker comes back when Wi-Fi is available.
 */
class DownloadQueueWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = Notifications.downloadProgress(applicationContext, 0, 0, null)

    companion object {
        /** The "any network" and "Wi-Fi only" runs share one queue; only one downloads at a time. */
        private val running = kotlinx.coroutines.sync.Mutex()
    }

    override suspend fun doWork(): Result = running.withLock { work() }

    private suspend fun work(): Result {
        val c = (applicationContext as MoonReaderApp).container
        val queue = c.downloadQueue
        if (queue.size() == 0) return Result.success()
        if (queue.batchDone >= queue.batchTotal) { queue.batchTotal = queue.size(); queue.batchDone = 0 }
        runCatching { setForeground(Notifications.downloadProgress(applicationContext, queue.batchDone, queue.batchTotal, null)) }

        val cm = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        var deferredForWifi = false
        while (!isStopped) {
            val wifiOnly = c.settings.current().backgroundWifiOnly
            val metered = cm?.isActiveNetworkMetered ?: false
            val entries = queue.all()
            val e = entries.firstOrNull { !(wifiOnly && metered && !it.userInitiated) } ?: run {
                deferredForWifi = entries.isNotEmpty()
                null
            } ?: break
            val title = c.dao.work(e.workId)?.title
            queue.batchTotal = maxOf(queue.batchTotal, queue.batchDone + entries.size)
            runCatching { setForeground(Notifications.downloadProgress(applicationContext, queue.batchDone, queue.batchTotal, title)) }

            val allow = e.allowHistory || c.settings.current().allowLoggedInDownloads
            val ctx = (if (allow) BackgroundRequests + AllowHistory else BackgroundRequests) + DataTag(DataCategory.DOWNLOADS)
            try {
                withContext(ctx) { c.library.downloadWork(e.workId) }
                val stillWanted = queue.contains(e.workId) // removed from the to-read list meanwhile?
                queue.remove(e.workId)
                if (!stillWanted) c.library.deleteDownload(e.workId)
                queue.batchDone = queue.batchDone + 1
            } catch (ex: HistoryGuardException) {
                queue.remove(e.workId) // logged-in-only work: chapters are saved as you read them instead
                queue.batchDone = queue.batchDone + 1
            } catch (ex: Ao3Exception) {
                if (ex.code == 404 || e.attempts >= 4) { queue.remove(e.workId); queue.batchDone = queue.batchDone + 1 }
                else queue.retryLater(e)
                if (ex.siteDown) return Result.retry() // AO3 is struggling: try again later
            } catch (ex: kotlinx.coroutines.CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (e.attempts >= 4) { queue.remove(e.workId); queue.batchDone = queue.batchDone + 1 } else queue.retryLater(e)
            }
        }
        if (isStopped) return Result.retry()
        queue.batchTotal = 0
        queue.batchDone = 0
        if (deferredForWifi) Scheduler.startDownloads(applicationContext, wifiOnly = true)
        return Result.success()
    }
}

/** Syncs with the Firefox extension through GitHub (no-op when sync is off). */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MoonReaderApp).container
        if (!c.settings.current().syncEnabled) return Result.success()
        return try {
            c.gistSync.sync()
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}

/**
 * You opened a work while offline (e.g. a downloaded one): once there's a connection, load its page
 * logged in so it lands in your AO3 history like any work you open – and refresh its info.
 */
class HistoryVisitWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong("workId", 0L)
        if (id == 0L) return Result.failure()
        val c = (applicationContext as MoonReaderApp).container
        if (!c.ao3.isLoggedIn) return Result.success()
        return try {
            withContext(BackgroundRequests + AllowHistory + DataTag(DataCategory.READING)) { c.library.refreshWork(id) }
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

object Scheduler {
    /** Mirrors the "background work only on Wi-Fi" setting (kept up to date by MoonReaderApp). */
    @Volatile var wifiOnly = false

    fun schedulePeriodicSync(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(net()).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("moon_sync", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Debounced by the caller; REPLACE so the latest state always gets uploaded. */
    fun syncNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(net()).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("moon_sync_now", ExistingWorkPolicy.REPLACE, req)
    }

    /** [userInitiated] work (something you just did) may always use mobile data. */
    private fun net(userInitiated: Boolean = false) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly && !userInitiated) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    fun schedulePeriodic(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(2, TimeUnit.HOURS).setConstraints(net()).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("moon_updates", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun checkNow(ctx: Context, trigger: String = "app opened") {
        val req = OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(net())
            .setInputData(workDataOf("trigger" to trigger)).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("moon_updates_now", ExistingWorkPolicy.KEEP, req)
    }

    /**
     * [allowHistory] = started from the work's own page, which the user has already opened (so it's
     * already in their AO3 history) – then logged-in-only works may be downloaded too.
     */
    /**
     * Queues a work for download. [allowHistory] = started from the work's own page (already in your AO3
     * history), so logged-in-only works may be downloaded too. [userInitiated] = you asked for it just now.
     */
    fun download(ctx: Context, workId: Long, allowHistory: Boolean = false, userInitiated: Boolean = false) {
        val c = (ctx.applicationContext as MoonReaderApp).container
        c.downloadQueue.add(workId, allowHistory, userInitiated)
        startDownloads(ctx, wifiOnly = wifiOnly && !userInitiated)
    }

    /** Starts the download worker if it isn't already running (a running one picks up new works by itself). */
    fun startDownloads(ctx: Context, wifiOnly: Boolean = Scheduler.wifiOnly) {
        val req = OneTimeWorkRequestBuilder<DownloadQueueWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        // separate names, so works you add yourself don't wait behind a run that's waiting for Wi-Fi
        WorkManager.getInstance(ctx).enqueueUniqueWork(if (wifiOnly) "download_queue_wifi" else "download_queue", ExistingWorkPolicy.KEEP, req)
    }

    /** Records a visit in AO3 history as soon as there's a connection (any network – you opened it yourself). */
    fun historyVisit(ctx: Context, workId: Long) {
        val req = OneTimeWorkRequestBuilder<HistoryVisitWorker>()
            .setInputData(workDataOf("workId" to workId))
            .setConstraints(net(userInitiated = true))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("history_$workId", ExistingWorkPolicy.KEEP, req)
    }

    fun cancelDownload(ctx: Context, workId: Long) {
        (ctx.applicationContext as MoonReaderApp).container.downloadQueue.remove(workId)
    }
}

object Notifications {
    private const val CHANNEL = "work_updates"

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "Work updates", NotificationManager.IMPORTANCE_LOW).apply {
            description = "New chapters in works you're subscribed to"
            setSound(null, null)
            enableVibration(false)
        }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        val dl = NotificationChannel(DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress while works are downloaded for offline reading"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(dl)
    }

    private const val DOWNLOADS = "downloads"

    fun downloadProgress(ctx: Context, done: Int, total: Int, title: String?): ForegroundInfo {
        val n = NotificationCompat.Builder(ctx, DOWNLOADS)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(if (total > 1) "Downloading works · ${done + 1} of $total" else "Downloading for offline reading")
            .setContentText(title ?: "Preparing…")
            .setProgress(total.coerceAtLeast(1), done, total == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1002, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(1002, n)
    }

    @SuppressLint("MissingPermission")
    fun showUpdates(ctx: Context, works: List<WorkEntity>, arrivals: List<Arrival> = emptyList()) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN, "updates")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun line(a: Arrival) = (if (a.kind == "series") "New in ${a.source}: " else "New from ${a.source}: ") + a.title
        val title = when {
            arrivals.isEmpty() && works.size == 1 -> "New chapter: ${works[0].title}"
            arrivals.isEmpty() -> "${works.size} subscribed works updated"
            works.isEmpty() && arrivals.size == 1 -> line(arrivals[0])
            works.isEmpty() -> "${arrivals.size} new works in your series & from creators"
            else -> "${works.size + arrivals.size} updates in your subscriptions"
        }
        val lines = arrivals.map { line(it) } + works.map { "${it.title} – ${it.chaptersPosted}/${it.chaptersTotal ?: "?"}" }
        val text = lines.joinToString("\n")
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(title)
            .setContentText((arrivals.map { it.title } + works.map { it.title }).joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(ctx).notify(1001, n)
    }
}
