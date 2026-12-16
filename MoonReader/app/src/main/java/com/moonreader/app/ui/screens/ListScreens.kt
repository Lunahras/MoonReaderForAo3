package com.moonreader.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.db.WorkEntity
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.net.ContentFilter
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.text.DateFormat
import java.util.Date

// ------------------------------------------------------------------ updates

class UpdatesViewModel(private val c: AppContainer) : ViewModel() {
    val works = c.dao.subscribedWorks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** New works found in subscribed series / from subscribed creators, newest first. */
    val arrivals = c.library.follows.arrivals
        .map { list -> list.mapNotNull { a -> c.dao.work(a.workId)?.let { a to it.toSummary() } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val follows = c.library.follows
    val refreshing = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    init { refresh(force = false) } // skipped if a check ran in the last 30 minutes
    val summary = c.updates.summary

    /** Checks subscribed works for new chapters ([force] = refresh button: everything, unless set otherwise). */
    fun refresh(force: Boolean = true) = viewModelScope.launch {
        if (!c.ao3.isLoggedIn) return@launch
        refreshing.value = true
        error.value = null
        try { c.updates.check(force, trigger = if (force) "refresh button" else "Updates opened") } catch (e: Exception) { error.value = e.message }
        refreshing.value = false
    }
}

@Composable
fun UpdatesScreen(nav: NavController) {
    val c = appContainer()
    val vm: UpdatesViewModel = viewModel { UpdatesViewModel(c) }
    val user by c.session.username.collectAsStateWithLifecycle()
    val works by vm.works.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val arrivals by vm.arrivals.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val newMarks by c.library.newMarks.marks.collectAsStateWithLifecycle()
    val local by remember { c.library.localStates() }.collectAsStateWithLifecycle(emptyMap())
    var showAllArrivals by rememberSaveable { mutableStateOf(false) }

    Scaffold(topBar = {
        MoonTopBar("Updates", actions = { IconButton(onClick = { vm.refresh() }, enabled = !refreshing) { Icon(Icons.Default.Refresh, "Check now") } })
    }) { pad ->
        if (user == null) {
            Box(Modifier.padding(pad)) { LoginRequired("subscriptions") { nav.navigate(Routes.LOGIN) } }
        } else {
            LocalPagedWorkList(
                works = works.map { it.toSummary() },
                onOpen = { nav.navigate(Routes.work(it)) },
                contentPadding = pad,
                emptyText = if (refreshing) "Checking your subscriptions…" else "You're not subscribed to any works yet.",
                header = {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        if (refreshing) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Checking your subscriptions for new chapters and works…", style = MaterialTheme.typography.bodySmall)
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (summary.at > 0) CheckSummaryCard(summary, newCount = newMarks.size) { c.library.newMarks.clearAll() }
                    }
                    // ---- new works in subscribed series and from subscribed creators
                    if (arrivals.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "New in your series & from creators",
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.follows.clearArrivals() }) { Text("Clear") }
                        }
                        val shown = if (showAllArrivals) arrivals else arrivals.take(5)
                        shown.forEach { (a, w) ->
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    (if (a.kind == "series") "New in " else "New from ") + a.source,
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.weight(1f).clickable {
                                        if (a.kind == "series") a.sourceId.toLongOrNull()?.let { nav.navigate(Routes.series(it)) }
                                        else nav.navigate(Routes.author(a.sourceId))
                                    },
                                )
                                IconButton(onClick = { vm.follows.dismissArrival(a.workId) }) { Icon(Icons.Default.Close, "Dismiss") }
                            }
                            WorkCard(w, local[w.id], onClick = { nav.navigate(Routes.work(w.id)) })
                        }
                        if (arrivals.size > 5) {
                            TextButton(onClick = { showAllArrivals = !showAllArrivals }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text(if (showAllArrivals) "Show fewer" else "Show all ${arrivals.size}")
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        Text(
                            "Subscribed works", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                },
            )
        }
    }
}

// ------------------------------------------------------------------ bookmarks

class BookmarksViewModel(private val c: AppContainer) : PagedWorksViewModel() {
    var filter = WorkFilter(sortColumn = "created_at")
    init { if (c.ao3.isLoggedIn) load(1) }
    override suspend fun fetch(page: Int) = c.library.bookmarks(filter, page)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(nav: NavController) {
    val c = appContainer()
    val vm: BookmarksViewModel = viewModel { BookmarksViewModel(c) }
    val user by c.session.username.collectAsStateWithLifecycle()
    var showFilters by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(vm.filter) }

