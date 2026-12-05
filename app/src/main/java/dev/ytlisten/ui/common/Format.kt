package dev.ytlisten.ui.common

import java.util.Locale
import kotlin.math.roundToInt

/** 3:07, 1:02:45. Unknown durations render as a dash. */
fun formatDuration(seconds: Long): String {
    if (seconds < 0) return "–:––"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%d:%02d", m, s)
}

fun formatMs(ms: Long): String = formatDuration(ms.coerceAtLeast(0) / 1000)

/** "3 h 12 min" for collections. */
fun formatTotal(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    return when {
        h > 0 -> "$h h $m min"
        m > 0 -> "$m min"
        else -> "${seconds.coerceAtLeast(0)} s"
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1 -> String.format(Locale.getDefault(), "%.1f GB", gb)
        mb >= 10 -> "${mb.roundToInt()} MB"
        mb >= 1 -> String.format(Locale.getDefault(), "%.1f MB", mb)
        else -> "${kb.roundToInt().coerceAtLeast(1)} KB"
    }
}

fun formatCount(n: Long): String {
    fun trim(v: Double, suffix: String): String {
        val text = if (v >= 100) v.toInt().toString() else String.format(Locale.ROOT, "%.1f", v).removeSuffix(".0")
        return text + suffix
    }
    return when {
        n >= 1_000_000_000 -> trim(n / 1e9, "B")
        n >= 1_000_000 -> trim(n / 1e6, "M")
        n >= 1_000 -> trim(n / 1e3, "K")
        else -> n.toString()
    }
}

fun plural(count: Int, noun: String): String = "$count $noun${if (count == 1) "" else "s"}"

fun formatSpeed(speed: Float): String =
    String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"
