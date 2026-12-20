import Foundation
import SwiftUI
import Combine
import UIKit

enum Tab: Int, CaseIterable { case home, search, library, server, settings }

enum Route: Hashable {
    case channel(String, ChannelItem?)
    case playlist(Int64)
    case stats

    static func == (a: Route, b: Route) -> Bool { a.key == b.key }
    func hash(into h: inout Hasher) { h.combine(key) }
    var key: String {
        switch self {
        case .channel(let id, _): return "c:" + id
        case .playlist(let id): return "p:\(id)"
        case .stats: return "stats"
        }
    }
}

/// A link opened from the clipboard, a pasted search or another app, resolved into something to show.
enum SharedLink: Equatable {
    case loading(String)
    case progress(String, Int, Int)
    case video(VideoItem)
    case channel(ChannelItem)
    case collection(String?, [VideoItem])
    case music(name: String, service: MusicService, kind: MusicLinkKind, items: [VideoItem], total: Int)
    case failed(String)
}

enum SheetKind: Identifiable {
    case trackActions(Track, playlistId: Int64? = nil, showQueue: Bool = true, selectable: Bool = false)
    case videoActions(VideoItem)
    case playlistPicker([Track])
    case queue
    case speed
    case sleep
    case sharedLink
    case sort
    case addToPlaylist(Int64)
    case channelActions(SavedChannel)
    case playlistActions(Playlist)

    var id: String {
        switch self {
        case .trackActions(let t, _, _, _): return "t:" + t.id
        case .videoActions(let v): return "v:" + v.id
        case .playlistPicker: return "pp"
        case .queue: return "queue"
        case .speed: return "speed"
        case .sleep: return "sleep"
        case .sharedLink: return "link"
        case .sort: return "sort"
        case .addToPlaylist(let id): return "atp:\(id)"
        case .channelActions(let c): return "ca:" + c.id
        case .playlistActions(let p): return "pa:\(p.id)"
        }
    }
}

enum ModalKind: Identifiable {
    case confirm(title: String, message: String, confirm: String, danger: Bool, action: () -> Void)
    case name(title: String, initial: String, placeholder: String, confirm: String, action: (String) -> Void)
    case details(Track)
    case text(title: String, initial: String, placeholder: String, hint: String, confirm: String, validate: (String) -> String?, action: (String) -> Void)

    var id: String {
        switch self {
        case .confirm(let t, _, _, _, _): return "c:" + t
        case .name(let t, _, _, _, _): return "n:" + t
        case .details(let t): return "d:" + t.id
        case .text(let t, _, _, _, _, _, _): return "x:" + t
        }
    }
}

struct Toast: Equatable, Identifiable {
    let id = UUID()
    var message: String
    var actionLabel: String?
    var action: (() -> Void)?
    static func == (a: Toast, b: Toast) -> Bool { a.id == b.id }
}

/// Navigation and overlays. Kept apart from the data stores so presenting a sheet doesn't re-render lists.
@MainActor
final class Router: ObservableObject {
    @Published var tab: Tab = .home
    @Published var stacks: [Tab: [Route]] = [:]
    @Published var playerExpanded = false
    @Published var sheet: SheetKind?
    @Published var modal: ModalKind?
    @Published var toast: Toast?
    /// Bumped when the current tab is tapped again: screens scroll to top.
    @Published var reselect: [Tab: Int] = [:]
    @Published var searchFocusRequest = 0
    /// Set by the track menu's "Select": the library enters selection mode with this track picked.
    @Published var selectRequest: String?
    private var toastTask: Task<Void, Never>?

    func stack(_ t: Tab) -> [Route] { stacks[t] ?? [] }

    func push(_ r: Route) {
        playerExpanded = false
        var s = stack(tab)
        if s.last == r { return }
        s.append(r)
        stacks[tab] = s
    }

    func pop() {
        var s = stack(tab)
        guard !s.isEmpty else { return }
        s.removeLast()
        stacks[tab] = s
    }

