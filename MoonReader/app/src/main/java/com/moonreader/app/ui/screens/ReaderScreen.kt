package com.moonreader.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.db.ChapterEntity
import com.moonreader.app.data.model.ChapterContent
import com.moonreader.app.data.net.Ao3Link
import com.moonreader.app.data.net.LinkParser
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.data.repo.ReaderSettings
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ChapterLoad {
    data object Loading : ChapterLoad
    data class Loaded(val content: ChapterContent) : ChapterLoad
    data class Failed(val message: String) : ChapterLoad
}

class ReaderViewModel(
    private val c: AppContainer,
    val workId: Long,
    private val startIndex: Int,
    private val startChapterId: Long,
) : ViewModel() {
    val work = c.dao.workFlow(workId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val chapters = c.dao.chaptersFlow(workId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val ready = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val loads = MutableStateFlow<Map<Long, ChapterLoad>>(emptyMap())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    var initialPage = 0
        private set

    init { start() }

    fun start() {
        viewModelScope.launch {
            error.value = null
            var list = c.dao.chapters(workId)
            // Only wait for AO3 when there's nothing usable on the phone yet. Works imported from other
            // apps (placeholder chapters with negative ids) are refreshed in the background instead.
            if (list.isEmpty() || list.all { it.id <= 0 }) {
                try {
                    c.library.refreshWork(workId)
                    list = c.dao.chapters(workId)
                } catch (e: Exception) {
                    error.value = e.message ?: "Couldn't load this work."
                    return@launch
                }
            } else if (list.any { it.id <= 0 }) {
                c.appScope.launch { runCatching { c.library.refreshWork(workId) } }
            }
            if (list.isEmpty()) {
                error.value = "This work has no chapters."
                return@launch
            }
            val w = c.dao.work(workId)
            initialPage = when {
                startChapterId > 0 -> list.indexOfFirst { it.id == startChapterId }.takeIf { it >= 0 } ?: 0
                startIndex >= 0 -> startIndex
                else -> w?.lastChapterIndex ?: 0
            }.coerceIn(0, list.lastIndex)
            // start reading the chapter from storage right away…
            chapters.first { it.isNotEmpty() }
            ensureLoaded(initialPage)
            ready.value = true
            // …and do the bookkeeping alongside, without making you wait for it
            c.appScope.launch {
                c.library.newMarks.clear(workId)
                c.dao.setReaderOpened(workId)
                c.settings.update { it.copy(lastWorkId = workId, lastReadAt = System.currentTimeMillis()) }
                c.library.addHistory(workId)
            }
        }
    }

    /** Loads a chapter (from disk if downloaded, otherwise from AO3). */
    fun ensureLoaded(index: Int, force: Boolean = false) {
        val ch = chapters.value.getOrNull(index) ?: return
        val cur = loads.value[ch.id]
        if (!force && (cur is ChapterLoad.Loaded || cur is ChapterLoad.Loading)) return
        c.chapterStore.cached(ch.id)?.let { cached -> loads.update { it + (ch.id to ChapterLoad.Loaded(cached)) }; return }
        loads.update { it + (ch.id to ChapterLoad.Loading) }
        viewModelScope.launch {
            val result: ChapterLoad = try {
                ChapterLoad.Loaded(c.library.chapterContent(workId, ch))
            } catch (e: Exception) {
                ChapterLoad.Failed(e.message ?: "Timed out")
            }
            loads.update { it + (ch.id to result) }
        }
    }

    /** Current chapter + the next one are always loaded ahead of time. */
    fun onPageSelected(index: Int) {
        ensureLoaded(index)
        ensureLoaded(index + 1)
        c.appScope.launch {
            c.dao.setLastChapter(workId, index)
            c.settings.update { it.copy(lastWorkId = workId, lastReadAt = System.currentTimeMillis()) }
            c.commentDrafts.readerAt(workId, index + 1) // drafts 3+ chapters back are dropped
        }
    }

    fun saveScroll(chapterId: Long, item: Int, offset: Int) {
        c.appScope.launch { c.dao.setScroll(chapterId, item, offset) }
    }

    fun setRead(chapterId: Long, read: Boolean) {
        c.appScope.launch { c.dao.setChapterRead(chapterId, read) }
        if (read) {
            val list = chapters.value
            list.firstOrNull { it.id == chapterId }?.let { c.commentDrafts.chapterFinished(chapterId, it.position, list.size) }
        }
    }

    fun draft(chapterId: Long) = c.commentDrafts.get(chapterId)

    fun saveDraft(chapterId: Long, text: String) {
        val ch = chapters.value.firstOrNull { it.id == chapterId } ?: return
        c.commentDrafts.set(chapterId, workId, ch.position, text)
    }

    fun kudos() = viewModelScope.launch {
        messages.emit(runCatching { c.ao3.kudos(workId) }.getOrElse { it.message ?: "Kudos failed" })
    }

    /** Comments from the reader go on the chapter being read. */
    fun comment(chapterId: Long, text: String) = viewModelScope.launch {
        messages.emit(
            runCatching { c.ao3.comment(workId, chapterId, text).also { c.commentDrafts.remove(chapterId) } }
                .getOrElse { (it.message ?: "Comment failed") + " – your comment is kept." },
        )
    }
}

@Composable
fun ReaderScreen(nav: NavController, workId: Long, startIndex: Int, startChapterId: Long) {
    val c = appContainer()
    val vm: ReaderViewModel = viewModel { ReaderViewModel(c, workId, startIndex, startChapterId) }
    val ready by vm.ready.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    if (!ready || chapters.isEmpty()) {
        Scaffold(topBar = { MoonTopBar("Opening…", onBack = { nav.popBackStack() }) }) { pad ->
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                val e = error
                if (e != null) MessageBox(e, "Retry") { vm.start() } else CircularProgressIndicator()
            }
        }
        return
    }
    ReaderContent(nav, vm, chapters)
}

@Composable
private fun FullscreenEffect(fullscreen: Boolean, keepStatusBar: Boolean) {
    val view = LocalView.current
    DisposableEffect(fullscreen, keepStatusBar) {
        val window = view.context.findActivity()?.window
        val ctrl = window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen) {
            ctrl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl?.show(WindowInsetsCompat.Type.systemBars())
            ctrl?.hide(if (keepStatusBar) WindowInsetsCompat.Type.navigationBars() else WindowInsetsCompat.Type.systemBars())
        } else {
            ctrl?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { ctrl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun KeepScreenOnEffect(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderContent(nav: NavController, vm: ReaderViewModel, chapters: List<ChapterEntity>) {
    val c = appContainer()
    val actions = LocalAppActions.current
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val rs = settings.reader
    val work by vm.work.collectAsStateWithLifecycle()
    val loads by vm.loads.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = vm.initialPage.coerceIn(0, chapters.lastIndex)) { chapters.size }
    val scope = rememberCoroutineScope()
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val listStates = remember { mutableStateMapOf<Int, LazyListState>() }
    var progress by remember { mutableFloatStateOf(0f) }
    var scrollingRaw by remember { mutableStateOf(false) }
    var showBarInFullscreen by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var showComment by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.messages.collect { actions.showMessage(it) } }
    LaunchedEffect(scrollingRaw) {
        if (scrollingRaw) showBarInFullscreen = true else { delay(1200); showBarInFullscreen = false }
    }
    LaunchedEffect(pagerState) { snapshotFlow { pagerState.currentPage }.collect { vm.onPageSelected(it) } }
    LaunchedEffect(rs.fullscreenMode) { if (rs.fullscreenMode == 0) fullscreen = false }
    FullscreenEffect(fullscreen, rs.statusBarInFullscreen)
    KeepScreenOnEffect(rs.keepScreenOn)
    val uriHandler = LocalUriHandler.current
    val readerContext = androidx.compose.ui.platform.LocalContext.current

    val current = pagerState.currentPage.coerceIn(0, chapters.lastIndex)
    val chapter = chapters[current]
    val bg = if (rs.bgColor != 0L) Color(rs.bgColor) else MaterialTheme.colorScheme.background
    val fg = if (rs.textColor != 0L) Color(rs.textColor) else MaterialTheme.colorScheme.onBackground
    val toggle: () -> Unit = { if (rs.fullscreenMode != 0) fullscreen = !fullscreen }
    fun goTo(i: Int) {
        if (i in chapters.indices) scope.launch { pagerState.animateScrollToPage(i) }
    }
    // Links to AO3 works/series open in the app, chapters of this work jump there, everything else opens in the browser.
    val onLink: (String) -> Unit = { url ->
        when (val l = LinkParser.parse(url)) {
            is Ao3Link.Chapter ->
                if (l.workId == vm.workId) goTo(chapters.indexOfFirst { it.id == l.chapterId })
                else nav.navigate(Routes.work(l.workId))
            is Ao3Link.Work -> if (l.workId != vm.workId) nav.navigate(Routes.work(l.workId))
            is Ao3Link.Series -> nav.navigate(Routes.series(l.seriesId))
            is Ao3Link.User -> nav.navigate(Routes.author(l.username))
            is Ao3Link.Tag -> nav.navigate(Routes.results("tag", l.tag, com.moonreader.app.data.model.WorkFilter(), l.tag))
            null -> runCatching { com.moonreader.app.ui.openInBrowser(readerContext, url) }.onFailure { actions.showMessage("Couldn't open link") }
        }
        Unit
    }

    Column(Modifier.fillMaxSize().background(bg)) {
        AnimatedVisibility(
            visible = !fullscreen,
            enter = slideInVertically { -it } + expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = slideOutVertically { -it } + shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            ReaderHeader(
                title = work?.title.orEmpty(),
                chapterLabel = "${chapter.label}  (${current + 1}/${chapters.size})",
                read = chapter.read,
                hasPrev = current > 0,
                hasNext = current < chapters.lastIndex,
                onBack = { nav.popBackStack() },
                onChapters = { nav.navigate(Routes.chapters(vm.workId, fromReader = true)) },
                onPrev = { goTo(current - 1) },
                onNext = { goTo(current + 1) },
                onOptions = { showOptions = true },
                onKudos = { vm.kudos() },
                onComment = { showComment = true },
                onTop = { scope.launch { listStates[current]?.animateScrollToItem(0) } },
                onBottom = {
                    scope.launch {
                        listStates[current]?.let { s -> s.animateScrollToItem((s.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
                    }
                },
                onToggleRead = { vm.setRead(chapter.id, !chapter.read) },
            )
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
                .then(if (fullscreen && rs.statusBarInFullscreen) Modifier.statusBarsPadding() else Modifier),
        ) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                key = { chapters[it].id },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val ch = chapters[page]
                ChapterPage(
                    chapter = ch,
                    index = page,
                    total = chapters.size,
                    load = loads[ch.id],
                    rs = rs,
                    fg = fg,
                    isCurrent = page == pagerState.currentPage,
                    autoMarkRead = settings.autoMarkRead,
                    onRegister = { listStates[page] = it },
                    onUnregister = { listStates.remove(page) },
                    onProgress = { p, s -> progress = p; scrollingRaw = s },
                    onSaveScroll = { i, o -> vm.saveScroll(ch.id, i, o) },
                    onMarkRead = { vm.setRead(ch.id, it) },
                    onRetry = { vm.ensureLoaded(page, force = true) },
                    onPrev = { goTo(page - 1) },
                    onNext = { goTo(page + 1) },
                    onToggleFullscreen = toggle,
                    onLink = onLink,
                )
            }
            ProgressOverlay(progress, rs.progressPosition, !fullscreen || showBarInFullscreen, MaterialTheme.colorScheme.primary)
        }
    }

    if (showOptions) {
        ModalBottomSheet(onDismissRequest = { showOptions = false }) {
            ReaderSettingsContent(rs) { t -> scope.launch { c.settings.update { it.copy(reader = t(it.reader)) } } }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (showComment) {
        CommentDialog(
            chapter.label, onDismiss = { showComment = false },
            initial = remember(chapter.id) { vm.draft(chapter.id) }, onTextChange = { vm.saveDraft(chapter.id, it) },
        ) { text ->
            showComment = false
            vm.comment(chapter.id, text)
        }
    }
}

@Composable
private fun ReaderHeader(
    title: String, chapterLabel: String, read: Boolean, hasPrev: Boolean, hasNext: Boolean,
    onBack: () -> Unit, onChapters: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit,
    onOptions: () -> Unit, onKudos: () -> Unit, onComment: () -> Unit,
    onTop: () -> Unit, onBottom: () -> Unit, onToggleRead: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to work info") }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(chapterLabel, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onChapters) { Icon(Icons.AutoMirrored.Filled.List, "Chapter list") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                HeaderIcon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous chapter", hasPrev, onPrev)
                HeaderIcon(Icons.Default.TextFields, "Reader options", true, onOptions)
                HeaderIcon(Icons.Default.Favorite, "Kudos", true, onKudos)
                HeaderIcon(Icons.AutoMirrored.Filled.Comment, "Comment on chapter", true, onComment)
                HeaderIcon(Icons.Default.VerticalAlignTop, "Top of chapter", true, onTop)
                HeaderIcon(Icons.Default.VerticalAlignBottom, "Bottom of chapter", true, onBottom)
                HeaderIcon(
                    if (read) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    if (read) "Mark chapter unread" else "Mark chapter read", true, onToggleRead,
                    tint = if (read) StatusColors.Done else null,
                )
                HeaderIcon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next chapter", hasNext, onNext)
            }
        }
    }
}

@Composable
private fun HeaderIcon(icon: ImageVector, desc: String, enabled: Boolean, onClick: () -> Unit, tint: Color? = null) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(42.dp)) {
        if (tint != null) Icon(icon, desc, tint = tint) else Icon(icon, desc)
    }
}

