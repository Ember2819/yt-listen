import Foundation

/// Extraction backends. Each capability is a separate protocol so a backend can implement only what it supports.
protocol Backend: AnyObject {
    /// Stable short name, shown to users ("YouTube", "Piped", "Invidious").
    var name: String { get }
}

protocol SearchBackend: Backend {
    func search(_ query: String, filter: SearchFilter, page: PageToken?) async throws -> Page<SearchItem>
    func suggestions(_ query: String) async throws -> [String]
}

protocol ChannelBackend: Backend {
    func channel(_ ref: ChannelRef) async throws -> ChannelDetails
    func channelVideos(_ channelId: String, page: PageToken?) async throws -> Page<VideoItem>
}

protocol StreamBackend: Backend {
    func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream
}

/// A playable/downloadable audio stream plus whatever metadata the backend learned about the video.
struct ResolvedStream {
    var url: String
    var mimeType: String
    var ext: String
    var bitrate: Int
    /// Bytes, or -1 if unknown.
    var contentLength: Int64
    /// Headers that must accompany requests for [url] (e.g. the User-Agent of the client that minted it).
    var headers: [String: String]
    /// Backend name, possibly with the instance host: "Piped · pipedapi.kavin.rocks".
    var source: String
    /// Backend id without instance, for exclusion on 403.
    var backend: String
    var title: String? = nil
    var channelName: String? = nil
    var channelId: String? = nil
    var durationSec: Int64 = -1
    var thumbnailUrl: String? = nil
    var isLive: Bool = false
    var loudnessDb: Double? = nil
    var resolvedAt: Date = Date()

    /// Explicit lifetimes for sources with their own URL policies.
    var validFor: TimeInterval? = nil

    /// googlevideo URLs carry an `expire` epoch-seconds param; otherwise assume ~5h.
    var expiresAt: Date {
        if let validFor = validFor { return resolvedAt.addingTimeInterval(validFor) }
        if let m = Rx("[?&]expire=(\\d+)").first(url), let exp = Double(m.group(1)) {
            return Date(timeIntervalSince1970: exp - 5 * 60)
        }
        return resolvedAt.addingTimeInterval(5 * 3600)
    }
}

/// Audio candidates. iOS plays AAC (m4a) and MP3 natively; WebM/Opus is skipped because AVPlayer can't open it.
struct AudioCandidate {
    var url: String
    var mimeType: String
    var ext: String
    var bitrate: Int
    var contentLength: Int64
}

enum AudioPicker {
    static func playable(_ mime: String) -> Bool {
        let m = mime.lowercased()
        return (m.contains("mp4") || m.contains("m4a") || m.contains("aac") || m.contains("mpeg") || m.contains("mp3")) && !m.contains("opus") && !m.contains("webm")
    }

    static func pick(_ candidates: [AudioCandidate], quality: AudioQuality) -> AudioCandidate? {
        let c = candidates.filter { playable($0.mimeType) }
        if c.isEmpty { return nil }
        switch quality {
        case .best: return c.max { $0.bitrate < $1.bitrate }
        case .balanced: return c.min { abs($0.bitrate - 128_000) < abs($1.bitrate - 128_000) }
        case .dataSaver: return c.min { $0.bitrate < $1.bitrate }
        }
    }

    static func ext(forMime mime: String) -> String {
        let m = mime.lowercased()
        if m.contains("mpeg") || m.contains("mp3") { return "mp3" }
        return "m4a"
    }

    /// `clen` query param on googlevideo URLs = exact content length.
    static func clen(fromUrl url: String) -> Int64 {
        Rx("[?&]clen=(\\d+)").first(url).flatMap { Int64($0.group(1)) } ?? -1
    }
}

/// Parses YouTube's abbreviated counts: "4.57M subscribers", "27K views", "1,234,567 views", "No views".
func parseCount(_ text: String?) -> Int64 {
    guard let t = text?.lowercased(), !t.isEmpty else { return -1 }
    if t.hasPrefix("no ") { return 0 }
    guard let m = Rx(#"([\d.,]+)\s*([kmb])?"#).first(t) else { return -1 }
    let num = m.group(1)
    let suffix = m.group(2)
    if suffix.isEmpty {
        return Int64(num.replacingOccurrences(of: ",", with: "").replacingOccurrences(of: ".", with: "")) ?? -1
    }
    guard let v = Double(num.replacingOccurrences(of: ",", with: ".")) else { return -1 }
    let mult: Double = suffix == "k" ? 1_000 : suffix == "m" ? 1_000_000 : 1_000_000_000
    return Int64(v * mult)
}

/// "1:23:45" → 5025 seconds; nil when not a clock time.
func parseClock(_ text: String?) -> Int64? {
    guard let t = text?.trimmed(), !t.isEmpty else { return nil }
    let parts = t.split(separator: ":").map { Int64(String($0).trimmed()) }
    if parts.isEmpty || parts.contains(where: { $0 == nil }) { return nil }
    return parts.reduce(Int64(0)) { $0 * 60 + $1! }
}
