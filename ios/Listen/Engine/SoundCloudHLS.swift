import AVFoundation
import Foundation

/// Saves a SoundCloud HLS stream (a [ResolvedStream] with `ext == "m3u8"`) as one audio file.
///
/// SoundCloud's HLS is unencrypted MP3 or AAC in fragmented MP4, cut into ~10 s segments. They are fetched a few at a
/// time and appended in order, so memory stays at a few hundred KB however long the track (iPhone 6s friendly).
/// MP3 segments joined are a plain MP3 file. Fragmented MP4 is rewrapped into an ordinary seekable m4a by an
/// AVFoundation passthrough export (no re-encoding). Encrypted streams are refused as DRM.
enum SoundCloudHLS {
    /// Segments fetched at once.
    private static let window = 4

    private static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 30
        c.timeoutIntervalForResource = 120
        c.httpMaximumConnectionsPerHost = window
        c.urlCache = nil
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: c)
    }()

    /// Downloads [stream] into [file] (replacing it) and returns the audio's file extension, "mp3", "m4a" or "aac".
    /// [progress] runs off the main thread with 0...1.
    static func download(_ stream: ResolvedStream, to file: URL, wifiOnly: Bool,
                         progress: @escaping @Sendable (Double) -> Void) async throws -> String {
        let fm = FileManager.default
        var playlist = try await fetchPlaylist(stream.url, stream, wifiOnly)
        try playlist.validateForDownload()
        if let variant = playlist.variants.first {
            playlist = try await fetchPlaylist(variant, stream, wifiOnly)
            try playlist.validateForDownload()
            guard !playlist.isMaster else { throw AppError("Nested SoundCloud playlist") }
        }

        let container: SoundCloudHLSPlaylist.Container
        switch playlist.container {
        case .unknown: container = stream.mimeType.contains("mpeg") ? .mp3 : .fmp4
        case .ts: throw AppError("SoundCloud sent a stream Listen can't save")
        case let c: container = c
        }
        let rewrap = container != .mp3
        // Joined segments go straight to [file] for MP3, else to a temporary file the export reads.
        let joined = rewrap ? file.deletingLastPathComponent().appendingPathComponent(file.lastPathComponent + (container == .adts ? ".join.aac" : ".join.mp4")) : file
        let exported = file.deletingLastPathComponent().appendingPathComponent(file.lastPathComponent + ".export.m4a")
        defer {
            if rewrap { try? fm.removeItem(at: joined); try? fm.removeItem(at: exported) }
        }

        try? fm.removeItem(at: file)
        try? fm.removeItem(at: joined)
        fm.createFile(atPath: joined.path, contents: nil)
        let handle = try FileHandle(forWritingTo: joined)
        var written: Int64 = 0
        do {
            defer { try? handle.close() }
            var urls = playlist.segments
            if let i = playlist.initSegment { urls.insert(i, at: 0) }
            let share = rewrap ? 0.95 : 1.0
            var next = 0
            while next < urls.count {
                try Task.checkCancellation()
                let batch = Array(urls[next..<min(next + window, urls.count)])
                let parts = try await withThrowingTaskGroup(of: (Int, Data).self, returning: [Data].self) { group in
                    for (i, u) in batch.enumerated() {
                        group.addTask { (i, try await Self.fetch(u, stream, wifiOnly)) }
                    }
                    var out = [Data](repeating: Data(), count: batch.count)
                    for try await (i, d) in group { out[i] = d }
                    return out
                }
                for d in parts {
                    try handle.write(contentsOf: d)
                    written += Int64(d.count)
                }
                next += batch.count
                progress(share * Double(next) / Double(urls.count))
            }
        }
        guard written > 0 else { throw AppError("Empty download") }
        guard rewrap else { return "mp3" }

        try Task.checkCancellation()
        if await export(joined, to: exported) {
            try fm.moveItem(at: exported, to: file)
        } else {
            try Task.checkCancellation()
            // AVPlayer plays fragmented MP4 as is. Raw ADTS needs its own extension.
            try fm.moveItem(at: joined, to: file)
            if container == .adts { progress(1); return "aac" }
        }
        progress(1)
        return "m4a"
    }

    /// Passthrough export into a standard m4a. false when AVFoundation won't (the joined file is kept then).
    private static func export(_ source: URL, to out: URL) async -> Bool {
        try? FileManager.default.removeItem(at: out)
        let asset = AVURLAsset(url: source)
        guard let ex = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else { return false }
        ex.outputURL = out
        ex.outputFileType = ex.supportedFileTypes.contains(.m4a) ? .m4a : .mp4
        ex.shouldOptimizeForNetworkUse = false
        let box = ExportBox(ex)
        await withTaskCancellationHandler {
            await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
                box.session.exportAsynchronously { cont.resume() }
            }
        } onCancel: {
            box.session.cancelExport()
        }
        return ex.status == .completed && (try? out.checkResourceIsReachable()) == true
    }

    private final class ExportBox: @unchecked Sendable {
        let session: AVAssetExportSession
        init(_ s: AVAssetExportSession) { session = s }
    }

    private static func fetchPlaylist(_ url: String, _ stream: ResolvedStream, _ wifiOnly: Bool) async throws -> SoundCloudHLSPlaylist {
        guard let base = URL(string: url) else { throw HttpError.badUrl(url) }
        let data = try await fetch(url, stream, wifiOnly)
        let text = String(decoding: data, as: UTF8.self)
        guard text.hasPrefix("#EXTM3U") else { throw AppError("SoundCloud sent no playlist") }
        return SoundCloudHLSPlaylist.parse(text, base: base)
    }

    /// One request, retried once on a dropped connection.
    private static func fetch(_ url: String, _ stream: ResolvedStream, _ wifiOnly: Bool) async throws -> Data {
        guard let u = URL(string: url) else { throw HttpError.badUrl(url) }
        var r = URLRequest(url: u)
        stream.headers.forEach { r.setValue($1, forHTTPHeaderField: $0) }
        if r.value(forHTTPHeaderField: "User-Agent") == nil { r.setValue(Http.browserUA, forHTTPHeaderField: "User-Agent") }
        r.allowsCellularAccess = !wifiOnly
        r.allowsExpensiveNetworkAccess = !wifiOnly
        var attempt = 0
        while true {
            do {
                let resp = try await Http.send(r, session: session)
                guard resp.status == 200 else { throw HttpError.status(resp.status, u.host ?? "SoundCloud") }
                guard !resp.data.isEmpty else { throw AppError("SoundCloud sent an empty segment") }
                return resp.data
            } catch let e where attempt == 0 && ErrorText.isNetwork(e) && !Task.isCancelled {
                attempt += 1
            }
        }
    }
}
