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

/// Played part as a line (waving while music plays), a thumb, then a thin track. With dither accents on, the
/// buffered stretch is dotted and its end dissolves into the track, and the thumb's rim breaks up into dots.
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
            let accents = theme.ditherAccents
            let held = scrub != nil
            ZStack(alignment: .topLeading) {
                // Remaining track.
                Capsule().fill(c.hairlineStrong)
                    .frame(width: max(0, inset + w - x - 8), height: 4)
                    .position(x: (x + 8 + inset + w) / 2, y: mid)
                    .opacity(f < 0.995 ? 1 : 0)
                if b > f + 0.01 {
                    bufferedStretch(from: x + 8, to: min(inset + w * b, inset + w), inset: inset, mid: mid)
                }
                Circle().fill(c.textTertiary).frame(width: 6, height: 6).position(x: inset + w, y: mid)
                // Played.
                WaveLine(phase: phase, amplitude: amplitude * 4, wavelength: 22)
                    .stroke(enabled ? c.accent : c.textTertiary, style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
                    .frame(width: max(0, x - inset - 7), height: 16)
                    .position(x: (inset + x - 7) / 2, y: mid)
                // Thumb, its rim dissolving into dots when dither accents are on.
                if accents > 0 && enabled {
                    DitherImage(image: SeekBar.rim(width: held ? 6 : 4, height: held ? 30 : 24, color: c.accentRGB))
                        .frame(width: (held ? 6 : 4) + SeekBar.rimCells * 2, height: (held ? 30 : 24) + SeekBar.rimCells * 2)
                        .opacity(0.5 + 0.5 * accents)
                        .position(x: x, y: mid)
                        .allowsHitTesting(false)
                }
                RoundedRectangle(cornerRadius: 2).fill(enabled ? c.accent : c.textTertiary)
                    .frame(width: held ? 6 : 4, height: held ? 30 : 24)
                    .position(x: x, y: mid)
                    .animation(Motion.snappy, value: held)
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

    /// The loaded stretch ahead of the thumb. With dither accents, dots anchored to the bar's start (so they never
    /// crawl as the thumb moves) that thin out to nothing over the last few points; otherwise a quiet solid line.
    @ViewBuilder
    private func bufferedStretch(from start: CGFloat, to end: CGFloat, inset: CGFloat, mid: CGFloat) -> some View {
        let c = theme.colors
        let accents = theme.ditherAccents
        if end > start {
            if accents > 0 {
                // Whole cells from the bar's start, in steps of two so the image isn't remade on every tick.
                let cols = max(2, Int((end - inset) / 2) * 2)
                let width = CGFloat(cols)
                let hidden = min(width, max(0, start - inset))
                let tail = Double(SeekBar.tailCells)
                DitherImage(image: DitherCache.image("buffered", cols: cols, rows: 4, cell: 1, color: c.accentRGB) { x, _ in
                    0.5 * min(1, Double(cols - x) / tail)
                })
                .frame(width: width, height: 4)
                .mask(HStack(spacing: 0) {
                    Color.clear.frame(width: hidden)
                    Color.black
                })
                .opacity(0.54 * (0.5 + 0.5 * accents))
                .position(x: inset + width / 2, y: mid)
            } else {
                Capsule().fill(c.textTertiary.opacity(0.55))
                    .frame(width: end - start, height: 4)
                    .position(x: (start + end) / 2, y: mid)
            }
        }
    }

    private static let tailCells = 16
    private static let rimCells: CGFloat = 4

    /// Dots around a [width] × [height] thumb that thin out to nothing a few points away from it.
    private static func rim(width: CGFloat, height: CGFloat, color: UInt32) -> UIImage? {
        let pad = Int(rimCells)
        let cols = Int(width) + pad * 2, rows = Int(height) + pad * 2
        return DitherCache.image("thumbRim", cols: cols, rows: rows, cell: 1, color: color) { x, y in
            let dx = max(0, max(pad - x, x - (cols - pad - 1)))
            let dy = max(0, max(pad - y, y - (rows - pad - 1)))
            let d = max(dx, dy)
            if d == 0 { return 0 }
            return 0.7 * (1 - Double(d - 1) / Double(pad))
        }
    }
}

// MARK: - Mini player

/// The floating card above the nav: artwork, title and artist over a short progress line, a play glyph and next.
/// Swipe to skip.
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
            // Title, artist and progress stack to the artwork's height.
            VStack(alignment: .leading, spacing: 0) {
                Text(track.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                Text(player.isBuffering ? "Buffering\u{2026}" : track.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                MiniProgress()
                    .padding(.top, 6)
                    .padding(.trailing, 4)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 12)
            .offset(x: offset * 0.6)
            .opacity(1 - min(0.8, Double(abs(offset)) / 200))
            CircleButton(label: going ? "Pause" : "Play", size: 44, style: .ghost, haptic: false, action: {
                Haptics.tap()
                player.playPause()
            }) { tint in PlayPauseIcon(playing: going, color: tint, size: 26) }
                .padding(.leading, 4)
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

/// A short rounded track under the title and artist. The played part has a rounded head; with dither accents on,
/// that head dissolves into the track over about 16 points instead. The clock ticks slowly while only this shows.
private struct MiniProgress: View {
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    var body: some View { Bar(clock: player.clock, colors: theme.colors, dither: theme.ditherAccents > 0) }

    private struct Bar: View {
        @ObservedObject var clock: PlaybackClock
        let colors: SlateColors
        let dither: Bool
        private let head: CGFloat = 16

        var body: some View {
            GeometryReader { geo in
                let w = geo.size.width
                let h = geo.size.height
                let end = w * CGFloat(clock.fraction)
                ZStack(alignment: .leading) {
                    Capsule().fill(colors.hairlineStrong)
                    if end > 0 {
                        if dither {
                            // Whole points, so the solid part and the dissolve meet without a seam.
                            let start = (end - min(head, end)).rounded()
                            HStack(spacing: 0) {
                                Rectangle().fill(colors.accent).frame(width: start)
                                DitherImage(image: DitherCache.image("miniHead", cols: Int(head), rows: 3, cell: 1, color: colors.accentRGB) { x, _ in
                                    1 - (Double(x) + 0.5) / 16
                                })
                                .frame(width: head, height: h)
                                .frame(width: max(0, end - start), height: h, alignment: .leading)
                                .clipped()
                            }
                            .frame(width: w, height: h, alignment: .leading)
                            .clipShape(Capsule())
                        } else {
                            Capsule().fill(colors.accent).frame(width: max(h, end), height: h)
                        }
                    }
                }
            }
            .frame(height: 3)
            .accessibilityHidden(true)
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
    @State var showLyrics = false

    /// The visualizer and moving parts run only while they can be seen and the music plays.
    private var animating: Bool {
        scenePhase == .active && router.playerExpanded && router.sheet == nil && router.modal == nil && !showLyrics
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
        // Outside the collapse gesture, so the lyrics scroll freely.
        .overlay(lyricsLayer)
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
        let moving = animating && !theme.lightEffects
        VStack(spacing: 0) {
            topBar
            // The artwork shares the 24 point margin of the title and the seek bar, and sits on its slot's floor so
            // the spectrum and title keep the same distance from it whatever its size.
            ArtSlot(track: t, levels: levels, animating: moving, palette: palette)
                .padding(.horizontal, 24)
                .padding(.top, compact ? 6 : 12)
                .padding(.bottom, compact ? 6 : 12)
                .frame(maxHeight: .infinity)
            if theme.visualizer {
                SpectrumTrace(levels: levels, live: animating)
                    .frame(height: compact ? 38 : 54)
                    .accessibilityHidden(true)
            } else {
                Spacer().frame(height: compact ? 6 : 12)
            }
            TitleBlock(track: library.track(t.id) ?? t)
            Spacer().frame(height: compact ? 2 : 12)
            SeekSection(clock: player.clock, levels: levels, animating: moving)
            Spacer().frame(height: compact ? 0 : 6)
            Transport(compact: compact)
            Spacer().frame(height: compact ? 4 : 14)
            BottomActions(compact: compact, lyricsOpen: showLyrics) {
                withAnimation(Motion.sheet) { showLyrics = true }
            }
            Spacer().frame(height: compact ? 4 : 10)
        }
    }

    private var topBar: some View {
        let c = theme.colors
        return HStack {
            CircleButton(.chevronDown, "Collapse player", style: .ghost, iconSize: 26) {
                withAnimation(Motion.sheet) { router.playerExpanded = false }
            }
            VStack(spacing: 1) {
                Text("Now playing").style(.button).foregroundColor(c.text).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                if player.queue.count > 1 && player.index >= 0 {
                    Text("\(player.index + 1) / \(player.queue.count)").style(.monoSmall).foregroundColor(c.textTertiary)
                        .accessibilityLabel("Track \(player.index + 1) of \(player.queue.count)")
                }
            }
            .frame(maxWidth: .infinity)
            CircleButton(.more, "Track options", style: .ghost) {
                if let t = player.current { router.present(.trackActions(t, playlistId: nil, showQueue: false)) }
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 60)
    }

    /// Lyrics open in the app's own sheet card over the player, rather than the system sheet.
    private var lyricsLayer: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                if showLyrics {
                    Color.black.opacity(0.52)
                        .ignoresSafeArea()
                        .onTapGesture { closeLyrics() }
                        .transition(.opacity)
                        .accessibilityLabel("Close lyrics")
                        .accessibilityAddTraits(.isButton)
                    LyricsView(player: player, clock: player.clock, onClose: closeLyrics)
                        .frame(height: geo.size.height * 0.88)
                        .frame(maxWidth: 560)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .bottom)
        }
        .allowsHitTesting(showLyrics)
    }

    private func closeLyrics() { withAnimation(Motion.sheet) { showLyrics = false } }
}

/// The artwork, ringed by a dithered contour that follows the spectrum. Swipe to skip, double-tap a side to seek;
/// small words in the margins beside it say so.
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

    /// The narrowest margin beside the artwork, which the double-tap hints sit in.
    private let gutter: CGFloat = 24

    var body: some View {
        GeometryReader { geo in
            let side = max(1, min(geo.size.width, geo.size.height))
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
                                flashShade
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
                hint(-1, side: side)
                hint(1, side: side)
            }
            .frame(width: geo.size.width, height: side)
            .frame(width: geo.size.width, height: geo.size.height, alignment: .bottom)
        }
        .accessibilityElement()
        .accessibilityLabel("Artwork for \(track.title). Swipe to change track, double tap a side to seek.")
        .accessibilityAction(named: "Next track") { player.next() }
        .accessibilityAction(named: "Previous track") { player.previous() }
        .accessibilityAction(named: "Forward 10 seconds") { jump(1) }
        .accessibilityAction(named: "Back 10 seconds") { jump(-1) }
    }

    /// Darkest at the edge that was tapped, thinning out towards the middle.
    @ViewBuilder
    private var flashShade: some View {
        let c = theme.colors
        if theme.dither > 0 {
            let left = flash < 0
            DitherImage(image: DitherCache.image(left ? "flashLeft" : "flashRight", cols: 60, rows: 120, cell: 3, color: c.bgRGB) { x, _ in
                let t = (Double(x) + 0.5) / 60
                return 0.85 * (left ? 1 - t : t)
            })
        } else {
            LinearGradient(colors: [c.bg.opacity(0.7), c.bg.opacity(0)],
                           startPoint: flash < 0 ? .leading : .trailing, endPoint: flash < 0 ? .trailing : .leading)
        }
    }

    /// Small words running up (back) or down (forward) the margin beside the artwork. Double tapping them seeks
    /// too. They clear out of the way while the artwork is swiped.
    private func hint(_ direction: Int, side: CGFloat) -> some View {
        // The full sentence doesn't fit beside small artwork.
        let roomy = side >= 240
        let words: String
        if roomy { words = direction < 0 ? "Double tap to go back 10 seconds" : "Double tap to go forward 10 seconds" }
        else { words = direction < 0 ? "Double tap \u{2212}10s" : "Double tap +10s" }
        return Text(words).style(.monoSmall).foregroundColor(theme.colors.textSecondary)
            .lineLimit(1)
            .truncationMode(.tail)
            .frame(width: side, height: 20)
            .contentShape(Rectangle())
            .onTapGesture(count: 2) { jump(direction) }
            .rotationEffect(.degrees(direction < 0 ? -90 : 90))
            .offset(x: CGFloat(direction) * (side + gutter) / 2)
            .opacity(1 - min(1, Double(abs(swipe) / gutter)))
            // The artwork already describes the gesture and offers it as an accessibility action.
            .accessibilityHidden(true)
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

/// Six delayed traces follow the 16 measured frequency bands, edge to edge. Their foot fades into the backdrop,
/// so there is no hard floor line above the title. Only the canvas ticks, with a reduced frame rate and fewer
/// paths on phones using Light effects.
private struct SpectrumTrace: View {
    let levels: VisualizerLevels
    let live: Bool
    @EnvironmentObject var theme: Theme
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var app: AppModel

    /// Where the quietest trace rests, as a fraction of the height.
    private static let rest: Double = 0.68

    var body: some View {
        let tint = theme.colors.accent
        let light = theme.lightEffects
        let accents = theme.ditherAccents
        let bus = player.spectrum
        // The dots under the main trace thin out to nothing towards its resting line.
        let dots = accents > 0 ? DitherCache.image("spectrumFoot", cols: 240, rows: 32, cell: 2,
                                                  color: theme.colors.accentRGB) { _, y in
            let f = (Double(y) + 0.5) / 32
            return 0.3 * min(1, max(0, (SpectrumTrace.rest - f) / 0.36))
        } : nil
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
                        let base = size.height * (CGFloat(SpectrumTrace.rest) + CGFloat(line) * 0.032)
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
                // Peaks stay bright; the resting traces at the foot fade out instead of drawing a floor.
                .mask(LinearGradient(stops: [
                    Gradient.Stop(color: .black, location: 0),
                    Gradient.Stop(color: .black, location: 0.4),
                    Gradient.Stop(color: Color.black.opacity(0.3), location: 0.66),
                    Gradient.Stop(color: .clear, location: 0.96),
                ], startPoint: .top, endPoint: .bottom))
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

    var body: some View {
        let c = theme.colors
        let saved = app.isSaved(track.id)
        VStack(alignment: .leading, spacing: 0) {
            if !track.isDownloaded {
                Text(saved ? "Streaming \u{00B7} \(Fmt.downloadStatus(track))" : "Streaming").style(.small).foregroundColor(c.accent)
                    .lineLimit(1).padding(.bottom, 2)
            }
            HStack(alignment: .top, spacing: 8) {
                Text(track.title).style(.headline).foregroundColor(c.text).lineLimit(2).minimumScaleFactor(0.9)
                    .frame(maxWidth: .infinity, alignment: .leading)
                // Centred on the title's first line without making the row any taller.
                Group {
                    if saved {
                        FavouriteToggle(favourite: track.favorite) {
                            library.setFavorite(track.id, !track.favorite)
                        }
                    } else {
                        AddButton(added: false) { app.add(track.asVideo) }.padding(2)
                    }
                }
                .frame(height: 30)
            }
            Button {
                guard let cid = track.channelId else { return }
                withAnimation(Motion.sheet) { router.playerExpanded = false }
                router.push(.channel(cid, nil))
            } label: {
                Text(track.channelName).style(.body).foregroundColor(c.textSecondary).lineLimit(1).padding(.vertical, 3)
            }
            .buttonStyle(PressStyle(scale: 0.97))
            .disabled(track.channelId == nil)
            .padding(.trailing, 48)
        }
        .padding(.leading, 24).padding(.trailing, 12)
    }
}

/// The favourite heart. Off, it is just the outline glyph; on, a soft cookie blooms out of a circle behind it and
/// turns a little as it settles, so the state reads without a box around it.
private struct FavouriteToggle: View {
    let favourite: Bool
    let onToggle: () -> Void
    @EnvironmentObject var theme: Theme
    @State var pop: CGFloat = 1

    var body: some View {
        let c = theme.colors
        let still = theme.reduceMotion
        Button {
            Haptics.toggle()
            let turningOn = !favourite
            onToggle()
            if turningOn && !still {
                pop = 0.72
                withAnimation(Motion.bouncy) { pop = 1 }
            }
        } label: {
            ZStack {
                StarShape(favourite ? .cookie9 : StarSpec(points: 9, inner: 0.995, round: 0.5), spin: favourite ? 36 : 0)
                    .fill(c.accent.opacity(0.2))
                    .scaleEffect(favourite ? 1 : 0.5)
                    .opacity(favourite ? 1 : 0)
                Glyph(favourite ? .heartFill : .heart, size: 24, color: favourite ? c.accent : c.textSecondary)
            }
            .frame(width: 44, height: 44)
            .scaleEffect(pop)
            .animation(still ? nil : Motion.springy, value: favourite)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle(scale: 0.86))
        .accessibilityLabel(favourite ? "Remove from favourites" : "Add to favourites")
        .accessibilityValue(favourite ? "On" : "Off")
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
            // The times tuck up under the track rather than sitting a full touch target below it.
            HStack {
                Text(Fmt.ms(shownMs)).style(.mono).foregroundColor(scrub != nil ? c.accent : c.textSecondary)
                Spacer()
                Text(clock.durationMs <= 0 ? "\u{2013}:\u{2013}\u{2013}" : "\u{2212}" + Fmt.ms(clock.durationMs - shownMs)).style(.mono).foregroundColor(c.textTertiary)
            }
            .padding(.horizontal, 24)
            .padding(.top, -8)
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

private func playSize(_ compact: Bool) -> CGFloat { compact ? 64 : 80 }

/// The transport's five columns. The actions row beneath uses the same columns, so its outer pair sits under
/// shuffle and repeat, the inner pair under the skips, and the play button has the space below it to itself.
private struct TransportGrid<Slot: View>: View {
    let compact: Bool
    let slot: (Int) -> Slot

    init(compact: Bool, @ViewBuilder slot: @escaping (Int) -> Slot) {
        self.compact = compact
        self.slot = slot
    }

    var body: some View {
        let skip = CircleSize.l.diameter
        let widths: [CGFloat] = [44, skip, playSize(compact), skip, 44]
        HStack(spacing: 0) {
            ForEach(0..<5, id: \.self) { i in
                if i > 0 { Spacer(minLength: 0) }
                slot(i).frame(width: widths[i])
            }
        }
        .padding(.horizontal, 12)
    }
}

private struct Transport: View {
    let compact: Bool
    @EnvironmentObject var player: PlayerEngine

    var body: some View {
        let repeatValue = player.repeatMode == .off ? "Off" : player.repeatMode == .one ? "One" : "All"
        TransportGrid(compact: compact) { i in
            switch i {
            case 0:
                ModeToggle(sym: .shuffle, label: "Shuffle", value: player.shuffle ? "On" : "Off", active: player.shuffle) {
                    Haptics.toggle()
                    player.setShuffle(!player.shuffle)
                }
            case 1:
                SkipButton(sym: .previous, label: "Previous", direction: -1) { player.previous() }
            case 2:
                PlayButton(size: playSize(compact))
            case 3:
                SkipButton(sym: .next, label: "Next", direction: 1) { player.next() }
            default:
                ModeToggle(sym: player.repeatMode == .one ? .repeatOne : .repeatAll, label: "Repeat", value: repeatValue,
                           active: player.repeatMode != .off) {
                    Haptics.tick()
                    player.cycleRepeat()
                }
            }
        }
    }
}

/// The squircle every secondary player control shares: just a glyph at rest, an accent glyph on an accent-wash
/// squircle while switched on, and squeezed under the finger.
private struct WashStyle: ButtonStyle {
    let active: Bool
    var size: CGFloat = 44
    let wash: Color
    let still: Bool

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && !still
        let corner: CGFloat = pressed ? 0.26 : active ? 0.34 : 0.5
        return configuration.label
            .frame(width: size, height: size)
            .background(SoftSquare(corner: corner).fill(active ? wash : wash.opacity(0)))
            .scaleEffect(pressed ? 0.9 : 1)
            .contentShape(Rectangle())
            .animation(still ? nil : (pressed ? Motion.press : Motion.snappy), value: corner)
    }
}

private struct ModeToggle: View {
    let sym: Sym
    let label: String
    let value: String
    let active: Bool
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button(action: action) {
            Glyph(sym, size: 22, color: active ? c.accent : c.textSecondary)
        }
        .buttonStyle(WashStyle(active: active, size: 44, wash: c.accentWash, still: theme.reduceMotion))
        .frame(width: 44, height: 44)
        .accessibilityLabel(label)
        .accessibilityValue(value)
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
        CircleButton(label: label, size: CircleSize.l.diameter, style: .ghost, action: {
            action()
            guard theme.richMotion else { return }
            withAnimation(.easeOut(duration: 0.09)) { nudge = 1 }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.09) { withAnimation(Motion.springy) { nudge = 0 } }
        }) { tint in
            Glyph(sym, size: CircleSize.l.icon, color: tint).offset(x: nudge * direction * 7)
        }
    }
}

/// The face of the one filled control: round while paused and a soft squircle while playing, so the shape itself
/// says which state it's in. Pressing squeezes it tighter and it springs back.
private struct PlayFaceStyle: ButtonStyle {
    let going: Bool
    let size: CGFloat
    let fill: Color
    let still: Bool

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && !still
        let corner: CGFloat = pressed ? 0.22 : going ? 0.3 : 0.5
        return ZStack {
            SoftSquare(corner: corner).fill(fill)
            configuration.label
        }
        .frame(width: size, height: size)
        .scaleEffect(pressed ? 0.92 : 1)
        .contentShape(Rectangle())
        .animation(still ? nil : (pressed ? Motion.press : Motion.springy), value: corner)
    }
}

/// Play and pause, filled with the accent. While audio loads, the glyph gives way to the shape-shifting loader.
private struct PlayButton: View {
    let size: CGFloat
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let going = player.isPlaying || player.isBuffering
        let loading = player.isBuffering && theme.richMotion
        Button {
            Haptics.tap()
            player.playPause()
        } label: {
            Group {
                if loading {
                    LoadingIndicator(size: size * 0.42, color: c.onAccent)
                } else {
                    PlayPauseIcon(playing: going, color: c.onAccent, size: size * 0.47)
                }
            }
        }
        .buttonStyle(PlayFaceStyle(going: going, size: size, fill: c.accent, still: theme.reduceMotion))
        .frame(width: max(size, 44), height: max(size, 44))
        .accessibilityLabel(going ? "Pause" : "Play")
        .accessibilityValue(player.isBuffering ? "Loading" : "")
    }
}

/// Speed and sleep under the left pair of transport columns, lyrics and queue under the right pair.
private struct BottomActions: View {
    let compact: Bool
    let lyricsOpen: Bool
    let onLyrics: () -> Void
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router

    var body: some View {
        let speed = Fmt.speed(player.speed)
        let fast = player.speed != 1
        TransportGrid(compact: compact) { i in
            switch i {
            case 0:
                PlayerAction(icon: "speedometer", label: "Playback speed", caption: fast ? speed : "Speed", value: speed,
                             active: fast, mono: fast) { router.present(.speed) }
            case 1:
                SleepAction()
            case 3:
                PlayerAction(icon: "quote.bubble", label: "Lyrics", caption: "Lyrics", active: lyricsOpen) { onLyrics() }
            case 4:
                PlayerAction(icon: Sym.queue.rawValue, label: "Queue", caption: "Queue", value: plural(player.queue.count, "track"),
                             active: false) { router.present(.queue) }
            default:
                EmptyView()
            }
        }
    }
}

private struct SleepAction: View {
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router

    var body: some View {
        if let ends = player.sleepEndsAt {
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                let left = Fmt.ms(Int64(max(0, ends.timeIntervalSince(ctx.date)) * 1000) + 999)
                PlayerAction(icon: Sym.moon.rawValue, label: "Sleep timer", caption: left, value: left, active: true, mono: true) {
                    router.present(.sleep)
                }
            }
        } else {
            let end = player.sleepAtEndOfTrack
            PlayerAction(icon: Sym.moon.rawValue, label: "Sleep timer", caption: end ? "End of track" : "Sleep", value: end ? "End of track" : "Off",
                         active: end) { router.present(.sleep) }
        }
    }
}

/// A secondary control: its glyph, with its name or current value set small beneath. Values that are numbers
/// (a speed, a countdown) are set in mono.
private struct PlayerAction: View {
    let icon: String
    let label: String
    let caption: String
    var value: String? = nil
    let active: Bool
    var mono = false
    let onTap: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button {
            Haptics.tick()
            onTap()
        } label: {
            VStack(spacing: 2) {
                Image(systemName: icon)
                    .font(.system(size: 21 * 0.8, weight: .semibold))
                    .foregroundColor(active ? c.accent : c.textSecondary)
                    .frame(width: 40, height: 40)
                    .background(SoftSquare(corner: active ? 0.34 : 0.5).fill(active ? c.accentWash : c.accentWash.opacity(0)))
                Text(caption)
                    .font(mono ? TypeStyle.mono.font : Fonts.sans(12, 400))
                    .foregroundColor(active ? c.accent : c.textTertiary)
                    .lineLimit(1)
            }
            .frame(width: 72)
            .contentShape(Rectangle())
            .animation(theme.reduceMotion ? nil : Motion.snappy, value: active)
        }
        .buttonStyle(PressStyle(scale: 0.9))
        .accessibilityLabel(label)
        .accessibilityValue(value ?? "")
    }
}

