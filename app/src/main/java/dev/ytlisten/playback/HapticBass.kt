package dev.ytlisten.playback

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import dev.ytlisten.core.AudioSpectrum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Haptic bass: pulses the vibration motor with the kick drum and bass. Reads decoded audio beside [SpectrumTap]
 * (fed through [AudioSinks]), finds hits with [BassHitDetector] and plays each one when its sound reaches the
 * speaker.
 *
 * Timing uses the same clock as the spectrum: audio is stamped with when it will be heard, on a clock that
 * advances by the audio's own duration and never falls behind the wall clock; audio queued while not playing
 * waits with its offset and is stamped once playback starts. Pausing moves hits not yet felt back to waiting.
 *
 * Audio arrives on the playback thread, play/pause on the main thread, and pulses play on a thread of their own.
 * The clock and both queues are owned under [lock].
 */
@OptIn(UnstableApi::class)
class HapticBass(context: Context) : TeeAudioProcessor.AudioBufferSink {
    private val vibrator: Vibrator? = context.applicationContext.vibrator()
    private val amplitudes = vibrator?.hasAmplitudeControl() == true

    /** Follows the setting. Off costs nothing beyond keeping the clock. */
    @Volatile var enabled = false
        set(value) {
            val on = value && vibrator != null
            if (on && !field) restart = true
            field = on
            if (!on) synchronized(lock) { dropAll() }
        }

    /** Set when turned on: the detector last heard audio from before it was off, so it starts afresh. */
    @Volatile private var restart = false

    /** Playback speed, set from the player thread. */
    @Volatile var speed = 1f

    // Playback thread only.
    private var sampleRate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var detector: BassHitDetector? = null

    private val lock = Any()
    private var playing = false
    /** While playing: when the next audio will be heard. */
    private var heardAt = 0L
    /** While not playing: how long after playback starts the next audio will be heard. */
    private var lead = 0L
    /** When playback last started and stopped, to move a buffer's hits across a change mid-buffer. */
    private var startedAt = 0L
    private var stoppedAt = 0L
    /** Pulses to play, by [System.nanoTime], in order. */
    private val due = ArrayDeque<Pulse>()
    /** Pulses waiting for playback to start, by offset from that moment. */
    private val held = ArrayDeque<Pulse>()
    private var handler: Handler? = null
    private var thread: HandlerThread? = null
    private var released = false

    private class Pulse(val at: Long, val strength: Float)

