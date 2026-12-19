import Foundation

/// In-process YouTube access through YouTube's own internal API (InnerTube), the same API NewPipe uses on Android.
/// No server and no key. Streams come from YouTube's mobile app clients, whose audio URLs need no signature
/// deciphering; each is tried in turn.
final class InnerTube: SearchBackend, ChannelBackend, StreamBackend, @unchecked Sendable {
    let name = "YouTube"

    struct Client {
        var name: String
        var id: String
        var version: String
        var userAgent: String
        var extra: [String: Any]
        var host: String = "https://youtubei.googleapis.com"
    }

    static let web = Client(name: "WEB", id: "1", version: "2.20260805.01.00", userAgent: Http.browserUA, extra: [:], host: "https://www.youtube.com")
    static let webRemix = Client(name: "WEB_REMIX", id: "67", version: "1.20260804.16.00", userAgent: Http.browserUA, extra: [:], host: "https://music.youtube.com")

    /// Player clients, in the order they're tried.
    static let playerClients: [Client] = [
        Client(name: "IOS_PRODUCER", id: "92", version: "0.147.945",
               userAgent: "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
               extra: ["deviceMake": "Apple", "deviceModel": "iPhone16,2", "osName": "iPhone", "osVersion": "18.3.2.22D82"]),
        Client(name: "IOS", id: "5", version: "20.10.4",
               userAgent: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
               extra: ["deviceMake": "Apple", "deviceModel": "iPhone16,2", "osName": "iPhone", "osVersion": "18.3.2.22D82"]),
        Client(name: "ANDROID_VR", id: "28", version: "1.62.27",
               userAgent: "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
               extra: ["deviceMake": "Oculus", "deviceModel": "Quest 3", "androidSdkVersion": 32, "osName": "Android", "osVersion": "12L"]),
        Client(name: "VISIONOS", id: "101", version: "1.02",
               userAgent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
               extra: ["deviceMake": "Apple", "deviceModel": "RealityDevice17,1", "osName": "visionOS", "osVersion": "26.5.23O471"]),
    ]

    private var hl: String { String((Locale.preferredLanguages.first ?? "en").prefix(2)) }
    private var gl: String {
        #if canImport(ObjectiveC)
        if #available(iOS 16, macOS 13, *) { return Locale.current.region?.identifier ?? "US" }
        #endif
        return Locale.current.regionCode ?? "US"
    }

    private func context(_ c: Client) -> [String: Any] {
        var client: [String: Any] = ["clientName": c.name, "clientVersion": c.version, "hl": hl, "gl": gl]
        if !c.name.hasPrefix("WEB") { client["userAgent"] = c.userAgent }
        for (k, v) in c.extra { client[k] = v }
        return ["client": client]
    }

    private func call(_ c: Client, _ endpoint: String, _ body: [String: Any]) async throws -> JSON {
        var b = body
        b["context"] = context(c)
        var headers = ["User-Agent": c.userAgent, "X-YouTube-Client-Name": c.id, "X-YouTube-Client-Version": c.version]
        if c.name == "WEB_REMIX" { headers["Origin"] = "https://music.youtube.com"; headers["Referer"] = "https://music.youtube.com/" }
        if c.name == "WEB" { headers["Origin"] = "https://www.youtube.com"; headers["Referer"] = "https://www.youtube.com/" }
        return try await Http.postJson("\(c.host)/youtubei/v1/\(endpoint)?prettyPrint=false", body: b, headers: headers)
    }

    // MARK: search

