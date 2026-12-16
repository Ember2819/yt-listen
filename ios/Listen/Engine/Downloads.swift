import Foundation
import Network
import UIKit

/// Downloads queued tracks' audio: resolves a stream through the extractor chain, fetches it in ranged chunks
/// (YouTube throttles one long request, but serves chunks at full speed), and stores it in Application Support.
/// Two downloads run at a time; they keep going briefly in the background and resume on the next launch.
@MainActor
final class DownloadManager: ObservableObject {
    private let library: LibraryStore
    private let resolver: StreamResolver
    private let settings: SettingsStore
    private var active: [String: Task<Void, Never>] = [:]
    private var queue: [String] = []
    private let maxConcurrent = 2
    private let chunkSize: Int64 = 2 * 1024 * 1024

    @Published private(set) var onExpensiveNetwork = false
    @Published private(set) var online = true
    private let monitor = NWPathMonitor()
    private var bgTask: UIBackgroundTaskIdentifier = .invalid

    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 30
        c.timeoutIntervalForResource = 600
        c.urlCache = nil
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: c)
    }()

    init(library: LibraryStore, resolver: StreamResolver, settings: SettingsStore) {
        self.library = library
        self.resolver = resolver
        self.settings = settings
        monitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in self?.pathChanged(path) }
        }
        monitor.start(queue: DispatchQueue(label: "listen.net", qos: .utility))
    }

    private func pathChanged(_ path: NWPath) {
        let wasOnline = online
        online = path.status == .satisfied
        onExpensiveNetwork = path.isExpensive || path.usesInterfaceType(.cellular)
        if online && !wasOnline {
            // Back online: retry downloads that failed for lack of a connection.
            for t in library.tracks where t.downloadState == .failed && (t.errorMessage ?? "").contains("internet") {
                library.update(t.id) { $0.downloadState = .queued; $0.errorMessage = nil }
            }
        }
        pump()
    }

    var waitingForWifi: Bool { settings.value.downloadOnWifiOnly && onExpensiveNetwork }

    /// Picks up every queued track (also those left from a previous run).
    func resumeQueued() {
        for t in library.tracks.reversed() where t.downloadState == .queued && !queue.contains(t.id) && active[t.id] == nil {
            queue.append(t.id)
        }
        pump()
    }

    func enqueue(_ ids: [String]) {
        for id in ids where !queue.contains(id) && active[id] == nil { queue.append(id) }
        pump()
    }

    func cancel(_ id: String) {
        queue.removeAll { $0 == id }
        active[id]?.cancel()
        active[id] = nil
        try? FileManager.default.removeItem(at: Paths.partial.appendingPathComponent(id))
        pump()
    }

    func pump() {
        guard online, !waitingForWifi else { return }
        while active.count < maxConcurrent, !queue.isEmpty {
            let id = queue.removeFirst()
            guard let t = library.track(id), t.downloadState == .queued else { continue }
            beginBackgroundTime()
            active[id] = Task { [weak self] in
                await self?.run(id)
                self?.finished(id)
            }
        }
    }

    private func finished(_ id: String) {
        active[id] = nil
        pump()
        if active.isEmpty { endBackgroundTime() }
    }

    private func beginBackgroundTime() {
        guard bgTask == .invalid else { return }
        bgTask = UIApplication.shared.beginBackgroundTask(withName: "downloads") { [weak self] in
            Task { @MainActor in self?.endBackgroundTime() }
        }
    }

    private func endBackgroundTime() {
        guard bgTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(bgTask)
        bgTask = .invalid
    }

    // MARK: one download

    private func run(_ id: String) async {
        var exclude = Set<String>()
        var lastError: Error?
        for attempt in 0..<3 {
            if Task.isCancelled { return }
            library.update(id, persist: false) { $0.downloadState = .resolving; $0.progress = 0; $0.errorMessage = nil }
            do {
                let stream = try await resolver.resolve(id, exclude: exclude, useCache: attempt == 0, quality: settings.value.audioQuality)
                if Task.isCancelled { return }
                library.update(id, persist: false) { $0.downloadState = .downloading }
                let size = try await fetch(id, stream)
                if Task.isCancelled { return }
                let name = "\(id).\(stream.ext)"
                let dest = Paths.audioFile(name)
                try? FileManager.default.removeItem(at: dest)
                try FileManager.default.moveItem(at: Paths.partial.appendingPathComponent(id), to: dest)
                let track = library.track(id)
                await ImageLoader.shared.keepArtwork(track?.thumbnailUrl, for: id)
                library.update(id) { t in
                    t.downloadState = .done
                    t.progress = 1
                    t.fileName = name
                    t.fileSizeBytes = size
                    t.mimeType = stream.mimeType
                    t.sourceUsed = stream.source
                    t.loudnessDb = stream.loudnessDb ?? t.loudnessDb
                    if t.durationSec <= 0 && stream.durationSec > 0 { t.durationSec = stream.durationSec }
                    if (t.title.isEmpty || t.title == t.id), let title = stream.title { t.title = title }
                    if t.channelName.isEmpty, let c = stream.channelName { t.channelName = c }
                    if t.channelId == nil { t.channelId = stream.channelId }
                    t.errorMessage = nil
                }
                return
            } catch is CancellationError {
                return
            } catch {
                if Task.isCancelled { return }
                lastError = error
                await resolver.invalidate(id)
                if case HttpError.status(let code, _) = error, [401, 403, 404, 410].contains(code) {
                    if let s = try? await resolver.resolve(id, useCache: true) { exclude.insert(s.backend) }
                    continue
                }
                if ErrorText.isNetwork(error) { break }
                if let a = error as? AllSourcesFailed, a.isNetworkOnly { break }
                if (error as? AppError)?.message.hasPrefix("unavailable") == true || (error as? AppError)?.message.hasPrefix("Live") == true { break }
            }
        }
        if Task.isCancelled { return }
        try? FileManager.default.removeItem(at: Paths.partial.appendingPathComponent(id))
        let message = lastError.map { ErrorText.isNetwork($0) ? "No internet connection" : ErrorText.short($0) } ?? "Download failed"
        library.update(id) { $0.downloadState = .failed; $0.errorMessage = message; $0.progress = 0 }
    }

    /// Downloads [stream] to the partial file in ranged chunks; returns the size.
    private nonisolated func fetch(_ id: String, _ stream: ResolvedStream) async throws -> Int64 {
        let partial = Paths.partial.appendingPathComponent(id)
        try? FileManager.default.removeItem(at: partial)
        FileManager.default.createFile(atPath: partial.path, contents: nil)
        let handle = try FileHandle(forWritingTo: partial)
        defer { try? handle.close() }
        guard let url = URL(string: stream.url) else { throw HttpError.badUrl(stream.url) }
        let wifiOnly = await MainActor.run { settings.value.downloadOnWifiOnly }

        func request(_ range: String?) -> URLRequest {
            var r = URLRequest(url: url)
            stream.headers.forEach { r.setValue($1, forHTTPHeaderField: $0) }
            if r.value(forHTTPHeaderField: "User-Agent") == nil { r.setValue(Http.browserUA, forHTTPHeaderField: "User-Agent") }
            if let range = range { r.setValue(range, forHTTPHeaderField: "Range") }
            r.allowsExpensiveNetworkAccess = !wifiOnly
            r.allowsCellularAccess = !wifiOnly
            return r
        }

        var total = stream.contentLength
        var written: Int64 = 0
        var lastReport = Date.distantPast
        while true {
            try Task.checkCancellation()
            let end = total > 0 ? min(total - 1, written + chunkSize - 1) : written + chunkSize - 1
            let (data, resp) = try await session.dataCompat(for: request("bytes=\(written)-\(end)"))
            guard let http = resp as? HTTPURLResponse else { throw HttpError.invalidJson }
            if http.statusCode == 416 && total <= 0 { break } // past the end of a file of unknown length
            guard http.statusCode == 206 || http.statusCode == 200 else { throw HttpError.status(http.statusCode, stream.url) }
            if total <= 0, let cr = http.value(forHTTPHeaderField: "Content-Range"), let t = Int64(cr.substringAfterLast("/")) { total = t }
            if http.statusCode == 200 && written > 0 { throw AppError("Server ignored the byte range") }
            try handle.write(contentsOf: data)
            written += Int64(data.count)
            if http.statusCode == 200 { total = written; break }
            if data.isEmpty { break }
            if total > 0 && written >= total { break }
            if Date().timeIntervalSince(lastReport) > 0.4, total > 0 {
                lastReport = Date()
                let p = Double(written) / Double(total)
                await MainActor.run { self.library.update(id, persist: false) { $0.progress = p } }
            }
        }
        if written < 10_000 { throw AppError("Empty download") }
        return written
    }

    /// Deletes downloaded audio files that no track refers to (e.g. left from an interrupted removal).
    func sweepOrphans() {
        let keep = Set(library.tracks.compactMap { $0.fileName })
        let files = (try? FileManager.default.contentsOfDirectory(atPath: Paths.audio.path)) ?? []
        for f in files where !keep.contains(f) { try? FileManager.default.removeItem(at: Paths.audioFile(f)) }
        let partials = (try? FileManager.default.contentsOfDirectory(atPath: Paths.partial.path)) ?? []
        for f in partials where active[f] == nil { try? FileManager.default.removeItem(at: Paths.partial.appendingPathComponent(f)) }
    }
}
