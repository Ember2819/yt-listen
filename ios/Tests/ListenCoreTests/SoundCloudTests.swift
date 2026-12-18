import XCTest
@testable import ListenCore

final class SoundCloudTests: XCTestCase {
    private let track = "sc.forss.flickermood"

    func testIdsRoundTripThroughLinks() {
        XCTAssertEqual(SoundCloudLinks.trackId("https://soundcloud.com/Forss/flickermood?si=1"), track)
        XCTAssertEqual(SoundCloudID.url(track), "https://soundcloud.com/forss/flickermood")
        XCTAssertNil(SoundCloudID.url("dQw4w9WgXcQ"))
        XCTAssertTrue(SoundCloudID.isTrack("sc.ab.cdefg"))
        for id in ["dQw4w9WgXcQ", "sc.forss", "sc.a/b.c", "sc.a.b.c", "../x", "SC.a.b", "sc.a.b\n"] {
            XCTAssertFalse(SoundCloudID.isTrack(id), id)
        }
        XCTAssertNil(SoundCloudID.of("a", String(repeating: "b", count: 250)))
        XCTAssertEqual(SoundCloudID.of("Forss", "FlickerMood"), track)
    }

    func testOnlyPublicTrackPagesHaveIds() {
        for url in [nil, "https://soundcloud.com/forss", "https://soundcloud.com/forss/sets/soulhack", "https://soundcloud.com/forss/secret/s-AbC"] {
            XCTAssertNil(SoundCloudLinks.trackId(url), url ?? "nil")
        }
        let found = SoundCloudLinks.tracks("a https://soundcloud.com/forss/flickermood b soundcloud.com/forss/sets/x c https://soundcloud.com/a/b")
        XCTAssertEqual(found.map { $0.1 }, [track, "sc.a.b"])
        XCTAssertEqual(found.first?.0, 2)
    }

    func testLinks() {
        let set = SoundCloudLinks.Ref(kind: .playlist, url: "https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2")
        XCTAssertEqual(SoundCloudLinks.parse("https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2?si=1"), set)
        let artist = SoundCloudLinks.Ref(kind: .artist, url: "https://soundcloud.com/rick-astley-official")
        XCTAssertEqual(SoundCloudLinks.parse("https://soundcloud.com/rick-astley-official"), artist)
        XCTAssertEqual(SoundCloudLinks.parse("https://soundcloud.com/rick-astley-official/popular-tracks"), artist)
        for url in ["https://soundcloud.com/discover", "https://soundcloud.com/search?q=rick", "https://soundcloud.com/rick-astley-official/likes",
                    "https://soundcloud.com/rick-astley-official/sets", "https://soundcloud.com/rick-astley-official/secret-song/s-AbCdEf",
                    "https://example.com/soundcloud.com"] {
            XCTAssertNil(SoundCloudLinks.parse(url), url)
        }
        XCTAssertEqual(SoundCloudLinks.shortLink("hear this on.soundcloud.com/AbC123"), "https://on.soundcloud.com/AbC123")
        XCTAssertEqual(MusicLinks.findWithService("try https://soundcloud.com/artist/song or https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT")?.0, .soundcloud)
        XCTAssertEqual(SoundCloudLinks.track(title: "Never Gonna Give You Up - Pianoforte Version", uploader: "Rick Astley", durationSec: 200),
                       MusicTrack(title: "Never Gonna Give You Up - Pianoforte Version", artists: ["Rick Astley"], durationMs: 200_000))
    }

    private func t(_ preset: String, _ proto: String, _ mime: String, snipped: Bool = false, quality: String = "sq") -> SoundCloudBackend.Transcoding {
        SoundCloudBackend.Transcoding(url: "https://api-v2.soundcloud.com/media/\(preset)/\(proto)", preset: preset, protocol: proto, mime: mime, quality: quality, snipped: snipped)
    }

