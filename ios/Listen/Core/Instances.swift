import Foundation

/// Health-ranked rotation over public API instances (Piped / Invidious), as on Android:
/// the user override first, recently failed instances cool down, the last one that worked is tried first,
/// and the live instance list is refreshed at most once a day.
final class InstancePool: @unchecked Sendable {
    private let kind: String
    private let builtIns: [String]
    private let liveListFetcher: (() async throws -> [String])?
    private let defaults = UserDefaults.standard
    private let lock = NSLock()

    private struct Health { var failures = 0; var cooldownUntil = Date.distantPast; var lastOk = Date.distantPast; var latency: Double = 1.5 }
    private var health: [String: Health] = [:]
    private var refreshing = false

    init(kind: String, builtIns: [String], liveListFetcher: (() async throws -> [String])?) {
        self.kind = kind
        self.builtIns = builtIns.map(InstancePool.normalize)
        self.liveListFetcher = liveListFetcher
    }

    private var keyLastOk: String { "instances_\(kind)_last_ok" }
    private var keyLive: String { "instances_\(kind)_live" }
    private var keyLiveAt: String { "instances_\(kind)_live_at" }

    func ordered(override: String?) -> [String] {
        maybeRefreshLiveList()
        lock.lock(); defer { lock.unlock() }
        let now = Date()
        let preferred = defaults.string(forKey: keyLastOk)
        var all: [String] = []
        for u in builtIns + (defaults.stringArray(forKey: keyLive) ?? []).map(InstancePool.normalize) where !all.contains(u) { all.append(u) }
        let ready = all.filter { (health[$0]?.cooldownUntil ?? .distantPast) <= now }
        let cool = all.filter { (health[$0]?.cooldownUntil ?? .distantPast) > now }
        let sorted = ready.sorted { a, b in
            let ha = health[a] ?? Health(), hb = health[b] ?? Health()
            if (a == preferred) != (b == preferred) { return a == preferred }
            if (ha.lastOk > .distantPast) != (hb.lastOk > .distantPast) { return ha.lastOk > .distantPast }
            if ha.failures != hb.failures { return ha.failures < hb.failures }
            if ha.latency != hb.latency { return ha.latency < hb.latency }
            return (builtIns.firstIndex(of: a) ?? Int.max) < (builtIns.firstIndex(of: b) ?? Int.max)
        }
        var result: [String] = []
        if let o = override?.trimmed(), !o.isEmpty { result.append(InstancePool.normalize(o)) }
        result += sorted
        result += cool.sorted { (health[$0]?.cooldownUntil ?? .distantPast) < (health[$1]?.cooldownUntil ?? .distantPast) }
        var seen = Set<String>()
        return result.filter { seen.insert($0).inserted }
    }

    func reportSuccess(_ url: String, latency: Double) {
        lock.lock(); defer { lock.unlock() }
        var h = health[url] ?? Health()
        h.failures = 0
        h.cooldownUntil = .distantPast
        h.lastOk = Date()
        h.latency = (h.latency + latency) / 2
        health[url] = h
        defaults.set(url, forKey: keyLastOk)
    }

    func reportFailure(_ url: String) {
        lock.lock(); defer { lock.unlock() }
        var h = health[url] ?? Health()
        h.failures += 1
        let cooldown = min(Double(5 * 60) * pow(2, Double(min(h.failures - 1, 4))), 3600)
        h.cooldownUntil = Date().addingTimeInterval(cooldown)
        health[url] = h
        if defaults.string(forKey: keyLastOk) == url { defaults.removeObject(forKey: keyLastOk) }
    }

    /// Runs [block] against instances in health order until one succeeds or [maxAttempts] have been tried.
    func withInstance<T>(override: String?, maxAttempts: Int = 4, perInstanceTimeout: Double = 9,
                         _ block: @escaping (String) async throws -> T) async throws -> (T, String) {
        var errors: [String] = []
        for base in ordered(override: override).prefix(maxAttempts) {
            try Task.checkCancellation()
            let start = Date()
            do {
                let r = try await withTimeout(perInstanceTimeout) { try await block(base) }
                reportSuccess(base, latency: Date().timeIntervalSince(start))
                return (r, base)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                reportFailure(base)
                errors.append("\(InstancePool.host(base)): \(ErrorText.short(error))")
            }
        }
        throw AppError(errors.isEmpty ? "no instances available" : errors.joined(separator: "; "))
    }

