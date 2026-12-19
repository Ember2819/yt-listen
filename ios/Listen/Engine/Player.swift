import AVFoundation
import MediaPlayer
import Combine
import UIKit

/// Position, duration and buffer, published apart from the rest of the player state so the ticking clock only
/// re-renders the views that show it.
@MainActor
final class PlaybackClock: ObservableObject {
    @Published var positionMs: Int64 = 0
    @Published var durationMs: Int64 = 0
    @Published var bufferedMs: Int64 = 0

    var fraction: Double { durationMs > 0 ? min(1, max(0, Double(positionMs) / Double(durationMs))) : 0 }
}

/// How often the UI wants position updates. Nothing ticks while the app is in the background.
enum ClockRate { case off, slow, fast }

/// Audio playback: queue, shuffle, repeat, speed, sleep timer, lock-screen controls, resume positions and
/// listening stats. Downloaded tracks play from disk; others stream from their source.
@MainActor
final class PlayerEngine: ObservableObject {
    @Published private(set) var queue: [Track] = []
    @Published private(set) var index: Int = -1
    @Published private(set) var isPlaying = false
    @Published private(set) var isBuffering = false
    @Published private(set) var shuffle = false
    @Published private(set) var repeatMode: RepeatMode = .off
    @Published private(set) var speed: Float = 1
    @Published private(set) var sleepEndsAt: Date?
    @Published private(set) var sleepAtEndOfTrack = false

    let clock = PlaybackClock()
    let spectrum = SpectrumBus()

    var current: Track? { queue.indices.contains(index) ? queue[index] : nil }

    private let library: LibraryStore
    private let resolver: StreamResolver
    private let settings: SettingsStore
    var onMessage: ((String) -> Void)?

    private let player = AVPlayer()
    private var tapContext: TapContext?
    private var loadTask: Task<Void, Never>?
    private var timeObserver: Any?
    private var clockRate: ClockRate = .off
    private var itemObservers: [NSKeyValueObservation] = []
    private var cancellables = Set<AnyCancellable>()
    private var originalQueue: [Track]?
    private var errorRetries = 0
    private var consecutiveSkips = 0
    private var excluded: [String: Set<String>] = [:]
    private var streamBackend: String?
    private var loadingID: String?
    private var countedCurrent = false
    private var listenStart: Date?
    private var listenTrack: Track?
    private var tick: Timer?
    private var sleepTask: Task<Void, Never>?
    private var silenceBoost = false
    private var pendingSeekMs: Int64?
    private var artworkTask: Task<Void, Never>?
    private var nowPlayingArtwork: MPMediaItemArtwork?

    static let longTrackMs: Int64 = 10 * 60_000
    private let sessionKey = "player.session.v1"

    init(library: LibraryStore, resolver: StreamResolver, settings: SettingsStore) {
        self.library = library
        self.resolver = resolver
        self.settings = settings
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .pause
        configureSession()
        configureRemoteCommands()
        observePlayer()

        // Keep queued tracks in step with the library (favourites, renames, finished downloads).
        library.$tracks.dropFirst().sink { [weak self] _ in
            Task { @MainActor in self?.refreshQueueFromLibrary() }
        }.store(in: &cancellables)
        settings.$value.map { ($0.normalizeVolume, $0.skipSilence) }.removeDuplicates { $0 == $1 }.sink { [weak self] _ in
            Task { @MainActor in self?.applyAudioSettings() }
        }.store(in: &cancellables)
        restoreSession()
    }

    // MARK: public controls

    func playQueue(_ tracks: [Track], startIndex: Int = 0, shuffle shuffled: Bool = false) {
        guard !tracks.isEmpty else { return }
        flushListening()
        var list = tracks
        var start = min(max(0, startIndex), list.count - 1)
        if shuffled {
            originalQueue = tracks
            let first = list.remove(at: start)
            list.shuffle()
            list.insert(first, at: 0)
            if startIndex == 0 && shuffled { list.shuffle() }
            start = 0
        } else {
            originalQueue = nil
        }
        shuffle = shuffled
        queue = list
        index = start
        consecutiveSkips = 0
        load(autoplay: true)
        saveSession()
    }

    func playPause() { isPlaying ? pause() : play() }

