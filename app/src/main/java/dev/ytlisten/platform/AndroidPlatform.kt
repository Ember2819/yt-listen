package dev.ytlisten.platform

import android.os.StatFs
import android.os.SystemClock
import androidx.compose.ui.platform.LocalContext

typealias PlatformContext = android.content.Context
typealias AppLog = android.util.Log

val LocalPlatformContext get() = LocalContext
fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
fun applicationContext(context: PlatformContext): PlatformContext = context.applicationContext
fun availableDiskBytes(context: PlatformContext): Long? =
    context.filesDir?.let { StatFs(it.absolutePath).availableBytes.takeIf { bytes -> bytes >= 0 } }
