import SwiftUI
import UIKit

// MARK: - Levels

/// Smoothed music levels for drawing, read from the audio tap's spectrum. Mutated while drawing; never observed.
final class VisualizerLevels {
    var bands = [Float](repeating: 0, count: SpectrumBus.bandCount)
    var trails = Array(repeating: [Float](repeating: 0, count: SpectrumBus.bandCount), count: 6)
    var bass: Float = 0
    var energy: Float = 0
    var pulse: Float = 0
    var beatAge: Double = 99
    private var lastUpdate: Double = 0

    /// At most once per frame time, however many views read it.
    func update(_ bus: SpectrumBus, live: Bool, now: Double) {
        guard now - lastUpdate > 0.012 else { return }
        let elapsed = Float(min(0.08, now - lastUpdate))
        lastUpdate = now
        let attack = 1 - exp(-elapsed / 0.032)
        let release = 1 - exp(-elapsed / 0.14)
        let trail = 1 - exp(-elapsed / 0.052)
        let f = live ? bus.snapshot() : nil
        var sum: Float = 0
        for i in bands.indices {
            let target = f?.bands[i] ?? 0
            let cur = bands[i]
            bands[i] = cur + (target - cur) * (target > cur ? attack : release)
            sum += bands[i]
            var previous = bands[i]
            for j in trails.indices {
                let v = trails[j][i]
                previous = v + (previous - v) * trail
                trails[j][i] = previous
            }
        }
        energy = sum / Float(bands.count)
        bass = (bands[0] + bands[1] + bands[2]) / 3
        beatAge = f?.beatAge ?? 99
        pulse = beatAge < 3 ? Float(exp(-beatAge * 5.5)) : 0
    }
}

// MARK: - Seek bar

/// Played part as a line (waving while music plays), a thumb, then a thin track with the buffered part dotted.
struct SeekBar: View {
    var fraction: Double
    var buffered: Double = 0
    var amplitude: CGFloat = 0
    var phase: Double = 0
    var enabled = true
    var onScrub: (Double?) -> Void = { _ in }
    let onSeek: (Double) -> Void
    @EnvironmentObject var theme: Theme
    @State var scrub: Double?

    var body: some View {
        GeometryReader { geo in
            let c = theme.colors
            let inset: CGFloat = 10
            let w = max(1, geo.size.width - inset * 2)
            let f = CGFloat(min(1, max(0, scrub ?? fraction)))
            let x = inset + w * f
            let mid = geo.size.height / 2
            let b = CGFloat(min(1, max(0, buffered)))
            ZStack(alignment: .topLeading) {
                // Remaining track.
                Capsule().fill(c.hairlineStrong)
                    .frame(width: max(0, inset + w - x - 8), height: 4)
                    .position(x: (x + 8 + inset + w) / 2, y: mid)
                    .opacity(f < 0.995 ? 1 : 0)
                if b > f + 0.01 {
                    DitherImage(image: DitherCache.image("buffered", cols: 200, rows: 2, cell: 2, color: c.textTertiaryRGB) { _, _ in 0.5 })
                        .frame(width: max(0, min(inset + w * b, inset + w) - x - 8), height: 4)
                        .clipShape(Capsule())
                        .position(x: (x + 8 + min(inset + w * b, inset + w)) / 2, y: mid)
                }
                Circle().fill(c.textTertiary).frame(width: 6, height: 6).position(x: inset + w, y: mid)
                // Played.
                WaveLine(phase: phase, amplitude: amplitude * 4, wavelength: 22)
                    .stroke(c.accent, style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
                    .frame(width: max(0, x - inset - 7), height: 16)
                    .position(x: (inset + x - 7) / 2, y: mid)
                // Thumb.
                RoundedRectangle(cornerRadius: 2).fill(c.accent)
                    .frame(width: scrub != nil ? 6 : 4, height: scrub != nil ? 30 : 24)
                    .position(x: x, y: mid)
                    .animation(Motion.snappy, value: scrub != nil)
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { v in
                        guard enabled else { return }
                        let nf = Double(min(1, max(0, (v.location.x - inset) / w)))
                        if scrub == nil { Haptics.tick() }
                        scrub = nf
                        onScrub(nf)
                    }
                    .onEnded { _ in
                        guard enabled, let s = scrub else { return }
                        onSeek(s)
                        scrub = nil
                        onScrub(nil)
                    }
            )
        }
        .frame(height: 44)
        .opacity(enabled ? 1 : 0.5)
        .accessibilityElement()
        .accessibilityLabel("Playback position")
        .accessibilityValue("\(Int(fraction * 100)) percent")
        .accessibilityAdjustableAction { dir in
            switch dir {
            case .increment: onSeek(min(1, fraction + 0.05))
            case .decrement: onSeek(max(0, fraction - 0.05))
            @unknown default: break
            }
        }
    }
}

// MARK: - Mini player

/// The floating card above the nav: artwork, title, a play button ringed with progress, and next. Swipe to skip.
struct MiniPlayer: View {
    let track: Track
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var offset: CGFloat = 0

