import SwiftUI
import UIKit

// MARK: - Formatting (same output as the Android app)

enum Fmt {
    static func duration(_ seconds: Int64) -> String {
        if seconds < 0 { return "\u{2013}:\u{2013}\u{2013}" }
        let h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }

    static func ms(_ ms: Int64) -> String { duration(max(0, ms) / 1000) }

    /// "3 h 12 min" for collections.
    static func total(_ seconds: Int64) -> String {
        let h = seconds / 3600, m = (seconds % 3600) / 60
        if h > 0 { return "\(h) h \(m) min" }
        if m > 0 { return "\(m) min" }
        return "\(max(0, seconds)) s"
    }

    static func bytes(_ b: Int64) -> String {
        if b <= 0 { return "0 MB" }
        let kb = Double(b) / 1024, mb = kb / 1024, gb = mb / 1024
        if gb >= 1 { return String(format: "%.1f GB", gb) }
        if mb >= 10 { return "\(Int(mb.rounded())) MB" }
        if mb >= 1 { return String(format: "%.1f MB", mb) }
        return "\(max(1, Int(kb.rounded()))) KB"
    }

    static func count(_ n: Int64) -> String {
        func trim(_ v: Double, _ suffix: String) -> String {
            let t = v >= 100 ? String(Int(v)) : String(format: "%.1f", v).replacingOccurrences(of: ".0", with: "")
            return t + suffix
        }
        if n >= 1_000_000_000 { return trim(Double(n) / 1e9, "B") }
        if n >= 1_000_000 { return trim(Double(n) / 1e6, "M") }
        if n >= 1_000 { return trim(Double(n) / 1e3, "K") }
        return String(n)
    }

    static func speed(_ s: Float) -> String {
        var t = String(format: "%.2f", s)
        while t.hasSuffix("0") { t.removeLast() }
        if t.hasSuffix(".") { t.removeLast() }
        return t + "\u{00D7}"
    }

    static func videoMeta(_ v: VideoItem) -> String {
        var parts: [String] = []
        if v.viewCount >= 0 { parts.append("\(count(v.viewCount)) views") }
        if let u = v.uploadedText, !u.isEmpty { parts.append(u) }
        return parts.joined(separator: " \u{00B7} ")
    }

    static func downloadStatus(_ t: Track) -> String {
        switch t.downloadState {
        case .queued: return "Queued"
        case .resolving: return "Finding audio"
        case .downloading: return "Downloading \(Int((min(1, max(0, t.progress)) * 100).rounded()))%"
        case .failed: return (t.errorMessage?.nilIfBlank).map { "Failed \u{00B7} \($0)" } ?? "Download failed"
        case .paused: return "Paused"
        case .streaming: return "Streaming"
        case .done: return "On device"
        }
    }
}

// MARK: - Icons

/// SF Symbols standing in for the Android app's rounded Material icons.
enum Sym: String {
    case home = "house", homeFill = "house.fill"
    case search = "magnifyingglass"
    case library = "rectangle.stack", libraryFill = "rectangle.stack.fill"
    case server = "server.rack"
    case settings = "gearshape", settingsFill = "gearshape.fill"
    case add = "plus", minus = "minus"
    case play = "play.fill"
    case trash = "trash"
    case check = "checkmark", checkCircle = "checkmark.circle.fill", taskAlt = "checkmark.circle"
    case share = "square.and.arrow.up"
    case close = "xmark"
    case queue = "music.note.list"
    case person = "person", personFill = "person.fill"
    case more = "ellipsis"
    case shuffle = "shuffle"
    case refresh = "arrow.clockwise", restart = "arrow.counterclockwise"
    case note = "music.note"
    case heart = "heart", heartFill = "heart.fill"
    case rename = "pencil"
    case next = "forward.end.fill", previous = "backward.end.fill"
    case northWest = "arrow.up.left"
    case link = "link"
    case history = "clock.arrow.circlepath"
    case moon = "moon.fill"
    case playlistPlay = "play.circle"
    case playlistAdd = "text.badge.plus"
    case back = "chevron.left", chevronDown = "chevron.down", chevronRight = "chevron.right"
    case timer = "timer", schedule = "clock"
    case sortAlpha = "textformat", sort = "arrow.up.arrow.down"
    case repeatAll = "repeat", repeatOne = "repeat.1"
    case info = "info.circle"
    case drag = "line.3.horizontal"
    case downloaded = "arrow.down.circle"
    case checklist = "checklist"
    case download = "arrow.down.to.line"
    case wifi = "wifi.slash"
    case sparkle = "sparkles"
}

