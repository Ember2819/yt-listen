package dev.ytlisten.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.ServerArtist
import dev.ytlisten.core.ServerCollection
import dev.ytlisten.core.ServerMix
import dev.ytlisten.core.ServerPlaylist
import dev.ytlisten.core.ServerSearchResults
import dev.ytlisten.extract.SubsonicException
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.ServerItem
import dev.ytlisten.ui.common.ServerItemKind
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.asStreamTrack
import dev.ytlisten.ui.common.attempt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Something loaded from the server. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

/** Whether the app is signed in to a server; [Unknown] until the stored sign-in has been read. */
sealed interface ServerStatus {
    data object Unknown : ServerStatus
    data object None : ServerStatus
    data class Connected(val server: NavidromeServer) : ServerStatus
}

/** What went wrong talking to the server, in words for the listener. */
fun serverError(error: Throwable): String {
    val chain = generateSequence(error) { it.cause }.take(6).toList()
    chain.firstOrNull { it is SubsonicException }?.let { return it.message ?: "The server reported an error" }
    return when {
        chain.any { it is UnknownHostException } -> "Couldn't find that server. Check the address and your connection."
        chain.any { it is SSLException } -> "Couldn't connect securely. If the server has no HTTPS, start the address with http://."
        chain.any { it is SocketTimeoutException } -> "The server took too long to answer."
        chain.any { it is ConnectException || it is NoRouteToHostException } -> "The server didn't answer. Is it running, and reachable from this network?"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Couldn't reach the server."
    }
}

fun UiDeps.serverStatus(scope: kotlinx.coroutines.CoroutineScope): StateFlow<ServerStatus> =
    navidrome.server
        .map { if (it == null) ServerStatus.None else ServerStatus.Connected(it) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), ServerStatus.Unknown)

enum class ServerSection(val label: String) {
    MIXES("Mixes"), ALBUMS("Albums"), ARTISTS("Artists"), PLAYLISTS("Playlists")
}