    func play() {
        guard current != nil else { return }
        activateSession()
        if player.currentItem == nil {
            load(autoplay: true)
            return
        }
        if player.currentItem?.status == .failed { load(autoplay: true); return }
        isPlaying = true
        player.rate = effectiveRate
        updateNowPlaying()
    }

    func pause() {
        isPlaying = false
        isBuffering = false
        player.pause()
        flushListening()
        saveResumePosition()
        updateNowPlaying()
        saveSession()
    }

    func next() {
        guard !queue.isEmpty else { return }
        flushListening()
        saveResumePosition()
        if index + 1 < queue.count { index += 1 } else if repeatMode == .all || settings.value.loopQueue { index = 0 } else { return }
        errorRetries = 0
        load(autoplay: isPlaying || player.currentItem == nil)
        saveSession()
    }

    func previous() {
        guard !queue.isEmpty else { return }
        if currentSeconds > 3 || index == 0 {
            seek(toMs: 0)
            return
        }
        flushListening()
        saveResumePosition()
        index -= 1
        errorRetries = 0
        load(autoplay: isPlaying)
        saveSession()
    }

    func seek(toMs ms: Int64) {
        let t = CMTime(value: max(0, ms), timescale: 1000)
        clock.positionMs = max(0, ms)
        if player.currentItem == nil { pendingSeekMs = ms; return }
        player.seek(to: t, toleranceBefore: .zero, toleranceAfter: CMTime(value: 200, timescale: 1000)) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    func seek(by seconds: Double) {
        seek(toMs: Int64((currentSeconds + seconds) * 1000))
    }

    func skipTo(_ i: Int) {
        guard queue.indices.contains(i) else { return }
        flushListening()
        saveResumePosition()
        index = i
        errorRetries = 0
        load(autoplay: true)
        saveSession()
    }

    func playNext(_ t: Track) {
        if queue.isEmpty { playQueue([t]); return }
        if let existing = queue.firstIndex(where: { $0.id == t.id }), existing != index {
            queue.remove(at: existing)
            if existing < index { index -= 1 }
        } else if queue.indices.contains(index), queue[index].id == t.id { return }
        queue.insert(t, at: index + 1)
        saveSession()
    }

    func addToQueue(_ t: Track) {
        if queue.isEmpty { playQueue([t]); return }
        queue.append(t)
        saveSession()
    }

    func removeFromQueue(_ i: Int) {
        guard queue.indices.contains(i) else { return }
        if i == index {
            queue.remove(at: i)
            if queue.isEmpty { stop(); return }
            index = min(index, queue.count - 1)
            load(autoplay: isPlaying)
        } else {
            queue.remove(at: i)
            if i < index { index -= 1 }
        }
        saveSession()
    }

    func moveInQueue(from: IndexSet, to: Int) {
        let currentId = current?.id
        queue.move(fromOffsets: from, toOffset: to)
        if let id = currentId, let i = queue.firstIndex(where: { $0.id == id }) { index = i }
        saveSession()
    }

    func setShuffle(_ on: Bool) {
        guard on != shuffle else { return }
        shuffle = on
        guard let cur = current else { return }
        if on {
            originalQueue = queue
            var rest = queue
            rest.remove(at: index)
            rest.shuffle()
            queue = [cur] + rest
            index = 0
        } else if let orig = originalQueue {
            // Restore the original order, keeping tracks added meanwhile.
            let ids = Set(queue.map(\.id))
            var restored = orig.filter { ids.contains($0.id) }
            let restoredIds = Set(restored.map(\.id))
            restored += queue.filter { !restoredIds.contains($0.id) }
            queue = restored
            index = restored.firstIndex { $0.id == cur.id } ?? 0
            originalQueue = nil
        }
        updateRemoteState()
        saveSession()
    }

    func cycleRepeat() {
        repeatMode = repeatMode == .off ? .all : repeatMode == .all ? .one : .off
        updateRemoteState()
        saveSession()
    }

    func setSpeed(_ s: Float) {
        speed = min(3, max(0.25, s))
        if isPlaying { player.rate = effectiveRate }
        updateNowPlaying()
        saveSession()
    }

    /// minutes <= 0 cancels.
    func setSleepTimer(minutes: Int) {
        sleepTask?.cancel()
        sleepTask = nil
        sleepAtEndOfTrack = false
        guard minutes > 0 else { sleepEndsAt = nil; return }
        let ends = Date().addingTimeInterval(Double(minutes) * 60)
        sleepEndsAt = ends
        sleepTask = Task { [weak self] in
            let fade = 8.0
            let wait = max(0, ends.timeIntervalSinceNow - fade)
            try? await Task.sleep(nanoseconds: UInt64(wait * 1e9))
            guard !Task.isCancelled, let self = self else { return }
            let steps = 20
            for i in 0..<steps {
                self.player.volume = 1 - Float(i + 1) / Float(steps)
                try? await Task.sleep(nanoseconds: UInt64(fade / Double(steps) * 1e9))
                if Task.isCancelled { self.player.volume = 1; return }
            }
            self.pause()
            self.player.volume = 1
            self.sleepEndsAt = nil
            self.sleepTask = nil
        }
    }

    func setSleepAtEndOfTrack(_ on: Bool) {
        sleepTask?.cancel()
        sleepTask = nil
        sleepEndsAt = nil
        sleepAtEndOfTrack = on
    }

    func stop() {
        flushListening()
        loadTask?.cancel()
        loadingID = nil
        pendingSeekMs = nil
        itemObservers = []
        tapContext = nil
        artworkTask?.cancel()
        player.replaceCurrentItem(with: nil)
        isPlaying = false
        isBuffering = false
        queue = []
        index = -1
        clock.positionMs = 0
        clock.durationMs = 0
        updateNowPlaying()
        saveSession()
    }

    /// Drops tracks removed from the library from the queue.
    func removeTracks(_ ids: Set<String>) {
        guard queue.contains(where: { ids.contains($0.id) }) else { return }
        let wasCurrent = current.map { ids.contains($0.id) } ?? false
        let currentId = current?.id
        queue.removeAll { ids.contains($0.id) }
        if queue.isEmpty { stop(); return }
        if wasCurrent {
            index = min(max(0, index), queue.count - 1)
            load(autoplay: isPlaying)
        } else if let id = currentId, let i = queue.firstIndex(where: { $0.id == id }) {
            index = i
        }
        saveSession()
    }

    // MARK: clock

    func setClockRate(_ rate: ClockRate) {
        guard rate != clockRate else { return }
        clockRate = rate
        if let o = timeObserver { player.removeTimeObserver(o); timeObserver = nil }
        let interval: Double
        switch rate {
        case .off: return
        case .slow: interval = 1
        case .fast: interval = 0.25
        }
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: interval, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolatedCompat { self?.updateClock() }
        }
        updateClock()
    }

