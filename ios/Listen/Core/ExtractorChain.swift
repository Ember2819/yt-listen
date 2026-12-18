import Foundation

/// Runs an operation against an ordered list of backends, each bounded by a timeout, returning the first success.
enum Chain {
    static func firstSuccess<B, T>(_ what: String, _ backends: [B], timeout: (B) -> Double,
                                   _ block: @escaping (B) async throws -> T) async throws -> (T, B) {
        var failures: [(String, Error)] = []
        for b in backends {
            try Task.checkCancellation()
            do {
                let r = try await withTimeout(timeout(b)) { try await block(b) }
                return (r, b)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                failures.append(((b as? Backend)?.name ?? "source", error))
            }
        }
        throw failed(what, failures)
    }

    static func failed(_ what: String, _ failures: [(String, Error)]) -> AllSourcesFailed {
        let msg: String
        if failures.isEmpty {
            msg = "No sources available for \(what)"
        } else if failures.allSatisfy({ ErrorText.isNetwork($0.1) && ErrorText.short($0.1) != "timeout" }) {
            msg = "No internet connection"
        } else {
            msg = "All sources failed: " + failures.map { "\($0.0) (\(ErrorText.short($0.1)))" }.joined(separator: ", ")
        }
        return AllSourcesFailed(message: msg, failures: failures)
    }
}

/// Resolves a playable audio URL for a video through YouTube → Piped → Invidious, with a short-lived cache.
actor StreamResolver {
    private let backends: [StreamBackend]
    private let quality: () -> AudioQuality
    private var cache: [String: (quality: AudioQuality, stream: ResolvedStream)] = [:]

    init(backends: [StreamBackend], quality: @escaping () -> AudioQuality) {
        self.backends = backends
        self.quality = quality
    }

    func resolve(_ videoId: String, exclude: Set<String> = [], useCache: Bool = true, quality q: AudioQuality? = nil, artwork: String? = nil) async throws -> ResolvedStream {
        try Task.checkCancellation()
        let wanted = q ?? quality()
        // Never retain a private server URL past a disconnect/account change.
        if NavidromeId.isSong(videoId) {
            return try await NavidromeClient.shared.stream(videoId, quality: wanted, artwork: artwork)
        }
        if useCache, let entry = cache[videoId], entry.quality == wanted,
           !exclude.contains(entry.stream.backend), entry.stream.expiresAt > Date() { return entry.stream }
        let list: [StreamBackend]
        if SoundCloudID.isTrack(videoId) {
            list = [SoundCloudBackend()]
        } else {
            guard YouTubeLinks.isVideoId(videoId) else { throw AppError("Unknown track source") }
            list = backends.filter { !exclude.contains($0.name) }
        }
        let (stream, _) = try await Chain.firstSuccess("resolve \(videoId)", list, timeout: { $0 is InnerTube ? 30 : 40 }) { backend in
            if let tube = backend as? InnerTube {
                return try await tube.resolve(videoId, quality: wanted, excluding: exclude)
            }
            return try await backend.resolve(videoId, quality: wanted)
        }
        try Task.checkCancellation()
        cache[videoId] = (wanted, stream)
        if cache.count > 64, let oldest = cache.min(by: { $0.value.stream.resolvedAt < $1.value.stream.resolvedAt }) {
            cache[oldest.key] = nil
        }
        return stream
    }

    /// A resolved URL isn't a success until its audio is saved. Exclude the client that
    /// actually served the rejection, never a newly resolved (and possibly good) URL.
    func downloading<T>(_ id: String, quality: AudioQuality, artwork: String? = nil, _ save: @Sendable (ResolvedStream) async throws -> T) async throws -> (ResolvedStream, T) {
        var rejected = Set<String>()
        var lastRejection: Error?
        let youtube = YouTubeLinks.isVideoId(id)
        let attempts = youtube ? InnerTube.playerClients.count + backends.count : 2
        for attempt in 0..<attempts {
            try Task.checkCancellation()
            let stream: ResolvedStream
            do {
                stream = try await resolve(id, exclude: rejected, useCache: attempt == 0, quality: quality, artwork: artwork)
            } catch let failure as AllSourcesFailed {
                if let rejection = lastRejection, failure.failures.isEmpty { throw rejection }
                throw failure
            }
            do {
                return (stream, try await save(stream))
            } catch HttpError.status(let code, let host) where [401, 403, 404, 410].contains(code) {
                try Task.checkCancellation()
                lastRejection = HttpError.status(code, host)
                invalidate(id)
                if youtube { rejected.insert(stream.backend) }
            }
        }
        throw lastRejection ?? AppError("No audio available")
    }

    func invalidate(_ videoId: String) { cache[videoId] = nil }
}

