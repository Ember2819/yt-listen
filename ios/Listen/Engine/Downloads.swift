import Foundation
import Network
import UIKit
import Combine

/// At most two transfers at once. Keep a cancelled task in its slot until its file is closed,
/// so a rapid pause/resume cannot let the old task remove the new task's file or progress.
@MainActor
final class DownloadManager: ObservableObject {
    private let library: LibraryStore
    private let resolver: StreamResolver
    private let settings: SettingsStore
    private var active: [String: Task<Void, Never>] = [:]
    private var queue: [String] = []
    private var pending = Set<String>()
    private var wifiChange: AnyCancellable?
    private let maxConcurrent = 2
    @Published private(set) var onExpensiveNetwork = false
    @Published private(set) var online = false
    private let monitor = NWPathMonitor()
    private var bgTask: UIBackgroundTaskIdentifier = .invalid
    private var suspended = false
    private var started = false

    init(library: LibraryStore, resolver: StreamResolver, settings: SettingsStore) {
        self.library = library
        self.resolver = resolver
        self.settings = settings
    }

    func start() {
        guard !started else { return }
        started = true
        sweepOrphans()
        monitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in self?.pathChanged(path) }
        }
        monitor.start(queue: DispatchQueue(label: "listen.net", qos: .utility))
        wifiChange = settings.$value.map(\.downloadOnWifiOnly).removeDuplicates().dropFirst()
            .sink { [weak self] _ in Task { @MainActor in self?.applyConstraints() } }
        resumeQueued()
    }

    func foreground() {
        guard started else { return }
        suspended = false
        resumeQueued()
        if !active.isEmpty { beginBackgroundTime() }
    }

    private func pathChanged(_ path: NWPath) {
        let wasOnline = online
        online = path.status == .satisfied
        onExpensiveNetwork = path.isExpensive || path.usesInterfaceType(.cellular)
        if online && !wasOnline {
            for t in library.tracks where t.downloadState == .failed && t.errorMessage == "No internet connection" {
                library.update(t.id) { $0.downloadState = .queued; $0.errorMessage = nil }
            }
        }
        applyConstraints()
    }

    var waitingForWifi: Bool { settings.value.downloadOnWifiOnly && onExpensiveNetwork }

    private func applyConstraints() {
        if !online || waitingForWifi || suspended {
            for (id, task) in active where library.track(id)?.downloadState.isActive == true {
                task.cancel()
                library.update(id) { $0.downloadState = .queued; $0.progress = 0 }
            }
        }
        resumeQueued()
    }

    private func resumeQueued() {
        enqueue(library.tracks.reversed().filter { $0.downloadState == .queued }.map(\.id))
    }

    func enqueue(_ ids: [String]) {
        for id in ids where pending.insert(id).inserted { queue.append(id) }
        pump()
    }

    func cancel(_ id: String, discard: Bool = false) {
        if pending.remove(id) != nil { queue.removeAll { $0 == id } }
        active[id]?.cancel()
        if discard { AudioDownload.discard(Paths.partial.appendingPathComponent(id)) }
    }

    private func pump() {
        guard online, !waitingForWifi, !suspended else { return }
        while active.count < maxConcurrent, let i = queue.firstIndex(where: { active[$0] == nil }) {
            let id = queue.remove(at: i)
            pending.remove(id)
            guard library.track(id)?.downloadState == .queued else { continue }
            beginBackgroundTime()
            active[id] = Task { [weak self] in
                await self?.run(id)
                self?.finished(id)
            }
        }
    }

    private func finished(_ id: String) {
        active[id] = nil
        if library.track(id) == nil { AudioDownload.discard(Paths.partial.appendingPathComponent(id)) }
        pump()
        if active.isEmpty { endBackgroundTime() }
    }

    private func beginBackgroundTime() {
        guard bgTask == .invalid else { return }
        bgTask = UIApplication.shared.beginBackgroundTask(withName: "downloads") { [weak self] in
            Task { @MainActor in
                guard let self = self else { return }
                self.suspended = true
                self.applyConstraints()
                self.library.flush()
                self.endBackgroundTime()
            }
        }
    }

    private func endBackgroundTime() {
        guard bgTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(bgTask)
        bgTask = .invalid
    }

    private func run(_ id: String) async {
        guard !Task.isCancelled, library.track(id)?.downloadState == .queued else { return }
        let partial = Paths.partial.appendingPathComponent(id)
        let wifiOnly = settings.value.downloadOnWifiOnly
        library.update(id, persist: false) { $0.downloadState = .resolving; $0.progress = 0; $0.errorMessage = nil }
        do {
            let (stream, ext) = try await resolver.downloading(id, quality: settings.value.audioQuality, artwork: library.track(id)?.thumbnailUrl) { stream in
                try Task.checkCancellation()
                await self.beginTransfer(id)
                if stream.ext == "m3u8" {
                    AudioDownload.discard(partial)
                    return try await SoundCloudHLS.download(stream, to: partial, wifiOnly: wifiOnly) { [weak self] value in
                        Task { @MainActor in self?.report(value, for: id) }
                    }
                }
                _ = try await AudioDownload().download(stream, to: partial, wifiOnly: wifiOnly) { value in
                    await self.report(value, for: id)
                }
                return stream.ext
            }
            try Task.checkCancellation()
            guard let track = library.track(id), track.downloadState == .downloading else { return }
            let size = Int64(try partial.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
            guard size > 0 else { throw AppError("Empty audio file") }
            let name = "\(id).\(ext)"
            let dest = Paths.audioFile(name)
            if FileManager.default.fileExists(atPath: dest.path) {
                _ = try FileManager.default.replaceItemAt(dest, withItemAt: partial)
            } else {
                try FileManager.default.moveItem(at: partial, to: dest)
            }
            try? FileManager.default.removeItem(at: AudioDownload.metadata(partial))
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
            // Artwork is optional. A slow or missing thumbnail must never hold the audio hostage.
            await ImageLoader.shared.keepArtwork(track.thumbnailUrl ?? stream.thumbnailUrl, for: id)
            if !library.contains(id) { try? FileManager.default.removeItem(at: Paths.artworkFile(id)) }
        } catch {
            guard !Task.isCancelled else { return }
            let message = ErrorText.describe(error)
            library.update(id) { $0.downloadState = .failed; $0.errorMessage = message; $0.progress = 0 }
        }
    }

    private func beginTransfer(_ id: String) {
        guard !Task.isCancelled else { return }
        library.update(id, persist: false) { $0.downloadState = .downloading; $0.progress = 0 }
    }

    private func report(_ value: Double, for id: String) {
        guard !Task.isCancelled, let track = library.track(id), track.downloadState == .downloading,
              value - track.progress >= 0.02 else { return }
        library.update(id, persist: false) { $0.progress = min(1, value) }
    }

    private func sweepOrphans() {
        let keep = Set(library.tracks.compactMap(\.fileName))
        let resumable = Set(library.tracks.filter { !$0.isDownloaded }.flatMap { [$0.id, $0.id + ".json"] })
        for (folder, names) in [(Paths.audio, keep), (Paths.partial, resumable)] {
            for name in (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? [] where !names.contains(name) {
                try? FileManager.default.removeItem(at: folder.appendingPathComponent(name))
            }
        }
    }
}