    private var currentSeconds: Double {
        if let ms = pendingSeekMs { return Double(ms) / 1000 }
        guard player.currentItem != nil else { return Double(clock.positionMs) / 1000 }
        let s = player.currentTime().seconds
        return s.isFinite ? s : Double(clock.positionMs) / 1000
    }

    private func updateClock() {
        guard let item = player.currentItem else { return }
        let pos = player.currentTime().seconds
        if pos.isFinite, pendingSeekMs == nil { clock.positionMs = Int64(pos * 1000) }
        let d = item.duration.seconds
        if d.isFinite && d > 0 { clock.durationMs = Int64(d * 1000) } else if let t = current, t.durationSec > 0 { clock.durationMs = t.durationSec * 1000 }
        if let r = item.loadedTimeRanges.last?.timeRangeValue {
            let end = (r.start + r.duration).seconds
            if end.isFinite { clock.bufferedMs = Int64(end * 1000) }
        }
    }

    // MARK: loading

    private var effectiveRate: Float { silenceBoost ? min(speed * 2.5, 3) : speed }

    private func load(autoplay: Bool, retry: Bool = false) {
        flushListening()
        loadTask?.cancel()
        itemObservers = []
        tapContext = nil
        player.replaceCurrentItem(with: nil)
        silenceBoost = false
        streamBackend = nil
        guard let track = current else { stop(); return }
        if !retry {
            errorRetries = 0
            excluded.removeAll(keepingCapacity: true)
            if loadingID != track.id { pendingSeekMs = nil }
            countedCurrent = false
        }
        loadingID = track.id
        isPlaying = autoplay
        isBuffering = true
        clock.positionMs = 0
        clock.bufferedMs = 0
        clock.durationMs = max(0, track.durationSec * 1000)
        spectrum.reset()
        updateNowPlaying(newTrack: true)
        if autoplay { activateSession() }

        loadTask = Task { [weak self] in
            guard let self = self else { return }
            let asset: AVURLAsset
            var loudness = track.loudnessDb
            var hls = false
            if let name = track.fileName, track.downloadState == .done, FileManager.default.fileExists(atPath: Paths.audioFile(name).path) {
                asset = AVURLAsset(url: Paths.audioFile(name))
                self.streamBackend = nil
            } else {
                do {
                    let s = try await self.resolver.resolve(track.id, exclude: self.excluded[track.id] ?? [], useCache: !retry, artwork: track.thumbnailUrl)
                    try Task.checkCancellation()
                    guard let url = URL(string: s.url) else { throw HttpError.badUrl("audio") }
                    hls = s.ext == "m3u8"
                    asset = AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": s.headers])
                    self.streamBackend = s.backend
                    loudness = s.loudnessDb ?? loudness
                    if track.loudnessDb == nil, let l = s.loudnessDb { self.library.update(track.id, persist: false) { $0.loudnessDb = l } }
                } catch {
                    if Task.isCancelled { return }
                    self.handleError(error, trackId: track.id)
                    return
                }
            }
            let item = AVPlayerItem(asset: asset)
            item.audioTimePitchAlgorithm = .timeDomain
            item.preferredForwardBufferDuration = track.downloadState == .done ? 0 : 15
            let ctx = TapContext(bus: self.spectrum)
            ctx.configure(gain: self.gain(for: loudness), skipSilence: self.settings.value.skipSilence)
            ctx.onSilenceChanged = { [weak self, weak ctx] silent in
                Task { @MainActor in
                    guard let self = self, let ctx = ctx, self.tapContext === ctx else { return }
                    self.silenceChanged(silent)
                }
            }
            self.tapContext = ctx
            // AVPlayer doesn't apply audio mixes to HTTP Live Streaming items.
            if !hls, let audio = try? await asset.loadTracks(withMediaType: .audio).first, !Task.isCancelled {
                item.audioMix = AudioTap.mix(for: audio, context: ctx)
            }
            guard !Task.isCancelled else { return }
            self.observe(item, trackId: track.id)
            self.player.replaceCurrentItem(with: item)
            if let ms = self.pendingSeekMs ?? self.resumePosition(for: track) {
                self.pendingSeekMs = nil
                await self.player.seek(to: CMTime(value: ms, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .positiveInfinity)
                guard !Task.isCancelled, self.player.currentItem === item else { return }
                self.clock.positionMs = ms
            }
            if self.isPlaying {
                self.player.rate = self.effectiveRate
            }
            self.updateNowPlaying()
        }
    }

    private func resumePosition(for t: Track) -> Int64? {
        let dur = t.durationSec * 1000
        guard dur > Self.longTrackMs, t.lastPositionMs >= 5_000, t.lastPositionMs < dur - 15_000 else { return nil }
        return t.lastPositionMs
    }

    private func gain(for loudnessDb: Double?) -> Float {
        guard settings.value.normalizeVolume else { return 1 }
        // YouTube's loudnessDb is relative to its playback reference; undo it within sensible bounds.
        let db = loudnessDb.map { min(6, max(-10, -$0)) } ?? 3
        return Float(pow(10, db / 20))
    }

    private func applyAudioSettings() {
        tapContext?.configure(gain: gain(for: current?.loudnessDb), skipSilence: settings.value.skipSilence)
        if !settings.value.skipSilence && silenceBoost { silenceChanged(false) }
    }

    private func silenceChanged(_ silent: Bool) {
        guard settings.value.skipSilence || !silent else { return }
        silenceBoost = silent
        if isPlaying { player.rate = effectiveRate }
    }

    private func observe(_ item: AVPlayerItem, trackId: String) {
        itemObservers = [
            item.observe(\.status, options: [.new]) { [weak self] item, _ in
                Task { @MainActor in
                    guard let self = self, self.player.currentItem === item else { return }
                    if item.status == .failed { self.handleError(item.error ?? AppError("Playback failed"), trackId: trackId) }
                    if item.status == .readyToPlay { self.updateClock(); self.updateNowPlaying() }
                }
            },
        ]
    }

    private func observePlayer() {
        player.publisher(for: \.timeControlStatus).receive(on: RunLoop.main).sink { [weak self] status in
            guard let self = self else { return }
            guard self.player.currentItem != nil, self.player.timeControlStatus == status else { return }
            self.isBuffering = status == .waitingToPlayAtSpecifiedRate && self.isPlaying
            if status == .playing && self.isPlaying {
                self.consecutiveSkips = 0
                self.countPlay()
                self.startListening()
            } else {
                self.flushListening()
            }
        }.store(in: &cancellables)

        NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime).receive(on: RunLoop.main).sink { [weak self] n in
            guard let self = self, (n.object as? AVPlayerItem) === self.player.currentItem else { return }
            self.itemEnded()
        }.store(in: &cancellables)

        NotificationCenter.default.publisher(for: .AVPlayerItemFailedToPlayToEndTime).receive(on: RunLoop.main).sink { [weak self] n in
            guard let self = self, (n.object as? AVPlayerItem) === self.player.currentItem, let id = self.current?.id else { return }
            let err = (n.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error) ?? AppError("Playback stopped")
            self.handleError(err, trackId: id)
        }.store(in: &cancellables)
    }

