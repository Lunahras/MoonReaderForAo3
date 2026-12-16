package com.moonreader.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.moonreader.app.data.model.Page
import com.moonreader.app.data.model.SeriesDetail
import com.moonreader.app.data.model.SeriesSummary
import com.moonreader.app.data.model.UserProfile
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.net.BookmarkForm
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// ------------------------------------------------------------------ series

class SeriesViewModel(private val c: AppContainer, val seriesId: Long) : ViewModel() {
    val detail = MutableStateFlow<SeriesDetail?>(null)
    val loading = MutableStateFlow(true)
    val error = MutableStateFlow<String?>(null)
    val bookmarkForm = MutableStateFlow<BookmarkForm?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    init { load(1) }

    fun load(page: Int) = viewModelScope.launch {
        loading.value = true
        try { detail.value = c.library.series(seriesId, page); error.value = null } catch (e: Exception) { error.value = e.message }
        loading.value = false
    }

    fun toggleSubscribe() = viewModelScope.launch {
        try {
            val now = c.ao3.toggleSubscription("/series/$seriesId")
            detail.value = detail.value?.copy(subscribed = now)
            messages.emit(if (now) "Subscribed to series" else "Unsubscribed from series")
        } catch (e: Exception) { messages.emit(e.message ?: "Failed") }
    }

    fun openBookmark() = viewModelScope.launch {
        try { bookmarkForm.value = c.ao3.loadBookmarkForm("/series/$seriesId") } catch (e: Exception) { messages.emit(e.message ?: "Failed") }
    }

    fun saveBookmark(notes: String, tags: String, priv: Boolean, rec: Boolean) {
        val f = bookmarkForm.value ?: return
        bookmarkForm.value = null
        viewModelScope.launch {
            messages.emit(runCatching { c.ao3.saveBookmark(f, notes, tags, priv, rec) }.getOrElse { it.message ?: "Failed" })
            detail.value = detail.value?.copy(bookmarked = true)
        }
    }
}

@Composable
fun SeriesScreen(nav: NavController, seriesId: Long) {
    val c = appContainer()
    val vm: SeriesViewModel = viewModel { SeriesViewModel(c, seriesId) }
    val actions = LocalAppActions.current
    val detail by vm.detail.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val bookmarkForm by vm.bookmarkForm.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.messages.collect { actions.showMessage(it) } }

    val d = detail
    Scaffold(topBar = { MoonTopBar(d?.title ?: "Series", onBack = { nav.popBackStack() }, subtitle = "Series") }) { pad ->
        if (d == null) {
            if (loading) LoadingBox(Modifier.padding(pad)) else Box(Modifier.padding(pad)) { MessageBox(error ?: "Couldn't load series", "Retry") { vm.load(1) } }
        } else {
            WorkListBody(
                works = d.works.items, page = d.works.page, totalPages = d.works.totalPages, onPage = { vm.load(it) },
                onOpen = { nav.navigate(Routes.work(it)) }, hidden = d.works.hidden, loading = loading, error = error,
                contentPadding = pad,
                header = {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(d.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("by")
                            d.authors.forEach { a ->
                                Text(a.name, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable(enabled = a.username.isNotEmpty()) { nav.navigate(Routes.author(a.username)) })
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { vm.toggleSubscribe() }) {
                                Icon(if (d.subscribed) Icons.Default.NotificationsOff else Icons.Default.NotificationsActive, null)
                                Spacer(Modifier.width(6.dp)); Text(if (d.subscribed) "Unsubscribe" else "Subscribe")
                            }
                            FilledTonalButton(onClick = { vm.openBookmark() }) {
                                Icon(if (d.bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, null)
                                Spacer(Modifier.width(6.dp)); Text(if (d.bookmarked) "Edit bookmark" else "Bookmark")
                            }
                        }
                        if (d.description.isNotBlank()) { SectionLabel("Description"); Text(d.description) }
                        if (d.notes.isNotBlank()) { SectionLabel("Notes"); Text(d.notes) }
                        Text(
                            listOfNotNull(
                                d.begun.takeIf { it.isNotBlank() }?.let { "Begun $it" },
                                d.updated.takeIf { it.isNotBlank() }?.let { "Updated $it" },
                                "${"%,d".format(d.words)} words", "${d.worksCount} works",
                                d.complete.takeIf { it.isNotBlank() }?.let { "Complete: $it" },
                                "${d.bookmarks} bookmarks",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        HorizontalDivider()
                    }
                },
            )
        }
    }
    bookmarkForm?.let { f -> BookmarkDialog(f, onDismiss = { vm.bookmarkForm.value = null }) { n, t, p, r -> vm.saveBookmark(n, t, p, r) } }
}

// ------------------------------------------------------------------ author

class AuthorWorksViewModel(private val c: AppContainer, private val user: String) : PagedWorksViewModel() {
    init { load(1) }
    override suspend fun fetch(page: Int) = c.library.authorWorks(user, page)
}

class UserBookmarksViewModel(private val c: AppContainer, private val user: String) : PagedWorksViewModel() {
    var filter = WorkFilter(sortColumn = "created_at")
    init { load(1) }
    override suspend fun fetch(page: Int) = c.library.userBookmarks(user, filter, page)
}

/** Series list and profile are only fetched when their tab is opened. */
class AuthorSeriesViewModel(private val c: AppContainer, val user: String) : ViewModel() {
    val series = MutableStateFlow<Page<SeriesSummary>?>(null)
    val error = MutableStateFlow<String?>(null)
    init { load(1) }
    fun load(page: Int) = viewModelScope.launch {
        error.value = null
        runCatching { series.value = c.ao3.authorSeries(user, page) }.onFailure { error.value = it.message }
    }
}

class AuthorProfileViewModel(private val c: AppContainer, val user: String) : ViewModel() {
    val profile = MutableStateFlow<UserProfile?>(null)
    val error = MutableStateFlow<String?>(null)
    init { load() }
    fun load() = viewModelScope.launch {
        error.value = null
        runCatching { profile.value = c.ao3.profile(user) }.onFailure { error.value = it.message }
    }
}

@Composable
fun AuthorScreen(nav: NavController, username: String) {
    val c = appContainer()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(topBar = { MoonTopBar(username, onBack = { nav.popBackStack() }, subtitle = "Creator") }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                listOf("Works", "Series", "Bookmarks", "Profile").forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
                }
            }
            when (tab) {
                0 -> {
                    val vm: AuthorWorksViewModel = viewModel(key = "works-$username") { AuthorWorksViewModel(c, username) }
                    RemoteWorkList(vm, onOpen = { nav.navigate(Routes.work(it)) }, emptyText = "No works.")
                }
                1 -> {
                    val vm: AuthorSeriesViewModel = viewModel(key = "series-$username") { AuthorSeriesViewModel(c, username) }
                    val series by vm.series.collectAsStateWithLifecycle()
                    val error by vm.error.collectAsStateWithLifecycle()
                    SeriesList(series, error, onOpen = { nav.navigate(Routes.series(it)) }, onPage = { vm.load(it) }, onRetry = { vm.load(1) })
                }
                2 -> UserBookmarksTab(nav, username)
                else -> {
                    val vm: AuthorProfileViewModel = viewModel(key = "profile-$username") { AuthorProfileViewModel(c, username) }
                    val profile by vm.profile.collectAsStateWithLifecycle()
                    val error by vm.error.collectAsStateWithLifecycle()
                    ProfileDetails(profile, error, onRetry = { vm.load() })
                }
            }
        }
    }
}

