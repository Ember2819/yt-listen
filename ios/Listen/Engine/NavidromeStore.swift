import Foundation
import SwiftUI

/// Something loaded from the server.
enum NavidromeLoad<T> {
    case loading
    case ready(T)
    case failed(String)

    var value: T? { if case .ready(let v) = self { return v } else { return nil } }
    var isLoading: Bool { if case .loading = self { return true } else { return false } }
}

enum NavidromeSection: String, CaseIterable, Hashable {
    case mixes, albums, artists, playlists
    var label: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }
}

/// A page inside the Navidrome tab.
enum NavidromeRoute: Hashable {
    case album(id: String, name: String?)
    case artist(id: String, name: String?)
    case playlist(id: String, name: String?)
    case mix(NavidromeMix)

    var key: String {
        switch self {
        case .album(let id, _): return "al:" + id
        case .artist(let id, _): return "ar:" + id
        case .playlist(let id, _): return "pl:" + id
        case .mix(let m): return "mix:" + m.rawValue
        }
    }

    static func == (a: NavidromeRoute, b: NavidromeRoute) -> Bool { a.key == b.key }
    func hash(into h: inout Hasher) { h.combine(key) }
}

/// The sign-in, shared by Settings and the Navidrome tab. Browsing state lives in [browser], so Settings doesn't
/// redraw while the tab loads.
@MainActor
final class NavidromeStore: ObservableObject {
    @Published private(set) var connected: Bool
    @Published private(set) var server: NavidromeServer?

    let browser: NavidromeBrowser
    let client: NavidromeClient

    init() {
        // Keychain items outlive the app; a fresh install starts signed out.
        let installed = "navidrome.installed"
        if !UserDefaults.standard.bool(forKey: installed) {
            NavidromeVault.system.clear()
            UserDefaults.standard.set(true, forKey: installed)
        }
        let s = NavidromeVault.system.load()?.server
        server = s
        connected = s != nil
        client = .shared
        browser = NavidromeBrowser(client: .shared)
        browser.server = s
    }

    /// Checks the address and sign-in with the server and keeps them. Throws a NavidromeError with a message.
    @discardableResult
    func connect(url: String, user: String, password: String) async throws -> NavidromeServer {
        do {
            let s = try await client.connect(url: url, user: user, password: password)
            let changed = s != server
            server = s
            connected = true
            if changed { browser.reset(for: s) }
            return s
        } catch {
            throw NavidromeError(0, NavidromeError.describe(error))
        }
    }

    /// Signs out. Songs added to the library stay, and stream again once signed back in.
    func disconnect() async {
        await client.disconnect()
        server = nil
        connected = false
        browser.reset(for: nil)
    }
}

/// The Navidrome tab's lists, search, open pages and shuffle.
@MainActor
final class NavidromeBrowser: ObservableObject {
    @Published var section: NavidromeSection = .mixes
    @Published private(set) var sort: NavidromeAlbumSort = .newest
    @Published private(set) var albums: NavidromeLoad<[NavidromeAlbum]> = .loading
    @Published private(set) var albumsEnded = false
    @Published private(set) var loadingMore = false
    @Published private(set) var artists: NavidromeLoad<[NavidromeArtist]> = .loading
    @Published private(set) var playlists: NavidromeLoad<[NavidromePlaylist]> = .loading
    @Published private(set) var query = ""
    @Published private(set) var results: NavidromeLoad<NavidromeSearchResults> = .ready(NavidromeSearchResults())
    @Published private(set) var shuffling = false
    @Published private(set) var path: [NavidromeRoute] = []

    fileprivate(set) var server: NavidromeServer?
    let client: NavidromeClient
    private var shownFor: NavidromeServer?
    private var albumsTask: Task<Void, Never>?
    private var artistsTask: Task<Void, Never>?
    private var playlistsTask: Task<Void, Never>?
    private var searchTask: Task<Void, Never>?

    init(client: NavidromeClient) { self.client = client }

    var searching: Bool { !query.trimmed().isEmpty }

    /// Loads the first lists once per server, when the tab is shown.
    func appear() {
        guard let s = server, s != shownFor else { return }
        shownFor = s
        refresh()
    }

    fileprivate func reset(for server: NavidromeServer?) {
        [albumsTask, artistsTask, playlistsTask, searchTask].forEach { $0?.cancel() }
        albumsTask = nil; artistsTask = nil; playlistsTask = nil; searchTask = nil
        self.server = server
        shownFor = nil
        section = .mixes
        albums = .loading
        artists = .loading
        playlists = .loading
        albumsEnded = false
        loadingMore = false
        query = ""
        results = .ready(NavidromeSearchResults())
        path = []
    }

    func refresh() {
        loadAlbums()
        if section == .artists { loadArtists() }
        if section == .playlists { loadPlaylists() }
        if searching { search(query) }
    }

    func select(_ s: NavidromeSection) {
        section = s
        if s == .artists && artists.value == nil && !(artists.isLoading && artistsTask != nil) { loadArtists() }
        // Re-read when opened, so playlists just saved from a mix appear.
        if s == .playlists { loadPlaylists() }
    }

    func select(_ s: NavidromeAlbumSort) {
        if s == sort && s != .random { return }
        sort = s
        loadAlbums()
    }