    private func itemEnded() {
        flushListening()
        if let t = current { library.savePosition(t.id, 0) }
        if sleepAtEndOfTrack {
            sleepAtEndOfTrack = false
            isPlaying = false
            if index + 1 < queue.count { index += 1; load(autoplay: false) }
            updateNowPlaying()
            return
        }
        if repeatMode == .one {
            seek(toMs: 0)
            player.rate = effectiveRate
            countedCurrent = false
            countPlay()
            startListening()
            return
        }
        if index + 1 < queue.count {
            index += 1
            load(autoplay: true)
        } else if repeatMode == .all || (settings.value.loopQueue && queue.count > 1) {
            index = 0
            load(autoplay: true)
        } else {
            isPlaying = false
            player.seek(to: .zero)
            clock.positionMs = 0
            updateNowPlaying()
        }
        saveSession()
    }

    private func handleError(_ error: Error, trackId: String) {
        guard current?.id == trackId else { return }
        let offline = ErrorText.isNetwork(error) || (error as? AllSourcesFailed)?.isNetworkOnly == true
        let ns = error as NSError
        let rejected = ns.domain == AVFoundationErrorDomain || [401, 403, 404, 410].contains((error as? HttpError).flatMap { if case .status(let c, _) = $0 { return c } else { return nil } } ?? 0)
        Task { await resolver.invalidate(trackId) }
        let wasPlaying = isPlaying
        flushListening()
        if errorRetries < 2 && !offline && streamBackend != nil {
            errorRetries += 1
            if rejected || errorRetries > 1, let b = streamBackend { excluded[trackId, default: []].insert(b) }
            pendingSeekMs = clock.positionMs > 0 ? clock.positionMs : nil
            load(autoplay: wasPlaying, retry: true)
            return
        }
        excluded[trackId] = nil
        errorRetries = 0
        if offline {
            isPlaying = false
            isBuffering = false
            player.pause()
            onMessage?("No internet connection")
            return
        }
        onMessage?("Couldn't play \u{201C}\(current?.title ?? "this track")\u{201D}")
        if index + 1 < queue.count && consecutiveSkips < queue.count {
            consecutiveSkips += 1
            index += 1
            load(autoplay: wasPlaying)
        } else {
            isPlaying = false
            isBuffering = false
            player.pause()
        }
    }

