package dev.ytlisten.ui.preview

import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.NavidromeRepository
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.ServerArtist
import dev.ytlisten.core.ServerCollection
import dev.ytlisten.core.ServerMix
import dev.ytlisten.core.ServerPlaylist
import dev.ytlisten.core.ServerSearchResults
import dev.ytlisten.core.VideoItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException

/** Navidrome fake for previews and fake-backed builds: signs in to nothing and holds no music. */
class PreviewNavidrome : NavidromeRepository {
    private val state = MutableStateFlow<NavidromeServer?>(null)
    override val server: Flow<NavidromeServer?> = state

    override suspend fun connect(url: String, user: String, password: String): NavidromeServer =
        throw IOException("Previews can't reach a server")

    override suspend fun disconnect() {
        state.value = null
    }

    override suspend fun albums(sort: AlbumSort, offset: Int, size: Int) = emptyList<ServerAlbum>()
    override suspend fun artists() = emptyList<ServerArtist>()
    override suspend fun playlists() = emptyList<ServerPlaylist>()
    override suspend fun album(id: String): ServerCollection = throw IOException("No server")
    override suspend fun artist(id: String): ServerCollection = throw IOException("No server")
    override suspend fun playlist(id: String): ServerCollection = throw IOException("No server")
    override suspend fun search(query: String) = ServerSearchResults()
    override suspend fun randomSongs(size: Int) = emptyList<VideoItem>()
    override suspend fun mix(kind: ServerMix, server: NavidromeServer) = emptyList<VideoItem>()
    override suspend fun saveMix(server: NavidromeServer, name: String, songIds: List<String>) = throw IOException("No server")
}