    func search(_ query: String, filter: SearchFilter, page: PageToken?) async throws -> Page<SearchItem> {
        var body: [String: Any]
        if let p = page { body = ["continuation": p.cursor] } else {
            body = ["query": query]
            switch filter {
            case .all: break
            case .videos: body["params"] = "EgIQAQ=="
            case .channels: body["params"] = "EgIQAg=="
            }
        }
        let r = try await call(Self.web, "search", body)
        var items: [SearchItem] = []
        var seen = Set<String>()
        for (kind, node) in Self.body(r).findOrdered(["videoRenderer", "channelRenderer", "lockupViewModel"]) {
            let item: SearchItem?
            switch kind {
            case "videoRenderer": item = Self.video(fromRenderer: node).map { .video($0) }
            case "channelRenderer": item = Self.channel(fromRenderer: node).map { .channel($0) }
            default: item = Self.video(fromLockup: node, fallbackChannel: nil, fallbackChannelId: nil).map { .video($0) }
            }
            if let i = item, seen.insert(i.id).inserted {
                if filter == .videos, case .channel = i { continue }
                if filter == .channels, case .video = i { continue }
                items.append(i)
            }
        }
        let next = Self.continuation(r).map { PageToken(backend: name, cursor: $0) }
        if items.isEmpty && page == nil && r["contents"].isNull && r["onResponseReceivedCommands"].isNull {
            throw AppError("Malformed search response")
        }
        return Page(items: items, next: items.isEmpty ? nil : next)
    }

    func suggestions(_ query: String) async throws -> [String] {
        let url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=\(hl)&q=\(Http.encode(query))"
        let r = try await Http.get(url, session: Http.apiSession)
        // Served as Latin-1 for some locales.
        let text = String(data: r.data, encoding: .utf8) ?? String(data: r.data, encoding: .isoLatin1) ?? ""
        guard let j = JSON.parse(text) else { return [] }
        return (j[1].array ?? []).compactMap { $0.string }
    }

    /// YouTube Music's "Songs" results: official album audio with exact lengths, for matching songs from elsewhere.
    func musicSongs(_ query: String) async throws -> [VideoItem] {
        let r = try await call(Self.webRemix, "search", ["query": query, "params": "EgWKAQIIAWoMEA4QChADEAQQCRAF"])
        var out: [VideoItem] = []
        for row in r.findAll("musicResponsiveListItemRenderer") {
            guard let id = row.at("playlistItemData", "videoId").string ?? row.first("watchEndpoint")?["videoId"].string,
                  YouTubeLinks.isVideoId(id) else { continue }
            let cols = row["flexColumns"].array ?? []
            let title = cols.first?.at("musicResponsiveListItemFlexColumnRenderer", "text").text ?? ""
            let runs = cols.count > 1 ? (cols[1].at("musicResponsiveListItemFlexColumnRenderer", "text", "runs").array ?? []) : []
            var artists: [String] = []
            var artistId: String? = nil
            var duration: Int64 = -1
            for run in runs {
                let t = run["text"].string ?? ""
                if let page = run.at("navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType").string,
                   page == "MUSIC_PAGE_TYPE_ARTIST" || page == "MUSIC_PAGE_TYPE_USER_CHANNEL" {
                    artists.append(t)
                    if artistId == nil { artistId = run.at("navigationEndpoint", "browseEndpoint", "browseId").string }
                } else if let d = parseClock(t) {
                    duration = d
                }
            }
            if artists.isEmpty, let first = runs.first?["text"].string, first != "Song" { artists = [first] }
            out.append(VideoItem(id: id, title: title, channelName: artists.joined(separator: ", "),
                                 channelId: artistId.flatMap { YouTubeLinks.isChannelId($0) ? $0 : nil },
                                 durationSec: duration, thumbnailUrl: YouTubeLinks.videoThumbnail(id)))
        }
        return out
    }

    // MARK: channels

    private static let videosTab = "EgZ2aWRlb3PyBgQKAjoA"

    func resolveChannelId(_ ref: ChannelRef) async throws -> String {
        if case .id(let id) = ref { return id }
        let r = try await call(Self.web, "navigation/resolve_url", ["url": ref.url])
        if let id = r.at("endpoint", "browseEndpoint", "browseId").string, YouTubeLinks.isChannelId(id) { return id }
        throw AppError("Channel not found")
    }

