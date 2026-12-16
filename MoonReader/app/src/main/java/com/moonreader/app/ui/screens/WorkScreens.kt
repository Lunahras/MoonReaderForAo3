package com.moonreader.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.List


import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.db.ChapterEntity
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.net.BookmarkForm
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import com.moonreader.app.ui.popWorkScreens
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class WorkViewModel(private val c: AppContainer, val workId: Long) : ViewModel() {
    val work = c.dao.workFlow(workId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val chapters = c.dao.chaptersFlow(workId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val inToRead = c.dao.inToRead(workId).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val inQueue = c.dao.inQueue(workId).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val subscribed = MutableStateFlow(false)
    val bookmarked = MutableStateFlow(false)
    val bookmarkForm = MutableStateFlow<BookmarkForm?>(null)
    val busy = MutableStateFlow(false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    init {
        c.library.newMarks.clear(workId) // you've seen it now
        // read the chapter "Start/Keep reading" opens into memory now, so the reader shows it instantly
        viewModelScope.launch {
            val w = c.dao.work(workId) ?: return@launch
            val ch = c.dao.chapters(workId).getOrNull(w.lastChapterIndex) ?: return@launch
            if (ch.downloaded) c.chapterStore.load(ch.id)
        }
        refresh()
    }

    fun refresh() = viewModelScope.launch {
        loading.value = true
        try {
            val d = c.library.refreshWork(workId)
            kudosForm = d.kudosForm
            subscribeForm = d.subscribeForm
            subscribed.value = d.subscribed
            bookmarked.value = d.bookmarked
            error.value = null
        } catch (e: Exception) {
            val saved = c.dao.work(workId)
            error.value = (if (saved != null) "Offline – showing saved copy. " else "") + (e.message ?: "Couldn't load this work.")
            if (saved != null) subscribed.value = saved.subscribed
            // couldn't reach AO3: add it to your AO3 history once you're back online
            val gone = (e as? com.moonreader.app.data.net.Ao3Exception)?.code == 404
            if (saved != null && c.ao3.isLoggedIn && !gone && e !is com.moonreader.app.data.net.HistoryGuardException) {
                com.moonreader.app.work.Scheduler.historyVisit(c.context, workId)
            }
        } finally {
            c.library.addHistory(workId) // the app's own history; AO3 records its history when logged in
            c.library.newMarks.clear(workId) // a refresh on this page shouldn't re-mark what you're looking at
            loading.value = false
        }
    }

    private fun act(block: suspend () -> String) = viewModelScope.launch {
        busy.value = true
        messages.emit(try { block() } catch (e: Exception) { e.message ?: "Something went wrong" })
        busy.value = false
    }

    fun toggleToRead() = act {
        if (inToRead.value) { c.library.removeToRead(workId); "Removed from to-read list – downloaded copy deleted" }
        else { c.library.addToRead(null, workId, fromWorkPage = true); "Added to to-read list – downloading for offline reading" }
    }

    fun toggleQueue() = act {
        if (inQueue.value) { c.library.removeFromQueue(workId); "Removed from queue" }
        else if (c.library.addToQueue(null, workId)) "Added to queue"
        else "Queue is full (limit ${c.settings.current().queueLimit}) – change it in settings"
    }

    // forms from the page loaded when this screen opened: each button then needs one request, not two
    private var kudosForm: com.moonreader.app.data.model.FormData? = null
    private var subscribeForm: com.moonreader.app.data.model.FormData? = null

    fun kudos() = act { c.ao3.kudos(workId, kudosForm.also { kudosForm = null }) }

    /** Comments from the info page go on the first chapter. */
    fun comment(text: String) = act {
        val first = chapters.value.firstOrNull() ?: error("Chapters haven't loaded yet.")
        c.ao3.comment(workId, first.id, text).also { c.commentDrafts.remove(first.id) } // kept if posting fails
    }

    fun draft(): String = chapters.value.firstOrNull()?.let { c.commentDrafts.get(it.id) }.orEmpty()

    fun saveDraft(text: String) {
        val first = chapters.value.firstOrNull() ?: return
        c.commentDrafts.set(first.id, workId, first.position, text)
    }

    fun toggleSubscribe() = viewModelScope.launch {
        val before = subscribed.value
        subscribed.value = !before // show it straight away; undone below if AO3 says no
        val msg = try {
            // the form changes after each toggle, so a stored one is only good once
            val now = c.ao3.toggleSubscription("/works/$workId", subscribeForm.also { subscribeForm = null })
            subscribed.value = now
            c.dao.setSubscribed(workId, now)
            if (now) "Subscribed – new chapters will show up in Updates" else "Unsubscribed"
        } catch (e: Exception) {
            subscribed.value = before
            e.message ?: "Subscription change failed"
        }
        messages.emit(msg)
    }

    fun openBookmark() = viewModelScope.launch {
        busy.value = true
        try { bookmarkForm.value = c.ao3.loadBookmarkForm("/works/$workId") } catch (e: Exception) { messages.emit(e.message ?: "Couldn't open bookmark form") }
        busy.value = false
    }

    fun saveBookmark(notes: String, tags: String, private: Boolean, rec: Boolean) {
        val f = bookmarkForm.value ?: return
        bookmarkForm.value = null
        act { c.ao3.saveBookmark(f, notes, tags, private, rec).also { bookmarked.value = true } }
    }

    fun nextInQueue(onResult: (Long?) -> Unit) = viewModelScope.launch { onResult(c.library.nextInQueue(workId)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkInfoScreen(nav: NavController, workId: Long) {
    val c = appContainer()
    val vm: WorkViewModel = viewModel { WorkViewModel(c, workId) }
    val actions = LocalAppActions.current
    val work by vm.work.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val inToRead by vm.inToRead.collectAsStateWithLifecycle()
    val inQueue by vm.inQueue.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val subscribed by vm.subscribed.collectAsStateWithLifecycle()
    val bookmarked by vm.bookmarked.collectAsStateWithLifecycle()
    val bookmarkForm by vm.bookmarkForm.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val local by remember { c.library.localStates() }.collectAsStateWithLifecycle(emptyMap())
    var showComment by remember { mutableStateOf(false) }
    var summaryExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.messages.collect { actions.showMessage(it) } }
    val openTag: (String) -> Unit = { nav.navigate(Routes.results("tag", it, WorkFilter(), it)) }

    val w = work
    Scaffold(
        topBar = {
            MoonTopBar(w?.title ?: "Work", onBack = { nav.popBackStack() }, actions = {
                IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
            })
        },
    ) { pad ->
        when {
            w == null && loading -> LoadingBox(Modifier.padding(pad))
            w == null -> Box(Modifier.padding(pad)) { MessageBox(error ?: "Work not found.", "Retry") { vm.refresh() } }
            (!settings.showExplicit && w.rating.equals("Explicit", true)) || (!settings.showMature && w.rating.equals("Mature", true)) ->
                Box(Modifier.padding(pad)) { MessageBox("This work is rated ${w.rating}, which is turned off in your settings.") }
            else -> {
                val readCount = chapters.count { it.read }
                val allRead = chapters.isNotEmpty() && readCount >= chapters.size
                val started = w.readerOpened || readCount > 0
                val state = local[w.id]
                Column(
                    Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                    // ---- title & creators
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusIndicator(w.downloaded, statusColor(state, w.chaptersPosted), size = 16.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(w.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("by", style = MaterialTheme.typography.bodyMedium)
                        w.authors.forEach { a ->
                            Text(
                                a.name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable(enabled = a.username.isNotEmpty()) { nav.navigate(Routes.author(a.username)) },
                            )
                        }
                    }
                    Text(
                        listOf(w.fandoms.joinToString(", "), w.rating).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    // ---- summary (before the reading button)
                    if (w.summary.isNotBlank()) {
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.fillMaxWidth().clickable { summaryExpanded = !summaryExpanded }.padding(12.dp)) {
                                Text(
                                    w.summary, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = if (summaryExpanded) Int.MAX_VALUE else 10, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // ---- series, right under the summary
                    if (w.series.isNotEmpty()) {
                        w.series.forEach { s ->
                            Text(
                                "Part ${s.position} of ${s.title}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.clickable { nav.navigate(Routes.series(s.id)) },
                            )
                        }
                    }

                    // ---- next in queue + reading button
                    if (inQueue && allRead) {
                        Button(
                            onClick = {
                                vm.nextInQueue { next ->
                                    if (next == null) actions.showMessage("That was the last work in your queue 🎉")
                                    else { nav.popWorkScreens(); nav.navigate(Routes.work(next)) }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary),
                            modifier = Modifier.fillMaxWidth().height(60.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(Icons.Default.SkipNext, null, Modifier.size(28.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Next in queue", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Button(
                        onClick = { nav.navigate(Routes.reader(w.id)) },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
                    ) {
                        Icon(Icons.Default.AutoStories, null, Modifier.size(24.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (started) "Keep reading · Ch. ${w.lastChapterIndex + 1}" else "Start reading",
                            fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "$readCount of ${chapters.size.coerceAtLeast(w.chaptersPosted)} chapters read" + if (w.downloaded) " · available offline" else "",
                        style = MaterialTheme.typography.labelSmall, color = statusColor(state, w.chaptersPosted),
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )

                    // ---- compact action bar
                    Row(Modifier.fillMaxWidth()) {
                        ActionButton("Chapters", Icons.AutoMirrored.Filled.List, false) { nav.navigate(Routes.chapters(w.id)) }
                        ActionButton("Kudos", Icons.Default.FavoriteBorder, false) { vm.kudos() }
                        ActionButton("Comment", Icons.AutoMirrored.Filled.Comment, false) { showComment = true }
                        ActionButton("Subscribe", if (subscribed) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone, subscribed) { vm.toggleSubscribe() }
                        ActionButton("Bookmark", if (bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, bookmarked) { vm.openBookmark() }
                        ActionButton("To-read", if (inToRead) Icons.Default.LibraryAddCheck else Icons.Default.LibraryAdd, inToRead) { vm.toggleToRead() }
                        ActionButton("Queue", if (inQueue) Icons.Default.PlaylistAddCheck else Icons.Default.PlaylistAdd, inQueue) { vm.toggleQueue() }
                    }

                    HorizontalDivider()
                    // ---- tags, compact
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TagGroup("Warnings", w.warnings, important = true, onTag = openTag)
                        TagGroup("Categories", w.categories, onTag = openTag)
                        TagGroup("Fandoms", w.fandoms, onTag = openTag)
                        TagGroup("Relationships", w.relationships, onTag = openTag)
                        TagGroup("Characters", w.characters, onTag = openTag)
                        TagGroup("Tags", w.freeforms, onTag = openTag)
                    }

                    if (w.collections.isNotEmpty()) {
                        Text("Collections: " + w.collections.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                    }

                    Text(
                        listOfNotNull(
                            "${"%,d".format(w.words)} words",
                            "${w.chaptersPosted}/${w.chaptersTotal ?: "?"} chapters",
                            w.published.takeIf { it.isNotBlank() }?.let { "Published $it" },
                            "${w.statusLabel.ifBlank { "Updated" }} ${w.updated}",
                            "♥ ${"%,d".format(w.kudos)}",
                            "🔖 ${"%,d".format(w.bookmarks)}",
                            "${"%,d".format(w.hits)} hits",
                            "${"%,d".format(w.comments)} comments",
                            w.language.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    if (showComment) {
        CommentDialog(
            "the first chapter", onDismiss = { showComment = false },
            initial = remember { vm.draft() }, onTextChange = { vm.saveDraft(it) },
        ) { text -> showComment = false; vm.comment(text) }
    }
    bookmarkForm?.let { f ->
        BookmarkDialog(f, onDismiss = { vm.bookmarkForm.value = null }) { notes, tags, priv, rec -> vm.saveBookmark(notes, tags, priv, rec) }
    }
}

/** Icon-over-label button; seven of these share one row. */
@Composable
private fun RowScope.ActionButton(label: String, icon: ImageVector, active: Boolean, onClick: () -> Unit) {
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, fontSize = 10.sp, color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
    }
}

/**
 * Compact tag chips. Built from a clickable Text rather than Surface(onClick), because Material
 * gives clickable Surfaces a 48dp minimum height, which spreads tag lists far apart.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagGroup(label: String, tags: List<String>, important: Boolean = false, onTag: (String) -> Unit) {
    if (tags.isEmpty()) return
    val bg = if (important) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (important) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            "$label:", fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 1.dp),
        )
        tags.forEach { t ->
            Text(
                t, fontSize = 12.sp, lineHeight = 16.sp, color = fg,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(bg)
                    .clickable { onTag(t) }
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
fun CommentDialog(
    target: String,
    onDismiss: () -> Unit,
    initial: String = "",
    onTextChange: (String) -> Unit = {},
    onSend: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Comment on $target") },
        text = {
            OutlinedTextField(text, { text = it; onTextChange(it) }, minLines = 5, maxLines = 12, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Be kind to the author ♥") })
        },
        confirmButton = { TextButton(onClick = { onSend(text.trim()) }, enabled = text.isNotBlank()) { Text("Post") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun BookmarkDialog(form: BookmarkForm, onDismiss: () -> Unit, onSave: (String, String, Boolean, Boolean) -> Unit) {
    var notes by remember { mutableStateOf(form.notes) }
    var tags by remember { mutableStateOf(form.tags) }
    var priv by remember { mutableStateOf(form.isPrivate) }
    var rec by remember { mutableStateOf(form.rec) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (form.existing) "Edit bookmark" else "Bookmark") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                TagField(tags, { tags = it }, "Your tags (comma separated)")
                SwitchRow("Private bookmark", priv) { priv = it }
                SwitchRow("Rec", rec) { rec = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(notes, tags, priv, rec) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ chapter list

@Composable
fun ChapterListScreen(nav: NavController, workId: Long, fromReader: Boolean) {
    val c = appContainer()
    val chapters by remember { c.dao.chaptersFlow(workId) }.collectAsStateWithLifecycle(emptyList())
    val work by remember { c.dao.workFlow(workId) }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val actions = LocalAppActions.current

    LaunchedEffect(workId) {
        if (c.dao.chapters(workId).isEmpty()) runCatching { c.library.refreshWork(workId) }.onFailure { actions.showMessage(it.message ?: "Couldn't load chapters") }
    }

    fun open(ch: ChapterEntity) {
        if (fromReader) {
            nav.navigate(Routes.reader(workId, ch.position - 1)) { popUpTo(Routes.READER) { inclusive = true } }
        } else {
            nav.navigate(Routes.reader(workId, ch.position - 1))
        }
    }

    Scaffold(
        topBar = {
            MoonTopBar("Chapters", onBack = { nav.popBackStack() }, subtitle = work?.title, actions = {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Mark all as read") }, onClick = { menu = false; scope.launch { c.dao.setAllRead(workId, true) } })
                        DropdownMenuItem(text = { Text("Mark all as unread") }, onClick = { menu = false; scope.launch { c.dao.setAllRead(workId, false) } })
                    }
                }
            })
        },
    ) { pad ->
        if (chapters.isEmpty()) LoadingBox(Modifier.padding(pad))
        else LazyColumn(contentPadding = pad) {
            items(chapters, key = { it.id }) { ch ->
                val current = work?.lastChapterIndex == ch.position - 1
                ListItem(
                    headlineContent = { Text(ch.label, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal) },
                    supportingContent = { Text(ch.date + if (current) " · last read" else "") },
                    leadingContent = {
                        Checkbox(checked = ch.read, onCheckedChange = { r -> scope.launch { c.dao.setChapterRead(ch.id, r) } })
                    },
                    trailingContent = { if (ch.downloaded) Icon(Icons.Default.DownloadDone, "Downloaded", tint = StatusColors.Done) },
                    modifier = Modifier.clickable { open(ch) },
                )
            }
        }
    }
}