    private func maybeRefreshLiveList() {
        guard let fetcher = liveListFetcher else { return }
        lock.lock()
        let last = defaults.double(forKey: keyLiveAt)
        if Date().timeIntervalSince1970 - last < 24 * 3600 || refreshing { lock.unlock(); return }
        refreshing = true
        lock.unlock()
        Task.detached(priority: .utility) { [weak self] in
            guard let self = self else { return }
            do {
                let list = try await withTimeout(15) { try await fetcher() }.map(InstancePool.normalize)
                if !list.isEmpty {
                    self.defaults.set(Array(NSOrderedSet(array: list)) as? [String] ?? list, forKey: self.keyLive)
                    self.defaults.set(Date().timeIntervalSince1970, forKey: self.keyLiveAt)
                } else {
                    self.defaults.set(Date().timeIntervalSince1970 - 20 * 3600, forKey: self.keyLiveAt)
                }
            } catch {
                self.defaults.set(Date().timeIntervalSince1970 - 20 * 3600, forKey: self.keyLiveAt)
            }
            self.lock.locked { self.refreshing = false }
        }
    }

    static func normalize(_ url: String) -> String {
        var u = url.trimmed()
        while u.hasSuffix("/") { u.removeLast() }
        if !u.hasPrefix("http://") && !u.hasPrefix("https://") { u = "https://" + u }
        return u
    }

    static func host(_ url: String) -> String {
        url.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: "http://", with: "").substringBefore("/")
    }
}

/// Piped API. Streams are proxied, so URLs work from any IP.
final class PipedBackend: SearchBackend, ChannelBackend, StreamBackend, @unchecked Sendable {
    let name = "Piped"
    var overrideInstance: () -> String? = { nil }

    private let pool = InstancePool(kind: "piped", builtIns: [
        "https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de", "https://api.piped.private.coffee",
        "https://pipedapi.leptons.xyz", "https://pipedapi.nosebs.ru", "https://piped-api.privacy.com.de",
        "https://pipedapi.drgns.space", "https://pipedapi.reallyaweso.me", "https://api.piped.yt",
        "https://pipedapi.ducks.party", "https://pipedapi.r4fo.com", "https://pipedapi.darkness.services",
    ], liveListFetcher: {
        let arr = try await Http.getJson("https://piped-instances.kavin.rocks/").array ?? []
        return arr.filter { $0["up_to_date"].bool != false }.compactMap { $0["api_url"].string }
    })

    private func api<T>(_ path: String, _ map: @escaping (JSON) throws -> T) async throws -> T {
        try await pool.withInstance(override: overrideInstance()) { base in
            let j = try await Http.getJson(base + path)
            if let err = j["error"].string { throw AppError(j["message"].string?.split(separator: "\n").first.map(String.init) ?? err) }
            return try map(j)
        }.0
    }

    func search(_ query: String, filter: SearchFilter, page: PageToken?) async throws -> Page<SearchItem> {
        let f = filter == .all ? "all" : filter == .videos ? "videos" : "channels"
        let path = page.map { "/nextpage/search?nextpage=\(Http.encode($0.cursor))&q=\(Http.encode(query))&filter=\(f)" }
            ?? "/search?q=\(Http.encode(query))&filter=\(f)"
        return try await api(path) { j in
            guard let arr = j["items"].array else { throw AppError("Malformed search response") }
            let items: [SearchItem] = arr.compactMap { o in
                switch o["type"].string {
                case "stream": return self.video(o).map { .video($0) }
                case "channel": return self.channelItem(o).map { .channel($0) }
                default: return nil
                }
            }
            return Page(items: items, next: j["nextpage"].string.map { PageToken(backend: self.name, cursor: $0) })
        }
    }

    func suggestions(_ query: String) async throws -> [String] {
        try await api("/suggestions?query=\(Http.encode(query))") { j in (j.array ?? []).compactMap { $0.string } }
    }

