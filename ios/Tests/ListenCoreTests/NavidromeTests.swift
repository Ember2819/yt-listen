import XCTest
@testable import ListenCore

/// Answers Subsonic calls from canned JSON, keyed by method, and records what was asked.
private final class FakeTransport: NavidromeTransport, @unchecked Sendable {
    private let lock = NSLock()
    var replies: [String: String]
    var status = 200
    private(set) var urls: [URL] = []
    private(set) var writes = 0

    init(_ replies: [String: String]) { self.replies = replies }

    func get(_ url: URL, write: Bool) async throws -> (Data, Int) { answer(url, write) }

    private func answer(_ url: URL, _ write: Bool) -> (Data, Int) {
        lock.lock(); defer { lock.unlock() }
        urls.append(url)
        if write { writes += 1 }
        let body = replies[url.lastPathComponent] ?? #"{"subsonic-response":{"status":"failed","error":{"code":70,"message":"nope"}}}"#
        return (Data(body.utf8), status)
    }

    var methods: [String] { lock.lock(); defer { lock.unlock() }; return urls.map { $0.lastPathComponent } }
}

private func ok(_ inner: String = "") -> String {
    #"{"subsonic-response":{"status":"ok","version":"1.16.1""# + (inner.isEmpty ? "" : "," + inner) + "}}"
}

private func query(_ url: URL) -> [String: [String]] {
    var out: [String: [String]] = [:]
    for item in URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? [] { out[item.name, default: []].append(item.value ?? "") }
    return out
}

private struct SeededRNG: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 { state = state &* 6364136223846793005 &+ 1442695040888963407; return state }
}

final class NavidromeTests: XCTestCase {
    let account = NavidromeAccount.withToken(url: "https://music.example.com", user: "ann", password: "sesame", salt: "c19b2d")

    func testIds() {
        let id = NavidromeId.of("4nmqWTyZ9dQ9y5BtF7u2xV")!
        XCTAssertEqual(id, "nd.4nmqWTyZ9dQ9y5BtF7u2xV")
        XCTAssertTrue(NavidromeId.isSong(id))
        XCTAssertEqual(NavidromeId.songId(id), "4nmqWTyZ9dQ9y5BtF7u2xV")
        XCTAssertFalse(YouTubeLinks.isVideoId(id))
        XCTAssertFalse(NavidromeId.isSong("dQw4w9WgXcQ"))
        XCTAssertFalse(NavidromeId.isSong("nd."))
        XCTAssertNil(NavidromeId.of("../etc"))
        XCTAssertNil(NavidromeId.of("a/b"))
        XCTAssertNil(NavidromeId.of(String(repeating: "a", count: 121)))
        XCTAssertFalse(NavidromeId.isShareable(id))
        XCTAssertTrue(NavidromeId.isShareable("dQw4w9WgXcQ"))
    }

    func testNormalizeUrl() {
        XCTAssertEqual(Subsonic.normalizeUrl("music.example.com"), "https://music.example.com")
        XCTAssertEqual(Subsonic.normalizeUrl(" https://music.example.com/ "), "https://music.example.com")
        XCTAssertEqual(Subsonic.normalizeUrl("https://music.example.com/app/#/album/123"), "https://music.example.com")
        XCTAssertEqual(Subsonic.normalizeUrl("https://example.com/navidrome/rest"), "https://example.com/navidrome")
        XCTAssertEqual(Subsonic.normalizeUrl("192.168.1.20:4533"), "http://192.168.1.20:4533")
        XCTAssertEqual(Subsonic.normalizeUrl("nas.local:4533/app/"), "http://nas.local:4533")
        XCTAssertEqual(Subsonic.normalizeUrl("nas:4533"), "http://nas:4533")
        XCTAssertEqual(Subsonic.normalizeUrl("100.101.1.2"), "http://100.101.1.2")
        XCTAssertEqual(Subsonic.normalizeUrl("music.example.com:8443"), "https://music.example.com:8443")
        XCTAssertEqual(Subsonic.normalizeUrl("https://Music.Example.com:443/"), "https://music.example.com")
        XCTAssertEqual(Subsonic.normalizeUrl("https://ann:secret@music.example.com"), "https://music.example.com")
        XCTAssertNil(Subsonic.normalizeUrl(""))
        XCTAssertNil(Subsonic.normalizeUrl("not an address"))
        XCTAssertNil(Subsonic.normalizeUrl("ftp://music.example.com"))
    }