    func select(_ t: Tab) {
        if t == tab {
            if !stack(t).isEmpty { stacks[t] = [] } else { reselect[t, default: 0] += 1 }
            if t == .search { searchFocusRequest += 1 }
        } else {
            tab = t
        }
    }

    func show(_ message: String, action: String? = nil, duration: Double = 3.2, _ handler: (() -> Void)? = nil) {
        toastTask?.cancel()
        withAnimation(.spring(response: 0.35, dampingFraction: 0.85)) { toast = Toast(message: message, actionLabel: action, action: handler) }
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(duration * 1e9))
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.25)) { self?.toast = nil }
        }
    }

    func present(_ s: SheetKind) { withAnimation(.spring(response: 0.38, dampingFraction: 0.86)) { sheet = s } }
    func dismissSheet() { withAnimation(.spring(response: 0.32, dampingFraction: 0.9)) { sheet = nil } }
    func present(_ m: ModalKind) { sheet = nil; withAnimation(.spring(response: 0.3, dampingFraction: 0.85)) { modal = m } }
    func dismissModal() { withAnimation(.easeOut(duration: 0.18)) { modal = nil } }
}

/// Everything the UI talks to.
@MainActor
final class AppModel: ObservableObject {
    let settings: SettingsStore
    let library: LibraryStore
    let downloads: DownloadManager
    let player: PlayerEngine
    let search: SearchService
    let updates: UpdateManager
    let router = Router()
    let server = NavidromeStore()
    let resolver: StreamResolver
    let isDemo: Bool

    /// Tracks the user just removed: hidden at once, deleted when the "Undo" toast is gone.
    @Published private(set) var hidden: Set<String> = []
    @Published var sharedLink: SharedLink?
    private var sharedLinkTask: Task<Void, Never>?
    private var activeImport: UUID?
    private var pendingRemoval: Task<Void, Never>?
    private var pendingIds: Set<String> = []
    @Published var refreshingChannels = false

    init(demo: Bool = false) {
        isDemo = demo
        let settings = SettingsStore()
        let library = LibraryStore()
        let innerTube = InnerTube()
        let piped = PipedBackend()
        let invidious = InvidiousBackend()
        let resolver = StreamResolver(backends: [innerTube, piped, invidious], quality: {
            (try? JSONDecoder().decode(AppSettings.self, from: UserDefaults.standard.data(forKey: "settings.v1") ?? Data()))?.audioQuality ?? .best
        })
        piped.overrideInstance = {
            (try? JSONDecoder().decode(AppSettings.self, from: UserDefaults.standard.data(forKey: "settings.v1") ?? Data()))?.pipedInstance
        }
        self.settings = settings
        self.library = library
        self.resolver = resolver
        self.search = SearchService(innerTube: innerTube, piped: piped, invidious: invidious, resolver: resolver)
        self.downloads = DownloadManager(library: library, resolver: resolver, settings: settings)
        self.player = PlayerEngine(library: library, resolver: resolver, settings: settings)
        self.updates = UpdateManager(settings: settings)
        player.onMessage = { [weak self] m in self?.router.show(m) }
        if demo { DemoData.seed(self) }
    }

