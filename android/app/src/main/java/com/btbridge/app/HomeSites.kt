package com.btbridge.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.btbridge.app.core.CancelToken
import com.btbridge.app.core.IconLink
import com.btbridge.app.core.Log
import com.btbridge.app.core.Promise
import com.btbridge.app.core.Session
import com.btbridge.app.core.SiteIcon
import com.btbridge.app.core.StreamSink
import com.btbridge.app.core.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs
import kotlin.math.roundToInt

/** Icons on the phone's home screen that open a site through the computer, over the whole screen ([SiteActivity]). */
object HomeSites {
    /** The computer that the icon was made with, and whether it was made in the computer's own browser, where the sign-ins are. */
    const val COMPUTER = "computer"
    const val THERE = "there"

    /** Android 8 asks the launcher; before it, a launcher that listens for this gets a message. */
    fun supported(ctx: Context) = runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(ctx) }.getOrDefault(false)

    /** From Android 8 the system asks the user once more, and the launcher says where the icon is. */
    fun add(ctx: Context, fp: String, url: String, name: String, there: Boolean, picture: Bitmap?): Boolean = runCatching {
        val full = Build.VERSION.SDK_INT >= 26
        val side = if (full) (108 * ctx.resources.displayMetrics.density).roundToInt() else ctx.service<ActivityManager>()?.launcherLargeIconSize ?: 144
        val icon = draw(picture, name, url, side, full)
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(ctx, SiteActivity::class.java).putExtra(COMPUTER, fp).putExtra(THERE, there)
        // A new number each time: with one that is already there, Android keeps the old name and picture.
        ShortcutManagerCompat.requestPinShortcut(ctx, ShortcutInfoCompat.Builder(ctx, "site-" + UUID.randomUUID())
            .setShortLabel(name).setLongLabel(name).setIntent(open)
            .setIcon(if (full) IconCompat.createWithAdaptiveBitmap(icon) else IconCompat.createWithBitmap(icon)).build(), null)
    }.onFailure { Log.w("home screen: $it") }.getOrDefault(false)

    // ------------------------------------------------------------------ the site's own picture

    /**
     * The picture of the site of [page]. The computer brings it with nobody's sign-in (PROTOCOL.md section 12, "app-fetch"), so a
     * filter there works on it too, and nobody else is asked. Null: none was found. Blocking, until [stop].
     */
    fun findIcon(s: Session, page: String, stop: CancelToken): Bitmap? {
        if (!s.has("app")) return null
        val html = get(s, page, MOST_PAGE, cut = true, stop)
        val at = html?.url ?: page
        val text = html?.let { String(it.bytes, Charsets.UTF_8) } ?: ""
        var left = MOST_TRIES
        var best: Bitmap? = null

        /** Looks for one of at least [enough], and keeps the largest on the way. */
        fun look(list: List<IconLink>, enough: Int): Boolean {
            for (l in list) {
                if (stop.isCancelled || left-- <= 0) return false
                val b = bytes(s, l.url, stop)?.let { decode(it) } ?: continue
                if (b.width > (best?.width ?: 0)) best = b
                if (b.width >= enough) return true
            }
            return false
        }

        // Sent on to a page for signing in, which belongs to someone else: a small picture of the site itself is better than its large one.
        if (WebAddress.siteOf(at) != WebAddress.siteOf(page) && look(SiteIcon.usual(page), 16)) return best
        var list = SiteIcon.links(text, at)
        if (list.none { it.size >= SiteIcon.GOOD }) SiteIcon.manifest(text, at)?.let { m ->
            get(s, m, MOST_MANIFEST, cut = false, stop)?.let { list = SiteIcon.order(list + SiteIcon.ofManifest(String(it.bytes, Charsets.UTF_8), it.url)) }
        }
        if (list.none { it.size >= ENOUGH }) list = SiteIcon.order(list + SiteIcon.usual(at))
        look(list, ENOUGH)
        return best
    }

    private const val MOST_PAGE = 300 * 1024
    private const val MOST_MANIFEST = 100 * 1024
    private const val MOST_ICON = 600 * 1024
    private const val MOST_TRIES = 5
    private const val ENOUGH = 96

    private class Got(val url: String, val bytes: ByteArray)

    private fun bytes(s: Session, url: String, stop: CancelToken): ByteArray? {
        if (!url.startsWith("data:", true)) return get(s, url, MOST_ICON, cut = false, stop)?.bytes
        val (head, body) = url.split(',', limit = 2).takeIf { it.size == 2 } ?: return null
        return if (head.endsWith(";base64", true)) runCatching { Base64.decode(Uri.decode(body), Base64.DEFAULT) }.getOrNull() else null
    }

    /** What is at [url], up to [most]. Longer: only its beginning ([cut]), or nothing. */
    private fun get(s: Session, url: String, most: Int, cut: Boolean, stop: CancelToken): Got? {
        if (stop.isCancelled) return null
        val id = s.newId()
        val body = Keep(most, cut)
        val head = try {
            s.apps.fetch(id, JSONObject().put("url", url).put("headers", JSONObject().put("User-Agent", AGENT).put("Accept", "*/*")), body, stop)
        } catch (e: Exception) { Log.w("site icon: ${e.message}"); return null }
        val bytes = if (head.optInt("status") in 200..299) body.wait(stop) else null
        if (bytes == null) { s.forgetStream(id); runCatching { s.cancel(id) } }
        return bytes?.let { Got(head.optString("url").ifEmpty { url }, it) }
    }

    private const val AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    /** Comes on the thread that reads the connection. */
    private class Keep(private val most: Int, private val cut: Boolean) : StreamSink {
        private val all = ByteArrayOutputStream()
        private val done = Promise<Boolean>()

        override fun onData(buf: ByteArray, off: Int, len: Int) {
            all.write(buf, off, minOf(len, most - all.size()))
            if (all.size() < most) return
            done.complete(cut)
            // Tells the computer to stop (Session).
            throw IOException("ארוך מדי")
        }
        override fun onEnd(end: JSONObject) { done.complete(true) }
        override fun onFail(why: String) { done.complete(false) }

        fun wait(stop: CancelToken): ByteArray? {
            repeat(100) {
                if (stop.isCancelled) return null
                try { return if (done.get(200, TimeUnit.MILLISECONDS)) all.toByteArray() else null } catch (_: TimeoutException) { }
            }
            return null
        }
    }

    private fun decode(b: ByteArray): Bitmap? = runCatching {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, size)
        BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = maxOf(1, minOf(size.outWidth, size.outHeight) / 256) })
    }.getOrNull()?.takeIf { it.width >= 8 && it.height >= 8 }

    // ------------------------------------------------------------------ the icon

    /**
     * An icon of [side] pixels. [full]: all of it is painted, and the launcher cuts its own shape out of the middle (Android 8 and later).
     * Without a picture: a letter.
     */
    fun draw(picture: Bitmap?, name: String, url: String, side: Int, full: Boolean): Bitmap {
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val small = picture != null && maxOf(picture.width, picture.height) < SiteIcon.SMALL
        val edge = picture?.let { edgeOf(it) }
        // No shape cuts anything within this part of it.
        val seen = if (full) side * 66f / 108f else side.toFloat()
        p.color = if (picture == null) COLORS[abs(WebAddress.siteOf(url).hashCode() % COLORS.size)] else edge ?: Color.WHITE
        if (full) c.drawColor(p.color)
        else if (picture == null || small) c.drawRoundRect(RectF(0f, 0f, side.toFloat(), side.toFloat()), side * .2f, side * .2f, p)

        if (picture == null) {
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = seen * .6f
            c.drawText(SiteIcon.letter(name, url), side / 2f, side / 2f - (p.ascent() + p.descent()) / 2, p)
            return out
        }
        val part = when {
            small -> .5f
            // Its own edge goes on into the rest of the icon, or nothing is cut at all.
            edge != null || !full -> 1f
            else -> .72f
        }
        val k = seen * part / maxOf(picture.width, picture.height)
        val w = picture.width * k / 2
        val h = picture.height * k / 2
        c.drawBitmap(picture, null, RectF(side / 2f - w, side / 2f - h, side / 2f + w, side / 2f + h), p)
        return out
    }

    /** The color around the picture, when it is the same in all its corners and nothing is seen through it. */
    private fun edgeOf(b: Bitmap): Int? {
        val corners = listOf(b.getPixel(0, 0), b.getPixel(b.width - 1, 0), b.getPixel(0, b.height - 1), b.getPixel(b.width - 1, b.height - 1))
        val first = corners[0]
        fun near(x: Int, y: Int) = abs(x - y) <= 12
        return first.takeIf {
            corners.all { Color.alpha(it) == 255 && near(Color.red(it), Color.red(first)) && near(Color.green(it), Color.green(first)) && near(Color.blue(it), Color.blue(first)) }
        }
    }

    private val COLORS = intArrayOf(0xFF2563EB.toInt(), 0xFF0F766E.toInt(), 0xFF7C3AED.toInt(), 0xFFB45309.toInt(), 0xFFBE123C.toInt(), 0xFF15803D.toInt(), 0xFF475569.toInt())
}

