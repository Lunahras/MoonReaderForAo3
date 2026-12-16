package com.moonreader.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight

import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moonreader.app.AppContainer
import com.moonreader.app.MoonReaderApp
import com.moonreader.app.data.db.WorkLocalState
import com.moonreader.app.data.model.WorkSummary
import kotlinx.coroutines.launch
import kotlin.math.max

// ------------------------------------------------------------------ app-wide helpers

@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as MoonReaderApp).container

class AppActions(
    val openDrawer: () -> Unit,
    val showMessage: (String) -> Unit,
    val continueReading: (Long) -> Unit,
)

val LocalAppActions = staticCompositionLocalOf<AppActions> { error("AppActions not provided") }

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoonTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val app = LocalAppActions.current
    TopAppBar(
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            } else {
                IconButton(onClick = app.openDrawer) { Icon(Icons.Default.Menu, "Menu") }
            }
        },
        actions = actions,
    )
}

// ------------------------------------------------------------------ status indicator

/** Reading-status colours, with a deeper shade for light backgrounds and a brighter one for dark. */
data class StatusPalette(val unread: Color, val inProgress: Color, val done: Color)

val LightStatusPalette = StatusPalette(unread = Color(0xFF8A8A8A), inProgress = Color(0xFFC026D3), done = Color(0xFF0091D5))
val DarkStatusPalette = StatusPalette(unread = Color(0xFF9E9E9E), inProgress = Color(0xFFE36BFF), done = Color(0xFF2CD3FF))

/** The colour schemes you can pick in Settings → Appearance: (light-mode palette, dark-mode palette). */
val STATUS_SCHEMES: List<Triple<String, StatusPalette, StatusPalette>> = listOf(
    Triple("Magenta / blue", LightStatusPalette, DarkStatusPalette),
    Triple(
        "Orange / green",
        StatusPalette(Color(0xFF8A8A8A), Color(0xFFC66A00), Color(0xFF15803D)),
        StatusPalette(Color(0xFF9E9E9E), Color(0xFFFFA000), Color(0xFF66BB6A)),
    ),
    Triple(
        "Purple / mint",
        StatusPalette(Color(0xFF8A8A8A), Color(0xFF7C3AED), Color(0xFF0E8F6A)),
        StatusPalette(Color(0xFF9E9E9E), Color(0xFFB794F6), Color(0xFF6EE7B7)),
    ),
)

val LocalStatusPalette = staticCompositionLocalOf { LightStatusPalette }

object StatusColors {
    val Unread: Color @Composable get() = LocalStatusPalette.current.unread
    val InProgress: Color @Composable get() = LocalStatusPalette.current.inProgress
    val Done: Color @Composable get() = LocalStatusPalette.current.done
}

@Composable
fun statusColor(state: WorkLocalState?, posted: Int): Color {
    val read = state?.readCount ?: 0
    val total = max(posted, state?.chapterCount ?: 0)
    return when {
        state == null || (!state.readerOpened && read == 0) -> StatusColors.Unread
        total > 0 && read >= total -> StatusColors.Done
        else -> StatusColors.InProgress
    }
}

/** Crescent moon = not downloaded, full circle = downloaded. Colour = reading status. */
@Composable
fun StatusIndicator(downloaded: Boolean, color: Color, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        if (downloaded) {
            drawCircle(color, r)
        } else {
            val outer = Path().apply { addOval(Rect(center, r)) }
            val inner = Path().apply { addOval(Rect(Offset(center.x + r * 0.55f, center.y - r * 0.3f), r * 0.85f)) }
            val moon = Path().apply { op(outer, inner, PathOperation.Difference) }
            drawPath(moon, color)
        }
    }
}

// ------------------------------------------------------------------ work card