    func testPicksAPlayableStream() {
        let mp3Hls = t("mp3_1_0", "hls", "audio/mpeg")
        let mp3 = t("mp3_0_0", "progressive", "audio/mpeg")
        let aac = t("aac_160k", "hls", #"audio/mp4; codecs="mp4a.40.2""#)
        let opus = t("opus_0_0", "hls", #"audio/ogg; codecs="opus""#)
        func pick(_ q: AudioQuality, _ s: SoundCloudBackend.Transcoding...) -> String? { SoundCloudBackend.pick(s, quality: q)?.url }
        XCTAssertEqual(pick(.best, opus, mp3Hls, mp3, aac), aac.url)
        XCTAssertEqual(pick(.best, mp3Hls, mp3), mp3.url)
        XCTAssertEqual(pick(.dataSaver, opus, mp3Hls, mp3, aac), mp3.url)
        XCTAssertEqual(pick(.balanced, opus, mp3Hls, aac), mp3Hls.url)
        XCTAssertNil(pick(.best, opus))
        let abr = t("abr_sq", "hls", "audio/mpegurl")
        XCTAssertEqual(abr.codecMime, "audio/mp4")
        XCTAssertEqual(pick(.best, abr, aac), aac.url)
        XCTAssertNil(pick(.best, t("aac_160k", "ctr-encrypted-hls", "audio/mp4"), t("mp3_0_0", "progressive", "audio/mpeg", snipped: true)))
        XCTAssertEqual(aac.bitrate, 160_000)
        XCTAssertEqual(mp3.fileExt, "mp3")
        XCTAssertEqual(aac.fileExt, "m4a")

        let s = SoundCloudBackend.stream("https://cf-hls-media.sndcdn.com/playlist/x.m3u8?Policy=a", mp3Hls, JSON.parse(Self.trackJson())!)
        XCTAssertEqual(s.ext, "m3u8")
        XCTAssertEqual(s.mimeType, "audio/mpeg")
        XCTAssertEqual(s.title, "Flickermood")
        XCTAssertEqual(s.durationSec, 213)
        XCTAssertLessThan(s.expiresAt.timeIntervalSinceNow, 11 * 60)
        XCTAssertGreaterThan(s.expiresAt.timeIntervalSinceNow, 9 * 60)
        XCTAssertEqual(SoundCloudBackend.stream("https://cf-media.sndcdn.com/x.128.mp3", mp3, JSON.parse(Self.trackJson())!).ext, "mp3")
    }

    static func trackJson(policy: String = "ALLOW", sharing: String = "public", transcodings: String? = nil) -> String {
        let tc = transcodings ?? """
        [{"url":"https://api-v2.soundcloud.com/media/soundcloud:tracks:1/a/stream/hls","preset":"mp3_1_0","snipped":false,"quality":"sq","format":{"protocol":"hls","mime_type":"audio/mpeg"}},
         {"url":"https://api-v2.soundcloud.com/media/soundcloud:tracks:1/b/stream/hls","preset":"opus_0_0","snipped":false,"quality":"sq","format":{"protocol":"hls","mime_type":"audio/ogg; codecs=\\"opus\\""}}]
        """
        return """
        {"kind":"track","id":1,"title":"Flickermood","permalink_url":"https://soundcloud.com/forss/flickermood","full_duration":213400,"duration":213400,
         "artwork_url":"https://i1.sndcdn.com/artworks-000067273316-smsiqx-large.jpg","user":{"username":"Forss","avatar_url":"https://i1.sndcdn.com/avatars-x-large.jpg"},
         "policy":"\(policy)","sharing":"\(sharing)","streamable":true,"track_authorization":"abc","playback_count":42,"media":{"transcodings":\(tc)}}
        """
    }

    private func reason(_ json: String) -> String? {
        do { _ = try SoundCloudBackend.usable(JSON.parse(json)!); return nil } catch { return (error as? AppError)?.message }
    }

    func testRestrictedTracksFallBack() {
        XCTAssertNil(reason(Self.trackJson()))
        XCTAssertEqual(reason(Self.trackJson(policy: "SNIP")), SoundCloudBackend.Unavailable.goPlus.error.message)
        XCTAssertEqual(reason(Self.trackJson(policy: "BLOCK")), SoundCloudBackend.Unavailable.blocked.error.message)
        let drm = #"[{"url":"https://x/1","preset":"aac_160k","format":{"protocol":"cenc-encrypted-hls","mime_type":"audio/mp4"}}]"#
        XCTAssertEqual(reason(Self.trackJson(transcodings: drm)), SoundCloudBackend.Unavailable.drm.error.message)
        let snip = #"[{"url":"https://x/1","preset":"mp3_0_0","snipped":true,"format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]"#
        XCTAssertEqual(reason(Self.trackJson(transcodings: snip)), SoundCloudBackend.Unavailable.goPlus.error.message)
        XCTAssertEqual(reason(Self.trackJson(transcodings: "[]")), SoundCloudBackend.Unavailable.notStreamable.error.message)
        XCTAssertTrue(SoundCloudBackend.Unavailable.drm.error.message.hasPrefix("unavailable"))

        XCTAssertNil(SoundCloudBackend.directItem(JSON.parse(Self.trackJson(policy: "SNIP"))!))
        XCTAssertNil(SoundCloudBackend.directItem(JSON.parse(Self.trackJson(sharing: "private"))!))
        XCTAssertNil(SoundCloudBackend.directItem(JSON.parse(Self.trackJson(transcodings: drm))!))
    }

    func testDirectItemMetadata() {
        let v = SoundCloudBackend.directItem(JSON.parse(Self.trackJson())!)
        XCTAssertEqual(v?.id, track)
        XCTAssertEqual(v?.title, "Flickermood")
        XCTAssertEqual(v?.channelName, "Forss")
        XCTAssertNil(v?.channelId)
        XCTAssertEqual(v?.durationSec, 213)
        XCTAssertEqual(v?.viewCount, 42)
        XCTAssertEqual(v?.thumbnailUrl, "https://i1.sndcdn.com/artworks-000067273316-smsiqx-t500x500.jpg")
        XCTAssertEqual(SoundCloudBackend.artwork("http://i1.sndcdn.com/avatars-x-large.jpg?1"), "https://i1.sndcdn.com/avatars-x-t500x500.jpg?1")
        XCTAssertNil(SoundCloudBackend.artwork(nil))
    }

    func testHlsRejectsIncompleteOrUnsupportedAudio() {
        let base = URL(string: "https://media.example/playlist.m3u8")!
        func parse(_ text: String) -> SoundCloudHLSPlaylist {
            SoundCloudHLSPlaylist.parse("#EXTM3U\n" + text, base: base)
        }
        XCTAssertNoThrow(try parse("a.mp3\n#EXT-X-ENDLIST").validateForDownload())
        XCTAssertThrowsError(try parse("a.mp3").validateForDownload())
        XCTAssertThrowsError(try parse("#EXT-X-BYTERANGE:20@0\na.mp3\n#EXT-X-ENDLIST").validateForDownload())
        XCTAssertThrowsError(try parse("#EXT-X-MAP:URI=\"a.mp4\"\na.m4s\n#EXT-X-MAP:URI=\"b.mp4\"\nb.m4s\n#EXT-X-ENDLIST").validateForDownload())
        XCTAssertThrowsError(try parse("#EXT-X-SESSION-KEY:METHOD=AES-128\n#EXT-X-STREAM-INF:BANDWIDTH=200\na.m3u8").validateForDownload())
        let master = parse("#EXT-X-STREAM-INF:BANDWIDTH=50000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nhigh.m3u8")
        XCTAssertEqual(master.variants.first, "https://media.example/high.m3u8")
    }

    func testHlsPlaylists() {
        let base = URL(string: "https://cf-hls-media.sndcdn.com/playlist/abc/playlist.m3u8?Policy=x")!
        let mp3 = SoundCloudHLSPlaylist.parse("""
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXTINF:9.98,
        https://cf-hls-media.sndcdn.com/media/0/159660/a.128.mp3?Policy=x
        #EXTINF:9.98,
        https://cf-hls-media.sndcdn.com/media/159660/319320/a.128.mp3?Policy=y
        #EXT-X-ENDLIST
        """, base: base)
        XCTAssertEqual(mp3.segments.count, 2)
        XCTAssertEqual(mp3.container, .mp3)
        XCTAssertFalse(mp3.encrypted)
        XCTAssertFalse(mp3.isMaster)

        let aac = SoundCloudHLSPlaylist.parse("""
        #EXTM3U
        #EXT-X-MAP:URI="init.mp4?k=1"
        #EXT-X-KEY:METHOD=NONE
        #EXTINF:10.0,
        seg-1.m4s
        #EXTINF:10.0,
        /media/seg-2.m4s
        """, base: base)
        XCTAssertEqual(aac.initSegment, "https://cf-hls-media.sndcdn.com/playlist/abc/init.mp4?k=1")
        XCTAssertEqual(aac.segments, ["https://cf-hls-media.sndcdn.com/playlist/abc/seg-1.m4s", "https://cf-hls-media.sndcdn.com/media/seg-2.m4s"])
        XCTAssertEqual(aac.container, .fmp4)
        XCTAssertFalse(aac.encrypted)

        let drm = SoundCloudHLSPlaylist.parse("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:10,\na.m4s\n", base: base)
        XCTAssertTrue(drm.encrypted)

        let master = SoundCloudHLSPlaylist.parse("""
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
        low.m3u8
        #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=150000,BANDWIDTH=165000,CODECS="mp4a.40.2"
        high.m3u8
        """, base: base)
        XCTAssertTrue(master.isMaster)
        XCTAssertEqual(master.variants, ["https://cf-hls-media.sndcdn.com/playlist/abc/high.m3u8", "https://cf-hls-media.sndcdn.com/playlist/abc/low.m3u8"])
        XCTAssertTrue(master.segments.isEmpty)
        XCTAssertEqual(SoundCloudHLSPlaylist.parse("#EXTM3U\n#EXTINF:10,\nx.ts\n", base: base).container, .ts)
    }

    /// `LISTEN_LIVE=1 swift test --filter SoundCloudTests/testLive` hits SoundCloud.
    func testLive() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["LISTEN_LIVE"] == "1", "set LISTEN_LIVE=1 for live tests")
        let entity = try await SoundCloudClient().fetch("https://soundcloud.com/forss/flickermood")
        let song = try XCTUnwrap(entity.tracks.first)
        let direct = try XCTUnwrap(song.direct)
        XCTAssertEqual(direct.id, track)
        let s = try await SoundCloudBackend().resolve(direct.id, quality: .best)
        print("SOUNDCLOUD: \(s.ext) \(s.mimeType) \(s.bitrate)bps \(s.url.prefix(60))")
        XCTAssertTrue(s.url.hasPrefix("https://"))
        if s.ext == "m3u8" {
            let r = try await Http.get(s.url)
            let p = SoundCloudHLSPlaylist.parse(r.text, base: URL(string: s.url)!)
            print("HLS: \(p.container) \(p.segments.count) segments, encrypted \(p.encrypted), master \(p.isMaster)")
            XCTAssertNoThrow(try p.validateForDownload())
            XCTAssertFalse(p.encrypted)
            XCTAssertTrue(p.isMaster || !p.segments.isEmpty)
        }
        let set = try await SoundCloudClient().fetch("https://soundcloud.com/rick-astley-official/sets/whenever-you-need-somebody-2")
        print("SET: \(set.tracks.count) songs, \(set.tracks.filter { $0.direct != nil }.count) direct")
        XCTAssertGreaterThan(set.tracks.count, 10)
    }
}
