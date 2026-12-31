package dev.ytlisten.download

import dev.ytlisten.platform.executable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A host can have this capability even when its current network is metered or disconnected. */
suspend fun supportsUnmeteredDownloads(): Boolean = runInterruptible(Dispatchers.IO) {
    unmeteredStatus() != null
}

internal suspend fun desktopDownloadsAllowed(onlyUnmetered: Boolean): Boolean = runInterruptible(Dispatchers.IO) {
    val connected = try {
        NetworkInterface.getNetworkInterfaces()?.asSequence()?.any { device ->
            device.isUp && !device.isLoopback &&
                device.inetAddresses.asSequence().any { !it.isLinkLocalAddress }
        } == true
    } catch (_: IOException) {
        false
    }
    // A preference carried over to an unsupported host must not stall its download queue.
    connected && (!onlyUnmetered || unmeteredStatus() != false)
}

private fun unmeteredStatus(): Boolean? = try {
    val os = System.getProperty("os.name").lowercase(Locale.ROOT)
    when {
        os == "linux" -> probeMetering(
            executable("nmcli"), "-t", "-e", "no", "-f", "GENERAL.METERED,IP4.GATEWAY,IP6.GATEWAY", "device", "show",
        )?.let(::networkManagerUnmetered)
        os.startsWith("windows") -> windowsUnmeteredStatus()
        else -> null
    }
} catch (_: IOException) {
    null
}

private fun windowsUnmeteredStatus(): Boolean? {
    val systemRoot = System.getenv("SystemRoot") ?: return null
    val powershell = File(systemRoot, "System32/WindowsPowerShell/v1.0/powershell.exe")
    if (!powershell.isFile) return null
    val script = """
        ${'$'}ErrorActionPreference = 'Stop'
        ${'$'}network = [Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
        ${'$'}profile = ${'$'}network::GetInternetConnectionProfile()
        if (!${'$'}profile) { 'Restricted'; exit }
        ${'$'}cost = ${'$'}profile.GetConnectionCost()
        if (${'$'}cost.NetworkCostType -eq 'Unrestricted' -and -not (
            ${'$'}cost.Roaming -or ${'$'}cost.OverDataLimit -or ${'$'}cost.ApproachingDataLimit -or ${'$'}cost.BackgroundDataUsageRestricted
        )) { 'Unmetered' } else { 'Restricted' }
    """.trimIndent()
    return when (probeMetering(powershell.path, "-NoProfile", "-NonInteractive", "-Command", script)) {
        "Unmetered" -> true
        "Restricted" -> false
        else -> null
    }
}

internal fun networkManagerUnmetered(status: String): Boolean {
    val routes = status.lineSequence().map { it.trim() }.joinToString("\n").split("\n\n").filter { device ->
        device.lineSequence().any { line ->
            (line.startsWith("IP4.GATEWAY:") || line.startsWith("IP6.GATEWAY:")) &&
                line.substringAfter(':').let { it.isNotBlank() && it != "--" }
        }
    }
    return routes.isNotEmpty() && routes.all { device ->
        device.lineSequence().any { it == "GENERAL.METERED:no" || it == "GENERAL.METERED:no (guessed)" }
    }
}

private fun probeMetering(vararg command: String): String? {
    val process = ProcessBuilder(*command).apply { environment()["LC_ALL"] = "C" }
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    try {
        if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) return null
        return process.inputStream.bufferedReader().use { it.readText().trim() }
    } finally {
        if (process.isAlive) process.destroyForcibly()
        process.inputStream.close()
    }
}
