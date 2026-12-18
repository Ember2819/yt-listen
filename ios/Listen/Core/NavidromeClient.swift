import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(Security)
import Security
#endif

/// Sends signed Subsonic requests. Swappable so tests run without a server.
protocol NavidromeTransport: Sendable {
    /// GETs [url]; returns the body and HTTP status. [write] requests must not be retried.
    func get(_ url: URL, write: Bool) async throws -> (Data, Int)
}

struct NavidromeURLSessionTransport: NavidromeTransport {
    static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 60
        c.httpMaximumConnectionsPerHost = 4
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil          // signed addresses never reach a disk cache
        c.httpCookieStorage = nil
        return URLSession(configuration: c)
    }()

    func get(_ url: URL, write: Bool) async throws -> (Data, Int) {
        var r = URLRequest(url: url)
        r.setValue("Listen", forHTTPHeaderField: "User-Agent")
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        if write { r.timeoutInterval = 30 }
        let resp = try await Http.send(r, session: Self.session)
        return (resp.data, resp.status)
    }
}

/// Where the sign-in lives. The password is never stored: only the salted token (or, for servers that refuse
/// tokens, the hex password Subsonic asks for, which is why this is kept like a password).
protocol NavidromeCredentialVault: AnyObject, Sendable {
    func load() -> NavidromeAccount?
    func save(_ account: NavidromeAccount) throws
    func clear()
}

final class NavidromeMemoryVault: NavidromeCredentialVault, @unchecked Sendable {
    private let lock = NSLock()
    private var account: NavidromeAccount?
    init(_ account: NavidromeAccount? = nil) { self.account = account }
    func load() -> NavidromeAccount? { lock.lock(); defer { lock.unlock() }; return account }
    func save(_ account: NavidromeAccount) throws { lock.lock(); self.account = account; lock.unlock() }
    func clear() { lock.lock(); account = nil; lock.unlock() }
}

#if canImport(Security)
/// The Keychain, this device only, readable after the first unlock so locked-screen playback can keep streaming.
/// Sideloaded builds without a keychain entitlement fall back to a file that is excluded from backups and encrypted
/// with the device until first unlock.
final class NavidromeKeychainVault: NavidromeCredentialVault, @unchecked Sendable {
    private let service = "dev.ytlisten.navidrome"
    private let key = "account"
    private let lock = NSLock()

    private var base: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: key]
    }

    private var fallback: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Navidrome", isDirectory: true)
        return dir.appendingPathComponent("account.json")
    }

    func load() -> NavidromeAccount? {
        lock.lock(); defer { lock.unlock() }
        var q = base
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        if SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data,
           let a = try? JSONDecoder().decode(NavidromeAccount.self, from: d) {
            return a
        }
        guard let d = try? Data(contentsOf: fallback) else { return nil }
        return try? JSONDecoder().decode(NavidromeAccount.self, from: d)
    }

    func save(_ account: NavidromeAccount) throws {
        lock.lock(); defer { lock.unlock() }
        let data = try JSONEncoder().encode(account)
        SecItemDelete(base as CFDictionary)
        var add = base
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        if SecItemAdd(add as CFDictionary, nil) == errSecSuccess {
            try? FileManager.default.removeItem(at: fallback)
            return
        }
        try FileManager.default.createDirectory(at: fallback.deletingLastPathComponent(), withIntermediateDirectories: true)
        #if os(iOS)
        try data.write(to: fallback, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: fallback, options: .atomic)
        #endif
        var url = fallback
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
    }

    func clear() {
        lock.lock(); defer { lock.unlock() }
        SecItemDelete(base as CFDictionary)
        try? FileManager.default.removeItem(at: fallback)
    }
}
#endif

enum NavidromeVault {
    static let system: NavidromeCredentialVault = {
        #if canImport(Security)
        return NavidromeKeychainVault()
        #else
        return NavidromeMemoryVault()
        #endif
    }()
}