/** The server's library and a search over it. */
class ServerViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val navidrome = deps.navidrome
    val status = app.serverStatus

    var section by mutableStateOf(ServerSection.MIXES)
        private set
    var sort by mutableStateOf(AlbumSort.NEWEST)
        private set

    var albums by mutableStateOf<Load<List<ServerAlbum>>>(Load.Loading)
        private set
    var albumsEnded by mutableStateOf(false)
        private set
    private var loadingMore = false
    var artists by mutableStateOf<Load<List<ServerArtist>>>(Load.Loading)
        private set
    var playlists by mutableStateOf<Load<List<ServerPlaylist>>>(Load.Loading)
        private set

    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<Load<ServerSearchResults>>(Load.Ready(ServerSearchResults()))
        private set
    var shuffling by mutableStateOf(false)
        private set

    private var searchJob: Job? = null
    private var albumsJob: Job? = null
    private var artistsJob: Job? = null
    private var playlistsJob: Job? = null
    private var shownFor: NavidromeServer? = null

    init {
        // Everything is reloaded for each server signed in to.
        viewModelScope.launch {
            status.collect { s ->
                val server = (s as? ServerStatus.Connected)?.server
                if (server != null && server != shownFor) {
                    shownFor = server
                    // Whatever another server listed isn't here.
                    artistsJob?.cancel()
                    artists = Load.Loading
                    playlistsJob?.cancel()
                    playlists = Load.Loading
                    refresh()
                }
            }
        }
    }

    fun refresh() {
        loadAlbums()
        if (section == ServerSection.ARTISTS) loadArtists()
        if (section == ServerSection.PLAYLISTS) loadPlaylists()
        if (query.isNotBlank()) search(query)
    }

    fun selectSection(value: ServerSection) {
        section = value
        if (value == ServerSection.ARTISTS && artists !is Load.Ready) loadArtists()
        // Re-read when opened so playlists just saved from a mix appear here too.
        if (value == ServerSection.PLAYLISTS) loadPlaylists()
    }

    fun selectSort(value: AlbumSort) {
        if (value == sort && value != AlbumSort.RANDOM) return
        sort = value
        loadAlbums()
    }

    fun loadAlbums() {
        albumsJob?.cancel()
        albums = Load.Loading
        albumsEnded = false
        loadingMore = false
        albumsJob = viewModelScope.launch {
            attempt { navidrome.albums(sort, 0, PAGE) }.fold(
                onSuccess = {
                    albums = Load.Ready(it)
                    albumsEnded = it.size < PAGE || sort == AlbumSort.RANDOM
                },
                onFailure = { albums = Load.Failed(serverError(it)) },
            )
        }
    }

    fun loadMoreAlbums() {
        val current = (albums as? Load.Ready)?.value ?: return
        if (albumsEnded || loadingMore) return
        loadingMore = true
        val forSort = sort
        albumsJob = viewModelScope.launch {
            attempt { navidrome.albums(forSort, current.size, PAGE) }.onSuccess { more ->
                if (forSort == sort) {
                    albums = Load.Ready((current + more).distinctBy { it.id })
                    albumsEnded = more.size < PAGE
                }
            }.onFailure { app.message(serverError(it)) }
            loadingMore = false
        }
    }

    fun loadArtists() {
        artistsJob?.cancel()
        artists = Load.Loading
        artistsJob = viewModelScope.launch {
            artists = attempt { navidrome.artists() }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun loadPlaylists() {
        playlistsJob?.cancel()
        playlists = Load.Loading
        playlistsJob = viewModelScope.launch {
            playlists = attempt { navidrome.playlists() }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun onQueryChange(value: String) {
        query = value
        search(value)
    }

    private fun search(value: String) {
        searchJob?.cancel()
        if (value.isBlank()) {
            results = Load.Ready(ServerSearchResults())
            return
        }
        results = Load.Loading
        searchJob = viewModelScope.launch {
            delay(300)
            results = attempt { navidrome.search(value) }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun shuffleAll() {
        if (shuffling) return
        shuffling = true
        viewModelScope.launch {
            attempt { navidrome.randomSongs() }.fold(
                onSuccess = { songs ->
                    if (songs.isEmpty()) app.message("The server has no songs yet") else app.play(songs.map { it.asStreamTrack() })
                },
                onFailure = { app.message(serverError(it)) },
            )
            shuffling = false
        }
    }

    private companion object {
        const val PAGE = 40
    }
}

/** One album, artist, playlist or generated mix on the server. */
class ServerItemViewModel(private val item: ServerItem, deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val navidrome = deps.navidrome
    val mix = if (item.kind == ServerItemKind.MIX) ServerMix.valueOf(item.id) else null
    var state by mutableStateOf<Load<ServerCollection>>(Load.Loading)
        private set
    var saving by mutableStateOf(false)
        private set
    var savedName by mutableStateOf<String?>(null)
        private set
    private var previewServer: NavidromeServer? = null
    private var loadJob: Job? = null

    init {
        load()
    }

    fun load() {
        if (saving) return
        loadJob?.cancel()
        savedName = null
        state = Load.Loading
        loadJob = viewModelScope.launch {
            state = attempt {
                when (item.kind) {
                    ServerItemKind.ALBUM -> navidrome.album(item.id)
                    ServerItemKind.ARTIST -> navidrome.artist(item.id)
                    ServerItemKind.PLAYLIST -> navidrome.playlist(item.id)
                    ServerItemKind.MIX -> {
                        val kind = requireNotNull(mix)
                        val server = navidrome.server.first() ?: error("Sign in to your server again.")
                        val songs = navidrome.mix(kind, server)
                        previewServer = server
                        ServerCollection(kind.title, kind.description, null, songs)
                    }
                }
            }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun save(name: String) {
        val server = previewServer ?: return
        val songs = (state as? Load.Ready)?.value?.songs ?: return
        if (saving || savedName != null || songs.isEmpty()) return
        saving = true
        viewModelScope.launch {
            attempt { navidrome.saveMix(server, name, songs.map { it.id }) }
                .onSuccess {
                    savedName = name
                    app.message("Saved “$name” to Navidrome")
                }
                .onFailure { app.message(serverError(it)) }
            saving = false
        }
    }
}
