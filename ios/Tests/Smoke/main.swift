import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import ListenCore

// Live checks against YouTube and the music services: `swift run ListenSmoke`.
let innerTube = InnerTube()
let piped = PipedBackend()
let invidious = InvidiousBackend()
let resolver = StreamResolver(backends: [innerTube, piped, invidious], quality: { .best })
let search = SearchService(innerTube: innerTube, piped: piped, invidious: invidious, resolver: resolver)
var failed = 0

@MainActor
func check(_ name: String, _ block: () async throws -> String) async {
    let start = Date()
    do {
        let info = try await block()
        print("PASS \(name) (\(String(format: "%.1f", Date().timeIntervalSince(start)))s): \(info)")
    } catch {
        failed += 1
        print("FAIL \(name): \(ErrorText.short(error))")
    }
}

// Exercise the same disk-backed transfer as DownloadManager, including every byte range.
// Pass the ID of a video you have permission to save. The temporary file is removed on exit.
if let flag = CommandLine.arguments.firstIndex(of: "--download") {
    guard flag + 1 < CommandLine.arguments.count, YouTubeLinks.isVideoId(CommandLine.arguments[flag + 1]) else {
        print("Expected --download VIDEO_ID")
        exit(2)
    }
    let id = CommandLine.arguments[flag + 1]
    await check("complete audio download") {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { AudioDownload.discard(file) }
        let (stream, size) = try await resolver.downloading(id, quality: .best) { stream in
            try await AudioDownload(chunkSize: 256 * 1024).download(stream, to: file, wifiOnly: false)
        }
        let reader = try FileHandle(forReadingFrom: file)
        defer { try? reader.close() }
        let prefix = try reader.read(upToCount: 12) ?? Data()
        guard size > 0, (stream.contentLength <= 0 || size == stream.contentLength),
              stream.ext != "m4a" || String(decoding: prefix.dropFirst(4).prefix(4), as: UTF8.self) == "ftyp"
        else { throw AppError("Invalid audio file") }
        return "\(stream.source) \(size) bytes, \(stream.mimeType)"
    }
    exit(failed == 0 ? 0 : 1)
}

await check("search all") {
    let p = try await innerTube.search("lofi hip hop", filter: .all, page: nil)
    let videos = p.items.compactMap { if case .video(let v) = $0 { return v } else { return nil } }
    guard videos.count > 5 else { throw AppError("only \(p.items.count) items") }
    let more = try await innerTube.search("lofi hip hop", filter: .all, page: p.next)
    return "\(p.items.count) items, first: \(videos[0].title) / \(videos[0].channelName) / \(videos[0].durationSec)s / \(videos[0].viewCount) views; page 2: \(more.items.count)"
}
await check("search channels") {
    let p = try await innerTube.search("rick astley", filter: .channels, page: nil)
    guard case .channel(let c)? = p.items.first else { throw AppError("no channel") }
    return "\(c.name) \(c.id) subs=\(c.subscriberCount) avatar=\(c.avatarUrl != nil)"
}
await check("suggestions") { try await innerTube.suggestions("never gonna").prefix(3).joined(separator: " | ") }
await check("channel by handle") {
    let d = try await innerTube.channel(.handle("RickAstleyYT"))
    guard d.videos.items.count > 5 else { throw AppError("only \(d.videos.items.count) videos") }
    let more = try await innerTube.channelVideos(d.channel.id, page: d.videos.next)
    return "\(d.channel.name) subs=\(d.channel.subscriberCount) banner=\(d.bannerUrl != nil) videos=\(d.videos.items.count) first=\(d.videos.items[0].title) \(d.videos.items[0].durationSec)s; more=\(more.items.count)"
}
await check("resolve stream (InnerTube)") {
    let s = try await innerTube.resolve("dQw4w9WgXcQ", quality: .best)
    var req = URLRequest(url: URL(string: s.url)!)
    s.headers.forEach { req.setValue($1, forHTTPHeaderField: $0) }
    req.setValue("bytes=0-65535", forHTTPHeaderField: "Range")
    let r = try await Http.send(req)
    return "\(s.source) \(s.mimeType) \(s.bitrate)bps \(s.contentLength)B loud=\(s.loudnessDb ?? 0) fetch=\(r.status) \(r.data.count)B title=\(s.title ?? "")"
}
await check("resolve data saver") { let s = try await innerTube.resolve("dQw4w9WgXcQ", quality: .dataSaver); return "\(s.bitrate)bps" }
await check("music songs") {
    let songs = try await innerTube.musicSongs("Rick Astley Never Gonna Give You Up")
    guard let f = songs.first else { throw AppError("none") }
    return "\(songs.count): \(f.title) / \(f.channelName) / \(f.durationSec)s"
}
await check("resolve link") {
    guard case .video(let v)? = try await search.resolveLink("https://youtu.be/dQw4w9WgXcQ") else { throw AppError("nil") }
    return v.title
}
await check("spotify track") {
    guard let m = try await search.resolveMusicLink("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT") else { throw AppError("nil") }
    return "\(m.name): \(m.items.map { "\($0.title) [\($0.id)]" })"
}
await check("spotify album") {
    guard let m = try await search.resolveMusicLink("https://open.spotify.com/album/6N9PS4QXF1D0OWPk0Sxtb4") else { throw AppError("nil") }
    return "\(m.name): \(m.items.count)/\(m.total)"
}
await check("soundcloud track") {
    let e = try await SoundCloudClient().fetch("https://soundcloud.com/monstercat/pegboard-nerds-hero")
    return "\(e.name) \(e.tracks)"
}
await check("soundcloud set") {
    let e = try await SoundCloudClient().fetch("https://soundcloud.com/monstercat/sets/monstercat-uncaged-vol-1")
    return "\(e.name) \(e.tracks.count) songs, first \(e.tracks.first.map { "\($0.title) / \($0.artists) / \($0.durationMs)" } ?? "")"
}
await check("pandora album") {
    let e = try await PandoraClient().fetch("https://www.pandora.com/artist/rick-astley/3-originals/ALq7vf6xVpJtgmm")
    return "\(e.name) \(e.tracks.count)"
}
await check("piped resolve") { let s = try await piped.resolve("dQw4w9WgXcQ", quality: .best); return s.source }
await check("invidious search") { let p = try await invidious.search("lofi", filter: .videos, page: nil); return "\(p.items.count)" }
await check("github releases") {
    let u = try await Releases.latest(repo: "Ember2819/yt-listen", current: "0.0.1", includePrereleases: false)
    return u.map { "\($0.versionName) \($0.ipaUrl)" } ?? "no ipa release yet"
}
print(failed == 0 ? "ALL PASSED" : "\(failed) FAILED")
