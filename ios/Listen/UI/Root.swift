import SwiftUI
import UIKit

private struct DockInsetKey: EnvironmentKey { static let defaultValue: CGFloat = 100 }
extension EnvironmentValues {
    /// How much of the bottom the dock covers; scrolling content pads by this.
    var dockInset: CGFloat {
        get { self[DockInsetKey.self] }
        set { self[DockInsetKey.self] = newValue }
    }
}

enum Dock {
    static let margin: CGFloat = 16
    static let navHeight: CGFloat = 64
    static let miniHeight: CGFloat = 64
    static let gap: CGFloat = 8
    static let maxWidth: CGFloat = 520
    static func bottomGap(_ safe: CGFloat) -> CGFloat { safe > 0 ? max(6, safe - 10) : 12 }
}

struct RootView: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var settings: SettingsStore
    @EnvironmentObject var theme: Theme
    @Environment(\.colorScheme) var colorScheme
    @Environment(\.scenePhase) var scenePhase
    @State var visited: Set<Tab> = [.home]
    @State private var keyboardVisible = false
    @State var lastPasteboard = UIPasteboard.general.changeCount

    var body: some View {
        GeometryReader { geo in
            let safeBottom = keyboardVisible ? 0 : geo.safeAreaInsets.bottom
            let hasMini = player.current != nil
            let dockHeight = keyboardVisible ? 0 : Dock.navHeight + Dock.bottomGap(safeBottom) + (hasMini ? Dock.miniHeight + Dock.gap : 0)
            ZStack(alignment: .bottom) {
                theme.colors.bg.ignoresSafeArea()
                WallpaperBackground()
                ZStack {
                    ForEach(Tab.allCases, id: \.self) { t in
                        if visited.contains(t) && (t != .server || server.connected) {
                            TabStack(tab: t)
                                .opacity(router.tab == t ? 1 : 0)
                                .allowsHitTesting(router.tab == t)
                                .accessibilityHidden(router.tab != t)
                        }
                    }
                }
                .environment(\.dockInset, dockHeight + 20)

                DockView(safeBottom: safeBottom)
                    .opacity(router.playerExpanded || keyboardVisible ? 0 : 1)
                    .allowsHitTesting(!router.playerExpanded && !keyboardVisible)
                    .accessibilityHidden(router.playerExpanded || keyboardVisible)

                ToastHost(bottomInset: dockHeight + 8 - safeBottom)

                if router.playerExpanded && player.current != nil {
                    NowPlayingScreen()
                        .transition(.move(edge: .bottom))
                        .zIndex(2)
                }
                SheetHost().zIndex(3)
                ModalHost().zIndex(4)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboardVisible = true }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in keyboardVisible = false }
        .preferredColorScheme(preferredScheme)
        .onAppear {
            applyTheme()
            app.start()
            _ = openSharedLink()
            updateClock()
        }
        .onChange(of: settings.value) { _ in applyTheme() }
        .onChange(of: colorScheme) { _ in applyTheme() }
        .onChange(of: server.connected) { connected in
            if !connected {
                router.stacks[.server] = nil
                visited.remove(.server)
                if router.tab == .server { router.select(.home) }
            }
        }
        .onChange(of: router.tab) { t in visited.insert(t) }
        .onChange(of: router.sheet?.id) { id in
            if id == nil && !app.isDemo {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { _ = openSharedLink() }
            }
        }
        .onChange(of: router.playerExpanded) { _ in updateClock() }
        .onChange(of: player.current?.id) { _ in updateClock() }
        .onChange(of: scenePhase) { phase in
            switch phase {
            case .active:
                app.downloads.foreground()
                updateClock()
                if !openSharedLink() { checkPasteboard() }
            case .background:
                player.setClockRate(.off)
                player.spectrum.analyze = false
                app.flush()
            default:
                break
            }
        }
        .onOpenURL { app.handleIncomingURL($0) }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willTerminateNotification)) { _ in app.flush() }
    }

    private var preferredScheme: ColorScheme? {
        switch settings.value.themeMode {
        case .system: return nil
        case .light: return .light
        case .dark, .black: return .dark
        }
    }

    private func applyTheme() { theme.apply(settings.value, systemDark: colorScheme == .dark) }

    /// Position updates: fast on Now Playing, once a second for the mini player's ring, none in the background.
    private func updateClock() {
        guard scenePhase != .background else { player.setClockRate(.off); return }
        if player.current == nil { player.setClockRate(.off) }
        else { player.setClockRate(router.playerExpanded ? .fast : .slow) }
    }

    private func openSharedLink() -> Bool {
        guard !app.isDemo, router.sheet == nil, router.modal == nil, let text = ShareInbox.shared?.take() else { return false }
        if !app.openLink(text) { router.show("Share a YouTube, SoundCloud, Spotify or Pandora link") }
        return true
    }

    /// A copied link is offered once; reading the clipboard waits for the tap, so iOS shows no paste notice before that.
    private func checkPasteboard() {
        guard !app.isDemo else { return }
        let pb = UIPasteboard.general
        guard pb.changeCount != lastPasteboard else { return }
        lastPasteboard = pb.changeCount
        guard pb.hasURLs || pb.hasStrings else { return }
        pb.detectPatterns(for: [.probableWebURL]) { result in
            guard case .success(let found) = result, found.contains(.probableWebURL) else { return }
            DispatchQueue.main.async {
                router.show("Open the link you copied?", action: "Open", duration: 6) {
                    guard let text = UIPasteboard.general.string ?? UIPasteboard.general.url?.absoluteString else { return }
                    if ClipboardMemory.isIgnored(text) { return }
                    ClipboardMemory.ignore(text)
                    if !app.openLink(text) { router.show("That doesn't look like a link Listen can open") }
                }
            }
        }
    }
}