    func channel(_ ref: ChannelRef) async throws -> ChannelDetails {
        let id = try await resolveChannelId(ref)
        let r = try await call(Self.web, "browse", ["browseId": id, "params": Self.videosTab])
        let meta = r.at("metadata", "channelMetadataRenderer")
        let header = r.at("header", "pageHeaderRenderer", "content", "pageHeaderViewModel")
        let c4 = r.at("header", "c4TabbedHeaderRenderer")
        let name = header.at("title", "dynamicTextViewModel", "text", "content").string ?? c4["title"].string ?? meta["title"].string ?? ""
        let avatar = Self.bestImage(header.at("image", "decoratedAvatarViewModel", "avatar", "avatarViewModel", "image", "sources"))
            ?? Self.bestImage(c4.at("avatar", "thumbnails")) ?? Self.bestImage(meta.at("avatar", "thumbnails"))
        let banner = Self.bestImage(header.at("banner", "imageBannerViewModel", "image", "sources")) ?? Self.bestImage(c4.at("banner", "thumbnails"))
        var subs: Int64 = -1
        var videoCount: Int64 = -1
        for part in header.findAll("metadataParts").flatMap({ $0.array ?? [] }) {
            let t = part.at("text", "content").string ?? ""
            if t.contains("subscriber") { subs = parseCount(t) } else if t.contains("video") { videoCount = parseCount(t) }
        }
        if subs < 0 { subs = parseCount(c4["subscriberCountText"].text) }
        let channel = ChannelItem(id: meta["externalId"].string ?? id, name: name, avatarUrl: avatar, subscriberCount: subs,
                                  description: meta["description"].string, videoCount: videoCount)
        let videos = parseVideos(r, channelName: name, channelId: channel.id)
        return ChannelDetails(channel: channel, bannerUrl: banner, videos: videos)
    }

    func channelVideos(_ channelId: String, page: PageToken?) async throws -> Page<VideoItem> {
        let r: JSON
        if let p = page {
            r = try await call(Self.web, "browse", ["continuation": p.cursor])
        } else {
            r = try await call(Self.web, "browse", ["browseId": channelId, "params": Self.videosTab])
        }
        let name = page?.extra ?? r.at("metadata", "channelMetadataRenderer", "title").string
        return parseVideos(r, channelName: name, channelId: channelId)
    }

    private func parseVideos(_ r: JSON, channelName: String?, channelId: String) -> Page<VideoItem> {
        var out: [VideoItem] = []
        var seen = Set<String>()
        for (kind, node) in Self.body(r).findOrdered(["videoRenderer", "lockupViewModel", "gridVideoRenderer"]) {
            let v = kind == "lockupViewModel"
                ? Self.video(fromLockup: node, fallbackChannel: channelName, fallbackChannelId: channelId)
                : Self.video(fromRenderer: node, fallbackChannel: channelName, fallbackChannelId: channelId)
            if let v = v, seen.insert(v.id).inserted { out.append(v) }
        }
        let next = Self.continuation(r).map { PageToken(backend: name, cursor: $0, extra: channelName) }
        return Page(items: out, next: out.isEmpty ? nil : next)
    }

    // MARK: streams

    func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream {
        try await resolve(videoId, quality: quality, excluding: [])
    }

    // A player response can advertise an audio URL that only serves the first megabyte.
    // Keep the individual client identity so a failed transfer can try the others.
    func resolve(_ videoId: String, quality: AudioQuality, excluding: Set<String>) async throws -> ResolvedStream {
        var failures: [(String, Error)] = []
        for client in Self.playerClients where !excluding.contains(client.name) {
            try Task.checkCancellation()
            do {
                return try await withTimeout(9) { try await self.resolve(videoId, quality: quality, client: client) }
            } catch is CancellationError {
                throw CancellationError()
            } catch let e as AppError where e.message.hasPrefix("unavailable:") || e.message.hasPrefix("Live") {
                throw e // the video itself can't be played; other clients won't help
            } catch {
                failures.append((client.name, error))
            }
        }
        throw Chain.failed("YouTube audio", failures)
    }

