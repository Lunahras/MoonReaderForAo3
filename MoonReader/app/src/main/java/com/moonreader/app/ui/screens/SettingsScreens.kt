package com.moonreader.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.moonreader.app.data.db.BlockedTagEntity
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import com.moonreader.app.ui.theme.ACCENT_COLORS
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(nav: NavController) {
    val c = appContainer()
    val s by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    val actions = LocalAppActions.current
    fun update(t: (AppSettings) -> AppSettings) { scope.launch { c.settings.update(t) } }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { c.backup.export(uri) }
                .onSuccess { actions.showMessage("Backup saved") }
                .onFailure { actions.showMessage("Backup failed: ${it.message}") }
        }
    }
    val context = LocalContext.current
    var moving by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun persist(uri: Uri) = runCatching {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    fun changeDownloadLocation(newUri: String) {
        scope.launch {
            moving = 0 to 1
            runCatching { c.chapterStore.migrate(newUri) { done, total -> moving = done to total } }
                .onSuccess {
                    c.settings.update { it.copy(downloadTreeUri = newUri) }
                    actions.showMessage("Downloads moved")
                }
                .onFailure { actions.showMessage("Couldn't move downloads: ${it.message}") }
            moving = null
        }
    }
    val downloadFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { persist(uri); changeDownloadLocation(uri.toString()) }
    }
    val backupFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { persist(uri); update { it.copy(backupTreeUri = uri.toString()) } }
    }
    var importing by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf<com.moonreader.app.data.importer.ImportResult?>(null) }
    val archiveReaderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            runCatching { c.archiveReaderImporter.import(uri) }
                .onSuccess { importResult = it }
                .onFailure { actions.showMessage("Import failed: ${it.message}") }
            importing = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { c.backup.import(uri) }
                .onSuccess { actions.showMessage("Restored $it works. To-read works are re-downloading.") }
                .onFailure { actions.showMessage("Restore failed: ${it.message}") }
        }
    }

    Scaffold(topBar = { MoonTopBar("Settings") }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            SectionLabel("Appearance")
            ChoiceChips(listOf(0 to "System", 1 to "Light", 2 to "Dark"), s.themeMode) { v -> update { it.copy(themeMode = v) } }
            Text("Main colour", modifier = Modifier.padding(top = 8.dp))
            FlowRowCompat {
                ACCENT_COLORS.forEach { col ->
                    val sel = col == s.accentColor
                    Surface(
                        onClick = { update { it.copy(accentColor = col) } },
                        shape = CircleShape, color = Color(col),
                        border = if (sel) BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface) else null,
                        modifier = Modifier.size(40.dp),
                    ) {
                        if (sel) Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Check, null, tint = Color.White) }
                    }
                }
            }

            SectionLabel("Links")
            AO3LinksSection()

            Text("Reading status colours", modifier = Modifier.padding(top = 10.dp))
            StatusSchemePicker(s.statusScheme) { v -> update { it.copy(statusScheme = v) } }

            SectionLabel("Content")
            SwitchRow("Show Mature works", s.showMature) { v -> update { it.copy(showMature = v) } }
            SwitchRow("Show Explicit works", s.showExplicit) { v -> update { it.copy(showExplicit = v) } }
            NavRow("Blocked tags", Icons.Default.Block) { nav.navigate(Routes.BLOCKED_TAGS) }
            NavRow("Saved searches", Icons.Default.SavedSearch) { nav.navigate(Routes.SAVED_SEARCHES) }

            SectionLabel("AO3 history")
            AO3HistorySection(s) { v -> update { it.copy(allowLoggedInDownloads = v) } }

            SectionLabel("Reading")
            NavRow("Reader settings", Icons.Default.TextFields) { nav.navigate(Routes.READER_SETTINGS) }
            SwitchRow("Auto-mark chapters read", s.autoMarkRead, "When you scroll to the end of a chapter") { v -> update { it.copy(autoMarkRead = v) } }
            Text("Queue limit: ${s.queueLimit}", modifier = Modifier.padding(top = 8.dp))
            Slider(value = s.queueLimit.toFloat(), onValueChange = { v -> update { it.copy(queueLimit = v.toInt().coerceIn(1, 50)) } }, valueRange = 1f..50f, steps = 48)

            SectionLabel("Updates")
            SwitchRow("Update notifications", s.notifications, "Silent notification when subscribed works get new chapters") { v -> update { it.copy(notifications = v) } }
            SwitchRow(
                "Refresh button checks everything",
                s.manualCheckAll,
                "Every subscribed work, series and creator. When off, the refresh button only checks those that are due: " +
                    "recently updated ones every time, quieter ones daily, complete or long-quiet ones weekly (uses less data).",
            ) { v -> update { it.copy(manualCheckAll = v) } }
            SwitchRow(
                "Check everything when on Wi-Fi",
                s.wifiCheckAll,
                "Automatic checks on Wi-Fi look at all your subscribed works, series and creators, not just the ones that are due. " +
                    "On mobile data they stay selective.",
            ) { v -> update { it.copy(wifiCheckAll = v) } }

            SectionLabel("Data usage")
            DataUsageSection(s) { v -> update { it.copy(backgroundWifiOnly = v) } }

            SectionLabel("Storage")
            StorageSection()

            SectionLabel("Downloads")
            Text("Saved in: " + folderName(s.downloadTreeUri, "App storage (private)"), style = MaterialTheme.typography.bodyMedium)
            Text(
                "Downloaded chapters and their images. Choosing a new folder moves what's already downloaded.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                FilledTonalButton(onClick = { downloadFolderLauncher.launch(null) }, enabled = moving == null) {
                    Icon(Icons.Default.Folder, null); Spacer(Modifier.width(6.dp)); Text("Choose folder")
                }
                if (s.downloadTreeUri.isNotBlank()) {
                    OutlinedButton(onClick = { changeDownloadLocation("") }, enabled = moving == null) { Text("Use app storage") }
                }
            }
            moving?.let { (done, total) ->
                LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("Moving downloads… $done / $total", style = MaterialTheme.typography.bodySmall)
            }

            SectionLabel("Backup")
            Text(
                "Backs up your to-read list, queue, history, reading progress, saved searches, blocked tags and settings. Login details are never included.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text("Backup folder: " + folderName(s.backupTreeUri, "Ask each time"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { backupFolderLauncher.launch(null) }) { Text("Choose folder") }
                if (s.backupTreeUri.isNotBlank()) TextButton(onClick = { update { it.copy(backupTreeUri = "") } }) { Text("Ask each time") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    if (s.backupTreeUri.isNotBlank()) {
                        scope.launch {
                            runCatching { c.backup.exportToFolder(s.backupTreeUri) }
                                .onSuccess { actions.showMessage("Saved $it") }
                                .onFailure { actions.showMessage("Backup failed: ${it.message}") }
                        }
                    } else {
                        exportLauncher.launch("moonreader-backup-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json")
                    }
                }) { Icon(Icons.Default.Backup, null); Spacer(Modifier.width(6.dp)); Text("Create backup") }
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                    Icon(Icons.Default.Restore, null); Spacer(Modifier.width(6.dp)); Text("Restore")
                }
            }

            SectionLabel("Sync with Firefox")
            FirefoxSyncSection(s)

            SectionLabel("Import")
            Text(
                "Bring over your library from the Archive Reader app: works, chapters you've read, reading positions, " +
                    "to-read list, history, saved searches and blocked tags. Pick its backup file (.ao3).",
                style = MaterialTheme.typography.bodySmall,
            )
            FilledTonalButton(
                onClick = { archiveReaderLauncher.launch(arrayOf("*/*")) },
                enabled = !importing,
                modifier = Modifier.padding(top = 6.dp),
            ) {
                Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Import from Archive Reader")
            }
            if (importing) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("Importing… this can take a little while for big libraries.", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(40.dp))
        }
    }
    importResult?.let { r ->
        ImportResultDialog(
            r,
            onDownloadAll = {
                importResult = null
                r.toReadIds.forEach { com.moonreader.app.work.Scheduler.download(context, it, userInitiated = true) }
                actions.showMessage("Downloading ${r.toReadIds.size} works in the background")
            },
            onDismiss = { importResult = null },
        )
    }
}

