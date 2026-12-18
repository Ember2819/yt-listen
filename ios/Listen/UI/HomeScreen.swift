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
                    header(trackCount: feed?.trackCount ?? 0)
                    if let feed = feed {
                        if empty {
                            EmptyState(title: "Find your first track",
                                       message: "Search YouTube or share a link to Listen. Your music and playlists will appear here.",
                                       seed: "home", action: "Search YouTube") { router.select(.search) }
                                .padding(.top, 40)
                            if server.connected {
                                PillButton("Browse Navidrome", sym: .server, style: .secondary) { router.select(.server) }
                                    .expanded().padding(.horizontal, 24).padding(.top, 12)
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
            SectionHeader(title: "Continue listening").padding(.top, 14)
            TrackShelf(tracks: feed.continueListening, resume: true, currentId: model.currentId, onMenu: menu)
        }
        if !feed.recent.isEmpty {
            SectionHeader(title: "Recently added", action: "Library") { openLibrary(.tracks) }.padding(.top, 14)
            TrackShelf(tracks: feed.recent, resume: false, currentId: model.currentId, onMenu: menu)
        }
        if !feed.channels.isEmpty {
            SectionHeader(title: "Your channels", action: "See all") { openLibrary(.channels) }.padding(.top, 14)
            DitherShelf(spacing: 6, inset: 14) {
                ForEach(feed.channels) { ch in
                    ChannelBubble(channel: ch) { router.push(.channel(ch.id, ChannelItem(id: ch.id, name: ch.name, avatarUrl: ch.avatarUrl))) }
                }
            }
            .padding(.top, 4)
        }
        if !feed.favourites.isEmpty {
            SectionHeader(title: "Favourites", count: feed.favourites.count, action: "See all") { select(.favourites) }.padding(.top, 14)
            TrackShelf(tracks: Array(feed.favourites.prefix(12)), resume: false, currentId: model.currentId, onMenu: menu)
        }
        if !feed.downloads.isEmpty {
            SectionHeader(title: "Downloading", count: feed.downloads.count, action: "See all") { openLibrary(.downloads) }.padding(.top, 14)
            ForEach(Array(feed.downloads.prefix(3))) { t in trackRow(t, in: [t], more: false) }
        }
    }

    // MARK: Filters

    @ViewBuilder
    private func playlists(_ feed: HomeFeed) -> some View {
        SectionHeader(title: "Your playlists", action: "Manage") { openLibrary(.playlists) }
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
            SectionHeader(title: plural(tracks.count, "track"), action: "Shuffle") { app.play(tracks, shuffle: true) }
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

    private static let headerDate: DateFormatter = {
        let date = DateFormatter()
        date.setLocalizedDateFormatFromTemplate("EEE d MMM")
        return date
    }()

    private func header(trackCount: Int) -> some View {
        var parts = [Self.headerDate.string(from: Date())]
        if trackCount > 0 { parts.append(plural(trackCount, "track")) }
        if model.storageBytes > 0 { parts.append(Fmt.bytes(model.storageBytes)) }
        return LargeTitle(title: greeting(), overline: "Listen", subline: parts.joined(separator: "  \u{00B7}  ")) {
            StatsButton { router.push(.stats) }
        }
    }

    private func greeting() -> String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5...11: return "Good morning"
        case 12...17: return "Good afternoon"
        default: return "Good evening"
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
                        Text(f.label).font(Fonts.sans(13, 600)).foregroundColor(on ? c.onAccent : c.text).lineLimit(1)
                            .padding(.horizontal, narrow ? 9 : 15)
                            .frame(height: 34)
                            .background(Capsule().fill(on ? c.accent : c.high))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(PressStyle(scale: 0.94))
                    .accessibilityAddTraits(on ? [.isSelected, .isButton] : .isButton)
                }
            }
            .padding(.horizontal, 20)
            .animation(.easeOut(duration: 0.16), value: selection)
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
        let art: CGFloat = width < 320 ? 48 : 58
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

    @ViewBuilder
    private func tile(_ item: Item, art: CGFloat) -> some View {
        let c = theme.colors
        switch item {
        case .track(let index, let t):
            let current = t.id == currentId
            HStack(spacing: 0) {
                ZStack {
                    Color.clear.overlay(RemoteImage(url: t.thumbnailUrl, trackId: t.id, pixels: 160))
                    if current {
                        c.bg.opacity(0.54)
                        Equalizer(playing: playing)
                    }
                }
                .frame(width: art, height: art)
                .clipped()
                Text(t.title).font(Fonts.sans(13, 600)).foregroundColor(current ? c.accent : c.text).lineLimit(2)
                    .padding(.horizontal, 9)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(current ? c.accentWash : c.raised.opacity(0.92))
            .clipShape(RoundedRectangle(cornerRadius: Radius.xs, style: .continuous))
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
                    PlaylistArt(tracks: p.covers, radius: 0).frame(width: art, height: art)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(p.playlist.name).font(Fonts.sans(13, 600)).foregroundColor(c.text).lineLimit(1)
                        Text("Playlist").style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                    }
                    .padding(.horizontal, 9)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .background(c.raised.opacity(0.92))
                .clipShape(RoundedRectangle(cornerRadius: Radius.xs, style: .continuous))
                .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle(scale: 0.97))
        }
    }
}

