package com.moonreader.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.net.Ao3Exception
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    private val prefs = c.context.getSharedPreferences("home_notice", android.content.Context.MODE_PRIVATE)
    /** Last known AO3 announcement, shown immediately; re-checked at most every 30 minutes. */
    val notice = MutableStateFlow(prefs.getString("text", null))
    val problem = MutableStateFlow<String?>(null)
    val checking = MutableStateFlow(false)

    init {
        if (System.currentTimeMillis() - prefs.getLong("at", 0L) > 30 * 60_000L) refresh()
    }

    fun refresh() = viewModelScope.launch {
        checking.value = true
        try {
            val n = kotlinx.coroutines.withTimeout(20_000) { c.ao3.fetchNotice() }
            notice.value = n
            problem.value = null
            prefs.edit().putString("text", n).putLong("at", System.currentTimeMillis()).apply()
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            problem.value = "AO3 is slow to respond right now – couldn't check for announcements."
        } catch (e: Ao3Exception) {
            problem.value = if (e.siteDown) "AO3 appears to be down right now. ${e.message}" else e.message
        } catch (e: Exception) {
            problem.value = "Couldn't reach AO3. Check your connection."
        } finally {
            checking.value = false
        }
    }
}

@Composable
fun HomeScreen(nav: NavController) {
    val c = appContainer()
    val vm: HomeViewModel = viewModel { HomeViewModel(c) }
    val actions = LocalAppActions.current
    val uri = LocalUriHandler.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val last by remember(settings.lastWorkId) { c.dao.workFlow(settings.lastWorkId) }.collectAsStateWithLifecycle(null)
    val local by remember { c.library.localStates() }.collectAsStateWithLifecycle(emptyMap())
    val notice by vm.notice.collectAsStateWithLifecycle()
    val problem by vm.problem.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val siteDown by c.client.siteDown.collectAsStateWithLifecycle()

    Scaffold(topBar = { MoonTopBar("MoonReader") }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ---- keep reading
            val w = last
            ElevatedCard(
                onClick = { if (w != null) actions.continueReading(w.id) },
                enabled = w != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoStories, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Keep reading", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        if (w != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusIndicator(w.downloaded, statusColor(local[w.id], w.chaptersPosted))
                                Spacer(Modifier.width(6.dp))
                                Text(w.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Text(w.fandoms.firstOrNull().orEmpty(), style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text("Works you open will show up here.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            Button(onClick = { nav.navigate(Routes.SEARCH) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(Icons.Default.Search, null)
                Spacer(Modifier.width(8.dp))
                Text("Search")
            }
            FilledTonalButton(onClick = { nav.navigate(Routes.UPDATES) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(Icons.Default.NotificationsActive, null)
                Spacer(Modifier.width(8.dp))
                Text("Check updates")
            }

            // ---- site announcements & status (after the main actions)
            val messages = buildList {
                if (siteDown && problem == null) add("AO3 seems to be having trouble right now. Some things may not load.")
                problem?.let { add(it) }
                notice?.let { add(it) }
            }
            if (messages.isNotEmpty() || checking) {
                Card(colors = CardDefaults.cardColors(containerColor = if (problem != null || siteDown) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Campaign, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Notices", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh notices") }
                        }
                        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                        messages.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { com.moonreader.app.ui.openInBrowser(context, "https://archiveofourown.org/donate") }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Default.VolunteerActivism, null)
                Spacer(Modifier.width(6.dp))
                Text("Support AO3 – donate to the OTW")
                Spacer(Modifier.width(4.dp))
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
            }
        }
    }
}
