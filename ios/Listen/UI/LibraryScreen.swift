import SwiftUI
import UIKit

enum LibraryTab: String, CaseIterable {
    case tracks, channels, playlists, downloads
    var label: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }
}

struct LibraryScreen: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var downloads: DownloadManager
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @AppStorage("library.tab") var tabRaw = LibraryTab.tracks.rawValue
    @AppStorage("library.sort") var sort: SortOrder = .recentlyAdded
    @State var query = ""
    @State var favouritesOnly = false
    @State var selection: [String] = []
    @State var selecting = false

    private var tab: Binding<LibraryTab> {
        Binding(get: { LibraryTab(rawValue: tabRaw) ?? .tracks }, set: { tabRaw = $0.rawValue; exitSelection() })
    }

    var body: some View {
        let all = app.visibleTracks(library.tracks)
        let active = all.filter { $0.downloadState.isActive || $0.downloadState == .failed }.count
        ZStack(alignment: .bottom) {
            VStack(spacing: 0) {
                header(all)
                SegmentedTabs(items: LibraryTab.allCases.map { ($0, $0.label) }, selection: tab, counts: [.downloads: active])
                    .padding(.horizontal, 14)
                    .padding(.bottom, 4)
                ScrollViewReader { proxy in
                    ScrollView(.vertical, showsIndicators: false) {
                        Color.clear.frame(height: 0).id("top")
                        Group {
                            switch tab.wrappedValue {
                            case .tracks: tracksTab(all)
                            case .channels: channelsTab
                            case .playlists: playlistsTab(all)
                            case .downloads: downloadsTab(all)
                            }
                        }
                        .transition(.opacity)
                        Spacer().frame(height: dockInset + (selecting ? 70 : 0))
                    }
                    .onChange(of: router.reselect[.library]) { _ in withAnimation(Motion.gentle) { proxy.scrollTo("top", anchor: .top) } }
                }
            }
            if selecting {
                selectionBar(all)
                    .padding(.bottom, dockInset - 12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(Motion.snappy, value: selecting)
        .onChange(of: router.selectRequest) { id in
            guard let id = id else { return }
            router.selectRequest = nil
            tabRaw = LibraryTab.tracks.rawValue
            selecting = true
            if !selection.contains(id) { selection.append(id) }
        }
    }

    private func exitSelection() {
        selecting = false
        selection = []
    }

    private func toggle(_ id: String) {
        Haptics.tick()
        if let i = selection.firstIndex(of: id) { selection.remove(at: i) } else { selection.append(id) }
        if selection.isEmpty { selecting = false }
    }

    @ViewBuilder
    private func header(_ all: [Track]) -> some View {
        let c = theme.colors
        if selecting {
            HStack(spacing: 6) {
                CircleButton(.close, "Clear selection") { exitSelection() }
                Text("\(selection.count) selected").style(.headline).foregroundColor(c.text).frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 6)
                CircleButton(.checklist, "Select all") { selection = filtered(all).map(\.id) }
            }
            .padding(.leading, 12).padding(.trailing, 10)
            .frame(height: 76)
            .padding(.top, 28)
        } else {
            // The title with a plain sentence-case line under it (LargeTitle sets its subline as an overline).
            VStack(alignment: .leading, spacing: 4) {
                Text("Library").style(.display).foregroundColor(c.text).lineLimit(1).minimumScaleFactor(0.7)
                    .accessibilityAddTraits(.isHeader)
                Text("\(plural(all.count, "track")) \u{00B7} \(Fmt.bytes(library.storageBytes)) on device")
                    .style(.small).foregroundColor(c.textSecondary).lineLimit(1).minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.top, 28)
            .padding(.bottom, 12)
        }
    }

    private func filtered(_ all: [Track]) -> [Track] {
        let q = query.trimmed().lowercased()
        let sortedAll = app.visibleTracks(library.sorted(sort))
        return sortedAll.filter { t in
            (!favouritesOnly || t.favorite) && (q.isEmpty || t.title.lowercased().contains(q) || t.channelName.lowercased().contains(q))
        }
    }

    // MARK: tracks

    @ViewBuilder
    private func tracksTab(_ all: [Track]) -> some View {
        let c = theme.colors
        if all.isEmpty {
            EmptyState(title: "Your library is empty", message: "Add videos from Search and their audio is kept here for offline listening.",
                       seed: "library", action: "Search YouTube") { router.select(.search) }
                .padding(.top, 48)
        } else {
            let list = filtered(all)
            LazyVStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 10) {
                    SlateField(placeholder: "Filter library", text: $query, sym: .search)
                    Button {
                        Haptics.toggle()
                        withAnimation(Motion.snappy) { favouritesOnly.toggle() }
                    } label: {
                        // Tonal like the sort button beside it, so the two read as one set of controls.
                        Glyph(favouritesOnly ? .heartFill : .heart, size: 22, color: favouritesOnly ? c.accent : c.text)
                            .frame(width: 52, height: 52)
                            .background(Circle().fill(favouritesOnly ? c.accentWash : libraryTonal(c)))
                    }
                    .buttonStyle(PressStyle(scale: 0.88))
                    .accessibilityLabel(favouritesOnly ? "Show all tracks" : "Show favourites only")
                    Button { Haptics.tick(); router.present(.sort) } label: {
                        Glyph(.sort, size: 22, color: c.text)
                            .frame(width: 52, height: 52)
                            .background(Circle().fill(libraryTonal(c)))
                    }
                    .buttonStyle(PressStyle(scale: 0.88))
                    .accessibilityLabel("Sort: \(sort.label)")
                }
                .padding(.horizontal, 14).padding(.top, 14)
                HStack(spacing: 10) {
                    PillButton("Play all", sym: .play, enabled: !list.isEmpty) { app.play(list) }.expanded()
                    PillButton("Shuffle all", sym: .shuffle, style: .secondary, enabled: !list.isEmpty) { app.play(list, shuffle: true) }.expanded()
                }
                .padding(.horizontal, 14).padding(.top, 14).padding(.bottom, 8)
                SectionHeader(title: sort.label, note: list.count == all.count ? "\(all.count)" : "\(list.count)/\(all.count)").padding(.top, 10)
                if list.isEmpty {
                    EmptyState(title: "Nothing matches",
                               message: favouritesOnly && query.trimmed().isEmpty ? "Mark tracks as favourites and they'll show up here." : "Try another filter.",
                               seed: "nomatch")
                        .padding(.top, 24)
                } else {
                    ForEach(list) { t in
                        row(t, in: list)
                    }
                }
            }
        }
    }

    private func row(_ t: Track, in list: [Track]) -> some View {
        TrackRow(track: t, isCurrent: player.current?.id == t.id, isPlaying: player.isPlaying,
                 selectionMode: selecting, selected: selection.contains(t.id),
                 onTap: {
                     if selecting { toggle(t.id); return }
                     if player.current?.id == t.id { withAnimation(Motion.sheet) { router.playerExpanded = true } }
                     else { app.play(list, start: list.firstIndex(of: t) ?? 0) }
                 },
                 onHold: {
                     if !selecting && tab.wrappedValue == .tracks { selecting = true; selection = [t.id] }
                     else if selecting { toggle(t.id) }
                     else { router.present(.trackActions(t)) }
                 },
                 onMore: { router.present(.trackActions(t, selectable: tab.wrappedValue == .tracks)) },
                 onRetry: { app.retry(t.id) },
                 onCancel: { app.cancelDownload(t.id) })
    }

    private func selectionBar(_ all: [Track]) -> some View {
        let c = theme.colors
        let chosen = selection.compactMap { library.track($0) }
        return HStack(spacing: 8) {
            PillButton("Play", sym: .play) { app.play(chosen); exitSelection() }.expanded()
            PillButton("Playlist", sym: .playlistAdd, style: .secondary) { router.present(.playlistPicker(chosen)); exitSelection() }.expanded()
            if chosen.contains(where: { $0.asVideo.publicURL != nil }) {
                CircleButton(.share, "Share selected", style: .tonal) {
                    let links = chosen.compactMap { t in t.asVideo.publicURL.map { "\(t.title)\n\($0)" } }
                    app.share([links.joined(separator: "\n\n")])
                    exitSelection()
                }
            }
            CircleButton(.trash, "Delete selected", style: .outline, tint: c.danger) {
                app.remove(chosen)
                exitSelection()
            }
        }
        .padding(8)
        .background(Capsule().fill(c.raised))
        .overlay(Capsule().strokeBorder(c.hairlineStrong, lineWidth: 1))
        .padding(.horizontal, 16)
    }

    // MARK: channels

    @ViewBuilder
    private var channelsTab: some View {
        if library.channels.isEmpty {
            EmptyState(title: "No saved channels", message: "Save a channel to keep it close, and optionally add its new uploads automatically.",
                       seed: "channels", action: "Find channels") { router.select(.search) }
                .padding(.top, 48)
        } else {
            LazyVStack(spacing: 0) {
                VStack(spacing: 8) {
                    PillButton(app.refreshingChannels ? "Checking\u{2026}" : "Check for new uploads", sym: .refresh, style: .secondary, loading: app.refreshingChannels) {
                        Task {
                            let n = await app.refreshChannels()
                            router.show(n == 0 ? "No new uploads" : "Added \(plural(n, "new upload"))")
                        }
                    }
                    .frame(maxWidth: .infinity)
                    if app.refreshingChannels { DitherProgressBar(progress: 0, height: 3, indeterminate: true) }
                }
                .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 6)
                ForEach(library.channels) { ch in
                    ChannelRow(name: ch.name, avatarUrl: ch.avatarUrl, subtitle: ch.autoDownload ? "Auto-adds new uploads" : "Saved",
                               onTap: { router.push(.channel(ch.id, ChannelItem(id: ch.id, name: ch.name, avatarUrl: ch.avatarUrl))) },
                               onHold: { router.present(.channelActions(ch)) }) {
                        CircleButton(.more, "More options for \(ch.name)", tint: theme.colors.textTertiary) { router.present(.channelActions(ch)) }
                    }
                }
            }
        }
    }

    // MARK: playlists

    @ViewBuilder
    private func playlistsTab(_ all: [Track]) -> some View {
        let c = theme.colors
        PillButton("Import link", sym: .link, style: .secondary) {
            router.present(.text(title: "Import playlist", initial: "", placeholder: "Playlist URL", hint: "Paste a public or unlisted YouTube playlist.", confirm: "Preview", validate: { YouTubeLinks.playlistID($0) == nil ? "Enter a YouTube playlist URL" : nil }) { _ = app.openLink($0) })
        }.expanded().padding(.horizontal, 16).padding(.top, 12)
        if library.playlists.isEmpty {
            EmptyState(title: "No playlists yet", message: "Group tracks the way you like to hear them.", seed: "playlists", action: "New playlist") { newPlaylist() }
                .padding(.top, 48)
        } else {
            LazyVStack(spacing: 0) {
                PillButton("New playlist", sym: .add, style: .secondary) { newPlaylist() }
                    .expanded()
                    .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 6)
                ForEach(library.playlists) { p in
                    let members = library.tracks(in: p).filter { !app.hidden.contains($0.id) }
                    let length = members.reduce(Int64(0)) { $0 + max(0, $1.durationSec) }
                    HStack(spacing: 14) {
                        PlaylistArt(tracks: members).frame(width: 60, height: 60)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(p.name).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                            Text(plural(members.count, "track") + (length > 0 ? " \u{00B7} \(Fmt.total(length))" : ""))
                                .style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        CircleButton(.more, "More options for \(p.name)", tint: c.textTertiary) { router.present(.playlistActions(p)) }
                    }
                    .padding(.leading, 20).padding(.trailing, 10).padding(.vertical, 10)
                    .onTapAndHold({ router.push(.playlist(p.id)) }, hold: { router.present(.playlistActions(p)) })
                }
            }
        }
    }

    private func newPlaylist() {
        router.present(.name(title: "New playlist", initial: "", placeholder: "Name", confirm: "Create") { name in
            let id = library.createPlaylist(name)
            router.push(.playlist(id))
        })
    }

    // MARK: downloads

    @ViewBuilder
    private func downloadsTab(_ all: [Track]) -> some View {
        let activeList = all.filter { $0.downloadState.isActive }
        let failed = all.filter { $0.downloadState == .failed }
        let paused = all.filter { $0.downloadState == .paused }
        let done = all.filter { $0.downloadState == .done }
        LazyVStack(alignment: .leading, spacing: 0) {
            StorageCard(bytes: library.storageBytes, count: done.count)
            if (!downloads.online || downloads.waitingForWifi) && !activeList.isEmpty {
                HStack(spacing: 10) {
                    Glyph(.wifi, size: 18, color: theme.colors.textSecondary)
                    Text(downloads.online ? "Waiting for Wi-Fi. Downloads resume on an unmetered network." : "Offline. Downloads will resume when you reconnect.").style(.small).foregroundColor(theme.colors.textSecondary)
                }
                .padding(.horizontal, 20).padding(.vertical, 8)
            }
            if activeList.isEmpty && failed.isEmpty && paused.isEmpty {
                EmptyState(title: "Nothing downloading",
                           message: done.isEmpty ? "Anything you add is downloaded here automatically." : "Everything in your library is on this device.",
                           seed: "downloads")
                    .padding(.top, 32).padding(.bottom, 16)
            }
            group("In progress", activeList)
            group("Failed", failed, action: "Retry all") { failed.forEach { app.retry($0.id) } }
            group("Paused", paused, action: "Resume all") { paused.forEach { app.retry($0.id) } }
            group("On device", done)
        }
    }

    @ViewBuilder
    private func group(_ label: String, _ tracks: [Track], action: String? = nil, onAction: (() -> Void)? = nil) -> some View {
        if !tracks.isEmpty {
            SectionHeader(title: label, count: tracks.count, action: action, onAction: onAction).padding(.top, 6)
            ForEach(tracks) { t in row(t, in: tracks) }
        }
    }
}

