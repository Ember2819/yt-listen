import Foundation

/// A SoundCloud HLS playlist, read to save its audio as one file (see `SoundCloudHLS`).
struct SoundCloudHLSPlaylist: Equatable {
    /// How the segments are packaged.
    enum Container: String { case mp3, fmp4, adts, ts, unknown }

    /// Variant playlists (a master playlist), best first.
    var variants: [String] = []
    /// `#EXT-X-MAP`: the init segment of fragmented MP4.
    var initSegment: String?
    var segments: [String] = []
    /// `#EXT-X-KEY` with a method other than NONE: copy-protected, never saved.
    var encrypted = false

    var isMaster: Bool { !variants.isEmpty }

    var container: Container {
        if initSegment != nil { return .fmp4 }
        guard let first = segments.first, let path = URL(string: first)?.path.lowercased() else { return .unknown }
        if path.hasSuffix(".mp3") { return .mp3 }
        if path.hasSuffix(".m4s") || path.hasSuffix(".mp4") || path.hasSuffix(".m4a") { return .fmp4 }
        if path.hasSuffix(".aac") { return .adts }
        if path.hasSuffix(".ts") { return .ts }
        return .unknown
    }

    private static let bandwidth = Rx(#"(?:^|,)BANDWIDTH=(\d+)"#)
    private static let uri = Rx(#"URI="([^"]+)""#)
    private static let method = Rx(#"METHOD=([A-Z0-9-]+)"#)

    static func parse(_ text: String, base: URL) -> SoundCloudHLSPlaylist {
        var p = SoundCloudHLSPlaylist()
        var variants: [(Int64, String)] = []
        var pendingBandwidth: Int64?
        func absolute(_ s: String) -> String { URL(string: s, relativeTo: base)?.absoluteString ?? s }
        for raw in text.split(whereSeparator: \.isNewline) {
            let line = raw.trimmed()
            if line.isEmpty { continue }
            if line.hasPrefix("#") {
                if line.hasPrefix("#EXT-X-STREAM-INF:") {
                    pendingBandwidth = bandwidth.first(line).flatMap { Int64($0.group(1)) } ?? 0
                } else if line.hasPrefix("#EXT-X-MAP:"), let u = uri.first(line) {
                    p.initSegment = absolute(u.group(1))
                } else if line.hasPrefix("#EXT-X-KEY:") || line.hasPrefix("#EXT-X-SESSION-KEY:") {
                    if (method.first(line)?.group(1) ?? "NONE") != "NONE" { p.encrypted = true }
                }
                continue
            }
            if let bw = pendingBandwidth {
                variants.append((bw, absolute(line)))
                pendingBandwidth = nil
            } else {
                p.segments.append(absolute(line))
            }
        }
        p.variants = variants.enumerated().sorted { a, b in a.element.0 != b.element.0 ? a.element.0 > b.element.0 : a.offset < b.offset }.map { $0.element.1 }
        return p
    }
}