    Scaffold(topBar = {
        MoonTopBar("Bookmarks", actions = {
            IconButton(onClick = { draft = vm.filter; showFilters = true }, enabled = user != null) { Icon(Icons.Default.FilterList, "Filters") }
        })
    }) { pad ->
        if (user == null) Box(Modifier.padding(pad)) { LoginRequired("bookmarks") { nav.navigate(Routes.LOGIN) } }
        else RemoteWorkList(vm, onOpen = { nav.navigate(Routes.work(it)) }, contentPadding = pad, emptyText = "No bookmarks match.")
    }
    if (showFilters) {
        FilterSheet(draft, FilterKind.BOOKMARKS, onChange = { draft = it }, onDismiss = { showFilters = false }, onApply = {
            showFilters = false
            vm.filter = draft
            vm.load(1)
        }, onReset = { draft = WorkFilter(sortColumn = "created_at") })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterSheet(
    filter: WorkFilter, kind: FilterKind,
    onChange: (WorkFilter) -> Unit, onDismiss: () -> Unit, onApply: () -> Unit, onReset: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Filters", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onReset) { Text("Reset") }
                Button(onClick = onApply) { Text("Apply") }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                FilterForm(filter, kind, onChange)
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}

// ------------------------------------------------------------------ history

class Ao3HistoryViewModel(private val c: AppContainer) : PagedWorksViewModel() {
    init { if (c.ao3.isLoggedIn) load(1) }
    override suspend fun fetch(page: Int) = c.library.ao3History(page)
}

@Composable
fun HistoryScreen(nav: NavController) {
    val c = appContainer()
    val vm: Ao3HistoryViewModel = viewModel { Ao3HistoryViewModel(c) }
    val user by c.session.username.collectAsStateWithLifecycle()
    val local by remember { c.dao.historyWorks() }.collectAsStateWithLifecycle(emptyList())
    var tab by rememberSaveable { mutableIntStateOf(if (user == null) 1 else 0) }

    Scaffold(topBar = { MoonTopBar("History") }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("AO3 history") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("In app (last 100)") })
            }
            if (tab == 0) {
                if (user == null) LoginRequired("AO3 reading history") { nav.navigate(Routes.LOGIN) }
                else RemoteWorkList(vm, onOpen = { nav.navigate(Routes.work(it)) }, emptyText = "Your AO3 history is empty (or turned off in your AO3 preferences).")
            } else {
                LocalPagedWorkList(local.map { it.toSummary() }, onOpen = { nav.navigate(Routes.work(it)) }, emptyText = "Works you open will appear here.")
            }
        }
    }
}

// ------------------------------------------------------------------ to-read list

class ToReadViewModel(c: AppContainer) : ViewModel() {
    val filter = MutableStateFlow(WorkFilter(sortColumn = "added"))
    val works = combine(c.dao.toReadWorks(), filter, c.settings.flow, c.dao.blockedTagsFlow()) { list, f, s, blocked ->
        ContentFilter.applyLocal(list.map(WorkEntity::toSummary), f, s, blocked.map { it.lowercase() }.toSet())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val total = c.dao.toReadWorks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}

@Composable
fun ToReadScreen(nav: NavController) {
    val c = appContainer()
    val vm: ToReadViewModel = viewModel { ToReadViewModel(c) }
    val works by vm.works.collectAsStateWithLifecycle()
    val all by vm.total.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    var showFilters by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(filter) }
    val downloaded = all.count { it.downloaded }
    var confirmDownload by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val actions = LocalAppActions.current
    if (confirmDownload) {
        val missing = all.filter { !it.downloaded }
        AlertDialog(
            onDismissRequest = { confirmDownload = false },
            title = { Text("Download all?") },
            text = { Text("Download the ${missing.size} works that aren't offline yet? This runs in the background and is spaced out to be gentle on AO3.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDownload = false
                    missing.forEach { com.moonreader.app.work.Scheduler.download(context, it.id, userInitiated = true) }
                    actions.showMessage("Downloading ${missing.size} works in the background")
                }) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { confirmDownload = false }) { Text("Cancel") } },
        )
    }

    Scaffold(topBar = {
        MoonTopBar("To-read list", subtitle = "${all.size} works · $downloaded available offline", actions = {
            if (downloaded < all.size) {
                IconButton(onClick = { confirmDownload = true }) { Icon(Icons.Default.DownloadForOffline, "Download all") }
            }
            IconButton(onClick = { draft = filter; showFilters = true }) { Icon(Icons.Default.FilterList, "Filters") }
        })
    }) { pad ->
        LocalPagedWorkList(
            works, onOpen = { nav.navigate(Routes.work(it)) }, contentPadding = pad,
            emptyText = if (all.isEmpty()) "Add works with the ⋮ menu on any listing. They'll be downloaded for offline reading." else "No works match your filters.",
        )
    }
    if (showFilters) {
        FilterSheet(draft, FilterKind.LOCAL, onChange = { draft = it }, onDismiss = { showFilters = false }, onApply = {
            showFilters = false
            vm.filter.value = draft
        }, onReset = { draft = WorkFilter(sortColumn = "added") })
    }
}

