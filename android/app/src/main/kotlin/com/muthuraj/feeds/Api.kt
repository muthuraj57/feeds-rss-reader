package com.muthuraj.feeds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Feed(
    val id: Long, val title: String, val url: String, val kind: String, val unread: Int,
    val error: String?, val fails: Int, val lastOk: Long,
    val icon: Long = 0,     // 0 = the server has no site icon; otherwise changes when the picture does
)

data class Post(
    val id: Long, val feedId: Long, val title: String, val link: String?, val comments: String?,
    val published: Long, val excerpt: String, val read: Boolean, val starred: Boolean,
    val topic: String? = null,  // from the server's AI rating; null = not rated (yet)
    val score: Int? = null,     // 0-100: how much the owner is expected to want this post
    val gist: String? = null,   // one line about the post, only in the daily picks
    // only for stories of the Hacker News front page: the story's number there, its place (null once it left
    // the page), points and comment count
    val hnId: Long? = null, val hnRank: Int? = null, val hnPoints: Int? = null, val hnComments: Int? = null,
)

data class Topic(val name: String, val unread: Int)

/** The server's Hacker News front-page feed: it is not among the feeds, it has its own list. */
data class HnInfo(
    val feedId: Long, val title: String, val count: Int,
    val polled: Long,           // when the server last read the front page (0 = not yet)
    val fails: Int, val error: String?,
) {
    /** Stands in for the feed where its posts show up among others (the daily picks, starred posts). */
    val feed: Feed get() = Feed(feedId, title, "https://news.ycombinator.com/", "hn", 0, error, fails, polled)
}

/** supported = false: an older server that knows no front-page list. */
data class HnPage(val posts: List<Post>, val info: HnInfo?, val supported: Boolean, val now: Long)

data class FeedList(
    val feeds: List<Feed>, val totalUnread: Int, val summaries: Boolean,
    val topics: List<Topic> = emptyList(),
    val interest: Boolean = false,      // the server rates posts by interest
    val picks: Int = 0, val picksUnread: Int = 0, val picksDay: String? = null,   // the newest daily digest
    val pickIds: Set<Long> = emptySet(),
    val now: Long = 0,                  // the server's clock (seconds)
    val hn: HnInfo? = null,
)
data class PostPage(val posts: List<Post>, val nextCursor: String?, val maxId: Long)

/**
 * A message that is safe to show to the user. status is the HTTP status only when the reader server itself
 * answered (JSON); 0 for everything else (no connection, an answer from something that is not the reader).
 */
class ApiException(message: String, val status: Int = 0) : Exception(message)