    private val pump = Runnable { pump() }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        sampleRate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        detector = if (sampleRateHz > 0 && channelCount > 0) BassHitDetector(sampleRateHz) else null
        synchronized(lock) {
            heardAt = 0L
            lead = 0L
            // After a seek or a new stream, nothing queued will play.
            dropAll()
        }
    }

    /** Called by the service (main thread) when playback starts or stops. */
    fun onPlayingChanged(isPlaying: Boolean) = synchronized(lock) {
        if (isPlaying == playing) return@synchronized
        val now = System.nanoTime()
        playing = isPlaying
        if (isPlaying) {
            startedAt = now
            heardAt = now + lead
            lead = 0L
            for (pulse in held) due.addLast(Pulse(now + pulse.at, pulse.strength))
            held.clear()
            wake()
        } else {
            stoppedAt = now
            // Whatever is still buffered is heard after the next start, and so are its pulses.
            lead = (heardAt - now).coerceIn(0L, MAX_LEAD_NS)
            for (pulse in due) if (pulse.at > now) held.addLast(Pulse(pulse.at - now, pulse.strength))
            due.clear()
            handler?.removeCallbacks(pump)
        }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val rate = sampleRate
        val ch = channels
        if (rate <= 0 || ch <= 0) return
        val bytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val frameBytes = bytes * ch
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return
        val span = durationNs(frames)
        val start: Long
        val live: Boolean
        synchronized(lock) {
            live = playing
            if (playing) {
                start = max(heardAt, System.nanoTime())
                heardAt = start + span
            } else {
                start = lead
                lead = (lead + span).coerceAtMost(MAX_LEAD_NS)
            }
        }
        if (!enabled) return
        if (restart) {
            restart = false
            detector = BassHitDetector(rate)
        }
        val detector = detector ?: return

        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val first = detector.seen
        var position = data.position()
        for (frame in 0 until frames) {
            var sum = 0f
            for (c in 0 until ch) {
                val at = position + c * bytes
                sum += if (bytes == 2) data.getShort(at) / 32768f else data.getFloat(at)
            }
            position += frameBytes
            val strength = detector.add(sum / ch)
            if (strength > 0f) {
                // When the hit is heard, less the motor's spin-up, on the buffer's clock.
                val at = start + durationNs((detector.hitSample - first).toInt()) + AudioSpectrum.OUTPUT_LATENCY_NS - MOTOR_LEAD_NS
                queue(at, strength, live)
            }
        }
    }

    private fun queue(at: Long, strength: Float, live: Boolean) = synchronized(lock) {
        if (!enabled || released) return@synchronized
        when {
            live == playing -> if (live) addDue(Pulse(at, strength)) else held.addLast(Pulse(at, strength))
            // Playback started while this buffer was read: its offsets count from that start.
            playing -> addDue(Pulse(startedAt + at, strength))
            // Playback stopped meanwhile: wait for the next start.
            at > stoppedAt -> held.addLast(Pulse(at - stoppedAt, strength))
        }
        while (held.size > MAX_QUEUED) held.removeFirst()
    }

    /** Must hold [lock]. */
    private fun addDue(pulse: Pulse) {
        // Hits arrive in order; keep the queue sorted anyway, in case a held one lands between.
        var index = due.size
        while (index > 0 && due[index - 1].at > pulse.at) index--
        due.add(index, pulse)
        while (due.size > MAX_QUEUED) due.removeFirst()
        wake()
    }

    /** Must hold [lock]. Has the pulse thread look at the queue now. */
    private fun wake() {
        if (released || due.isEmpty()) return
        val h = handler ?: HandlerThread("HapticBass", Process.THREAD_PRIORITY_AUDIO).let { started ->
            started.start()
            thread = started
            Handler(started.looper).also { handler = it }
        }
        h.removeCallbacks(pump)
        h.post(pump)
    }

    /** Must hold [lock]. */
    private fun dropAll() {
        due.clear()
        held.clear()
        handler?.removeCallbacks(pump)
    }

    /** On the pulse thread: plays what's due and sleeps until the next one. */
    private fun pump() {
        while (true) {
            val pulse = synchronized(lock) { takeDue() } ?: return
            buzz(pulse.strength)
        }
    }

    /** Must hold [lock]. The pulse to play now, if any; otherwise plans the next look. */
    private fun takeDue(): Pulse? {
        while (true) {
            val next = due.firstOrNull() ?: return null
            val wait = next.at - System.nanoTime()
            if (wait > EARLY_NS) {
                handler?.postDelayed(pump, wait / 1_000_000L)
                return null
            }
            due.removeFirst()
            // Late by more than a beat's worth (the thread was held up): skip it rather than buzz off the beat.
            if (wait >= -STALE_NS) return next
        }
    }

    private fun buzz(strength: Float) {
        val vibrator = vibrator ?: return
        if (!enabled) return
        val effect = if (amplitudes) {
            val ms = (MIN_MS + (MAX_MS - MIN_MS) * strength).roundToLong()
            val amplitude = (MIN_AMPLITUDE + (255 - MIN_AMPLITUDE) * strength.pow(1.3f)).roundToInt().coerceIn(1, 255)
            VibrationEffect.createOneShot(ms, amplitude)
        } else {
            // An on/off motor: only the firmer hits, as short taps, or it just hums.
            if (strength < FIXED_MIN_STRENGTH) return
            VibrationEffect.createOneShot((FIXED_MIN_MS + (FIXED_MAX_MS - FIXED_MIN_MS) * strength).roundToLong(), VibrationEffect.DEFAULT_AMPLITUDE)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, MEDIA)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't vibrate: ${e.message}")
        }
    }

    /** Call from the service's onDestroy. */
    fun release() {
        enabled = false
        synchronized(lock) {
            released = true
            dropAll()
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }

    private fun durationNs(frames: Int) = (frames * 1_000_000_000L / sampleRate / speed.coerceIn(0.1f, 8f)).toLong()

    companion object {
        private const val TAG = "HapticBass"
        /** Most motors take about this long to get going. */
        private const val MOTOR_LEAD_NS = 12_000_000L
        private const val EARLY_NS = 1_000_000L
        private const val STALE_NS = 40_000_000L
        private const val MAX_LEAD_NS = 2_000_000_000L
        private const val MAX_QUEUED = 64
        private const val MIN_MS = 12f
        private const val MAX_MS = 30f
        private const val MIN_AMPLITUDE = 70
        private const val FIXED_MIN_STRENGTH = 0.4f
        private const val FIXED_MIN_MS = 10f
        private const val FIXED_MAX_MS = 22f

        private val MEDIA: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        /** Whether this phone has a vibration motor to play haptic bass on. */
        fun isAvailable(context: Context): Boolean = context.applicationContext.vibrator() != null

        private fun Context.vibrator(): Vibrator? {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            return vibrator?.takeIf { it.hasVibrator() }
        }
    }
}

/** Hands each buffer to several sinks, each with its own view of it. */
@OptIn(UnstableApi::class)
class AudioSinks(private vararg val sinks: TeeAudioProcessor.AudioBufferSink) : TeeAudioProcessor.AudioBufferSink {
    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        for (sink in sinks) sink.flush(sampleRateHz, channelCount, encoding)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        for (sink in sinks) sink.handleBuffer(buffer.duplicate())
    }
}