/// The signed-in Navidrome server: sign-in, browsing, search, mixes, playlists, streams, art and scrobbles.
/// Songs come back as VideoItems with `nd.` ids and `nd-art:` art references, so nothing kept by the app holds a
/// signed address. Errors never carry an address either.
actor NavidromeClient {
    static let shared = NavidromeClient()

    private let vault: NavidromeCredentialVault
    private let transport: NavidromeTransport
    private var loaded = false
    private var cached: NavidromeAccount?

    static let backendName = "Navidrome"
    static let pageSize = 40
    static let maxArtistAlbums = 12
    /// Stream addresses are signed with the account, not by time; this keeps a sign-out or new server taking effect soon.
    static let streamLifetime: TimeInterval = 30 * 60

    init(vault: NavidromeCredentialVault = NavidromeVault.system, transport: NavidromeTransport = NavidromeURLSessionTransport()) {
        self.vault = vault
        self.transport = transport
    }

    // MARK: sign-in

    func account() -> NavidromeAccount? {
        if !loaded { cached = vault.load(); loaded = true }
        return cached
    }

    var server: NavidromeServer? { account()?.server }

    private func requireAccount() throws -> NavidromeAccount {
        guard let a = account() else { throw NavidromeError.notSignedIn }
        return a
    }

    /// Checks the address and sign-in with the server and keeps them. Throws with a message for the listener.
    func connect(url: String, user: String, password: String) async throws -> NavidromeServer {
        guard let base = Subsonic.normalizeUrl(url) else { throw NavidromeError(0, "That isn't a server address") }
        let name = user.trimmed()
        if name.isEmpty { throw NavidromeError(0, "Enter your username") }
        if password.isEmpty { throw NavidromeError(0, "Enter your password") }
        var a = NavidromeAccount.withToken(url: base, user: name, password: password)
        do {
            _ = try await call(a, "ping")
        } catch let e as NavidromeError where e.code == 41 {
            a = NavidromeAccount.withPassword(url: base, user: name, password: password)
            _ = try await call(a, "ping")
        }
        do { try vault.save(a) } catch { throw NavidromeError(0, "Couldn't keep the sign-in on this device") }
        cached = a
        loaded = true
        return a.server
    }

    func disconnect() {
        vault.clear()
        cached = nil
        loaded = true
    }

    // MARK: requests

    /// The `subsonic-response` of a call. Never throws an error that holds the signed address.
    nonisolated func call(_ a: NavidromeAccount, _ method: String, _ params: [(String, String)] = [], write: Bool = false) async throws -> JSON {
        guard let url = a.endpoint(method, params) else { throw NavidromeError(0, "That isn't a server address") }
        return try await request(url, write: write)
    }

    private nonisolated func request(_ url: URL, write: Bool) async throws -> JSON {
        let (data, status) = try await transport.get(url, write: write)
        switch status {
        case 200..<300: break
        case 401, 403: throw NavidromeError(40, "The server refused the sign-in")
        case 404: throw NavidromeError.notAServer
        default: throw NavidromeError(0, "The server answered with an error (HTTP \(status))")
        }
        return try Subsonic.response(JSON.parse(data))
    }

    // MARK: library

    func albums(_ sort: NavidromeAlbumSort, offset: Int = 0, size: Int = NavidromeClient.pageSize) async throws -> [NavidromeAlbum] {
        try await albums(requireAccount(), sort, offset: offset, size: size)
    }

    private nonisolated func albums(_ a: NavidromeAccount, _ sort: NavidromeAlbumSort, offset: Int, size: Int) async throws -> [NavidromeAlbum] {
        let r = try await call(a, "getAlbumList2", [("type", sort.api), ("size", "\(size)"), ("offset", "\(offset)")])
        return Subsonic.albums(r["albumList2"], "album", fingerprint: a.fingerprint)
    }

    func artists() async throws -> [NavidromeArtist] {
        let a = try requireAccount()
        return Subsonic.indexedArtists(try await call(a, "getArtists"), fingerprint: a.fingerprint)
    }

    func playlists() async throws -> [NavidromePlaylist] {
        let a = try requireAccount()
        return Subsonic.playlists(try await call(a, "getPlaylists")["playlists"], "playlist", fingerprint: a.fingerprint)
    }

    func album(_ id: String) async throws -> NavidromeCollection {
        try await album(requireAccount(), id)
    }

    private nonisolated func album(_ a: NavidromeAccount, _ id: String) async throws -> NavidromeCollection {
        let o = try await call(a, "getAlbum", [("id", id)])["album"]
        guard o.object != nil else { throw NavidromeError(70, "Album not found") }
        let album = Subsonic.album(o, fingerprint: a.fingerprint)
        let subtitle = [album?.artist.trimmed().isEmpty == false ? album?.artist : nil, album?.year.map(String.init)]
            .compactMap { $0 }.joined(separator: "  \u{00B7}  ")
        return NavidromeCollection(name: album?.name ?? "Album", subtitle: subtitle,
                                   coverUrl: NavidromeArt.ref(o["coverArt"].string ?? id, size: 600, fingerprint: a.fingerprint),
                                   songs: Subsonic.songs(o, "song", fingerprint: a.fingerprint))
    }

    func artist(_ id: String) async throws -> NavidromeCollection {
        let a = try requireAccount()
        let o = try await call(a, "getArtist", [("id", id)])["artist"]
        guard o.object != nil else { throw NavidromeError(70, "Artist not found") }
        let albums = Subsonic.albums(o, "album", fingerprint: a.fingerprint).sorted { ($0.year ?? 0) > ($1.year ?? 0) }
        // Their songs, album by album, newest first (capped, so a huge discography stays one quick load).
        let picked = Array(albums.prefix(Self.maxArtistAlbums))
        let songs: [VideoItem] = await withTaskGroup(of: (Int, [VideoItem]).self) { group in
            for (i, entry) in picked.enumerated() {
                group.addTask { (i, (try? await self.album(a, entry.id).songs) ?? []) }
            }
            var parts = Array(repeating: [VideoItem](), count: picked.count)
            for await (i, s) in group { parts[i] = s }
            return parts.flatMap { $0 }
        }
        let artist = Subsonic.artist(o, fingerprint: a.fingerprint)
        return NavidromeCollection(name: o["name"].string ?? "Artist",
                                   subtitle: albums.count == 1 ? "1 album" : "\(albums.count) albums",
                                   coverUrl: artist?.coverUrl, songs: songs, albums: albums)
    }

    func playlist(_ id: String) async throws -> NavidromeCollection {
        let a = try requireAccount()
        let o = try await call(a, "getPlaylist", [("id", id)])["playlist"]
        guard o.object != nil else { throw NavidromeError(70, "Playlist not found") }
        let p = Subsonic.playlist(o, fingerprint: a.fingerprint)
        return NavidromeCollection(name: p?.name ?? "Playlist", subtitle: p?.owner.map { "By \($0)" } ?? "",
                                   coverUrl: p?.coverUrl, songs: Subsonic.songs(o, "entry", fingerprint: a.fingerprint))
    }

    func search(_ query: String) async throws -> NavidromeSearchResults {
        let q = query.trimmed()
        if q.isEmpty { return NavidromeSearchResults() }
        let a = try requireAccount()
        let r = try await call(a, "search3", [("query", q), ("artistCount", "8"), ("albumCount", "12"), ("songCount", "40")])["searchResult3"]
        let fp = a.fingerprint
        return NavidromeSearchResults(artists: Subsonic.artists(r, "artist", fingerprint: fp),
                                      albums: Subsonic.albums(r, "album", fingerprint: fp),
                                      songs: Subsonic.songs(r, "song", fingerprint: fp))
    }

    /// Songs picked at random from the whole server, for shuffling everything.
    func randomSongs(_ size: Int = 100) async throws -> [VideoItem] {
        try await randomSongs(requireAccount(), size)
    }

    private nonisolated func randomSongs(_ a: NavidromeAccount, _ size: Int) async throws -> [VideoItem] {
        Subsonic.songs(try await call(a, "getRandomSongs", [("size", "\(size)")])["randomSongs"], "song", fingerprint: a.fingerprint)
    }

    // MARK: mixes

    private func account(for server: NavidromeServer) throws -> NavidromeAccount {
        let a = try requireAccount()
        guard a.server == server else { throw NavidromeError.serverChanged }
        return a
    }

    /// A mix preview, built without writing to the server.
    func mix(_ kind: NavidromeMix, server: NavidromeServer) async throws -> [VideoItem] {
        let a = try account(for: server)
        let pools: [[VideoItem]]
        switch kind {
        case .random:
            pools = [try await randomSongs(a, 100)]
        case .starred:
            pools = [Subsonic.songs(try await call(a, "getStarred2")["starred2"], "song", fingerprint: a.fingerprint)]
        case .onRepeat, .fresh:
            var seen = Set<String>()
            let list = try await albums(a, kind == .onRepeat ? .frequent : .newest, offset: 0, size: 9).filter { seen.insert($0.id).inserted }
            var collected: [[VideoItem]] = []
            // Three at a time: bounded fan-out and work on large libraries and old phones.
            for start in stride(from: 0, to: min(list.count, 9), by: 3) {
                let group = Array(list[start..<min(start + 3, list.count)])
                let songs = try await withThrowingTaskGroup(of: (Int, [VideoItem]).self) { g -> [[VideoItem]] in
                    for (i, album) in group.enumerated() { g.addTask { (i, try await self.album(a, album.id).songs) } }
                    var parts = Array(repeating: [VideoItem](), count: group.count)
                    for try await (i, s) in g { parts[i] = s }
                    return parts
                }
                collected += songs
            }
            pools = collected
        }
        return NavidromeMix.sequence(pools)
    }

    /// Creates a new server playlist in preview order, only on the account the preview came from.
    func saveMix(server: NavidromeServer, name: String, songIds: [String]) async throws {
        let a = try account(for: server)
        let title = name.trimmed()
        let ids = songIds.compactMap(NavidromeId.songId)
        guard !title.isEmpty, !ids.isEmpty, ids.count <= NavidromeMix.size * 2 else { throw NavidromeError(0, "Nothing to save") }
        _ = try await call(a, "createPlaylist", [("name", title)] + ids.map { ("songId", $0) }, write: true)
    }

    // MARK: playback

    /// A signed stream for an `nd.` song. The address holds the sign-in: hand it to the player or downloader only,
    /// never store or log it.
    func stream(_ id: String, quality: AudioQuality, artwork: String? = nil) async throws -> ResolvedStream {
        guard let songId = NavidromeId.songId(id) else { throw NavidromeError(0, "Not a Navidrome song") }
        let a = try requireAccount()
        // A saved song belongs to the account it came from, including after a server switch.
        if let ref = artwork, NavidromeArt.parse(ref)?.fingerprint != a.fingerprint {
            throw NavidromeError.serverChanged
        }
        let song = try await call(a, "getSong", [("id", songId)])["song"]
        guard account() == a else { throw NavidromeError.serverChanged }
        guard song.object != nil else { throw NavidromeError(70, "The server doesn't have that song any more") }
        let suffix = song["suffix"].string?.lowercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }.prefix(5).description
        let ext = (suffix?.isEmpty ?? true) ? nil : suffix
        let mime = song["contentType"].string
        let kbps = song["bitRate"].int ?? 0
        let plan = NavidromeStreamPlan.choose(suffix: ext, contentType: mime, bitRateKbps: kbps, quality: quality)
        let params: [(String, String)]
        switch plan {
        case .raw: params = [("id", songId), ("format", "raw")]
        case .mp3(let k): params = [("id", songId), ("format", "mp3"), ("maxBitRate", "\(k)"), ("estimateContentLength", "true")]
        }
        guard let url = a.endpoint("stream", params) else { throw NavidromeError(0, "That isn't a server address") }
        let isRaw = plan == .raw
        let rawMime = mime ?? (ext == "mp3" ? "audio/mpeg" : "audio/mp4")
        var kbpsOut = kbps
        if case .mp3(let k) = plan { kbpsOut = k }
        return ResolvedStream(
            url: url.absoluteString,
            mimeType: isRaw ? rawMime : "audio/mpeg",
            ext: isRaw ? (ext ?? AudioPicker.ext(forMime: rawMime)) : "mp3",
            bitrate: kbpsOut * 1000,
            contentLength: isRaw ? (song["size"].int64 ?? -1) : -1,
            headers: ["User-Agent": "Listen"],
            source: "\(Self.backendName) \u{00B7} \(a.server.name)",
            backend: Self.backendName,
            title: song["title"].string,
            channelName: song["artist"].string,
            channelId: nil,
            durationSec: song["duration"].int64 ?? -1,
            thumbnailUrl: NavidromeArt.ref(song["coverArt"].string ?? song["albumId"].string ?? songId, size: 600, fingerprint: a.fingerprint),
            validFor: Self.streamLifetime
        )
    }

    /// Tells the server a song was played, so its play counts and "recently played" stay right. Best effort.
    func scrobble(_ id: String, artwork: String? = nil) async {
        guard let songId = NavidromeId.songId(id), let a = account() else { return }
        if let ref = artwork, NavidromeArt.parse(ref)?.fingerprint != a.fingerprint { return }
        _ = try? await call(a, "scrobble", [("id", songId), ("submission", "true")])
    }

    /// Shows the song as playing now on the server (Navidrome's "now playing"). Best effort.
    func nowPlaying(_ id: String) async {
        guard let songId = NavidromeId.songId(id), let a = account() else { return }
        _ = try? await call(a, "scrobble", [("id", songId), ("submission", "false")])
    }

    // MARK: art

    nonisolated static func isArtRef(_ url: String) -> Bool { NavidromeArt.isRef(url) }

    /// The signed `getCoverArt` address for an `nd-art:` reference, or nil when signed out or it's another account's.
    /// Use it only to fetch; cache under the reference itself.
    func artURL(_ ref: String) -> URL? {
        guard let a = account() else { return nil }
        return NavidromeArt.url(ref, account: a)
    }
}