/** Server addresses, key and small view preferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("feeds", Context.MODE_PRIVATE)

    var homeUrl: String
        get() = prefs.getString("homeUrl", "") ?: ""
        set(v) = prefs.edit().putString("homeUrl", v).apply()
    var awayUrl: String
        get() = prefs.getString("awayUrl", "") ?: ""
        set(v) = prefs.edit().putString("awayUrl", v).apply()
    var key: String
        get() = prefs.getString("key", "") ?: ""
        set(v) = prefs.edit().putString("key", v).apply()
    /** Cloudflare Access service token for the away address (empty: the away address needs none). */
    var cfId: String
        get() = prefs.getString("cfId", "") ?: ""
        set(v) = prefs.edit().putString("cfId", v).apply()
    var cfSecret: String
        get() = prefs.getString("cfSecret", "") ?: ""
        set(v) = prefs.edit().putString("cfSecret", v).apply()
    var lastGood: String
        get() = prefs.getString("lastGood", "") ?: ""
        set(v) = prefs.edit().putString("lastGood", v).apply()
    var unreadOnly: Boolean
        get() = prefs.getBoolean("unreadOnly", true)
        set(v) = prefs.edit().putBoolean("unreadOnly", v).apply()
    var oldestFirst: Boolean
        get() = prefs.getBoolean("oldestFirst", false)
        set(v) = prefs.edit().putBoolean("oldestFirst", v).apply()
    var byInterest: Boolean
        get() = prefs.getBoolean("byInterest", false)
        set(v) = prefs.edit().putBoolean("byInterest", v).apply()
    /** The day (yyyy-mm-dd) of the digest the app has already opened by itself. */
    var lastDigestDay: String
        get() = prefs.getString("lastDigestDay", "") ?: ""
        set(v) = prefs.edit().putString("lastDigestDay", v).apply()

    /** Read/unread changes not yet confirmed by the server: post id -> wanted read state. */
    var pendingMarks: Map<Long, Boolean>
        get() = try {
            val o = JSONObject(prefs.getString("pendingMarks", "{}") ?: "{}")
            o.keys().asSequence().associate { it.toLong() to o.getBoolean(it) }
        } catch (e: Exception) {
            emptyMap()
        }
        set(v) {
            val o = JSONObject()
            v.forEach { (id, read) -> o.put(id.toString(), read) }
            prefs.edit().putString("pendingMarks", o.toString()).apply()
        }

    /** All connection settings in one write, so a request on another thread never sees a mix of old and new. */
    fun saveConnection(home: String, away: String, key: String, cfId: String, cfSecret: String) {
        prefs.edit().putString("homeUrl", home).putString("awayUrl", away).putString("key", key)
            .putString("cfId", cfId).putString("cfSecret", cfSecret).apply()
    }

    /**
     * A personal build carries its owner's settings (BuildConfig defaults). When a new build brings other values
     * than the last one applied (a new away address, a replaced key), they replace the stored ones once.
     */
    fun applyBuildDefaults() {
        if (BuildConfig.DEFAULT_KEY.isBlank()) return
        val home = normaliseBaseUrl(BuildConfig.DEFAULT_HOME_URL)
        val away = normaliseBaseUrl(BuildConfig.DEFAULT_AWAY_URL)
        val mark = listOf(home, away, BuildConfig.DEFAULT_KEY, BuildConfig.DEFAULT_CF_ID, BuildConfig.DEFAULT_CF_SECRET)
            .joinToString("\n").hashCode().toString()
        if (prefs.getString("defaultsApplied", "") == mark) return
        // only over settings that exist: a first start still goes through the setup screen (which checks them)
        if (isConfigured) saveConnection(home, away, BuildConfig.DEFAULT_KEY, BuildConfig.DEFAULT_CF_ID, BuildConfig.DEFAULT_CF_SECRET)
        prefs.edit().putString("defaultsApplied", mark).apply()
    }

    val isConfigured: Boolean get() = (homeUrl.isNotBlank() || awayUrl.isNotBlank()) && key.isNotBlank()
}

fun normaliseBaseUrl(raw: String): String {
    var s = raw.trim().trimEnd('/')
    if (s.isEmpty()) return ""
    if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
    return s
}

/** Addresses and secrets being tried out in the settings screen, not saved yet. */
class Candidate(val home: String, val away: String, val key: String, val cfId: String, val cfSecret: String) {
    val bases: List<String> get() = listOf(home, away).filter { it.isNotBlank() }.distinct()
}

/** Blocking client: call from Dispatchers.IO. Tries the address that worked last first, then the other one. */
class Api(private val settings: Settings) {

    private fun bases(): List<String> {
        val all = listOf(settings.homeUrl, settings.awayUrl).filter { it.isNotBlank() }.distinct()
        val good = settings.lastGood
        return if (good in all) listOf(good) + (all - good) else all
    }

