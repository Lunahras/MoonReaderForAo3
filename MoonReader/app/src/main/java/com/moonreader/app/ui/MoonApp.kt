package com.moonreader.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.moonreader.app.AppContainer
import com.moonreader.app.data.model.WorkFilter
import com.moonreader.app.data.net.Ao3Link
import com.moonreader.app.data.net.LinkParser
import com.moonreader.app.data.repo.AppSettings
import com.moonreader.app.ui.components.AppActions
import com.moonreader.app.ui.components.LocalAppActions
import com.moonreader.app.ui.components.StatusColors
import com.moonreader.app.ui.components.StatusIndicator
import com.moonreader.app.ui.screens.*
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val RESULTS = "results?mode={mode}&tag={tag}&filter={filter}&title={title}"
    const val WORK = "work/{workId}"
    const val READER = "reader/{workId}?chapter={chapter}&chapterId={chapterId}"
    const val CHAPTERS = "chapters/{workId}?fromReader={fromReader}"
    const val SERIES = "series/{seriesId}"
    const val AUTHOR = "author/{username}"
    const val UPDATES = "updates"
    const val BOOKMARKS = "bookmarks"
    const val HISTORY = "history"
    const val TO_READ = "toread"
    const val QUEUE = "queue"
    const val SETTINGS = "settings"
    const val READER_SETTINGS = "settings/reader"
    const val BLOCKED_TAGS = "settings/blocked"
    const val SAVED_SEARCHES = "settings/saved"
    const val LOGIN = "login"
    const val PROFILE = "profile"

    private val json = Json { encodeDefaults = false }

    fun results(mode: String, tag: String, filter: WorkFilter, title: String = "") =
        "results?mode=$mode&tag=${Uri.encode(tag)}&filter=${Uri.encode(json.encodeToString(filter))}&title=${Uri.encode(title)}"

    fun work(id: Long) = "work/$id"
    fun reader(id: Long, chapter: Int = -1, chapterId: Long = -1L) = "reader/$id?chapter=$chapter&chapterId=$chapterId"
    fun chapters(id: Long, fromReader: Boolean = false) = "chapters/$id?fromReader=$fromReader"
    fun series(id: Long) = "series/$id"
    fun author(username: String) = "author/${Uri.encode(username)}"
}

private val WORK_ROUTE_PREFIXES = listOf("work/", "reader/", "chapters/")

/** Pops every work / reader / chapter-list screen so "back" lands on the last non-work screen. */
fun NavController.popWorkScreens() {
    while (true) {
        val r = currentDestination?.route ?: break
        if (WORK_ROUTE_PREFIXES.any { r.startsWith(it) }) {
            if (!popBackStack()) break
        } else break
    }
}