// MARK: - Tab stacks

private struct TabStack: View {
    let tab: Tab
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var dragX: CGFloat = 0

    var body: some View {
        let stack = router.stack(tab)
        GeometryReader { geo in
            ZStack {
                root
                    .opacity(stack.isEmpty ? 1 : 0)
                    .allowsHitTesting(stack.isEmpty)
                    .accessibilityHidden(!stack.isEmpty)
                ForEach(Array(stack.enumerated()), id: \.element.key) { i, route in
                    let top = i == stack.count - 1
                    destination(route)
                        .background(ZStack { theme.colors.bg.ignoresSafeArea(); WallpaperBackground() })
                        .opacity(top || (i == stack.count - 2 && dragX > 0) ? 1 : 0)
                        .offset(x: top ? dragX : 0)
                        .allowsHitTesting(top)
                        .overlay(alignment: .leading) {
                            if top { edgeSwipe(width: geo.size.width) }
                        }
                        .transition(.asymmetric(insertion: .move(edge: .trailing), removal: .move(edge: .trailing)))
                        .zIndex(Double(i + 1))
                }
            }
            .animation(Motion.sheet, value: stack.count)
        }
    }

    @ViewBuilder private var root: some View {
        switch tab {
        case .home: HomeScreen()
        case .search: SearchScreen()
        case .library: LibraryScreen()
        case .server: NavidromeScreen()
        case .settings: SettingsScreen()
        }
    }

    @ViewBuilder private func destination(_ r: Route) -> some View {
        switch r {
        case .channel(let id, let item): ChannelScreen(channelId: id, preview: item)
        case .playlist(let id): PlaylistScreen(playlistId: id)
        case .stats: StatsScreen()
        }
    }

    /// Swipe from the left edge to go back, as in any iOS app.
    private func edgeSwipe(width: CGFloat) -> some View {
        Color.clear
            .frame(width: 22)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 6, coordinateSpace: .global)
                    .onChanged { v in dragX = max(0, v.translation.width) }
                    .onEnded { v in
                        if v.translation.width > width * 0.3 || v.predictedEndTranslation.width > width * 0.6 {
                            withAnimation(.easeOut(duration: 0.2)) { dragX = width }
                            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
                                var t = Transaction(); t.disablesAnimations = true
                                withTransaction(t) { router.pop(); dragX = 0 }
                            }
                        } else {
                            withAnimation(Motion.snappy) { dragX = 0 }
                        }
                    }
            )
    }
}