struct Glyph: View {
    let sym: Sym
    var size: CGFloat = 22
    var color: Color? = nil
    var weight: Font.Weight = .semibold

    init(_ sym: Sym, size: CGFloat = 22, color: Color? = nil, weight: Font.Weight = .semibold) {
        self.sym = sym; self.size = size; self.color = color; self.weight = weight
    }

    var body: some View {
        Image(systemName: sym.rawValue)
            .font(.system(size: size * 0.8, weight: weight))
            .foregroundColor(color)
            .rotationEffect(sym == .more ? .degrees(90) : .zero)
            .frame(width: size, height: size)
    }
}

/// Two quads that are the halves of a triangle when paused and two bars when playing.
struct PlayPauseShape: Shape {
    var t: CGFloat
    var animatableData: CGFloat { get { t } set { t = newValue } }

    func path(in r: CGRect) -> Path {
        let w = r.width, h = r.height
        func m(_ a: CGFloat, _ b: CGFloat) -> CGFloat { a + (b - a) * t }
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: r.minX + w * x, y: r.minY + h * y) }
        var p = Path()
        p.move(to: pt(m(0.28, 0.24), m(0.17, 0.18)))
        p.addLine(to: pt(m(0.565, 0.42), m(0.33, 0.18)))
        p.addLine(to: pt(m(0.565, 0.42), m(0.67, 0.82)))
        p.addLine(to: pt(m(0.28, 0.24), m(0.83, 0.82)))
        p.closeSubpath()
        p.move(to: pt(m(0.555, 0.58), m(0.325, 0.18)))
        p.addLine(to: pt(m(0.85, 0.76), m(0.497, 0.18)))
        p.addLine(to: pt(m(0.85, 0.76), m(0.503, 0.82)))
        p.addLine(to: pt(m(0.555, 0.58), m(0.675, 0.82)))
        p.closeSubpath()
        return p
    }
}

struct PlayPauseIcon: View {
    let playing: Bool
    var color: Color
    var size: CGFloat = 24
    var body: some View {
        PlayPauseShape(t: playing ? 1 : 0)
            .fill(color)
            .frame(width: size, height: size)
            .animation(Motion.snappy, value: playing)
    }
}

/// The Android "Insights" glyph: a rising line with two sparkles. (The SF equivalent needs iOS 16.)
struct InsightsIcon: View {
    var color: Color
    var size: CGFloat = 24
    var body: some View {
        ZStack {
            Path { p in
                p.move(to: CGPoint(x: 0.14, y: 0.74))
                p.addLine(to: CGPoint(x: 0.38, y: 0.5))
                p.addLine(to: CGPoint(x: 0.58, y: 0.66))
                p.addLine(to: CGPoint(x: 0.86, y: 0.38))
            }
            .applying(CGAffineTransform(scaleX: size, y: size))
            .stroke(color, style: StrokeStyle(lineWidth: size * 0.09, lineCap: .round, lineJoin: .round))
            sparkle.offset(x: -size * 0.2, y: -size * 0.28)
            sparkle.scaleEffect(0.7).offset(x: size * 0.08, y: -size * 0.33)
        }
        .frame(width: size, height: size)
    }

    private var sparkle: some View {
        StarShape(StarSpec(points: 4, inner: 0.3, round: 0.1)).fill(color).frame(width: size * 0.24, height: size * 0.24)
    }
}

// MARK: - Press feedback

/// Scale-down on press, like the Android `tappable` modifier.
struct PressStyle: ButtonStyle {
    var scale: CGFloat = 0.94
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? scale : 1)
            .animation(configuration.isPressed ? .easeOut(duration: 0.08) : Motion.press, value: configuration.isPressed)
    }
}

