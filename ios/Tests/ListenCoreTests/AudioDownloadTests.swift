import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import ListenCore

private func stream(_ host: String = "cdn.example", bytes: Int64 = 10, source: String = "test") -> ResolvedStream {
    ResolvedStream(url: "https://\(host)/audio?key=one%2Btwo", mimeType: "audio/mp4", ext: "m4a", bitrate: 128000,
                   contentLength: bytes, headers: ["User-Agent": "Test Player"], source: source, backend: source)
}

/// Disk-backed responses just like a URLSessionDownloadTask, including HTTP errors.
private func response(_ req: URLRequest, _ status: Int, _ body: String, _ range: String? = nil,
                      mime: String = "audio/mp4") throws -> (URL, URLResponse) {
    let chunk = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try Data(body.utf8).write(to: chunk)
    var headers = ["Content-Type": mime]
    headers["Content-Range"] = range
    return (chunk, HTTPURLResponse(url: req.url!, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers)!)
}

private final class TestBackend: StreamBackend {
    let name: String
    var calls: [AudioQuality] = []
    init(_ name: String) { self.name = name }
    func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream {
        calls.append(quality)
        return stream(source: name)
    }
}

final class AudioDownloadTests: XCTestCase {
    private let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    override func tearDown() {
        AudioDownload.discard(file)
        super.tearDown()
    }

    func testGoogleVideoQueryRangesPreserveSignedURLAndShortLastChunk() async throws {
        var requests: [String] = []
        let downloader = AudioDownload(chunkSize: 4) { req in
            requests.append(req.url!.absoluteString)
            XCTAssertEqual(req.value(forHTTPHeaderField: "User-Agent"), "Test Player")
            XCTAssertNil(req.value(forHTTPHeaderField: "Range"))
            #if !os(Linux)
            XCTAssertFalse(req.allowsCellularAccess)
            XCTAssertFalse(req.allowsExpensiveNetworkAccess)
            #endif
            return try response(req, 200, ["abcd", "efgh", "ij"][requests.count - 1])
        }
        let audio = stream("a.googlevideo.com")
        let bytes = try await downloader.download(audio, to: file, wifiOnly: true)
        XCTAssertEqual(bytes, 10)
        XCTAssertEqual(requests, ["0-3", "4-7", "8-9"].map { audio.url + "&range=" + $0 })
        XCTAssertEqual(try Data(contentsOf: file), Data("abcdefghij".utf8))
        XCTAssertFalse(try String(contentsOf: AudioDownload.metadata(file), encoding: .utf8).contains("key="))
    }

    func testResumeFromLastGoodChunkAfterRejection() async throws {
        var ranges: [String] = []
        let downloader = AudioDownload(chunkSize: 5) { req in
            ranges.append(req.value(forHTTPHeaderField: "Range")!)
            switch ranges.count {
            case 1: return try response(req, 206, "abcde", "bytes 0-4/10")
            case 2: return try response(req, 403, "")
            default: return try response(req, 206, "fghij", "bytes 5-9/10")
            }
        }
        do {
            _ = try await downloader.download(stream(), to: file, wifiOnly: false)
            XCTFail("a rejected range is not a completed file")
        } catch HttpError.status(403, _) {}
        let saved = try await downloader.download(stream(), to: file, wifiOnly: false)
        XCTAssertEqual(saved, 10)
        XCTAssertEqual(ranges, ["bytes=0-4", "bytes=5-9", "bytes=5-9"])
        XCTAssertEqual(try Data(contentsOf: file), Data("abcdefghij".utf8))
    }

    func testUnknownLengthAndTransientRetry() async throws {
        var calls = 0
        let downloader = AudioDownload(chunkSize: 6, retryDelay: 0) { req in
            calls += 1
            if calls == 1 { throw URLError(.networkConnectionLost) }
            if calls == 2 { return try response(req, 206, "abcdef", "bytes 0-5/10") }
            XCTAssertEqual(req.value(forHTTPHeaderField: "Range"), "bytes=6-9")
            return try response(req, 206, "ghij", "bytes 6-9/10")
        }
        let size = try await downloader.download(stream(bytes: -1), to: file, wifiOnly: false)
        XCTAssertEqual(size, 10)
        XCTAssertEqual(calls, 3)
    }

