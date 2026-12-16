package com.moonreader.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.db.SavedSearchEntity
import com.moonreader.app.data.model.Page
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.model.WorkSummary
import com.moonreader.app.data.model.splitTags
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val searchJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

// ------------------------------------------------------------------ remote paged list VM

data class PagedState(
    val loading: Boolean = true,
    val error: String? = null,
    val page: Int = 1,
    val totalPages: Int = 1,
    val works: List<WorkSummary> = emptyList(),
    val hidden: Int = 0,
)

/** Base VM for any AO3 listing fetched 20 works (one AO3 page) at a time. */
abstract class PagedWorksViewModel : ViewModel() {
    val state = MutableStateFlow(PagedState())
    protected abstract suspend fun fetch(page: Int): Page<WorkSummary>

    fun load(page: Int = state.value.page) {
        viewModelScope.launch {
            state.update { it.copy(loading = true, error = null, page = page) }
            try {
                val p = fetch(page)
                state.value = PagedState(false, null, p.page, p.totalPages, p.items, p.hidden)
            } catch (e: Exception) {
                state.update { it.copy(loading = false, error = e.message ?: "Something went wrong") }
            }
        }
    }
}

@Composable
fun RemoteWorkList(
    vm: PagedWorksViewModel,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "No works found.",
    contentPadding: PaddingValues = PaddingValues(0.dp),
    header: (@Composable () -> Unit)? = null,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    WorkListBody(
        works = s.works, page = s.page, totalPages = s.totalPages, onPage = { vm.load(it) }, onOpen = onOpen,
        modifier = modifier, hidden = s.hidden, loading = s.loading, error = s.error, onRetry = { vm.load() },
        emptyText = emptyText, contentPadding = contentPadding, header = header,
    )
}

// ------------------------------------------------------------------ search screen

class SearchViewModel(private val c: AppContainer) : ViewModel() {
    val keywordFilter = MutableStateFlow(WorkFilter(sortColumn = "_score"))
    val tagFilter = MutableStateFlow(WorkFilter())
    val tag = MutableStateFlow("")
    val saved = c.dao.savedSearches()

    fun save(name: String, mode: String) = viewModelScope.launch {
        val filter = if (mode == "tag") tagFilter.value else keywordFilter.value
        c.dao.upsertSavedSearch(
            SavedSearchEntity(name = name, mode = mode, tag = if (mode == "tag") tag.value else "", filterJson = searchJson.encodeToString(filter), createdAt = System.currentTimeMillis())
        )
    }

    fun delete(id: Long) = viewModelScope.launch { c.dao.deleteSavedSearch(id) }
}

fun savedSearchRoute(s: SavedSearchEntity): String {
    val f = runCatching { searchJson.decodeFromString<WorkFilter>(s.filterJson) }.getOrDefault(WorkFilter())
    return Routes.results(s.mode, s.tag, f, s.name)
}