@Composable
private fun BoxScope.ProgressOverlay(progress: Float, position: Int, visible: Boolean, color: Color) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, label = "progressAlpha")
    val vertical = position == 2 || position == 3
    val mod = when (position) {
        1 -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp)
        2 -> Modifier.align(Alignment.CenterStart).fillMaxHeight().width(3.dp)
        3 -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(3.dp)
        else -> Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp)
    }
    Canvas(mod.alpha(alpha)) {
        drawRect(color.copy(alpha = 0.2f))
        if (vertical) drawRect(color, topLeft = Offset.Zero, size = Size(size.width, size.height * progress))
        else drawRect(color, topLeft = Offset.Zero, size = Size(size.width * progress, size.height))
    }
}

@Composable
private fun ChapterPage(
    chapter: ChapterEntity, index: Int, total: Int, load: ChapterLoad?, rs: ReaderSettings, fg: Color,
    isCurrent: Boolean, autoMarkRead: Boolean,
    onRegister: (LazyListState) -> Unit, onUnregister: () -> Unit,
    onProgress: (Float, Boolean) -> Unit, onSaveScroll: (Int, Int) -> Unit, onMarkRead: (Boolean) -> Unit,
    onRetry: () -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onToggleFullscreen: () -> Unit,
    onLink: (String) -> Unit,
) {
    val toggleFn: (Offset) -> Unit = { onToggleFullscreen() }
    val tapModifier = Modifier.pointerInput(rs.fullscreenMode) {
        detectTapGestures(
            onTap = toggleFn.takeIf { rs.fullscreenMode == 1 },
            onDoubleTap = toggleFn.takeIf { rs.fullscreenMode == 2 },
        )
    }
    when (load) {
        is ChapterLoad.Loaded -> key(chapter.id) {
            LoadedChapter(chapter, load.content, index, total, rs, fg, isCurrent, autoMarkRead, tapModifier,
                onRegister, onUnregister, onProgress, onSaveScroll, onMarkRead, onPrev, onNext, onLink)
        }
        is ChapterLoad.Failed -> Box(Modifier.fillMaxSize().then(tapModifier), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text("Couldn't load ${chapter.label}", color = fg, style = MaterialTheme.typography.titleMedium)
                Text(load.message, color = fg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                Button(onClick = onRetry) { Text("Retry") }
            }
        }
        else -> Box(Modifier.fillMaxSize().then(tapModifier), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Loading ${chapter.label}…", color = fg, modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}

@Composable
private fun ChapterNavRow(index: Int, total: Int, fg: Color, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onPrev, enabled = index > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null); Text("Previous")
        }
        Text("${index + 1} / $total", color = fg, style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = onNext, enabled = index < total - 1) {
            Text("Next"); Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun LoadedChapter(
    chapter: ChapterEntity, content: ChapterContent, index: Int, total: Int, rs: ReaderSettings, fg: Color,
    isCurrent: Boolean, autoMarkRead: Boolean, tapModifier: Modifier,
    onRegister: (LazyListState) -> Unit, onUnregister: () -> Unit,
    onProgress: (Float, Boolean) -> Unit, onSaveScroll: (Int, Int) -> Unit, onMarkRead: (Boolean) -> Unit,
    onPrev: () -> Unit, onNext: () -> Unit, onLink: (String) -> Unit,
) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    // Restores the exact position the reader left off at in this chapter.
    val listState = rememberLazyListState(chapter.scrollItem, chapter.scrollOffset)
    DisposableEffect(listState) {
        onRegister(listState)
        onDispose {
            onSaveScroll(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            onUnregister()
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .drop(1).debounce(500).collect { (i, o) -> onSaveScroll(i, o) }
    }
    val progress by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val count = info.totalItemsCount
            val first = info.visibleItemsInfo.firstOrNull()
            when {
                count == 0 || first == null -> 0f
                !listState.canScrollForward -> 1f
                else -> ((first.index + (-first.offset).toFloat() / maxOf(1, first.size)) / count).coerceIn(0f, 1f)
            }
        }
    }
    val currentOnProgress by rememberUpdatedState(onProgress)
    LaunchedEffect(isCurrent, listState) {
        if (isCurrent) snapshotFlow { progress to listState.isScrollInProgress }.collect { (p, s) -> currentOnProgress(p, s) }
    }
    val readNow by rememberUpdatedState(chapter.read)
    LaunchedEffect(isCurrent, autoMarkRead, listState) {
        if (isCurrent && autoMarkRead) {
            snapshotFlow { listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward && listState.firstVisibleItemIndex > 0 }
                .distinctUntilChanged()
                .collect { atEnd -> if (atEnd && !readNow) onMarkRead(true) }
        }
    }

    // ---- links: in-chapter anchors (footnotes) scroll; others go to the screen-level handler
    val anchors = remember(content) { anchorIndex(content.paragraphs) }
    val lastItem = content.paragraphs.size + 1
    val handleLink: (String) -> Unit = { url ->
        val frag = url.substringAfter('#', "")
        val sameChapter = url.startsWith("#") || (LinkParser.parse(url) as? Ao3Link.Chapter)?.chapterId == chapter.id
        if (frag.isNotEmpty() && sameChapter) {
            val target = anchors[frag]?.plus(1)
                ?: if (content.notesAfter?.contains(frag) == true) lastItem else if (content.notesBefore?.contains(frag) == true) 0 else null
            if (target != null) scope.launch { listState.animateScrollToItem(target) }
        } else {
            onLink(url)
        }
        Unit
    }
    val currentHandle by rememberUpdatedState(handleLink)

    val family = when (rs.font) {
        "sans" -> FontFamily.SansSerif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.Serif
    }
    val style = TextStyle(color = fg, fontSize = rs.textSize.sp, lineHeight = (rs.textSize * rs.lineHeight).sp, fontFamily = family)
    val noteStyle = style.copy(fontSize = (rs.textSize * 0.85f).sp, lineHeight = (rs.textSize * 0.85f * rs.lineHeight).sp, color = fg.copy(alpha = 0.85f))
    val spacing = (rs.textSize * rs.paragraphSpacing).dp
    val linkColor = MaterialTheme.colorScheme.primary
    val skin = remember(content.css) { WorkSkin.parse(content.css) }
    val options = remember(skin, linkColor, rs.useWorkColors) {
        RichOptions(skin, linkColor, rs.useWorkColors) { url -> currentHandle(url) }
    }
    val imageModel: suspend (String) -> Any? = { src -> c.chapterStore.imageModel(src) }

    @Composable
    fun Html(html: String, st: TextStyle, gap: androidx.compose.ui.unit.Dp) {
        val blocks = remember(html, options) { HtmlRenderer.render(html, options) }
        Column { blocks.forEach { RichBlockView(it, st, gap, imageModel) } }
    }

    @Composable
    fun NotesBox(html: String) {
        Surface(color = fg.copy(alpha = 0.06f), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Box(Modifier.padding(12.dp)) { Html(html, noteStyle, (rs.textSize * 0.6f).dp) }
        }
    }

    val list: @Composable () -> Unit = {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().then(tapModifier),
            contentPadding = PaddingValues(horizontal = rs.margin.dp, vertical = 12.dp),
        ) {
            item(key = "top") {
                Column {
                    ChapterNavRow(index, total, fg, onPrev, onNext)
                    Text(
                        content.title.ifBlank { chapter.label },
                        style = style.copy(fontSize = (rs.textSize * 1.3f).sp, lineHeight = (rs.textSize * 1.3f * 1.3f).sp, fontWeight = FontWeight.Bold),
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                    content.notesBefore?.let { NotesBox(it) }
                }
            }
            items(content.paragraphs.size, key = { "p$it" }) { i -> Html(content.paragraphs[i], style, spacing) }
            item(key = "end") {
                Column(Modifier.padding(top = 16.dp)) {
                    content.notesAfter?.let { NotesBox(it) }
                    if (chapter.read) {
                        OutlinedButton(onClick = { onMarkRead(false) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.CheckCircle, null, tint = StatusColors.Done); Spacer(Modifier.width(8.dp)); Text("Read ✓ (tap to mark unread)")
                        }
                    } else {
                        Button(onClick = { onMarkRead(true) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Done, null); Spacer(Modifier.width(8.dp)); Text("Mark chapter as read")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    ChapterNavRow(index, total, fg, onPrev, onNext)
                    Spacer(Modifier.height(64.dp))
                }
            }
        }
    }
    if (rs.selectableText) SelectionContainer { list() } else list()
}

// ------------------------------------------------------------------ reader options (sheet + settings page)

val READER_BACKGROUNDS = listOf(0L, 0xFFFFFFFF, 0xFFF5ECD9, 0xFFE8F0E3, 0xFFE3EAF2, 0xFF2B2B2B, 0xFF1E2A38, 0xFF121212, 0xFF000000)
val READER_TEXT_COLORS = listOf(0L, 0xFF000000, 0xFF333333, 0xFF3B2F2F, 0xFF1A2B44, 0xFFE0E0E0, 0xFFFFFFFF, 0xFFD7C9A7, 0xFFB0BEC5)

@Composable
private fun Swatches(colors: List<Long>, selected: Long, onSelect: (Long) -> Unit) {
    FlowRowCompat {
        colors.forEach { col ->
            val isSel = col == selected
            Surface(
                onClick = { onSelect(col) },
                shape = MaterialTheme.shapes.small,
                color = if (col == 0L) MaterialTheme.colorScheme.surfaceVariant else Color(col),
                border = androidx.compose.foundation.BorderStroke(if (isSel) 3.dp else 1.dp, if (isSel) MaterialTheme.colorScheme.primary else Color.Gray),
                modifier = Modifier.size(40.dp),
            ) {
                if (col == 0L) Box(contentAlignment = Alignment.Center) { Text("Auto", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

@Composable
fun ReaderSettingsContent(rs: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Reader options", style = MaterialTheme.typography.titleLarge)
        SectionLabel("Font")
        ChoiceChips(listOf("serif" to "Serif", "sans" to "Sans serif", "mono" to "Monospace"), rs.font) { v -> onChange { it.copy(font = v) } }
        SectionLabel("Text size: ${rs.textSize.toInt()}")
        Slider(value = rs.textSize, onValueChange = { v -> onChange { it.copy(textSize = v) } }, valueRange = 12f..32f, steps = 19)
        SectionLabel("Line spacing: ${"%.1f".format(rs.lineHeight)}")
        Slider(value = rs.lineHeight, onValueChange = { v -> onChange { it.copy(lineHeight = v) } }, valueRange = 1.0f..2.2f, steps = 11)
        SectionLabel("Paragraph spacing: ${"%.1f".format(rs.paragraphSpacing)}")
        Slider(value = rs.paragraphSpacing, onValueChange = { v -> onChange { it.copy(paragraphSpacing = v) } }, valueRange = 0.3f..2.5f, steps = 21)
        SectionLabel("Side margins: ${rs.margin}")
        Slider(value = rs.margin.toFloat(), onValueChange = { v -> onChange { it.copy(margin = v.toInt()) } }, valueRange = 4f..48f)
        SectionLabel("Background colour")
        Swatches(READER_BACKGROUNDS, rs.bgColor) { v -> onChange { it.copy(bgColor = v) } }
        SectionLabel("Text colour")
        Swatches(READER_TEXT_COLORS, rs.textColor) { v -> onChange { it.copy(textColor = v) } }
        SectionLabel("Full screen")
        ChoiceChips(listOf(1 to "One tap", 2 to "Double tap", 0 to "Disabled"), rs.fullscreenMode) { v -> onChange { it.copy(fullscreenMode = v) } }
        SwitchRow("Keep status bar (time, battery) in full screen", rs.statusBarInFullscreen) { v -> onChange { it.copy(statusBarInFullscreen = v) } }
        SwitchRow("Keep screen on while reading", rs.keepScreenOn) { v -> onChange { it.copy(keepScreenOn = v) } }
        SwitchRow("Enable text selection", rs.selectableText, "Long-press to select and copy text") { v -> onChange { it.copy(selectableText = v) } }
        SwitchRow("Use the work's colours", rs.useWorkColors, "Colours from the creator's work skin; turn off if they're hard to read on your background") { v -> onChange { it.copy(useWorkColors = v) } }
        SectionLabel("Reading progress bar")
        ChoiceChips(listOf(0 to "Top", 1 to "Bottom", 2 to "Left", 3 to "Right"), rs.progressPosition) { v -> onChange { it.copy(progressPosition = v) } }

        val bg = if (rs.bgColor != 0L) Color(rs.bgColor) else MaterialTheme.colorScheme.background
        val fg = if (rs.textColor != 0L) Color(rs.textColor) else MaterialTheme.colorScheme.onBackground
        val family = when (rs.font) { "sans" -> FontFamily.SansSerif; "mono" -> FontFamily.Monospace; else -> FontFamily.Serif }
        Surface(color = bg, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(
                "The moon hung low over the archive, and somewhere a new chapter was waiting.",
                color = fg, fontFamily = family, fontSize = rs.textSize.sp, lineHeight = (rs.textSize * rs.lineHeight).sp,
                modifier = Modifier.padding(horizontal = rs.margin.dp, vertical = 12.dp),
            )
        }
    }
}
