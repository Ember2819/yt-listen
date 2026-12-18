import XCTest
@testable import ListenCore

final class HomeFeedTests: XCTestCase {
    private let base = Track(id: "base", title: "Song", channelName: "Artist", channelId: nil, durationSec: 300, thumbnailUrl: nil,
                             addedAt: 0, downloadState: .done, fileName: "base.m4a", lastPlayedAt: 1, playCount: 1,
                             lastPositionMs: 60_000, favorite: true)

    private func track(_ id: String, _ change: (inout Track) -> Void = { _ in }) -> Track {
        var t = base
        t.id = id
        t.fileName = id + ".m4a"
        change(&t)
        return t
    }

    func testRecentHistoryIsBoundedAndRespectsHiddenTracks() {
        let tracks = (0..<200).map { i in track("\(i)") { $0.lastPlayedAt = Int64(i) } }
        let lists = [Playlist(id: 1, name: "Test", trackIds: ["199", "missing", "28", "4"], createdAt: 0)]
        let home = HomeFeed.make(tracks: tracks, channels: [], playlists: lists, hidden: ["199"])
        XCTAssertEqual(home.shortcuts.map(\.id), ["198", "197", "196", "195", "194"])
        XCTAssertEqual(home.continueListening.count, 10)
        XCTAssertEqual(home.continueListening.first?.id, "198")
        XCTAssertFalse(home.favourites.contains { $0.id == "199" })
        XCTAssertEqual(home.playlists.first?.count, 2)
        XCTAssertEqual(home.playlists.first?.covers.map(\.id), ["28", "4"])
        XCTAssertEqual(home.recent, Array(tracks.prefix(12)))
    }

    func testOfflineNeedsAFileAndResumeSkipsTheEnds() {
        let missing = track("missing") { $0.fileName = nil; $0.lastPositionMs = 1_000 }
        let paused = track("paused") { $0.downloadState = .paused; $0.lastPositionMs = $0.durationSec * 1000 - 1 }
        let home = HomeFeed.make(tracks: [missing, paused, base], channels: [], playlists: [])
        XCTAssertEqual(home.offline, [base])
        XCTAssertEqual(home.continueListening, [base])
        XCTAssertTrue(home.downloads.isEmpty)
    }

    func testFinishedTracksComeFirstAndUndatedPlaysSortLast() {
        let tracks = [
            track("a") { $0.lastPlayedAt = 5 },
            track("b") { $0.lastPlayedAt = 4; $0.lastPositionMs = 0 },
            track("c") { $0.lastPlayedAt = nil; $0.playCount = 2; $0.lastPositionMs = 0; $0.addedAt = 9 },
            track("d") { $0.lastPlayedAt = 3; $0.lastPositionMs = 0 },
        ]
        let lists = [Playlist(id: 1, name: "One", trackIds: ["a"], createdAt: 0), Playlist(id: 2, name: "Two", trackIds: ["b"], createdAt: 0),
                     Playlist(id: 3, name: "Three", trackIds: ["c"], createdAt: 0)]
        let home = HomeFeed.make(tracks: tracks, channels: [], playlists: lists)
        XCTAssertEqual(home.shortcuts.map(\.id), ["b", "d", "c", "a"])
        XCTAssertEqual(home.playlistShortcuts.map(\.id), [1, 2])
        XCTAssertEqual(home.continueListening.map(\.id), ["a"])
    }

    func testSparseHistoryAddsOlderDownloadsWithoutRepeats() {
        let tracks = (0..<12).map { i in track("\(i)") { $0.lastPlayedAt = nil; $0.playCount = 0; $0.lastPositionMs = 0; $0.favorite = i == 4 } }
        let home = HomeFeed.make(tracks: tracks, channels: [], playlists: [])
        XCTAssertEqual(home.shortcuts.map(\.id), ["4", "3", "5", "6", "7", "8"])
    }

    func testAnEmptyPlaylistStillHasAHome() {
        let empty = Playlist(id: 1, name: "New", trackIds: [], createdAt: 0)
        XCTAssertFalse(HomeFeed.make(tracks: [], channels: [], playlists: [empty]).isEmpty)
        XCTAssertEqual(HomeFeed.make(tracks: [], channels: [], playlists: [empty]).playlistShortcuts.count, 1)
        XCTAssertTrue(HomeFeed.make(tracks: [], channels: [], playlists: []).isEmpty)
    }
}