    var body: some View {
        let c = theme.colors
        let going = player.isPlaying || player.isBuffering
        HStack(spacing: 0) {
            Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: 140))
                .frame(width: 44, height: 44)
                .clipShape(StarShape(going ? .cookie9 : StarSpec(points: 9, inner: 0.995, round: 0.5)))
                .animation(Motion.springy, value: going)
                .padding(.leading, 10)
            VStack(alignment: .leading, spacing: 1) {
                Text(track.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                Text(player.isBuffering ? "Buffering\u{2026}" : track.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 12)
            .offset(x: offset * 0.6)
            .opacity(1 - min(0.8, Double(abs(offset)) / 200))
            ZStack {
                MiniProgressRing(buffering: player.isBuffering)
                    .frame(width: 46, height: 46)
                CircleButton(label: going ? "Pause" : "Play", size: 36, style: .filled, haptic: false, action: {
                    Haptics.tap()
                    player.playPause()
                }) { tint in PlayPauseIcon(playing: going, color: tint, size: 22) }
            }
            .padding(.leading, 6)
            CircleButton(.next, "Next track", size: .s, iconSize: 24) { player.next() }
                .padding(.trailing, 6)
        }
        .frame(height: 64)
        .contentShape(Rectangle())
        .onTapGesture { withAnimation(Motion.sheet) { router.playerExpanded = true } }
        .gesture(
            DragGesture(minimumDistance: 12)
                .onChanged { v in
                    if abs(v.translation.width) > abs(v.translation.height) { offset = v.translation.width }
                    else if v.translation.height < -30 { withAnimation(Motion.sheet) { router.playerExpanded = true } }
                }
                .onEnded { v in
                    let t = v.translation.width, p = v.predictedEndTranslation.width
                    if t < -72 || p < -220 { Haptics.tap(); player.next() }
                    else if t > 72 || p > 220 { Haptics.tap(); player.previous() }
                    withAnimation(Motion.snappy) { offset = 0 }
                }
        )
        .accessibilityAction(named: "Next track") { player.next() }
        .accessibilityAction(named: "Previous track") { player.previous() }
    }
}

/// Progress round the mini play button; the clock ticks slowly while only this is showing.
private struct MiniProgressRing: View {
    let buffering: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    var body: some View { Ring(clock: player.clock, buffering: buffering, theme: theme) }

    private struct Ring: View {
        @ObservedObject var clock: PlaybackClock
        let buffering: Bool
        let theme: Theme
        var body: some View {
            RingProgress(progress: clock.fraction, lineWidth: 2.5, track: theme.colors.hairlineStrong, fill: theme.colors.accent,
                         spinning: buffering && theme.richMotion)
        }
    }
}

// MARK: - Now Playing

struct NowPlayingScreen: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @Environment(\.scenePhase) var scenePhase
    @State var drag: CGFloat = 0
    @State var levels = VisualizerLevels()
    @State var backdrop: UIImage?
    @State var palette: [ImageLoader.RGB] = []

    /// The visualizer and moving parts run only while they can be seen and the music plays.
    private var animating: Bool {
        scenePhase == .active && router.playerExpanded && router.sheet == nil && router.modal == nil
            && player.isPlaying && !player.isBuffering && theme.richMotion && theme.visualizer
    }

    var body: some View {
        GeometryReader { geo in
            let compact = geo.size.height < 700
            let c = theme.colors
            ZStack(alignment: .top) {
                c.bg
                if let b = backdrop {
                    Image(uiImage: b).interpolation(.none).resizable()
                        .frame(width: geo.size.width, height: geo.size.height * 0.75 + geo.safeAreaInsets.top)
                        .offset(y: -geo.safeAreaInsets.top)
                        .transition(.opacity)
                }
                if let t = player.current {
                    content(t, compact: compact, size: geo.size)
                        .padding(.top, geo.safeAreaInsets.top)
                        .padding(.bottom, max(8, geo.safeAreaInsets.bottom))
                }
            }
            .ignoresSafeArea()
        }
        .offset(y: max(0, drag))
        .gesture(
            DragGesture(minimumDistance: 14)
                .onChanged { v in if v.translation.height > abs(v.translation.width) { drag = v.translation.height } }
                .onEnded { v in
                    if v.translation.height > 140 || v.predictedEndTranslation.height > 420 {
                        withAnimation(Motion.sheet) { router.playerExpanded = false }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { drag = 0 }
                    } else {
                        withAnimation(Motion.snappy) { drag = 0 }
                    }
                }
        )
        .onAppear { updateAnalysis() }
        .onDisappear { player.spectrum.analyze = false }
        .onChange(of: animating) { _ in updateAnalysis() }
        .task(id: player.current?.id) {
            levels = VisualizerLevels()
            await loadBackdrop()
        }
        .onChange(of: theme.colors) { _ in Task { await loadBackdrop() } }
    }

    private func updateAnalysis() {
        player.spectrum.analyze = animating
        if !animating { player.spectrum.reset() }
    }