    private func resolve(_ videoId: String, quality: AudioQuality, client: Client) async throws -> ResolvedStream {
        let r = try await call(client, "player", ["videoId": videoId, "contentCheckOk": true, "racyCheckOk": true])
        let status = r.at("playabilityStatus", "status").string ?? ""
        if status != "OK" {
            let reason = r.at("playabilityStatus", "reason").string ?? status
            if status == "LOGIN_REQUIRED" && reason.lowercased().contains("private") {
                throw AppError("unavailable: \(reason)")
            }
            throw AppError(reason)
        }
        let details = r["videoDetails"]
        if details["isLive"].bool == true || (details["isLiveContent"].bool == true && r.at("streamingData", "hlsManifestUrl").string != nil && r.at("streamingData", "adaptiveFormats").array == nil) {
            throw AppError("Live streams can't be saved")
        }
        let formats = (r.at("streamingData", "adaptiveFormats").array ?? []) + (r.at("streamingData", "formats").array ?? [])
        let audio = formats.filter { ($0["mimeType"].string ?? "").hasPrefix("audio/") && $0["url"].string != nil }
        let original = audio.filter { f in f["audioTrack"].isNull || f.at("audioTrack", "audioIsDefault").bool != false }
        let candidates = (original.isEmpty ? audio : original).map { f -> AudioCandidate in
            let mime = (f["mimeType"].string ?? "audio/mp4").substringBefore(";").trimmed()
            let url = f["url"].string!
            return AudioCandidate(url: url, mimeType: mime, ext: AudioPicker.ext(forMime: mime),
                                  bitrate: f["averageBitrate"].int ?? f["bitrate"].int ?? 0,
                                  contentLength: f["contentLength"].int64 ?? AudioPicker.clen(fromUrl: url))
        }
        guard let best = AudioPicker.pick(candidates, quality: quality) else { throw AppError("No audio streams found") }
        return ResolvedStream(
            url: best.url, mimeType: best.mimeType, ext: best.ext, bitrate: best.bitrate, contentLength: best.contentLength,
            headers: ["User-Agent": client.userAgent],
            source: "YouTube · \(client.name.lowercased())", backend: client.name,
            title: details["title"].string, channelName: details["author"].string, channelId: details["channelId"].string,
            durationSec: details["lengthSeconds"].int64 ?? -1,
            thumbnailUrl: YouTubeLinks.videoThumbnail(videoId),
            loudnessDb: r.at("playerConfig", "audioConfig", "loudnessDb").double
        )
    }

    // MARK: parsing helpers

    /// The parts of a response that hold results (the header has continuation renderers of its own, e.g. "About").
    static func body(_ r: JSON) -> JSON {
        JSON(["contents", "onResponseReceivedActions", "onResponseReceivedCommands", "onResponseReceivedEndpoints", "continuationContents"]
            .compactMap { r.object?[$0] })
    }

    static func continuation(_ r: JSON) -> String? {
        let renderers = body(r).findAll("continuationItemRenderer")
        let preferred = renderers.filter { ($0["trigger"].string ?? "") == "CONTINUATION_TRIGGER_ON_ITEM_SHOWN" }
        return (preferred.isEmpty ? renderers : preferred).compactMap {
            $0.at("continuationEndpoint", "continuationCommand", "token").string ?? $0.first("token")?.string
        }.last
    }

    static func bestImage(_ sources: JSON) -> String? {
        guard let arr = sources.array, !arr.isEmpty else { return nil }
        let best = arr.max { ($0["width"].int ?? 0) < ($1["width"].int ?? 0) }
        guard var url = best?["url"].string else { return nil }
        if url.hasPrefix("//") { url = "https:" + url }
        return url
    }

    static func video(fromRenderer v: JSON, fallbackChannel: String? = nil, fallbackChannelId: String? = nil) -> VideoItem? {
        guard let id = v["videoId"].string, YouTubeLinks.isVideoId(id) else { return nil }
        let owner = v["ownerText"]["runs"][0].object != nil ? v["ownerText"] : (v["longBylineText"].object != nil ? v["longBylineText"] : v["shortBylineText"])
        let channelId = owner.at("runs", 0, "navigationEndpoint", "browseEndpoint", "browseId").string
        let lengthText = v["lengthText"].text
        let badges = v["badges"].findAll("style").compactMap { $0.string }
        let live = badges.contains("BADGE_STYLE_TYPE_LIVE_NOW") || (lengthText == nil && (v["viewCountText"].text ?? "").contains("watching"))
        return VideoItem(
            id: id,
            title: v["title"].text ?? "",
            channelName: owner.at("runs", 0, "text").string ?? fallbackChannel ?? "",
            channelId: channelId.flatMap { YouTubeLinks.isChannelId($0) ? $0 : nil } ?? fallbackChannelId,
            durationSec: live ? -1 : (parseClock(lengthText) ?? -1),
            thumbnailUrl: YouTubeLinks.videoThumbnail(id),
            viewCount: parseCount(v["viewCountText"].text),
            uploadedText: v["publishedTimeText"].text,
            isLive: live
        )
    }

