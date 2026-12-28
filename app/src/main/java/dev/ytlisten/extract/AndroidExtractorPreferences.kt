package dev.ytlisten.extract

import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.ytlisten.platform.PlatformContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private val extractorStores = ConcurrentHashMap<File, ExtractorPreferences>()

internal fun extractorPreferences(context: PlatformContext, name: String): ExtractorPreferences {
    val app = context.applicationContext
    val file = app.preferencesDataStoreFile(name)
    return extractorStores.computeIfAbsent(file) {
        val migrations = if (name.startsWith("instances_")) listOf(SharedPreferencesMigration(app, name)) else emptyList()
        ExtractorPreferences(file, migrations)
    }
}