/// Search, channels and links over YouTube → Piped → Invidious. Pages are always continued by the backend that made them.
final class SearchService: @unchecked Sendable {
    let innerTube: InnerTube
    private let searchBackends: [SearchBackend]
    private let channelBackends: [ChannelBackend]
    let resolver: StreamResolver
    private let musicSources: [MusicLinkSource]
    private let lock = NSLock()
    private var trackMatches: [MusicTrack: VideoItem] = [:]

    init(innerTube: InnerTube, piped: PipedBackend, invidious: InvidiousBackend, resolver: StreamResolver,
         musicSources: [MusicLinkSource] = [SpotifyClient(), SoundCloudClient(), PandoraClient()]) {
        self.innerTube = innerTube
        self.searchBackends = [innerTube, piped, invidious]
        self.channelBackends = [innerTube, piped, invidious]
        self.resolver = resolver
        self.musicSources = musicSources
    }

    private func timeout(_ b: Backend) -> Double { b is InnerTube ? 20 : 35 }

    func search(_ query: String, filter: SearchFilter, page: PageToken? = nil) async throws -> Page<SearchItem> {
        let q = query.trimmed()
        if q.isEmpty { return Page(items: [], next: nil) }
        if let p = page {
            guard let b = searchBackends.first(where: { $0.name == p.backend }) else { return Page(items: [], next: nil) }
            do {
                return try await withTimeout(timeout(b)) { try await b.search(q, filter: filter, page: p) }
            } catch is CancellationError { throw CancellationError() } catch {
                throw Chain.failed("search", [(b.name, error)])
            }
        }
        return try await Chain.firstSuccess("search", searchBackends, timeout: timeout) { try await $0.search(q, filter: filter, page: nil) }.0
    }

    func suggestions(_ query: String) async -> [String] {
        let q = query.trimmed()
        if q.isEmpty { return [] }
        guard let r = try? await Chain.firstSuccess("suggestions", searchBackends, timeout: { _ in 6 }, { try await $0.suggestions(q) }).0 else { return [] }
        var seen = Set<String>()
        return Array(r.filter { seen.insert($0).inserted }.prefix(12))
    }

    func channel(_ idOrUrl: String) async throws -> ChannelDetails {
        guard let ref = toRef(idOrUrl) else { throw AppError("Not a YouTube channel: \(idOrUrl)") }
        return try await Chain.firstSuccess("channel", channelBackends, timeout: timeout) { try await $0.channel(ref) }.0
    }

    func channelVideos(_ channelId: String, page: PageToken?) async throws -> Page<VideoItem> {
        if let p = page {
            guard let b = channelBackends.first(where: { $0.name == p.backend }) else { return Page(items: [], next: nil) }
            do {
                return try await withTimeout(timeout(b)) { try await b.channelVideos(channelId, page: p) }
            } catch is CancellationError { throw CancellationError() } catch {
                throw Chain.failed("channel videos", [(b.name, error)])
            }
        }
        return try await Chain.firstSuccess("channel videos", channelBackends, timeout: timeout) { try await $0.channelVideos(channelId, page: nil) }.0
    }