// MARK: - Shelves

private struct TrackShelf: View {
    let tracks: [Track]
    let resume: Bool
    let currentId: String?
    let onMenu: (Track) -> Void
    @EnvironmentObject var app: AppModel

    var body: some View {
        DitherShelf(spacing: 14) {
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                ShelfCard(track: t, resume: resume, current: t.id == currentId) {
                    if resume { app.play([t]) } else { app.play(tracks, start: i) }
                } onHold: { onMenu(t) }
            }
        }
        .padding(.top, 8)
    }
}

private struct ShelfCard: View {
    let track: Track
    let resume: Bool
    let current: Bool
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
                    Glyph(.play, size: 20, color: c.text)
                        .frame(width: 32, height: 32)
                        .background(Circle().fill(c.raised))
                        .padding(10)
                    if total > 0 {
                        VStack {
                            Spacer()
                            DitherProgressBar(progress: Double(track.lastPositionMs) / Double(total), height: 3).background(c.bg.opacity(0.75))
                        }
                    }
                }
            }
            .frame(width: width, height: resume ? 122 : width)
            .clipShape(RoundedRectangle(cornerRadius: Radius.xs, style: .continuous))
            Text(track.title).style(.button).foregroundColor(current ? c.accent : c.text).lineLimit(1).padding(.top, 8)
            Text(resume && total > 0 ? "\(Fmt.total(max(0, (total - track.lastPositionMs) / 1000))) left \u{00B7} \(track.channelName)" : track.channelName)
                .style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.top, 2).padding(.bottom, 4)
        }
        .frame(width: width)
        .onTapAndHold(onTap, hold: onHold)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint(resume ? "Resume" : "Play")
    }
}

/// A cookie-shaped shortcut to listening stats; it turns a little further each time it is pressed.
private struct StatsButton: View {
    let action: () -> Void
    @EnvironmentObject var theme: Theme
    @State var turn: Double = 10

    var body: some View {
        let c = theme.colors
        Button {
            Haptics.tick()
            withAnimation(Motion.springy) { turn += 90 }
            action()
        } label: {
            ZStack {
                StarShape(.cookie9, spin: turn).fill(c.accentWash)
                StarShape(.cookie9, spin: turn).stroke(c.accent.opacity(0.6), lineWidth: 1.5)
                InsightsIcon(color: c.accent, size: 24)
            }
            .frame(width: 56, height: 56)
            .frame(width: 60, height: 60)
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
