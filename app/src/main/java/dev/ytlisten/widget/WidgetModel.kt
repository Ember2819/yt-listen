package dev.ytlisten.widget

import androidx.media3.common.Player
import dev.ytlisten.core.NavidromeId
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** The track the widget shows. [artworkUri] is the player's artwork (a content:// or https:// address). */
data class WidgetTrack(
    val mediaId: String,
    val title: String,
    val artist: String,
    val artworkUri: String?,
    internal val localArtwork: File? = null,
) {
    // A server cover URL contains the listener's sign-in token. Only keep the cached bitmap for those songs.
    val storedArtworkUri: String? get() = artworkUri?.takeUnless { NavidromeId.isSong(mediaId) }
    val artKey: String get() = localArtwork?.let { "local:$mediaId|${it.name}" } ?: "$mediaId|${storedArtworkUri.orEmpty()}"
}

/**
 * Where playback is in the track. [positionMs] was read at [sampledAt] ([android.os.SystemClock.elapsedRealtime]);
 * while [advancing] it moves on at [speed], so the widget can work out the position at any later moment.
 */
data class WidgetProgress(
    val positionMs: Long,
    val durationMs: Long,
    val sampledAt: Long,
    val advancing: Boolean,
    val speed: Float = 1f,
) {
    fun positionAt(now: Long): Long {
        val moved = if (advancing) ((now - sampledAt).coerceAtLeast(0L) * speed).toLong() else 0L
        return (positionMs + moved).coerceIn(0L, durationMs.coerceAtLeast(0L))
    }

    /** The position as thousandths of the track, for the position line. */
    fun permille(now: Long): Int =
        if (durationMs <= 0L) 0 else (positionAt(now) * 1000L / durationMs).toInt().coerceIn(0, 1000)

    /** Whether the launcher can count the time by itself: a Chronometer only runs at normal speed. */
    val countsAlone: Boolean get() = advancing && speed == 1f

    /** The [android.widget.Chronometer] base (elapsedRealtime) that shows the position from [sampledAt] on. */
    val clockBase: Long get() = sampledAt - positionMs
}

/** Everything the widget renders. */
data class WidgetState(
    val track: WidgetTrack?,
    /** Whether play/pause offers "pause" (see [WidgetModel.showsPause]). */
    val playing: Boolean,
    /** Whether sound is actually coming out: not paused, not buffering. Drives the animated meter. */
    val sounding: Boolean = false,
    /** Null while the duration is unknown. */
    val progress: WidgetProgress? = null,
    /** The next track's title, if the queue has one. */
    val upNext: String? = null,
    val shuffle: Boolean = false,
    /** Null when the track isn't in the library (there's nothing to favourite); else whether it's a favourite. */
    val favorite: Boolean? = null,
    internal val upNextId: String? = null,
) {
    /** This state as it is saved: never moving, since nothing plays after a restart until asked to. */
    fun stopped(): WidgetState = copy(playing = false, sounding = false, progress = progress?.copy(advancing = false))

    companion object {
        val EMPTY = WidgetState(track = null, playing = false)
    }
}

/** The fields that can change in the library while the player still has the original media item. */
internal data class WidgetLibraryMark(val id: String, val title: String?, val favorite: Boolean?, val localArtwork: File? = null)

internal fun WidgetState.withLibrary(current: WidgetLibraryMark?, next: WidgetLibraryMark?): WidgetState {
    val track = track ?: return this
    val currentMark = current?.takeIf { it.id == track.mediaId }
    val nextMark = if (upNextId == track.mediaId) currentMark else next?.takeIf { it.id == upNextId }
    return copy(
        track = track.copy(title = currentMark?.title ?: track.title, localArtwork = currentMark?.localArtwork),
        upNext = nextMark?.title ?: upNext,
        favorite = if (currentMark != null) currentMark.favorite else favorite,
    )
}

/**
 * The widget's layouts, keyed by the smallest size (dp) each one is designed for. Android 12+ chooses among
 * them itself; [bestFit] makes the same choice on older versions so every launcher shows the same layout.
 */
enum class WidgetSize(val minWidthDp: Float, val minHeightDp: Float) {
    /** About two cells wide: artwork and play/pause. */
    COMPACT(110f, 40f),
    /** About three cells wide: artwork, track and play/pause. */
    MEDIUM(198f, 40f),
    /** Four cells and wider: artwork, track, previous, play/pause and next. */
    WIDE(260f, 40f),
    /** Narrow but tall: artwork on top, track, play/pause and next. */
    STACK(110f, 170f),
    /** Wide and tall: large artwork beside the track, full transport row below. */
    FULL(260f, 170f);

