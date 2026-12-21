import SwiftUI
import UIKit
import Combine

/// Home, as on Android 1.7: shortcuts to what you play most recently, then shelves, with filters for favourites,
/// playlists and offline tracks.
enum HomeFilter: String, CaseIterable {
    case all, favourites, playlists, offline
    var label: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }
}

/// Builds the shelves only when the library changes, and follows the player only for the current track, so Home
/// does not redraw on every playback tick.
@MainActor
final class HomeFeedModel: ObservableObject {
    @Published private(set) var feed: HomeFeed?
    @Published private(set) var currentId: String?
    @Published private(set) var storageBytes: Int64 = 0
    private let feedQueue = DispatchQueue(label: "listen.home", qos: .userInitiated)
    @Published private(set) var isPlaying = false
    private var bound = false

    func bind(_ app: AppModel) {
        guard !bound else { return }
        bound = true
        let lib = app.library
        feed = HomeFeed.make(tracks: lib.tracks, channels: lib.channels, playlists: lib.playlists, hidden: app.hidden)
        lib.$storageBytes.removeDuplicates().assign(to: &$storageBytes)
        Publishers.CombineLatest4(lib.$tracks, lib.$channels, lib.$playlists, app.$hidden)
            .dropFirst()
            // Download progress arrives many times a second; coalescing keeps that cheap.
            .throttle(for: .milliseconds(120), scheduler: feedQueue, latest: true)
            .map { tracks, channels, playlists, hidden in
                HomeFeed.make(tracks: tracks, channels: channels, playlists: playlists, hidden: hidden)
            }
            .removeDuplicates()
            .map { Optional($0) }
            .receive(on: DispatchQueue.main)
            .assign(to: &$feed)
        let player = app.player
        player.$index.combineLatest(player.$queue)
            .map { i, q -> String? in q.indices.contains(i) ? q[i].id : nil }
            .removeDuplicates()
            .assign(to: &$currentId)
        player.$isPlaying.removeDuplicates().assign(to: &$isPlaying)
    }
}