    func loadAlbums() {
        albumsTask?.cancel()
        albums = .loading
        albumsEnded = false
        loadingMore = false
        let sort = self.sort
        albumsTask = Task {
            do {
                let list = try await client.albums(sort, offset: 0)
                guard !Task.isCancelled else { return }
                albums = .ready(list)
                albumsEnded = list.count < NavidromeClient.pageSize || sort == .random
            } catch {
                guard !Task.isCancelled else { return }
                albums = .failed(NavidromeError.describe(error))
            }
        }
    }

    func loadMoreAlbums(onError: @escaping (String) -> Void) {
        guard let current = albums.value, !albumsEnded, !loadingMore else { return }
        loadingMore = true
        let sort = self.sort
        albumsTask = Task {
            defer { loadingMore = false }
            do {
                let more = try await client.albums(sort, offset: current.count)
                guard !Task.isCancelled, sort == self.sort else { return }
                var seen = Set(current.map(\.id))
                albums = .ready(current + more.filter { seen.insert($0.id).inserted })
                albumsEnded = more.count < NavidromeClient.pageSize
            } catch {
                if !Task.isCancelled { onError(NavidromeError.describe(error)) }
            }
        }
    }

    func loadArtists() {
        artistsTask?.cancel()
        artists = .loading
        artistsTask = Task {
            do {
                let list = try await client.artists()
                if !Task.isCancelled { artists = .ready(list) }
            } catch {
                if !Task.isCancelled { artists = .failed(NavidromeError.describe(error)) }
            }
        }
    }

    func loadPlaylists() {
        playlistsTask?.cancel()
        if playlists.value == nil { playlists = .loading }
        playlistsTask = Task {
            do {
                let list = try await client.playlists()
                if !Task.isCancelled { playlists = .ready(list) }
            } catch {
                if !Task.isCancelled { playlists = .failed(NavidromeError.describe(error)) }
            }
        }
    }

    func setQuery(_ value: String) {
        guard value != query else { return }
        query = value
        search(value)
    }

    private func search(_ value: String) {
        searchTask?.cancel()
        let q = value.trimmed()
        if q.isEmpty { results = .ready(NavidromeSearchResults()); return }
        results = .loading
        searchTask = Task {
            try? await Task.sleep(nanoseconds: 300_000_000)
            guard !Task.isCancelled else { return }
            do {
                let r = try await client.search(q)
                if !Task.isCancelled { results = .ready(r) }
            } catch {
                if !Task.isCancelled { results = .failed(NavidromeError.describe(error)) }
            }
        }
    }

    func retrySearch() { search(query) }

    /// Random songs from the whole server, handed to [play].
    func shuffleAll(play: @escaping ([VideoItem]) -> Void, message: @escaping (String) -> Void) {
        guard !shuffling else { return }
        shuffling = true
        Task {
            defer { shuffling = false }
            do {
                let songs = try await client.randomSongs()
                if songs.isEmpty { message("The server has no songs yet") } else { play(songs) }
            } catch {
                message(NavidromeError.describe(error))
            }
        }
    }

    // MARK: pages

    func open(_ r: NavidromeRoute) {
        Haptics.tick()
        if path.last == r { return }
        withAnimation(Motion.sheet) { path.removeAll { $0 == r }; path.append(r) }
    }

    func back() {
        guard !path.isEmpty else { return }
        withAnimation(Motion.sheet) { _ = path.removeLast() }
    }

    /// For a tab reselect: back to the tab's first page.
    func popToRoot() {
        guard !path.isEmpty else { return }
        withAnimation(Motion.sheet) { path = [] }
    }
}

/// One album, artist, playlist or mix preview.
@MainActor
final class NavidromeItemModel: ObservableObject {
    @Published private(set) var state: NavidromeLoad<NavidromeCollection> = .loading
    @Published private(set) var saving = false
    @Published private(set) var savedName: String?
    private var previewServer: NavidromeServer?
    private var task: Task<Void, Never>?
    private var started = false

    func loadOnce(_ route: NavidromeRoute, server: NavidromeServer?, client: NavidromeClient) {
        guard !started else { return }
        started = true
        load(route, server: server, client: client)
    }

    func load(_ route: NavidromeRoute, server: NavidromeServer?, client: NavidromeClient) {
        if saving { return }
        task?.cancel()
        savedName = nil
        state = .loading
        task = Task {
            do {
                let c: NavidromeCollection
                switch route {
                case .album(let id, _): c = try await client.album(id)
                case .artist(let id, _): c = try await client.artist(id)
                case .playlist(let id, _): c = try await client.playlist(id)
                case .mix(let kind):
                    guard let s = server else { throw NavidromeError.notSignedIn }
                    let songs = try await client.mix(kind, server: s)
                    previewServer = s
                    c = NavidromeCollection(name: kind.title, subtitle: kind.description, coverUrl: nil, songs: songs)
                }
                if !Task.isCancelled { state = .ready(c) }
            } catch {
                if !Task.isCancelled { state = .failed(NavidromeError.describe(error)) }
            }
        }
    }

    /// Saves the mix preview as a new playlist on the server it came from.
    func save(_ name: String, client: NavidromeClient, done: @escaping (String) -> Void) {
        guard let s = previewServer, let songs = state.value?.songs, !songs.isEmpty, !saving, savedName == nil else { return }
        let title = name.trimmed()
        guard !title.isEmpty else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                try await client.saveMix(server: s, name: title, songIds: songs.map(\.id))
                savedName = title
                done("Saved \u{201C}\(title)\u{201D} to Navidrome")
            } catch {
                done(NavidromeError.describe(error))
            }
        }
    }
}
