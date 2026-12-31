package dev.ytlisten.update

import java.awt.Desktop
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Opens a checked release page in the default browser. Blocks briefly; throws if the system refuses. */
internal fun openReleasePage(link: String) {
    require(isReleasePage(link)) { "Not a GitHub release page" }
    if (DesktopPlatform.current().os == DesktopOs.LINUX) {
        // AWT only supports browsing under some desktops. xdg-open covers the rest.
        val opened = runCatching {
            val process = ProcessBuilder("xdg-open", link)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process.outputStream.close()
            // Some handlers stay attached to the browser they started. Still running means it worked.
            !process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() == 0
        }.onFailure { if (it is InterruptedException) throw it }.getOrDefault(false)
        if (opened) return
    }
    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
        throw IOException("No browser is available")
    }
    Desktop.getDesktop().browse(URI(link))
}
