package dev.ytlisten.core

import android.content.Context
import android.net.ConnectivityManager

/**
 * Manual DI. The engine agent provides real implementations in [EngineFactory].
 * UI code reads dependencies via `LocalAppContainer.current` / `(application as YtListenApp).container`.
 */
class AppContainer(context: Context) {
    private val app = context.applicationContext
    fun hasNetwork(): Boolean = app.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    val settings: SettingsRepository by lazy { EngineFactory.settings(app) }
    val search: SearchRepository by lazy { EngineFactory.search(app, settings) }
    val library: LibraryRepository by lazy { EngineFactory.library(app, settings) }
    val player: PlayerController by lazy { EngineFactory.player(app, library, settings) }
    val lyrics: LyricsRepository by lazy { EngineFactory.lyrics(app) }
    val chapters: ChaptersRepository by lazy { EngineFactory.chapters(app) }
    val updates: UpdateManager by lazy { EngineFactory.updates(app, settings) }
    val navidrome: NavidromeRepository by lazy { EngineFactory.navidrome(app) }
}