    func testSigning() {
        XCTAssertEqual(MD5.hex(Array("".utf8)), "d41d8cd98f00b204e9800998ecf8427e")
        XCTAssertEqual(MD5.hex(Array("The quick brown fox jumps over the lazy dog".utf8)), "9e107d9d372bb6826bd81d3542a419d6")
        // The Subsonic API documentation's own example.
        XCTAssertEqual(NavidromeAccount.withToken(url: "x", user: "u", password: "sesame", salt: "c19b2d").token, "26719a1196d2a940705a59634eb18eab")
        XCTAssertEqual(Subsonic.randomSalt().count, 16)
        XCTAssertNotEqual(Subsonic.randomSalt(), Subsonic.randomSalt())

        let url = account.endpoint("ping")!
        let q = query(url)
        XCTAssertEqual(url.path, "/rest/ping")
        XCTAssertEqual(q["u"], ["ann"])
        XCTAssertEqual(q["s"], ["c19b2d"])
        XCTAssertNil(q["p"])
        XCTAssertEqual(q["f"], ["json"])
        XCTAssertFalse(url.absoluteString.contains("sesame"))

        let fallback = NavidromeAccount.withPassword(url: "https://music.example.com", user: "ann", password: "sesame")
        XCTAssertEqual(query(fallback.endpoint("ping")!)["p"], ["enc:736573616d65"])

        // Values with +, & and non-ASCII text survive.
        let search = account.endpoint("search3", [("query", "Simon + Garfunkel & Sigur Rós")])!
        XCTAssertTrue(search.absoluteString.contains("query=Simon%20%2B%20Garfunkel%20%26%20Sigur%20R%C3%B3s"))
        XCTAssertEqual(query(search)["query"], ["Simon + Garfunkel & Sigur Rós"])
    }

    func testNoSecretsInDescriptionsOrArt() {
        for text in [String(describing: account), String(reflecting: account), "\(account)", dump(account, to: "")] {
            XCTAssertFalse(text.contains(account.token), text)
            XCTAssertFalse(text.contains(account.salt), text)
        }
        let ref = NavidromeArt.ref("al-1/2 x", size: 600, fingerprint: account.fingerprint)!
        XCTAssertTrue(ref.hasPrefix("nd-art:"))
        XCTAssertFalse(ref.contains(account.token))
        let signed = NavidromeArt.url(ref, account: account)!
        XCTAssertEqual(query(signed)["id"], ["al-1/2 x"])
        XCTAssertEqual(query(signed)["size"], ["600"])
        XCTAssertEqual(signed.path, "/rest/getCoverArt")
        let other = NavidromeAccount.withToken(url: "https://other.example.com", user: "ann", password: "sesame")
        XCTAssertNil(NavidromeArt.url(ref, account: other))
        // Signing in again (a new salt) keeps the references valid.
        let again = NavidromeAccount.withToken(url: "https://music.example.com", user: "ann", password: "sesame")
        XCTAssertNotNil(NavidromeArt.url(ref, account: again))
        XCTAssertNil(NavidromeArt.parse("nd-art:x:abc:id"))
    }

