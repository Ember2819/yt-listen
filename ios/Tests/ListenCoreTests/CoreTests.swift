import XCTest
@testable import ListenCore

final class LinkTests: XCTestCase {
    func testYouTubeLinks() {
        XCTAssertEqual(YouTubeLinks.playlistID("https://music.youtube.com/playlist?list=PL1234567890"), "PL1234567890")
        XCTAssertNil(YouTubeLinks.playlistID("https://youtube.com/watch?v=abcdefghijk&list=PL1234567890"))
        XCTAssertEqual(Lyric.parse("[00:12.50][00:03.2]line").compactMap(\.time), [3200, 12500])
        XCTAssertEqual(Lyric.parse("one\ntwo").map(\.text), ["one", "two"])
        XCTAssertFalse(YouTubeLinks.isVideoId("abcdefghijk\n"))
        XCTAssertFalse(SoundCloudID.isTrack("sc.band." + String(repeating: "x", count: 200)))
        XCTAssertEqual(YouTubeLinks.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1"), .video("dQw4w9WgXcQ"))
        XCTAssertEqual(YouTubeLinks.parse("look youtu.be/dQw4w9WgXcQ?si=x."), .video("dQw4w9WgXcQ"))
        XCTAssertEqual(YouTubeLinks.parse("https://youtube.com/shorts/dQw4w9WgXcQ"), .video("dQw4w9WgXcQ"))
        XCTAssertEqual(YouTubeLinks.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ"), .video("dQw4w9WgXcQ"))
        XCTAssertEqual(YouTubeLinks.parse("https://www.youtube.com/@RickAstleyYT"), .channel(.handle("RickAstleyYT")))
        XCTAssertEqual(YouTubeLinks.parse("UCuAXFkgsw1L7xaCfnd5JJOw"), .channel(.id("UCuAXFkgsw1L7xaCfnd5JJOw")))
        XCTAssertEqual(YouTubeLinks.parse("https://www.youtube.com/channel/UCuAXFkgsw1L7xaCfnd5JJOw/videos"), .channel(.id("UCuAXFkgsw1L7xaCfnd5JJOw")))
        XCTAssertNil(YouTubeLinks.parse("lofi hip hop"))
        XCTAssertNil(YouTubeLinks.parse("https://example.com/watch?v=dQw4w9WgXcQ"))
        let c = YouTubeLinks.collection("Road trip\nhttps://www.youtube.com/watch_videos?video_ids=dQw4w9WgXcQ,jNQXAC9IVRw")
        XCTAssertEqual(c, YouTubeLinks.Collection(name: "Road trip", ids: ["dQw4w9WgXcQ", "jNQXAC9IVRw"]))
        XCTAssertNil(YouTubeLinks.collection("https://youtu.be/dQw4w9WgXcQ"))
    }

    func testMusicLinks() {
        XCTAssertEqual(MusicLinks.findWithService("https://www.pandora.com/playlist/PL:562949965221902:1749433530")?.0, .pandora)
        XCTAssertEqual(MusicLinks.findWithService("spotify:track:4cOdK2wGLETKBW3PvgPWqT")?.0, .spotify)
        XCTAssertEqual(SpotifyLinks.parse("https://open.spotify.com/intl-de/track/4cOdK2wGLETKBW3PvgPWqT?si=1"), SpotifyLinks.Ref(kind: .track, id: "4cOdK2wGLETKBW3PvgPWqT"))
        XCTAssertNil(MusicLinks.find("hello there"))
        XCTAssertNil(MusicLinks.find("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        let track = SoundCloudLinks.Ref(kind: .track, url: "https://soundcloud.com/rick-astley-official/never-gonna-give-you-up")
        XCTAssertEqual(SoundCloudLinks.parse("https://soundcloud.com/rick-astley-official/never-gonna-give-you-up"), track)
        XCTAssertEqual(SoundCloudLinks.parse("https://m.soundcloud.com/rick-astley-official/never-gonna-give-you-up?utm_source=clipboard&si=abc"), track)
        XCTAssertEqual(SoundCloudLinks.parse("Listen: soundcloud.com/rick-astley-official/never-gonna-give-you-up."), track)
        XCTAssertEqual(SoundCloudLinks.parse("https://soundcloud.com/rick-astley-official/tracks")?.kind, .artist)
        XCTAssertNil(SoundCloudLinks.parse("https://on.soundcloud.com/AbC123"))
        XCTAssertEqual(SoundCloudLinks.find("hear this https://on.soundcloud.com/AbC123!"), "https://on.soundcloud.com/AbC123")
        XCTAssertEqual(SoundCloudLinks.track(title: "Pegboard Nerds - Hero", uploader: "Monstercat", durationSec: 240), MusicTrack(title: "Hero", artists: ["Pegboard Nerds"], durationMs: 240_000))
        XCTAssertEqual(SoundCloudLinks.track(title: "Pegboard Nerds - Hero", uploader: "Pegboard Nerds", durationSec: 0), MusicTrack(title: "Hero", artists: ["Pegboard Nerds"], durationMs: -1))
        XCTAssertEqual(PandoraLinks.parse("https://www.pandora.com/artist/rick-astley/3-originals/ALq7vf6xVpJtgmm")?.kind, .album)
        XCTAssertEqual(PandoraLinks.parse("https://www.pandora.com/artist/sza/ARlwggXgwmp2hnq")?.kind, .artist)
        XCTAssertNil(PandoraLinks.parse("https://www.pandora.com/station/play/1905171527744266012"))
        XCTAssertEqual(PandoraClient.jsonObjectAt(#"{"a":"} { ]","b":{"c":[1,2]}} tail"#), #"{"a":"} { ]","b":{"c":[1,2]}}"#)
        XCTAssertNil(PandoraClient.jsonObjectAt(#"{"unclosed":1"#))
    }

    func testMatcher() {
        let song = MusicTrack(title: "Never Gonna Give You Up", artists: ["Rick Astley"], durationMs: 213_000)
        let right = VideoItem(id: "lYBUbBu4W08", title: "Never Gonna Give You Up", channelName: "Rick Astley - Topic", channelId: nil, durationSec: 214, thumbnailUrl: nil)
        let live = VideoItem(id: "aaaaaaaaaaa", title: "Rick Astley - Never Gonna Give You Up (Live)", channelName: "Fan", channelId: nil, durationSec: 260, thumbnailUrl: nil)
        let other = VideoItem(id: "bbbbbbbbbbb", title: "Together Forever", channelName: "Rick Astley", channelId: nil, durationSec: 213, thumbnailUrl: nil)
        XCTAssertEqual(TrackMatcher.best(song, [live, other, right])?.id, "lYBUbBu4W08")
        XCTAssertNil(TrackMatcher.best(song, [other]))
        XCTAssertEqual(TrackMatcher.coreTitle("Yesterday - Remastered 2009"), "Yesterday")
        XCTAssertEqual(TrackMatcher.mainTitle("International Love - Jump Smokers Mix"), "International Love")
    }

    func testParsingHelpers() {
        XCTAssertEqual(parseCount("4.57M subscribers"), 4_570_000)
        XCTAssertEqual(parseCount("27K views"), 27_000)
        XCTAssertEqual(parseCount("1,234,567 views"), 1_234_567)
        XCTAssertEqual(parseCount("No views"), 0)
        XCTAssertEqual(parseClock("1:13:02"), 4382)
        XCTAssertNil(parseClock("LIVE"))
    }

    func testReleases() {
        XCTAssertEqual(Releases.parseRepo("https://github.com/Ember2819/yt-listen/releases"), "Ember2819/yt-listen")
        XCTAssertEqual(Releases.parseRepo("Ember2819/yt-listen"), "Ember2819/yt-listen")
        XCTAssertNil(Releases.parseRepo("nonsense"))
        XCTAssertEqual(Releases.compare("1.3.0", "1.2.9"), 1)
        XCTAssertEqual(Releases.compare("1.3.0", "1.3.0-beta.2"), 1)
        XCTAssertEqual(Releases.compare("v1.3.0-beta.10", "1.3.0-beta.2"), 1)
        XCTAssertEqual(Releases.compare("1.3", "1.3.0"), 0)
    }

    func testStats() {
        let min: Int64 = 60_000
        func r(_ day: Int64, _ id: String, _ ms: Int64, plays: Int = 1, channel: String = "ch") -> ListenRecord {
            ListenRecord(day: day, trackId: id, title: id.uppercased(), channelName: channel, listenedMs: ms, plays: plays)
        }
        XCTAssertTrue(ListeningStats.from([], today: 100).isEmpty)
        let s = ListeningStats.from([r(80, "b", 30 * min), r(98, "c", 20 * min, channel: "other"), r(100, "a", 10 * min), r(100, "a", 5 * min)], today: 100)
        XCTAssertEqual(s.totalMs, 65 * min)
        XCTAssertEqual(s.todayMs, 15 * min)
        XCTAssertEqual(s.weekMs, 35 * min)
        XCTAssertEqual(s.plays, 4)
        XCTAssertEqual(s.distinctTracks, 3)
        XCTAssertEqual(s.firstDay, 80)
        XCTAssertEqual(s.lastDays.count, 14)
        XCTAssertEqual(s.lastDays.last, 15 * min)
        let streak = ListeningStats.from([r(98, "a", 2 * min), r(99, "a", 2 * min), r(100, "a", 2 * min), r(95, "a", 2 * min)], today: 100)
        XCTAssertEqual(streak.currentStreak, 3)
        XCTAssertEqual(streak.longestStreak, 3)
        XCTAssertEqual(ListeningStats.from([r(100, "a", 30_000)], today: 100).currentStreak, 0)
    }
}

final class ArchiveTests: XCTestCase {
    func testSparseAndroidArchive() throws {
        let data = Data(#"{"format":"dev.ytlisten.library","version":1,"tracks":[{"id":"abcdefghijk"}],"playlists":[{"name":"Empty"}]}"#.utf8)
        var archive = try JSONDecoder().decode(LibraryArchive.self, from: data)
        try archive.validate()
        XCTAssertEqual(archive.playlists?.first?.name, "Empty")
        archive.version = 2
        XCTAssertThrowsError(try archive.validate())
        archive.version = 1
        archive.tracks?[0].id = "../unsafe"
        XCTAssertThrowsError(try archive.validate())
    }

    func testPrivateArtworkExcluded() throws {
        let song = Track(id: "nd.123", title: "Song", channelName: "Artist", durationSec: 200,
                         thumbnailUrl: "https://private.example/art?token=secret", addedAt: 1,
                         downloadState: .done, fileName: "secret.mp3", favorite: true)
        let archive = LibraryArchive(tracks: [song], playlists: [], channels: [])
        let encoded = try JSONEncoder().encode(archive)
        XCTAssertFalse(String(decoding: encoded, as: UTF8.self).contains("secret"))
        XCTAssertEqual(archive.tracks?.first?.favorite, true)
    }

    #if canImport(zlib)
    func testGzipAndTruncation() throws {
        let data = Data("Listen".utf8)
        let compressed = try Gzip.transform(data, writing: true)
        XCTAssertEqual(Array(compressed.prefix(2)), [31, 139])
        XCTAssertEqual(try Gzip.transform(compressed, writing: false), data)
        XCTAssertThrowsError(try Gzip.transform(compressed.dropLast(), writing: false))
    }
    #endif
}
