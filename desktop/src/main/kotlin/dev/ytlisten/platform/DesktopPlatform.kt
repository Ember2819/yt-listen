package dev.ytlisten.platform

import androidx.compose.runtime.staticCompositionLocalOf
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Locale

internal object InputHints {
    const val tap = "Click"
    const val doubleTap = "Double-click"
    const val artwork = "Drag sideways to change track. Double-click a side to seek."
}

typealias PlatformContext = File
val LocalPlatformContext = staticCompositionLocalOf<File> { error("Missing desktop data directory") }
fun applicationContext(context: File): File = context
fun availableDiskBytes(context: File): Long? = context.usableSpace.takeIf { it > 0 }
private val startNanos = System.nanoTime()
fun elapsedRealtime(): Long = (System.nanoTime() - startNanos) / 1_000_000L

internal val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
internal val macOS = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

internal fun dataDirectory(): File {
    val home = File(System.getProperty("user.home"))
    val override = System.getenv("LISTEN_DATA_DIR")?.takeIf { it.isNotBlank() }
    val dir = when {
        override != null -> File(override)
        windows -> File(System.getenv("LOCALAPPDATA") ?: File(home, "AppData/Local").path, "Listen")
        macOS -> File(home, "Library/Application Support/Listen")
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { File(it).isAbsolute } ?: File(home, ".local/share").path, "listen")
    }.absoluteFile
    if (!dir.isDirectory) {
        if (windows) Files.createDirectories(dir.toPath())
        else Files.createDirectories(dir.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    }
    require(dir.isDirectory && dir.canWrite()) { "Listen needs a writable data directory." }
    return dir
}

/** Native packages include tools in the distribution resources. Source builds also support PATH. */
fun executable(name: String): String {
    val fileName = if (windows) "$name.exe" else name
    val variable = "LISTEN_" + name.uppercase(Locale.ROOT).replace('-', '_')
    System.getenv(variable)?.takeIf { it.isNotBlank() }?.let { return it }
    val packaged = System.getProperty("compose.application.resources.dir")?.let { File(it, "bin/$fileName") }
    if (packaged?.isFile == true) return packaged.absolutePath
    val path = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar) +
        if (macOS) listOf("/opt/homebrew/bin", "/usr/local/bin") else emptyList()
    // In particular, do not rely on Windows searching the working directory.
    return path.asSequence().map(::File).filter(File::isAbsolute).map { File(it, fileName) }
        .firstOrNull { it.isFile && it.canExecute() }?.absolutePath
        ?: throw java.io.IOException("$name is missing. Install it or set $variable.")
}

/** Keep request URLs, search terms and server credentials out of desktop console logs. */
object AppLog {
    private fun log(tag: String, message: String, cause: Throwable?) {
        if (System.getenv("LISTEN_DEBUG") == "1") {
            val safe = message.replace(Regex("(?i)(https?://|listen:1:)\\S+"), "[private address]")
            System.err.println("[$tag] $safe" + (cause?.let { " (${it.javaClass.simpleName})" } ?: ""))
        }
    }
    fun d(tag: String, message: String, cause: Throwable? = null) = log(tag, message, cause)
    fun i(tag: String, message: String, cause: Throwable? = null) = log(tag, message, cause)
    fun w(tag: String, message: String, cause: Throwable? = null) = log(tag, message, cause)
    fun e(tag: String, message: String, cause: Throwable? = null) = log(tag, message, cause)
}