    private func loadBackdrop() async {
        guard let t = player.current else { return }
        let bg = theme.colors.bgRGB
        let intensity = 0.42 * theme.dither + 0.08
        var img: UIImage?
        if let u = t.thumbnailUrl {
            img = u.hasPrefix("demo:") ? DemoArt.image(u, pixels: 120) : await ImageLoader.shared.image(u, pixels: 120, trackId: t.id)
        }
        guard !Task.isCancelled, t.id == player.current?.id else { return }
        guard let art = img else { palette = []; withAnimation { backdrop = nil }; return }
        let size = UIScreen.main.bounds.size
        let cell: CGFloat = 4
        let key = t.id
        let made: (UIImage?, [ImageLoader.RGB]) = await Task.detached(priority: .utility) {
            let pal = ImageLoader.palette(ImageLoader.cropLetterbox(art))
            let cols = Int(size.width / cell) + 1, rows = Int(size.height * 0.8 / cell) + 1
            return (Backdrop.image(key: key, palette: pal, bg: bg, cols: cols, rows: rows, cell: cell, intensity: intensity), pal)
        }.value
        guard t.id == player.current?.id else { return }
        palette = made.1
        withAnimation(.easeOut(duration: 0.5)) { backdrop = made.0 }
    }

    @ViewBuilder
    private func content(_ t: Track, compact: Bool, size: CGSize) -> some View {
        VStack(spacing: 0) {
            topBar
            ArtSlot(track: t, levels: levels, animating: animating && !theme.lightEffects, palette: palette)
                .padding(.horizontal, 24)
                .padding(.vertical, compact ? 8 : 18)
                .frame(maxHeight: .infinity)
            if theme.visualizer {
                SpectrumTrace(levels: levels, live: animating)
                    .frame(height: compact ? 38 : 54)
                    .accessibilityHidden(true)
            }
            TitleBlock(track: library.track(t.id) ?? t)
            Spacer().frame(height: compact ? 4 : 14)
            SeekSection(clock: player.clock, levels: levels, animating: animating && !theme.lightEffects)
            Spacer().frame(height: compact ? 2 : 10)
            Transport(compact: compact, levels: levels, animating: animating && !theme.lightEffects)
            Spacer().frame(height: compact ? 4 : 16)
            BottomActions(compact: compact)
            Spacer().frame(height: 8)
        }
    }