@Composable
fun SearchScreen(nav: NavController) {
    val c = appContainer()
    val vm: SearchViewModel = viewModel { SearchViewModel(c) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val kf by vm.keywordFilter.collectAsStateWithLifecycle()
    val tf by vm.tagFilter.collectAsStateWithLifecycle()
    val tag by vm.tag.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle(emptyList())
    var showSave by remember { mutableStateOf(false) }
    val actions = LocalAppActions.current

    fun run() {
        if (tab == 1) nav.navigate(Routes.results("keyword", "", kf, kf.query.ifBlank { "Search results" }))
        else if (tag.isBlank()) actions.showMessage("Enter a tag first")
        else nav.navigate(Routes.results("tag", tag.trim(), tf, tag.trim()))
    }

    Scaffold(
        topBar = { MoonTopBar("Search") },
        bottomBar = {
            if (tab != 2) {
                Surface(tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { showSave = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Save, null); Spacer(Modifier.width(6.dp)); Text("Save search")
                        }
                        Button(onClick = { run() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Search, null); Spacer(Modifier.width(6.dp)); Text("Search")
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Tag") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Keyword") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Saved") })
            }
            when (tab) {
                1 -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    OutlinedTextField(
                        value = kf.query, onValueChange = { q -> vm.keywordFilter.update { it.copy(query = q) } },
                        label = { Text("Keywords") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    FilterForm(kf, FilterKind.KEYWORD) { vm.keywordFilter.value = it }
                    Spacer(Modifier.height(24.dp))
                }
                0 -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    TagField(
                        value = tag, onValueChange = { vm.tag.value = it },
                        label = "Tag (fandom, character, relationship…)", multiple = false,
                        supportingText = "Pick a suggestion so AO3 finds the exact tag",
                    )
                    Spacer(Modifier.height(8.dp))
                    FilterForm(tf, FilterKind.TAG) { vm.tagFilter.value = it }
                    Spacer(Modifier.height(24.dp))
                }
                else -> SavedSearchList(saved, onOpen = { nav.navigate(savedSearchRoute(it)) }, onDelete = { vm.delete(it.id) })
            }
        }
    }

    if (showSave) {
        val mode = if (tab == 0) "tag" else "keyword"
        val fandom = if (mode == "tag") tag.trim() else splitTags(kf.fandoms).firstOrNull().orEmpty()
        SaveSearchDialog(
            fandomSuggestion = fandom,
            onDismiss = { showSave = false },
            onSave = { name -> showSave = false; vm.save(name, mode); actions.showMessage("Saved \"$name\"") },
        )
    }
}

@Composable
fun SavedSearchList(saved: List<SavedSearchEntity>, onOpen: (SavedSearchEntity) -> Unit, onDelete: (SavedSearchEntity) -> Unit) {
    if (saved.isEmpty()) {
        MessageBox("No saved searches yet. Set up a search and tap \"Save search\".")
        return
    }
    LazyColumn {
        items(saved, key = { it.id }) { s ->
            ListItem(
                headlineContent = { Text(s.name) },
                supportingContent = { Text(if (s.mode == "tag") "Tag: ${s.tag}" else "Keyword search") },
                leadingContent = { Icon(if (s.mode == "tag") Icons.Default.Sell else Icons.Default.Search, null) },
                trailingContent = { IconButton(onClick = { onDelete(s) }) { Icon(Icons.Default.Delete, "Delete") } },
                modifier = Modifier.clickable { onOpen(s) },
            )
        }
    }
}

@Composable
fun SaveSearchDialog(fandomSuggestion: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var useFandom by remember { mutableStateOf(fandomSuggestion.isNotBlank()) }
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save search") },
        text = {
            Column {
                if (fandomSuggestion.isNotBlank()) {
                    Row(Modifier.fillMaxWidth().clickable { useFandom = true }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(selected = useFandom, onClick = { useFandom = true })
                        Text("Under the fandom tag: $fandomSuggestion")
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { useFandom = false }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(selected = !useFandom, onClick = { useFandom = false })
                    Text("Custom name")
                }
                if (!useFandom) {
                    OutlinedTextField(custom, { custom = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            val name = if (useFandom) fandomSuggestion else custom.trim()
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ results

class ResultsViewModel(
    private val c: AppContainer,
    val mode: String,
    val tag: String,
    val filter: WorkFilter,
) : PagedWorksViewModel() {
    init { load(1) }
    override suspend fun fetch(page: Int) = c.library.search(mode, tag, filter, page)
}

@Composable
fun ResultsScreen(nav: NavController, mode: String, tag: String, filter: WorkFilter, title: String) {
    val c = appContainer()
    val vm: ResultsViewModel = viewModel { ResultsViewModel(c, mode, tag, filter) }
    val scope = rememberCoroutineScope()
    val actions = LocalAppActions.current
    var showSave by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            MoonTopBar(
                title.ifBlank { if (mode == "tag") tag else "Results" },
                onBack = { nav.popBackStack() },
                subtitle = if (mode == "tag") "Works tagged" else "Keyword search",
                actions = { IconButton(onClick = { showSave = true }) { Icon(Icons.Default.Save, "Save search") } },
            )
        },
    ) { pad ->
        RemoteWorkList(vm, onOpen = { nav.navigate(Routes.work(it)) }, contentPadding = pad)
    }
    if (showSave) {
        SaveSearchDialog(
            fandomSuggestion = if (mode == "tag") tag else splitTags(filter.fandoms).firstOrNull().orEmpty(),
            onDismiss = { showSave = false },
            onSave = { name ->
                showSave = false
                scope.launch {
                    c.dao.upsertSavedSearch(SavedSearchEntity(name = name, mode = mode, tag = tag, filterJson = searchJson.encodeToString(filter), createdAt = System.currentTimeMillis()))
                    actions.showMessage("Saved \"$name\"")
                }
            },
        )
    }
}

// ------------------------------------------------------------------ saved searches (settings)

@Composable
fun SavedSearchesScreen(nav: NavController) {
    val c = appContainer()
    val saved by remember { c.dao.savedSearches() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf<SavedSearchEntity?>(null) }
    Scaffold(topBar = { MoonTopBar("Saved searches", onBack = { nav.popBackStack() }) }) { pad ->
        Box(Modifier.padding(pad)) {
            if (saved.isEmpty()) MessageBox("No saved searches yet.")
            else LazyColumn {
                items(saved, key = { it.id }) { s ->
                    ListItem(
                        headlineContent = { Text(s.name) },
                        supportingContent = { Text(if (s.mode == "tag") "Tag: ${s.tag}" else "Keyword search") },
                        trailingContent = {
                            Row {
                                IconButton(onClick = { renaming = s }) { Icon(Icons.Default.Edit, "Rename") }
                                IconButton(onClick = { scope.launch { c.dao.deleteSavedSearch(s.id) } }) { Icon(Icons.Default.Delete, "Delete") }
                            }
                        },
                        modifier = Modifier.clickable { nav.navigate(savedSearchRoute(s)) },
                    )
                }
            }
        }
    }
    renaming?.let { s ->
        var name by remember(s.id) { mutableStateOf(s.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename search") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    renaming = null
                    scope.launch { c.dao.upsertSavedSearch(s.copy(name = name.trim())) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}