// ------------------------------------------------------------------ queue

@Composable
fun QueueScreen(nav: NavController) {
    val c = appContainer()
    val works by remember { c.dao.queueWorks() }.collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(works) }
    LaunchedEffect(works) { list = works }

    val lazyState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(lazyState) { from, to ->
        list = list.toMutableList().apply { add(to.index, removeAt(from.index)) }
    }

    Scaffold(
        topBar = { MoonTopBar("Queue", subtitle = "${list.size} / ${settings.queueLimit.coerceAtMost(50)} works") },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { list.firstOrNull()?.let { nav.navigate(Routes.work(it.id)) } },
                    enabled = list.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp).height(56.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Start queue", style = MaterialTheme.typography.titleMedium)
                }
            }
        },
    ) { pad ->
        if (list.isEmpty()) {
            Box(Modifier.padding(pad)) { MessageBox("Your queue is empty. Add works with the ⋮ menu on any listing or from a work's page.") }
        } else {
            LazyColumn(state = lazyState, contentPadding = pad, modifier = Modifier.fillMaxSize()) {
                items(list, key = { it.id }) { w ->
                    ReorderableItem(reorderState, key = w.id) { isDragging ->
                        val elevation = if (isDragging) 8.dp else 1.dp
                        ElevatedCard(
                            elevation = CardDefaults.elevatedCardElevation(defaultElevation = elevation),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clickable { nav.navigate(Routes.work(w.id)) },
                        ) {
                            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                    Text(w.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text("by " + w.authors.joinToString(", ") { it.name }, style = MaterialTheme.typography.bodySmall)
                                    if (w.summary.isNotBlank()) {
                                        Text(w.summary, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                                    }
                                }
                                IconButton(onClick = { scope.launch { c.library.removeFromQueue(w.id) } }) { Icon(Icons.Default.Close, "Remove from queue") }
                                Icon(
                                    Icons.Default.DragHandle, "Drag to reorder",
                                    modifier = Modifier.draggableHandle(onDragStopped = {
                                        scope.launch { c.library.reorderQueue(list.map { it.id }) }
                                    }).padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What the last update check did, so you can tell whether checks are running and what they found. */
@Composable
private fun CheckSummaryCard(s: com.moonreader.app.work.UpdateChecker.Summary, newCount: Int, onClearNew: () -> Unit) {
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val now = System.currentTimeMillis()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Last check: ${fmt.format(Date(s.at))} · ${s.trigger}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            if (s.stopped.isNotBlank()) {
                Text("Stopped early: ${s.stopped}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Text(
                "Works: ${s.worksChecked} of ${s.worksTotal} checked · ${s.worksUpdated} with new chapters",
                style = MaterialTheme.typography.bodySmall,
            )
            if (s.seriesTotal + s.creatorsTotal > 0) {
                Text(
                    "Series: ${s.seriesChecked} of ${s.seriesTotal} · Creators: ${s.creatorsChecked} of ${s.creatorsTotal} · ${s.newWorks} new works",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                "Not checked this time = not due yet (quieter works are checked less often).",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // is Android actually running the 2-hourly background check?
            val sinceScheduled = now - s.lastScheduledAt
            Text(
                if (s.lastScheduledAt == 0L) "No scheduled background check has run yet."
                else "Last scheduled background check: ${fmt.format(Date(s.lastScheduledAt))}",
                style = MaterialTheme.typography.labelSmall,
                color = if (s.lastScheduledAt != 0L && sinceScheduled > 6 * 60 * 60 * 1000L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (s.lastScheduledAt != 0L && sinceScheduled > 6 * 60 * 60 * 1000L) {
                Text(
                    "That's over 6 hours ago, though it should run every 2 hours. Android may be holding it back: " +
                        "set MoonReader's battery use to Unrestricted (Android Settings → Apps → MoonReader → Battery).",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                )
            }
            if (newCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$newCount marked New until you open them", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearNew) { Text("Mark all seen") }
                }
            }
        }
    }
}