    /**
     * idempotent = false (add / delete a feed): once the request may have reached a server it is not sent to the
     * other address again; only a failure to connect moves on.
     */
    private fun request(
        method: String, path: String, body: JSONObject?, slow: Boolean = false, idempotent: Boolean = true,
        candidate: Candidate? = null,
    ): JSONObject {
        val bases = candidate?.bases ?: bases()
        val key = candidate?.key ?: settings.key
        if (bases.isEmpty() || key.isBlank()) throw ApiException("Server address and key are not set")
        var last: Exception? = null
        var refused: ApiException? = null       // an address that answered, but not as the reader
        for ((i, base) in bases.withIndex()) {
            var connected = false
            val conn = try {
                URL(base + path).openConnection() as HttpURLConnection
            } catch (e: Exception) {
                last = ApiException("Server address is not valid: $base")
                continue
            }
            try {
                // with a second address to fall back to, don't wait long for the first
                conn.connectTimeout = if (i < bases.size - 1) 3500 else 10000
                conn.readTimeout = if (slow) 120000 else 15000
                conn.instanceFollowRedirects = false    // the key must not follow a redirect to another host
                conn.requestMethod = method
                conn.setRequestProperty("X-Reader-Key", key)
                accessHeaders(conn, base, candidate)
                conn.setRequestProperty("Accept", "application/json")
                // a fresh connection: a dead pooled one would look like "sent, but no answer"
                if (!idempotent) conn.setRequestProperty("Connection", "close")
                val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
                if (bytes != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setFixedLengthStreamingMode(bytes.size)
                }
                conn.connect()
                connected = true
                if (bytes != null) conn.outputStream.use { it.write(bytes) }
                val status = conn.responseCode
                val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                val json = try {
                    // the reader names itself; anything else at this address is some other device
                    if (!isReader(conn)) throw IOException("not the reader")
                    JSONObject(text)
                } catch (e: Exception) {
                    // a proxy's own error page after the server may already have the request: don't send it twice
                    if (status >= 500 && !idempotent) {
                        throw ApiException("The connection dropped before the server answered. Check whether it went through.")
                    }
                    if (status >= 500 && slow) throw ApiException("The server took too long to answer. Try again in a moment.")
                    // not our server (another device at this address on a foreign network): try the other address
                    val gate = base == (candidate?.away ?: settings.awayUrl) && (status == 403 || status in 300..399)
                    refused = ApiException(
                        if (gate) "Cloudflare Access refused the request at $base (HTTP $status). Check the Cloudflare ID and secret."
                        else "Unexpected answer from $base (HTTP $status)",
                    )
                    last = refused
                    continue
                }
                if (status !in 200..299) {
                    val msg = json.optString("error").ifBlank { "HTTP $status" }
                    throw ApiException(if (status == 401) "The server refused the key" else msg, status)
                }
                if (candidate == null && settings.lastGood != base) settings.lastGood = base
                return json
            } catch (e: IOException) {
                if (connected && !idempotent) {
                    throw ApiException("The connection dropped before the server answered. Check whether it went through.")
                }
                // a long job the server is already working on: don't start it a second time at the other address
                if (connected && slow) throw ApiException("The server took too long to answer. Try again in a moment.")
                last = e
            } finally {
                conn.disconnect()
            }
        }
        (last as? ApiException)?.let { throw it }
        refused?.let { throw it }               // more telling than the other address's "failed to connect"
        throw ApiException("Can't reach the server (${last?.message ?: "network error"})")
    }