    private func video(_ o: JSON, fallbackChannel: String? = nil, fallbackChannelId: String? = nil) -> VideoItem? {
        guard let u = o["url"].string, case .video(let id)? = YouTubeLinks.parse("https://www.youtube.com" + u) else { return nil }
        let duration = o["duration"].int64 ?? -1
        let live = duration < 0 || o["isLive"].bool == true || o["livestream"].bool == true
        let cid = o["uploaderUrl"].string?.substringAfterLast("/")
        return VideoItem(id: id, title: o["title"].string ?? "", channelName: o["uploaderName"].string ?? fallbackChannel ?? "",
                         channelId: cid.flatMap { YouTubeLinks.isChannelId($0) ? $0 : nil } ?? fallbackChannelId,
                         durationSec: live ? -1 : duration, thumbnailUrl: YouTubeLinks.videoThumbnail(id),
                         viewCount: o["views"].int64 ?? -1, uploadedText: o["uploadedDate"].string, isLive: live)
    }

    private func channelItem(_ o: JSON) -> ChannelItem? {
        guard let id = o["url"].string?.substringAfterLast("/"), YouTubeLinks.isChannelId(id) else { return nil }
        return ChannelItem(id: id, name: o["name"].string ?? "", avatarUrl: o["thumbnail"].string,
                           subscriberCount: o["subscribers"].int64 ?? -1, description: o["description"].string, videoCount: o["videos"].int64 ?? -1)
    }

    func channel(_ ref: ChannelRef) async throws -> ChannelDetails {
        let path: String
        switch ref {
        case .id(let id): path = "/channel/\(id)"
        case .handle(let h): path = "/c/@\(Http.encode(h))"
        case .custom(let n): path = "/c/\(Http.encode(n))"
        case .user(let n): path = "/user/\(Http.encode(n))"
        }
        return try await api(path) { o in
            var fallbackId: String? = nil
            if case .id(let i) = ref { fallbackId = i }
            guard let id = o["id"].string ?? fallbackId else { throw AppError("Channel not found") }
            let ch = ChannelItem(id: id, name: o["name"].string ?? "", avatarUrl: o["avatarUrl"].string,
                                 subscriberCount: o["subscriberCount"].int64 ?? -1, description: o["description"].string)
            let videos = (o["relatedStreams"].array ?? []).compactMap { self.video($0, fallbackChannel: ch.name, fallbackChannelId: id) }
            return ChannelDetails(channel: ch, bannerUrl: o["bannerUrl"].string,
                                  videos: Page(items: videos, next: o["nextpage"].string.map { PageToken(backend: self.name, cursor: $0, extra: ch.name) }))
        }
    }

    func channelVideos(_ channelId: String, page: PageToken?) async throws -> Page<VideoItem> {
        guard let p = page else { return try await channel(.id(channelId)).videos }
        return try await api("/nextpage/channel/\(channelId)?nextpage=\(Http.encode(p.cursor))") { o in
            let videos = (o["relatedStreams"].array ?? []).compactMap { self.video($0, fallbackChannel: p.extra, fallbackChannelId: channelId) }
            return Page(items: videos, next: o["nextpage"].string.map { PageToken(backend: self.name, cursor: $0, extra: p.extra) })
        }
    }

    func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream {
        let ((best, o), base) = try await pool.withInstance(override: overrideInstance(), perInstanceTimeout: 12) { base -> (AudioCandidate, JSON) in
            let o = try await Http.getJson("\(base)/streams/\(videoId)")
            if let err = o["error"].string { throw AppError(o["message"].string?.split(separator: "\n").first.map(String.init) ?? err) }
            if o["livestream"].bool == true { throw AppError("Live streams can't be saved") }
            let candidates = (o["audioStreams"].array ?? [])
                .filter { $0["url"].string != nil && $0["videoOnly"].bool != true }
                .filter { s in s["audioTrackType"].string.map { $0.uppercased() == "ORIGINAL" } ?? true }
                .map { s -> AudioCandidate in
                    let mime = s["mimeType"].string ?? "audio/mp4"
                    let url = s["url"].string!
                    let br = s["bitrate"].int ?? (Int((s["quality"].string ?? "").filter(\.isNumber)).map { $0 * 1000 } ?? 0)
                    return AudioCandidate(url: url, mimeType: mime, ext: AudioPicker.ext(forMime: mime), bitrate: br,
                                          contentLength: s["contentLength"].int64.flatMap { $0 > 0 ? $0 : nil } ?? AudioPicker.clen(fromUrl: url))
                }
            guard let best = AudioPicker.pick(candidates, quality: quality) else { throw AppError("No audio streams found") }
            return (best, o)
        }
        return ResolvedStream(url: best.url, mimeType: best.mimeType, ext: best.ext, bitrate: best.bitrate, contentLength: best.contentLength,
                              headers: ["User-Agent": Http.browserUA], source: "Piped · \(InstancePool.host(base))", backend: name,
                              title: o["title"].string, channelName: o["uploader"].string,
                              channelId: o["uploaderUrl"].string?.substringAfterLast("/"),
                              durationSec: o["duration"].int64 ?? -1, thumbnailUrl: o["thumbnailUrl"].string)
    }
}