private struct StorageCard: View {
    let bytes: Int64
    let count: Int
    @EnvironmentObject var theme: Theme
    @State private var free: Int64 = 0

    var body: some View {
        let c = theme.colors
        let share = bytes + free > 0 ? Double(bytes) / Double(bytes + free) : 0
        // A quiet surface, no outline or overline: the figure leads and its label follows.
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .lastTextBaseline) {
                Text(Fmt.bytes(bytes)).font(Fonts.mono(34, 400)).tracking(-0.04 * 34).foregroundColor(c.text).lineLimit(1)
                Spacer(minLength: 8)
                Text("\(Fmt.bytes(free)) free").style(.mono).foregroundColor(c.textTertiary).lineLimit(1)
            }
            Text("Storage used").style(.small).foregroundColor(c.textSecondary)
            // Share of the space this app could ever use that it is using now.
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(c.hairline)
                    if bytes > 0 { Capsule().fill(c.accent).frame(width: g.size.width * CGFloat(min(1, max(0.02, share)))) }
                }
            }
            .frame(height: 6)
            .padding(.top, 14)
            Text(plural(count, "track") + " available offline").style(.small).foregroundColor(c.textTertiary).padding(.top, 10)
        }
        .padding(.horizontal, 18).padding(.vertical, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).fill(c.surface))
        .accessibilityElement(children: .combine)
        .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 6)
        .task(id: bytes) {
            let available = await Task.detached(priority: .utility) { () -> Int64 in
                let folder = URL(fileURLWithPath: NSHomeDirectory())
                return (try? folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage) ?? 0
            }.value
            if !Task.isCancelled { free = available }
        }
    }
}