    /** A feed's site icon; null if the server has none. Throws IOException when no server could be asked. */
    fun icon(feedId: Long): ByteArray? {
        val key = settings.key
        for (base in bases()) {
            val conn = try {
                URL("$base/api/icon?feed=$feedId").openConnection() as HttpURLConnection
            } catch (e: Exception) {
                continue
            }
            try {
                conn.connectTimeout = 3500
                conn.readTimeout = 15000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("X-Reader-Key", key)
                accessHeaders(conn, base, null)
                val status = conn.responseCode
                if (!isReader(conn)) continue
                if (status == 404) return null
                if (status != 200) throw IOException("HTTP $status")
                val max = 400_000
                if (conn.contentLength > max) return null
                return conn.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (out.size() <= max) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    if (out.size() > max) null else out.toByteArray()
                }
            } catch (e: IOException) {
                // try the other address
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("server not reachable")
    }

    /** The reader names itself; anything else at this address is some other device or a proxy's own page. */
    private fun isReader(conn: HttpURLConnection): Boolean =
        conn.getHeaderField("X-Reader") == "rss-reader" || conn.getHeaderField("Server")?.startsWith("rss-reader") == true

    /** Cloudflare Access service-token headers: only for the away address, and only over https. */
    private fun accessHeaders(conn: HttpURLConnection, base: String, candidate: Candidate?) {
        val away = candidate?.away ?: settings.awayUrl
        val id = candidate?.cfId ?: settings.cfId
        val secret = candidate?.cfSecret ?: settings.cfSecret
        if (id.isBlank() || secret.isBlank() || base != away || !base.startsWith("https://", ignoreCase = true)) return
        conn.setRequestProperty("CF-Access-Client-Id", id)
        conn.setRequestProperty("CF-Access-Client-Secret", secret)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Checks addresses and a key before they are saved. */
    fun check(candidate: Candidate) {
        request("GET", "/api/status", null, candidate = candidate)
    }

    fun feeds(): FeedList {
        val o = request("GET", "/api/feeds", null)
        val arr = o.getJSONArray("feeds")
        val feeds = (0 until arr.length()).map { parseFeed(arr.getJSONObject(it)) }
        val topics = o.optJSONArray("topics")?.let { t ->
            (0 until t.length()).mapNotNull { i ->
                t.optJSONObject(i)?.let { Topic(it.optString("name"), it.optInt("unread")) }?.takeIf { it.name.isNotBlank() }
            }
        } ?: emptyList()
        val digest = o.optJSONObject("digest")
        return FeedList(
            feeds, o.optInt("total_unread"), o.optBoolean("summaries"), topics, o.optBoolean("interest"),
            picks = digest?.optInt("count") ?: 0, picksUnread = digest?.optInt("unread") ?: 0,
            picksDay = digest?.optStringOrNull("day"), now = o.optLong("now"),
            pickIds = digest?.optJSONArray("ids")?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.optLong(it) } }
                ?: emptySet(),
            hn = parseHn(o),
        )
    }

    fun posts(
        feedId: Long?, unreadOnly: Boolean, starred: Boolean, oldestFirst: Boolean, cursor: String?,
        topic: String? = null, byInterest: Boolean = false, digest: Boolean = false,
    ): PostPage {
        val q = StringBuilder("/api/posts?limit=50")
        if (digest) q.append("&digest=1")
        if (topic != null) q.append("&topic=").append(enc(topic))
        if (byInterest) q.append("&sort=score")
        if (feedId != null) q.append("&feed=").append(feedId)
        if (unreadOnly) q.append("&unread=1")
        if (starred) q.append("&starred=1")
        if (oldestFirst) q.append("&order=asc")
        if (cursor != null) q.append("&cursor=").append(enc(cursor))
        val o = request("GET", q.toString(), null)
        return PostPage(parsePosts(o), o.optStringOrNull("next_cursor"), o.optLong("max_id"))
    }

    /** The Hacker News front page as the server last read it, in its order. */
    fun hnPosts(): HnPage {
        val o = request("GET", "/api/posts?hn=1", null)
        // an older server ignores "hn=1" and answers with the newest posts of all feeds: not what was asked for
        val supported = o.has("hn")
        return HnPage(if (supported) parsePosts(o) else emptyList(), parseHn(o), supported, o.optLong("now"))
    }

