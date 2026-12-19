import Foundation

// Version 1 uses the same sparse JSON fields as the Android archive.
struct LibraryArchive: Codable {
    struct Song: Codable {
        var id: String
        var title, channelName, channelId, thumbnailUrl: String?
        var durationSec, addedAt, lastPlayedAt, lastPositionMs: Int64?
        var favorite: Bool?
        var playCount: Int?
    }
    struct ListEntry: Codable, Hashable {
        var name: String
        var createdAt: Int64?
        var trackIds: [String]?
    }
    struct Channel: Codable {
        var id: String
        var name, avatarUrl: String?
        var addedAt: Int64?
        var autoDownload: Bool?
    }
    var format = "dev.ytlisten.library"
    var version = 1
    var exportedAt: Int64?
    var tracks: [Song]?
    var playlists: [ListEntry]?
    var channels: [Channel]?

    static func publicImage(_ value: String?) -> String? {
        guard let value = value, let url = URL(string: value), url.scheme == "https",
              let host = url.host, url.user == nil, url.password == nil, url.query == nil,
              host.hasSuffix(".sndcdn.com") || host.hasSuffix(".ggpht.com") || host.hasSuffix(".googleusercontent.com") else { return nil }
        return value
    }

    init(tracks: [Track], playlists: [Playlist], channels: [SavedChannel]) {
        exportedAt = Int64(Date().timeIntervalSince1970 * 1000)
        self.tracks = tracks.map {
            Song(id: $0.id, title: $0.title, channelName: $0.channelName, channelId: $0.channelId,
                 thumbnailUrl: SoundCloudID.isTrack($0.id) ? Self.publicImage($0.thumbnailUrl) : nil,
                 durationSec: $0.durationSec, addedAt: $0.addedAt, lastPlayedAt: $0.lastPlayedAt,
                 lastPositionMs: $0.lastPositionMs, favorite: $0.favorite, playCount: $0.playCount)
        }
        self.playlists = playlists.map { ListEntry(name: $0.name, createdAt: $0.createdAt, trackIds: $0.trackIds) }
        self.channels = channels.map { Channel(id: $0.id, name: $0.name, avatarUrl: Self.publicImage($0.avatarUrl), addedAt: $0.addedAt, autoDownload: $0.autoDownload) }
    }

    func validate() throws {
        guard format == "dev.ytlisten.library", version == 1, (tracks?.count ?? 0) <= 100000,
              (channels?.count ?? 0) <= 10000, (playlists?.count ?? 0) <= 5000,
              (playlists ?? []).reduce(0, { $0 + ($1.trackIds?.count ?? 0) }) <= 500000 else { throw CocoaError(.fileReadCorruptFile) }
        var ids = Set<String>()
        for song in tracks ?? [] {
            guard ids.insert(song.id).inserted else { throw CocoaError(.fileReadCorruptFile) }
            guard YouTubeLinks.isVideoId(song.id) || SoundCloudID.isTrack(song.id) || NavidromeId.isSong(song.id),
                  (-1...31536000).contains(song.durationSec ?? -1),
                  (0...1000000000).contains(song.playCount ?? 0),
                  (0...31536000000).contains(song.lastPositionMs ?? 0) else { throw CocoaError(.fileReadCorruptFile) }
        }
        for list in playlists ?? [] {
            guard (list.trackIds ?? []).allSatisfy(ids.contains) else { throw CocoaError(.fileReadCorruptFile) }
        }
        var saved = Set<String>()
        for channel in channels ?? [] {
            guard YouTubeLinks.isChannelId(channel.id), saved.insert(channel.id).inserted else {
                throw CocoaError(.fileReadCorruptFile)
            }
        }
    }
}