    func start() {
        guard !isDemo else { return }
        #if targetEnvironment(simulator)
        if let port = Int(ProcessInfo.processInfo.environment["LISTEN_VERIFY_DOWNLOAD"] ?? "") {
            Task { await CheckDownload.run(self, port: port) }
            return
        }
        #endif
        downloads.start()
        Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            await updates.checkIfDue()
            await refreshChannelsIfDue()
        }
    }

    // MARK: library actions

    func visibleTracks(_ list: [Track]) -> [Track] { hidden.isEmpty ? list : list.filter { !hidden.contains($0.id) } }

    func add(_ video: VideoItem) { add([video]) }

    func add(_ videos: [VideoItem], announce: Bool = true) {
        let eligible = videos.filter(\.canDownload)
        guard !eligible.isEmpty else {
            if announce { router.show(videos.contains(where: \.isLive) ? "Live streams can’t be saved" : "No downloadable tracks") }
            return
        }
        let fresh = eligible.filter { !library.contains($0.id) }
        let ids = library.insert(eligible)
        downloads.enqueue(ids)
        if announce {
            if videos.count == 1 {
                router.show(fresh.isEmpty ? (ids.isEmpty ? "Already in your library" : "Downloading again") : "Added \u{00B7} downloading")
            } else if !fresh.isEmpty {
                router.show("Added \(plural(fresh.count, "track"))")
            } else {
                router.show("Already in your library")
            }
        }
    }

    func isSaved(_ id: String) -> Bool { library.contains(id) && !hidden.contains(id) }

    /// Removes tracks after a short "Undo" window.
    func remove(_ tracks: [Track]) {
        guard !tracks.isEmpty else { return }
        commitPendingRemoval()
        let ids = Set(tracks.map(\.id))
        hidden.formUnion(ids)
        pendingIds = ids
        player.removeTracks(ids)
        let label = tracks.count == 1 ? "Removed \u{201C}\(tracks[0].title)\u{201D}" : "Removed \(plural(tracks.count, "track"))"
        router.show(label, action: "Undo", duration: 4.5) { [weak self] in
            guard let self = self else { return }
            self.pendingRemoval?.cancel()
            self.hidden.subtract(ids)
            self.pendingIds = []
        }
        pendingRemoval = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_800_000_000)
            guard !Task.isCancelled else { return }
            self?.commitPendingRemoval()
        }
    }

    func commitPendingRemoval() {
        pendingRemoval?.cancel()
        let ids = pendingIds
        pendingIds = []
        guard !ids.isEmpty else { return }
        for id in ids {
            downloads.cancel(id, discard: true)
            if let f = library.track(id)?.fileName { try? FileManager.default.removeItem(at: Paths.audioFile(f)) }
            try? FileManager.default.removeItem(at: Paths.artworkFile(id))
            Task { await resolver.invalidate(id) }
        }
        library.remove(ids)
        hidden.subtract(ids)
    }

    func retry(_ id: String) {
        library.update(id) { $0.downloadState = .queued; $0.errorMessage = nil; $0.progress = 0 }
        Task {
            await resolver.invalidate(id)
            downloads.enqueue([id])
        }
    }

    func cancelDownload(_ id: String) {
        downloads.cancel(id)
        library.update(id) { $0.downloadState = .paused; $0.progress = 0 }
    }

    /// Deletes the audio but keeps the track (it can be streamed or downloaded again).
    func clearDownload(_ id: String) {
        downloads.cancel(id, discard: true)
        if let f = library.track(id)?.fileName { try? FileManager.default.removeItem(at: Paths.audioFile(f)) }
        library.update(id) { $0.downloadState = .paused; $0.fileName = nil; $0.fileSizeBytes = 0; $0.progress = 0 }
    }

    func clearAllDownloads() {
        for t in library.tracks where t.downloadState == .done { clearDownload(t.id) }
        router.show("Downloads cleared")
    }

    func toggleFavorite(_ t: Track) {
        guard library.contains(t.id) else { add(t.asVideo); library.setFavorite(t.id, true); return }
        library.setFavorite(t.id, !(library.track(t.id)?.favorite ?? false))
    }

    func addToPlaylist(_ playlistId: Int64, _ tracks: [Track]) {
        let missing = tracks.filter { !library.contains($0.id) }
        if !missing.isEmpty { add(missing.map(\.asVideo), announce: false) }
        library.addToPlaylist(playlistId, tracks.map(\.id))
        if let p = library.playlist(playlistId) { router.show("Added to \(p.name)") }
    }

    // MARK: playback

    /// A video played without adding it: streamed, not downloaded.
    func transientTrack(_ v: VideoItem) -> Track {
        library.track(v.id) ?? Track(id: v.id, title: v.title, channelName: v.channelName, channelId: v.channelId, durationSec: v.durationSec,
                                     thumbnailUrl: v.artworkURL, addedAt: nowMs(), downloadState: .paused)
    }

    func play(_ videos: [VideoItem], start: Int = 0) {
        player.playQueue(videos.map(transientTrack), startIndex: start)
    }

    func play(_ tracks: [Track], start: Int = 0, shuffle: Bool = false, expand: Bool = false) {
        player.playQueue(tracks, startIndex: start, shuffle: shuffle)
        if expand { router.playerExpanded = true }
    }

    func playNext(_ t: Track) { player.playNext(t); router.show("Plays next") }
    func enqueue(_ t: Track) { player.addToQueue(t); router.show("Added to queue") }

    // MARK: channels

    func saveChannel(_ c: ChannelItem, autoDownload: Bool = false) {
        library.saveChannel(c, autoDownload: autoDownload)
        if autoDownload { Task { await markBaseline(c.id) } }
    }

    func setAutoDownload(_ id: String, _ on: Bool) {
        library.updateChannel(id) { $0.autoDownload = on }
        if on && library.channel(id)?.lastSeenVideoId == nil { Task { await markBaseline(id) } }
    }

    private func markBaseline(_ id: String) async {
        guard let page = try? await search.channelVideos(id, page: nil) else { return }
        library.updateChannel(id) { $0.lastSeenVideoId = page.items.first { !$0.isLive }?.id; $0.lastRefreshedAt = nowMs() }
    }

    private func refreshChannelsIfDue() async {
        let last = UserDefaults.standard.double(forKey: "channels.lastRefresh")
        guard Date().timeIntervalSince1970 - last > 6 * 3600, library.channels.contains(where: \.autoDownload) else { return }
        let n = await refreshChannels()
        if n > 0 { router.show("Added \(plural(n, "new upload"))") }
    }

    /// Checks saved channels with auto-add on for new uploads; returns how many were added.
    @discardableResult
    func refreshChannels() async -> Int {
        refreshingChannels = true
        defer { refreshingChannels = false }
        var added = 0
        for ch in library.channels where ch.autoDownload {
            guard let page = try? await search.channelVideos(ch.id, page: nil) else { continue }
            let videos = page.items.filter { !$0.isLive }
            let newest = videos.first?.id
            guard let lastSeen = ch.lastSeenVideoId else {
                library.updateChannel(ch.id) { $0.lastSeenVideoId = newest; $0.lastRefreshedAt = nowMs() }
                continue
            }
            let idx = videos.firstIndex { $0.id == lastSeen }
            let fresh = (idx.map { Array(videos.prefix($0)) } ?? Array(videos.prefix(3)))
                .filter { !(0...60).contains($0.durationSec) }
                .prefix(10)
                .filter { !library.contains($0.id) }
                .map { v -> VideoItem in
                    var v = v
                    if v.channelName.isEmpty { v.channelName = ch.name }
                    if v.channelId == nil { v.channelId = ch.id }
                    return v
                }
            if !fresh.isEmpty { add(Array(fresh), announce: false) }
            added += fresh.count
            library.updateChannel(ch.id) { $0.lastSeenVideoId = newest ?? lastSeen; $0.lastRefreshedAt = nowMs() }
        }
        UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: "channels.lastRefresh")
        return added
    }

    // MARK: links

    /// Opens a YouTube, Spotify, SoundCloud or Pandora link (or several YouTube links). Returns false if [text] holds none.
    @discardableResult
    func openLink(_ text: String) -> Bool {
        let playlist = YouTubeLinks.playlistID(text)
        let collection = YouTubeLinks.collection(text)
        let hasMusic = collection == nil && MusicLinks.find(text) != nil
        let single = YouTubeLinks.parse(text)
        guard playlist != nil || hasMusic || collection != nil || single != nil else { return false }
        sharedLinkTask?.cancel()
        let importID = UUID()
        activeImport = importID
        sharedLink = .loading(hasMusic ? "Reading the link" : "Opening link")
        router.present(.sharedLink)
        sharedLinkTask = Task { [weak self] in
            guard let self = self else { return }
            defer { if self.activeImport == importID { self.activeImport = nil } }
            do {
                if let playlist = playlist {
                    let (name, items) = try await InnerTube().playlist(playlist)
                    guard !Task.isCancelled else { return }
                    self.sharedLink = items.isEmpty ? .failed("No accessible tracks. Check that the playlist is public or unlisted.") : .collection(name, items)
                } else if hasMusic {
                    let r = try await self.search.resolveMusicLink(text) { done, total in
                        Task { @MainActor in
                            guard self.activeImport == importID else { return }
                            if case .progress(_, let previous, _) = self.sharedLink, previous >= done { return }
                            self.sharedLink = .progress("Finding songs", done, total)
                        }
                    }
                    guard !Task.isCancelled else { return }
                    if let m = r { self.sharedLink = .music(name: m.name, service: m.service, kind: m.kind, items: m.items, total: m.total) }
                    else { self.sharedLink = .failed("That link couldn't be read.") }
                } else if let c = collection {
                    let items = await self.search.resolveVideos(c.ids)
                    guard !Task.isCancelled else { return }
                    self.sharedLink = items.isEmpty ? .failed("None of those videos could be opened.") : .collection(c.name, items)
                } else if let item = try await self.search.resolveLink(text) {
                    guard !Task.isCancelled else { return }
                    switch item {
                    case .video(let v): self.sharedLink = .video(v)
                    case .channel(let c): self.sharedLink = .channel(c)
                    }
                } else {
                    self.sharedLink = .failed("That doesn't look like a link Listen can open.")
                }
            } catch is CancellationError {
            } catch {
                if !Task.isCancelled { self.sharedLink = .failed(ErrorText.describe(error)) }
            }
        }
        return true
    }

    func cancelSharedLink() {
        sharedLinkTask?.cancel()
        activeImport = nil
        sharedLink = nil
    }

    func handleIncomingURL(_ url: URL) {
        if url.scheme == "listen", url.host == "player" {
            switch url.path {
            case "/toggle": player.playPause()
            case "/previous": player.previous()
            case "/next": player.next()
            default: break
            }
            return
        }
        // listen://open?url=<link>  or a plain https link handed to the app.
        if url.scheme == "listen" || url.scheme == "ytlisten" {
            let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
            if let link = comps?.queryItems?.first(where: { $0.name == "url" || $0.name == "text" })?.value {
                openLink(link)
            } else if let host = url.host, host == "search" {
                router.tab = .search
            }
        } else {
            openLink(url.absoluteString)
        }
    }

    // MARK: sharing

    func share(_ items: [Any]) {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let p = top.presentedViewController { top = p }
        let vc = UIActivityViewController(activityItems: items, applicationActivities: nil)
        vc.popoverPresentationController?.sourceView = top.view
        vc.popoverPresentationController?.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.maxY - 40, width: 1, height: 1)
        top.present(vc, animated: true)
    }

    func shareLink(_ title: String, _ url: String) { share(["\(title)\n\(url)"]) }

    func sharePlaylist(_ name: String, _ tracks: [Track]) {
        guard !tracks.isEmpty else { router.show("This playlist is empty"); return }
        let ids = tracks.filter { $0.asVideo.publicURL != nil }.map(\.id)
        guard !ids.isEmpty else { router.show("Server songs have no public links"); return }
        let links = YouTubeLinks.playlistURLs(ids)
        share([([name, plural(ids.count, "track")] + links).joined(separator: "\n")])
    }

    func shareAudioFile(_ t: Track) {
        guard let f = t.fileName else { return }
        let src = Paths.audioFile(f)
        let safe = t.title.components(separatedBy: CharacterSet(charactersIn: "/\\:?%*|\"<>")).joined(separator: " ").prefix(80)
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("\(safe).\(src.pathExtension)")
        try? FileManager.default.removeItem(at: tmp)
        do { try FileManager.default.copyItem(at: src, to: tmp); share([tmp]) } catch { router.show("Couldn't share the file") }
    }

    func copyLink(_ url: String) {
        UIPasteboard.general.string = url
        ClipboardMemory.ignore(url)
        router.show("Link copied")
    }

    func flush() {
        commitPendingRemoval()
        library.flush()
        player.saveSession()
    }
}

