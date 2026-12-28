package dev.ytlisten.extract

import dev.ytlisten.platform.PlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private class DesktopExtractorStores(root: File) {
    private val directory = root.resolve("datastore")
    val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val stores = ConcurrentHashMap<String, ExtractorPreferences>()

    fun open(name: String): ExtractorPreferences = stores.computeIfAbsent(name) {
        ExtractorPreferences(directory.resolve("$name.preferences_pb"), scope = scope)
    }
}

private val extractorStores = ConcurrentHashMap<File, DesktopExtractorStores>()

internal fun extractorPreferences(context: PlatformContext, name: String): ExtractorPreferences =
    extractorStores.computeIfAbsent(context.canonicalFile, ::DesktopExtractorStores).open(name)

/** Call during Engine shutdown after extractors and their consumers have stopped. */
internal suspend fun closeExtractorPreferences(context: PlatformContext) {
    val root = context.canonicalFile
    val stores = extractorStores[root] ?: return
    stores.job.cancelAndJoin()
    extractorStores.remove(root, stores)
}
