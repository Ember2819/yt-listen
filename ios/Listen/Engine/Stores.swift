import Foundation
import Combine
import UIKit

/// Where the app keeps its files. Audio and artwork live in Application Support (kept, never purged by the
/// system) and are excluded from iCloud backups.
enum Paths {
    static let support: URL = {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Listen", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        var v = URLResourceValues()
        v.isExcludedFromBackup = true
        var m = u
        try? m.setResourceValues(v)
        return u
    }()

    static let audio: URL = dir("Audio")
    static let artwork: URL = dir("Artwork")
    static let partial: URL = dir("Partial")
    static let caches: URL = {
        let u = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("img", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    private static func dir(_ name: String) -> URL {
        let u = support.appendingPathComponent(name, isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }

    static func audioFile(_ name: String) -> URL { audio.appendingPathComponent(name) }
    static func artworkFile(_ id: String) -> URL { artwork.appendingPathComponent("\(id).jpg") }
}

/// Writes JSON off the main thread, coalescing bursts of changes into one write.
final class JsonFile<T: Codable> {
    private let url: URL
    private let queue: DispatchQueue
    private var pending: DispatchWorkItem?

    init(_ name: String) {
        url = Paths.support.appendingPathComponent(name)
        queue = DispatchQueue(label: "listen.save.\(name)", qos: .utility)
    }

    func load() -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    func save(_ value: T, delay: Double = 0.8) {
        pending?.cancel()
        let url = self.url
        let item = DispatchWorkItem {
            guard let data = try? JSONEncoder().encode(value) else { return }
            try? data.write(to: url, options: .atomic)
        }
        pending = item
        queue.asyncAfter(deadline: .now() + delay, execute: item)
    }

    /// Writes now (used when the app goes to the background).
    func flush(_ value: T) {
        pending?.cancel()
        pending = nil
        let url = self.url
        queue.sync {
            guard let data = try? JSONEncoder().encode(value) else { return }
            try? data.write(to: url, options: .atomic)
        }
    }
}

@MainActor
final class SettingsStore: ObservableObject {
    @Published private(set) var value: AppSettings
    private let key = "settings.v1"

    init() {
        if let data = UserDefaults.standard.data(forKey: key), let s = try? JSONDecoder().decode(AppSettings.self, from: data) {
            value = s
        } else {
            var s = AppSettings()
            // Older phones (2 GB of memory or less, like the iPhone 6s) start with lighter effects to save battery.
            s.lightEffects = ProcessInfo.processInfo.physicalMemory < 2_600_000_000
            value = s
        }
    }

    func update(_ change: (inout AppSettings) -> Void) {
        var s = value
        change(&s)
        guard s != value else { return }
        value = s
        if let data = try? JSONEncoder().encode(s) { UserDefaults.standard.set(data, forKey: key) }
    }
}

/// The saved library: tracks, channels, playlists, recent searches and listening records.
@MainActor
final class LibraryStore: ObservableObject {
    struct Snapshot: Codable {
        var tracks: [Track] = []
        var channels: [SavedChannel] = []
        var playlists: [Playlist] = []
        var recentSearches: [String] = []
        var nextPlaylistId: Int64 = 1
    }

    @Published private(set) var tracks: [Track] = []           // most recently added first
    @Published private(set) var channels: [SavedChannel] = []
    @Published private(set) var playlists: [Playlist] = []
    @Published private(set) var recentSearches: [String] = []
    @Published private(set) var storageBytes: Int64 = 0
    private(set) var byId: [String: Int] = [:]
    private var nextPlaylistId: Int64 = 1
    private let file = JsonFile<Snapshot>("library.json")

    /// Listening stats live apart from the library so a stats write doesn't re-render track lists.
    let stats = StatsStore()

    init() {
        if let s = file.load() {
            tracks = s.tracks
            channels = s.channels
            playlists = s.playlists
            recentSearches = s.recentSearches
            nextPlaylistId = s.nextPlaylistId
        }
        // A download that was running when the app was closed starts over.
        for i in tracks.indices where tracks[i].downloadState == .resolving || tracks[i].downloadState == .downloading {
            tracks[i].downloadState = .queued
            tracks[i].progress = 0
        }
        reindex()
    }

    // MARK: reading

    func track(_ id: String) -> Track? { byId[id].map { tracks[$0] } }
    func contains(_ id: String) -> Bool { byId[id] != nil }
    func playlist(_ id: Int64) -> Playlist? { playlists.first { $0.id == id } }
    func channel(_ id: String) -> SavedChannel? { channels.first { $0.id == id } }

    func sorted(_ order: SortOrder) -> [Track] {
        switch order {
        case .recentlyAdded: return tracks
        case .recentlyPlayed: return tracks.sorted { ($0.lastPlayedAt ?? 0) > ($1.lastPlayedAt ?? 0) }
        case .title: return tracks.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        case .channel: return tracks.sorted {
            let c = $0.channelName.localizedCaseInsensitiveCompare($1.channelName)
            return c == .orderedSame ? $0.addedAt > $1.addedAt : c == .orderedAscending
        }
        case .duration: return tracks.sorted { $0.durationSec > $1.durationSec }
        case .mostPlayed: return tracks.sorted { $0.playCount != $1.playCount ? $0.playCount > $1.playCount : ($0.lastPlayedAt ?? 0) > ($1.lastPlayedAt ?? 0) }
        }
    }

    func tracks(in playlist: Playlist) -> [Track] { playlist.trackIds.compactMap { track($0) } }

    // MARK: writing

    private func reindex() {
        byId = Dictionary(uniqueKeysWithValues: tracks.enumerated().map { ($1.id, $0) })
        storageBytes = tracks.reduce(0) { $0 + ($1.downloadState == .done ? $1.fileSizeBytes : 0) }
    }

    private func persist() {
        file.save(Snapshot(tracks: tracks, channels: channels, playlists: playlists, recentSearches: recentSearches, nextPlaylistId: nextPlaylistId))
    }

    func flush() {
        file.flush(Snapshot(tracks: tracks, channels: channels, playlists: playlists, recentSearches: recentSearches, nextPlaylistId: nextPlaylistId))
        stats.flush()
    }

    /// Inserts videos (QUEUED). Returns the ids whose download should start: new ones and failed/paused ones.
    @discardableResult
    func insert(_ videos: [VideoItem], download: Bool = true) -> [String] {
        let now = nowMs()
        var toEnqueue: [String] = []
        var fresh: [Track] = []
        var seen = Set<String>()
        for (i, v) in videos.enumerated() where v.canDownload && seen.insert(v.id).inserted {
            if let idx = byId[v.id] {
                guard download else { continue }
                if tracks[idx].downloadState == .streaming || tracks[idx].downloadState == .failed || tracks[idx].downloadState == .paused {
                    tracks[idx].downloadState = .queued
                    tracks[idx].errorMessage = nil
                    tracks[idx].progress = 0
                    toEnqueue.append(v.id)
                }
            } else {
                fresh.append(Track(id: v.id, title: v.title, channelName: v.channelName, channelId: v.channelId, durationSec: v.durationSec,
                                   thumbnailUrl: v.artworkURL, addedAt: now - Int64(i), downloadState: download ? .queued : .streaming))
                if download { toEnqueue.append(v.id) }
            }
        }
        tracks = fresh + tracks
        reindex()
        persist()
        return toEnqueue
    }

    func update(_ id: String, persist save: Bool = true, _ change: (inout Track) -> Void) {
        guard let i = byId[id] else { return }
        var t = tracks[i]
        change(&t)
        if t == tracks[i] { return }
        let old = tracks[i]
        let delta = (t.isDownloaded ? t.fileSizeBytes : 0) - (old.isDownloaded ? old.fileSizeBytes : 0)
        tracks[i] = t
        if delta != 0 { storageBytes += delta }
        if save { persist() }
    }

    func remove(_ ids: Set<String>) {
        tracks.removeAll { ids.contains($0.id) }
        for i in playlists.indices { playlists[i].trackIds.removeAll { ids.contains($0) } }
        reindex()
        persist()
    }

    func setFavorite(_ id: String, _ on: Bool) { update(id) { $0.favorite = on } }

    func rename(_ id: String, _ title: String) {
        let t = title.trimmed()
        if !t.isEmpty { update(id) { $0.title = t } }
    }

    func markPlayed(_ id: String) {
        update(id) { $0.lastPlayedAt = nowMs(); $0.playCount += 1 }
    }

    func savePosition(_ id: String, _ ms: Int64) { update(id) { $0.lastPositionMs = ms } }

    // channels

    func saveChannel(_ c: ChannelItem, autoDownload: Bool) {
        if let i = channels.firstIndex(where: { $0.id == c.id }) {
            channels[i].name = c.name.isEmpty ? channels[i].name : c.name
            channels[i].avatarUrl = c.avatarUrl ?? channels[i].avatarUrl
            channels[i].autoDownload = autoDownload
        } else {
            channels.insert(SavedChannel(id: c.id, name: c.name, avatarUrl: c.avatarUrl, addedAt: nowMs(), autoDownload: autoDownload), at: 0)
        }
        persist()
    }

    func updateChannel(_ id: String, _ change: (inout SavedChannel) -> Void) {
        guard let i = channels.firstIndex(where: { $0.id == id }) else { return }
        change(&channels[i])
        persist()
    }

    func removeChannel(_ id: String) {
        channels.removeAll { $0.id == id }
        persist()
    }

    // playlists

    @discardableResult
    func createPlaylist(_ name: String) -> Int64 {
        let id = nextPlaylistId
        nextPlaylistId += 1
        let n = name.trimmed()
        playlists.insert(Playlist(id: id, name: n.isEmpty ? "Playlist" : n, trackIds: [], createdAt: nowMs()), at: 0)
        persist()
        return id
    }

    func deletePlaylist(_ id: Int64) { playlists.removeAll { $0.id == id }; persist() }

    func renamePlaylist(_ id: Int64, _ name: String) {
        let n = name.trimmed()
        guard !n.isEmpty, let i = playlists.firstIndex(where: { $0.id == id }) else { return }
        playlists[i].name = n
        persist()
    }

    func addToPlaylist(_ id: Int64, _ trackIds: [String]) {
        guard let i = playlists.firstIndex(where: { $0.id == id }) else { return }
        for t in trackIds where byId[t] != nil && !playlists[i].trackIds.contains(t) { playlists[i].trackIds.append(t) }
        persist()
    }

    func removeFromPlaylist(_ id: Int64, _ trackId: String) {
        guard let i = playlists.firstIndex(where: { $0.id == id }) else { return }
        playlists[i].trackIds.removeAll { $0 == trackId }
        persist()
    }

    func movePlaylistTrack(_ id: Int64, from: IndexSet, to: Int) {
        guard let i = playlists.firstIndex(where: { $0.id == id }) else { return }
        playlists[i].trackIds.move(fromOffsets: from, toOffset: to)
        persist()
    }

    // recent searches

    func addRecentSearch(_ q: String) {
        let t = q.trimmed()
        guard !t.isEmpty else { return }
        recentSearches.removeAll { $0.caseInsensitiveCompare(t) == .orderedSame }
        recentSearches.insert(t, at: 0)
        if recentSearches.count > 20 { recentSearches.removeLast(recentSearches.count - 20) }
        persist()
    }

    func removeRecentSearch(_ q: String) { recentSearches.removeAll { $0 == q }; persist() }
    func clearRecentSearches() { recentSearches = []; persist() }
}

/// Listening time per day and track, recorded by the player.
@MainActor
final class StatsStore: ObservableObject {
    @Published private(set) var records: [ListenRecord] = []
    private var index: [String: Int] = [:]
    private let file = JsonFile<[ListenRecord]>("listening.json")

    init() {
        records = file.load() ?? []
        reindex()
    }

    private func key(_ day: Int64, _ id: String) -> String { "\(day)|\(id)" }
    private func reindex() { index = Dictionary(records.enumerated().map { (key($1.day, $1.trackId), $0) }, uniquingKeysWith: { a, _ in a }) }

    var stats: ListeningStats { ListeningStats.from(records, today: epochDay()) }

    func record(_ id: String, title: String, channel: String, ms: Int64, plays: Int) {
        if ms <= 0 && plays <= 0 { return }
        let day = epochDay()
        if let i = index[key(day, id)] {
            records[i].listenedMs += max(ms, 0)
            records[i].plays += plays
            if !title.isEmpty { records[i].title = title }
        } else {
            records.append(ListenRecord(day: day, trackId: id, title: title, channelName: channel, listenedMs: max(ms, 0), plays: plays))
            index[key(day, id)] = records.count - 1
        }
        file.save(records, delay: 3)
    }

    func clear() { records = []; index = [:]; file.save(records, delay: 0) }
    func flush() { file.flush(records) }

    /// Demo mode only: replaces the records without saving them.
    func seedDemo(_ list: [ListenRecord]) { records = list; reindex() }
}

extension LibraryStore {
    func merge(_ archive: LibraryArchive) {
        var merged = tracks
        var index = byId
        for song in archive.tracks ?? [] {
            if let i = index[song.id] {
                merged[i].favorite = merged[i].favorite || song.favorite == true
                merged[i].playCount = max(merged[i].playCount, song.playCount ?? 0)
                if (song.lastPlayedAt ?? 0) > (merged[i].lastPlayedAt ?? 0) {
                    merged[i].lastPlayedAt = song.lastPlayedAt
                    merged[i].lastPositionMs = song.lastPositionMs ?? 0
                }
                continue
            }
            index[song.id] = merged.count
            let art = YouTubeLinks.isVideoId(song.id) ? YouTubeLinks.videoThumbnail(song.id) : LibraryArchive.publicImage(song.thumbnailUrl)
            merged.append(Track(id: song.id, title: song.title ?? song.id, channelName: song.channelName ?? "",
                                channelId: song.channelId, durationSec: song.durationSec ?? -1, thumbnailUrl: art,
                                addedAt: song.addedAt ?? 0, downloadState: .streaming, lastPlayedAt: song.lastPlayedAt,
                                playCount: song.playCount ?? 0, lastPositionMs: song.lastPositionMs ?? 0, favorite: song.favorite ?? false))
        }
        tracks = merged
        reindex()
        var saved = Set(channels.map(\.id))
        for ch in archive.channels ?? [] where YouTubeLinks.isChannelId(ch.id) && saved.insert(ch.id).inserted {
            channels.append(SavedChannel(id: ch.id, name: ch.name ?? ch.id, avatarUrl: LibraryArchive.publicImage(ch.avatarUrl),
                                         addedAt: ch.addedAt ?? 0, autoDownload: ch.autoDownload ?? false))
        }
        var existing = Set(playlists.map { LibraryArchive.ListEntry(name: $0.name, trackIds: $0.trackIds) })
        for list in archive.playlists ?? [] {
            var seen = Set<String>()
            let ids = (list.trackIds ?? []).filter { index[$0] != nil && seen.insert($0).inserted }
            guard existing.insert(.init(name: list.name, trackIds: ids)).inserted else { continue }
            playlists.append(Playlist(id: nextPlaylistId, name: list.name, trackIds: ids, createdAt: list.createdAt ?? 0))
            nextPlaylistId += 1
        }
        persist()
    }
}
