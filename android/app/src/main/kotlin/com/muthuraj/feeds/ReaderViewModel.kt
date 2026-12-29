package com.muthuraj.feeds

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Selection {
    data object All : Selection
    data object Starred : Selection
    data class OneFeed(val id: Long) : Selection
    /** The newest daily digest: the posts the server expects the owner to like most. */
    data object Picks : Selection
    data class OneTopic(val name: String) : Selection
}

/** Outcome of a dialog action (add / rename / delete feed, save settings); error == null means it worked. */
data class ActionResult(val kind: String, val error: String?)

/** All state lives on the main thread; only the network calls run on Dispatchers.IO. */
class ReaderViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app).also { it.applyBuildDefaults() }
    private val api = Api(settings)
    val icons = IconStore(api, java.io.File(app.cacheDir, "icons"), viewModelScope)

    var configured by mutableStateOf(settings.isConfigured); private set
    var feeds by mutableStateOf(listOf<Feed>()); private set
    var totalUnread by mutableStateOf(0); private set
    var selection by mutableStateOf<Selection>(Selection.All); private set
    var unreadOnly by mutableStateOf(settings.unreadOnly); private set
    var oldestFirst by mutableStateOf(settings.oldestFirst); private set
    var byInterest by mutableStateOf(settings.byInterest); private set    // most interesting first, not newest first
    var topics by mutableStateOf(listOf<Topic>()); private set
    var canRate by mutableStateOf(false); private set       // the server rates posts (topics, interest order, picks)
    var picks by mutableStateOf(0); private set             // posts in the newest digest
    var picksUnread by mutableStateOf(0); private set
    var picksDay by mutableStateOf<String?>(null); private set
    private var pickIds: Set<Long> = emptySet()

    // ---- the Hacker News tab: the front page as the server last read it. Its own list, loading and error
    // state; its stories are in none of the unread counters above (the server leaves them out there too).
    var hnPosts by mutableStateOf(listOf<Post>()); private set
    var hnLoading by mutableStateOf(false); private set
    /** The server was asked to read the front page again; the list follows when it has. */
    var hnChecking by mutableStateOf(false); private set
    var hnError by mutableStateOf<String?>(null); private set
    /** What the server said about its front page with the list on screen; null = none, or not loaded. */
    var hnInfo by mutableStateOf<HnInfo?>(null); private set
    /** false = the server is too old to have a front-page list; null = not asked yet. */
    var hnSupported by mutableStateOf<Boolean?>(null); private set
    /** Stand-in for the Hacker News feed (it is not in [feeds]), so its posts keep their look in the picks. */
    private var hnFeed by mutableStateOf<Feed?>(null)
    /** Set when the screen should move to a tab ("feeds" or "hn"); the screen clears it. */
    var showTab by mutableStateOf<String?>(null)
    private var hnGeneration = 0
    private var hnLoadedAt = 0L
    private var hnBusy = false                          // a front-page request (or the wait for a new reading) runs
    private val hnSinceLoad = HashMap<Long, Boolean>()  // read state set while it runs
    private val hnStarsSinceLoad = HashMap<Long, Boolean>()     // ... and stars confirmed meanwhile

    /** The order of the list on screen: by interest (no day headers), decided when its first page was asked for. */
    var listByInterest by mutableStateOf(false); private set
    private var interestsLoad = 0
    var interestsLoading = false; private set
    private var listServerTime = 0L     // the server's clock when the list on screen was loaded
    /** The owner's topic lists while the interests dialog is open: (likes, dislikes); null = not loaded. */
    var interests by mutableStateOf<Pair<String, String>?>(null); private set
    var interestsError by mutableStateOf<String?>(null); private set
    var posts by mutableStateOf(listOf<Post>()); private set
    var loading by mutableStateOf(false); private set
    var loadingMore by mutableStateOf(false); private set
    var loadMoreFailed by mutableStateOf(false); private set
    var endReached by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    /** Short notices for the snackbar; a channel, so equal texts in a row are all delivered. */
    val messages = Channel<String>(Channel.BUFFERED)
    var busy by mutableStateOf(false); private set          // a dialog action is running
    var canSummarise by mutableStateOf(false); private set  // the server has a summary service set up
    /** The post whose summary sheet is open, with its text or error once the server has answered. */
    var summaryPost by mutableStateOf<Post?>(null); private set
    var summaryText by mutableStateOf<String?>(null); private set
    var summaryError by mutableStateOf<String?>(null); private set
    private val summaries = HashMap<Long, String>()         // made in this session: reopening is instant
    private val summariesRunning = HashSet<Long>()
    private var serverEpoch = 0                             // goes up when another server is configured
    /** A page address shared to the app from a browser: the add-feed dialog opens with it. */
    var sharedUrl by mutableStateOf<String?>(null)
    var actionResult by mutableStateOf<ActionResult?>(null)  // kept here so it survives fold / rotation

    /** Goes up each time a list arrives that should be shown from its top (new selection, filter, refresh). */
    var listVersion by mutableStateOf((SystemClock.elapsedRealtime() and 0x3fffffff).toInt()); private set

    private var cursor: String? = null
    private var pagesLoaded = 0
    private var listMaxId = -1L              // newest post id when the list was loaded: "mark all read" stops there
    private var generation = 0               // drops answers that belong to an older list
    private var lastLoad = 0L                // last contact that refreshed the counters
    private var listLoadedAt = 0L            // when the list itself was last loaded
    private val pending = LinkedHashMap(settings.pendingMarks)
    private val sinceLoad = HashMap<Long, Boolean>()   // read state set after the running reload asked the server
    private val pendingStars = HashMap<Long, Boolean>() // star changes the server has not confirmed yet
    private val starBase = HashMap<Long, Boolean>()     // what the server had before such a change (for undoing it)
    private val starsSinceLoad = HashMap<Long, Boolean>() // stars confirmed after the running reload asked the server
    private var countsEpoch = 0              // goes up when the counters change locally: older answers are dropped
    private val flushLock = Mutex()
    private var flushFailures = 0            // lets flushes that queued up behind a failed one give up at once
    private val starLock = Mutex()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun say(text: String) {
        messages.trySend(text)
    }

    private fun text(e: Exception): String = (e as? ApiException)?.message ?: "Something went wrong (${e.javaClass.simpleName})"

    val title: String
        get() = when (val s = selection) {
            Selection.All -> "All posts"
            Selection.Starred -> "Starred"
            is Selection.OneFeed -> feeds.firstOrNull { it.id == s.id }?.title ?: "Feed"
            Selection.Picks -> picksTitle
            is Selection.OneTopic -> s.name
        }

    /** "Today's picks", or the day of an older digest (no new one was made since). */
    val picksTitle: String
        get() {
            val day = picksDay
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            if (day == null || day == fmt.format(java.util.Date())) return "Today's picks"
            val date = try { fmt.parse(day) } catch (e: java.text.ParseException) { null } ?: return "Picks"
            return "Picks of " + java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(date)
        }

    /** Unread posts in the current selection; null where a count makes no sense. */
    val selectionUnread: Int?
        get() = when (val s = selection) {
            Selection.All -> totalUnread
            Selection.Starred -> null
            is Selection.OneFeed -> feeds.firstOrNull { it.id == s.id }?.unread
            Selection.Picks -> picksUnread
            is Selection.OneTopic -> topics.firstOrNull { it.name == s.name }?.unread ?: 0
        }

    /** The server's counters for topics and picks, from a feed list. */
    private fun takeExtras(list: FeedList) {
        topics = list.topics
        canRate = list.interest
        picks = list.picks
        picksUnread = list.picksUnread
        picksDay = list.picksDay
        pickIds = list.pickIds
        hnFeed = list.hn?.feed
    }

    private fun wantsInterest(sel: Selection, rated: Boolean) =
        byInterest && rated && sel != Selection.Starred && sel != Selection.Picks

    private val feedMap by derivedStateOf { feeds.associateBy { it.id } }

    fun feed(id: Long): Feed? = feedMap[id] ?: hnFeed?.takeIf { it.id == id }

    /** The Hacker News tab came on screen (or the app came back to it): reload what is older than 5 minutes. */
    fun hnShown() {
        if (!configured || hnBusy) return
        if (hnLoadedAt == 0L || SystemClock.elapsedRealtime() - hnLoadedAt > 5 * 60 * 1000L) loadHn() else flush()
    }

    /**
     * Loads the front page. The server reads Hacker News every 10 minutes by itself; if what it has is older than
     * 5 minutes it is asked to read it now, and the list is replaced once more when that reading is in.
     */
    fun loadHn() {
        val gen = ++hnGeneration
        hnLoading = true
        hnChecking = false
        hnError = null
        hnBusy = true
        hnSinceLoad.clear()
        hnStarsSinceLoad.clear()
        viewModelScope.launch {
            try {
                flushNow()
                val page = io { api.hnPosts() }
                if (gen != hnGeneration) return@launch
                takeHn(page)
                hnLoading = false
                val info = page.info ?: return@launch
                if (page.now - info.polled <= 5 * 60) return@launch
                // never read yet (just subscribed, or a new server): its first reading is already on the way
                val queued = if (info.polled <= 0 && info.fails == 0) 1 else try {
                    io { api.refresh(info.feedId) }
                } catch (e: ApiException) {
                    0                       // the list is on screen; the next load asks again
                }
                if (queued == 0 || gen != hnGeneration) return@launch
                hnChecking = true
                // one reading takes the server some 10 to 30 seconds
                for (attempt in 1..8) {
                    delay(6000)
                    if (gen != hnGeneration) return@launch
                    val again = try {
                        io { api.hnPosts() }
                    } catch (e: ApiException) {
                        continue
                    }
                    if (gen != hnGeneration) return@launch
                    // a new reading, or the server's attempt failed: either way there is nothing more to wait for
                    if (again.info?.polled != info.polled || again.info?.fails != info.fails) {
                        takeHn(again)
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == hnGeneration) hnError = text(e)
            } finally {
                if (gen == hnGeneration) {
                    hnLoading = false
                    hnChecking = false
                    hnBusy = false
                }
            }
        }
    }

    private fun takeHn(page: HnPage) {
        hnSupported = page.supported
        hnInfo = page.info
        if (page.supported) hnFeed = page.info?.feed
        hnPosts = overlay(page.posts, hnSinceLoad, hnStarsSinceLoad)
        hnLoadedAt = SystemClock.elapsedRealtime()
    }

    /** Is this a story of the Hacker News front-page feed? Those are in no unread counter but the picks'. */
    private fun uncounted(post: Post) = post.feedId == hnFeed?.id

    /** The list and its paging position belong to one query: drop both when the query changes. */
    private fun clearList() {
        posts = emptyList()
        cursor = null
        endReached = false
        pagesLoaded = 0
        listMaxId = -1
    }

    fun select(s: Selection) {
        if (s == Selection.Picks) picksDay?.let { settings.lastDigestDay = it }     // seen: no automatic jump later
        selection = s
        clearList()             // never show the previous list under the new title
        reload()
    }

    // named change*: a "var x; private set" property already owns the JVM name setX
    fun changeUnreadOnly(v: Boolean) {
        unreadOnly = v
        settings.unreadOnly = v
        clearList()
        reload()
    }

    fun changeByInterest(v: Boolean) {
        byInterest = v
        settings.byInterest = v
        clearList()
        reload()
    }

    fun changeOldestFirst(v: Boolean) {
        oldestFirst = v
        settings.oldestFirst = v
        clearList()
        reload()
    }

    fun onResume() {
        if (!configured || loading) return
        val now = SystemClock.elapsedRealtime()
        val stale = lastLoad == 0L || now - lastLoad > 10 * 60 * 1000L
        when {
            // deep in a long list (e.g. back from an article): keep the place, only update the counters -
            // unless the list is hours old
            stale && pagesLoaded > 1 && now - listLoadedAt < 3 * 3600 * 1000L -> refreshCounts()
            stale -> reload(auto = true)
            else -> flush()
        }
    }

    /** Pull to refresh: asks the server to poll the feeds now, then reloads. */
    fun refresh() = reload(askServer = true)

    /** auto = the app was opened or came back after a while (not an action of the user on the list). */
    fun reload(askServer: Boolean = false, scrollTop: Boolean = true, auto: Boolean = false) {
        val gen = ++generation
        val sel = selection
        loading = true
        loadingMore = false
        loadMoreFailed = false
        error = null
        sinceLoad.clear()       // here, not later: marks made from now on must survive this reload's answer
        starsSinceLoad.clear()
        viewModelScope.launch {
            try {
                val reachable = flushNow()
                if (askServer && reachable) try {
                    val queued = io { api.refresh() }
                    if (queued > 0) say("Checking $queued feeds. New posts show up as they arrive.")
                } catch (e: ApiException) {
                    // the lists below report a server that can't be reached
                }
                val list = io { api.feeds() }
                val rate = wantsInterest(sel, list.interest)
                val page = io { loadPage(sel, null, rate) }
                if (gen != generation) return@launch
                feeds = list.feeds
                totalUnread = list.totalUnread
                canSummarise = list.summaries
                takeExtras(list)
                // a new digest has arrived (the morning notification): show it once, instead of the full list
                val day = list.picksDay
                if (auto && sel == Selection.All && day != null && day != settings.lastDigestDay && list.picksUnread > 0 &&
                    day == java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                ) {
                    settings.lastDigestDay = day
                    showTab = "feeds"           // the picks are there, also when the app was left on Hacker News
                    select(Selection.Picks)
                    return@launch
                }
                countsEpoch++
                listByInterest = rate
                posts = overlay(page.posts)
                cursor = page.nextCursor
                pagesLoaded = 1
                endReached = page.nextCursor == null
                listMaxId = page.maxId
                listServerTime = list.now
                lastLoad = SystemClock.elapsedRealtime()
                listLoadedAt = lastLoad
                if (scrollTop) listVersion++
                if (sel is Selection.OneFeed && list.feeds.none { it.id == sel.id }) {
                    select(Selection.All)           // the feed is gone (unsubscribed elsewhere)
                } else if (sinceLoad.isNotEmpty() || pending.isNotEmpty()) {
                    refreshCounts()                 // the counters above may predate a change made meanwhile
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) error = text(e)
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    /** Unread counters only (the list and the scroll position stay). */
    private fun refreshCounts() {
        viewModelScope.launch {
            try {
                flushNow()
                if (pending.isNotEmpty()) return@launch      // the server doesn't know our changes yet
                val epoch = countsEpoch
                val list = io { api.feeds() }
                if (pending.isNotEmpty() || epoch != countsEpoch) return@launch
                feeds = list.feeds
                totalUnread = list.totalUnread
                takeExtras(list)
                lastLoad = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // counters are refreshed again with the next list
            }
        }
    }

    private fun loadPage(sel: Selection, cursor: String?, rate: Boolean): PostPage = api.posts(
        feedId = (sel as? Selection.OneFeed)?.id,
        unreadOnly = unreadOnly && sel != Selection.Starred && sel != Selection.Picks,
        starred = sel == Selection.Starred,
        oldestFirst = oldestFirst && !rate,
        cursor = cursor,
        topic = (sel as? Selection.OneTopic)?.name,
        byInterest = rate,
        digest = sel == Selection.Picks,
    )

    /** retry = the user tapped "Try again" after a failed page. */
    fun loadMore(retry: Boolean = false) {
        val c = cursor ?: return
        if (loading || loadingMore || endReached || (loadMoreFailed && !retry)) return
        val gen = generation
        val sel = selection
        val rate = listByInterest       // the cursor belongs to the order the first page was loaded in
        loadingMore = true
        loadMoreFailed = false
        viewModelScope.launch {
            try {
                val page = io { loadPage(sel, c, rate) }
                if (gen != generation) return@launch
                val known = posts.mapTo(HashSet()) { it.id }
                posts = posts + overlay(page.posts).filter { it.id !in known }
                cursor = page.nextCursor
                pagesLoaded++
                endReached = page.nextCursor == null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) loadMoreFailed = true
            } finally {
                if (gen == generation) loadingMore = false
            }
        }
    }

    /** Read state the user set wins over an answer the server prepared before it knew about it. */
    private fun overlay(
        list: List<Post>, sinceLoad: Map<Long, Boolean> = this.sinceLoad,
        starsSinceLoad: Map<Long, Boolean> = this.starsSinceLoad,
    ): List<Post> =
        if (pending.isEmpty() && sinceLoad.isEmpty() && pendingStars.isEmpty() && starsSinceLoad.isEmpty()) list
        else list.map { p ->
            val read = pending[p.id] ?: sinceLoad[p.id] ?: p.read
            val starred = pendingStars[p.id] ?: starsSinceLoad[p.id] ?: p.starred
            if (read == p.read && starred == p.starred) p else p.copy(read = read, starred = starred)
        }

    fun setRead(post: Post, read: Boolean) {
        // a Hacker News story can be on screen in two lists (the picks and the front page): both follow
        val current = posts.firstOrNull { it.id == post.id } ?: hnPosts.firstOrNull { it.id == post.id } ?: post
        if (current.read == read) return
        posts = posts.map { if (it.id == post.id) it.copy(read = read) else it }
        hnPosts = hnPosts.map { if (it.id == post.id) it.copy(read = read) else it }
        val delta = if (read) -1 else 1
        if (!uncounted(post)) {
            feeds = feeds.map { if (it.id == post.feedId) it.copy(unread = (it.unread + delta).coerceAtLeast(0)) else it }
            totalUnread = (totalUnread + delta).coerceAtLeast(0)
            if (current.topic != null) {
                topics = topics.map { if (it.name == current.topic) it.copy(unread = (it.unread + delta).coerceAtLeast(0)) else it }
            }
        }
        if (post.id in pickIds) picksUnread = (picksUnread + delta).coerceIn(0, picks)
        countsEpoch++
        pending[post.id] = read
        if (loading) sinceLoad[post.id] = read
        if (hnBusy) hnSinceLoad[post.id] = read
        settings.pendingMarks = pending
        flush()
    }

    /** The post was opened (article, comments, summary): the server learns the owner's taste from this. */
    fun opened(post: Post) {
        viewModelScope.launch {
            try {
                io { api.opened(listOf(post.id)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // only a hint for the ranking: not worth a message or a retry
            }
        }
    }

    fun loadInterests() {
        interests = null
        interestsError = null
        val mine = ++interestsLoad
        interestsLoading = true
        viewModelScope.launch {
            try {
                val got = io { api.interests() }
                if (mine == interestsLoad) interests = got
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine == interestsLoad) interestsError = text(e)
            } finally {
                if (mine == interestsLoad) interestsLoading = false
            }
        }
    }

    fun saveInterests(likes: String, dislikes: String) = action("interests") {
        io { api.saveInterests(likes.trim(), dislikes.trim()) }
        say("Saved. Unread posts are being rated again; this takes a few minutes.")
    }

    fun summarise(post: Post) {
        opened(post)
        summaryPost = post
        summaryError = null
        summaryText = summaries[post.id]
        if (summaryText != null || post.id in summariesRunning) return     // one request per post
        summariesRunning += post.id
        val server = serverEpoch
        viewModelScope.launch {
            try {
                val text = io { api.summary(post.id) }
                if (server != serverEpoch) return@launch        // answer of a server we have left
                summaries[post.id] = text
                if (summaryPost?.id == post.id) {
                    summaryText = text
                    summaryError = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (summaryPost?.id == post.id && summaryText == null) summaryError = text(e)
            } finally {
                summariesRunning -= post.id
            }
        }
    }

    fun closeSummary() {
        summaryPost = null
        summaryText = null
        summaryError = null
    }

    /** How many posts [markReadUpTo] would mark. */
    fun unreadUpTo(post: Post): Int {
        val index = posts.indexOfFirst { it.id == post.id }
        return if (index < 0) 0 else posts.take(index + 1).count { !it.read }
    }

    /** Marks the given post and every unread post shown above it as read. */
    fun markReadUpTo(post: Post) {
        val index = posts.indexOfFirst { it.id == post.id }
        if (index < 0) return
        val ids = posts.take(index + 1).filter { !it.read }
        if (ids.isEmpty()) return
        val idSet = ids.mapTo(HashSet()) { it.id }
        val counted = ids.filterNot { uncounted(it) }       // Hacker News stories among the picks: no counter but theirs
        val perFeed = counted.groupingBy { it.feedId }.eachCount()
        val perTopic = counted.mapNotNull { it.topic }.groupingBy { it }.eachCount()
        topics = topics.map { t -> perTopic[t.name]?.let { t.copy(unread = (t.unread - it).coerceAtLeast(0)) } ?: t }
        picksUnread = (picksUnread - ids.count { it.id in pickIds }).coerceAtLeast(0)
        posts = posts.map { if (it.id in idSet) it.copy(read = true) else it }
        hnPosts = hnPosts.map { if (it.id in idSet) it.copy(read = true) else it }
        feeds = feeds.map { f -> perFeed[f.id]?.let { f.copy(unread = (f.unread - it).coerceAtLeast(0)) } ?: f }
        totalUnread = (totalUnread - counted.size).coerceAtLeast(0)
        countsEpoch++
        for (id in idSet) {
            pending[id] = true
            if (loading) sinceLoad[id] = true
            if (hnBusy) hnSinceLoad[id] = true
        }
        settings.pendingMarks = pending
        say(if (ids.size == 1) "1 post marked read" else "${ids.size} posts marked read")
        flush()
    }

    private fun flush() {
        if (pending.isEmpty()) return
        viewModelScope.launch { flushNow() }
    }

    /**
     * Sends the queued read/unread changes. Failures stay queued (also across app restarts) for the next try.
     * Returns false when the server could not be reached.
     */
    private suspend fun flushNow(): Boolean {
        if (pending.isEmpty()) return true
        val failuresBefore = flushFailures
        flushLock.withLock {
            // the attempt we waited for just failed: don't repeat it for every queued tap
            if (flushFailures != failuresBefore) return false
            val snapshot = HashMap(pending)
            if (snapshot.isEmpty()) return true
            try {
                io {
                    api.mark(snapshot.filterValues { it }.keys, true)
                    api.mark(snapshot.filterValues { !it }.keys, false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // a request the server rejects outright will never succeed: don't let it block the queue for ever
                val rejected = e is ApiException && e.status == 400
                if (!rejected) {
                    flushFailures++
                    return false
                }
            }
            snapshot.forEach { (id, read) -> if (pending[id] == read) pending.remove(id) }
            settings.pendingMarks = pending
        }
        return true
    }

    fun toggleStar(post: Post) {
        val id = post.id
        val current = pendingStars[id]
            ?: (posts.firstOrNull { it.id == id } ?: hnPosts.firstOrNull { it.id == id } ?: post).starred
        if (id !in pendingStars) starBase[id] = current
        pendingStars[id] = !current     // the wish lives here, not in the list (which a reload replaces)
        posts = posts.map { if (it.id == id) it.copy(starred = !current) else it }
        hnPosts = hnPosts.map { if (it.id == id) it.copy(starred = !current) else it }
        viewModelScope.launch {
            // one request at a time, each sending the latest wish: quick taps can't arrive out of order
            starLock.withLock {
                val want = pendingStars[id] ?: return@withLock      // an earlier request already sent it
                try {
                    io { api.star(id, want) }
                    starBase[id] = want             // the server has this now
                    if (loading) starsSinceLoad[id] = want
                    if (hnBusy) hnStarsSinceLoad[id] = want
                    if (pendingStars[id] == want) {
                        pendingStars.remove(id)
                        starBase.remove(id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (pendingStars[id] == want) {     // no newer wish waiting: back to what the server has
                        pendingStars.remove(id)
                        val server = starBase.remove(id) ?: !want
                        posts = posts.map { if (it.id == id) it.copy(starred = server) else it }
                        hnPosts = hnPosts.map { if (it.id == id) it.copy(starred = server) else it }
                    }
                    say(text(e))
                }
            }
        }
    }

    fun markAllRead() {
        val sel = selection
        if (sel == Selection.Starred) return
        if (sel == Selection.Picks) {           // a fixed short list: exactly the posts shown
            posts.lastOrNull()?.let { markReadUpTo(it) }
            return
        }
        if (listMaxId < 0) {
            say("The list hasn't loaded yet.")
            return
        }
        val maxId = listMaxId
        val ratedBefore = listServerTime
        viewModelScope.launch {
            try {
                flushNow()
                // under the flush lock: a "mark unread" tapped meanwhile is sent after this, not before it
                val n = flushLock.withLock {
                    if (pending.isNotEmpty()) null      // earlier changes must reach the server first
                    else io { api.markAllRead((sel as? Selection.OneFeed)?.id, maxId, (sel as? Selection.OneTopic)?.name, ratedBefore) }
                }
                if (n == null) {
                    say("Can't reach the server. Nothing was changed.")
                    return@launch
                }
                say(if (n == 1) "1 post marked read" else if (n > 1) "$n posts marked read" else "Marked read")
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(text(e))
            }
        }
    }

    /** Runs a dialog action; the outcome goes to [actionResult] for the dialog to pick up. */
    private fun action(kind: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        actionResult = null
        viewModelScope.launch {
            try {
                block()
                actionResult = ActionResult(kind, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionResult = ActionResult(kind, text(e))
                // "the connection dropped": it may have gone through, so show what the server has now
                if ((kind == "add" || kind == "delete") && (e as? ApiException)?.status == 0) reload()
            } finally {
                busy = false
            }
        }
    }

    fun addFeed(url: String) = action("add") {
        val feed = io { api.addFeed(url.trim()) }
        say("Subscribed to ${feed.title}")
        if (isHnFront(feed.url)) {
            // the front page is not a feed in the list: it has its own tab
            showTab = "hn"
            reload()
            loadHn()
        } else select(Selection.OneFeed(feed.id))
    }

    fun renameFeed(id: Long, title: String) = action("rename") {
        io { api.renameFeed(id, title.trim()) }
        feeds = feeds.map { if (it.id == id) it.copy(title = title.trim()) else it }
        countsEpoch++           // an older feed list still on its way must not bring the old name back
        if (id == hnFeed?.id) loadHn()      // that one is not in the list: its name comes with the front page
    }

    private fun isHnFront(url: String): Boolean = try {
        val u = java.net.URI(url)
        u.host?.lowercase() == "news.ycombinator.com" && (u.path ?: "").trimEnd('/') in setOf("", "/rss", "/news")
    } catch (e: Exception) {
        false
    }

    fun deleteFeed(id: Long) = action("delete") {
        val wasHn = id == hnFeed?.id
        io { api.deleteFeed(id) }
        if (selection == Selection.OneFeed(id)) select(Selection.All) else reload()
        if (wasHn) loadHn()
    }

    fun saveSettings(home: String, away: String, key: String, cfId: String, cfSecret: String) = action("settings") {
        val newHome = normaliseBaseUrl(home)
        val newAway = normaliseBaseUrl(away)
        val newKey = key.trim()
        val bases = listOf(newHome, newAway).filter { it.isNotBlank() }.distinct()
        if (bases.isEmpty() || newKey.isEmpty()) throw ApiException("Enter at least one server address and the key")
        if (newKey.any { it.code < 0x21 || it.code > 0x7e }) throw ApiException("The key has a character that can't be sent")
        val newCfId = cfId.trim()
        val newCfSecret = cfSecret.trim()
        if ((newCfId + newCfSecret).any { it.code < 0x21 || it.code > 0x7e }) {
            throw ApiException("The Cloudflare ID or secret has a character that can't be sent")
        }
        if (newCfId.isEmpty() != newCfSecret.isEmpty()) throw ApiException("Enter both the Cloudflare ID and secret, or neither")
        if (newCfId.isNotEmpty() && !newAway.startsWith("https://", ignoreCase = true)) {
            throw ApiException("The Cloudflare ID and secret are only sent to an https away address")
        }
        // checked before anything is saved: requests running meanwhile keep using the old, working settings
        io { api.check(Candidate(newHome, newAway, newKey, newCfId, newCfSecret)) }
        val old = listOf(settings.homeUrl, settings.awayUrl).filter { it.isNotBlank() }
        if (old.isNotEmpty() && bases.none { it in old }) {
            // a different server: its post numbers mean other posts, so nothing queued or shown may carry over
            pending.clear()
            sinceLoad.clear()
            summaries.clear()
            serverEpoch++
            settings.pendingMarks = pending
            clearList()
            hnGeneration++
            hnPosts = emptyList()
            hnInfo = null
            hnFeed = null
            hnSupported = null
            hnError = null
            hnLoading = false
            hnChecking = false
            hnBusy = false
            hnLoadedAt = 0
        }
        settings.saveConnection(newHome, newAway, newKey, newCfId, newCfSecret)
        icons.clear()           // another server may use the same feed numbers for other feeds
        configured = true
        reload()
    }
}