    static func video(fromLockup l: JSON, fallbackChannel: String?, fallbackChannelId: String?) -> VideoItem? {
        guard let type = l["contentType"].string, type == "LOCKUP_CONTENT_TYPE_VIDEO",
              let id = l["contentId"].string, YouTubeLinks.isVideoId(id) else { return nil }
        let meta = l.at("metadata", "lockupMetadataViewModel")
        var duration: Int64 = -1
        var live = false
        for badge in l["contentImage"].findAll("thumbnailBadgeViewModel") {
            let t = badge["text"].string ?? ""
            if let d = parseClock(t) { duration = d }
            if t.uppercased() == "LIVE" || (badge["badgeStyle"].string ?? "").contains("LIVE") { live = true }
        }
        var views: Int64 = -1
        var uploaded: String? = nil
        var channel: String? = nil
        var channelId: String? = nil
        for row in meta.at("metadata", "contentMetadataViewModel", "metadataRows").array ?? [] {
            for part in row["metadataParts"].array ?? [] {
                let t = part.at("text", "content").string ?? ""
                if t.contains("view") || t.contains("watching") {
                    views = parseCount(t)
                    if t.contains("watching") { live = true }
                } else if t.contains("ago") || t.contains("Streamed") || t.contains("Premiere") {
                    uploaded = t
                } else if channel == nil, !t.isEmpty {
                    channel = t
                    channelId = part.first("browseId")?.string
                }
            }
        }
        return VideoItem(
            id: id,
            title: meta.at("title", "content").string ?? "",
            channelName: fallbackChannel ?? channel ?? "",
            channelId: fallbackChannelId ?? channelId.flatMap { YouTubeLinks.isChannelId($0) ? $0 : nil },
            durationSec: live ? -1 : duration,
            thumbnailUrl: YouTubeLinks.videoThumbnail(id),
            viewCount: views,
            uploadedText: uploaded,
            isLive: live
        )
    }

    static func channel(fromRenderer c: JSON) -> ChannelItem? {
        guard let id = c["channelId"].string, YouTubeLinks.isChannelId(id) else { return nil }
        var subs: Int64 = -1
        var videos: Int64 = -1
        for t in [c["subscriberCountText"].text, c["videoCountText"].text].compactMap({ $0 }) {
            if t.contains("subscriber") { subs = parseCount(t) } else if t.contains("video") { videos = parseCount(t) }
        }
        return ChannelItem(id: id, name: c["title"].text ?? "", avatarUrl: bestImage(c.at("thumbnail", "thumbnails")),
                           subscriberCount: subs, description: c["descriptionSnippet"].text, videoCount: videos)
    }
}

extension InnerTube {
    func playlist(_ id: String) async throws -> (String?, [VideoItem]) {
        var params = ["browseId": "VL" + id]
        var title: String?
        var items = [VideoItem]()
        var seen = Set<String>()
        var cursors = Set<String>()
        repeat {
            try Task.checkCancellation()
            let page = try await call(Self.web, "browse", params)
            title = title ?? page.at("metadata", "playlistMetadataRenderer", "title").string
            for row in page.findAll("playlistVideoRenderer") where row["isPlayable"].bool != false {
                if let item = Self.video(fromRenderer: row), item.canDownload, seen.insert(item.id).inserted {
                    items.append(item)
                }
            }
            guard let next = Self.continuation(page) else { break }
            guard cursors.insert(next).inserted, cursors.count < 200 else { throw URLError(.badServerResponse) }
            params = ["continuation": next]
        } while true
        return (title, items)
    }
}