struct HomeScreen: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @EnvironmentObject var server: NavidromeStore
    @StateObject var model = HomeFeedModel()
    @State var filter = HomeFilter.all
    @State var offset: CGFloat = 0
    @State var refreshing = false
    @AppStorage("library.tab") var libraryTab = LibraryTab.tracks.rawValue

    var body: some View {
        let feed = model.feed
        let empty = feed?.isEmpty ?? false
        let active = empty ? HomeFilter.all : filter
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    OffsetReader(space: "home").id("top")
                    PullToRefresh(offset: offset, refreshing: refreshing)
                    header()
                    if let feed = feed {
                        if empty {
                            EmptyState(title: "Find your first track",
                                       message: "Search YouTube or share a link to Listen. Your music and playlists will appear here.",
                                       seed: "home", action: "Search YouTube") { router.select(.search) }
                                .padding(.top, 40)
                            if server.connected {
                                // The quieter alternative to the primary action, right beneath it.
                                PillButton("Browse Navidrome", sym: .server, style: .ghost) { router.select(.server) }
                                    .frame(maxWidth: .infinity).padding(.top, 4)
                            }
                        } else {
                            FilterRow(selection: filter) { f in
                                guard f != filter else { return }
                                filter = f
                                proxy.scrollTo("top", anchor: .top)
                            }
                            .padding(.bottom, 6)
                            switch active {
                            case .all: allShelves(feed)
                            case .playlists: playlists(feed)
                            case .favourites: trackList(feed.favourites, offline: false)
                            case .offline: trackList(feed.offline, offline: true)
                            }
                        }
                    }
                    Spacer().frame(height: dockInset)
                }
            }
            .coordinateSpace(name: "home")
            .onPreferenceChange(ScrollOffsetKey.self) { v in
                // Scrolling through a library should not recompute every shelf for each pixel.
                let pull = min(0, v)
                if offset != pull { offset = pull }
                if v < -80 && !refreshing && feed?.channels.isEmpty == false { refresh() }
            }
            .onChange(of: router.reselect[.home]) { _ in withAnimation(Motion.gentle) { proxy.scrollTo("top", anchor: .top) } }
        }
        .onAppear { model.bind(app) }
    }

    // MARK: All

    @ViewBuilder
    private func allShelves(_ feed: HomeFeed) -> some View {
        if !feed.shortcuts.isEmpty || !feed.playlistShortcuts.isEmpty {
            Shortcuts(feed: feed, currentId: model.currentId, playing: model.isPlaying, onMenu: menu)
                .padding(.top, 4)
        }
        if !feed.continueListening.isEmpty {
            ShelfTitle(title: "Continue listening")
            TrackShelf(tracks: feed.continueListening, resume: true, currentId: model.currentId, playing: model.isPlaying, onMenu: menu)
        }
        if !feed.recent.isEmpty {
            ShelfTitle(title: "Recently added", action: "Library") { openLibrary(.tracks) }
            TrackShelf(tracks: feed.recent, resume: false, currentId: model.currentId, playing: model.isPlaying, onMenu: menu)
        }
        if !feed.channels.isEmpty {
            ShelfTitle(title: "Your channels", action: "See all") { openLibrary(.channels) }
            DitherShelf(spacing: 6, inset: 14, edge: ShelfTitle.fade) {
                ForEach(feed.channels) { ch in
                    ChannelBubble(channel: ch) { router.push(.channel(ch.id, ChannelItem(id: ch.id, name: ch.name, avatarUrl: ch.avatarUrl))) }
                }
            }
        }
        if !feed.favourites.isEmpty {
            ShelfTitle(title: "Favourites", count: feed.favourites.count, action: "See all") { select(.favourites) }
            TrackShelf(tracks: Array(feed.favourites.prefix(12)), resume: false, currentId: model.currentId, playing: model.isPlaying, onMenu: menu)
        }
        if !feed.downloads.isEmpty {
            ShelfTitle(title: "Downloading", count: feed.downloads.count, action: "See all") { openLibrary(.downloads) }
            ForEach(Array(feed.downloads.prefix(3))) { t in trackRow(t, in: [t], more: false) }
        }
    }

    // MARK: Filters

    @ViewBuilder
    private func playlists(_ feed: HomeFeed) -> some View {
        ShelfTitle(title: "Your playlists", action: "Manage") { openLibrary(.playlists) }
        if feed.playlists.isEmpty {
            EmptyState(title: "No playlists yet", message: "Create your first playlist in Library.", seed: "playlists",
                       action: "Open Library") { openLibrary(.playlists) }
                .padding(.top, 24)
        } else {
            ForEach(feed.playlists) { entry in
                Button {
                    Haptics.tick()
                    router.push(.playlist(entry.playlist.id))
                } label: {
                    HStack(spacing: 14) {
                        PlaylistArt(tracks: entry.covers).frame(width: 60, height: 60)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(entry.playlist.name).style(.bodyStrong).foregroundColor(theme.colors.text).lineLimit(1)
                            Text(plural(entry.count, "track")).style(.small).foregroundColor(theme.colors.textSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.horizontal, 20).padding(.vertical, 8)
                    .contentShape(Rectangle())
                }
                .buttonStyle(RowPressStyle())
            }
        }
    }

    @ViewBuilder
    private func trackList(_ tracks: [Track], offline: Bool) -> some View {
        if tracks.isEmpty {
            EmptyState(title: offline ? "No downloads yet" : "No favourites yet",
                       message: offline ? "Download tracks to play them without a connection." : "Tap the heart on a saved track to keep it here.",
                       seed: offline ? "offline" : "favourites", action: "Open Library") { openLibrary(offline ? .downloads : .tracks) }
                .padding(.top, 24)
        } else {
            ShelfTitle(title: plural(tracks.count, "track"), action: "Shuffle") { app.play(tracks, shuffle: true) }
            // Lazy: a large library can have thousands of downloads.
            LazyVStack(spacing: 0) {
                ForEach(tracks) { t in trackRow(t, in: tracks, more: true) }
            }
        }
    }

    // MARK: Helpers

    private func select(_ f: HomeFilter) { withAnimation(Motion.snappy) { filter = f } }

    private func openLibrary(_ tab: LibraryTab) {
        libraryTab = tab.rawValue
        router.select(.library)
    }

    private func menu(_ t: Track) { router.present(.trackActions(t)) }

    private func refresh() {
        Haptics.tap()
        withAnimation(Motion.snappy) { refreshing = true }
        Task {
            let n = await app.refreshChannels()
            router.show(n == 0 ? "No new uploads" : "Added \(plural(n, "new upload"))")
            withAnimation(Motion.snappy) { refreshing = false }
        }
    }

    private func trackRow(_ t: Track, in list: [Track], more: Bool) -> some View {
        TrackRow(track: t, isCurrent: model.currentId == t.id, isPlaying: model.isPlaying,
                 onTap: {
                     if model.currentId == t.id { withAnimation(Motion.sheet) { router.playerExpanded = true } }
                     else { app.play(list, start: list.firstIndex(of: t) ?? 0) }
                 },
                 onHold: { menu(t) },
                 onMore: more ? { menu(t) } : nil,
                 onRetry: { app.retry(t.id) },
                 onCancel: { app.cancelDownload(t.id) })
    }

    /// Two weights on one line: a quiet "Good" lets the time of day carry the header (Android 1.9).
    private func header() -> some View {
        let c = theme.colors
        let time = timeOfDay()
        let size: CGFloat = 30
        return HStack(alignment: .center, spacing: 12) {
            (Text("Good").font(Fonts.sans(size, 500)).foregroundColor(c.textSecondary)
                + Text(" " + time).font(Fonts.sans(size, 700)).foregroundColor(c.text))
                .tracking(-0.022 * size)
                .lineLimit(1).minimumScaleFactor(0.7)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
            StatsButton { router.push(.stats) }
        }
        .padding(.leading, 20)
        .padding(.trailing, 12)
        .padding(.top, 24)
        .padding(.bottom, 10)
    }

    private func timeOfDay() -> String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5...11: return "morning"
        case 12...17: return "afternoon"
        default: return "evening"
        }
    }
}

