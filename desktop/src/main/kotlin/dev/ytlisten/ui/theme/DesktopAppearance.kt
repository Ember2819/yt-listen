package dev.ytlisten.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ytlisten.platform.macOS
import dev.ytlisten.platform.windows
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.SystemTheme
import org.jetbrains.skiko.currentSystemTheme

internal data class SystemAppearance(val dark: Boolean = false, val reduceMotion: Boolean = false)

/** The system's dark mode and reduced motion settings. */
object DesktopAppearance {
    private val started = AtomicBoolean()
    private val firstRead = FutureTask<SystemAppearance> { readAppearance() }
    private var latest by mutableStateOf<SystemAppearance?>(null)

    /** The first frame waits briefly for the real setting, so a dark desktop doesn't get a white flash. */
    private val initial: SystemAppearance by lazy {
        preload()
        try {
            firstRead.get(300, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            SystemAppearance()
        } catch (_: ExecutionException) {
            SystemAppearance()
        }
    }

    internal val current: SystemAppearance get() = latest ?: initial

    /** Starts the first read. Call it early in main, so it is done by the time the window opens. */
    fun preload() {
        if (started.compareAndSet(false, true)) thread(isDaemon = true, name = "listen-appearance") { firstRead.run() }
    }

    internal suspend fun refresh() {
        latest = withContext(Dispatchers.IO) { readAppearance() }
    }
}

private fun readAppearance(): SystemAppearance = when {
    macOS -> SystemAppearance(
        dark = currentSystemTheme == SystemTheme.DARK,
        reduceMotion = output("/usr/bin/defaults", "read", "com.apple.universalaccess", "reduceMotion")?.trim() == "1",
    )
    windows -> SystemAppearance(
        dark = currentSystemTheme == SystemTheme.DARK,
        reduceMotion = windowsReduceMotion(
            output(
                (System.getenv("SystemRoot") ?: "C:\\Windows") + "\\System32\\reg.exe",
                "query", "HKCU\\Control Panel\\Desktop", "/v", "UserPreferencesMask",
            ).orEmpty(),
        ),
    )
    // The settings portal answers on any desktop. gsettings covers one without it.
    else -> linuxAppearance(
        output(
            "dbus-send", "--session", "--print-reply=literal", "--reply-timeout=800",
            "--dest=org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
            "org.freedesktop.portal.Settings.ReadAll",
            "array:string:org.freedesktop.appearance,org.gnome.desktop.interface",
        ) ?: output("gsettings", "list-recursively", "org.gnome.desktop.interface").orEmpty(),
    )
}

private val PortalScheme = Regex("""\bcolor-scheme\s+variant\s+uint32\s+(\d)""")
private val GnomeDark = Regex("""\bcolor-scheme\s+(?:variant\s+)?'?prefer-dark\b""")
private val PortalReducedMotion = Regex("""\breduced-motion\s+variant\s+uint32\s+1\b""")
private val GnomeAnimationsOff = Regex("""\benable-animations\s+(?:variant\s+boolean\s+)?false\b""")

/** Reads either the portal's reply or gsettings' listing. */
internal fun linuxAppearance(text: String): SystemAppearance {
    val scheme = PortalScheme.find(text)?.groupValues?.get(1)
    return SystemAppearance(
        dark = if (scheme != null) scheme == "1" else GnomeDark.containsMatchIn(text),
        reduceMotion = PortalReducedMotion.containsMatchIn(text) || GnomeAnimationsOff.containsMatchIn(text),
    )
}

private val PreferencesMask = Regex("""UserPreferencesMask\s+REG_BINARY\s+([0-9A-Fa-f]{10,})""")

/** "Animate controls and elements inside windows" is the second bit of the mask's fifth byte. */
internal fun windowsReduceMotion(text: String): Boolean {
    val mask = PreferencesMask.find(text)?.groupValues?.get(1) ?: return false
    return (mask.substring(8, 10).toInt(16) and 0x02) == 0
}

/** What a short system query prints, or null if it is missing, fails or hangs. */
private fun output(vararg command: String): String? {
    val process = try {
        ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    } catch (_: IOException) {
        return null
    }
    return try {
        process.outputStream.close()
        if (!process.waitFor(1, TimeUnit.SECONDS) || process.exitValue() != 0) null
        else process.inputStream.bufferedReader().readText()
    } catch (_: IOException) {
        null
    } finally {
        process.destroyForcibly()
    }
}