/// A row-style press: a faint fill instead of shrinking.
struct RowPressStyle: ButtonStyle {
    @EnvironmentObject var theme: Theme
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(theme.colors.text.opacity(configuration.isPressed ? 0.05 : 0))
            .scaleEffect(configuration.isPressed ? 0.985 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

extension View {
    /// Tap plus an optional long press, with the given press style. Long press fires a haptic.
    func onTapAndHold(_ tap: @escaping () -> Void, hold: (() -> Void)?) -> some View {
        modifier(TapHold(tap: tap, hold: hold))
    }
}

private struct TapHold: ViewModifier {
    let tap: () -> Void
    let hold: (() -> Void)?
    @EnvironmentObject var theme: Theme
    @State var pressing = false

    func body(content: Content) -> some View {
        content
            .contentShape(Rectangle())
            .background(theme.colors.text.opacity(pressing ? 0.05 : 0))
            .onTapGesture { tap() }
            .onLongPressGesture(minimumDuration: 0.42, maximumDistance: 12, pressing: { p in
                withAnimation(.easeOut(duration: p ? 0.08 : 0.2)) { pressing = p }
            }, perform: {
                if let h = hold { Haptics.heavy(); h() }
            })
    }
}

// MARK: - Buttons

enum CircleSize {
    case s, m, l, xl
    var diameter: CGFloat { switch self { case .s: return 36; case .m: return 44; case .l: return 60; case .xl: return 76 } }
    var icon: CGFloat { switch self { case .s: return 18; case .m: return 22; case .l: return 30; case .xl: return 36 } }
}

enum CircleStyle { case ghost, tonal, filled, outline }

struct CircleButton<Label: View>: View {
    var label: String
    var size: CGFloat = 44
    var style: CircleStyle = .ghost
    var active = false
    var enabled = true
    var haptic = true
    let action: () -> Void
    @ViewBuilder var content: (Color) -> Label
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let fill: Color
        let line: Color
        let tint: Color
        switch (style, active) {
        case (.filled, _), (_, true): fill = c.accent; line = .clear; tint = c.onAccent
        case (.tonal, _): fill = c.raised; line = c.hairlineStrong; tint = c.text
        case (.outline, _): fill = .clear; line = c.hairlineStrong; tint = c.text
        case (.ghost, _): fill = .clear; line = .clear; tint = c.text
        }
        return Button {
            if haptic { Haptics.tap() }
            action()
        } label: {
            ZStack {
                Circle().fill(fill)
                if line != .clear { Circle().strokeBorder(line, lineWidth: style == .outline ? 1.5 : 1) }
                content(enabled ? tint : c.textTertiary)
            }
            .frame(width: size, height: size)
            .contentShape(Circle())
            .frame(minWidth: 44, minHeight: 44)
        }
        .buttonStyle(PressStyle(scale: 0.86))
        .disabled(!enabled)
        .accessibilityLabel(label)
    }
}

extension CircleButton where Label == Glyph {
    init(_ sym: Sym, _ label: String, size: CircleSize = .m, style: CircleStyle = .ghost, active: Bool = false, tint: Color? = nil,
         iconSize: CGFloat? = nil, enabled: Bool = true, action: @escaping () -> Void) {
        self.label = label
        self.size = size.diameter
        self.style = style
        self.active = active
        self.enabled = enabled
        self.action = action
        let s = iconSize ?? size.icon
        self.content = { t in Glyph(sym, size: s, color: tint ?? t) }
    }
}

enum PillStyle { case primary, secondary, ghost, danger }

struct PillButton: View {
    let title: String
    var sym: Sym? = nil
    var style: PillStyle = .primary
    var compact = false
    var loading = false
    var enabled = true
    var expand = false
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    /// Stretches the capsule itself (a plain `.frame(maxWidth:)` would only widen the empty space around it).
    func expanded() -> PillButton { var b = self; b.expand = true; return b }

    init(_ title: String, sym: Sym? = nil, style: PillStyle = .primary, compact: Bool = false, loading: Bool = false, enabled: Bool = true, action: @escaping () -> Void) {
        self.title = title; self.sym = sym; self.style = style; self.compact = compact; self.loading = loading; self.enabled = enabled; self.action = action
    }