    private var topBar: some View {
        let c = theme.colors
        return HStack {
            CircleButton(.chevronDown, "Collapse player", style: .tonal, iconSize: 26) {
                withAnimation(Motion.sheet) { router.playerExpanded = false }
            }
            VStack(spacing: 2) {
                Overline("Now playing", color: c.textSecondary)
                if player.queue.count > 1 && player.index >= 0 {
                    Text("\(player.index + 1) / \(player.queue.count)").style(.monoSmall).foregroundColor(c.textTertiary)
                }
            }
            .frame(maxWidth: .infinity)
            CircleButton(.more, "Track options", style: .tonal) {
                if let t = player.current { router.present(.trackActions(t, playlistId: nil, showQueue: false)) }
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 60)
    }
}

/// The artwork, ringed by a dithered contour that follows the spectrum. Swipe to skip, double-tap a side to seek.
private struct ArtSlot: View {
    let track: Track
    let levels: VisualizerLevels
    let animating: Bool
    let palette: [ImageLoader.RGB]
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @State var swipe: CGFloat = 0
    @State var flash: Int = 0
    @State var flashShown = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            ZStack {
                if theme.ditherAccents > 0 {
                    halo(side: side)
                        .frame(width: side * 1.34, height: side * 1.34)
                        .opacity(theme.ditherAccents)
                        .allowsHitTesting(false)
                }
                ZStack {
                    Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: 720))
                    if flash != 0 {
                        HStack(spacing: 0) {
                            if flash > 0 { Spacer() }
                            ZStack {
                                DitherImage(image: DitherCache.image("flash", cols: 60, rows: 120, cell: 3, color: theme.colors.bgRGB) { _, _ in 0.72 })
                                Text(flash < 0 ? "\u{2212}10s" : "+10s").style(.mono).foregroundColor(theme.colors.text)
                                    .padding(.horizontal, 10).padding(.vertical, 6)
                                    .background(RoundedRectangle(cornerRadius: Radius.s).fill(theme.colors.bg))
                            }
                            .frame(width: side * 0.42)
                            if flash < 0 { Spacer() }
                        }
                        .opacity(flashShown ? 1 : 0)
                    }
                }
                .frame(width: side, height: side)
                .clipShape(RoundedRectangle(cornerRadius: side * 0.1, style: .continuous))
                .offset(x: swipe)
                .rotationEffect(.degrees(Double(swipe) / 40))
                .overlay(HStack(spacing: 0) {
                    Color.clear.contentShape(Rectangle()).onTapGesture(count: 2) { jump(-1) }
                    Color.clear.contentShape(Rectangle()).onTapGesture(count: 2) { jump(1) }
                })
                .gesture(swipeGesture(side: side))
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .accessibilityElement()
        .accessibilityLabel("Artwork for \(track.title)")
        .accessibilityAction(named: "Next track") { player.next() }
        .accessibilityAction(named: "Previous track") { player.previous() }
    }

    private func jump(_ dir: Int) {
        player.seek(by: Double(dir) * 10)
        Haptics.tick()
        flash = dir
        withAnimation(.easeOut(duration: 0.1)) { flashShown = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { withAnimation(.easeOut(duration: 0.24)) { flashShown = false } }
    }

    private func swipeGesture(side: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 16)
            .onChanged { v in if abs(v.translation.width) > abs(v.translation.height) { swipe = v.translation.width } }
            .onEnded { v in
                let t = v.translation.width, p = v.predictedEndTranslation.width
                let dir = (t < -side * 0.26 || p < -side * 0.8) ? -1 : (t > side * 0.26 || p > side * 0.8) ? 1 : 0
                if dir != 0 {
                    Haptics.tap()
                    withAnimation(.easeIn(duration: 0.16)) { swipe = CGFloat(dir) * side * 1.25 }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.16) {
                        dir < 0 ? player.next() : player.previous()
                        swipe = -CGFloat(dir) * side * 0.6
                        withAnimation(Motion.snappy) { swipe = 0 }
                    }
                } else {
                    withAnimation(Motion.snappy) { swipe = 0 }
                }
            }
    }

    @ViewBuilder
    private func halo(side: CGFloat) -> some View {
        let c = theme.colors
        let tint = palette.first.map { Color(red: $0.r, green: $0.g, blue: $0.b) } ?? c.accent
        // A fixed Bayer grid. Only the opacity changes on beats, never the pixel positions.
        let halo = RoundedRectangle(cornerRadius: side * 0.14, style: .continuous)
            .fill(LinearGradient(colors: [tint, c.accent], startPoint: .topLeading, endPoint: .bottomTrailing))
            .mask(DitherImage(image: DitherCache.image("sleeve", cols: 200, rows: 200, cell: 2, color: 0xffffff) { x, y in
                let radius = max(abs(x - 100), abs(y - 100))
                return max(0, min(0.8, Double(100 - radius) / 32))
            }))
        if animating {
            TimelineView(.animation(minimumInterval: 1.0 / 24, paused: false)) { ctx in
                let _ = levels.update(player.spectrum, live: true, now: ctx.date.timeIntervalSinceReferenceDate)
                halo.opacity(0.32 + 0.24 * Double(levels.bass))
            }
        } else {
            halo.opacity(0.32)
        }
    }
}

/// Six delayed traces follow the 16 measured frequency bands. Only the canvas ticks, with a
/// reduced frame rate and fewer paths on phones using Light effects.
private struct SpectrumTrace: View {
    let levels: VisualizerLevels
    let live: Bool
    @EnvironmentObject var theme: Theme
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var app: AppModel

    var body: some View {
        let tint = theme.colors.accent
        let light = theme.lightEffects
        let accents = theme.ditherAccents
        let bus = player.spectrum
        let dots = accents > 0 ? DitherCache.image("spectrum", cols: 240, rows: 32, cell: 2,
                                                  color: theme.colors.accentRGB) { _, _ in 0.25 } : nil
        if live {
            TimelineView(.animation(minimumInterval: light ? 1.0 / 20 : 1.0 / 30, paused: false)) { time in
                // Sample on the UI thread. A deferred Canvas draw must never mutate the shared levels.
                let now = time.date.timeIntervalSinceReferenceDate
                let _ = app.isDemo ? DemoData.sampleSpectrum(bus, now: now) : ()
                let _ = levels.update(bus, live: true, now: now)
                let bands = levels.bands
                let trails = levels.trails
                Canvas { context, size in
                    let dx = size.width / CGFloat(SpectrumBus.bandCount - 1)
                    for line in (0...(light ? 3 : 6)).reversed() {
                        let values = line == 0 ? bands : trails[line - 1]
                        let presence = min(1, Double(values.max() ?? 0) * 4)
                        if presence < 0.005 { continue }
                        let base = size.height * (0.68 + CGFloat(line) * 0.032)
                        let gain = size.height * 0.61 * (1 - CGFloat(line) * 0.07)
                        var path = Path()
                        var y = base - CGFloat(values[0]) * gain
                        path.move(to: CGPoint(x: 0, y: y))
                        for i in 1..<values.count {
                            let next = base - CGFloat(values[i]) * gain
                            path.addQuadCurve(to: CGPoint(x: (CGFloat(i) - 0.5) * dx, y: (y + next) / 2),
                                              control: CGPoint(x: CGFloat(i - 1) * dx, y: y))
                            y = next
                        }
                        path.addLine(to: CGPoint(x: size.width, y: y))
                        let opacity = presence * (line == 0 ? 0.85 : 0.44 - Double(line) * 0.057)
                        context.stroke(path, with: .color(tint.opacity(opacity)), lineWidth: line == 0 ? 1.5 : 0.85)
                        if line == 0, let dots = dots {
                            path.addLine(to: CGPoint(x: size.width, y: base))
                            path.addLine(to: CGPoint(x: 0, y: base))
                            path.closeSubpath()
                            context.clip(to: path)
                            context.opacity = 0.32 * presence * accents
                            context.draw(Image(uiImage: dots).interpolation(.none), in: CGRect(origin: .zero, size: size))
                        }
                    }
                }
            }
        }
    }
}