@Composable
fun MoonApp(container: AppContainer, openUpdates: Boolean) {
    val nav = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val backEntry by nav.currentBackStackEntryAsState()
    val route = backEntry?.destination?.route
    val inReader = route?.startsWith("reader/") == true
    var chapterPrompt by remember { mutableStateOf<Ao3Link.Chapter?>(null) }

    // Ask for notification permission once (Android 13+)
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(openUpdates) { if (openUpdates) container.pendingLink.value = "updates" }

    val actions = remember(nav) {
        AppActions(
            openDrawer = { scope.launch { drawerState.open() } },
            showMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
            continueReading = { id ->
                nav.navigate(Routes.work(id))
                nav.navigate(Routes.reader(id))
            },
        )
    }

    fun go(r: String) {
        scope.launch { drawerState.close() }
        nav.navigate(r) {
            popUpTo(Routes.HOME)
            launchSingleTop = true
        }
    }

    fun openFromClipboard() {
        scope.launch { drawerState.close() }
        when (val link = LinkParser.parse(clipboard.getText()?.text)) {
            is Ao3Link.Work -> nav.navigate(Routes.work(link.workId))
            is Ao3Link.Chapter -> chapterPrompt = link
            is Ao3Link.Series -> nav.navigate(Routes.series(link.seriesId))
            is Ao3Link.User -> nav.navigate(Routes.author(link.username))
            is Ao3Link.Tag -> nav.navigate(Routes.results("tag", link.tag, WorkFilter(), link.tag))
            null -> actions.showMessage("The clipboard doesn't contain an AO3 work, chapter or series link.")
        }
    }

    // AO3 links opened from other apps (MoonReader set to open archiveofourown.org links),
    // and the "new chapters" notification
    LaunchedEffect(Unit) {
        container.pendingLink.collect { target ->
            if (target == null) return@collect
            container.pendingLink.value = null
            if (target == "updates") { nav.navigate(Routes.UPDATES); return@collect }
            when (val link = LinkParser.parse(target)) {
                is Ao3Link.Work -> nav.navigate(Routes.work(link.workId))
                is Ao3Link.Chapter -> { // a chapter link: straight to that chapter, with the work's page behind it
                    nav.navigate(Routes.work(link.workId))
                    nav.navigate(Routes.reader(link.workId, chapterId = link.chapterId))
                }
                is Ao3Link.Series -> nav.navigate(Routes.series(link.seriesId))
                is Ao3Link.User -> nav.navigate(Routes.author(link.username))
                is Ao3Link.Tag -> nav.navigate(Routes.results("tag", link.tag, WorkFilter(), link.tag))
                null -> openInBrowser(context, target) // an AO3 page MoonReader doesn't show (log-in, comments…)
            }
        }
    }

    CompositionLocalProvider(LocalAppActions provides actions) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !inReader, // side menu is unavailable inside the reader
            drawerContent = {
                DrawerContent(container, route, onNavigate = ::go, onClipboard = ::openFromClipboard, onContinue = { id ->
                    scope.launch { drawerState.close() }
                    actions.continueReading(id)
                })
            },
        ) {
            Box(Modifier.fillMaxSize()) {
                MoonNavHost(nav)
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp))
            }
        }
    }

    chapterPrompt?.let { link ->
        AlertDialog(
            onDismissRequest = { chapterPrompt = null },
            title = { Text("Chapter link") },
            text = { Text("This link points to a specific chapter. Open the work's info page or start reading at that chapter?") },
            confirmButton = {
                TextButton(onClick = {
                    chapterPrompt = null
                    nav.navigate(Routes.work(link.workId))
                    nav.navigate(Routes.reader(link.workId, chapterId = link.chapterId))
                }) { Text("Read this chapter") }
            },
            dismissButton = {
                TextButton(onClick = { chapterPrompt = null; nav.navigate(Routes.work(link.workId)) }) { Text("Work info") }
            },
        )
    }
}