    private fun parsePosts(o: JSONObject): List<Post> {
        val arr = o.getJSONArray("posts")
        return (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            Post(
                id = p.getLong("id"), feedId = p.getLong("feed_id"), title = p.optString("title"),
                link = p.optStringOrNull("link"), comments = p.optStringOrNull("comments"),
                published = p.optLong("published"), excerpt = p.optStringOrNull("excerpt") ?: "",
                read = p.optBoolean("read"), starred = p.optBoolean("starred"),
                topic = p.optStringOrNull("topic"), score = if (p.isNull("score")) null else p.optInt("score"),
                gist = p.optStringOrNull("gist"),
                hnId = if (p.isNull("hn_id")) null else p.optLong("hn_id"),
                hnRank = if (p.isNull("hn_rank")) null else p.optInt("hn_rank"),
                hnPoints = if (p.isNull("hn_points")) null else p.optInt("hn_points"),
                hnComments = if (p.isNull("hn_comments")) null else p.optInt("hn_comments"),
            )
        }
    }

    /** The "hn" part of an answer; null from an older server or one without a Hacker News feed. */
    private fun parseHn(o: JSONObject): HnInfo? = o.optJSONObject("hn")?.let { h ->
        HnInfo(
            feedId = h.optLong("feed"), title = h.optString("title").ifBlank { "Hacker News" }, count = h.optInt("count"),
            polled = h.optLong("polled"), fails = h.optInt("fails"), error = h.optStringOrNull("error"),
        )
    }

    fun mark(ids: Collection<Long>, read: Boolean) {
        if (ids.isEmpty()) return
        ids.chunked(1000).forEach { part ->
            request("POST", "/api/posts/mark", JSONObject().put("ids", JSONArray(part)).put("read", read))
        }
    }

    /** Short AI summary of the article behind a post (made on the server; can take a while the first time). */
    fun summary(id: Long): String =
        request("POST", "/api/posts/summary", JSONObject().put("id", id), slow = true).optString("summary")

    fun star(id: Long, starred: Boolean) {
        request("POST", "/api/posts/star", JSONObject().put("id", id).put("starred", starred))
    }

    fun markAllRead(feedId: Long?, maxId: Long, topic: String? = null, ratedBefore: Long = 0): Int {
        val body = JSONObject().put("max_id", maxId)
        if (feedId != null) body.put("feed", feedId)
        if (topic != null) body.put("topic", topic)
        if (topic != null && ratedBefore > 0) body.put("rated_before", ratedBefore)
        return request("POST", "/api/posts/mark-all-read", body).optInt("updated")
    }

    /** Tells the server which posts were opened: what it learns the owner's taste from. */
    fun opened(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        request("POST", "/api/posts/opened", JSONObject().put("ids", JSONArray(ids.take(200))))
    }

    /** The owner's own topic lists: (likes, dislikes). */
    fun interests(): Pair<String, String> {
        val o = request("GET", "/api/interests", null)
        return o.optString("likes") to o.optString("dislikes")
    }

    fun saveInterests(likes: String, dislikes: String) {
        request("POST", "/api/interests/set", JSONObject().put("likes", likes).put("dislikes", dislikes))
    }

    fun addFeed(url: String): Feed =
        parseFeed(request("POST", "/api/feeds/add", JSONObject().put("url", url), slow = true, idempotent = false)
            .getJSONObject("feed"))

    fun renameFeed(id: Long, title: String) {
        request("POST", "/api/feeds/update", JSONObject().put("id", id).put("title", title))
    }

    fun deleteFeed(id: Long) {
        request("POST", "/api/feeds/delete", JSONObject().put("id", id), idempotent = false)
    }

    /** Returns how many feeds the server will check now (feedId: only that one). */
    fun refresh(feedId: Long? = null): Int =
        request("POST", "/api/refresh", JSONObject().apply { if (feedId != null) put("feed", feedId) }).optInt("queued")

    private fun parseFeed(f: JSONObject) = Feed(
        id = f.getLong("id"), title = f.optString("title"), url = f.optString("url"), kind = f.optString("kind"),
        unread = f.optInt("unread"), error = f.optStringOrNull("error"), fails = f.optInt("fails"),
        lastOk = f.optLong("last_ok"), icon = f.optLong("icon"),
    )
}

private fun JSONObject.optStringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).ifEmpty { null }