// MARK: - Filters

private struct FilterRow: View {
    let selection: HomeFilter
    let onSelect: (HomeFilter) -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        // Four pills fit a 320-point phone when tightened; wider phones get the roomier spacing.
        let narrow = UIScreen.main.bounds.width < 360
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: narrow ? 5 : 8) {
                ForEach(HomeFilter.allCases, id: \.self) { f in
                    let on = f == selection
                    Button {
                        Haptics.tick()
                        onSelect(f)
                    } label: {
                        // Inactive filters are outlined; only the active one is filled, never both on one pill.
                        Text(f.label).font(Fonts.sans(13, on ? 600 : 500)).foregroundColor(on ? c.onAccent : c.textSecondary).lineLimit(1)
                            .padding(.horizontal, narrow ? 9 : 15)
                            .frame(height: 34)
                            .background(Capsule().fill(on ? c.accent : Color.clear))
                            .overlay(Capsule().strokeBorder(on ? Color.clear : c.hairlineStrong, lineWidth: 1))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle(scale: 0.94))
                    .accessibilityAddTraits(on ? [.isSelected, .isButton] : .isButton)
                }
            }
            .padding(.horizontal, 20)
            .animation(.easeOut(duration: 0.18), value: selection)
        }
    }
}

// MARK: - Shortcuts

/// Up to six recent tracks and playlists as compact tiles, two to a row (one on very narrow screens).
private struct Shortcuts: View {
    let feed: HomeFeed
    let currentId: String?
    let playing: Bool
    let onMenu: (Track) -> Void
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    private enum Item: Identifiable {
        case track(Int, Track), playlist(HomePlaylist)
        var id: String {
            switch self {
            case .track(_, let t): return "t" + t.id
            case .playlist(let p): return "p\(p.id)"
            }
        }
    }

    var body: some View {
        let width = UIScreen.main.bounds.width - 40
        let columns = width >= 600 ? 3 : (width < 270 ? 1 : 2)
        let art: CGFloat = width < 320 ? 42 : 48
        let items = feed.shortcuts.enumerated().map { Item.track($0.offset, $0.element) } + feed.playlistShortcuts.map { Item.playlist($0) }
        VStack(spacing: 8) {
            ForEach(0..<((items.count + columns - 1) / columns), id: \.self) { row in
                HStack(spacing: 8) {
                    ForEach(0..<columns, id: \.self) { col in
                        let i = row * columns + col
                        if i < items.count { tile(items[i], art: art) } else { Color.clear.frame(maxWidth: .infinity, maxHeight: 1) }
                    }
                }
            }
        }
        .padding(.horizontal, 20)
    }

    /// Artwork sits inset in the tile, its corners concentric with the tile's.
    private static let inset: CGFloat = 5

