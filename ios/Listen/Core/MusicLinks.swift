import Foundation

/// One song as another music service lists it: what Listen looks for on YouTube, unless it has a [direct] item
/// (a [SoundCloudID] track) that SoundCloud streams for free.
struct MusicTrack: Hashable {
    var title: String
    var artists: [String]
    var durationMs: Int64
    /// The song as SoundCloud plays it. nil for other services, and for SoundCloud tracks that are private, Go+ only,
    /// region-blocked or copy-protected: those are looked for on YouTube.
    var direct: VideoItem? = nil
}

/// What a music link points to: one song, or the songs of an album, playlist or artist.
struct MusicEntity {
    var kind: MusicLinkKind
    var name: String
    var tracks: [MusicTrack]
}

/// A music service whose links Listen opens. It only reads the link's song list. SoundCloud's tracks then play from
/// SoundCloud ([SoundCloudBackend]); the rest are found, streamed and downloaded from YouTube ([TrackMatcher]).
/// Nothing is ever searched on these services.
protocol MusicLinkSource {
    var service: MusicService { get }
    func fetch(_ link: String) async throws -> MusicEntity
}

/// Spotify, SoundCloud and Pandora links: whichever comes first in a piece of text.
enum MusicLinks {
    static func findWithService(_ text: String?) -> (MusicService, String)? {
        guard let text = text, !text.trimmed().isEmpty else { return nil }
        let found: [(MusicService, String)] = [
            SpotifyLinks.find(text).map { (MusicService.spotify, $0) },
            SoundCloudLinks.find(text).map { (MusicService.soundcloud, $0) },
            PandoraLinks.find(text).map { (MusicService.pandora, $0) },
        ].compactMap { $0 }
        return found.min { a, b in position(of: a.1, in: text) < position(of: b.1, in: text) }
    }

    static func find(_ text: String?) -> String? { findWithService(text)?.1 }

    private static func position(of s: String, in text: String) -> Int {
        guard let r = text.range(of: s) else { return Int.max }
        return text.distance(from: text.startIndex, to: r.lowerBound)
    }

    static func trimLink(_ s: String) -> String { s.trimTrailing(".,)]!?") }
}

/// Follows a short link's redirects and returns the address it lands on, plus the page body.
func expandShortLink(_ url: String) async throws -> (String, String) {
    let r = try await Http.send(try Http.request(url))
    return (r.url?.absoluteString ?? url, r.text)
}

// MARK: - Spotify

enum SpotifyLinks {
    struct Ref: Equatable {
        var kind: MusicLinkKind
        var id: String
        var embedUrl: String { "https://open.spotify.com/embed/\(kind.rawValue)/\(id)" }
    }