    var body: some View {
        let c = theme.colors
        let dim = !enabled
        let fill: Color
        let line: Color?
        let tint: Color
        switch style {
        case .primary: fill = dim ? c.high : c.accent; line = nil; tint = dim ? c.textTertiary : c.onAccent
        case .secondary: fill = c.raised; line = c.hairlineStrong; tint = c.text
        case .danger: fill = c.raised; line = c.hairlineStrong; tint = c.danger
        case .ghost: fill = .clear; line = nil; tint = c.accent
        }
        return Button {
            if style == .primary { Haptics.tap() } else { Haptics.tick() }
            action()
        } label: {
            HStack(spacing: 8) {
                if loading { LoadingIndicator(size: 18, color: tint) }
                else if let s = sym { Glyph(s, size: 18, color: tint) }
                Text(title).style(.button).foregroundColor(tint).lineLimit(1)
            }
            .padding(.horizontal, compact ? 16 : 22)
            .frame(maxWidth: expand ? .infinity : nil, minHeight: compact ? 36 : 48)
            .background(Capsule().fill(fill))
            .overlay(Capsule().strokeBorder(line ?? .clear, lineWidth: 1))
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle(scale: 0.95))
        .disabled(dim || loading)
    }
}

/// One-tap "add to library": the plus draws itself into a checkmark.
struct AddButton: View {
    let added: Bool
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button {
            Haptics.tap()
            action()
        } label: {
            ZStack {
                Circle().fill(c.accentWash).opacity(added ? 1 : 0).scaleEffect(added ? 1 : 0.7)
                Circle().strokeBorder(added ? c.accent.opacity(0.45) : c.hairlineStrong, lineWidth: 1)
                Glyph(.add, size: 18, color: c.text, weight: .medium)
                    .rotationEffect(.degrees(added ? 180 : 0))
                    .scaleEffect(added ? 0.2 : 1)
                    .opacity(added ? 0 : 1)
                CheckShape()
                    .trim(from: 0, to: added ? 1 : 0)
                    .stroke(c.accent, style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
            }
            .frame(width: 32, height: 32)
            .frame(width: 44, height: 44)
            .contentShape(Circle())
            .animation(Motion.bouncy, value: added)
        }
        .buttonStyle(PressStyle(scale: 0.86))
        .disabled(added)
        .accessibilityLabel(added ? "In library" : "Add to library")
    }
}

struct CheckShape: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: r.minX + r.width * 0.31, y: r.minY + r.height * 0.52))
        p.addLine(to: CGPoint(x: r.minX + r.width * 0.44, y: r.minY + r.height * 0.65))
        p.addLine(to: CGPoint(x: r.minX + r.width * 0.70, y: r.minY + r.height * 0.37))
        return p
    }
}

// MARK: - Toggles and choosers

struct SlateToggle: View {
    @Binding var isOn: Bool
    var enabled = true
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        ZStack(alignment: isOn ? .trailing : .leading) {
            Capsule().fill(isOn ? c.accent : c.bg)
            Capsule().strokeBorder(isOn ? Color.clear : c.hairlineStrong, lineWidth: 1)
            StarShape(isOn ? .cookie9 : StarSpec(points: 9, inner: 0.995, round: 0.5), spin: isOn ? 40 : 0)
                .fill(isOn ? c.onAccent : c.textTertiary)
                .frame(width: isOn ? 22 : 18, height: isOn ? 22 : 18)
                .padding(.horizontal, isOn ? 4 : 6)
        }
        .frame(width: 52, height: 30)
        .opacity(enabled ? 1 : 0.45)
        .animation(Motion.bouncy, value: isOn)
        .contentShape(Capsule())
        .onTapGesture {
            guard enabled else { return }
            Haptics.toggle()
            isOn.toggle()
        }
        .accessibilityAddTraits(.isButton)
        .accessibilityValue(isOn ? "On" : "Off")
    }
}

/// A row of equal pills; the chosen one fills with the accent. [counts] adds a small number after a label.
struct SegmentedTabs<T: Hashable>: View {
    let items: [(T, String)]
    @Binding var selection: T
    var counts: [T: Int] = [:]
    var height: CGFloat = 44
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 3) {
            ForEach(items.indices, id: \.self) { i in
                let value = items[i].0
                let label = items[i].1
                let on = value == selection
                Button {
                    guard !on else { return }
                    Haptics.tick()
                    withAnimation(Motion.snappy) { selection = value }
                } label: {
                    HStack(spacing: 5) {
                        Text(label).style(.bodyStrong).foregroundColor(on ? c.onAccent : c.textSecondary).lineLimit(1).minimumScaleFactor(0.75)
                        if let n = counts[value], n > 0 {
                            Text("\(n)").style(.monoSmall).foregroundColor(on ? c.onAccent : c.textSecondary)
                        }
                    }
                    .padding(.horizontal, 6)
                    .frame(maxWidth: .infinity, minHeight: height)
                    .background(Capsule().fill(on ? c.accent : c.surface))
                    .overlay(Capsule().strokeBorder(on ? Color.clear : c.hairline, lineWidth: 1))
                    .contentShape(Capsule())
                }
                .buttonStyle(PressStyle(scale: 0.95))
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }
}

struct Chip: View {
    let label: String
    var selected: Bool
    var sym: Sym? = nil
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button {
            Haptics.tick()
            action()
        } label: {
            HStack(spacing: 6) {
                if let s = sym { Glyph(s, size: 14, color: selected ? c.onAccent : c.textSecondary) }
                Text(label).style(.small).foregroundColor(selected ? c.onAccent : c.text).lineLimit(1)
            }
            .padding(.horizontal, 14)
            .frame(height: 34)
            .background(Capsule().fill(selected ? c.accent : c.raised))
            .overlay(Capsule().strokeBorder(selected ? Color.clear : c.hairlineStrong, lineWidth: 1))
        }
        .buttonStyle(PressStyle(scale: 0.94))
        .animation(Motion.snappy, value: selected)
    }
}

