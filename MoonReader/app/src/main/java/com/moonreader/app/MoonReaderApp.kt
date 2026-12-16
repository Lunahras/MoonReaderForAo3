package com.moonreader.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.moonreader.app.work.Notifications
import com.moonreader.app.work.Scheduler
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MoonReaderApp : Application() {
    lateinit var container: AppContainer
        private set

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannel(this)
        // Background schedules; re-applied whenever the "only on Wi-Fi" setting changes.
        container.appScope.launch {
            container.settings.flow.map { it.backgroundWifiOnly }.distinctUntilChanged().collect { wifiOnly ->
                Scheduler.wifiOnly = wifiOnly
                Scheduler.schedulePeriodic(this@MoonReaderApp)     // update checks every 2 hours
                Scheduler.schedulePeriodicSync(this@MoonReaderApp) // Firefox sync every 15 minutes (when enabled)
                // resume downloads that were waiting (e.g. after a restart)
                if (container.downloadQueue.size() > 0) Scheduler.startDownloads(this@MoonReaderApp)
            }
        }

        // Push changes to the Firefox extension a few seconds after the queue, to-read list or progress change.
        val dao = container.dao
        container.appScope.launch {
            combine(dao.queueWorks(), dao.toReadWorks(), dao.localStates(), container.library.newMarks.marks) { q, t, l, m ->
                listOf(q.map { it.id }, t.map { it.id }, l, m)
            }
                .distinctUntilChanged()
                .drop(1)
                .debounce(5_000)
                .collect { if (container.settings.current().syncEnabled) Scheduler.syncNow(this@MoonReaderApp) }
        }

        // Also sync the moment the app goes to the background (closing it, switching apps, locking
        // the phone). WorkManager keeps this request even if Android then stops the app, and runs it
        // as soon as there's a connection – so marks made just before closing still reach Firefox.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                container.appScope.launch {
                    if (container.settings.current().syncEnabled) Scheduler.syncNow(this@MoonReaderApp)
                }
            }
        })
    }
}
