import Foundation

/// Streams SoundCloud tracks ([SoundCloudID]) from SoundCloud. Only what SoundCloud plays to anyone for free: Go+
/// previews, region-blocked tracks and DRM-protected streams are refused (`AppError("unavailable: …")`), never
/// worked around, so callers fall back to finding the song on YouTube.
///
/// HLS streams come back with `ext == "m3u8"` and the segments' codec as `mimeType` (audio/mpeg or audio/mp4):
/// AVPlayer plays the URL as is, and `SoundCloudHLS.download` saves it as one mp3 or m4a file.
final class SoundCloudBackend: StreamBackend {
    let name = "SoundCloud"
    private let api: SoundCloudAPI

    /// SoundCloud's signed URLs are short-lived, and don't say for how long in a way worth relying on.
    static let urlLifetime: TimeInterval = 10 * 60

    init(api: SoundCloudAPI = .shared) { self.api = api }

    func resolve(_ id: String, quality: AudioQuality) async throws -> ResolvedStream {
        guard let page = SoundCloudID.url(id) else { throw AppError("Not a SoundCloud track: \(id)") }
        let track = try await api.json("/resolve?url=\(Http.encode(page))",
                                       notFound: "unavailable: SoundCloud couldn't find this track. It may be private or removed.")
        guard track["kind"].string == "track" else { throw AppError("unavailable: That SoundCloud link isn't a track.") }
        let usable = try Self.usable(track)
        guard let best = Self.pick(usable, quality: quality) else { throw Unavailable.notStreamable.error }
        // The picked stream first, then the others, should SoundCloud refuse to sign one.
        let order = [best] + usable.filter { $0 != best }
        var lastError: Error = Unavailable.notStreamable.error
        for t in order.prefix(3) {
            try Task.checkCancellation()
            do {
                var url = t.url
                if let auth = track["track_authorization"].string { url += (url.contains("?") ? "&" : "?") + "track_authorization=" + Http.encode(auth) }
                let signed = try await api.json(url, notFound: "unavailable: SoundCloud doesn't offer this track's audio.")
                guard let streamUrl = signed["url"].string, streamUrl.hasPrefix("https://") else { throw HttpError.invalidJson }
                return Self.stream(streamUrl, t, track)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    static func stream(_ url: String, _ t: Transcoding, _ track: JSON) -> ResolvedStream {
        let info = TrackInfo(track)
        return ResolvedStream(
            url: url,
            mimeType: t.codecMime ?? "audio/mpeg",
            ext: t.isHls ? "m3u8" : t.fileExt,
            bitrate: t.bitrate,
            contentLength: -1,
            headers: ["User-Agent": Http.browserUA],
            source: "SoundCloud",
            backend: "SoundCloud",
            title: info.title,
            channelName: info.uploader,
            channelId: nil, // a SoundCloud user, not a YouTube channel
            durationSec: info.durationSec,
            thumbnailUrl: info.artwork,
            // ResolvedStream assumes YouTube's 5-hour URLs; date it so it expires after [urlLifetime].
            resolvedAt: Date().addingTimeInterval(urlLifetime - 5 * 3600)
        )
    }

    // MARK: what SoundCloud offers

    /// Why a track doesn't play from SoundCloud.
    enum Unavailable: String {
        case goPlus, blocked, drm, notStreamable

        var error: AppError {
            switch self {
            case .goPlus: return AppError("unavailable: This track is only for SoundCloud Go+ listeners.")
            case .blocked: return AppError("unavailable: SoundCloud doesn't play this track where you are.")
            case .drm: return AppError("unavailable: SoundCloud only offers this track copy-protected.")
            case .notStreamable: return AppError("unavailable: SoundCloud doesn't offer this track's audio.")
            }
        }
    }

    /// One of a track's `media.transcodings`.
    struct Transcoding: Equatable {
        var url: String
        var preset: String
        var `protocol`: String
        var mime: String
        var quality: String = "sq"
        var snipped: Bool = false

        var isHls: Bool { `protocol` == "hls" }
        /// An adaptive (master) playlist rather than one stream.
        var isAdaptive: Bool { preset.lowercased().hasPrefix("abr") || mime.lowercased().contains("mpegurl") }
        var isProgressive: Bool { `protocol` == "progressive" }
        /// Encrypted HLS ("cenc-encrypted-hls", "ctr-encrypted-hls", …) is DRM.
        var isEncrypted: Bool {
            let p = `protocol`.lowercased(), s = preset.lowercased()
            return p.contains("encrypted") || p.contains("cenc") || p.contains("drm") || s.contains("encrypted") || s.contains("drm")
        }
        /// MP3 or AAC; Ogg Opus is something AVPlayer can't play.
        var codecMime: String? {
            let m = mime.lowercased()
            if m.contains("opus") || m.contains("ogg") || m.contains("webm") { return nil }
            if m.contains("mpegurl") { return "audio/mp4" } // "abr_*": an adaptive playlist of AAC variants
            if m.contains("mpeg") || m.contains("mp3") { return "audio/mpeg" }
            if m.contains("mp4") || m.contains("aac") || m.contains("m4a") { return "audio/mp4" }
            return nil
        }
        var fileExt: String { codecMime == "audio/mpeg" ? "mp3" : "m4a" }
        var bitrate: Int {
            if let m = Rx(#"(\d+)k"#).first(preset), let k = Int(m.group(1)) { return k * 1000 }
            if codecMime == "audio/mpeg" { return 128_000 }
            return quality.lowercased() == "hq" ? 256_000 : 160_000
        }
        var usable: Bool { !snipped && !isEncrypted && (isHls || isProgressive) && codecMime != nil }

        init(url: String, preset: String, protocol p: String, mime: String, quality: String = "sq", snipped: Bool = false) {
            self.url = url; self.preset = preset; self.protocol = p; self.mime = mime; self.quality = quality; self.snipped = snipped
        }

        init?(_ j: JSON) {
            guard let url = j["url"].string else { return nil }
            self.init(url: url, preset: j["preset"].string ?? "", protocol: (j.at("format", "protocol").string ?? "").lowercased(),
                      mime: j.at("format", "mime_type").string ?? "", quality: j["quality"].string ?? "sq", snipped: j["snipped"].bool ?? false)
        }
    }

    static func transcodings(_ track: JSON) -> [Transcoding] {
        (track.at("media", "transcodings").array ?? []).compactMap(Transcoding.init)
    }

    /// The streams Listen may play, or why there are none.
    static func usable(_ track: JSON) throws -> [Transcoding] {
        if let reason = restriction(track) { throw reason.error }
        let all = transcodings(track)
        let ok = all.filter { $0.usable }
        if ok.isEmpty {
            if all.contains(where: { $0.isEncrypted }) { throw Unavailable.drm.error }
            if all.contains(where: { $0.snipped }) { throw Unavailable.goPlus.error }
            throw Unavailable.notStreamable.error
        }
        return ok
    }

    /// What the track's own flags say keeps it from playing in full for free.
    static func restriction(_ track: JSON) -> Unavailable? {
        switch (track["policy"].string ?? "").uppercased() {
        case "BLOCK": return .blocked
        case "SNIP": return .goPlus
        default: break
        }
        if track["streamable"].bool == false { return .notStreamable }
        return nil
    }

    /// Whether a track's metadata says it plays from SoundCloud, as its owner shares it publicly.
    static func playable(_ track: JSON) -> Bool {
        (track["sharing"].string ?? "public") == "public" && ((try? usable(track)).map { !$0.isEmpty } ?? false)
    }

    /// The stream to use: MP3 or AAC, as one file or HLS; one file when both come at the same bitrate.
    static func pick(_ transcodings: [Transcoding], quality: AudioQuality) -> Transcoding? {
        func rank(_ t: Transcoding) -> Int { t.isAdaptive ? 2 : t.isHls ? 1 : 0 }
        let ok = transcodings.filter { $0.usable }.sorted { rank($0) < rank($1) }
        let candidates = ok.map { AudioCandidate(url: $0.url, mimeType: $0.codecMime ?? "", ext: $0.fileExt, bitrate: $0.bitrate, contentLength: -1) }
        guard let c = AudioPicker.pick(candidates, quality: quality) else { return nil }
        return ok.first { $0.url == c.url }
    }

    // MARK: metadata

    /// A track's metadata as Listen shows it.
    struct TrackInfo {
        var title: String
        var uploader: String
        var durationSec: Int64
        var artwork: String?

        init(_ t: JSON) {
            title = t["title"].string?.trimmed() ?? ""
            uploader = t.at("user", "username").string?.trimmed() ?? ""
            let ms = t["full_duration"].int64 ?? t["duration"].int64 ?? -1
            durationSec = ms > 0 ? (ms + 500) / 1000 : -1
            artwork = SoundCloudBackend.artwork(t["artwork_url"].string ?? t.at("user", "avatar_url").string)
        }
    }

    /// Artwork at 500×500 rather than the API's 100×100 ("-large").
    static func artwork(_ url: String?) -> String? {
        guard var u = url?.nilIfBlank else { return nil }
        if u.hasPrefix("http://") { u = "https://" + u.dropFirst(7) }
        return Rx(#"-(?:large|t\d+x\d+|crop|small|badge|tiny|mini|original)(\.\w+)(?=$|\?)"#).replace(u, with: "-t500x500$1")
    }

    /// [track] as an item that plays straight from SoundCloud, or nil when it doesn't (private, Go+, region-blocked,
    /// DRM-protected or without a public page).
    static func directItem(_ track: JSON) -> VideoItem? {
        guard playable(track), let id = SoundCloudLinks.trackId(track["permalink_url"].string) else { return nil }
        let info = TrackInfo(track)
        return VideoItem(id: id, title: info.title.isEmpty ? id : info.title, channelName: info.uploader, channelId: nil,
                         durationSec: info.durationSec, thumbnailUrl: info.artwork,
                         viewCount: track["playback_count"].int64 ?? -1)
    }
}