    private func refreshQueueFromLibrary() {
        guard !queue.isEmpty else { return }
        var changed = false
        var q = queue
        for i in q.indices {
            guard let t = library.track(q[i].id) else { continue }
            // Percentages are read directly from the library. Don't republish a whole playlist
            // and redraw every player observer for each new download chunk.
            var comparable = q[i]
            comparable.progress = t.progress
            if comparable != t { q[i] = t; changed = true }
        }
        if changed {
            let titleChanged = current?.title != q[safe: index]?.title
            queue = q
            if titleChanged { updateNowPlaying(newTrack: true) }
        }
    }

    // MARK: stats, positions, session

    private func countPlay() {
        guard !countedCurrent, let t = current else { return }
        countedCurrent = true
        if library.contains(t.id) { library.markPlayed(t.id) }
        if NavidromeId.isSong(t.id) {
            Task { await NavidromeClient.shared.scrobble(t.id, artwork: t.thumbnailUrl) }
        }
        library.stats.record(t.id, title: t.title, channel: t.channelName, ms: 0, plays: 1)
    }

    private func startListening() {
        guard listenStart == nil, let t = current else { return }
        listenStart = Date()
        listenTrack = t
        if tick == nil {
            tick = Timer.scheduledTimer(withTimeInterval: 20, repeats: true) { [weak self] _ in
                MainActor.assumeIsolatedCompat {
                    guard let self = self, self.isPlaying else { return }
                    self.flushListening(keepTiming: true)
                    self.saveResumePosition()
                }
            }
            tick?.tolerance = 5
        }
    }

