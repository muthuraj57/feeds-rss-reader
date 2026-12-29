package com.muthuraj.feeds

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One comment of a discussion, already in display order; depth 0 = an answer to the story itself. */
class HnComment(val id: Long, val author: String, val time: Long, val depth: Int, val html: String, val replies: Int)

class HnStory(
    val id: Long, val title: String, val url: String?, val author: String, val time: Long, val points: Int?,
    val html: String, val comments: List<HnComment>,
)

/**
 * Read-only Hacker News client. The whole comment tree comes in one request from the public Algolia mirror
 * (hn.algolia.com, no key); the official API (hacker-news.firebaseio.com) adds the ranking of the top-level
 * comments and the current score. The phone asks these directly: the reader server is not involved.
 */
object HackerNews {
    private val ITEM = Regex("^https?://news\\.ycombinator\\.com/item\\?id=(\\d{1,12})$", RegexOption.IGNORE_CASE)
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_DEPTH = 60

    @Volatile
    private var last: HnStory? = null

    @Volatile
    private var lastAt = 0L

    /** False when the remembered copy is old enough to be loaded again. */
    fun fresh(id: Long): Boolean = last?.id == id && System.currentTimeMillis() - lastAt < 5 * 60_000

    /** The story number when the address is a Hacker News discussion page. */
    fun itemId(url: String?): Long? = url?.let { ITEM.find(it.trim())?.groupValues?.get(1)?.toLongOrNull() }

    fun itemUrl(id: Long) = "https://news.ycombinator.com/item?id=$id"

    /** The discussion loaded last, if it is this one (survives a rotation without asking again). */
    fun remembered(id: Long): HnStory? = last?.takeIf { it.id == id }

    private fun get(address: String): String? {
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "Feeds/${BuildConfig.VERSION_NAME} (Android RSS reader)")
            val status = conn.responseCode
            if (status == 404) return null
            if (status != 200) throw IOException("Hacker News answered HTTP $status")
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("This discussion is too large to show here")
                }
            }
            return out.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }

    private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name, "")

    /** Appends the comments under [arr] depth-first; returns how many were added. */
    private fun walk(arr: JSONArray?, depth: Int, order: Map<Long, Int>?, seen: HashSet<Long>, out: ArrayList<HnComment?>): Int {
        if (arr == null) return 0
        var items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        // top level: Hacker News' own ranking where known; replies: oldest first (their ranking isn't published)
        items = if (order != null) items.sortedBy { order[it.optLong("id")] ?: Int.MAX_VALUE }
        else items.sortedBy { it.optLong("created_at_i") }
        var total = 0
        for (c in items) {
            val text = c.text("text")
            val cid = c.optLong("id")
            if (cid == 0L || !seen.add(cid)) continue        // the list needs one distinct number per comment
            val at = out.size
            out.add(null)
            val below = walk(c.optJSONArray("children"), minOf(depth + 1, MAX_DEPTH), null, seen, out)
            if (text.isBlank() && below == 0) {       // deleted, and nobody answered
                out.removeAt(at)
                continue
            }
            out[at] = HnComment(
                id = cid, author = c.text("author").ifBlank { "[deleted]" }, time = c.optLong("created_at_i"),
                depth = depth, html = text.ifBlank { "<i>[deleted]</i>" }, replies = below,
            )
            total += below + 1
        }
        return total
    }

    /** Blocking: call from Dispatchers.IO. */
    fun load(id: Long): HnStory = try {
        fetch(id)
    } catch (e: OutOfMemoryError) {
        throw IOException("This discussion is too large to show here")
    } catch (e: StackOverflowError) {
        throw IOException("This discussion is too large to show here")
    }

    private fun fetch(id: Long): HnStory {
        val body = get("https://hn.algolia.com/api/v1/items/$id")
            ?: throw IOException("This story isn't in the Hacker News comment service yet. Try again in a few minutes, or open it on Hacker News.")
        val root = JSONObject(body)
        // ranking + live score; the discussion is still shown without them
        val official = try {
            get("https://hacker-news.firebaseio.com/v0/item/$id.json")?.takeIf { it.trim().startsWith("{") }?.let(::JSONObject)
        } catch (e: Exception) {
            null
        }
        val order = official?.optJSONArray("kids")?.let { kids ->
            (0 until kids.length()).associate { kids.optLong(it) to it }
        }
        val out = ArrayList<HnComment?>()
        walk(root.optJSONArray("children"), 0, order ?: emptyMap(), HashSet(), out)
        return HnStory(
            id = id, title = root.text("title"), url = root.text("url").ifBlank { null }, author = root.text("author"),
            time = root.optLong("created_at_i"),
            points = official?.optInt("score", -1)?.takeIf { it >= 0 } ?: root.optInt("points", -1).takeIf { it >= 0 },
            html = root.text("text"), comments = out.filterNotNull(),
        ).also { last = it; lastAt = System.currentTimeMillis() }
    }
}

/** Comment HTML as styled text: a blank line between paragraphs, nothing trailing. */
private fun commentText(html: String, styles: TextLinkStyles, onLink: (LinkAnnotation) -> Unit): AnnotatedString {
    // code blocks: Android's HTML reader drops line breaks and indentation unless they are spelled out
    val code = CODE.replace(html) { m ->
        "<br><tt>" + m.groupValues[1].trim('\n').replace("\n", "<br>").replace("  ", "&nbsp;&nbsp;") + "</tt><br>"
    }
    val text = AnnotatedString.fromHtml(code.replace("<p>", "<br><br>"), styles, onLink)
    return text.subSequence(0, text.text.trimEnd().length)
}