// MARK: - Text bits

struct Overline: View {
    let text: String
    var color: Color? = nil
    @EnvironmentObject var theme: Theme
    init(_ text: String, color: Color? = nil) { self.text = text; self.color = color }
    var body: some View { Text(text.uppercased()).style(.overline).foregroundColor(color ?? theme.colors.textTertiary).lineLimit(1) }
}

struct CountBadge: View {
    let text: String
    @EnvironmentObject var theme: Theme
    var body: some View {
        Text(text).style(.monoSmall).lineLimit(1).foregroundColor(theme.colors.textSecondary)
            .padding(.horizontal, 9).padding(.vertical, 3)
            .background(Capsule().fill(theme.colors.high))
    }
}

/// A section title with its little shape mark, optional count and trailing action.
struct SectionHeader: View {
    let title: String
    var count: Int? = nil
    var note: String? = nil
    var action: String? = nil
    var onAction: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 0) {
            ShapeMark(seed: title).fill(c.accent).frame(width: 22, height: 22)
            Text(title).style(.title).foregroundColor(c.text).lineLimit(1).padding(.leading, 14).layoutPriority(1)
            if let n = count, n > 0 { CountBadge(text: "\(n)").padding(.leading, 10) }
            if let n = note { CountBadge(text: n).padding(.leading, 10) }
            Spacer(minLength: 8)
            if let a = action, let f = onAction {
                Button {
                    Haptics.tick()
                    f()
                } label: {
                    Text(a).style(.button).foregroundColor(c.accent).padding(.horizontal, 12).frame(minHeight: 40).contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .frame(minHeight: 44)
    }
}

struct DurationBadge: View {
    let text: String
    @EnvironmentObject var theme: Theme
    var body: some View {
        Text(text).style(.monoSmall).foregroundColor(theme.colors.text)
            .padding(.horizontal, 7).padding(.vertical, 2)
            .background(Capsule().fill(theme.colors.bg.opacity(0.86)))
    }
}

struct Hairline: View {
    @EnvironmentObject var theme: Theme
    var body: some View { Rectangle().fill(theme.colors.hairline).frame(height: 1 / UIScreen.main.scale) }
}

// MARK: - Artwork

struct Artwork: View {
    let url: String?
    var trackId: String? = nil
    var radius: CGFloat = Radius.s
    var pixels: Int = 200
    var crop = true
    var body: some View {
        Color.clear
            .overlay(RemoteImage(url: url, trackId: trackId, pixels: pixels, crop: crop))
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }
}

struct Avatar: View {
    let url: String?
    var seed: String = ""
    var body: some View {
        Color.clear
            .overlay(RemoteImage(url: url, trackId: nil, pixels: 160, crop: false))
            .clipShape(Circle())
    }
}

// MARK: - Equalizer and loading

/// The now-playing marker: little columns of square cells, in keeping with the dither grid.
struct Equalizer: View {
    let playing: Bool
    var color: Color? = nil
    var size: CGFloat = 18
    @EnvironmentObject var theme: Theme

    var body: some View {
        let tint = color ?? theme.colors.accent
        if playing && theme.richMotion && !theme.lightEffects {
            // Levels are 5 steps tall, so 12 updates a second look the same as 60 and cost far less.
            TimelineView(.periodic(from: .now, by: 1.0 / 12)) { ctx in
                cells(phase: ctx.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.1) / 1.1, tint: tint)
            }
        } else {
            cells(phase: playing ? 0.35 : 0.18, tint: tint)
        }
    }

    private func cells(phase p: Double, tint: Color) -> some View {
        Canvas { g, sz in Equalizer.draw(&g, sz, phase: p, tint: tint) }
            .frame(width: size, height: size)
    }

    private static func draw(_ g: inout GraphicsContext, _ sz: CGSize, phase p: Double, tint: Color) {
        let rows = 5
        let cols = 3
        let ch: CGFloat = sz.height / CGFloat(rows)
        let cw: CGFloat = sz.width / CGFloat(cols * 2 - 1)
        for c in 0..<cols {
            let arg: Double = (p * Double(c + 1) + Double(c) * 0.31) * 2 * Double.pi
            let wave: Double = sin(arg)
            let level = Int((1 + (wave + 1) / 2 * Double(rows - 1)).rounded())
            for r in 0..<level {
                let x: CGFloat = CGFloat(c * 2) * cw
                let y: CGFloat = sz.height - CGFloat(r + 1) * ch
                g.fill(Path(CGRect(x: x, y: y, width: cw, height: ch - 1)), with: .color(tint))
            }
        }
    }
}

