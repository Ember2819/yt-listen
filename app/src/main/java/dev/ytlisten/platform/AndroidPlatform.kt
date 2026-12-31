package dev.ytlisten.platform

import android.os.StatFs
import android.os.SystemClock
import androidx.compose.ui.platform.LocalContext

internal object InputHints {
    const val tap = "Tap"
    const val doubleTap = "Double tap"
    const val artwork = "Swipe to change track, double tap a side to seek."
}

typealias PlatformContext = android.content.Context
typealias AppLog = android.util.Log

val LocalPlatformContext get() = LocalContext
fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
fun applicationContext(context: PlatformContext): PlatformContext = context.applicationContext
fun availableDiskBytes(context: PlatformContext): Long? =
    context.filesDir?.let { StatFs(it.absolutePath).availableBytes.takeIf { bytes -> bytes >= 0 } }
