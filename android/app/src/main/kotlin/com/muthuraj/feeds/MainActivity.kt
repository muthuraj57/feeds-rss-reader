package com.muthuraj.feeds

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Home
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import java.util.Calendar
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<String?>(null)

    /** The first web address in a text shared to the app ("Share" in a browser). */
    private fun takeShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        // reopened from the recent-apps list: that share was handled long ago
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = try {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        } catch (e: RuntimeException) {
            null        // extras this app can't unpack (a broken or hostile sender)
        } ?: return
        shared = Regex("https?://[^\\s\"'<>]{3,1900}", RegexOption.IGNORE_CASE).find(text)?.value
            ?.trimEnd('.', ',', ')', ';', '!', '?')
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeShared(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            val context = LocalContext.current
            val colors = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                val vm: ReaderViewModel = viewModel()
                LaunchedEffect(shared) {
                    shared?.let { vm.sharedUrl = it; shared = null }
                }
                LifecycleResumeEffect(Unit) {
                    vm.onResume()
                    onPauseOrDispose { }
                }
                Surface(Modifier.fillMaxSize()) {
                    if (vm.configured) ReaderScreen(vm) else SetupScreen(vm, onClose = null)
                }
            }
        }
    }
}

/** Returns false when nothing could be opened. */
internal fun openInAppBrowser(context: Context, url: String?): Boolean {
    val uri = url?.let(Uri::parse) ?: return false
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
    return try {
        CustomTabsIntent.Builder().setShowTitle(true).setShareState(CustomTabsIntent.SHARE_STATE_ON).build()
            .launchUrl(context, uri)
        true
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (e2: ActivityNotFoundException) {
            false       // no browser on the device
        }
    }
}

private fun share(context: Context, post: Post) {
    val link = post.link ?: return
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, post.title).putExtra(Intent.EXTRA_TEXT, link)
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (e: ActivityNotFoundException) {
        // nothing to share with
    }
}

/** One line of the list: a day header (post == null) or a post. */
private class ListRow(val key: Any, val label: String, val post: Post?)

/** The posts with a header above each new section: Today, Yesterday, a weekday, then the month. */
private fun listRows(context: Context, posts: List<Post>, byDay: Boolean): List<ListRow> {
    if (!byDay) return posts.map { ListRow(it.id, "", it) }     // picks and the interest order are not by date
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
    val midnight = cal.timeInMillis
    val labels = HashMap<Long, String>()
    val out = ArrayList<ListRow>(posts.size + 16)
    var last: String? = null
    for (post in posts) {
        val label = if (post.published <= 0) "No date" else {
            val ms = post.published * 1000
            val days = Math.floorDiv(midnight - ms, 86_400_000L) + 1      // 0 = today (or later), 1 = yesterday
            labels.getOrPut(days) {
                when {
                    days <= 0 -> "Today"
                    days == 1L -> "Yesterday"
                    days < 7 -> DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_WEEKDAY)
                    else -> ""
                }
            }.ifEmpty {
                cal.timeInMillis = ms
                val month = cal.get(Calendar.YEAR) * 12L + cal.get(Calendar.MONTH) + 1_000_000
                labels.getOrPut(month) {
                    DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR)
                }
            }
        }
        if (label != last) {
            last = label
            out.add(ListRow("day${post.id}", label, null))
        }
        out.add(ListRow(post.id, label, post))
    }
    return out
}

private fun hostOf(url: String?): String? = try {
    url?.let(Uri::parse)?.host?.removePrefix("www.")?.ifBlank { null }
} catch (e: Exception) {
    null
}