/// Morphing, turning shapes in place of a spinner, as on Android.
struct LoadingIndicator: View {
    var size: CGFloat = 36
    var color: Color? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        if theme.richMotion {
            TimelineView(.periodic(from: .now, by: 0.65)) { ctx in
                shape(Int(ctx.date.timeIntervalSinceReferenceDate / 0.65))
            }
            .accessibilityLabel("Loading")
        } else {
            shape(0).accessibilityLabel("Loading")
        }
    }

    private func shape(_ step: Int) -> some View {
        let spec = StarSpec.loading[step % StarSpec.loading.count]
        return StarShape(StarSpec(points: 10, inner: spec.inner, round: spec.round), spin: Double(step % 9) * 40)
            .fill(color ?? theme.colors.accent)
            .frame(width: size, height: size)
            .animation(Motion.springy, value: step)
    }
}

/// A thin circular progress used around play buttons and by downloads.
struct RingProgress: View {
    var progress: Double
    var lineWidth: CGFloat = 2.5
    var track: Color
    var fill: Color
    var spinning = false
    @State var angle: Double = 0

    var body: some View {
        ZStack {
            Circle().stroke(track, lineWidth: lineWidth)
            if spinning {
                Circle().trim(from: 0, to: 0.25)
                    .stroke(fill, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                    .rotationEffect(.degrees(angle - 90))
                    .onAppear { withAnimation(.linear(duration: 1.1).repeatForever(autoreverses: false)) { angle = 360 } }
            } else if progress > 0 {
                Circle().trim(from: 0, to: CGFloat(min(1, progress)))
                    .stroke(fill, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
        }
        .padding(lineWidth / 2)
    }
}

// MARK: - Downloads

/// Per-track download state. Tapping cancels an active download and retries a failed or paused one.
struct DownloadIndicator: View {
    let track: Track
    let onRetry: () -> Void
    let onCancel: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let st = track.downloadState
        if st == .streaming {
            Button(action: onRetry) { Glyph(.download, size: 18, color: c.textSecondary).frame(width: 40, height: 40) }
                .accessibilityLabel("Download audio")
        } else if st == .done {
            Glyph(.downloaded, size: 16, color: c.textTertiary, weight: .medium).frame(width: 24, height: 24).accessibilityLabel("Downloaded")
        } else {
            let retry = st == .failed || st == .paused
            Button {
                Haptics.tap()
                retry ? onRetry() : onCancel()
            } label: {
                ZStack {
                    switch st {
                    case .queued:
                        Circle().stroke(c.textTertiary, style: StrokeStyle(lineWidth: 1.6, dash: [3, 3])).padding(0.8)
                    case .resolving:
                        RingProgress(progress: 0, lineWidth: 1.6, track: c.hairline, fill: c.accent, spinning: theme.richMotion)
                    case .downloading:
                        RingProgress(progress: track.progress, lineWidth: 1.6, track: c.hairlineStrong, fill: c.accent)
                            .animation(.easeOut(duration: 0.3), value: track.progress)
                    case .failed:
                        Circle().stroke(c.danger.opacity(0.55), lineWidth: 1.6).padding(0.8)
                    default:
                        Circle().stroke(c.hairlineStrong, lineWidth: 1.6).padding(0.8)
                    }
                    Glyph(st == .failed ? .refresh : st == .paused ? .play : .close, size: retry ? 15 : 11,
                          color: st == .failed ? c.danger : c.textSecondary, weight: .bold)
                }
                .frame(width: 26, height: 26)
                .frame(width: 40, height: 40)
                .contentShape(Circle())
            }
            .buttonStyle(PressStyle(scale: 0.86))
            .accessibilityLabel(st == .failed ? "Download failed. Retry" : st == .paused ? "Download paused. Resume" : "\(Fmt.downloadStatus(track)). Cancel download")
        }
    }
}

// MARK: - Rows

struct SelectionBox: View {
    let selected: Bool
    @EnvironmentObject var theme: Theme
    var body: some View {
        let c = theme.colors
        ZStack {
            Circle().fill(selected ? c.accent : Color.clear)
            Circle().strokeBorder(selected ? c.accent : c.hairlineStrong, lineWidth: 1)
            if selected { Glyph(.check, size: 15, color: c.onAccent, weight: .bold) }
        }
        .frame(width: 22, height: 22)
        .animation(Motion.snappy, value: selected)
    }
}

struct TrackRow: View {
    let track: Track
    var isCurrent = false
    var isPlaying = false
    var selectionMode = false
    var selected = false
    var showDownload = true
    let onTap: () -> Void
    var onHold: (() -> Void)? = nil
    var onMore: (() -> Void)? = nil
    var onRetry: (() -> Void)? = nil
    var onCancel: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let done = track.downloadState == .done
        HStack(spacing: 0) {
            if selectionMode { SelectionBox(selected: selected).padding(.trailing, 14).transition(.move(edge: .leading).combined(with: .opacity)) }
            ZStack {
                Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: 160))
                if isCurrent {
                    c.bg.opacity(0.66)
                    Equalizer(playing: isPlaying)
                }
            }
            .frame(width: 52, height: 52)
            .clipShape(isCurrent ? ErasedShape(StarShape(.cookie9)) : ErasedShape(RoundedRectangle(cornerRadius: Radius.s, style: .continuous)))
            .animation(Motion.springy, value: isCurrent)
            VStack(alignment: .leading, spacing: 3) {
                Text(track.title).style(.bodyStrong).foregroundColor(isCurrent ? c.accent : c.text).lineLimit(1)
                HStack(spacing: 0) {
                    if track.favorite { Glyph(.heartFill, size: 11, color: c.accent).padding(.trailing, 6) }
                    Text(done ? track.channelName : Fmt.downloadStatus(track)).style(.small)
                        .foregroundColor(track.downloadState == .failed ? c.danger : c.textSecondary).lineLimit(1)
                    Text(Fmt.duration(track.durationSec)).style(.monoSmall).foregroundColor(c.textTertiary).padding(.leading, 8).fixedSize()
                }
                if track.downloadState == .downloading || track.downloadState == .resolving {
                    DitherProgressBar(progress: track.progress, height: 3, indeterminate: track.downloadState == .resolving)
                        .padding(.top, 2).padding(.trailing, 8)
                }
            }
            .padding(.leading, 14)
            Spacer(minLength: 6)
            if !selectionMode {
                if showDownload { DownloadIndicator(track: track, onRetry: onRetry ?? {}, onCancel: onCancel ?? {}) }
                if let m = onMore { CircleButton(.more, "More options for \(track.title)", size: .s, tint: c.textTertiary, iconSize: 20, action: m) }
            } else {
                Spacer().frame(width: 12)
            }
        }
        .padding(.leading, 20).padding(.trailing, 8).padding(.vertical, 9)
        .background(selected ? c.accentWash : Color.clear)
        .onTapAndHold(onTap, hold: onHold)
        .animation(Motion.snappy, value: selectionMode)
    }
}