// MARK: - Dock

private struct DockView: View {
    let safeBottom: CGFloat
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        GeometryReader { geo in
            let width = min(Dock.maxWidth, geo.size.width - Dock.margin * 2)
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                // Content fades into the page colour behind the dock, in dither.
                ZStack {
                    LinearGradient(colors: [c.bg.opacity(0), c.bg], startPoint: .top, endPoint: .bottom)
                    if theme.ditherAccents > 0 {
                        DitherFade(color: c.bgRGB, solidEdge: .bottom, cell: 2).opacity(theme.ditherAccents)
                    }
                }
                .frame(height: 28).allowsHitTesting(false)
                VStack(spacing: Dock.gap) {
                    if let t = player.current {
                        MiniPlayer(track: t)
                            .frame(width: width, height: Dock.miniHeight)
                            .background(RoundedRectangle(cornerRadius: 32, style: .continuous).fill(c.raised))
                            .overlay(RoundedRectangle(cornerRadius: 32, style: .continuous).strokeBorder(c.hairlineStrong, lineWidth: 1))
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    FloatingNav(width: width)
                }
                .padding(.top, 6)
                .padding(.bottom, Dock.bottomGap(safeBottom))
                .frame(maxWidth: .infinity)
                .background(c.bg)
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .animation(Motion.sheet, value: player.current == nil)
        }
        .ignoresSafeArea(edges: .bottom)
    }
}

struct FloatingNav: View {
    let width: CGFloat
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @EnvironmentObject var server: NavidromeStore
    @State var pop: [Tab: Double] = [:]

    private let disc: CGFloat = 48
    private let rim: CGFloat = 8
    private static let labelFont = Fonts.ui(true, 11, 500)

    private func label(_ t: Tab) -> String {
        switch t {
        case .home: return "Home"
        case .search: return "Search"
        case .library: return "Library"
        case .server: return "Navidrome"
        case .settings: return "Settings"
        }
    }

    private func icon(_ t: Tab, _ on: Bool) -> Sym {
        switch t {
        case .home: return on ? .homeFill : .home
        case .search: return .search
        case .library: return on ? .libraryFill : .library
        case .server: return .server
        case .settings: return on ? .settingsFill : .settings
        }
    }

    private func labelWidth(_ t: Tab) -> CGFloat {
        let s = label(t).uppercased() as NSString
        return ceil(s.size(withAttributes: [.font: Self.labelFont, .kern: 0.12 * 11]).width)
    }

    var body: some View {
        let c = theme.colors
        let tabs = Tab.allCases.filter { $0 != .server || server.connected }
        let sel = router.tab
        let inner = width - rim * 2
        let wanted = labelWidth(sel) + 18
        let room = inner - disc * CGFloat(tabs.count)
        let extra = wanted <= room ? wanted : 0
        let gap = (room - extra) / CGFloat(tabs.count - 1)
        let widths = tabs.map { $0 == sel ? disc + extra : disc }
        let starts: [CGFloat] = tabs.indices.map { i in rim + widths[..<i].reduce(0, +) + gap * CGFloat(i) }
        let si = tabs.firstIndex(of: sel) ?? 0

        ZStack(alignment: .leading) {
            Capsule().fill(c.raised)
            Capsule().strokeBorder(c.hairlineStrong, lineWidth: 1)
            Capsule().fill(c.accent)
                .frame(width: widths[si], height: disc)
                .offset(x: starts[si])
            ForEach(tabs.indices, id: \.self) { i in
                let t = tabs[i]
                let on = t == sel
                Button {
                    Haptics.tick()
                    if !on && theme.richMotion {
                        pop[t] = 0
                        withAnimation(Motion.springy) { pop[t] = 1 }
                    }
                    if t == .server && on { server.browser.popToRoot() }
                    router.select(t)
                } label: {
                    HStack(spacing: 0) {
                        Glyph(icon(t, on), size: 22, color: on ? c.onAccent : c.textSecondary)
                            .rotationEffect(.degrees((1 - (pop[t] ?? 1)) * -90))
                            .scaleEffect(0.55 + 0.45 * (pop[t] ?? 1))
                            .frame(width: disc, height: disc)
                        if on && extra > 0 {
                            Text(label(t).uppercased()).font(Font(Self.labelFont as CTFont)).tracking(0.12 * 11)
                                .foregroundColor(c.onAccent).lineLimit(1).fixedSize()
                                .transition(.opacity)
                        }
                    }
                    .frame(width: widths[i], height: disc, alignment: .leading)
                    .contentShape(Capsule())
                }
                .buttonStyle(PressStyle(scale: 0.86))
                .offset(x: starts[i])
                .accessibilityLabel(label(t))
                .accessibilityAddTraits(on ? [.isSelected, .isButton] : .isButton)
            }
        }
        .frame(width: width, height: Dock.navHeight)
        .clipShape(Capsule())
        .animation(Motion.snappy, value: sel)
    }
}

