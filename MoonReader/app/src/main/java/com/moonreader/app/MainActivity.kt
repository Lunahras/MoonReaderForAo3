package com.moonreader.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.MoonApp
import com.moonreader.app.ui.theme.MoonTheme
import com.moonreader.app.work.Scheduler

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN = "open"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MoonReaderApp).container
        if (savedInstanceState == null) {
            Scheduler.checkNow(this) // check updates on app open
            Scheduler.syncNow(this)  // pick up anything added in Firefox
        }
        val openUpdates = intent?.getStringExtra(EXTRA_OPEN) == "updates"
        if (savedInstanceState == null) handleLink(intent)
        setContent {
            val settings by container.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
            MoonTheme(settings) {
                MoonApp(container, openUpdates)
            }
        }
    }

    /** MoonReader is already open and another AO3 link (or the notification) was tapped. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val container = (application as MoonReaderApp).container
        if (intent.getStringExtra(EXTRA_OPEN) == "updates") container.pendingLink.value = "updates"
        handleLink(intent)
    }

    private fun handleLink(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        (application as MoonReaderApp).container.pendingLink.value = url
    }
}