/// Invidious API. Stream URLs are requested with `local=true` so the instance proxies them.
final class InvidiousBackend: SearchBackend, ChannelBackend, StreamBackend, @unchecked Sendable {
    let name = "Invidious"

    private let pool = InstancePool(kind: "invidious", builtIns: [
        "https://inv.nadeko.net", "https://invidious.nerdvpn.de", "https://yewtu.be", "https://invidious.f5.si",
        "https://inv.tux.pizza", "https://invidious.privacyredirect.com", "https://iv.melmac.space",
        "https://invidious.protokolla.fi", "https://yt.artemislena.eu", "https://invidious.materialio.us",
    ], liveListFetcher: {
        let arr = try await Http.getJson("https://api.invidious.io/instances.json?sort_by=health").array ?? []
        return arr.compactMap { e in
            let info = e[1]
            return (info["api"].bool == true && info["type"].string == "https") ? info["uri"].string : nil
        }
    })

    private func api<T>(_ path: String, _ map: @escaping (JSON, String) throws -> T) async throws -> T {
        try await pool.withInstance(override: nil) { base in
            let j = try await Http.getJson(base + path)
            if let err = j["error"].string { throw AppError(String(err.split(separator: "\n").first ?? "").prefix(120).description) }
            return try map(j, base)
        }.0
    }

    private func unescape(_ s: String) -> String {
        s.replacingOccurrences(of: "&quot;", with: "\"").replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&amp;", with: "&")
    }

    func search(_ query: String, filter: SearchFilter, page: PageToken?) async throws -> Page<SearchItem> {
        let type = filter == .all ? "all" : filter == .videos ? "video" : "channel"
        let p = page.flatMap { Int($0.cursor) } ?? 1
        return try await api("/api/v1/search?q=\(Http.encode(query))&type=\(type)&page=\(p)") { j, base in
            guard let arr = j.array else { throw AppError("Malformed search response") }
            let items: [SearchItem] = arr.compactMap { o in
                switch o["type"].string {
                case "video": return self.video(o).map { .video($0) }
                case "channel": return self.channel(o, base: base).map { .channel($0) }
                default: return nil
                }
            }
            return Page(items: items, next: arr.isEmpty ? nil : PageToken(backend: self.name, cursor: String(p + 1)))
        }
    }

    func suggestions(_ query: String) async throws -> [String] {
        try await api("/api/v1/search/suggestions?q=\(Http.encode(query))") { j, _ in
            (j["suggestions"].array ?? []).compactMap { $0.string }.map(self.unescape)
        }
    }

    private func video(_ o: JSON, fallbackName: String? = nil, fallbackId: String? = nil) -> VideoItem? {
        guard let id = o["videoId"].string, YouTubeLinks.isVideoId(id) else { return nil }
        let live = o["liveNow"].bool == true
        return VideoItem(id: id, title: o["title"].string ?? "", channelName: o["author"].string ?? fallbackName ?? "",
                         channelId: o["authorId"].string ?? fallbackId, durationSec: live ? -1 : (o["lengthSeconds"].int64 ?? -1),
                         thumbnailUrl: YouTubeLinks.videoThumbnail(id), viewCount: o["viewCount"].int64 ?? -1,
                         uploadedText: o["publishedText"].string, isLive: live)
    }

    private func absolutize(_ url: String?, base: String) -> String? {
        guard let u = url else { return nil }
        if u.hasPrefix("//") { return "https:" + u }
        if u.hasPrefix("/") { return base + u }
        return u
    }

    private func bestThumb(_ arr: JSON, base: String) -> String? {
        absolutize((arr.array ?? []).max { ($0["width"].int ?? 0) < ($1["width"].int ?? 0) }?["url"].string, base: base)
    }