    @ViewBuilder
    private func tile(_ item: Item, art: CGFloat) -> some View {
        let c = theme.colors
        let inset = Self.inset
        let outline = RoundedRectangle(cornerRadius: Radius.s, style: .continuous)
        let sleeve = RoundedRectangle(cornerRadius: Radius.s - inset, style: .continuous)
        switch item {
        case .track(let index, let t):
            let current = t.id == currentId
            HStack(spacing: 0) {
                Color.clear.overlay(RemoteImage(url: t.thumbnailUrl, trackId: t.id, pixels: 160))
                    .frame(width: art, height: art)
                    .clipShape(sleeve)
                Text(t.title).font(Fonts.sans(13, 600)).tracking(-0.05).foregroundColor(current ? c.accent : c.text).lineLimit(2)
                    .padding(.leading, 11).padding(.trailing, current ? 4 : 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if current {
                    Equalizer(playing: playing, size: 14).padding(.trailing, 7)
                }
            }
            .padding(inset)
            .background(current ? c.accentWash : c.raised.opacity(0.92))
            .clipShape(outline)
            .onTapAndHold({
                if t.isResumable { app.play([t]) } else { app.play(feed.shortcuts, start: index) }
            }, hold: { onMenu(t) })
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityHint(t.isResumable ? "Resume" : "Play")
        case .playlist(let p):
            Button {
                Haptics.tick()
                router.push(.playlist(p.id))
            } label: {
                HStack(spacing: 0) {
                    PlaylistArt(tracks: p.covers, radius: Radius.s - inset).frame(width: art, height: art)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(p.playlist.name).font(Fonts.sans(13, 600)).tracking(-0.05).foregroundColor(c.text).lineLimit(1)
                        Text("Playlist").font(Fonts.sans(12, 400)).foregroundColor(c.textSecondary).lineLimit(1)
                    }
                    .padding(.leading, 11).padding(.trailing, 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(inset)
                .background(c.raised.opacity(0.92))
                .clipShape(outline)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle(scale: 0.97))
        }
    }
}

/// One rhythm for every Home section: air above, the title, then a little space to what it heads.
private struct ShelfTitle: View {
    let title: String
    var count: Int? = nil
    var action: String? = nil
    var onAction: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    /// How wide a shelf's edge dissolves: wide enough to read as a fade rather than a dotted border.
    static let fade: CGFloat = 44

    init(title: String, count: Int? = nil, action: String? = nil, onAction: (() -> Void)? = nil) {
        self.title = title; self.count = count; self.action = action; self.onAction = onAction
    }

    var body: some View {
        let c = theme.colors
        HStack(alignment: .center, spacing: 0) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text(title).font(Fonts.sans(20, 700)).tracking(-0.4).foregroundColor(c.text).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                    .layoutPriority(1)
                // A quiet figure beside the title rather than a badge.
                if let n = count, n > 0 {
                    Text("\(n)").style(.mono).foregroundColor(c.textTertiary).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let a = action, let f = onAction {
                Button {
                    Haptics.tick()
                    f()
                } label: {
                    HStack(spacing: 1) {
                        Text(a).font(Fonts.sans(13, 500)).foregroundColor(c.textSecondary).lineLimit(1)
                        Glyph(.chevronRight, size: 16, color: c.textTertiary)
                    }
                    .padding(.leading, 10).padding(.trailing, 2)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 10)
        .padding(.top, 16)
        .padding(.bottom, 4)
        .frame(minHeight: 48)
    }
}

// MARK: - Shelves

private struct TrackShelf: View {
    let tracks: [Track]
    let resume: Bool
    let currentId: String?
    var playing = false
    let onMenu: (Track) -> Void
    @EnvironmentObject var app: AppModel

    var body: some View {
        DitherShelf(spacing: 14, edge: ShelfTitle.fade) {
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                ShelfCard(track: t, resume: resume, current: t.id == currentId, playing: playing) {
                    if resume { app.play([t]) } else { app.play(tracks, start: i) }
                } onHold: { onMenu(t) }
            }
        }
        .padding(.top, 4)
    }
}

private struct ShelfCard: View {
    let track: Track
    let resume: Bool
    let current: Bool
    var playing = false
    let onTap: () -> Void
    let onHold: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let width: CGFloat = resume ? 212 : 148
        let total = track.durationSec * 1000
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomTrailing) {
                Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: resume ? 440 : 300, crop: !resume))
                if resume {
                    // The playing card's badge becomes the equalizer.
                    ZStack {
                        if current {
                            Equalizer(playing: playing, size: 13)
                        } else {
                            Glyph(.play, size: 18, color: c.accent)
                        }
                    }
                    .frame(width: 32, height: 32)
                    .background(Circle().fill(c.bg))
                    .padding(8)
                }
            }
            .frame(width: width, height: resume ? 120 : width)
            .clipShape(RoundedRectangle(cornerRadius: Radius.s, style: .continuous))
            if resume && total > 0 {
                // Played so far, then what's left in figures: the line and the number read as one.
                HStack(spacing: 10) {
                    ResumeLine(progress: Double(track.lastPositionMs) / Double(total))
                    Text("\(Fmt.total(max(0, (total - track.lastPositionMs) / 1000))) left")
                        .font(Fonts.mono(11, 400)).foregroundColor(c.textSecondary).lineLimit(1).fixedSize()
                }
                .padding(.top, 9)
            }
            Text(track.title).style(.button).foregroundColor(current ? c.accent : c.text).lineLimit(1)
                .padding(.top, resume && total > 0 ? 7 : 9)
            Text(track.channelName)
                .style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.top, 2).padding(.bottom, 4)
        }
        .frame(width: width)
        .onTapAndHold(onTap, hold: onHold)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint(resume ? "Resume" : "Play")
    }
}