internal fun age(published: Long): String =
    if (published <= 0) "" else DateUtils.getRelativeTimeSpanString(
        published * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_ALL,
    ).toString()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderScreen(vm: ReaderViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val hnListState = rememberLazyListState()       // here, so the place is kept behind the comments screen
    var menuOpen by remember { mutableStateOf(false) }
    var confirmAllRead by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showInterests by rememberSaveable { mutableStateOf(false) }
    var manageFeedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var tab by rememberSaveable { mutableStateOf(TAB_FEEDS) }      // bottom bar: the feeds, or the Hacker News page
    LaunchedEffect(vm.showTab) {
        vm.showTab?.let { tab = if (it == "hn") TAB_HN else TAB_FEEDS; vm.showTab = null }
    }
    // the Hacker News discussion being read: story number, title, article address ("" = none)
    var hn by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val openDiscussion: (Post, Long?) -> Boolean = { post, id ->
        if (id != null) hn = arrayListOf(id.toString(), post.title.take(300), post.link ?: "")
        id != null
    }
    val openPost: (Post) -> Unit = { post ->
        // a Hacker News text post (Ask HN, ...) is its own discussion
        val hnId = HackerNews.itemId(post.link ?: post.comments)
        val opened = if (hnId != null) openDiscussion(post, hnId)
        else openInAppBrowser(context, post.link ?: post.comments)
        if (opened) {
            vm.setRead(post, true)
            vm.opened(post)
        }
    }
    val openComments: (Post) -> Unit = { post ->
        if (openDiscussion(post, HackerNews.itemId(post.comments)) || openInAppBrowser(context, post.comments)) {
            vm.setRead(post, true)
            vm.opened(post)
        }
    }
    val tabs: @Composable () -> Unit = { TabBar(tab) { tab = it } }

    var confirmAbove by remember { mutableStateOf<Pair<Long, Int>?>(null) }     // post id, how many
    // the list with its day headers, rebuilt only when the posts (or the day) change
    val today = System.currentTimeMillis().let { (it + java.util.TimeZone.getDefault().getOffset(it)) / 86_400_000L }   // local day
    val byDay = vm.selection != Selection.Picks && !vm.listByInterest
    val rows = remember(vm.posts, today, byDay) { listRows(context, vm.posts, byDay) }

    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(enabled = tab == TAB_FEEDS && !drawer.isOpen && vm.selection != Selection.All) { vm.select(Selection.All) }
    BackHandler(enabled = tab == TAB_HN) { tab = TAB_FEEDS }       // back leaves the app from the feeds only

    // one long-lived collector: an effect keyed on the message would cancel its own snackbar when it clears it
    LaunchedEffect(Unit) {
        for (text in vm.messages) snackbar.showSnackbar(text)
    }
    // a new list (other feed, filter, refresh) starts at the top - once its posts are there, and not again when
    // the screen is rebuilt (fold / unfold, rotation), where the saved scroll position must stay
    var seenList by rememberSaveable { mutableStateOf(vm.listVersion) }
    LaunchedEffect(vm.listVersion) {
        if (vm.listVersion != seenList) {
            seenList = vm.listVersion
            listState.scrollToItem(0)
        }
    }

    val nearEnd by remember {
        derivedStateOf {
            // only once a laid-out list is really near its end (an empty or not yet measured list is not)
            val total = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && last > 0 && last >= total - 10
        }
    }
    LaunchedEffect(nearEnd, vm.posts.size, vm.loading, tab) {
        // only while the Feeds list is on screen: its scroll position is stale otherwise
        if (tab == TAB_FEEDS && nearEnd && vm.posts.isNotEmpty()) vm.loadMore()
    }

    hn?.let { open ->
        HnScreen(
            id = open[0].toLong(), title = open[1], link = open[2].ifBlank { null },
            onOpen = { openInAppBrowser(context, it) }, onClose = { hn = null },
        )
        return
    }
    if (showSettings) {
        SetupScreen(vm, onClose = { showSettings = false })
        return
    }

    if (tab == TAB_HN) HnTab(
        vm, snackbar, tabs, hnListState, onManage = { vm.hnInfo?.let { manageFeedId = it.feedId } },
        onOpen = openPost, onComments = openComments,
        onShare = { share(context, it) },
    ) else ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet {
                FeedDrawer(
                    vm,
                    onSelect = { vm.select(it); scope.launch { drawer.close() } },
                    // an outcome left over from an earlier dialog must not close the one being opened
                    onManage = { vm.actionResult = null; manageFeedId = it },
                    onAdd = { vm.actionResult = null; showAdd = true },
                    onSettings = { vm.actionResult = null; showSettings = true; scope.launch { drawer.close() } },
                )
            }
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = tabs,
            topBar = {
                TopAppBar(
                    title = { Row(verticalAlignment = Alignment.CenterVertically) {
                        val shown = (vm.selection as? Selection.OneFeed)?.let { vm.feed(it.id) }
                        if (shown != null) {
                            FeedIcon(shown, vm.icons, 30.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Column {
                            Text(vm.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val unread = vm.selectionUnread
                            if (unread != null) Text(
                                if (unread == 0) "No unread posts" else "$unread unread",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "Feeds")
                        }
                    },
                    actions = {
                        if (vm.selection != Selection.Starred && vm.selection != Selection.Picks) FilterChip(
                            selected = vm.unreadOnly,
                            onClick = { vm.changeUnreadOnly(!vm.unreadOnly) },
                            label = { Text("Unread") },
                        )
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (vm.selection != Selection.Starred) DropdownMenuItem(
                                text = { Text("Mark all as read") },
                                onClick = { menuOpen = false; confirmAllRead = true },
                            )
                            val sortable = vm.selection != Selection.Starred && vm.selection != Selection.Picks
                            if (vm.canRate && sortable) DropdownMenuItem(
                                text = { Text(if (vm.byInterest) "Sort by time" else "Sort by interest") },
                                onClick = { menuOpen = false; vm.changeByInterest(!vm.byInterest) },
                            )
                            if (!(vm.byInterest && vm.canRate && sortable)) DropdownMenuItem(
                                text = { Text(if (vm.oldestFirst) "Show newest first" else "Show oldest first") },
                                onClick = { menuOpen = false; vm.changeOldestFirst(!vm.oldestFirst) },
                            )
                            if (vm.canRate) DropdownMenuItem(
                                text = { Text("My interests") },
                                onClick = { menuOpen = false; vm.actionResult = null; vm.loadInterests(); showInterests = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Check feeds now") },
                                onClick = { menuOpen = false; vm.refresh() },
                            )
                        }
                    },
                )
            },
        ) { padding ->
            PullToRefreshBox(
                isRefreshing = vm.loading,
                onRefresh = { vm.refresh() },
                modifier = Modifier.padding(padding).fillMaxSize(),
            ) {
                val err = vm.error
                when {
                    err != null && vm.posts.isEmpty() -> CenterMessage(err, "Try again") { vm.reload() }
                    vm.posts.isEmpty() && !vm.loading -> CenterMessage(
                        if (vm.unreadOnly && vm.selection != Selection.Starred && vm.selection != Selection.Picks) {
                            "Nothing unread here."
                        } else {
                            "No posts."
                        },
                        if (vm.unreadOnly && vm.selection != Selection.Starred && vm.selection != Selection.Picks) {
                            "Show read posts"
                        } else {
                            null
                        },
                    ) { vm.changeUnreadOnly(false) }
                    else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        if (err != null) item(key = "error") {
                            Text(
                                err, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        items(rows, key = { it.key }, contentType = { if (it.post == null) "day" else "post" }) { row ->
                            val post = row.post
                            if (post == null) DayHeader(row.label) else PostRow(
                                post = post, feed = vm.feed(post.feedId), icons = vm.icons,
                                showFeedName = vm.selection !is Selection.OneFeed,
                                onOpen = { openPost(post) },
                                onRead = { vm.setRead(post, !post.read) },
                                onReadAbove = {
                                    val n = vm.unreadUpTo(post)
                                    if (n > 10) confirmAbove = post.id to n else vm.markReadUpTo(post)
                                },
                                onStar = { vm.toggleStar(post) },
                                onSummary = if (vm.canSummarise && post.link != null) ({ vm.summarise(post) }) else null,
                                onComments = { openComments(post) },
                                onShare = { share(context, post) },
                            )
                        }
                        if (vm.loadingMore) item(key = "more") {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        if (vm.loadMoreFailed) item(key = "moreFailed") {
                            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { vm.loadMore(retry = true) }) { Text("Couldn't load more. Try again") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmAllRead) AlertDialog(
        onDismissRequest = { confirmAllRead = false },
        title = { Text("Mark all as read?") },
        text = { Text(if (vm.selection == Selection.All) "Every unread post in all feeds will be marked read." else "Every unread post in \"${vm.title}\" will be marked read.") },
        confirmButton = { TextButton(onClick = { confirmAllRead = false; vm.markAllRead() }) { Text("Mark read") } },
        dismissButton = { TextButton(onClick = { confirmAllRead = false }) { Text("Cancel") } },
    )
    confirmAbove?.let { (id, n) ->
        AlertDialog(
            onDismissRequest = { confirmAbove = null },
            title = { Text("Mark $n posts as read?") },
            text = { Text("This post and every unread post above it in the list.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAbove = null
                    val post = vm.posts.firstOrNull { it.id == id }
                    val now = if (post == null) 0 else vm.unreadUpTo(post)
                    // the list changed under the dialog (new posts arrived above): ask again with the new number
                    if (post != null && now > n) confirmAbove = id to now
                    else if (post != null) vm.markReadUpTo(post)
                }) { Text("Mark read") }
            },
            dismissButton = { TextButton(onClick = { confirmAbove = null }) { Text("Cancel") } },
        )
    }
    // a page shared from the browser: straight into the add-feed dialog
    val sharedUrl = vm.sharedUrl
    LaunchedEffect(sharedUrl) {
        if (sharedUrl != null && !showAdd) {
            vm.actionResult = null
            showAdd = true
        }
    }
    if (showAdd) AddFeedDialog(vm, sharedUrl ?: "") { showAdd = false; vm.sharedUrl = null }
    if (showInterests) InterestsDialog(vm) { showInterests = false }
    vm.summaryPost?.let { post -> SummarySheet(vm, post) { openInAppBrowser(context, post.link) } }
    manageFeedId?.let { id ->
        val feed = vm.feeds.firstOrNull { it.id == id } ?: vm.feed(id)
        if (feed == null) manageFeedId = null else ManageFeedDialog(vm, feed) { manageFeedId = null }
    }
}

private const val TAB_FEEDS = 0
private const val TAB_HN = 1

@Composable
private fun TabBar(tab: Int, onTab: (Int) -> Unit) {
    NavigationBar {
        NavigationBarItem(
            selected = tab == TAB_FEEDS, onClick = { onTab(TAB_FEEDS) }, label = { Text("Feeds") },
            icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
        )
        NavigationBarItem(
            selected = tab == TAB_HN, onClick = { onTab(TAB_HN) }, label = { Text("Hacker News") },
            icon = { Text("Y", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) },
        )
    }
}

/** The Hacker News front page as the server last read it: the stories in the site's order, like the site. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HnTab(
    vm: ReaderViewModel, snackbar: SnackbarHostState, tabs: @Composable () -> Unit, listState: androidx.compose.foundation.lazy.LazyListState,
    onManage: () -> Unit,
    onOpen: (Post) -> Unit, onComments: (Post) -> Unit, onShare: (Post) -> Unit,
) {
    // when the tab is opened and when the app comes back to it: reloads what is older than 5 minutes
    LifecycleResumeEffect(Unit) {
        vm.hnShown()
        onPauseOrDispose { }
    }
    val info = vm.hnInfo
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = tabs,
        topBar = {
            TopAppBar(title = {
                Column {
                    Text("Hacker News", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val failing = info != null && info.fails >= 3
                    val note = when {
                        vm.hnChecking -> "Checking for changes…"
                        info == null || info.polled <= 0 -> null
                        failing -> "Not updating · last read ${age(info.polled)}"
                        else -> "Updated ${age(info.polled)}"
                    }
                    if (note != null) Text(
                        note, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (failing && !vm.hnChecking) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }, actions = {
                // the front page is not in the feed list: its name and "Unsubscribe" are reached from here
                if (info != null) {
                    var menuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Unsubscribe…") }, onClick = { menuOpen = false; onManage() })
                    }
                }
            })
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = vm.hnLoading,
            onRefresh = { vm.loadHn() },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            val err = vm.hnError
            val posts = vm.hnPosts
            when {
                err != null && posts.isEmpty() -> CenterMessage(err, "Try again") { vm.loadHn() }
                posts.isEmpty() && (vm.hnLoading || vm.hnSupported == null) -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
                posts.isEmpty() -> CenterMessage(
                    when {
                        vm.hnSupported == false ->
                            "The server doesn't provide the Hacker News front page yet. It needs a newer version."
                        info == null ->
                            "The server has no Hacker News feed. Add news.ycombinator.com under Feeds to see its " +
                                "front page here."
                        info.error != null -> "The server couldn't read Hacker News (${info.error})."
                        else -> "The server hasn't read the front page yet."
                    },
                    if (vm.hnSupported == false) null else "Try again",
                ) { vm.loadHn() }
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    if (err != null) item(key = "error") {
                        Text(
                            err, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(posts, key = { it.id }) { post ->
                        HnRow(
                            post = post, accent = feedColor(vm.feed(post.feedId), vm.icons),
                            onOpen = { onOpen(post) }, onComments = { onComments(post) },
                            onRead = { vm.setRead(post, !post.read) }, onStar = { vm.toggleStar(post) },
                            onSummary = if (vm.canSummarise && post.link != null) ({ vm.summarise(post) }) else null,
                            onShare = { onShare(post) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }
}

/**
 * One story as on the site: its place, the title with the linked site, then points, age and the comments.
 * Tap opens the article, "comments" the discussion, long-press a menu. Read stories are grey.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HnRow(
    post: Post, accent: Int, onOpen: () -> Unit, onComments: () -> Unit, onRead: () -> Unit, onStar: () -> Unit,
    onSummary: (() -> Unit)?, onShare: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val tone = readable(accent, isDark(), scheme.surface.toArgb()).copy(alpha = if (post.read) 0.6f else 1f)
    val titleColor = if (post.read) scheme.onSurface.copy(alpha = 0.45f) else scheme.onSurface
    val subColor = scheme.onSurfaceVariant.copy(alpha = if (post.read) 0.5f else 1f)
    val time = remember(post.published) { age(post.published) }
    // a text post (Ask HN, ...) links to itself: no site to name
    val site = remember(post.link) { if (HackerNews.itemId(post.link) != null) null else hostOf(post.link) }
    Box {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(onClick = onOpen, onLongClickLabel = "More actions", onLongClick = { menu = true })
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(if (post.read) "Mark as unread" else "Mark as read") { onRead(); true },
                    )
                }
                .padding(start = 8.dp, end = 12.dp, top = 10.dp),
        ) {
            Text(
                post.hnRank?.let { "$it." } ?: "", color = subColor, textAlign = TextAlign.End, maxLines = 1,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(34.dp).padding(top = 1.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    buildAnnotatedString {
                        append(post.title)
                        if (site != null) withStyle(
                            SpanStyle(color = subColor, fontSize = MaterialTheme.typography.labelMedium.fontSize,
                                fontWeight = FontWeight.Normal),
                        ) { append("  ($site)") }
                    },
                    color = titleColor, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (post.read) FontWeight.Normal else FontWeight.SemiBold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val points = post.hnPoints?.let { if (it == 1) "1 point" else "$it points" }
                    Text(
                        listOfNotNull(points, time.ifBlank { null }).joinToString("  ·  "), color = subColor, maxLines = 1,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (post.starred) Icon(
                        Icons.Filled.Star, contentDescription = "Starred", tint = tone,
                        modifier = Modifier.padding(start = 6.dp).size(14.dp),
                    )
                    Text(
                        when (val n = post.hnComments) {
                            null -> "Comments"
                            1 -> "1 comment"
                            else -> "$n comments"
                        },
                        color = tone, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onComments).padding(horizontal = 8.dp, vertical = 10.dp),
                    )
                    if (onSummary != null) Text(
                        "Summary", color = tone, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSummary)
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                    )
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (post.read) "Mark as unread" else "Mark as read") }, onClick = { menu = false; onRead() })
            DropdownMenuItem(text = { Text(if (post.starred) "Remove star" else "Star") }, onClick = { menu = false; onStar() })
            DropdownMenuItem(text = { Text("Open comments") }, onClick = { menu = false; onComments() })
            if (onSummary != null) DropdownMenuItem(text = { Text("Summarise") }, onClick = { menu = false; onSummary() })
            if (post.link != null) DropdownMenuItem(text = { Text("Share link") }, onClick = { menu = false; onShare() })
        }
    }
}

/** Picks up the outcome of a dialog action from the ViewModel (it survives the screen being rebuilt meanwhile). */
@Composable
private fun ActionOutcome(vm: ReaderViewModel, kind: String, onOk: () -> Unit, onError: (String) -> Unit) {
    val result = vm.actionResult
    LaunchedEffect(result) {
        if (result != null && result.kind == kind) {
            vm.actionResult = null
            if (result.error == null) onOk() else onError(result.error)
        }
    }
}

@Composable
private fun CenterMessage(text: String, action: String?, onAction: () -> Unit) {
    // scrollable so that pull-to-refresh still works on an empty list
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/** Bottom sheet with the AI summary of a post's article. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SummarySheet(vm: ReaderViewModel, post: Post, onOpen: () -> Boolean) {
    ModalBottomSheet(
        onDismissRequest = { vm.closeSummary() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            val context = LocalContext.current
            val text = vm.summaryText
            val error = vm.summaryError
            // title and summary can be selected by a long press, to copy a part of them
            androidx.compose.foundation.text.selection.SelectionContainer {
                Column {
                    Text(post.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    if (text != null) Text(text, style = MaterialTheme.typography.bodyLarge)
                }
            }
            when {
                text != null -> Unit
                error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Reading the article…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (text != null) Text(
                    "Summary by Gemini; may contain mistakes.", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                ) else Spacer(Modifier.weight(1f))
                if (error != null) TextButton(onClick = { vm.summarise(post) }) { Text("Try again") }
                if (text != null) TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    runCatching {               // some phones throw here when the clipboard is busy
                        clipboard?.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "Summary", post.title + "\n\n" + text + "\n\n" + post.link,
                            ),
                        )
                    }
                    // Android 13+ shows its own "copied" note
                    if (android.os.Build.VERSION.SDK_INT < 33) {
                        android.widget.Toast.makeText(context, "Summary copied", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Copy") }
                TextButton(onClick = {
                    if (onOpen()) vm.setRead(post, true)
                    vm.closeSummary()
                }) { Text("Open article") }
            }
        }
    }
}

@Composable
private fun DayHeader(label: String) {
    Text(
        label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

/**
 * One post: the feed's icon, its name in the feed's colour, title, excerpt. Unread posts sit on a light shade of
 * the feed's colour; read ones are grey on the plain background. Swipe left toggles read, long-press opens a menu.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun PostRow(
    post: Post, feed: Feed?, icons: IconStore, showFeedName: Boolean, onOpen: () -> Unit, onRead: () -> Unit,
    onReadAbove: () -> Unit, onStar: () -> Unit, onSummary: (() -> Unit)?, onComments: () -> Unit, onShare: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val dark = isDark()
    val raw = feedColor(feed, icons)
    val accent = readable(raw, dark, scheme.surface.toArgb())
    val time = remember(post.published) { age(post.published) }
    val linkHost = remember(post.link) { hostOf(post.link) }
    val titleColor = if (post.read) scheme.onSurface.copy(alpha = 0.45f) else scheme.onSurface
    val subColor = scheme.onSurfaceVariant.copy(alpha = if (post.read) 0.5f else 1f)
    val shape = RoundedCornerShape(16.dp)
    // own small swipe, left only: a move to the right is left alone, so the feed drawer still opens over the list
    var dragX by remember { mutableFloatStateOf(0f) }
    val swiping by remember { derivedStateOf { dragX < 0f } }
    val trigger = with(LocalDensity.current) { 88.dp.toPx() }
    val armed by remember(trigger) { derivedStateOf { dragX <= -trigger } }
    val latestOnRead by rememberUpdatedState(onRead)
    var settle by remember { mutableStateOf<Job?>(null) }
    Box(Modifier.padding(horizontal = 8.dp, vertical = 3.dp).clip(shape)) {
        if (swiping) Box(
            Modifier.matchParentSize().background(accent.copy(alpha = 0.25f)).padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                if (post.read) "Unread" else "Read", fontWeight = FontWeight.SemiBold,
                color = accent.copy(alpha = if (armed) 1f else 0.45f),
            )
        }
        Box(
            Modifier.offset { IntOffset(dragX.roundToInt(), 0) }
                .pointerInput(trigger) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var start = 0f
                        val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            if (over < 0f) {
                                change.consume()
                                start = over
                            }
                        }
                        if (first != null && start < 0f) {
                            settle?.cancel()
                            dragX = (dragX + start).coerceIn(-trigger * 1.6f, 0f)   // may still be sliding back
                            val finished = horizontalDrag(first.id) { change ->
                                dragX = (dragX + change.positionChange().x).coerceIn(-trigger * 1.6f, 0f)
                                change.consume()
                            }
                            if (finished && dragX <= -trigger) latestOnRead()
                            settle = scope.launch { animate(dragX, 0f) { value, _ -> dragX = value } }
                        }
                    }
                }
                .background(scheme.surface),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(if (post.read) Color.Transparent else Color(raw).copy(alpha = if (dark) 0.16f else 0.09f))
                    .combinedClickable(onClick = onOpen, onLongClickLabel = "More actions", onLongClick = { menu = true })
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(if (post.read) "Mark as unread" else "Mark as read") { latestOnRead(); true },
                        )
                    }
                    .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = if (onSummary != null) 4.dp else 12.dp),
            ) {
                FeedIcon(feed, icons, 36.dp, Modifier.padding(top = 2.dp), dim = post.read)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val name = if (showFeedName) feed?.title?.ifBlank { null } else null
                        if (name != null) Text(
                            name, color = accent.copy(alpha = if (post.read) 0.6f else 1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false),
                        )
                        val meta = listOfNotNull(time.ifBlank { null }, post.topic).joinToString("  ·  ")
                        if (meta.isNotBlank()) Text(
                            if (name != null) "  ·  $meta" else meta, color = subColor, maxLines = 1,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Spacer(Modifier.weight(1f))
                        if (post.starred) Icon(
                            Icons.Filled.Star, contentDescription = "Starred", tint = accent, modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        post.title, color = titleColor, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 2.dp),
                        fontWeight = if (post.read) FontWeight.Normal else FontWeight.SemiBold,
                    )
                    val blurb = post.gist ?: post.excerpt      // the picks carry one line written for them
                    if (blurb.isNotBlank()) Text(
                        blurb, color = subColor, maxLines = if (post.gist != null) 3 else 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp),
                    )
                    // link posts (Hacker News, Reddit): where the link goes, and the discussion
                    val discussion = post.comments != null && post.link != null && post.comments != post.link
                    val host = if (feed?.kind == "hn" || feed?.kind == "reddit") linkHost else null
                    if (host != null || discussion || onSummary != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (host != null) Text(
                            host, color = subColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f, fill = false),
                        )
                        if (discussion) Text(
                            "Comments", color = accent.copy(alpha = if (post.read) 0.6f else 1f),
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = if (host != null) 12.dp else 0.dp)
                                .clip(RoundedCornerShape(8.dp)).clickable(onClick = onComments)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                        )
                        if (onSummary != null) Text(
                            "Summary", color = accent.copy(alpha = if (post.read) 0.6f else 1f),
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = if (host != null || discussion) 8.dp else 0.dp)
                                .clip(RoundedCornerShape(8.dp)).clickable(onClick = onSummary)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(if (post.read) "Mark as unread" else "Mark as read") }, onClick = { menu = false; onRead() })
                DropdownMenuItem(text = { Text("Mark this and above as read") }, onClick = { menu = false; onReadAbove() })
                DropdownMenuItem(text = { Text(if (post.starred) "Remove star" else "Star") }, onClick = { menu = false; onStar() })
                if (post.comments != null && post.link != null) {
                    DropdownMenuItem(text = { Text("Open comments") }, onClick = { menu = false; onComments() })
                }
                if (onSummary != null) DropdownMenuItem(text = { Text("Summarise") }, onClick = { menu = false; onSummary() })
                if (post.link != null) DropdownMenuItem(text = { Text("Share link") }, onClick = { menu = false; onShare() })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeedDrawer(
    vm: ReaderViewModel, onSelect: (Selection) -> Unit, onManage: (Long) -> Unit, onAdd: () -> Unit, onSettings: () -> Unit,
) {
    // feeds with unread posts first, then by name
    var showTopics by rememberSaveable { mutableStateOf(false) }
    val sorted = remember(vm.feeds) {
        vm.feeds.sortedWith(compareByDescending<Feed> { it.unread > 0 }.thenBy { it.title.lowercase() })
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "head") {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Feeds", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = "Add a feed") }
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
            }
        }
        item(key = "all") {
            DrawerRow("All posts", vm.totalUnread, vm.selection == Selection.All, false, { onSelect(Selection.All) }, null) {
                DrawerSymbol(Icons.Filled.Home)
            }
        }
        if (vm.picks > 0) item(key = "picks") {
            DrawerRow(vm.picksTitle, vm.picksUnread, vm.selection == Selection.Picks, false, { onSelect(Selection.Picks) }, null) {
                DrawerSymbol(Icons.Filled.ThumbUp)
            }
        }
        item(key = "starred") {
            DrawerRow("Starred", 0, vm.selection == Selection.Starred, false, { onSelect(Selection.Starred) }, null) {
                DrawerSymbol(Icons.Filled.Star)
            }
        }
        if (vm.topics.isNotEmpty()) {
            item(key = "topicsHead") {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = if (showTopics) "Hide topics" else "Show topics") {
                        showTopics = !showTopics
                    }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Topics", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    Text(
                        when {
                            vm.selection is Selection.OneTopic -> ""
                            showTopics -> "Hide"
                            else -> "Show ${vm.topics.size}"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (showTopics || vm.selection is Selection.OneTopic) items(vm.topics, key = { "topic:" + it.name }) { topic ->
                val tone = TopicColors[(topic.name.hashCode() and 0x7fffffff) % TopicColors.size]
                DrawerRow(
                    topic.name, topic.unread, vm.selection == Selection.OneTopic(topic.name), false,
                    { onSelect(Selection.OneTopic(topic.name)) }, null,
                    badge = readable(tone.toArgb(), isDark(), MaterialTheme.colorScheme.surfaceContainerLow.toArgb()),
                ) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(12.dp).clip(RoundedCornerShape(50)).background(tone))
                    }
                }
            }
        }
        item(key = "div") { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
        items(sorted, key = { it.id }) { feed ->
            DrawerRow(
                feed.title, feed.unread, vm.selection == Selection.OneFeed(feed.id), feed.fails >= 3,
                { onSelect(Selection.OneFeed(feed.id)) }, { onManage(feed.id) },
                badge = readable(feedColor(feed, vm.icons), isDark(), MaterialTheme.colorScheme.surfaceContainerLow.toArgb()),
            ) { FeedIcon(feed, vm.icons, 28.dp, dim = feed.unread == 0) }
        }
        item(key = "hint") {
            Text(
                "Long-press a feed to rename or unsubscribe.",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerSymbol(image: ImageVector) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Icon(image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    title: String, unread: Int, selected: Boolean, failing: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)?,
    badge: Color? = null, icon: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = if (selected) scheme.secondaryContainer else scheme.surface.copy(alpha = 0f)) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            Spacer(Modifier.width(14.dp))
            Text(
                title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Normal,
                color = if (unread > 0 || selected) scheme.onSurface else scheme.onSurfaceVariant,
            )
            if (failing) Text("not updating", style = MaterialTheme.typography.labelSmall, color = scheme.error, modifier = Modifier.padding(start = 8.dp))
            if (unread > 0) {
                val tone = badge ?: scheme.primary
                Text(
                    unread.toString(), style = MaterialTheme.typography.labelLarge, color = tone, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(50)).background(tone.copy(alpha = 0.14f))
                        .padding(horizontal = 9.dp, vertical = 2.dp),
                )
            }
        }
    }
}

private val TopicColors = listOf(
    Color(0xFF1E88E5), Color(0xFF43A047), Color(0xFF8E24AA), Color(0xFFE53935), Color(0xFF00897B), Color(0xFFF4511E),
    Color(0xFF3949AB), Color(0xFF7CB342),
)

/** The owner's own words for what they do and don't want to read; the server rates posts with them. */
@Composable
private fun InterestsDialog(vm: ReaderViewModel, onClose: () -> Unit) {
    val loaded = vm.interests
    var likes by rememberSaveable(loaded) { mutableStateOf(loaded?.first ?: "") }
    var dislikes by rememberSaveable(loaded) { mutableStateOf(loaded?.second ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    ActionOutcome(vm, "interests", onOk = onClose) { error = it }
    // after the system restarted the app the dialog is back, but what it showed is gone
    LaunchedEffect(Unit) { if (vm.interests == null && vm.interestsError == null && !vm.interestsLoading) vm.loadInterests() }
    AlertDialog(
        onDismissRequest = { if (!vm.busy) onClose() },
        title = { Text("My interests") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Posts are rated by what you open and star, plus what you write here. The rating decides the " +
                        "daily picks and the \"Sort by interest\" order.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val loadError = vm.interestsError
                when {
                    loadError != null -> {
                        Text(loadError, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { vm.loadInterests() }) { Text("Try again") }
                    }
                    loaded == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else -> {
                        OutlinedTextField(
                            value = likes, onValueChange = { likes = it.take(600); error = null }, enabled = !vm.busy,
                            label = { Text("I want to read about") }, placeholder = { Text("Kotlin, Compose, home lab…") },
                            minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = dislikes, onValueChange = { dislikes = it.take(600); error = null }, enabled = !vm.busy,
                            label = { Text("I'm not interested in") }, placeholder = { Text("crypto, hiring posts…") },
                            minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !vm.busy && loaded != null, onClick = { vm.saveInterests(likes, dislikes) }) {
                Text(if (vm.busy) "Saving…" else "Save")
            }
        },
        dismissButton = { TextButton(enabled = !vm.busy, onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun AddFeedDialog(vm: ReaderViewModel, initial: String, onClose: () -> Unit) {
    // the address the dialog was opened with; a later share must not replace what is being typed or checked
    var url by rememberSaveable { mutableStateOf(initial) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    ActionOutcome(vm, "add", onOk = onClose) { error = it }
    AlertDialog(
        onDismissRequest = { if (!vm.busy) onClose() },
        title = { Text("Add a feed") },
        text = {
            Column {
                OutlinedTextField(
                    value = url, onValueChange = { url = it; error = null }, singleLine = true,
                    label = { Text("Feed or site address") }, enabled = !vm.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "A feed link, or just the site's address: the feed is looked up for you.",
                    style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !vm.busy && url.isNotBlank(), onClick = {
                val u = url.trim().let { if (it.contains("://")) it else "https://$it" }
                vm.addFeed(u)
            }) { Text(if (vm.busy) "Checking…" else "Subscribe") }
        },
        dismissButton = { TextButton(enabled = !vm.busy, onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun ManageFeedDialog(vm: ReaderViewModel, feed: Feed, onClose: () -> Unit) {
    var title by rememberSaveable(feed.id) { mutableStateOf(feed.title) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    ActionOutcome(vm, "rename", onOk = onClose) { error = it }
    ActionOutcome(vm, "delete", onOk = onClose) { error = it; confirmDelete = false }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!vm.busy) confirmDelete = false },
            title = { Text("Unsubscribe?") },
            text = { Text("\"${feed.title}\" and its posts (also starred ones) will be removed.") },
            confirmButton = {
                TextButton(enabled = !vm.busy, onClick = {
                    vm.deleteFeed(feed.id)
                }) { Text("Unsubscribe") }
            },
            dismissButton = { TextButton(enabled = !vm.busy, onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!vm.busy) onClose() },
        title = { Text("Feed") },
        text = {
            Column {
                OutlinedTextField(
                    value = title, onValueChange = { title = it; error = null }, singleLine = true,
                    label = { Text("Name") }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth(),
                )
                Text(feed.url, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                if (feed.fails > 0 && feed.error != null) Text(
                    "Last ${feed.fails} checks failed: ${feed.error}",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
                TextButton(enabled = !vm.busy, onClick = { confirmDelete = true }, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Unsubscribe", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !vm.busy && title.isNotBlank(), onClick = {
                if (title.trim() == feed.title) onClose()
                else vm.renameFeed(feed.id, title)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !vm.busy, onClick = onClose) { Text("Close") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupScreen(vm: ReaderViewModel, onClose: (() -> Unit)?) {
    // a personal build can carry defaults (server.properties at build time); a first start then needs one tap
    val fresh = !vm.settings.isConfigured
    var home by rememberSaveable { mutableStateOf(vm.settings.homeUrl.ifBlank { if (fresh) BuildConfig.DEFAULT_HOME_URL else "" }) }
    var away by rememberSaveable { mutableStateOf(vm.settings.awayUrl.ifBlank { if (fresh) BuildConfig.DEFAULT_AWAY_URL else "" }) }
    var key by rememberSaveable { mutableStateOf(vm.settings.key.ifBlank { if (fresh) BuildConfig.DEFAULT_KEY else "" }) }
    var cfId by rememberSaveable { mutableStateOf(vm.settings.cfId.ifBlank { if (fresh) BuildConfig.DEFAULT_CF_ID else "" }) }
    var cfSecret by rememberSaveable { mutableStateOf(vm.settings.cfSecret.ifBlank { if (fresh) BuildConfig.DEFAULT_CF_SECRET else "" }) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    ActionOutcome(vm, "settings", onOk = { onClose?.invoke() }) { error = it }
    if (onClose != null) BackHandler { if (!vm.busy) onClose() }
    Scaffold(topBar = { TopAppBar(title = { Text(if (onClose == null) "Connect to your reader" else "Server settings") }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = home, onValueChange = { home = it; error = null }, singleLine = true, enabled = !vm.busy,
                label = { Text("Address at home") }, placeholder = { Text("http://192.168.x.x:5875") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = away, onValueChange = { away = it; error = null }, singleLine = true, enabled = !vm.busy,
                label = { Text("Address away from home (optional)") }, placeholder = { Text("https://… or a Tailscale address") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = key, onValueChange = { key = it; error = null }, singleLine = true, enabled = !vm.busy,
                label = { Text("Key") }, supportingText = { Text("TOKEN from rss-reader.config on the server") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Only if the away address is behind Cloudflare Access:",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = cfId, onValueChange = { cfId = it; error = null }, singleLine = true, enabled = !vm.busy,
                label = { Text("Cloudflare client ID (optional)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = cfSecret, onValueChange = { cfSecret = it; error = null }, singleLine = true, enabled = !vm.busy,
                label = { Text("Cloudflare client secret (optional)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !vm.busy, onClick = {
                    vm.saveSettings(home, away, key, cfId, cfSecret)
                }) { Text(if (vm.busy) "Connecting…" else "Save and connect") }
                if (onClose != null) TextButton(enabled = !vm.busy, onClick = onClose) { Text("Cancel") }
            }
        }
    }
}