    private func channel(_ o: JSON, base: String) -> ChannelItem? {
        guard let id = o["authorId"].string else { return nil }
        return ChannelItem(id: id, name: o["author"].string ?? "", avatarUrl: bestThumb(o["authorThumbnails"], base: base),
                           subscriberCount: o["subCount"].int64 ?? -1, description: o["description"].string, videoCount: o["videoCount"].int64 ?? -1)
    }

    func channel(_ ref: ChannelRef) async throws -> ChannelDetails {
        let id: String
        if case .id(let i) = ref { id = i } else {
            id = try await api("/api/v1/resolveurl?url=\(Http.encode(ref.url))") { o, _ in
                guard let u = o["ucid"].string else { throw AppError("Channel not found") }
                return u
            }
        }
        var details = try await api("/api/v1/channels/\(id)") { o, base -> ChannelDetails in
            let ch = ChannelItem(id: o["authorId"].string ?? id, name: o["author"].string ?? "",
                                 avatarUrl: self.bestThumb(o["authorThumbnails"], base: base),
                                 subscriberCount: o["subCount"].int64 ?? -1, description: o["description"].string)
            let latest = (o["latestVideos"].array ?? []).compactMap { self.video($0, fallbackName: ch.name, fallbackId: ch.id) }
            return ChannelDetails(channel: ch, bannerUrl: self.bestThumb(o["authorBanners"], base: base), videos: Page(items: latest, next: nil))
        }
        if let videos = try? await videosPage(details.channel.id, continuation: nil, name: details.channel.name), !videos.items.isEmpty {
            details.videos = videos
        }
        return details
    }

    func channelVideos(_ channelId: String, page: PageToken?) async throws -> Page<VideoItem> {
        try await videosPage(channelId, continuation: page?.cursor, name: page?.extra)
    }

    private func videosPage(_ channelId: String, continuation: String?, name: String?) async throws -> Page<VideoItem> {
        let q = continuation.map { "?continuation=\(Http.encode($0))" } ?? ""
        return try await api("/api/v1/channels/\(channelId)/videos\(q)") { o, _ in
            guard let arr = o["videos"].array ?? o.array else { throw AppError("Malformed response") }
            let videos = arr.compactMap { self.video($0, fallbackName: name, fallbackId: channelId) }
            return Page(items: videos, next: o["continuation"].string.map { PageToken(backend: self.name, cursor: $0, extra: name) })
        }
    }

    func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream {
        let ((best, o), base) = try await pool.withInstance(override: nil, perInstanceTimeout: 12) { base -> (AudioCandidate, JSON) in
            let o = try await Http.getJson("\(base)/api/v1/videos/\(videoId)?local=true")
            if let err = o["error"].string { throw AppError(String(err.prefix(120))) }
            if o["liveNow"].bool == true { throw AppError("Live streams can't be saved") }
            let candidates = (o["adaptiveFormats"].array ?? [])
                .filter { ($0["type"].string ?? "").hasPrefix("audio/") && $0["url"].string != nil }
                .filter { $0.at("audioTrack", "audioIsDefault").bool != false }
                .compactMap { f -> AudioCandidate? in
                    let type = f["type"].string!
                    let mime = type.substringBefore(";").trimmed()
                    guard let url = self.absolutize(f["url"].string, base: base) else { return nil }
                    return AudioCandidate(url: url, mimeType: mime, ext: AudioPicker.ext(forMime: mime), bitrate: f["bitrate"].int ?? 0,
                                          contentLength: f["clen"].int64.flatMap { $0 > 0 ? $0 : nil } ?? AudioPicker.clen(fromUrl: url))
                }
            guard let best = AudioPicker.pick(candidates, quality: quality) else { throw AppError("No audio streams found") }
            return (best, o)
        }
        return ResolvedStream(url: best.url, mimeType: best.mimeType, ext: best.ext, bitrate: best.bitrate, contentLength: best.contentLength,
                              headers: ["User-Agent": Http.browserUA], source: "Invidious · \(InstancePool.host(base))", backend: name,
                              title: o["title"].string, channelName: o["author"].string, channelId: o["authorId"].string,
                              durationSec: o["lengthSeconds"].int64 ?? -1, thumbnailUrl: YouTubeLinks.videoThumbnail(videoId))
    }
}
