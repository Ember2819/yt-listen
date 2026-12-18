#if targetEnvironment(simulator)
import AVFoundation
import Foundation

/// Used only on a fresh CI simulator. Exercise the real queue, file installation, library
/// persistence and iOS audio reader with a locally generated recording. No public API needed.
enum CheckDownload {
    private final class Source: StreamBackend {
        let name: String
        let port: Int
        init(_ name: String, port: Int) { self.name = name; self.port = port }
        func resolve(_ videoId: String, quality: AudioQuality) async throws -> ResolvedStream {
            ResolvedStream(url: "http://127.0.0.1:\(port)/\(name)", mimeType: "audio/wav",
                           ext: "wav", bitrate: 1_411_200, contentLength: -1, headers: [:],
                           source: name, backend: name)
        }
    }

    @MainActor static func run(_ app: AppModel, port: Int) async {
        let report = Paths.support.appendingPathComponent("download-check.txt")
        let result: String
        do {
            guard app.library.tracks.isEmpty else { throw AppError("Expected an empty simulator library") }
            let id = "testaudio01"
            // The first source serves the beginning of the song, then rejects the next range.
            let sources = [Source("expired", port: port), Source("recording", port: port)]
            let resolver = StreamResolver(backends: sources, quality: { .best })
            let manager = DownloadManager(library: app.library, resolver: resolver, settings: app.settings)
            manager.start()
            let item = VideoItem(id: id, title: "Test recording", channelName: "Listen", durationSec: 16, thumbnailUrl: "demo:test")
            manager.enqueue(app.library.insert([item]))
            for _ in 0..<200 {
                if app.library.track(id)?.downloadState.isActive != true { break }
                try await Task.sleep(nanoseconds: 100_000_000)
            }
            withExtendedLifetime(manager) {}
            app.library.flush()
            guard let saved = LibraryStore().track(id), saved.isDownloaded, let name = saved.fileName,
                  saved.sourceUsed == "recording", saved.fileSizeBytes > 2 * 1024 * 1024 else {
                throw AppError(app.library.track(id)?.errorMessage ?? "Download didn't finish")
            }
            let file = try AVAudioFile(forReading: Paths.audioFile(name))
            guard file.length == 16 * 44_100, let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 4096) else {
                throw AppError("Saved audio has the wrong duration")
            }
            file.framePosition = file.length - 4096
            try file.read(into: buffer)
            guard buffer.frameLength == 4096 else { throw AppError("Couldn't decode the end of the track") }
            result = "PASS \(saved.fileSizeBytes) bytes, 16 seconds, final 4096 frames decoded offline after HTTP 403 recovery"
        } catch {
            result = "FAIL \(ErrorText.short(error))"
        }
        try? result.write(to: report, atomically: true, encoding: .utf8)
    }
}
#endif