    private func flushListening(keepTiming: Bool = false) {
        if let start = listenStart, let t = listenTrack {
            let ms = Int64(Date().timeIntervalSince(start) * 1000)
            if ms > 0 { library.stats.record(t.id, title: t.title, channel: t.channelName, ms: ms, plays: 0) }
        }
        if keepTiming && listenStart != nil {
            listenStart = Date()
        } else {
            listenStart = nil
            listenTrack = nil
            tick?.invalidate()
            tick = nil
        }
    }

    private func saveResumePosition() {
        guard let t = current, library.contains(t.id), t.durationSec * 1000 > Self.longTrackMs else { return }
        let pos = Int64(currentSeconds * 1000)
        if pos > 0 { library.update(t.id, persist: true) { $0.lastPositionMs = pos } }
    }

    private struct Session: Codable {
        var queue: [Track]
        var index: Int
        var positionMs: Int64
        var shuffle: Bool
        var repeatMode: RepeatMode
        var speed: Float
    }

    func saveSession() {
        let s = Session(queue: queue, index: index, positionMs: Int64(currentSeconds * 1000), shuffle: shuffle, repeatMode: repeatMode, speed: speed)
        if let d = try? JSONEncoder().encode(s) { UserDefaults.standard.set(d, forKey: sessionKey) }
    }

    private func restoreSession() {
        guard let d = UserDefaults.standard.data(forKey: sessionKey), let s = try? JSONDecoder().decode(Session.self, from: d), !s.queue.isEmpty else { return }
        queue = s.queue.map { library.track($0.id) ?? $0 }
        index = min(max(0, s.index), queue.count - 1)
        shuffle = s.shuffle
        repeatMode = s.repeatMode
        speed = s.speed
        clock.positionMs = s.positionMs
        clock.durationMs = max(0, (current?.durationSec ?? 0) * 1000)
        loadingID = current?.id
        pendingSeekMs = s.positionMs > 0 ? s.positionMs : nil
        // Not loaded until the user presses play: no network or audio session until then.
        updateNowPlaying(newTrack: true)
    }

    // MARK: audio session & remote controls