private struct TitleBlock: View {
    let track: Track
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @State var pop: CGFloat = 1

    var body: some View {
        let c = theme.colors
        let saved = app.isSaved(track.id)
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 0) {
                if !track.isDownloaded {
                    Overline(saved ? "Streaming \u{00B7} \(Fmt.downloadStatus(track))" : "Streaming", color: c.accent).padding(.bottom, 4)
                }
                Text(track.title).style(.headline).foregroundColor(c.text).lineLimit(2).minimumScaleFactor(0.9)
                Button {
                    guard let cid = track.channelId else { return }
                    withAnimation(Motion.sheet) { router.playerExpanded = false }
                    router.push(.channel(cid, nil))
                } label: {
                    Text(track.channelName).style(.body).foregroundColor(c.textSecondary).lineLimit(1).padding(.vertical, 4)
                }
                .buttonStyle(PressStyle(scale: 0.97))
                .disabled(track.channelId == nil)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if saved {
                Button {
                    Haptics.toggle()
                    library.setFavorite(track.id, !track.favorite)
                    pop = 0.7
                    withAnimation(Motion.bouncy) { pop = 1 }
                } label: {
                    Glyph(track.favorite ? .heartFill : .heart, size: 23, color: track.favorite ? c.accent : c.text)
                        .frame(width: 52, height: 52)
                        .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(c.raised))
                        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(track.favorite ? c.accent.opacity(0.45) : c.hairlineStrong, lineWidth: 1))
                        .scaleEffect(pop)
                }
                .buttonStyle(PressStyle(scale: 0.9))
                .accessibilityLabel(track.favorite ? "Remove from favourites" : "Add to favourites")
            } else {
                AddButton(added: false) { app.add(track.asVideo) }
            }
        }
        .padding(.leading, 24).padding(.trailing, 14)
    }
}

private struct SeekSection: View {
    @ObservedObject var clock: PlaybackClock
    let levels: VisualizerLevels
    let animating: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @State var scrub: Double?
    @State var calm: CGFloat = 0

    var body: some View {
        let c = theme.colors
        let shownMs = scrub.map { Int64($0 * Double(clock.durationMs)) } ?? clock.positionMs
        VStack(spacing: 0) {
            Group {
                if animating {
                    TimelineView(.animation(minimumInterval: 1.0 / 30, paused: false)) { ctx in
                        let now = ctx.date.timeIntervalSinceReferenceDate
                        let _ = levels.update(player.spectrum, live: true, now: now)
                        bar(phase: -now * 5.2, amplitude: calm * CGFloat(0.55 + 0.45 * min(1, levels.bass * 1.6 + levels.pulse * 0.6)))
                    }
                } else {
                    bar(phase: 0, amplitude: player.isPlaying ? calm * 0.6 : calm)
                }
            }
            .padding(.horizontal, 14)
            HStack {
                Text(Fmt.ms(shownMs)).style(.mono).foregroundColor(scrub != nil ? c.accent : c.textSecondary)
                Spacer()
                Text(clock.durationMs <= 0 ? "\u{2013}:\u{2013}\u{2013}" : "\u{2212}" + Fmt.ms(clock.durationMs - shownMs)).style(.mono).foregroundColor(c.textSecondary)
            }
            .padding(.horizontal, 24)
        }
        .onAppear { calm = player.isPlaying ? 1 : 0 }
        .onChange(of: player.isPlaying) { p in withAnimation(Motion.gentle) { calm = p ? 1 : 0 } }
    }

    private func bar(phase: Double, amplitude: CGFloat) -> some View {
        SeekBar(fraction: clock.fraction, buffered: clock.durationMs > 0 ? Double(clock.bufferedMs) / Double(clock.durationMs) : 0,
                amplitude: amplitude, phase: phase, enabled: clock.durationMs > 0, onScrub: { scrub = $0 }) { f in
            let target = Int64(f * Double(clock.durationMs))
            player.seek(toMs: target)
            clock.positionMs = target
        }
    }
}

private struct Transport: View {
    let compact: Bool
    let levels: VisualizerLevels
    let animating: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme

    var body: some View {
        HStack {
            ModeToggle(sym: .shuffle, label: "Shuffle", active: player.shuffle) {
                Haptics.toggle()
                player.setShuffle(!player.shuffle)
            }
            Spacer(minLength: 0)
            SkipButton(sym: .previous, label: "Previous", direction: -1) { player.previous() }
            Spacer(minLength: 0)
            PlayButton(size: compact ? 70 : 84, levels: levels, animating: animating)
            Spacer(minLength: 0)
            SkipButton(sym: .next, label: "Next", direction: 1) { player.next() }
            Spacer(minLength: 0)
            ModeToggle(sym: player.repeatMode == .one ? .repeatOne : .repeatAll, label: "Repeat", active: player.repeatMode != .off) {
                Haptics.tick()
                player.cycleRepeat()
            }
        }
        .padding(.horizontal, 12)
    }
}

private struct ModeToggle: View {
    let sym: Sym
    let label: String
    let active: Bool
    let action: () -> Void
    @EnvironmentObject var theme: Theme
    var body: some View {
        let c = theme.colors
        Button(action: action) {
            Glyph(sym, size: 21, color: active ? c.accent : c.text)
                .frame(width: 44, height: 44)
                .background(Circle().fill(active ? c.accentWash : c.raised))
                .overlay(Circle().strokeBorder(active ? c.accent.opacity(0.45) : c.hairline, lineWidth: 1))
                .animation(Motion.snappy, value: active)
        }
        .buttonStyle(PressStyle(scale: 0.86))
        .accessibilityLabel(label)
        .accessibilityValue(active ? "On" : "Off")
    }
}

/// Previous or next: the glyph darts the way it skips and springs back.
private struct SkipButton: View {
    let sym: Sym
    let label: String
    let direction: CGFloat
    let action: () -> Void
    @EnvironmentObject var theme: Theme
    @State var nudge: CGFloat = 0

    var body: some View {
        CircleButton(label: label, size: CircleSize.l.diameter, style: .tonal, action: {
            action()
            guard theme.richMotion else { return }
            withAnimation(.easeOut(duration: 0.09)) { nudge = 1 }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.09) { withAnimation(Motion.springy) { nudge = 0 } }
        }) { tint in
            Glyph(sym, size: CircleSize.l.icon, color: tint).offset(x: nudge * direction * 7)
        }
    }
}

/// A disc while stopped that blooms into a scalloped cookie, turning slowly and kicking with the beat, while music plays.
private struct PlayButton: View {
    let size: CGFloat
    let levels: VisualizerLevels
    let animating: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @State var base = Date()

    var body: some View {
        let going = player.isPlaying || player.isBuffering
        let spinning = going && animating
        Button {
            Haptics.tap()
            player.playPause()
        } label: {
            Group {
                if spinning {
                    TimelineView(.animation(minimumInterval: 1.0 / 30, paused: false)) { ctx in
                        let speed = player.isBuffering ? 150.0 : 26.0
                        let angle = (ctx.date.timeIntervalSince(base) * speed).truncatingRemainder(dividingBy: 360)
                        face(going: going, angle: angle, kick: kick(ctx.date.timeIntervalSinceReferenceDate))
                    }
                } else {
                    face(going: going, angle: 0, kick: 1)
                }
            }
        }
        .buttonStyle(PressStyle(scale: 0.88))
        .accessibilityLabel(going ? "Pause" : "Play")
    }

    private func kick(_ now: Double) -> CGFloat {
        guard animating else { return 1 }
        levels.update(player.spectrum, live: true, now: now)
        return 1 + CGFloat(levels.pulse) * 0.07
    }

    private func face(going: Bool, angle: Double, kick: CGFloat) -> some View {
        let c = theme.colors
        return ZStack {
            StarShape(.sunny, spin: -angle * 0.7)
                .stroke(player.isBuffering ? c.accent : c.hairlineStrong, lineWidth: 1.5)
                .opacity(going ? 1 : 0.4)
                .frame(width: size + 22, height: size + 22)
            StarShape(going ? .cookie12 : .circle, spin: going ? angle : 0)
                .fill(c.accent)
                .frame(width: size, height: size)
                .scaleEffect(kick)
                .animation(Motion.springy, value: going)
            PlayPauseIcon(playing: going, color: c.onAccent, size: 38)
        }
        .frame(width: size + 22, height: size + 22)
    }
}

private struct BottomActions: View {
    @State private var showLyrics = false
    let compact: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            let speed = Fmt.speed(player.speed)
            Spacer()
            action(label: "Playback speed", caption: "Speed", active: player.speed != 1) {
                router.present(.speed)
            } content: { tint in Text(speed).style(.mono).foregroundColor(tint).lineLimit(1) }
            Spacer()
            SleepCaption(compact: compact)
            Spacer()
            action(label: "Lyrics", caption: "Lyrics", active: false) { showLyrics = true } content: { tint in
                Image(systemName: "quote.bubble").foregroundColor(tint)
            }.sheet(isPresented: $showLyrics) { LyricsView(player: player, clock: player.clock) }
            Spacer()
            action(label: "Queue", caption: "Queue", active: false) {
                router.present(.queue)
            } content: { tint in Glyph(.queue, size: 22, color: tint) }
            Spacer()
        }
        .padding(.horizontal, 24)
    }

    private func action<C: View>(label: String, caption: String, active: Bool, onTap: @escaping () -> Void, @ViewBuilder content: @escaping (Color) -> C) -> some View {
        PlayerAction(label: label, caption: caption, active: active, compact: compact, onTap: onTap, content: content)
    }
}