@Composable
private fun DrawerContent(
    c: AppContainer,
    route: String?,
    onNavigate: (String) -> Unit,
    onClipboard: () -> Unit,
    onContinue: (Long) -> Unit,
) {
    val username by c.session.username.collectAsStateWithLifecycle()
    val settings by c.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val last by remember(settings.lastWorkId) { c.dao.workFlow(settings.lastWorkId) }.collectAsStateWithLifecycle(null)

    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusIndicator(false, MaterialTheme.colorScheme.primary, size = 28.dp)
                Spacer(Modifier.width(12.dp))
                Text("MoonReader", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            NavigationDrawerItem(
                label = { Text(if (username != null) "Profile (${username})" else "Log in") },
                icon = { Icon(if (username != null) Icons.Default.AccountCircle else Icons.AutoMirrored.Filled.Login, null) },
                selected = route == Routes.PROFILE || route == Routes.LOGIN,
                onClick = { onNavigate(if (username != null) Routes.PROFILE else Routes.LOGIN) },
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            NavigationDrawerItem(
                label = {
                    Column {
                        Text("Keep reading")
                        val w = last
                        Text(
                            if (w != null) "${w.title} — ${w.fandoms.firstOrNull().orEmpty()}" else "Nothing opened yet",
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                icon = { Icon(Icons.Default.AutoStories, null, tint = StatusColors.InProgress) },
                selected = false,
                onClick = { last?.let { onContinue(it.id) } },
            )
            DrawerItem("Search", Icons.Default.Search, route == Routes.SEARCH) { onNavigate(Routes.SEARCH) }
            val newCount by c.library.newMarks.marks.collectAsStateWithLifecycle()
            NavigationDrawerItem(
                label = { Text("Updates") },
                icon = { Icon(Icons.Default.NotificationsActive, null) },
                badge = { if (newCount.isNotEmpty()) Text("${newCount.size} new", color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold) },
                selected = route == Routes.UPDATES,
                onClick = { onNavigate(Routes.UPDATES) },
            )
            DrawerItem("Bookmarks", Icons.Default.Bookmarks, route == Routes.BOOKMARKS) { onNavigate(Routes.BOOKMARKS) }
            DrawerItem("History", Icons.Default.History, route == Routes.HISTORY) { onNavigate(Routes.HISTORY) }
            DrawerItem("To-read list", Icons.Default.LibraryBooks, route == Routes.TO_READ) { onNavigate(Routes.TO_READ) }
            DrawerItem("Queue", Icons.Default.Queue, route == Routes.QUEUE) { onNavigate(Routes.QUEUE) }
            DrawerItem("Open link from clipboard", Icons.Default.ContentPaste, false) { onClipboard() }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            DrawerItem("Settings", Icons.Default.Settings, route == Routes.SETTINGS) { onNavigate(Routes.SETTINGS) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DrawerItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, onClick: () -> Unit) {
    NavigationDrawerItem(label = { Text(label) }, icon = { Icon(icon, null) }, selected = selected, onClick = onClick)
}

@Composable
private fun MoonNavHost(nav: androidx.navigation.NavHostController) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) { HomeScreen(nav) }
        composable(Routes.SEARCH) { SearchScreen(nav) }
        composable(
            Routes.RESULTS,
            arguments = listOf(
                navArgument("mode") { type = NavType.StringType; defaultValue = "keyword" },
                navArgument("tag") { type = NavType.StringType; defaultValue = "" },
                navArgument("filter") { type = NavType.StringType; defaultValue = "{}" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { e ->
            val a = e.arguments
            val filter = runCatching { json.decodeFromString<WorkFilter>(a?.getString("filter") ?: "{}") }.getOrDefault(WorkFilter())
            ResultsScreen(nav, a?.getString("mode") ?: "keyword", a?.getString("tag").orEmpty(), filter, a?.getString("title").orEmpty())
        }
        composable(Routes.WORK, arguments = listOf(navArgument("workId") { type = NavType.LongType })) { e ->
            WorkInfoScreen(nav, e.arguments?.getLong("workId") ?: 0L)
        }
        composable(
            Routes.READER,
            arguments = listOf(
                navArgument("workId") { type = NavType.LongType },
                navArgument("chapter") { type = NavType.IntType; defaultValue = -1 },
                navArgument("chapterId") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { e ->
            val a = e.arguments
            ReaderScreen(nav, a?.getLong("workId") ?: 0L, a?.getInt("chapter") ?: -1, a?.getLong("chapterId") ?: -1L)
        }
        composable(
            Routes.CHAPTERS,
            arguments = listOf(
                navArgument("workId") { type = NavType.LongType },
                navArgument("fromReader") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { e ->
            ChapterListScreen(nav, e.arguments?.getLong("workId") ?: 0L, e.arguments?.getBoolean("fromReader") ?: false)
        }
        composable(Routes.SERIES, arguments = listOf(navArgument("seriesId") { type = NavType.LongType })) { e ->
            SeriesScreen(nav, e.arguments?.getLong("seriesId") ?: 0L)
        }
        composable(Routes.AUTHOR, arguments = listOf(navArgument("username") { type = NavType.StringType })) { e ->
            AuthorScreen(nav, e.arguments?.getString("username").orEmpty())
        }
        composable(Routes.UPDATES) { UpdatesScreen(nav) }
        composable(Routes.BOOKMARKS) { BookmarksScreen(nav) }
        composable(Routes.HISTORY) { HistoryScreen(nav) }
        composable(Routes.TO_READ) { ToReadScreen(nav) }
        composable(Routes.QUEUE) { QueueScreen(nav) }
        composable(Routes.SETTINGS) { SettingsScreen(nav) }
        composable(Routes.READER_SETTINGS) { ReaderSettingsScreen(nav) }
        composable(Routes.BLOCKED_TAGS) { BlockedTagsScreen(nav) }
        composable(Routes.SAVED_SEARCHES) { SavedSearchesScreen(nav) }
        composable(Routes.LOGIN) { LoginScreen(nav) }
        composable(Routes.PROFILE) { ProfileScreen(nav) }
    }
}
