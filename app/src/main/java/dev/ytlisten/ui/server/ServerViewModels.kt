package dev.ytlisten.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.AlbumSort
import dev.ytlisten.core.NavidromeRepository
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

/** Check the account at both ends of a request that uses the repository's current sign-in. */
private suspend fun <T> NavidromeRepository.requestFor(account: NavidromeServer, block: suspend () -> T): Result<T>? {
    if (server.first() != account) return null
    val result = attempt(block)
    val current = server.first()
    currentCoroutineContext().ensureActive()
    return result.takeIf { current == account }
}

enum class ServerSection(val label: String) {
    MIXES("Mixes"), ALBUMS("Albums"), ARTISTS("Artists"), PLAYLISTS("Playlists")
}

/** The server's library and a search over it. */
class ServerViewModel(deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    private val navidrome = deps.navidrome
    var status by mutableStateOf<ServerStatus>(ServerStatus.Unknown)
        private set
    var accountVersion by mutableIntStateOf(0)
        private set
    private val account get() = (status as? ServerStatus.Connected)?.server

    var section by mutableStateOf(ServerSection.MIXES)
        private set
    var sort by mutableStateOf(AlbumSort.NEWEST)
        private set

    var albums by mutableStateOf<Load<List<ServerAlbum>>>(Load.Loading)
        private set
    var albumsEnded by mutableStateOf(false)
        private set
    var albumPageError by mutableStateOf<String?>(null)
        private set
    private var nextAlbumOffset = 0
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
    private var shuffleJob: Job? = null

    init {
        viewModelScope.launch {
            navidrome.server.distinctUntilChanged().collect { server ->
                searchJob?.cancel()
                albumsJob?.cancel()
                artistsJob?.cancel()
                playlistsJob?.cancel()
                shuffleJob?.cancel()
                albums = Load.Loading
                albumsEnded = false
                albumPageError = null
                nextAlbumOffset = 0
                artists = Load.Loading
                playlists = Load.Loading
                results = Load.Ready(ServerSearchResults())
                shuffling = false
                accountVersion++
                status = if (server == null) ServerStatus.None else ServerStatus.Connected(server)
                if (server != null) refresh()
            }
        }
    }

    fun refresh() {
        loadAlbums()
        if (section == ServerSection.ARTISTS) loadArtists()
        if (section == ServerSection.PLAYLISTS) loadPlaylists()
        if (searchJob?.isActive != true) search()
    }

    fun selectSection(value: ServerSection) {
        if (section == value) return
        section = value
        if (value == ServerSection.ARTISTS && artists !is Load.Ready) loadArtists()
        // Re-read when opened so playlists just saved from a mix appear here too.
        if (value == ServerSection.PLAYLISTS) loadPlaylists()
    }

    fun selectSort(value: AlbumSort) {
        if (value == sort && value != AlbumSort.RANDOM) return
        if (value != sort) albumsJob?.cancel()
        sort = value
        loadAlbums()
    }

    fun loadAlbums() {
        val server = account ?: return
        if (albums is Load.Loading && albumsJob?.isActive == true) return
        albumsJob?.cancel()
        val forSort = sort
        albums = Load.Loading
        albumsEnded = false
        albumPageError = null
        nextAlbumOffset = 0
        albumsJob = viewModelScope.launch {
            navidrome.requestFor(server) { navidrome.albums(forSort, 0, PAGE) }?.fold(
                onSuccess = {
                    albums = Load.Ready(it.distinctBy { album -> album.id })
                    nextAlbumOffset = it.size
                    albumsEnded = it.size < PAGE || forSort == AlbumSort.RANDOM
                },
                onFailure = { albums = Load.Failed(serverError(it)) },
            )
        }
    }

    fun loadMoreAlbums() {
        val server = account ?: return
        val current = (albums as? Load.Ready)?.value ?: return
        if (albumsEnded || albumsJob?.isActive == true) return
        albumPageError = null
        val forSort = sort
        val offset = nextAlbumOffset
        albumsJob = viewModelScope.launch {
            navidrome.requestFor(server) { navidrome.albums(forSort, offset, PAGE) }?.onSuccess { more ->
                val combined = (current + more).distinctBy { it.id }
                albums = Load.Ready(combined)
                nextAlbumOffset = offset + more.size
                albumsEnded = more.size < PAGE || combined.size == current.size
            }?.onFailure { albumPageError = serverError(it) }
        }
    }

    fun loadArtists() {
        val server = account ?: return
        if (artistsJob?.isActive == true) return
        artists = Load.Loading
        artistsJob = viewModelScope.launch {
            val result = navidrome.requestFor(server) { navidrome.artists() } ?: return@launch
            artists = result.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun loadPlaylists() {
        val server = account ?: return
        if (playlistsJob?.isActive == true) return
        playlists = Load.Loading
        playlistsJob = viewModelScope.launch {
            val result = navidrome.requestFor(server) { navidrome.playlists() } ?: return@launch
            playlists = result.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun onQueryChange(value: String) {
        val previous = query.trim()
        query = value
        if (value.trim() != previous) search(debounce = true)
    }

    fun retrySearch() {
        if (results is Load.Failed) search()
    }

    private fun search(debounce: Boolean = false) {
        searchJob?.cancel()
        val value = query.trim()
        if (value.isEmpty()) {
            results = Load.Ready(ServerSearchResults())
            return
        }
        val server = account ?: return
        results = Load.Loading
        searchJob = viewModelScope.launch {
            if (debounce) delay(300)
            val result = navidrome.requestFor(server) { navidrome.search(value) } ?: return@launch
            results = result.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun shuffleAll() {
        val server = account ?: return
        if (shuffling) return
        shuffling = true
        shuffleJob = viewModelScope.launch {
            navidrome.requestFor(server) { navidrome.randomSongs() }?.fold(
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
    var accountUnavailable by mutableStateOf(false)
        private set
    private val openedFor = (app.serverStatus.value as? ServerStatus.Connected)?.server
    private var activeServer: NavidromeServer? = null
    private var loadJob: Job? = null
    private var saveJob: Job? = null

    init {
        viewModelScope.launch {
            navidrome.server.distinctUntilChanged().collect { server ->
                val original = activeServer ?: openedFor
                if (server == null || (original != null && original != server)) {
                    // Item IDs only make sense on the account this destination opened from.
                    accountUnavailable = true
                    loadJob?.cancel()
                    saveJob?.cancel()
                    saving = false
                    savedName = null
                    state = Load.Failed("Open this item again from your current server library.")
                } else if (!accountUnavailable) {
                    activeServer = server
                    load()
                }
            }
        }
    }

    fun load() {
        val server = activeServer ?: return
        if (accountUnavailable || saving || loadJob?.isActive == true) return
        savedName = null
        state = Load.Loading
        loadJob = viewModelScope.launch {
            val result = navidrome.requestFor(server) {
                when (item.kind) {
                    ServerItemKind.ALBUM -> navidrome.album(item.id)
                    ServerItemKind.ARTIST -> navidrome.artist(item.id)
                    ServerItemKind.PLAYLIST -> navidrome.playlist(item.id)
                    ServerItemKind.MIX -> {
                        val kind = requireNotNull(mix)
                        val songs = navidrome.mix(kind, server)
                        ServerCollection(kind.title, kind.description, null, songs)
                    }
                }
            } ?: return@launch
            state = result.fold({ Load.Ready(it) }, { Load.Failed(serverError(it)) })
        }
    }

    fun save(name: String) {
        val server = activeServer ?: return
        val songs = (state as? Load.Ready)?.value?.songs ?: return
        if (mix == null || accountUnavailable || saving || savedName != null || songs.isEmpty()) return
        saving = true
        saveJob = viewModelScope.launch {
            navidrome.requestFor(server) { navidrome.saveMix(server, name, songs.map { it.id }) }
                ?.onSuccess {
                    savedName = name
                    app.message("Saved “$name” to Navidrome")
                }
                ?.onFailure { app.message(serverError(it)) }
            saving = false
        }
    }
}