// MARK: - Queue, speed and sleep sheets

/// The player sheets' header: a title with a quiet line of detail beneath it, and an optional action on the right.
/// Sentence case and plain text, so the sheet's content leads rather than a badge.
private struct PlayerSheetHeader<Action: View>: View {
    let title: String
    let detail: String?
    let action: Action
    @EnvironmentObject var theme: Theme

    init(title: String, detail: String?, @ViewBuilder action: () -> Action) {
        self.title = title
        self.detail = detail
        self.action = action()
    }

    var body: some View {
        let c = theme.colors
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).style(.title).foregroundColor(c.text).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                if let d = detail, !d.isEmpty {
                    Text(d).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            action
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .frame(minHeight: 56)
        .padding(.bottom, 6)
    }
}

extension PlayerSheetHeader where Action == EmptyView {
    init(title: String, detail: String?) {
        self.init(title: title, detail: detail) { EmptyView() }
    }
}

struct QueueSheet: View {
    let maxHeight: CGFloat
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    private let rowHeight: CGFloat = 60

    var body: some View {
        let c = theme.colors
        let from = max(0, player.index)
        let ahead = player.queue.indices.filter { $0 >= from }.reduce(Int64(0)) { $0 + max(0, player.queue[$1].durationSec) }
        VStack(spacing: 0) {
            PlayerSheetHeader(title: "Queue", detail: plural(player.queue.count, "track") + (ahead > 0 ? " \u{00B7} \(Fmt.total(ahead)) ahead" : ""))
            ScrollViewReader { proxy in
                List {
                    ForEach(Array(player.queue.enumerated()), id: \.offset) { i, t in
                        row(i, t).id(i)
                            .listRowInsets(EdgeInsets())
                            // The playing track sits on an inset, rounded wash that also covers its drag handle.
                            .listRowBackground(
                                RoundedRectangle(cornerRadius: Radius.m, style: .continuous)
                                    .fill(i == player.index ? c.accentWash : Color.clear)
                                    .padding(.horizontal, 8)
                            )
                            .listRowSeparator(.hidden)
                    }
                    .onMove { from, to in player.moveInQueue(from: from, to: to) }
                }
                .listStyle(.plain)
                .environment(\.editMode, .constant(.active))
                .frame(height: min(CGFloat(player.queue.count) * rowHeight + 10, maxHeight - 72))
                .onAppear { if player.index > 1 { proxy.scrollTo(player.index - 1, anchor: .top) } }
            }
        }
        .padding(.bottom, 8)
    }