    func testServerIgnoringRangeReplacesPartialWithoutDuplicatingPrefix() async throws {
        var calls = 0
        let downloader = AudioDownload(chunkSize: 6) { req in
            calls += 1
            if calls == 1 { return try response(req, 206, "abcdef", "bytes 0-5/10") }
            return try response(req, 200, "abcdefghij")
        }
        _ = try await downloader.download(stream(), to: file, wifiOnly: false)
        XCTAssertEqual(try Data(contentsOf: file), Data("abcdefghij".utf8))
    }

    func testRejectsWrongRangesTruncationPagesAndUnexpectedEOF() async throws {
        for (status, data, range, mime) in [(206, "abcd", "bytes 2-5/10", "audio/mp4"),
                                            (206, "abc", "bytes 0-3/10", "audio/mp4"),
                                            (200, "abc", "", "audio/mp4"),
                                            (200, "<html>oops", "", "text/html"),
                                            (416, "", "bytes */10", "audio/mp4")] {
            let downloader = AudioDownload { req in try response(req, status, data, range.isEmpty ? nil : range, mime: mime) }
            do {
                _ = try await downloader.download(stream(), to: file, wifiOnly: false)
                XCTFail("Accepted invalid response \(status) \(range)")
            } catch {
                XCTAssertEqual(try Data(contentsOf: file).count, 0)
            }
        }
    }

    func testCancelAndChangeSourceRestartsCleanly() async throws {
        let first = AudioDownload(chunkSize: 4) { req in
            if req.value(forHTTPHeaderField: "Range") == "bytes=0-3" { return try response(req, 206, "abcd", "bytes 0-3/10") }
            throw CancellationError()
        }
        do {
            _ = try await first.download(stream(), to: file, wifiOnly: false)
            XCTFail("cancelled")
        } catch is CancellationError {}
        XCTAssertEqual(try Data(contentsOf: file), Data("abcd".utf8))
        let next = AudioDownload { req in
            XCTAssertEqual(req.value(forHTTPHeaderField: "Range"), "bytes=0-9")
            return try response(req, 200, "0123456789")
        }
        _ = try await next.download(stream(source: "alternate"), to: file, wifiOnly: false)
        XCTAssertEqual(try Data(contentsOf: file), Data("0123456789".utf8))
    }

    func testRejectedURLMovesToNextBackendAndHonoursQuality() async throws {
        let first = TestBackend("first"), next = TestBackend("next")
        let resolver = StreamResolver(backends: [first, next], quality: { .best })
        let id = "abcdefghijk"
        _ = try await resolver.resolve(id)
        let (used, _) = try await resolver.downloading(id, quality: .best) { s in
            if s.backend == "first" { throw HttpError.status(403, "cdn") }
        }
        XCTAssertEqual(used.backend, "next")
        XCTAssertEqual(first.calls, [.best])
        XCTAssertEqual(next.calls, [.best])
        _ = try await resolver.resolve(id, quality: .dataSaver)
        XCTAssertEqual(first.calls, [.best, .dataSaver])
    }

    func testShareInboxKeepsSeparateArrivalsAndConsumesEachOnlyOnce() throws {
        let inbox = ShareInbox(directory: file)
        XCTAssertNil(inbox.take())
        XCTAssertThrowsError(try inbox.send(""))
        XCTAssertThrowsError(try inbox.send(String(repeating: "x", count: 131_073)))
        let texts = ["Shared playlist\nhttps://youtu.be/abcdefghijk", "https://soundcloud.com/band/song"]
        for text in texts { try inbox.send(text) }
        XCTAssertEqual(Set([inbox.take(), inbox.take()].compactMap { $0 }), Set(texts))
        XCTAssertNil(inbox.take())
    }

    func testMixedPlaylistRoundTripAndPrivateIDs() {
        let videos = (0..<53).map { String(format: "video%06d", $0) }
        let ids = ["sc.band.song"] + videos + ["sc.band.other", "nd.private", "sc.band.song"]
        let urls = YouTubeLinks.playlistURLs(ids)
        XCTAssertEqual(urls.count, 4)
        XCTAssertFalse(urls.joined().contains("private"))
        let parsed = YouTubeLinks.collection((["Road trip", "55 tracks"] + urls).joined(separator: "\n"))
        XCTAssertEqual(parsed?.ids, Array(ids.dropLast(2)))
        XCTAssertEqual(parsed?.name, "Road trip")
        XCTAssertNil(YouTubeLinks.collection("https://soundcloud.com/band/song"))
        let song = VideoItem(id: "nd.private", title: "Private", channelName: "", durationSec: 60)
        XCTAssertNil(song.publicURL)
        XCTAssertNil(song.artworkURL)
        XCTAssertTrue(song.canDownload)
    }
}