    /// A pasted youtube / youtu.be / music.youtube / shorts link. nil if not a recognised link.
    func resolveLink(_ text: String) async throws -> SearchItem? {
        let t = text.trimmed()
        guard let parsed = YouTubeLinks.parse(t) else { return nil }
        let isRawToken = !t.contains("/") && !t.contains(".")
        do {
            switch parsed {
            case .video(let id): return .video(try await videoInfo(id))
            case .channel(let ref):
                let d = try await Chain.firstSuccess("channel", channelBackends, timeout: timeout) { try await $0.channel(ref) }.0
                return .channel(d.channel)
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            if isRawToken { return nil } // a bare 11-char word might just be a search query
            throw error
        }
    }

    /// Metadata for a single video (via stream resolution, which also warms the stream cache).
    func videoInfo(_ id: String) async throws -> VideoItem {
        let s = try await resolver.resolve(id)
        return VideoItem(id: id, title: s.title ?? id, channelName: s.channelName ?? "", channelId: s.channelId,
                         durationSec: s.durationSec, thumbnailUrl: s.thumbnailUrl ?? (YouTubeLinks.isVideoId(id) ? YouTubeLinks.videoThumbnail(id) : nil), isLive: s.isLive)
    }

    /// Resolves several videos concurrently (a few at a time) so a shared playlist opens fast.
    func resolveVideos(_ ids: [String]) async -> [VideoItem] {
        await concurrentMap(ids, limit: 4) { id -> VideoItem? in
            if let link = SoundCloudID.url(id) {
                return try? await self.resolveMusicLink(link)?.items.first
            }
            return try? await self.videoInfo(id)
        }.compactMap { $0 }
    }

    /// Keeps public SoundCloud tracks and matches the remaining songs on YouTube. nil if [text] holds no such link.
    func resolveMusicLink(_ text: String, onProgress: @escaping @Sendable (Int, Int) -> Void = { _, _ in }) async throws -> MusicLinkMatches? {
        guard let (service, link) = MusicLinks.findWithService(text),
              let source = musicSources.first(where: { $0.service == service }) else { return nil }
        let entity = try await source.fetch(link)
        let songs = entity.tracks
        if songs.isEmpty { throw AppError("That \(service.label) \(entity.kind.noun) has no songs Listen can look up.") }
        onProgress(0, songs.count)
        let counter = Counter()
        let failures = FailureList()
        let matched = await concurrentMap(songs, limit: 4) { song -> VideoItem? in
            let r: VideoItem?
            if let direct = song.direct, (try? await self.resolver.resolve(direct.id)) != nil { r = direct }
            else if Task.isCancelled { return nil }
            else { r = await self.matchSong(song, failures: failures) }
            onProgress(counter.increment(), songs.count)
            return r
        }
        var seen = Set<String>()
        let items = matched.compactMap { $0 }.filter { seen.insert($0.id).inserted }
        if items.isEmpty {
            if failures.count >= songs.count { throw Chain.failed("\(service.label) match", Array(failures.all.prefix(4))) }
            let what = entity.kind == .track ? "\u{201C}\(songs[0].title)\u{201D}" : "any of these songs"
            throw AppError("Couldn't find \(what) on YouTube.")
        }
        let name: String
        if entity.kind != .artist { name = entity.name } else if service == .soundcloud { name = "\(entity.name) \u{00B7} Latest tracks" } else { name = "\(entity.name) \u{00B7} Top tracks" }
        return MusicLinkMatches(service: service, kind: entity.kind, name: name, items: items, total: songs.count)
    }

    private func matchSong(_ song: MusicTrack, failures: FailureList) async -> VideoItem? {
        let cached = lock.locked { trackMatches[song] }
        if let c = cached { return c }
        let query = TrackMatcher.query(song)
        var lookedUp = false
        var songs: [VideoItem] = []
        if let r = try? await withTimeout(20, { try await self.innerTube.musicSongs(query) }) { songs = r; lookedUp = true }
        var best = TrackMatcher.best(song, songs)
        if best == nil {
            var videos: [VideoItem] = []
            do {
                let page = try await Chain.firstSuccess("search", searchBackends, timeout: timeout) { try await $0.search(query, filter: .videos, page: nil) }.0
                videos = page.items.compactMap { if case .video(let v) = $0 { return v } else { return nil } }
                lookedUp = true
            } catch {
                if !lookedUp { failures.add(("search", error)) }
            }
            best = TrackMatcher.best(song, songs + videos)
        }
        if let b = best { lock.locked { trackMatches[song] = b } }
        return best
    }

    private func toRef(_ s: String) -> ChannelRef? {
        let t = s.trimmed()
        if YouTubeLinks.isChannelId(t) { return .id(t) }
        if case .channel(let ref)? = YouTubeLinks.parse(t) { return ref }
        return nil
    }
}

extension NSLock {
    /// Runs [body] holding the lock. Synchronous, so it is safe to call from async code.
    func locked<T>(_ body: () throws -> T) rethrows -> T {
        lock(); defer { unlock() }
        return try body()
    }
}

final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    func increment() -> Int { lock.locked { value += 1; return value } }
}

final class FailureList: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [(String, Error)] = []
    func add(_ f: (String, Error)) { lock.locked { items.append(f) } }
    var count: Int { lock.locked { items.count } }
    var all: [(String, Error)] { lock.locked { items } }
}

/// Maps [items] concurrently, at most [limit] at a time, keeping order.
func concurrentMap<T, R>(_ items: [T], limit: Int, _ transform: @escaping (T) async -> R) async -> [R] {
    var results = [R?](repeating: nil, count: items.count)
    await withTaskGroup(of: (Int, R).self) { group in
        var next = 0
        func addNext() {
            guard next < items.count else { return }
            let i = next
            let item = items[i]
            group.addTask { (i, await transform(item)) }
            next += 1
        }
        for _ in 0..<min(limit, items.count) { addNext() }
        while let (i, r) = await group.next() {
            results[i] = r
            addNext()
        }
    }
    return results.map { $0! }
}