    private func row(_ i: Int, _ t: Track) -> some View {
        let c = theme.colors
        let current = i == player.index
        // Tracks already played step back, so the eye lands on what's playing and what's next.
        let played = !current && player.index >= 0 && i < player.index
        return HStack(spacing: 0) {
            HStack(spacing: 14) {
                ZStack {
                    Color.clear.overlay(RemoteImage(url: t.thumbnailUrl, trackId: t.id, pixels: 120))
                    if current { c.bg.opacity(0.72); Equalizer(playing: player.isPlaying, size: 16) }
                }
                .frame(width: 44, height: 44)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(t.title).style(.bodyStrong).foregroundColor(current ? c.accent : c.text).lineLimit(1)
                    Text(t.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(Fmt.duration(t.durationSec)).style(.mono).foregroundColor(current ? c.accent : c.textTertiary).lineLimit(1)
            }
            .opacity(played ? 0.5 : 1)
            if current {
                Color.clear.frame(width: 36, height: 36)
            } else {
                Button { Haptics.tick(); player.removeFromQueue(i) } label: {
                    Glyph(.close, size: 13, color: c.textTertiary).frame(width: 36, height: 36).contentShape(Rectangle())
                }
                .buttonStyle(PressStyle(scale: 0.85))
                .accessibilityLabel("Remove from queue")
            }
        }
        .padding(.leading, 20).padding(.vertical, 8)
        .contentShape(Rectangle())
        .onTapGesture { Haptics.tick(); player.skipTo(i) }
        .accessibilityAddTraits(current ? .isSelected : [])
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
        let c = theme.colors
        let shown = scrub.map(toSpeed) ?? player.speed
        VStack(spacing: 0) {
            PlayerSheetHeader(title: "Playback speed", detail: nil)
            Text(Fmt.speed(shown)).style(.monoLarge).foregroundColor(c.text).padding(.vertical, 8)
            SeekBar(fraction: Double((player.speed - lo) / (hi - lo)), onScrub: { s in
                if let s = s, let old = scrub, toSpeed(s) != toSpeed(old) { Haptics.tick() }
                scrub = s
            }) { f in player.setSpeed(toSpeed(f)) }
            .padding(.horizontal, 14)
            HStack {
                Text(Fmt.speed(lo)).style(.mono).foregroundColor(c.textTertiary)
                Spacer()
                Text(Fmt.speed(hi)).style(.mono).foregroundColor(c.textTertiary)
            }
            .padding(.horizontal, 24)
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
            PlayerSheetHeader(title: "Sleep timer", detail: nil)
            if active {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        if let ends = player.sleepEndsAt {
                            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                                Text(Fmt.ms(Int64(max(0, ends.timeIntervalSince(ctx.date)) * 1000) + 999)).style(.monoLarge).foregroundColor(c.accent)
                            }
                            Text("Until playback pauses").style(.small).foregroundColor(c.textSecondary)
                        } else {
                            Text("End of track").style(.headline).foregroundColor(c.accent)
                            Text("Playback pauses when this finishes").style(.small).foregroundColor(c.textSecondary)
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

// MARK: - Lyrics

/// Lyrics in the app's own sheet card. The sung line is full size in accent; the rest step back, lines already
/// sung a little further. Tap a timed line to seek.
private struct LyricsView: View {
    @ObservedObject var player: PlayerEngine
    @ObservedObject var clock: PlaybackClock
    let onClose: () -> Void
    @EnvironmentObject var theme: Theme
    @State private var lines = [Lyric]()
    @State private var status = "Looking up lyrics\u{2026}"
    @State private var loading = true
    @State private var drag: CGFloat = 0

    private var active: Int? {
        lines.lastIndex { line in line.time.map { $0 <= clock.positionMs } ?? false }
    }

    private var timed: Bool { lines.contains { $0.time != nil } }

    var body: some View {
        let c = theme.colors
        let source = player.current.map { NavidromeId.isSong($0.id) ? "Navidrome" : "LRCLIB" } ?? "LRCLIB"
        VStack(spacing: 0) {
            VStack(spacing: 0) {
                ZStack { Capsule().fill(c.hairlineStrong).frame(width: 40, height: 5) }
                    .frame(maxWidth: .infinity, minHeight: 24)
                PlayerSheetHeader(title: "Lyrics", detail: "From \(source)") {
                    PillButton("Done", style: .ghost, compact: true) { onClose() }
                }
            }
            .contentShape(Rectangle())
            .gesture(dragGesture)
            if let t = player.current {
                HStack(spacing: 14) {
                    Artwork(url: t.thumbnailUrl, trackId: t.id, radius: 10, pixels: 120).frame(width: 44, height: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(t.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                        Text(t.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    PlayButton(size: 44)
                }
                .padding(.leading, 20).padding(.trailing, 12).padding(.bottom, 8)
            }
            ZStack {
                if lines.isEmpty {
                    if loading {
                        LoadingIndicator(size: 32)
                    } else {
                        Text(status).style(.body).foregroundColor(c.textSecondary).padding(20)
                    }
                } else {
                    list
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(RoundedRectangle(cornerRadius: 28, style: .continuous).fill(c.surface))
        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(c.hairlineStrong, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .padding(.horizontal, 8)
        .padding(.bottom, 8)
        .offset(y: max(0, drag))
        .task(id: player.current?.id) {
            lines = []
            loading = true
            status = "Looking up lyrics\u{2026}"
            guard let t = player.current else { loading = false; status = "Nothing playing"; return }
            do {
                let result = try await Lyric.load(t)
                guard !Task.isCancelled else { return }
                lines = result
                status = "No lyrics found"
            } catch {
                if !Task.isCancelled { status = "Couldn\u{2019}t load lyrics" }
            }
            if !Task.isCancelled { loading = false }
        }
    }

    private var list: some View {
        let c = theme.colors
        let still = theme.reduceMotion
        return ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(lines.indices, id: \.self) { i in
                        line(i).id(i)
                    }
                }
                .padding(.top, 12)
                .padding(.bottom, timed ? 240 : 24)
            }
            // The list dissolves into the card at its top and bottom edges.
            .overlay(VStack(spacing: 0) {
                DitherFade(color: c.raw[1], solidEdge: .top, cell: 2).frame(height: 24)
                Spacer(minLength: 0)
                DitherFade(color: c.raw[1], solidEdge: .bottom, cell: 2).frame(height: 28)
            }
            .allowsHitTesting(false))
            .onAppear { if let i = active { proxy.scrollTo(i, anchor: .center) } }
            .onChange(of: active) { i in
                if let i = i { withAnimation(still ? nil : Motion.gentle) { proxy.scrollTo(i, anchor: .center) } }
            }
        }
    }

    @ViewBuilder
    private func line(_ i: Int) -> some View {
        let c = theme.colors
        let entry = lines[i]
        if timed {
            let now = active
            let current = i == now
            let past = now.map { i < $0 } ?? false
            Text(entry.text.isEmpty ? "\u{266A}" : entry.text).style(.headline)
                .foregroundColor(current ? c.accent : past ? c.textTertiary.opacity(0.7) : c.textTertiary)
                .scaleEffect(current ? 1 : 0.93, anchor: .leading)
                .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
                .padding(.horizontal, 20).padding(.vertical, 8)
                .contentShape(Rectangle())
                .onTapGesture {
                    guard let time = entry.time else { return }
                    Haptics.tick()
                    player.seek(toMs: clock.durationMs > 0 ? min(time, clock.durationMs) : time)
                }
                .animation(theme.reduceMotion ? nil : Motion.gentle, value: current)
                .accessibilityAddTraits(current ? .isSelected : [])
                .accessibilityHint(entry.time != nil ? "Seeks to this line" : "")
        } else {
            Text(entry.text).style(.title).foregroundColor(c.text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20).padding(.vertical, 3)
        }
    }

    private var dragGesture: some Gesture {
        DragGesture(minimumDistance: 8)
            .onChanged { v in
                guard v.translation.height > abs(v.translation.width) else { return }
                drag = v.translation.height
            }
            .onEnded { v in
                if v.translation.height > 110 || v.predictedEndTranslation.height > 320 {
                    onClose()
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { drag = 0 }
                } else {
                    withAnimation(Motion.snappy) { drag = 0 }
                }
            }
    }
}
