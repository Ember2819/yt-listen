import Foundation

// The Home screen's shelves, ported from the Android app's ui/home/HomeViewModel.kt (homeState).

struct HomePlaylist: Equatable, Identifiable {
    var playlist: Playlist
    /// Up to four tracks for the cover, in playlist order.
    var covers: [Track]
    /// Tracks that are still in the library.
    var count: Int
    var id: Int64 { playlist.id }
}

struct HomeFeed: Equatable {
    var shortcuts: [Track] = []
    var playlistShortcuts: [HomePlaylist] = []
    var continueListening: [Track] = []
    var downloads: [Track] = []
    var offline: [Track] = []
    var recent: [Track] = []
    var favourites: [Track] = []
    var channels: [SavedChannel] = []
    var playlists: [HomePlaylist] = []
    /// Library tracks, less the hidden ones.
    var trackCount = 0

    var isEmpty: Bool { recent.isEmpty && channels.isEmpty && playlists.isEmpty }

    static let shortcutSlots = 6

    /// [all] arrives most recently added first; each shelf keeps that order for playback.
    static func make(tracks all: [Track], channels: [SavedChannel], playlists: [Playlist], hidden: Set<String> = []) -> HomeFeed {
        let tracks = hidden.isEmpty ? all : all.filter { !hidden.contains($0.id) }
        var byId: [String: Track] = [:]
        if !playlists.isEmpty {
            byId.reserveCapacity(tracks.count)
            for t in tracks where byId[t.id] == nil { byId[t.id] = t }
        }
        let collections = playlists.map { p -> HomePlaylist in
            var covers: [Track] = []
            var count = 0
            for id in p.trackIds {
                guard let t = byId[id] else { continue }
                count += 1
                if covers.count < 4 { covers.append(t) }
            }
            return HomePlaylist(playlist: p, covers: covers, count: count)
        }
        var playlistShortcuts = Array(collections.filter { $0.count > 0 }.prefix(2))
        if playlistShortcuts.isEmpty { playlistShortcuts = Array(collections.prefix(2)) }
        let slots = shortcutSlots - playlistShortcuts.count
        let resume = lastHeard(tracks, limit: 10) { $0.isResumable }
        let offline = tracks.filter(\.isDownloaded)
        // Finished tracks first here: incomplete ones already have their own resume shelf.
        let history = lastHeard(tracks, limit: slots + resume.count) { $0.lastPlayedAt != nil || $0.playCount > 0 }
        var seen = Set<String>()
        var shortcuts: [Track] = []
        func take(_ list: [Track], where include: (Track) -> Bool = { _ in true }) {
            for t in list where shortcuts.count < slots && include(t) && seen.insert(t.id).inserted { shortcuts.append(t) }
        }
        take(history) { !$0.isResumable }
        take(offline) { $0.favorite && !$0.isResumable }
        take(history)
        take(Array(offline.dropFirst(3)))
        return HomeFeed(
            shortcuts: shortcuts,
            playlistShortcuts: playlistShortcuts,
            continueListening: resume,
            downloads: tracks.filter { $0.downloadState != .done && $0.downloadState != .paused },
            offline: offline,
            recent: Array(tracks.prefix(12)),
            favourites: tracks.filter(\.favorite),
            channels: channels,
            playlists: collections,
            trackCount: tracks.count
        )
    }

    /// The most recently heard tracks, newest first. Keeps only [limit], even across thousands of played tracks.
    static func lastHeard(_ tracks: [Track], limit: Int, include: (Track) -> Bool) -> [Track] {
        guard limit > 0 else { return [] }
        func before(_ a: Track, _ b: Track) -> Bool { // a heard more recently than b
            let la = a.lastPlayedAt ?? .min, lb = b.lastPlayedAt ?? .min
            if la != lb { return la > lb }
            if a.addedAt != b.addedAt { return a.addedAt > b.addedAt }
            return a.id > b.id
        }
        var top: [Track] = []
        top.reserveCapacity(limit + 1)
        for t in tracks where include(t) {
            if top.count == limit, let last = top.last, !before(t, last) { continue }
            let at = top.firstIndex { before(t, $0) } ?? top.count
            top.insert(t, at: at)
            if top.count > limit { top.removeLast() }
        }
        return top
    }
}

extension Track {
    static let resumeMarginMs: Int64 = 15_000

    /// Stopped part-way: past the first and before the last 15 seconds.
    var isResumable: Bool {
        lastPositionMs > Track.resumeMarginMs && (durationSec <= 0 || lastPositionMs < durationSec * 1000 - Track.resumeMarginMs)
    }
}
