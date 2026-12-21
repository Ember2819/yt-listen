package dev.ytlisten.core

import android.content.Context
import dev.ytlisten.data.Engine

/** Owned by the engine agent. All repositories are process-wide singletons from [Engine]. */
object EngineFactory {
    fun settings(context: Context): SettingsRepository = Engine.get(context).settings
    fun search(context: Context, settings: SettingsRepository): SearchRepository = Engine.get(context).search
    fun library(context: Context, settings: SettingsRepository): LibraryRepository = Engine.get(context).library
    fun player(context: Context, library: LibraryRepository, settings: SettingsRepository): PlayerController = Engine.get(context).player
    fun lyrics(context: Context): LyricsRepository = Engine.get(context).lyrics
    fun chapters(context: Context): ChaptersRepository = Engine.get(context).chapters

    fun updates(context: Context, settings: SettingsRepository): UpdateManager = Engine.get(context).updates
    fun navidrome(context: Context): NavidromeRepository = Engine.get(context).navidrome
}
