package com.muthuraj.feeds

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val HN_ORANGE = 0xFFFF6600.toInt()
private const val REDDIT_ORANGE = 0xFFFF4500.toInt()

/** A feed's site icon as loaded from the server (image == null: it has none we can show). */
class IconEntry(val image: ImageBitmap?, val color: Int?, val light: Boolean = false)

/**
 * Site icons of the feeds: asked from the reader server once, kept in the app's cache folder, decoded small.
 * Everything except the loading itself runs on the main thread.
 */
class IconStore(private val api: Api, private val dir: File, private val scope: CoroutineScope) {
    val entries = mutableStateMapOf<Long, IconEntry>()
    private val versions = HashMap<Long, Long>()        // feed id -> icon version that [entries] holds
    private val loading = HashSet<Long>()
    private val retryAfter = HashMap<Long, Long>()
    private val gate = Semaphore(4)

    /** Forget everything (the server changed). */
    fun clear() {
        entries.clear()
        versions.clear()
        retryAfter.clear()
        loading.clear()
        generation++
        scope.launch(Dispatchers.IO) { dir.listFiles()?.forEach { it.delete() } }
    }

    @Volatile
    private var generation = 0

    fun request(feed: Feed) {
        if (feed.kind != "blog" || feed.icon == 0L || versions[feed.id] == feed.icon || feed.id in loading) return
        val now = System.currentTimeMillis()
        if ((retryAfter[feed.id] ?: 0) > now) return
        loading += feed.id
        val gen = generation
        scope.launch {
            val entry = try {
                gate.withPermit { withContext(Dispatchers.IO) { load(feed, gen) } }
            } finally {
                if (gen == generation) loading -= feed.id
            }
            if (gen != generation) return@launch
            if (entry == null) {
                retryAfter[feed.id] = System.currentTimeMillis() + 5 * 60 * 1000L   // server not reachable now
            } else {
                entries[feed.id] = entry
                versions[feed.id] = feed.icon
            }
        }
    }

    /** null = could not ask the server (try again later). */
    private fun load(feed: Feed, gen: Int): IconEntry? {
        val file = File(dir, "${feed.id}_${feed.icon}")
        val cached = file.isFile
        val bytes = try {
            if (cached) file.readBytes() else {
                val fresh = api.icon(feed.id) ?: return IconEntry(null, null)
                if (gen == generation) try {     // not for a server we have left meanwhile
                    dir.mkdirs()
                    dir.listFiles()?.filter { it.name.startsWith("${feed.id}_") }?.forEach { it.delete() }
                    val tmp = File(dir, "${feed.id}.tmp")       // a half-written file must never be read back
                    tmp.writeBytes(fresh)
                    if (!tmp.renameTo(file)) tmp.delete()
                } catch (e: IOException) {
                    // no cache then
                }
                fresh
            }
        } catch (e: IOException) {
            return null
        }
        val bitmap = decodeSmall(bytes)
        if (bitmap == null) {
            if (cached) file.delete()
            return IconEntry(null, null)
        }
        return IconEntry(bitmap.asImageBitmap(), mainColor(bitmap), mostlyLight(bitmap))
    }