/// A 2×2 mosaic once there are four tracks, a single cover before that.
struct PlaylistArt: View {
    let tracks: [Track]
    var radius: CGFloat = Radius.s
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        ZStack {
            c.raised
            if tracks.isEmpty {
                Glyph(.queue, size: 24, color: c.textTertiary)
            } else if tracks.count < 4 {
                Color.clear.overlay(RemoteImage(url: tracks[0].thumbnailUrl, trackId: tracks[0].id, pixels: 200))
            } else {
                VStack(spacing: 0) {
                    ForEach(0..<2, id: \.self) { r in
                        HStack(spacing: 0) {
                            ForEach(0..<2, id: \.self) { col in
                                let t = tracks[r * 2 + col]
                                Color.clear.overlay(RemoteImage(url: t.thumbnailUrl, trackId: t.id, pixels: 120))
                            }
                        }
                    }
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(c.hairline, lineWidth: 1))
    }
}

/// The fill of tonal controls (Android 1.9's `tonal`): one step up from the surface, leaning a little toward the accent.
private func libraryTonal(_ c: SlateColors) -> Color {
    let t = c.isDark ? 0.07 : 0.05
    let a = c.highRGB, b = c.accentRGB
    func mix(_ shift: UInt32) -> Double {
        let x = Double((a >> shift) & 0xFF) / 255, y = Double((b >> shift) & 0xFF) / 255
        return x + (y - x) * t
    }
    return Color(.sRGB, red: mix(16), green: mix(8), blue: mix(0), opacity: 1)
}