/** "primary:Download/MoonReader" → "Download/MoonReader". */
private fun folderName(uri: String, empty: String): String {
    if (uri.isBlank()) return empty
    return runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(uri)).substringAfter(':').ifBlank { "Storage root" } }.getOrDefault(uri)
}

@Composable
private fun StatusSchemePicker(selected: Int, onSelect: (Int) -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    STATUS_SCHEMES.forEachIndexed { i, (name, light, darkPal) ->
        val pal = if (dark) darkPal else light
        Row(
            Modifier.fillMaxWidth().clickable { onSelect(i) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected == i, onClick = { onSelect(i) })
            Column {
                Text(name)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusIndicator(false, pal.unread)
                    Spacer(Modifier.width(6.dp))
                    StatusIndicator(false, pal.inProgress)
                    Text(" in progress   ", color = pal.inProgress, style = MaterialTheme.typography.labelMedium)
                    StatusIndicator(true, pal.done)
                    Text(" finished", color = pal.done, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * MoonReader can open archiveofourown.org links from other apps. Android only turns that on by itself
 * for the site's own app, so it's switched on in the system's "Open by default" page.
 */
@Composable
private fun AO3LinksSection() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // re-check when you come back from the system settings
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) enabled = ao3LinksEnabled(context)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    Text(
        when (enabled) {
            true -> "AO3 links from other apps open in MoonReader."
            false -> "AO3 links from other apps open in your browser."
            null -> "Open AO3 links from other apps (messages, Discord, Tumblr…) in MoonReader."
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        "In the page that opens, tap \"Add link\" (or \"Supported web addresses\") and tick archiveofourown.org. " +
            "Works, chapters, series, creators and tags open in MoonReader; other AO3 pages still open in your browser.",
        style = MaterialTheme.typography.bodySmall,
    )
    FilledTonalButton(onClick = {
        val i = if (Build.VERSION.SDK_INT >= 31) {
            Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:${context.packageName}"))
        } else {
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
        runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, modifier = Modifier.padding(top = 6.dp)) {
        Icon(Icons.Default.Link, null); Spacer(Modifier.width(6.dp)); Text(if (enabled == true) "Change" else "Open AO3 links in MoonReader")
    }
}

/** Whether archiveofourown.org is ticked as a supported web address (Android 12+; null = can't tell). */
private fun ao3LinksEnabled(context: android.content.Context): Boolean? {
    if (Build.VERSION.SDK_INT < 31) return null
    return runCatching {
        val m = context.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
        val state = m.getDomainVerificationUserState(context.packageName) ?: return null
        state.isLinkHandlingAllowed && state.hostToStateMap["archiveofourown.org"]
            ?.let { it != android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE } == true
    }.getOrNull()
}

/** This month's mobile/Wi-Fi data per category, and the Wi-Fi-only switch for automatic background work. */
@Composable
private fun DataUsageSection(s: AppSettings, onWifiOnly: (Boolean) -> Unit) {
    val c = appContainer()
    LaunchedEffect(Unit) { c.dataUsage.refresh() }
    val usage by c.dataUsage.usage.collectAsStateWithLifecycle()
    val (month, counts) = usage
    fun size(b: Long) = when {
        b >= 1L shl 30 -> "%.2f GB".format(b / (1024.0 * 1024 * 1024))
        b >= 1L shl 20 -> "%.1f MB".format(b / (1024.0 * 1024))
        else -> "%d KB".format(b / 1024)
    }
    val total = counts.values.sum()
    val monthName = runCatching {
        java.text.SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(java.text.SimpleDateFormat("yyyy-MM", Locale.US).parse(month)!!)
    }.getOrDefault(month)
    Text("$monthName: ${size(total)} in total", style = MaterialTheme.typography.bodyMedium)
    com.moonreader.app.data.net.DataCategory.entries.forEach { cat ->
        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
            Text(cat.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(size(counts[cat] ?: 0L), style = MaterialTheme.typography.bodySmall)
        }
    }
    Text(
        "Counts what MoonReader sends and receives, compressed, as it goes over the network (Wi-Fi and mobile together). " +
            "Images shown while reading online aren't included.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 4.dp),
    )
    SwitchRow(
        "Background work only on Wi-Fi",
        s.backgroundWifiOnly,
        "Update checks, Firefox sync and automatic downloads wait for Wi-Fi. Reading, and anything you do yourself " +
            "(adding to the to-read list, the refresh button), still works on mobile data.",
        onWifiOnly,
    )
}

/** Shows space used by downloads + reading cache, and clears the cache of works not on the to-read list. */
@Composable
private fun StorageSection() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val actions = LocalAppActions.current
    var bytes by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { bytes = c.chapterStore.usageBytes() }
    fun size(b: Long) = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
        b >= 1L shl 20 -> "%.1f MB".format(b / (1024.0 * 1024))
        else -> "%d KB".format(b / 1024)
    }
    Text("Downloaded works and cached chapters use " + (bytes?.let { size(it) } ?: "…"), style = MaterialTheme.typography.bodyMedium)
    Text(
        "Removing a work from the to-read list deletes its download. Chapters of other works are kept after you read them " +
            "online so they open instantly; you can clear those here. Reading progress is never deleted.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(
        enabled = !busy,
        onClick = {
            scope.launch {
                busy = true
                val before = bytes ?: 0L
                val n = c.library.clearReadingCache()
                bytes = c.chapterStore.usageBytes()
                actions.showMessage("Cleared cached chapters of $n works (${size((before - (bytes ?: 0L)).coerceAtLeast(0))} freed)")
                busy = false
            }
        },
        modifier = Modifier.padding(top = 6.dp),
    ) { Icon(Icons.Default.CleaningServices, null); Spacer(Modifier.width(6.dp)); Text("Clear reading cache") }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
}

/**
 * Explains what can add works to AO3 reading history and shows every time MoonReader did,
 * so entries can be traced (anything not listed here came from somewhere else).
 */
@Composable
private fun AO3HistorySection(s: AppSettings, onAllowDownloads: (Boolean) -> Unit) {
    val c = appContainer()
    val visits by c.historyLog.visits.collectAsStateWithLifecycle()
    val works by remember { c.dao.localStates() }.collectAsStateWithLifecycle(emptyList()) // keeps titles fresh
    var titles by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(visits, works) { titles = c.dao.allWorks().associate { it.id to it.title } }
    val fmt = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT) }

    Text(
        "AO3 adds a work to your history when its page is opened while you're logged in. MoonReader only does that " +
            "when you open a work yourself – if you're offline at the time, as soon as you're back online. " +
            "Update checks, downloads and Firefox sync use pages AO3 doesn't record, " +
            "or load works logged out, and they're blocked from ever doing otherwise.",
        style = MaterialTheme.typography.bodySmall,
    )
    SwitchRow(
        "Also download logged-in-only works added elsewhere",
        s.allowLoggedInDownloads,
        "Works only visible to AO3 users have to be downloaded while logged in, which adds them to your history. " +
            "Ones you add to the to-read list from their own page always download (you've opened them already). " +
            "This switch is for ones added from listings or Firefox.",
        onAllowDownloads,
    )
    val bg = visits.count { it.background }
    Row(
        Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Works MoonReader opened while logged in (${visits.size})")
            Text(
                if (visits.isEmpty()) "None recorded yet" else "Last: ${fmt.format(Date(visits.first().at))}" + if (bg > 0) " · $bg in the background" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
    if (expanded) {
        Text(
            "If your AO3 history has entries at times not listed here, they didn't come from MoonReader – for example another app " +
                "that's logged in to your account (Archive Reader can auto-check for updates), or a browser.",
            style = MaterialTheme.typography.bodySmall,
        )
        visits.take(50).forEach { v ->
            Text(
                "${fmt.format(Date(v.at))} · ${titles[v.workId] ?: "Work ${v.workId}"}" + if (v.background) " (in the background)" else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
        if (visits.isNotEmpty()) TextButton(onClick = { c.historyLog.clear() }) { Text("Clear list") }
    }
}

/** Connect / status UI for syncing with the MoonReader Firefox extension through a GitHub Gist. */
@Composable
private fun FirefoxSyncSection(s: AppSettings) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val actions = LocalAppActions.current
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    if (!s.syncEnabled) {
        Text(
            "Use the MoonReader Firefox extension on your computer to add works to your to-read list and queue, " +
                "move to the next work in your queue, and see your reading progress on AO3. They sync through " +
                "two private files (\"secret gists\") on your GitHub account, so they don't need to be on the same network.",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { uri.openUri("https://github.com/settings/personal-access-tokens/new") }) {
            Text("Create a GitHub token (needs only \"Gists: read and write\")")
        }
        OutlinedTextField(
            token, { token = it }, label = { Text("GitHub token") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        FilledTonalButton(
            enabled = !busy && token.isNotBlank(),
            onClick = {
                scope.launch {
                    busy = true
                    runCatching { c.gistSync.connect(token) }
                        .onSuccess { actions.showMessage("Connected as $it"); token = "" }
                        .onFailure { actions.showMessage(it.message ?: "Couldn't connect") }
                    busy = false
                }
            },
            modifier = Modifier.padding(top = 6.dp),
        ) { Icon(Icons.Default.Sync, null); Spacer(Modifier.width(6.dp)); Text("Connect") }
    } else {
        Text("Connected to GitHub as ${s.syncLogin}", style = MaterialTheme.typography.bodyMedium)
        val last = if (s.syncLastAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(Date(s.syncLastAt)) else "never"
        Text("Last synced: $last · syncs every 15 minutes and after changes", style = MaterialTheme.typography.bodySmall)
        if (s.syncLastError.isNotBlank()) Text(s.syncLastError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            FilledTonalButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    runCatching { c.gistSync.sync() }
                        .onSuccess { n -> actions.showMessage(if (n > 0) "Synced – applied $n change(s) from Firefox" else "Synced") }
                        .onFailure { actions.showMessage(it.message ?: "Sync failed") }
                    busy = false
                }
            }) { Icon(Icons.Default.Sync, null); Spacer(Modifier.width(6.dp)); Text("Sync now") }
            OutlinedButton(onClick = { scope.launch { c.gistSync.disconnect(); actions.showMessage("Disconnected") } }) { Text("Disconnect") }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
}

@Composable
private fun ImportResultDialog(r: com.moonreader.app.data.importer.ImportResult, onDownloadAll: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import complete") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${"%,d".format(r.works)} works")
                Text("${"%,d".format(r.chaptersRead)} chapters marked as read")
                Text("${"%,d".format(r.positions)} reading positions")
                Text("${r.toRead} added to your to-read list")
                Text("${r.history} recent works in history")
                Text("${r.searches} saved searches")
                if (r.blockedTags > 0) Text("${r.blockedTags} blocked tags")
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                r.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(
                    "Download all ${"%,d".format(r.toReadIds.size)} to-read works for offline reading now? " +
                        "It runs in the background, spaced out to be gentle on AO3, so a big list can take a few hours. " +
                        "You can also do this later from the to-read list.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDownloadAll) { Text("Download all") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

@Composable
private fun NavRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null)
        Spacer(Modifier.width(14.dp))
        Text(label, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
fun ReaderSettingsScreen(nav: NavController) {
    val c = appContainer()
    val s by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    Scaffold(topBar = { MoonTopBar("Reader settings", onBack = { nav.popBackStack() }) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            ReaderSettingsContent(s.reader) { t -> scope.launch { c.settings.update { it.copy(reader = t(it.reader)) } } }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
fun BlockedTagsScreen(nav: NavController) {
    val c = appContainer()
    val tags by remember { c.dao.blockedTagsFlow() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    Scaffold(topBar = { MoonTopBar("Blocked tags", onBack = { nav.popBackStack() }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text(
                "Works with any of these tags are hidden everywhere and excluded from searches. Use the exact tag name.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
            )
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                TagField(input, { input = it }, "Tag to block", modifier = Modifier.weight(1f), multiple = false)
                IconButton(onClick = {
                    val t = input.trim()
                    if (t.isNotEmpty()) scope.launch { c.dao.addBlocked(BlockedTagEntity(t)) }
                    input = ""
                }) { Icon(Icons.Default.Add, "Add") }
            }
            LazyColumn {
                items(tags, key = { it }) { t ->
                    ListItem(
                        headlineContent = { Text(t) },
                        trailingContent = { IconButton(onClick = { scope.launch { c.dao.removeBlocked(t) } }) { Icon(Icons.Default.Delete, "Unblock") } },
                    )
                }
            }
        }
    }
}