struct VideoRow: View {
    let video: VideoItem
    var showChannel = true
    var saved = false
    var selectionMode = false
    var selected = false
    let onTap: () -> Void
    var onHold: (() -> Void)? = nil
    var onAdd: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var app: AppModel

    var body: some View {
        let c = theme.colors
        HStack(spacing: 0) {
            HStack(spacing: 0) {
                if selectionMode { SelectionBox(selected: selected).padding(.trailing, 14) }
                ZStack(alignment: .bottomTrailing) {
                    Artwork(url: video.thumbnailUrl, radius: Radius.s, pixels: 320, crop: false)
                    DurationBadge(text: video.isLive ? "LIVE" : Fmt.duration(video.durationSec)).padding(4)
                }
                .frame(width: 120, height: 68)
                VStack(alignment: .leading, spacing: 2) {
                    Text(video.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(2).fixedSize(horizontal: false, vertical: true)
                    if showChannel { Text(video.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1) }
                    let meta = Fmt.videoMeta(video)
                    if !meta.isEmpty { Text(meta).style(.monoSmall).foregroundColor(c.textTertiary).lineLimit(1) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.leading, 14)
            }
            .onTapAndHold(onTap, hold: onHold)
            if !selectionMode {
                if saved, let track = library.track(video.id), !track.isDownloaded {
                    DownloadIndicator(track: track, onRetry: { app.retry(track.id) }, onCancel: { app.cancelDownload(track.id) })
                        .frame(width: 44, height: 44).padding(.leading, 4)
                } else {
                    AddButton(added: saved) { onAdd?() }.padding(.leading, 4)
                }
            } else if saved {
                Overline("Saved").padding(.leading, 10)
            }
        }
        .padding(.leading, 20).padding(.trailing, selectionMode ? 20 : 10).padding(.vertical, 10)
        .background(selected ? c.accentWash : Color.clear)
    }
}

struct ChannelRow<Trailing: View>: View {
    let name: String
    let avatarUrl: String?
    let subtitle: String
    let onTap: () -> Void
    var onHold: (() -> Void)? = nil
    @ViewBuilder var trailing: () -> Trailing
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 0) {
            Avatar(url: avatarUrl, seed: name)
                .overlay(Circle().strokeBorder(c.hairlineStrong, lineWidth: 1))
                .frame(width: 52, height: 52)
            VStack(alignment: .leading, spacing: 3) {
                Text(name).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                Text(subtitle).style(.monoSmall).foregroundColor(c.textTertiary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 14)
            trailing().padding(.leading, 8)
        }
        .padding(.leading, 20).padding(.trailing, 10).padding(.vertical, 10)
        .onTapAndHold(onTap, hold: onHold)
    }
}

extension ChannelRow where Trailing == EmptyView {
    init(name: String, avatarUrl: String?, subtitle: String, onTap: @escaping () -> Void, onHold: (() -> Void)? = nil) {
        self.init(name: name, avatarUrl: avatarUrl, subtitle: subtitle, onTap: onTap, onHold: onHold, trailing: { EmptyView() })
    }
}

/// iOS 15 has no `AnyShape`; a small type-eraser.
struct ErasedShape: Shape {
    private let make: (CGRect) -> Path
    init<S: Shape>(_ s: S) { make = { s.path(in: $0) } }
    func path(in rect: CGRect) -> Path { make(rect) }
}

// MARK: - States

struct EmptyState: View {
    let title: String
    let message: String
    var seed: String = "empty"
    var action: String? = nil
    var onAction: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        VStack(spacing: 0) {
            ZStack {
                DitherDisc(color: c.hairlineStrongRGB, cell: 3).frame(width: 132, height: 132)
                StarShape(StarSpec.pick(seed)).fill(c.accent).frame(width: 56, height: 56)
            }
            .frame(width: 132, height: 132)
            Text(title).style(.title).foregroundColor(c.text).multilineTextAlignment(.center).padding(.top, 22)
            Text(message).style(.body).foregroundColor(c.textSecondary).multilineTextAlignment(.center).lineSpacing(4).padding(.top, 8)
                .fixedSize(horizontal: false, vertical: true)
            if let a = action, let f = onAction {
                PillButton(a, style: .secondary, compact: true, action: f).padding(.top, 20)
            }
        }
        .padding(.horizontal, 40)
        .frame(maxWidth: .infinity)
    }
}