    companion object {
        /**
         * Mirrors RemoteViews' choice among sized layouts: of the layouts that fit, the one closest to the
         * widget's size; if none fits, the smallest.
         */
        fun bestFit(widthDp: Float, heightDp: Float): WidgetSize =
            entries
                .filter { it.minWidthDp <= widthDp + FIT_SLACK && it.minHeightDp <= heightDp + FIT_SLACK }
                .minByOrNull { sq(widthDp - it.minWidthDp) + sq(heightDp - it.minHeightDp) }
                ?: COMPACT

        private const val FIT_SLACK = 0.5f
        private fun sq(v: Float) = v * v
    }
}

object WidgetModel {
    /** Light and dark slate accents, used to tint the dither when the artwork gives no usable colour. */
    const val ACCENT_LIGHT = 0xFF39546E.toInt()
    const val ACCENT_DARK = 0xFFA9C1D9.toInt()

    /**
     * While a track plays, the widget is redrawn each time its position line has moved on by about this share of
     * the track. The time beside it counts every second by itself, so this only paces the line.
     */
    const val PROGRESS_STEPS = 60
    const val MIN_TICK_MS = 3_000L
    const val MAX_TICK_MS = 30_000L

    /** A paused sample changes only when the position or duration changes. */
    internal fun sampleProgress(positionMs: Long, durationMs: Long, now: Long, advancing: Boolean, speed: Float): WidgetProgress =
        WidgetProgress(
            positionMs = positionMs.coerceIn(0L, durationMs),
            durationMs = durationMs,
            sampledAt = if (advancing) now else 0L,
            advancing = advancing,
            speed = if (advancing) speed else 1f,
        )

    /** How long to wait before redrawing a playing track's position; null when it doesn't need redrawing. */
    fun tickIntervalMs(progress: WidgetProgress?): Long? {
        if (progress == null || !progress.advancing || progress.durationMs <= 0L || progress.speed <= 0f) return null
        return (progress.durationMs / PROGRESS_STEPS / progress.speed).toLong().coerceIn(MIN_TICK_MS, MAX_TICK_MS)
    }

    /**
     * Whether play/pause should offer "pause". Follows playWhenReady rather than isPlaying, so the button reads
     * "pause" while a track buffers (and pressing it pauses), matching the app's own player controls.
     */
    fun showsPause(playWhenReady: Boolean, playbackState: Int): Boolean =
        playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

    /** YouTube's 4:3 thumbnails carry black bars above and below a 16:9 picture. */
    fun isLetterboxed(source: String): Boolean = "/hqdefault" in source || "/sddefault" in source

    /**
     * The square to cut from a [width] x [height] picture: `[left, top, side]`. Letterboxed thumbnails are
     * first trimmed to their 16:9 picture, so the bars never show.
     */
    fun squareCrop(width: Int, height: Int, letterboxed: Boolean): IntArray {
        var top = 0
        var h = height
        if (letterboxed && width * 9 < height * 16) {
            h = (width * 9f / 16f).roundToInt().coerceIn(1, height)
            top = (height - h) / 2
        }
        val side = minOf(width, h).coerceAtLeast(1)
        return intArrayOf((width - side) / 2, top + (h - side) / 2, side)
    }

    /**
     * The artwork's colour flattened to a quiet tone that sits in the slate palette (as the Now playing
     * screen does), or null when the colour is too grey to be worth using.
     */
    fun tone(rgb: Int, dark: Boolean): Int? {
        val hsl = rgbToHsl(rgb)
        if (hsl[1] < 0.09f) return null
        hsl[1] = hsl[1].coerceIn(0.38f, 0.75f)
        hsl[2] = if (dark) 0.73f else 0.36f
        return hslToRgb(hsl[0], hsl[1], hsl[2])
    }

    internal fun rgbToHsl(rgb: Int): FloatArray {
        val r = (rgb shr 16 and 255) / 255f
        val g = (rgb shr 8 and 255) / 255f
        val b = (rgb and 255) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2f
        val d = max - min
        if (d == 0f) return floatArrayOf(0f, 0f, l)
        val s = d / (1f - abs(2f * l - 1f))
        val h = when (max) {
            r -> ((g - b) / d).mod(6f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        return floatArrayOf(h.mod(360f), s.coerceIn(0f, 1f), l)
    }

    internal fun hslToRgb(h: Float, s: Float, l: Float): Int {
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f).mod(2f) - 1f))
        val m = l - c / 2f
        val (r, g, b) = when ((h.mod(360f) / 60f).toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(v: Float) = ((v + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }
}
