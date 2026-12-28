package dev.ytlisten.data

import dev.ytlisten.core.LibraryRepository
import dev.ytlisten.core.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn

/**
 * Home, Library, playlists and Settings observe the same rows during navigation.
 * Keep one Room query per list while those views overlap. Forget its last result
 * when the final subscriber leaves. Writes and background jobs still use Room directly.
 */
internal class DesktopUiLibrary(
    private val source: LibraryRepository,
    private val scope: CoroutineScope,
) : LibraryRepository by source {
    private fun <T> observe(read: () -> Flow<T>) = lazy {
        read().shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    }

    private val recentlyAdded by observe { source.tracks(SortOrder.RECENTLY_ADDED) }
    private val savedChannels by observe { source.channels() }
    private val savedPlaylists by observe { source.playlists() }

    override fun tracks(sort: SortOrder) =
        if (sort == SortOrder.RECENTLY_ADDED) recentlyAdded else source.tracks(sort)

    override fun channels() = savedChannels
    override fun playlists() = savedPlaylists
}