/// How far into a track: a 3-point rounded line. With dither accents on, the played part dissolves into the rest
/// at its head instead of stopping square.
private struct ResumeLine: View {
    let progress: Double
    @EnvironmentObject var theme: Theme

    private static let height: CGFloat = 3
    private static let head = 18

    var body: some View {
        let c = theme.colors
        let h = Self.height
        GeometryReader { geo in
            let end = geo.size.width * CGFloat(min(1, max(0, progress)))
            let head = CGFloat(Self.head)
            ZStack(alignment: .leading) {
                Capsule().fill(c.hairlineStrong)
                if end > 0 {
                    if theme.ditherAccents > 0 {
                        // Solid up to the head, then a ramp that thins to nothing exactly at the played point.
                        Rectangle().fill(c.accent).frame(width: max(0, end - head))
                        DitherImage(image: DitherCache.image("resumeHead", cols: Self.head, rows: Int(h), cell: 1, color: c.accentRGB) { x, _ in
                            1.1 - Double(x) / Double(Self.head - 1) * 1.1
                        })
                        .frame(width: head, height: h)
                        .offset(x: end - head)
                    } else {
                        Capsule().fill(c.accent).frame(width: max(h, end))
                    }
                }
            }
            .frame(width: geo.size.width, height: h, alignment: .leading)
            .clipShape(Capsule())
        }
        .frame(height: h)
        .accessibilityHidden(true)
    }
}

/// A tonal circle with a bar chart, the shortcut to listening stats.
private struct StatsButton: View {
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button {
            Haptics.tick()
            action()
        } label: {
            Image(systemName: "chart.bar.fill")
                .font(.system(size: 16, weight: .semibold))
                .foregroundColor(c.text)
                .frame(width: 44, height: 44)
                .background(Circle().fill(c.high))
                .frame(width: 48, height: 48)
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle(scale: 0.88))
        .accessibilityLabel("Listening stats")
    }
}

private struct ChannelBubble: View {
    let channel: SavedChannel
    let onTap: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button(action: onTap) {
            VStack(spacing: 8) {
                ZStack(alignment: .bottomTrailing) {
                    Avatar(url: channel.avatarUrl, seed: channel.name)
                        .overlay(Circle().strokeBorder(c.hairlineStrong, lineWidth: 1.5))
                        .frame(width: 68, height: 68)
                    if channel.autoDownload {
                        Glyph(.add, size: 13, color: c.onAccent, weight: .bold)
                            .frame(width: 20, height: 20)
                            .background(Circle().fill(c.accent))
                            .overlay(Circle().strokeBorder(c.bg, lineWidth: 2))
                            .accessibilityLabel("Auto-adds new uploads")
                    }
                }
                Text(channel.name).style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.horizontal, 4)
            }
            .frame(width: 86)
            .padding(.vertical, 6)
        }
        .buttonStyle(PressStyle(scale: 0.94))
    }
}