    private fun decodeSmall(bytes: ByteArray): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        if (side <= 0 || side > 4096) null else {
            val opts = BitmapFactory.Options()
            opts.inSampleSize = Integer.highestOneBit(maxOf(1, side / 128))
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (raw == null || raw.width <= 0 || raw.height <= 0) null
            else if (maxOf(raw.width, raw.height) <= 144) raw
            else {
                val f = 144f / maxOf(raw.width, raw.height)
                Bitmap.createScaledBitmap(raw, maxOf(1, (raw.width * f).toInt()), maxOf(1, (raw.height * f).toInt()), true)
            }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** A white drawing on a transparent background needs a dark plate behind it. */
    private fun mostlyLight(bitmap: Bitmap): Boolean = try {
        val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        var seen = 0
        var clear = 0
        var sum = 0.0
        for (y in 0 until 16) for (x in 0 until 16) {
            val c = small.getPixel(x, y)
            if (android.graphics.Color.alpha(c) < 128) { clear++; continue }
            seen++
            sum += ColorUtils.calculateLuminance(c)
        }
        clear >= 40 && seen > 0 && sum / seen > 0.8
    } catch (e: Exception) {
        false
    }

    /** The icon's most prominent colour (strongest hue group), or null for a grey / empty picture. */
    private fun mainColor(bitmap: Bitmap): Int? = try {
        val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        val weight = FloatArray(12)
        val sums = Array(12) { FloatArray(3) }
        val hsv = FloatArray(3)
        for (y in 0 until 16) for (x in 0 until 16) {
            val c = small.getPixel(x, y)
            if (android.graphics.Color.alpha(c) < 128) continue
            android.graphics.Color.colorToHSV(c, hsv)
            if (hsv[1] < 0.25f || hsv[2] < 0.25f) continue
            val w = hsv[1] * hsv[2]
            val b = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
            weight[b] += w
            sums[b][0] += android.graphics.Color.red(c) * w
            sums[b][1] += android.graphics.Color.green(c) * w
            sums[b][2] += android.graphics.Color.blue(c) * w
        }
        val best = weight.indices.maxByOrNull { weight[it] } ?: 0
        if (weight[best] < 4f) null else android.graphics.Color.rgb(
            (sums[best][0] / weight[best]).toInt(), (sums[best][1] / weight[best]).toInt(), (sums[best][2] / weight[best]).toInt(),
        )
    } catch (e: Exception) {
        null
    }
}

private fun hashColor(text: String): Int {
    val hue = ((text.hashCode() % 360) + 360) % 360
    return ColorUtils.HSLToColor(floatArrayOf(hue.toFloat(), 0.55f, 0.5f))
}

/** The colour a feed is shown in: Hacker News and Reddit their own orange, a blog its icon's colour. */
fun feedColor(feed: Feed?, icons: IconStore): Int = when {
    feed == null -> 0xFF888888.toInt()
    feed.kind == "hn" -> HN_ORANGE
    feed.kind == "reddit" -> REDDIT_ORANGE
    else -> icons.entries[feed.id]?.color ?: hashColor(feed.url)
}

/** The same colour made readable as text on the given background (light or dark theme). */
fun readable(color: Int, dark: Boolean, background: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color, hsl)
    hsl[2] = if (dark) hsl[2].coerceIn(0.66f, 0.8f) else hsl[2].coerceIn(0.28f, 0.42f)
    val bg = ColorUtils.setAlphaComponent(background, 255)
    var out = ColorUtils.HSLToColor(hsl)
    // lightness is not what the eye sees (yellow and green stay pale): step until the text really stands out
    var steps = 0
    while (ColorUtils.calculateContrast(out, bg) < 4.5 && steps < 12) {
        hsl[2] = (hsl[2] + if (dark) 0.03f else -0.03f).coerceIn(0.05f, 0.95f)
        out = ColorUtils.HSLToColor(hsl)
        steps++
    }
    return Color(out)
}

private val SUBREDDIT = Regex("/r/([^/?#]+)", RegexOption.IGNORE_CASE)

private fun letterOf(feed: Feed): String {
    val name = if (feed.kind == "reddit") {
        SUBREDDIT.find(feed.url)?.groupValues?.get(1) ?: feed.title
    } else feed.title
    val first = name.trim().firstOrNull { it.isLetterOrDigit() } ?: return "•"
    return first.uppercaseChar().toString()
}

/** Small picture that tells feeds apart: the site's icon, or a coloured letter. */
@Composable
fun FeedIcon(feed: Feed?, icons: IconStore, size: Dp, modifier: Modifier = Modifier, dim: Boolean = false) {
    val shape = if (feed?.kind == "reddit") CircleShape else RoundedCornerShape(size / 4)
    val base = modifier.size(size).alpha(if (dim) 0.45f else 1f).clip(shape)
    if (feed == null) {
        Box(base.background(Color(0x33888888)))
        return
    }
    LaunchedEffect(feed.id, feed.icon) { icons.request(feed) }
    val entry = if (feed.kind == "blog") icons.entries[feed.id] else null
    val image = entry?.image
    if (image != null) {
        // a light plate: many icons are dark drawings on a transparent background
        Box(base.background(if (entry.light) Color(0xFF30343A) else Color(0xFFF4F4F4)), contentAlignment = Alignment.Center) {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(size / 9))
        }
    } else {
        val color = remember(feed.kind, feed.url) { Color(feedColor(feed.copy(id = -1), icons)) }
        Box(base.background(color), contentAlignment = Alignment.Center) {
            Text(
                if (feed.kind == "hn") "Y" else letterOf(feed),
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp,
            )
        }
    }
}

@Composable
fun isDark(): Boolean = isSystemInDarkTheme()
