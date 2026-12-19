import Foundation

enum ChannelRef: Hashable {
    case id(String)        // UC…
    case handle(String)    // without "@"
    case custom(String)    // /c/name
    case user(String)      // /user/name

    var url: String {
        switch self {
        case .id(let id): return "https://www.youtube.com/channel/\(id)"
        case .handle(let h): return "https://www.youtube.com/@\(h)"
        case .custom(let n): return "https://www.youtube.com/c/\(n)"
        case .user(let n): return "https://www.youtube.com/user/\(n)"
        }
    }
}

/// Parses pasted YouTube links (and raw ids) without any network access.
enum YouTubeLinks {
    enum Parsed: Equatable {
        case video(String)
        case channel(ChannelRef)
    }

    /// Several videos shared together, in order. [name] is only known for a shared playlist.
    struct Collection: Equatable {
        var name: String?
        var ids: [String]
    }

    static let watchVideosMax = 50

    private static let idRx = Rx(#"\A[A-Za-z0-9_-]{11}\z"#)
    private static let channelIdRx = Rx(#"\AUC[A-Za-z0-9_-]{22}\z"#)
    private static let urlInText = Rx(#"(?i)\b((?:https?://)?(?:[a-z0-9-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)/[^\s<>"']*)"#)
    private static let ytHosts: Set<String> = ["youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com", "www.youtube-nocookie.com", "gaming.youtube.com"]
    private static let legacyName = Rx("^[A-Za-z0-9._-]{3,100}$")
    private static let reserved: Set<String> = ["results", "feed", "playlist", "account", "premium", "about", "redirect", "t", "hashtag", "gaming", "music", "kids", "signin", "logout", "upload", "post", "attribution_link"]

    static func isVideoId(_ s: String) -> Bool { idRx.matches(s) }
    static func isChannelId(_ s: String) -> Bool { channelIdRx.matches(s) }

    /// Returns nil when [text] is not a recognisable YouTube link / id.
    static func parse(_ text: String) -> Parsed? {
        let t = text.trimmed()
        if t.isEmpty { return nil }
        if isChannelId(t) { return .channel(.id(t)) }
        if isVideoId(t) { return .video(t) }
        if t.hasPrefix("@") && !t.contains(" ") && (4...101).contains(t.count) { return .channel(.handle(String(t.dropFirst()))) }
        guard let raw = urlInText.first(t)?.value.trimTrailing(".,)]!?") else { return nil }
        let url = raw.lowercased().hasPrefix("http") ? raw : "https://" + raw
        return parseUrl(url)
    }

    private static func components(_ url: String) -> URLComponents? {
        URLComponents(string: url.replacingOccurrences(of: " ", with: "%20"))
    }

    private static func parseUrl(_ url: String) -> Parsed? {
        guard let c = components(url), let host = c.host?.lowercased() else { return nil }
        let segs = c.path.split(separator: "/").map(String.init).filter { !$0.isEmpty }
        let query = queryMap(c)

        if host == "youtu.be" || host == "www.youtu.be" {
            guard let first = segs.first else { return nil }
            let id = String(first.prefix(11))
            return isVideoId(id) ? .video(id) : nil
        }
        if !ytHosts.contains(host) && !host.hasSuffix(".youtube.com") { return nil }

        if let v = query["v"], isVideoId(v) { return .video(v) }
        guard let first = segs.first else { return nil }
        let second = segs.count > 1 ? segs[1] : nil
        switch first.lowercased() {
        case "watch", "watch_videos": return nil
        case "shorts", "live", "embed", "v", "e":
            guard let s = second else { return nil }
            let id = String(s.prefix(11))
            return isVideoId(id) ? .video(id) : nil
        case "channel":
            guard let s = second, isChannelId(s) else { return nil }
            return .channel(.id(s))
        case "c": return second.map { .channel(.custom($0)) }
        case "user": return second.map { .channel(.user($0)) }
        case "browse":
            guard let s = second, isChannelId(s) else { return nil }
            return .channel(.id(s))
        default: break
        }
        if first.hasPrefix("@") && first.count > 1 { return .channel(.handle(String(first.dropFirst()))) }
        if segs.count <= 2 && !reserved.contains(first.lowercased()) && legacyName.matches(first) {
            return .channel(.custom(first))
        }
        return nil
    }

    private static func queryMap(_ c: URLComponents) -> [String: String] {
        var out: [String: String] = [:]
        for item in c.queryItems ?? [] where out[item.name] == nil { out[item.name] = item.value ?? "" }
        return out
    }

    static func watchVideosUrl(_ ids: [String]) -> String { "https://www.youtube.com/watch_videos?video_ids=" + ids.joined(separator: ",") }
    static func shortVideoUrl(_ id: String) -> String { "https://youtu.be/\(id)" }

    /// Keep mixed playlists in order without exposing private songs or truncating at 50.
    static func playlistURLs(_ ids: [String]) -> [String] {
        var urls: [String] = [], run: [String] = []
        var seen = Set<String>()
        func flush() {
            guard !run.isEmpty else { return }
            urls.append(watchVideosUrl(run))
            run.removeAll(keepingCapacity: true)
        }
        for id in ids where seen.insert(id).inserted {
            if isVideoId(id) {
                run.append(id)
                if run.count == watchVideosMax { flush() }
            } else if let link = SoundCloudID.url(id) {
                flush()
                urls.append(link)
            }
        }
        flush()
        return urls
    }

    /// A shared playlist, or multiple YouTube and SoundCloud links sent together.
    static func collection(_ text: String) -> Collection? {
        var ids: [String] = []
        var seen = Set<String>()
        var watchVideos = false
        let youtube = urlInText.all(text).map { ($0.start, $0.value) }
        let links = (youtube + SoundCloudLinks.tracks(text)).sorted { $0.0 < $1.0 }
        for (_, link) in links {
            if SoundCloudID.isTrack(link) {
                if seen.insert(link).inserted { ids.append(link) }
                continue
            }
            let raw = link.trimTrailing(".,)]!?")
            let url = raw.lowercased().hasPrefix("http") ? raw : "https://" + raw
            if let listed = watchVideosIds(url) {
                watchVideos = true
                for id in listed where seen.insert(id).inserted { ids.append(id) }
            } else if case .video(let id)? = parseUrl(url), seen.insert(id).inserted {
                ids.append(id)
            }
        }
        let lines = text.split(separator: "\n").map { $0.trimmed() }.filter { !$0.isEmpty }
        let named = lines.count > 1 && Rx(#"(?i)^\d+ tracks?$"#).matches(lines[1])
        guard !ids.isEmpty, watchVideos || named || ids.count > 1 else { return nil }
        var name: String?
        if watchVideos || named, let first = lines.first, urlInText.first(first) == nil, SoundCloudLinks.find(first) == nil {
            name = String(first.prefix(120))
        }
        return Collection(name: name, ids: ids)
    }

    private static func watchVideosIds(_ url: String) -> [String]? {
        guard let c = components(url), let host = c.host?.lowercased() else { return nil }
        if !ytHosts.contains(host) && !host.hasSuffix(".youtube.com") { return nil }
        if c.path.trimmingCharacters(in: CharacterSet(charactersIn: "/")).lowercased() != "watch_videos" { return nil }
        return (queryMap(c)["video_ids"] ?? "").split(separator: ",").map { $0.trimmed() }.filter { isVideoId($0) }
    }

    static func videoThumbnail(_ id: String, quality: String = "hqdefault") -> String { "https://i.ytimg.com/vi/\(id)/\(quality).jpg" }
}

extension YouTubeLinks {
    static func playlistID(_ text: String) -> String? {
        guard let raw = urlInText.first(text)?.value.trimTrailing(".,)]!?"),
              let url = components(raw.hasPrefix("http") ? raw : "https://" + raw),
              url.path == "/playlist", let id = queryMap(url)["list"],
              id.range(of: "^[A-Za-z0-9_-]{10,128}$", options: .regularExpression) != nil else { return nil }
        return id
    }
}