    func testParsing() {
        let body = ok(#"""
        "album":{"id":"a1","name":"Blue","artist":"Joni","year":1971,"songCount":2,"duration":2100,"coverArt":"al-a1",
          "song":[{"id":"s1","title":"All I Want","artist":"Joni","duration":214,"coverArt":"al-a1"},
                  {"id":"s2","title":"My Old Man","artist":"Joni","duration":215,"albumId":"a1"},
                  {"id":"v1","title":"Clip","isVideo":true},
                  {"id":"../x","title":"Bad id"}]}
        """#)
        let r = try! Subsonic.response(JSON.parse(body))
        let fp = account.fingerprint
        let album = Subsonic.album(r["album"], fingerprint: fp)!
        XCTAssertEqual(album.name, "Blue")
        XCTAssertEqual(album.year, 1971)
        let songs = Subsonic.songs(r["album"], "song", fingerprint: fp)
        XCTAssertEqual(songs.map(\.id), ["nd.s1", "nd.s2"])
        XCTAssertEqual(songs[0].channelName, "Joni")
        XCTAssertEqual(NavidromeArt.parse(songs[1].thumbnailUrl!)?.coverId, "a1")

        // A lone item sent as an object.
        let lone = JSON.parse(#"{"playlist":{"id":"p1","name":"Mix","songCount":3}}"#)!
        XCTAssertEqual(Subsonic.playlists(lone, "playlist", fingerprint: fp).map(\.id), ["p1"])

        XCTAssertThrowsError(try Subsonic.response(JSON.parse(#"{"subsonic-response":{"status":"failed","error":{"code":40}}}"#))) {
            XCTAssertEqual($0 as? NavidromeError, NavidromeError(40, "Wrong username or password"))
        }
        XCTAssertThrowsError(try Subsonic.response(JSON.parse("<html></html>"))) { XCTAssertEqual($0 as? NavidromeError, .notAServer) }
    }

    func testStreamPlan() {
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "mp3", contentType: "audio/mpeg", bitRateKbps: 320, quality: .best), .raw)
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "flac", contentType: "audio/flac", bitRateKbps: 900, quality: .best), .mp3(kbps: 320))
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "opus", contentType: "audio/ogg", bitRateKbps: 128, quality: .best), .mp3(kbps: 320))
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "m4a", contentType: "audio/mp4", bitRateKbps: 256, quality: .balanced), .raw)
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "mp3", contentType: "audio/mpeg", bitRateKbps: 320, quality: .balanced), .mp3(kbps: 192))
        XCTAssertEqual(NavidromeStreamPlan.choose(suffix: "mp3", contentType: nil, bitRateKbps: 96, quality: .dataSaver), .mp3(kbps: 128))
    }

    func testMixSequencing() {
        func song(_ id: String, _ artist: String) -> VideoItem {
            VideoItem(id: "nd." + id, title: id, channelName: artist, channelId: nil, durationSec: 100, thumbnailUrl: nil)
        }
        let a = (0..<20).map { song("a\($0)", "A") }
        let b = (0..<20).map { song("b\($0)", "B") }
        let c = (0..<3).map { song("c\($0)", "C") } + [song("a1", "A"), VideoItem(id: "dQw4w9WgXcQ", title: "yt", channelName: "Y", channelId: nil, durationSec: 1, thumbnailUrl: nil)]
        var rng = SeededRNG(state: 7)
        let mix = NavidromeMix.sequence([a, b, c, []], using: &rng)
        XCTAssertEqual(mix.count, NavidromeMix.size)
        XCTAssertEqual(Set(mix.map(\.id)).count, mix.count)
        XCTAssertTrue(mix.allSatisfy { NavidromeId.isSong($0.id) })
        for i in 1..<mix.count { XCTAssertNotEqual(mix[i].channelName, mix[i - 1].channelName, "artists spaced out at \(i)") }
        XCTAssertEqual(NavidromeMix.sequence([[]]).count, 0)
    }

    func testClientConnectBrowseStreamAndSave() async throws {
        let transport = FakeTransport([
            "ping": ok(),
            "getAlbumList2": ok(#""albumList2":{"album":[{"id":"a1","name":"Blue","artist":"Joni"}]}"#),
            "getAlbum": ok(#""album":{"id":"a1","name":"Blue","song":[{"id":"s1","title":"One","artist":"X"},{"id":"s2","title":"Two","artist":"Y"}]}"#),
            "getSong": ok(#""song":{"id":"s1","title":"One","artist":"X","suffix":"flac","contentType":"audio/flac","bitRate":900,"size":30000000,"duration":200}"#),
            "createPlaylist": ok(),
            "scrobble": ok(),
        ])
        let vault = NavidromeMemoryVault()
        let client = NavidromeClient(vault: vault, transport: transport)
        let server = try await client.connect(url: "music.example.com/", user: " ann ", password: "sesame")
        XCTAssertEqual(server, NavidromeServer(url: "https://music.example.com", user: "ann", name: "music.example.com"))
        let stored = vault.load()!
        XCTAssertEqual(stored.user, "ann")
        XCTAssertFalse(String(data: try JSONEncoder().encode(stored), encoding: .utf8)!.contains("sesame"))

        let albums = try await client.albums(.newest)
        XCTAssertEqual(albums.map(\.id), ["a1"])

        let mix = try await client.mix(.fresh, server: server)
        XCTAssertEqual(Set(mix.map(\.id)), ["nd.s1", "nd.s2"])

        let stream = try await client.stream("nd.s1", quality: .best)
        let q = query(URL(string: stream.url)!)
        XCTAssertNil(q["expire"])
        XCTAssertEqual(q["format"], ["mp3"])
        XCTAssertEqual(q["maxBitRate"], ["320"])
        XCTAssertEqual(stream.ext, "mp3")
        XCTAssertEqual(stream.backend, "Navidrome")
        XCTAssertTrue(NavidromeArt.isRef(stream.thumbnailUrl!))
        let lifetime = stream.expiresAt.timeIntervalSinceNow
        XCTAssertTrue(lifetime > 25 * 60 && lifetime < 35 * 60, "\(lifetime)")
        let streamError: Error? = await { do { _ = try await client.stream("dQw4w9WgXcQ", quality: .best); return nil } catch { return error } }()
        XCTAssertNotNil(streamError as? NavidromeError)

        try await client.saveMix(server: server, name: " Fresh finds ", songIds: mix.map(\.id))
        let save = transport.urls.last!
        XCTAssertEqual(save.lastPathComponent, "createPlaylist")
        XCTAssertEqual(query(save)["name"], ["Fresh finds"])
        XCTAssertEqual(Set(query(save)["songId"]!), ["s1", "s2"])
        XCTAssertEqual(transport.writes, 1)

        let other = NavidromeServer(url: "https://other.example.com", user: "ann", name: "other.example.com")
        do { try await client.saveMix(server: other, name: "x", songIds: ["nd.s1"]); XCTFail("saved to another server") }
        catch { XCTAssertEqual(error as? NavidromeError, .serverChanged) }

        await client.scrobble("nd.s1")
        XCTAssertEqual(query(transport.urls.last!)["submission"], ["true"])

        let artRef = mix[0].thumbnailUrl!
        let art = await client.artURL(artRef)
        XCTAssertEqual(art?.path, "/rest/getCoverArt")

        _ = try await client.connect(url: other.url, user: other.user, password: "second")
        let count = transport.urls.count
        do { _ = try await client.stream("nd.s1", quality: .best, artwork: artRef); XCTFail("streamed on another server") }
        catch { XCTAssertEqual(error as? NavidromeError, .serverChanged) }
        await client.scrobble("nd.s1", artwork: artRef)
        XCTAssertEqual(transport.urls.count, count)
        await client.disconnect()
        XCTAssertNil(vault.load())
        let signedOutArt = await client.artURL(artRef)
        XCTAssertNil(signedOutArt)
        do { _ = try await client.albums(.newest); XCTFail("browsed while signed out") }
        catch { XCTAssertEqual(error as? NavidromeError, .notSignedIn) }
    }

    func testClientFallsBackToPasswordAndMapsErrors() async throws {
        let transport = FakeTransport(["ping": #"{"subsonic-response":{"status":"failed","error":{"code":41,"message":"no tokens"}}}"#])
        let client = NavidromeClient(vault: NavidromeMemoryVault(), transport: transport)
        do { _ = try await client.connect(url: "nas:4533", user: "ann", password: "pw"); XCTFail() } catch {
            XCTAssertEqual((error as? NavidromeError)?.code, 41)
        }
        XCTAssertEqual(transport.methods, ["ping", "ping"])
        XCTAssertNotNil(query(transport.urls[1])["p"])
        XCTAssertTrue(transport.urls[1].absoluteString.hasPrefix("http://nas:4533/rest/ping"))

        transport.replies["ping"] = ok()
        transport.status = 401
        do { _ = try await client.connect(url: "nas:4533", user: "ann", password: "pw"); XCTFail() } catch {
            XCTAssertEqual((error as? NavidromeError)?.code, 40)
            XCTAssertFalse(String(describing: error).contains("rest/"), "errors never carry the signed address")
        }
    }
}

private func dump<T>(_ value: T, to _: String) -> String {
    var out = ""
    Swift.dump(value, to: &out)
    return out
}