private struct SleepCaption: View {
    let compact: Bool
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router

    var body: some View {
        if let ends = player.sleepEndsAt {
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                PlayerAction(label: "Sleep timer", caption: Fmt.ms(Int64(max(0, ends.timeIntervalSince(ctx.date)) * 1000) + 999), active: true, compact: compact,
                             onTap: { router.present(.sleep) }) { tint in Glyph(.moon, size: 20, color: tint) }
            }
        } else {
            PlayerAction(label: "Sleep timer", caption: player.sleepAtEndOfTrack ? "End of track" : "Sleep", active: player.sleepAtEndOfTrack, compact: compact,
                         onTap: { router.present(.sleep) }) { tint in Glyph(.moon, size: 20, color: tint) }
        }
    }
}

/// A round control with its name, or its current value, set small beneath.
private struct PlayerAction<C: View>: View {
    let label: String
    let caption: String
    let active: Bool
    let compact: Bool
    let onTap: () -> Void
    @ViewBuilder let content: (Color) -> C
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        VStack(spacing: 6) {
            Button {
                Haptics.tick()
                onTap()
            } label: {
                content(active ? c.accent : c.text)
                    .frame(width: compact ? 44 : 52, height: compact ? 44 : 52)
                    .background(Circle().fill(active ? c.accentWash : c.raised))
                    .overlay(Circle().strokeBorder(active ? c.accent.opacity(0.45) : c.hairline, lineWidth: 1))
            }
            .buttonStyle(PressStyle(scale: 0.88))
            .accessibilityLabel(label)
            if !compact {
                Text(caption.uppercased()).style(.monoSmall).foregroundColor(active ? c.accent : c.textTertiary).lineLimit(1)
            }
        }
        .frame(width: 96)
    }
}

// MARK: - Queue, speed and sleep sheets

struct QueueSheet: View {
    let maxHeight: CGFloat
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let ahead = player.queue.indices.filter { $0 > player.index }.reduce(Int64(0)) { $0 + max(0, player.queue[$1].durationSec) }
        VStack(spacing: 0) {
            SectionHeader(title: "Queue", note: plural(player.queue.count, "track") + (ahead > 0 ? " \u{00B7} \(Fmt.total(ahead)) ahead" : ""))
            ScrollViewReader { proxy in
                List {
                    ForEach(Array(player.queue.enumerated()), id: \.offset) { i, t in
                        row(i, t).id(i)
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(i == player.index ? c.accentWash : Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    .onMove { from, to in player.moveInQueue(from: from, to: to) }
                }
                .listStyle(.plain)
                .environment(\.editMode, .constant(.active))
                .frame(height: min(CGFloat(player.queue.count) * 68 + 8, maxHeight - 60))
                .onAppear { if player.index > 1 { proxy.scrollTo(player.index - 1, anchor: .top) } }
            }
        }
        .padding(.bottom, 8)
    }

    private func row(_ i: Int, _ t: Track) -> some View {
        let c = theme.colors
        let current = i == player.index
        return HStack(spacing: 12) {
            ZStack {
                Color.clear.overlay(RemoteImage(url: t.thumbnailUrl, trackId: t.id, pixels: 120))
                if current { c.bg.opacity(0.66); Equalizer(playing: player.isPlaying, size: 16) }
            }
            .frame(width: 44, height: 44)
            .clipShape(current ? ErasedShape(StarShape(.cookie9)) : ErasedShape(RoundedRectangle(cornerRadius: 10, style: .continuous)))
            VStack(alignment: .leading, spacing: 2) {
                Text(t.title).style(.bodyStrong).foregroundColor(current ? c.accent : c.text).lineLimit(1)
                Text("\(t.channelName)  \u{00B7}  \(Fmt.duration(t.durationSec))").style(.small).foregroundColor(c.textSecondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !current {
                Button { Haptics.tick(); player.removeFromQueue(i) } label: {
                    Glyph(.close, size: 14, color: c.textTertiary).frame(width: 36, height: 36).contentShape(Rectangle())
                }
                .buttonStyle(PressStyle(scale: 0.85))
                .accessibilityLabel("Remove from queue")
            }
        }
        .padding(.leading, 20).padding(.vertical, 12)
        .contentShape(Rectangle())
        .onTapGesture { Haptics.tick(); player.skipTo(i) }
    }
}

struct SpeedSheet: View {
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @State var scrub: Double?
    private let speeds: [Float] = [0.75, 1, 1.25, 1.5, 1.75, 2]
    private let lo: Float = 0.5, hi: Float = 3

    private func toSpeed(_ f: Double) -> Float { (((lo + Float(f) * (hi - lo)) * 20).rounded()) / 20 }

    var body: some View {
        let shown = scrub.map(toSpeed) ?? player.speed
        VStack(spacing: 0) {
            SectionHeader(title: "Playback speed")
            Text(Fmt.speed(shown)).style(.monoLarge).foregroundColor(theme.colors.text).padding(.vertical, 8)
            SeekBar(fraction: Double((player.speed - lo) / (hi - lo)), onScrub: { s in
                if let s = s, let old = scrub, toSpeed(s) != toSpeed(old) { Haptics.tick() }
                scrub = s
            }) { f in player.setSpeed(toSpeed(f)) }
            .padding(.horizontal, 14)
            HStack { Overline(Fmt.speed(lo)); Spacer(); Overline(Fmt.speed(hi)) }.padding(.horizontal, 24)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(speeds, id: \.self) { s in
                        Chip(label: Fmt.speed(s), selected: abs(player.speed - s) < 0.01) { player.setSpeed(s) }
                    }
                }
                .padding(.horizontal, 20)
            }
            .padding(.top, 14)
        }
        .padding(.bottom, 18)
    }
}

struct SleepSheet: View {
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var custom = 20
    private let presets = [15, 30, 45, 60]