@Composable
fun WorkCard(work: WorkSummary, local: WorkLocalState?, onClick: () -> Unit) {
    val c = appContainer()
    val actions = LocalAppActions.current
    val scope = rememberCoroutineScope()
    val color = statusColor(local, work.chaptersPosted)
    var menu by remember { mutableStateOf(false) }
    val warnColor = MaterialTheme.colorScheme.error
    val primary = MaterialTheme.colorScheme.primary
    val newMarks by c.library.newMarks.marks.collectAsStateWithLifecycle()

    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                StatusIndicator(local?.downloaded == true, color, Modifier.padding(top = 4.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    if (work.id in newMarks) NewTag(Modifier.padding(bottom = 2.dp))
                    Text(work.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("by ${work.authorLine}", style = MaterialTheme.typography.bodySmall)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Options") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Add to to-read list") },
                            leadingIcon = { Icon(Icons.Default.BookmarkAdd, null) },
                            onClick = {
                                menu = false
                                scope.launch {
                                    c.library.addToRead(work, work.id)
                                    actions.showMessage("Added to to-read list – downloading for offline")
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Add to queue") },
                            leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) },
                            onClick = {
                                menu = false
                                scope.launch {
                                    val ok = c.library.addToQueue(work, work.id)
                                    actions.showMessage(if (ok) "Added to queue" else "Queue is full – raise the limit in settings")
                                }
                            },
                        )
                    }
                }
            }
            Column(Modifier.padding(end = 8.dp)) {
                if (work.fandoms.isNotEmpty()) {
                    Text(work.fandoms.joinToString(", "), style = MaterialTheme.typography.labelLarge, color = primary)
                }
                Text(
                    buildAnnotatedString {
                        append(work.rating.ifBlank { "Not Rated" })
                        if (work.categories.isNotEmpty()) append(" · " + work.categories.joinToString(", "))
                        append(if (work.complete) " · Complete" else " · WIP")
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                if (work.warnings.isNotEmpty()) {
                    Text(work.warnings.joinToString(", "), style = MaterialTheme.typography.labelMedium, color = warnColor)
                }
                val tagText = buildAnnotatedString {
                    var first = true
                    fun sep() { if (!first) append(" · "); first = false }
                    work.relationships.forEach { sep(); withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(it) } }
                    work.characters.forEach { sep(); append(it) }
                    work.freeforms.forEach { sep(); withStyle(SpanStyle(color = Color.Gray)) { append(it) } }
                }
                if (tagText.isNotEmpty()) {
                    Text(tagText, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                if (work.summary.isNotBlank()) {
                    Text(work.summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                }
                Text(
                    "${"%,d".format(work.words)} words · ♥ ${"%,d".format(work.kudos)} · 🔖 ${"%,d".format(work.bookmarks)} · ${work.updated}",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusIndicator(local?.downloaded == true, color, size = 10.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Chapters read: ${local?.readCount ?: 0} / ${work.chapterLine}",
                        color = color,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/** Small "New" tag for works with updates you haven't opened yet. */
@Composable
fun NewTag(modifier: Modifier = Modifier) {
    Text(
        "NEW",
        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onTertiary,
        modifier = modifier
            .background(MaterialTheme.colorScheme.tertiary, androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

// ------------------------------------------------------------------ listing helpers

@Composable
fun PagerBar(page: Int, totalPages: Int, onPage: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onPage(1) }, enabled = page > 1) { Icon(Icons.Default.FirstPage, "First page") }
        IconButton(onClick = { onPage(page - 1) }, enabled = page > 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page") }
        Text("Page $page of $totalPages", Modifier.padding(horizontal = 12.dp))
        IconButton(onClick = { onPage(page + 1) }, enabled = page < totalPages) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page") }
        IconButton(onClick = { onPage(totalPages) }, enabled = page < totalPages) { Icon(Icons.Default.LastPage, "Last page") }
    }
}

@Composable
fun MessageBox(text: String, actionLabel: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        if (actionLabel != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun LoginRequired(what: String, onLogin: () -> Unit) {
    MessageBox("Log in to AO3 to see your $what.", "Log in", onLogin)
}

/** A page of works with the shared card + pager. Capped to 20 per page by the callers. */
@Composable
fun WorkListBody(
    works: List<WorkSummary>,
    page: Int,
    totalPages: Int,
    onPage: (Int) -> Unit,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    hidden: Int = 0,
    loading: Boolean = false,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    emptyText: String = "No works found.",
    contentPadding: PaddingValues = PaddingValues(0.dp),
    header: (@Composable () -> Unit)? = null,
) {
    val c = appContainer()
    val local by remember { c.library.localStates() }.collectAsStateWithLifecycle(emptyMap())
    val listState = rememberLazyListState() // saved with the screen, so returning from a work keeps your spot
    var shownPage by rememberSaveable { mutableIntStateOf(page) }
    LaunchedEffect(page) {
        if (page != shownPage) { // only a new page starts at the top
            shownPage = page
            listState.scrollToItem(0)
        }
    }
    val unique = remember(works) { works.distinctBy { it.id } }
    // Lists read from the phone are empty for a moment when you come back, which would reset the
    // position; remember it separately and restore it once the works are there again.
    var savedIndex by rememberSaveable { mutableIntStateOf(0) }
    var savedOffset by rememberSaveable { mutableIntStateOf(0) }
    val hasItems = unique.isNotEmpty()
    LaunchedEffect(hasItems) {
        if (hasItems && savedIndex > 0 && listState.firstVisibleItemIndex == 0) listState.scrollToItem(savedIndex, savedOffset)
    }
    LaunchedEffect(listState, hasItems) {
        if (hasItems) snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (i, o) -> savedIndex = i; savedOffset = o }
    }
    LazyColumn(modifier.fillMaxSize(), state = listState, contentPadding = contentPadding) {
        if (header != null) item { header() }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
        if (error != null) item { MessageBox(error, if (onRetry != null) "Retry" else null) { onRetry?.invoke() } }
        if (!loading && error == null && unique.isEmpty()) item { MessageBox(emptyText) }
        if (hidden > 0) item {
            Text(
                "$hidden work(s) on this page hidden by your filters / blocked tags",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        items(unique, key = { it.id }) { w -> WorkCard(w, local[w.id], onClick = { onOpen(w.id) }) }
        if (totalPages > 1) item { PagerBar(page, totalPages, onPage) }
    }
}

/** Client-side paging (20 per page) for local lists. */
@Composable
fun LocalPagedWorkList(
    works: List<WorkSummary>,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "Nothing here yet.",
    contentPadding: PaddingValues = PaddingValues(0.dp),
    header: (@Composable () -> Unit)? = null,
) {
    var page by rememberSaveable { mutableIntStateOf(1) }
    val total = max(1, (works.size + 19) / 20)
    val p = page.coerceIn(1, total)
    WorkListBody(
        works = works.drop((p - 1) * 20).take(20),
        page = p, totalPages = total, onPage = { page = it }, onOpen = onOpen,
        modifier = modifier, emptyText = emptyText, contentPadding = contentPadding, header = header,
    )
}

// ------------------------------------------------------------------ small form controls

@Composable
fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun SwitchRow(label: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRowCompat {
        options.forEach { (value, label) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRowCompat(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

/** Three-state chip: none → include (+) → exclude (−). */
@Composable
fun TriChip(label: String, state: Int, onClick: () -> Unit) {
    val prefix = when (state) { 1 -> "+ "; -1 -> "− "; else -> "" }
    FilterChip(
        selected = state != 0,
        onClick = onClick,
        label = { Text(prefix + label) },
        colors = if (state == -1) FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
        ) else FilterChipDefaults.filterChipColors(),
    )
}

@Composable
fun SimpleDropdown(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text("$label: ${options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()}")
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onSelect(value) })
            }
        }
    }
}