struct ErrorState: View {
    let message: String
    var offline = false
    let onRetry: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        EmptyState(title: offline ? "You're offline" : "Something went wrong", message: message, seed: "error", action: "Try again", onAction: onRetry)
    }
}

// MARK: - Cards and fields

struct CardBackground: ViewModifier {
    var radius: CGFloat = Radius.l
    var fill: Color? = nil
    @EnvironmentObject var theme: Theme
    func body(content: Content) -> some View {
        content
            .background(RoundedRectangle(cornerRadius: radius, style: .continuous).fill(fill ?? theme.colors.surface))
            .overlay(RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(theme.colors.hairline, lineWidth: 1))
    }
}

extension View {
    func card(radius: CGFloat = Radius.l, fill: Color? = nil) -> some View { modifier(CardBackground(radius: radius, fill: fill)) }
}

struct SlateField: View {
    let placeholder: String
    @Binding var text: String
    var sym: Sym? = nil
    var onSubmit: () -> Void = {}
    var focus: FocusState<Bool>.Binding? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 10) {
            if let s = sym { Glyph(s, size: 20, color: c.textTertiary) }
            ZStack(alignment: .leading) {
                if text.isEmpty { Text(placeholder).style(.body).foregroundColor(c.textTertiary).lineLimit(1) }
                field
            }
            if !text.isEmpty {
                Button { text = "" } label: { Glyph(.close, size: 16, color: c.textSecondary).frame(width: 32, height: 32) }
                    .buttonStyle(PressStyle(scale: 0.85))
                    .accessibilityLabel("Clear")
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 52)
        .background(Capsule().fill(c.raised))
        .overlay(Capsule().strokeBorder(c.hairlineStrong, lineWidth: 1))
    }

    @ViewBuilder private var field: some View {
        let f = TextField("", text: $text)
            .font(TypeStyle.body.font)
            .foregroundColor(theme.colors.text)
            .accentColor(theme.colors.accent)
            .disableAutocorrection(true)
            .textInputAutocapitalization(.never)
            .submitLabel(.search)
            .onSubmit(onSubmit)
        if let fb = focus { f.focused(fb) } else { f }
    }
}