    private func configureSession() {
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .default, options: [])
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] n in
            guard let info = n.userInfo, let raw = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
            MainActor.assumeIsolatedCompat {
                guard let self = self else { return }
                if type == .began {
                    if self.isPlaying { self.wasInterrupted = true; self.pause() }
                } else if let optRaw = info[AVAudioSessionInterruptionOptionKey] as? UInt,
                          AVAudioSession.InterruptionOptions(rawValue: optRaw).contains(.shouldResume), self.wasInterrupted {
                    self.wasInterrupted = false
                    self.play()
                }
            }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] n in
            guard let raw = n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolatedCompat { if self?.isPlaying == true { self?.pause() } }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolatedCompat {
                self?.configureSessionCategory()
                if self?.current != nil { self?.load(autoplay: false) }
            }
        }
    }

    private var wasInterrupted = false

    private func configureSessionCategory() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, options: [])
    }

    private func activateSession() {
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    private func configureRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in self?.play(); return .success }
        c.pauseCommand.addTarget { [weak self] _ in self?.pause(); return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in self?.playPause(); return .success }
        c.nextTrackCommand.addTarget { [weak self] _ in self?.next(); return .success }
        c.previousTrackCommand.addTarget { [weak self] _ in self?.previous(); return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seek(toMs: Int64(e.positionTime * 1000))
            return .success
        }
        c.changeShuffleModeCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangeShuffleModeCommandEvent else { return .commandFailed }
            self?.setShuffle(e.shuffleType != .off)
            return .success
        }
        c.changeRepeatModeCommand.addTarget { [weak self] e in
            guard let self = self, let e = e as? MPChangeRepeatModeCommandEvent else { return .commandFailed }
            switch e.repeatType {
            case .off: self.repeatMode = .off
            case .one: self.repeatMode = .one
            default: self.repeatMode = .all
            }
            return .success
        }
        c.likeCommand.localizedTitle = "Favourite"
        c.likeCommand.addTarget { [weak self] _ in
            guard let self = self, let t = self.current, self.library.contains(t.id) else { return .noSuchContent }
            self.library.setFavorite(t.id, !t.favorite)
            return .success
        }
        c.skipForwardCommand.isEnabled = false
        c.skipBackwardCommand.isEnabled = false
        updateRemoteState()
    }

    private func updateRemoteState() {
        let c = MPRemoteCommandCenter.shared()
        c.changeShuffleModeCommand.currentShuffleType = shuffle ? .items : .off
        switch repeatMode {
        case .off: c.changeRepeatModeCommand.currentRepeatType = .off
        case .all: c.changeRepeatModeCommand.currentRepeatType = .all
        case .one: c.changeRepeatModeCommand.currentRepeatType = .one
        }
        c.likeCommand.isActive = current?.favorite ?? false
    }

    private var widgetState = WidgetState()
    private var widgetID: String?
    private func updateNowPlaying(newTrack: Bool = false) {
        if widgetID != current?.id || widgetState.playing != isPlaying || widgetState.title != (current?.title ?? "Listen") {
            if widgetID != current?.id { widgetState.artwork = nil }
            widgetID = current?.id
            widgetState.title = current?.title ?? "Listen"
            widgetState.artist = current?.channelName ?? "Open your library"
            widgetState.playing = isPlaying
            widgetState.date = Date()
            widgetState.publish()
        }
        guard let t = current else { MPNowPlayingInfoCenter.default().nowPlayingInfo = nil; return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: t.title,
            MPMediaItemPropertyArtist: t.channelName,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentSeconds,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? Double(speed) : 0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: Double(speed),
            MPNowPlayingInfoPropertyPlaybackQueueIndex: index,
            MPNowPlayingInfoPropertyPlaybackQueueCount: queue.count,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        let d = player.currentItem?.duration.seconds ?? .nan
        info[MPMediaItemPropertyPlaybackDuration] = d.isFinite && d > 0 ? d : Double(max(0, t.durationSec))
        if newTrack {
            nowPlayingArtwork = nil
            artworkTask?.cancel()
            let id = t.id, url = t.thumbnailUrl
            artworkTask = Task { [weak self] in
                guard let u = url, let img = await ImageLoader.shared.image(u, pixels: 600, trackId: id) else { return }
                let art = ImageLoader.cropLetterbox(img)
                guard let self = self, self.current?.id == id else { return }
                self.widgetState.artwork = art.jpegData(compressionQuality: 0.65)
                self.widgetState.publish()
                self.nowPlayingArtwork = MPMediaItemArtwork(boundsSize: art.size) { _ in art }
                self.updateNowPlaying()
            }
        }
        if let a = nowPlayingArtwork { info[MPMediaItemPropertyArtwork] = a }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        updateRemoteState()
    }
}

extension PlayerEngine {
    /// Demo mode only (simulator screenshots): shows a queue as playing without loading any audio.
    func showDemo(_ tracks: [Track], index i: Int, positionMs: Int64, playing: Bool) {
        queue = tracks
        index = min(max(0, i), tracks.count - 1)
        isPlaying = playing
        clock.durationMs = max(0, (current?.durationSec ?? 0) * 1000)
        clock.positionMs = positionMs
        clock.bufferedMs = min(clock.durationMs, positionMs + 600_000)
    }
}

extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}

extension MainActor {
    /// Runs [body] on the main actor from a callback that is already on the main thread (iOS 15-safe stand-in for
    /// `MainActor.assumeIsolated`, which needs iOS 17).
    static func assumeIsolatedCompat(_ body: @MainActor () -> Void) {
        if Thread.isMainThread {
            withoutActuallyEscaping(body) { b in
                let unchecked = unsafeBitCast(b, to: (() -> Void).self)
                unchecked()
            }
        } else {
            DispatchQueue.main.sync { assumeIsolatedCompat(body) }
        }
    }
}