/** How long adding waits for the site's picture. After it, a letter will do. */
private const val LOOK_MS = 10_000L

/**
 * "Add to the home screen": the site's picture, and a name that can be changed. [s] is null while the computer isn't connected.
 * [there]: the page is seen in the computer's browser, and the icon will open it there too.
 */
@Composable
fun HomeSiteDialog(s: Session?, fp: String, url: String, title: String, there: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(SiteIcon.name(title, url)) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var looking by remember { mutableStateOf(s?.has("app") == true) }
    val stop = remember { CancelToken() }
    DisposableEffect(Unit) { onDispose { stop.cancel() } }
    LaunchedEffect(Unit) {
        if (s == null || !looking) return@LaunchedEffect
        val late = launch { delay(LOOK_MS); looking = false }
        picture = withContext(Dispatchers.IO) { runCatching { HomeSites.findIcon(s, url, stop) }.getOrNull() }
        late.cancel()
        looking = false
    }
    val full = Build.VERSION.SDK_INT >= 26
    val side = (108 * ctx.resources.displayMetrics.density).roundToInt()
    val letter = SiteIcon.letter(name, url)
    val icon = remember(picture, letter) { HomeSites.draw(picture, name, url, side, full).asImageBitmap() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("הוספה למסך הבית") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // As launchers show it: the middle two thirds of it, in a circle.
                    Box(Modifier.size(48.dp).clip(if (full) CircleShape else RoundedCornerShape(0.dp)), contentAlignment = Alignment.Center) {
                        if (looking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else Image(icon, "הסמל של האתר", if (full) Modifier.requiredSize(72.dp) else Modifier.fillMaxSize())
                    }
                    OutlinedTextField(name, { name = it.take(60) }, Modifier.weight(1f), label = { Text("שם") }, singleLine = true)
                }
                Text(
                    if (there) "הסמל יפתח את האתר במסך מלא, בדפדפן שבמחשב ועם ההתחברות שיש בו." else "הסמל יפתח את האתר במסך מלא, דרך המחשב.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !looking && name.isNotBlank(), onClick = {
                if (!HomeSites.add(ctx, fp, url, name.trim(), there, picture)) Toast.makeText(ctx, "הסמל לא נוסף", Toast.LENGTH_LONG).show()
                onDismiss()
            }) { Text("הוסף") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } },
    )
}