    private static let kinds = "track|album|playlist|artist"
    private static let openUrl = Rx(#"(?i)\b(?:https?://)?(?:open|play)\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-z]{2,4})?/)?(?:embed/)?(?:user/[^/\s]+/)?("# + kinds + #")/([A-Za-z0-9]{22})(?![A-Za-z0-9])[^\s<>"']*"#)
    private static let uri = Rx(#"(?i)\bspotify:("# + kinds + #"):([A-Za-z0-9]{22})(?![A-Za-z0-9])"#)
    private static let shortUrl = Rx(#"(?i)\b(?:https?://)?spotify\.link/[A-Za-z0-9]+"#)

    static func parse(_ text: String) -> Ref? {
        guard let m = openUrl.first(text) ?? uri.first(text),
              let kind = MusicLinkKind(rawValue: m.group(1).lowercased()) else { return nil }
        return Ref(kind: kind, id: m.group(2))
    }

    static func shortLink(_ text: String) -> String? {
        shortUrl.first(text).map { $0.value.lowercased().hasPrefix("http") ? $0.value : "https://" + $0.value }
    }

    static func find(_ text: String?) -> String? {
        guard let text = text else { return nil }
        return [openUrl, uri, shortUrl].compactMap { $0.first(text) }.min { $0.start < $1.start }.map { MusicLinks.trimLink($0.value) }
    }
}

/// Reads song lists from Spotify's public embed pages.
struct SpotifyClient: MusicLinkSource {
    let service = MusicService.spotify

    func fetch(_ link: String) async throws -> MusicEntity {
        var ref = SpotifyLinks.parse(link)
        if ref == nil, let short = SpotifyLinks.shortLink(link) {
            let (landed, body) = try await expandShortLink(short)
            ref = SpotifyLinks.parse(landed) ?? SpotifyLinks.parse(body)
            if ref == nil { throw AppError("That Spotify link doesn't lead to a song, album, playlist or artist.") }
        }
        guard let r = ref else { throw AppError("That doesn't look like a Spotify link.") }
        let resp = try await Http.send(try Http.request(r.embedUrl, headers: ["Accept": "text/html"]))
        if resp.status == 404 { throw AppError("Spotify couldn't find that link. It may be private or removed.") }
        guard (200..<300).contains(resp.status) else { throw HttpError.status(resp.status, r.embedUrl) }
        guard let entity = SpotifyClient.parseEmbed(resp.text) else {
            throw AppError("Spotify didn't share that \(r.kind.noun). It may be private or removed.")
        }
        return entity
    }

    private static let nextData = Rx(#"<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>"#, [.dotMatchesLineSeparators])
    private static let artistSeparator = Rx("\\s*,[\\s\u{00A0}]*")

    static func parseEmbed(_ html: String) -> MusicEntity? {
        guard let json = nextData.first(html)?.group(1), let root = JSON.parse(json) else { return nil }
        let entity = root.at("props", "pageProps", "state", "data", "entity")
        guard entity.object != nil,
              let kind = MusicLinkKind(rawValue: (entity["type"].string ?? "").lowercased()),
              let name = entity["name"].string ?? entity["title"].string else { return nil }
        let tracks: [MusicTrack]
        if kind == .track {
            let artists = (entity["artists"].array ?? []).compactMap { $0["name"].string }
            tracks = [MusicTrack(title: name, artists: artists, durationMs: entity["duration"].int64 ?? -1)]
        } else {
            tracks = (entity["trackList"].array ?? []).compactMap { o in
                if let type = o["entityType"].string, type != "track" { return nil }
                guard let title = o["title"].string else { return nil }
                let artists = artistSeparator.split(o["subtitle"].string ?? "").map { $0.trimmed() }.filter { !$0.isEmpty }
                return MusicTrack(title: title, artists: artists, durationMs: o["duration"].int64 ?? -1)
            }
        }
        return MusicEntity(kind: kind, name: name, tracks: tracks)
    }
}

// MARK: - SoundCloud

enum SoundCloudLinks {
    struct Ref: Equatable {
        var kind: MusicLinkKind
        var url: String
    }

    private static let page = Rx(#"(?i)(?<![\w.-])(?:https?://)?(?:www\.|m\.)?soundcloud\.com/([a-z0-9_-]+)(?:/([a-z0-9_-]+)(?:/([a-z0-9_-]+))?)?/?(?:[?#][^\s<>"']*)?(?=$|[\s<>"'),.!?\]])"#)
    private static let short = Rx(#"(?i)\b(?:https?://)?(?:on\.soundcloud\.com|soundcloud\.app\.goo\.gl)/[A-Za-z0-9]+"#)

    private static let reserved: Set<String> = [
        "discover", "search", "stream", "you", "upload", "charts", "settings", "messages", "notifications", "pages",
        "terms-of-use", "imprint", "jobs", "signin", "signup", "logout", "pro", "creators", "mobile", "tags", "people",
        "popular", "feed", "artist-pro", "go", "connect", "embed", "player",
    ]
    private static let artistTabs: Set<String> = ["tracks", "popular-tracks"]
    private static let notTracks: Set<String> = ["sets", "albums", "reposts", "likes", "followers", "following", "comments", "spotlight"]

    static func parse(_ text: String) -> Ref? {
        for m in page.all(text) {
            if let ref = ref(for: m) { return ref }
        }
        return nil
    }

    private static func ref(for m: Rx.Match) -> Ref? {
        let user = m.group(1), second = m.group(2), third = m.group(3)
        if reserved.contains(user.lowercased()) { return nil }
        let base = "https://soundcloud.com/\(user)"
        if second.isEmpty { return Ref(kind: .artist, url: base) }
        if artistTabs.contains(second.lowercased()) && third.isEmpty { return Ref(kind: .artist, url: base) }
        if second.lowercased() == "sets" && !third.isEmpty { return Ref(kind: .playlist, url: "\(base)/sets/\(third)") }
        if third.isEmpty && !notTracks.contains(second.lowercased()) { return Ref(kind: .track, url: "\(base)/\(second)") }
        return nil
    }

    /// Where each full track link in [text] starts (UTF-16 offset), with the track's [SoundCloudID].
    static func tracks(_ text: String) -> [(Int, String)] {
        page.all(text).compactMap { m in trackId(m.value).map { (m.start, $0) } }
    }

    /// The [SoundCloudID] of the track page [url] leads to; nil for anything else, private links included.
    static func trackId(_ url: String?) -> String? {
        guard let url = url, let ref = parse(url), ref.kind == .track else { return nil }
        let parts = ref.url.dropFirst("https://soundcloud.com/".count).split(separator: "/", maxSplits: 1).map(String.init)
        guard parts.count == 2 else { return nil }
        return SoundCloudID.of(parts[0], parts[1])
    }

    static func shortLink(_ text: String) -> String? {
        short.first(text).map { $0.value.lowercased().hasPrefix("http") ? $0.value : "https://" + $0.value }
    }

    static func find(_ text: String?) -> String? {
        guard let text = text else { return nil }
        let p = page.all(text).first { ref(for: $0) != nil }
        let s = short.first(text)
        return [p, s].compactMap { $0 }.min { $0.start < $1.start }.map { MusicLinks.trimLink($0.value) }
    }

    private static let separator = Rx("\\s+[-\u{2013}\u{2014}]\\s+")
    private static let versionWords = Rx(#"(?i)\b(?:remix|mix|edit|version|bootleg|flip|rework|vip|remaster(?:ed)?|live|acoustic|instrumental|demo)\b"#)
    private static let uploaderSuffix = Rx(#"(?i)\s*\((?:official|music)\)\s*$|\s+official\s*$"#)

    /// A SoundCloud upload as a song to look for ("Artist - Title" uploads are split).
    static func track(title: String, uploader: String, durationSec: Int64) -> MusicTrack {
        let ms: Int64 = durationSec > 0 ? durationSec * 1000 : -1
        let cleanUploader = uploaderSuffix.replace(uploader).trimmed()
        let parts = splitOnce(title)
        if let (left, right) = parts, !left.trimmed().isEmpty, !right.trimmed().isEmpty {
            let l = left.trimmed(), r = right.trimmed()
            if TrackMatcher.tokens(l) == TrackMatcher.tokens(cleanUploader) {
                return MusicTrack(title: r, artists: [cleanUploader], durationMs: ms)
            }
            if versionWords.matches(r) {
                return MusicTrack(title: title.trimmed(), artists: uploader.trimmed().isEmpty ? [] : [uploader.trimmed()], durationMs: ms)
            }
            return MusicTrack(title: r, artists: [l], durationMs: ms)
        }
        return MusicTrack(title: title.trimmed(), artists: cleanUploader.isEmpty ? [] : [cleanUploader], durationMs: ms)
    }

    private static func splitOnce(_ s: String) -> (String, String)? {
        guard let m = separator.first(s) else { return nil }
        let ns = s as NSString
        return (ns.substring(to: m.range.location), ns.substring(from: m.range.location + m.range.length))
    }
}

/// Reads SoundCloud song lists through SoundCloud's public web API ([SoundCloudAPI]). Tracks anyone can play for
/// free come back with a [MusicTrack.direct] item that streams from SoundCloud ([SoundCloudBackend]); the rest are
/// looked for on YouTube. Listen never searches SoundCloud.
struct SoundCloudClient: MusicLinkSource {
    let service = MusicService.soundcloud
    private let soundCloud: SoundCloudAPI

    init(api: SoundCloudAPI = .shared) { soundCloud = api }

    static let listLimit = 100
    static let artistLimit = 20

    func fetch(_ link: String) async throws -> MusicEntity {
        var ref = SoundCloudLinks.parse(link)
        if ref == nil, let short = SoundCloudLinks.shortLink(link) {
            ref = SoundCloudLinks.parse(try await expandShortLink(short).0)
        }
        guard let r = ref else { throw AppError("That SoundCloud link doesn't lead to a track, set or artist.") }
        let resolved = try await api("/resolve?url=\(Http.encode(r.url))", kind: r.kind)
        switch r.kind {
        case .track:
            let title = resolved["title"].string ?? ""
            return MusicEntity(kind: .track, name: title, tracks: [trackOf(resolved)])
        case .artist:
            guard let userId = resolved["id"].int64 else { throw AppError("SoundCloud didn't share that artist.") }
            let name = resolved["username"].string ?? ""
            let list = try await api("/users/\(userId)/tracks?limit=\(Self.artistLimit)&linked_partitioning=1", kind: .artist)
            let tracks = (list["collection"].array ?? []).map(trackOf)
            if tracks.isEmpty { throw AppError("\(name) has no tracks on SoundCloud.") }
            return MusicEntity(kind: .artist, name: name, tracks: tracks)
        default:
            let name = resolved["title"].string ?? ""
            let all = Array((resolved["tracks"].array ?? []).prefix(Self.listLimit))
            // Sets list only their first few tracks in full; the rest are ids to fetch.
            var full: [Int64: JSON] = [:]
            var missing: [Int64] = []
            for t in all {
                guard let id = t["id"].int64 else { continue }
                if t["title"].string != nil { full[id] = t } else { missing.append(id) }
            }
            var i = 0
            while i < missing.count {
                let chunk = missing[i..<min(i + 50, missing.count)]
                let ids = chunk.map(String.init).joined(separator: ",")
                if let arr = try? await api("/tracks?ids=\(ids)", kind: .playlist).array {
                    for t in arr { if let id = t["id"].int64 { full[id] = t } }
                }
                i += 50
            }
            let ordered = all.compactMap { $0["id"].int64 }.compactMap { full[$0] }
            return MusicEntity(kind: r.kind, name: name, tracks: ordered.map(trackOf))
        }
    }

    private func trackOf(_ t: JSON) -> MusicTrack {
        let uploader = t.at("publisher_metadata", "artist").string ?? t.at("user", "username").string ?? ""
        let ms = t["full_duration"].int64 ?? t["duration"].int64 ?? -1
        var song = SoundCloudLinks.track(title: t["title"].string ?? "", uploader: uploader, durationSec: ms > 0 ? ms / 1000 : -1)
        song.direct = SoundCloudBackend.directItem(t)
        return song
    }

    private func api(_ path: String, kind: MusicLinkKind) async throws -> JSON {
        try await soundCloud.json(path, notFound: "SoundCloud didn't share that \(kind.noun). It may be private or removed.")
    }
}

// MARK: - Pandora

enum PandoraLinks {
    struct Ref: Equatable {
        var kind: MusicLinkKind
        var url: String
    }

    private static let catalog = Rx(#"(?i)(?<![\w.-])(?:https?://)?(?:www\.)?pandora\.com/artist/(?:[a-z0-9%_.~-]+/){1,3}((?-i:TR|AL|AR))([A-Za-z0-9]{6,})(?![A-Za-z0-9/])[^\s<>"']*"#)
    private static let playlist = Rx(#"(?i)(?<![\w.-])(?:https?://)?(?:www\.)?pandora\.com/playlist/(PL:\d+:\d+)(?![\d:])[^\s<>"']*"#)
    private static let short = Rx(#"(?i)\b(?:https?://)?pandora\.app\.link/[A-Za-z0-9]+"#)

    static func parse(_ text: String) -> Ref? {
        let c = catalog.first(text), p = playlist.first(text)
        guard let m = [c, p].compactMap({ $0 }).min(by: { $0.start < $1.start }) else { return nil }
        let path = m.value.substringAfter("pandora.com").substringBefore("?").substringBefore("#")
        let url = MusicLinks.trimLink("https://www.pandora.com" + path)
        if let p = p, m.start == p.start { return Ref(kind: .playlist, url: url) }
        switch m.group(1).uppercased() {
        case "TR": return Ref(kind: .track, url: url)
        case "AL": return Ref(kind: .album, url: url)
        default: return Ref(kind: .artist, url: url)
        }
    }

    static func shortLink(_ text: String) -> String? {
        short.first(text).map { $0.value.lowercased().hasPrefix("http") ? $0.value : "https://" + $0.value }
    }

    static func find(_ text: String?) -> String? {
        guard let text = text else { return nil }
        return [catalog, playlist, short].compactMap { $0.first(text) }.min { $0.start < $1.start }.map { MusicLinks.trimLink($0.value) }
    }
}

/// Reads song lists from Pandora's public web pages (`window._store`). Pandora only serves listeners in the US.
struct PandoraClient: MusicLinkSource {
    let service = MusicService.pandora

    func fetch(_ link: String) async throws -> MusicEntity {
        var ref = PandoraLinks.parse(link)
        if ref == nil, let s = PandoraLinks.shortLink(link) {
            let (landed, body) = try await expandShortLink(s)
            ref = PandoraLinks.parse(landed) ?? PandoraLinks.parse(body)
        }
        guard let r = ref else { throw AppError("That Pandora link doesn't lead to a song, album, artist or playlist.") }
        let resp = try await Http.send(try Http.request(r.url, headers: ["Accept": "text/html"]))
        if resp.status == 404 { throw AppError("Pandora couldn't find that link. It may be private or removed.") }
        guard (200..<300).contains(resp.status) else { throw HttpError.status(resp.status, r.url) }
        guard let e = PandoraClient.parsePage(resp.text, kind: r.kind) else {
            throw AppError("Pandora didn't share that \(r.kind.noun). It may be private or removed, or Pandora isn't available where you are.")
        }
        return e
    }

    private static let store = Rx(#"window\._store\s*=\s*"#)

    static func parsePage(_ html: String, kind: MusicLinkKind) -> MusicEntity? {
        guard let m = store.first(html) else { return nil }
        let ns = html as NSString
        let from = m.range.location + m.range.length
        guard let json = jsonObjectAt(ns.substring(from: from)), let st = JSON.parse(json) else { return nil }

        func annotations(_ extra: JSON) -> [String: JSON] {
            var out: [String: JSON] = [:]
            for (k, v) in st.at("v4/catalog/annotateObjects", 0).object ?? [:] { out[k] = JSON(v) }
            for (k, v) in extra.object ?? [:] { out[k] = JSON(v) }
            return out
        }
        func track(_ o: JSON?) -> MusicTrack? {
            guard let o = o, o.object != nil, (o["type"].string ?? "TR") == "TR", let title = o["name"].string else { return nil }
            let ms = o["durationMillis"].int64 ?? o["duration"].int64.map { $0 * 1000 } ?? -1
            return MusicTrack(title: title, artists: [o["artistName"].string].compactMap { $0 }, durationMs: ms)
        }

        if kind == .playlist {
            let list = st.at("v7/playlists/getTracks", 0)
            guard list.object != nil, let name = list["name"].string else { return nil }
            let notes = annotations(list["annotations"])
            let ids = (list["tracks"].array ?? []).compactMap { $0["trackPandoraId"].string ?? $0["pandoraId"].string }
            return MusicEntity(kind: kind, name: name, tracks: ids.compactMap { track(notes[$0]) })
        }
        let details = st.at("v4/catalog/getDetails", 0)
        guard details.object != nil else { return nil }
        let notes = annotations(details["annotations"])
        switch kind {
        case .track:
            guard let id = details.at("trackDetails", "pandoraId").string, let song = notes[id], let name = song["name"].string else { return nil }
            return MusicEntity(kind: kind, name: name, tracks: [track(song)].compactMap { $0 })
        case .album:
            guard let id = details.at("albumDetails", "pandoraId").string, let album = notes[id], let name = album["name"].string else { return nil }
            let ids = (album["tracks"].array ?? []).compactMap { $0.string }
            return MusicEntity(kind: kind, name: name, tracks: ids.compactMap { track(notes[$0]) })
        case .artist:
            let artist = details["artistDetails"]
            guard let id = artist["pandoraId"].string, let name = notes[id]?["name"].string else { return nil }
            let ids = (artist["topTracks"].array ?? []).compactMap { $0.string }
            return MusicEntity(kind: kind, name: name, tracks: ids.compactMap { track(notes[$0]) })
        case .playlist:
            return nil
        }
    }

    /// The JSON object at the start of [s] (braces balanced, strings skipped), or nil.
    static func jsonObjectAt(_ s: String) -> String? {
        let u = Array(s.utf8)
        guard let first = u.first, first == UInt8(ascii: "{") else { return nil }
        var depth = 0
        var inString = false
        var i = 0
        while i < u.count {
            let c = u[i]
            if inString {
                if c == UInt8(ascii: "\\") { i += 1 } else if c == UInt8(ascii: "\"") { inString = false }
            } else {
                switch c {
                case UInt8(ascii: "\""): inString = true
                case UInt8(ascii: "{"), UInt8(ascii: "["): depth += 1
                case UInt8(ascii: "}"), UInt8(ascii: "]"):
                    depth -= 1
                    if depth == 0 { return String(decoding: u[0...i], as: UTF8.self) }
                default: break
                }
            }
            i += 1
        }
        return nil
    }
}