    private func start(_ m: Int) {
        player.setSleepAtEndOfTrack(false)
        player.setSleepTimer(minutes: m)
        Haptics.tap()
        router.dismissSheet()
    }

    var body: some View {
        let c = theme.colors
        let active = player.sleepEndsAt != nil || player.sleepAtEndOfTrack
        VStack(spacing: 0) {
            SectionHeader(title: "Sleep timer", note: active ? "On" : nil)
            if active {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        if let ends = player.sleepEndsAt {
                            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                                Text(Fmt.ms(Int64(max(0, ends.timeIntervalSince(ctx.date)) * 1000) + 999)).style(.monoLarge).foregroundColor(c.accent)
                            }
                            Overline("until playback pauses")
                        } else {
                            Text("End of track").style(.headline).foregroundColor(c.accent)
                            Overline("playback pauses when this finishes")
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    PillButton("Turn off", style: .secondary) {
                        player.setSleepTimer(minutes: 0)
                        player.setSleepAtEndOfTrack(false)
                    }
                }
                .padding(.horizontal, 20).padding(.vertical, 8)
                Hairline().padding(.top, 6)
            }
            ForEach(presets, id: \.self) { m in SheetAction(.moon, "\(m) minutes") { start(m) } }
            SheetAction(player.sleepAtEndOfTrack ? .check : .note, "End of track") {
                player.setSleepTimer(minutes: 0)
                player.setSleepAtEndOfTrack(true)
                router.dismissSheet()
            }
            Hairline()
            HStack(spacing: 6) {
                Text("Custom").style(.body).foregroundColor(c.text).frame(maxWidth: .infinity, alignment: .leading)
                CircleButton(.minus, "Less time", size: .s, style: .outline) { custom = max(5, custom - 5) }
                Text("\(custom) min").style(.mono).foregroundColor(c.text).frame(minWidth: 64)
                CircleButton(.add, "More time", size: .s, style: .outline) { custom = min(240, custom + 5) }
                PillButton("Start") { start(custom) }.padding(.leading, 4)
            }
            .padding(.leading, 20).padding(.trailing, 16).padding(.top, 12)
        }
        .padding(.bottom, 12)
    }
}

private struct LyricsView: View {
    @ObservedObject var player: PlayerEngine
    @ObservedObject var clock: PlaybackClock
    @Environment(\.dismiss) private var dismiss
    @State private var lines = [Lyric]()
    @State private var status = "Looking up lyrics…"

    private var active: Int? {
        lines.lastIndex { line in line.time.map { $0 <= clock.positionMs } ?? false }
    }

    var body: some View {
        VStack {
            HStack {
                Text(player.current?.title ?? "Lyrics").font(.headline).lineLimit(2)
                Spacer()
                Button("Done") { dismiss() }
            }.padding()
            if lines.isEmpty { Text(status).foregroundColor(.secondary).padding() }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 18) {
                        ForEach(lines.indices, id: \.self) { i in
                            let line = lines[i]
                            Text(line.text).font(.title2.bold())
                                .foregroundColor(active == i ? .accentColor : .primary)
                                .onTapGesture { if let time = line.time { player.seek(toMs: time) } }
                                .id(i)
                        }
                    }.padding()
                }.onChange(of: active) { i in
                    if let i = i { withAnimation { proxy.scrollTo(i, anchor: .center) } }
                }
            }
            if let t = player.current {
                Text(NavidromeId.isSong(t.id) ? "Navidrome" : "Lyrics from LRCLIB").font(.caption)
            }
        }.task(id: player.current?.id) {
            lines = []
            status = "Looking up lyrics…"
            guard let t = player.current else { status = "Nothing playing"; return }
            do {
                let result = try await Lyric.load(t)
                guard !Task.isCancelled else { return }
                lines = result
                status = "No lyrics found"
            } catch {
                if !Task.isCancelled { status = "Couldn’t load lyrics" }
            }
        }
    }
}