@Composable
private fun UserBookmarksTab(nav: NavController, username: String) {
    val c = appContainer()
    val vm: UserBookmarksViewModel = viewModel(key = "bookmarks-$username") { UserBookmarksViewModel(c, username) }
    var showFilters by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(vm.filter) }
    RemoteWorkList(
        vm, onOpen = { nav.navigate(Routes.work(it)) }, emptyText = "No public bookmarks match.",
        header = {
            TextButton(onClick = { draft = vm.filter; showFilters = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.Default.FilterList, null); Spacer(Modifier.width(6.dp)); Text("Filter bookmarks")
            }
        },
    )
    if (showFilters) {
        FilterSheet(draft, FilterKind.BOOKMARKS, onChange = { draft = it }, onDismiss = { showFilters = false }, onApply = {
            showFilters = false
            vm.filter = draft
            vm.load(1)
        }, onReset = { draft = WorkFilter(sortColumn = "created_at") })
    }
}

@Composable
private fun SeriesList(page: Page<SeriesSummary>?, error: String?, onOpen: (Long) -> Unit, onPage: (Int) -> Unit, onRetry: () -> Unit) {
    if (page == null) { if (error != null) MessageBox(error, "Retry", onRetry) else LoadingBox(); return }
    if (page.items.isEmpty()) { MessageBox("No series."); return }
    LazyColumn {
        items(page.items, key = { it.id }) { s ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clickable { onOpen(s.id) }) {
                Column(Modifier.padding(12.dp)) {
                    Text(s.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("by " + s.authors.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    if (s.fandoms.isNotEmpty()) Text(s.fandoms.joinToString(", "), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    if (s.summary.isNotBlank()) Text(s.summary, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                    Text("${"%,d".format(s.words)} words · ${s.works} works · ${s.updated}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (page.totalPages > 1) item { PagerBar(page.page, page.totalPages, onPage) }
    }
}

@Composable
fun ProfileDetails(profile: UserProfile?, error: String?, onRetry: () -> Unit = {}) {
    if (profile == null) { if (error != null) MessageBox(error, "Retry", onRetry) else LoadingBox(); return }
    LazyColumn(Modifier.padding(16.dp)) {
        item { Text(profile.heading, style = MaterialTheme.typography.headlineSmall) }
        items(profile.fields) { (k, v) ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(v)
            }
        }
        if (profile.bio.isNotBlank()) item {
            SectionLabel("Bio")
            Text(profile.bio)
        }
    }
}
