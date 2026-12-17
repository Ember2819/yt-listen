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

/** The server's library: albums, artists and playlists, and a search over them. */
class ServerViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val navidrome = deps.navidrome
    val status: StateFlow<ServerStatus> = deps.serverStatus(viewModelScope)

    var section by mutableStateOf(0)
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
    private var shownFor: NavidromeServer? = null

    init {
        // Everything is reloaded for each server signed in to.
        viewModelScope.launch {
            status.collect { s ->
                val server = (s as? ServerStatus.Connected)?.server
                if (server != null && server != shownFor) {
                    shownFor = server
                    refresh()
                }
            }
        }
    }

    fun refresh() {
        loadAlbums()
        loadArtists()
        loadPlaylists()
        if (query.isNotBlank()) search(query)
    }

    fun selectSection(index: Int) {
        section = index
        if (index == 1 && artists is Load.Failed) loadArtists()
        if (index == 2 && playlists is Load.Failed) loadPlaylists()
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
        artists = Load.Loading
        viewModelScope.launch {
            artists = attempt { navidrome.artists() }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun loadPlaylists() {
        playlists = Load.Loading
        viewModelScope.launch {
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

/** One album, artist or playlist on the server. */
class ServerItemViewModel(private val item: ServerItem, private val deps: UiDeps) : ViewModel() {
    var state by mutableStateOf<Load<ServerCollection>>(Load.Loading)
        private set

    init {
        load()
    }

    fun load() {
        state = Load.Loading
        viewModelScope.launch {
            state = attempt {
                when (item.kind) {
                    ServerItemKind.ALBUM -> deps.navidrome.album(item.id)
                    ServerItemKind.ARTIST -> deps.navidrome.artist(item.id)
                    ServerItemKind.PLAYLIST -> deps.navidrome.playlist(item.id)
                }
            }.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }
}