// MARK: - Screen scaffolding

/// The big page title with a mono line beneath, used at the top of every main screen.
struct LargeTitle<Trailing: View>: View {
    let title: String
    var overline: String? = nil
    var subline: String? = nil
    @ViewBuilder var trailing: () -> Trailing
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                if let o = overline { Overline(o, color: c.accent) }
                Text(title).style(.display).foregroundColor(c.text).lineLimit(1).minimumScaleFactor(0.7)
                    .accessibilityAddTraits(.isHeader)
                if let s = subline { Overline(s).minimumScaleFactor(0.8) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(.horizontal, 20)
        .padding(.top, 28)
        .padding(.bottom, 12)
    }
}

extension LargeTitle where Trailing == EmptyView {
    init(title: String, overline: String? = nil, subline: String? = nil) {
        self.init(title: title, overline: overline, subline: subline, trailing: { EmptyView() })
    }
}

/// A pushed screen's top bar: back button, then an optional title that appears once the header scrolls away.
struct TopBar<Trailing: View>: View {
    var title: String = ""
    var showTitle = false
    @ViewBuilder var trailing: () -> Trailing
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 8) {
            CircleButton(.back, "Back", style: .tonal) { router.pop() }
            Text(title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                .opacity(showTitle ? 1 : 0)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(.easeOut(duration: 0.18), value: showTitle)
            trailing()
        }
        .padding(.horizontal, 12)
        .frame(height: 56)
        .background(c.bg.opacity(showTitle ? 1 : 0).ignoresSafeArea(edges: .top))
    }
}

extension TopBar where Trailing == EmptyView {
    init(title: String = "", showTitle: Bool = false) {
        self.init(title: title, showTitle: showTitle, trailing: { EmptyView() })
    }
}

/// Reports a scroll view's offset (iOS 15 has no scroll position API).
struct ScrollOffsetKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

struct OffsetReader: View {
    let space: String
    var body: some View {
        GeometryReader { g in Color.clear.preference(key: ScrollOffsetKey.self, value: -g.frame(in: .named(space)).minY) }
            .frame(height: 0)
    }
}

/// Pull to refresh for a ScrollView (`.refreshable` only works on List before iOS 16).
struct PullToRefresh: View {
    let offset: CGFloat
    let refreshing: Bool
    @EnvironmentObject var theme: Theme

    var body: some View {
        let pull = max(0, -offset)
        let p = min(1, pull / 80)
        ZStack {
            if refreshing {
                LoadingIndicator(size: 28)
            } else if pull > 4 {
                StarShape(.cookie9, spin: Double(p) * 180)
                    .fill(theme.colors.accent.opacity(0.25 + 0.75 * Double(p)))
                    .frame(width: 28 * p, height: 28 * p)
                    .offset(y: -pull / 2)
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: refreshing ? 52 : 0)
    }
}