private val CODE = Regex("<pre><code>(.*?)</code></pre>", RegexOption.DOT_MATCHES_ALL)

private val HnOrange = Color(0xFFFF6600)
private val DepthColors = listOf(
    Color(0xFFFF6600), Color(0xFF1E88E5), Color(0xFF43A047), Color(0xFF8E24AA), Color(0xFFE53935), Color(0xFF00897B),
)

/** A Hacker News story with its threaded comments. Tap a comment to fold or unfold its replies. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HnScreen(id: Long, title: String, link: String?, onOpen: (String) -> Unit, onClose: () -> Unit) {
    var story by remember(id) { mutableStateOf(HackerNews.remembered(id)) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var attempt by remember(id) { mutableIntStateOf(0) }
    var loading by remember(id) { mutableStateOf(false) }
    var folded by rememberSaveable(id) { mutableStateOf(setOf<Long>()) }
    var menu by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)

    LaunchedEffect(id, attempt) {
        if (story != null && attempt == 0 && HackerNews.fresh(id)) return@LaunchedEffect
        loading = true
        error = null
        try {
            story = withContext(Dispatchers.IO) { HackerNews.load(id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            error = e.message ?: "Couldn't load the comments"
        } catch (e: Exception) {
            error = "Couldn't read the comments (${e.javaClass.simpleName})"
        } finally {
            loading = false
        }
    }

    val shown = remember(story, folded) {
        val all = story?.comments ?: emptyList()
        val out = ArrayList<HnComment>(all.size)
        var hideBelow = Int.MAX_VALUE              // depth of the folded comment whose replies are being skipped
        for (c in all) {
            if (c.depth > hideBelow) continue
            hideBelow = if (c.id in folded) c.depth else Int.MAX_VALUE
            out.add(c)
        }
        out
    }
    val articleUrl = (story?.url ?: link)?.takeIf { HackerNews.itemId(it) == null }
    val linkStyles = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val openLink = remember(onOpen) {
        { annotation: LinkAnnotation -> (annotation as? LinkAnnotation.Url)?.url?.let(onOpen); Unit }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hacker News", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Open on Hacker News") }, onClick = { menu = false; onOpen(HackerNews.itemUrl(id)) })
                        if (articleUrl != null) DropdownMenuItem(text = { Text("Open article") }, onClick = { menu = false; onOpen(articleUrl) })
                        DropdownMenuItem(text = { Text("Refresh") }, enabled = !loading, onClick = { menu = false; attempt++ })
                        if (story != null) DropdownMenuItem(
                            text = { Text(if (folded.isEmpty()) "Fold all threads" else "Unfold all") },
                            onClick = {
                                menu = false
                                folded = if (folded.isEmpty()) story!!.comments.filter { it.depth == 0 && it.replies > 0 }.map { it.id }.toSet() else emptySet()
                            },
                        )
                    }
                },
            )
        },
    ) { inner ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = inner) {
            item(key = "story") {
                val s = story
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
                    Text(s?.title?.ifBlank { title } ?: title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    if (s != null) Text(
                        listOf(
                            s.points?.let { "$it points" } ?: "", if (s.author.isBlank()) "" else "by ${s.author}", age(s.time),
                            if (s.comments.size == 1) "1 comment" else "${s.comments.size} comments",
                        ).filter { it.isNotBlank() }.joinToString("  ·  "),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    if (s != null && s.html.isNotBlank()) Text(
                        remember(s) { commentText(s.html, linkStyles, openLink) },
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                        if (articleUrl != null) TextButton(onClick = { onOpen(articleUrl) }) { Text("Open article") }
                        TextButton(onClick = { onOpen(HackerNews.itemUrl(id)) }) { Text("Open on Hacker News") }
                    }
                }
                if (loading && story != null) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
            }
            if (loading && story == null) item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            error?.let { message ->
                item(key = "error") {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = { attempt++ }) { Text("Try again") }
                    }
                }
            }
            if (story != null && story!!.comments.isEmpty() && error == null) item(key = "none") {
                Text(
                    "No comments yet.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                )
            }
            items(shown, key = { it.id }, contentType = { "comment" }) { c ->
                val isFolded = c.id in folded
                val bar = DepthColors[c.depth % DepthColors.size]
                val step = minOf(c.depth, 10) * 12
                // folding and unfolding: replies fade and the comments below slide, instead of jumping
                Column(Modifier.animateItem()) {
                if (c.depth == 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(onClickLabel = if (isFolded) "Unfold replies" else "Fold replies") {
                            folded = if (isFolded) folded - c.id else folded + c.id
                        }
                        .padding(start = (16 + step).dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                        .drawBehind {
                            if (c.depth > 0) drawLine(
                                bar.copy(alpha = 0.7f), Offset(-8.dp.toPx(), 0f), Offset(-8.dp.toPx(), size.height), 2.dp.toPx(),
                            )
                        },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            c.author, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            color = if (c.author == story?.author) HnOrange else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            "  ·  " + age(c.time) + if (isFolded && c.replies > 0) "  ·  +${c.replies} hidden" else "",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !isFolded,
                        enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                        exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
                    ) {
                        Text(
                            remember(c) { commentText(c.html, linkStyles, openLink) },
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                }
            }
        }
    }
}