/// Remembers clipboard contents the app itself put there or the user dismissed, so the banner doesn't offer them.
enum ClipboardMemory {
    private static var ignored = Set<String>()
    static func ignore(_ s: String) { ignored.insert(s) }
    static func isIgnored(_ s: String) -> Bool { ignored.contains(s) }
}

func plural(_ n: Int, _ word: String) -> String { "\(n) \(word)\(n == 1 ? "" : "s")" }

/// GitHub Releases updater. Share the downloaded file with the user's installer.
@MainActor
final class UpdateManager: ObservableObject {
    @Published private(set) var state: UpdateState = .idle
    private let settings: SettingsStore
    static let defaultRepo = "Ember2819/yt-listen"

    init(settings: SettingsStore) { self.settings = settings }

    var currentVersion: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0" }
    var repo: String { settings.value.updateRepo.flatMap(Releases.parseRepo) ?? UpdateManager.defaultRepo }

    func checkIfDue() async {
        guard settings.value.autoCheckUpdates else { return }
        let last = UserDefaults.standard.double(forKey: "updates.lastCheck")
        guard Date().timeIntervalSince1970 - last > 24 * 3600 else { return }
        await check(userInitiated: false)
    }

    func check(userInitiated: Bool = true) async {
        guard !downloading else { return }
        downloadError = nil
        state = .checking
        do {
            let u = try await Releases.latest(repo: repo, current: currentVersion, includePrereleases: settings.value.includePrereleases)
            UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: "updates.lastCheck")
            state = u.map { .available($0) } ?? .upToDate(checkedAt: Date())
        } catch {
            state = userInitiated ? .failed(ErrorText.describe(error)) : .idle
        }
    }

    @Published private(set) var downloading = false
    @Published private(set) var downloadError: String?

    // The apple-magnifier scheme also resolves on phones where only Magnifier handles it.
    func download(_ update: AppUpdate) async -> URL? {
        guard !downloading else { return nil }
        downloading = true
        downloadError = nil
        defer { downloading = false }
        do {
            guard let url = URL(string: update.ipaUrl), url.scheme == "https" else { throw URLError(.badURL) }
            let (file, response) = try await URLSession.shared.download(from: url)
            guard (response as? HTTPURLResponse)?.statusCode == 200,
                  response.url?.scheme == "https" else { throw URLError(.badServerResponse) }
            let handle = try FileHandle(forReadingFrom: file)
            defer { try? handle.close() }
            let size = try handle.seekToEnd()
            try handle.seek(toOffset: 0)
            guard (update.ipaSizeBytes == 0 || size == update.ipaSizeBytes),
                  try handle.read(upToCount: 4) == Data([80, 75, 3, 4]) else { throw URLError(.cannotDecodeContentData) }
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent("ListenUpdate", isDirectory: true)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let ipa = folder.appendingPathComponent("Listen.ipa")
            if FileManager.default.fileExists(atPath: ipa.path) { try FileManager.default.removeItem(at: ipa) }
            try FileManager.default.moveItem(at: file, to: ipa)
            return ipa
        } catch {
            downloadError = "Couldn’t download the IPA. Try again or open the GitHub release."
            return nil
        }
    }

    func dismiss() { state = .idle }
}
