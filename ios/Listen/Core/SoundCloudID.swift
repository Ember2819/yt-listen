import Foundation

/// Ids of tracks that play straight from SoundCloud: `sc.<artist>.<track>`, the two parts of the track's address.
/// The dots keep them apart from YouTube's ids, which never contain one, and safe to use in file names and URLs.
enum SoundCloudID {
    private static let pattern = Rx(#"\Asc\.([a-z0-9_-]+)\.([a-z0-9_-]+)\z"#)
    /// Ids name files (plus a suffix), and file names end at 255 bytes.
    static let maxLength = 200

    /// The id of a track's address parts, or nil when they can't make one.
    static func of(_ artist: String, _ track: String) -> String? {
        let id = "sc.\(artist.lowercased()).\(track.lowercased())"
        return isTrack(id) ? id : nil
    }

    static func isTrack(_ id: String) -> Bool { id.utf8.count <= maxLength && pattern.matches(id) }

    /// The track's public page on SoundCloud, or nil when [id] isn't a SoundCloud track's.
    static func url(_ id: String) -> String? {
        guard id.utf8.count <= maxLength, let m = pattern.first(id) else { return nil }
        return "https://soundcloud.com/\(m.group(1))/\(m.group(2))"
    }
}
