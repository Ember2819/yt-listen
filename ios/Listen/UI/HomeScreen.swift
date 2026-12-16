import SwiftUI
import UIKit

struct HomeScreen: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @State var offset: CGFloat = 0
    @State var refreshing = false
    @AppStorage("library.tab") var libraryTab = LibraryTab.tracks.rawValue

    private static let resumeMargin: Int64 = 15_000

    var body: some View {
        let tracks = app.visibleTracks(library.tracks)
        let resumable = tracks.filter { t in
            t.lastPositionMs > Self.resumeMargin && (t.durationSec <= 0 || t.lastPositionMs < t.durationSec * 1000 - Self.resumeMargin)
        }.sorted { ($0.lastPlayedAt ?? 0) > ($1.lastPlayedAt ?? 0) }.prefix(10)
        let downloads = tracks.filter { $0.downloadState != .done }
        let recent = tracks.prefix(8)
        let favourites = Array(tracks.filter(\.favorite).prefix(12))
        let channels = library.channels
        let empty = tracks.isEmpty && channels.isEmpty

        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    OffsetReader(space: "home").id("top")
                    PullToRefresh(offset: offset, refreshing: refreshing)
                    header(trackCount: tracks.count)
                    if empty {
                        EmptyState(title: "Nothing here yet",
                                   message: "Find a video or a channel and add it. The audio is saved on this device. You can also share a link here from YouTube.",
                                   seed: "home", action: "Search YouTube") { router.select(.search) }
                            .padding(.top, 48)
                    } else {
                        if !resumable.isEmpty {
                            SectionHeader(title: "Continue listening").padding(.top, 8)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(spacing: 14) {
                                    ForEach(Array(resumable)) { t in
                                        ContinueCard(track: t) { app.play([t], expand: false) } onHold: { router.present(.trackActions(t, selectable: false)) }
                                    }
                                }
                                .padding(.horizontal, 20)
                            }
                            .padding(.top, 8)
                        }
                        if !downloads.isEmpty {
                            SectionHeader(title: "Downloading", count: downloads.count, action: "All") {
                                libraryTab = LibraryTab.downloads.rawValue
                                router.select(.library)
                            }
                            .padding(.top, 14)
                            ForEach(Array(downloads.prefix(3))) { t in trackRow(t, in: Array(downloads), more: false) }
                        }
                        if !recent.isEmpty {
                            SectionHeader(title: "Recently added", action: "Library") { libraryTab = LibraryTab.tracks.rawValue; router.select(.library) }.padding(.top, 14)
                            ForEach(Array(recent)) { t in trackRow(t, in: Array(recent), more: true) }
                        }
                        if !favourites.isEmpty {
                            SectionHeader(title: "Favourites", count: favourites.count).padding(.top, 14)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 14) {
                                    ForEach(Array(favourites)) { t in
                                        SquareTile(track: t) { app.play(favourites, start: favourites.firstIndex(of: t) ?? 0) } onHold: { router.present(.trackActions(t)) }
                                    }
                                }
                                .padding(.horizontal, 20)
                            }
                            .padding(.top, 8)
                        }
                        if !channels.isEmpty {
                            SectionHeader(title: "Your channels", action: "All") {
                                libraryTab = LibraryTab.channels.rawValue
                                router.select(.library)
                            }
                            .padding(.top, 14)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 6) {
                                    ForEach(channels) { ch in
                                        ChannelBubble(channel: ch) { router.push(.channel(ch.id, ChannelItem(id: ch.id, name: ch.name, avatarUrl: ch.avatarUrl))) }
                                    }
                                }
                                .padding(.horizontal, 14)
                            }
                            .padding(.top, 4)
                        }
                    }
                    Spacer().frame(height: dockInset)
                }
            }
            .coordinateSpace(name: "home")
            .onPreferenceChange(ScrollOffsetKey.self) { v in
                offset = v
                if v < -80 && !refreshing && !library.channels.isEmpty { refresh() }
            }
            .onChange(of: router.reselect[.home]) { _ in withAnimation(Motion.gentle) { proxy.scrollTo("top", anchor: .top) } }
        }
    }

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
        TrackRow(track: t, isCurrent: player.current?.id == t.id, isPlaying: player.isPlaying,
                 onTap: {
                     if player.current?.id == t.id { withAnimation(Motion.sheet) { router.playerExpanded = true } }
                     else { app.play(list, start: list.firstIndex(of: t) ?? 0) }
                 },
                 onHold: { router.present(.trackActions(t)) },
                 onMore: more ? { router.present(.trackActions(t)) } : nil,
                 onRetry: { app.retry(t.id) },
                 onCancel: { app.cancelDownload(t.id) })
    }

    private func header(trackCount: Int) -> some View {
        let df = DateFormatter()
        df.setLocalizedDateFormatFromTemplate("EEE d MMM")
        var parts = [df.string(from: Date())]
        if trackCount > 0 { parts.append(plural(trackCount, "track")) }
        if library.storageBytes > 0 { parts.append(Fmt.bytes(library.storageBytes)) }
        return LargeTitle(title: "Listen", overline: greeting(), subline: parts.joined(separator: "  \u{00B7}  ")) {
            StatsButton { router.push(.stats) }
        }
    }

    private func greeting() -> String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5...11: return "Good morning"
        case 12...17: return "Good afternoon"
        case 18...22: return "Good evening"
        default: return "Up late"
        }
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

private struct ContinueCard: View {
    let track: Track
    let onTap: () -> Void
    let onHold: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let total = track.durationSec * 1000
        let fraction = total > 0 ? Double(track.lastPositionMs) / Double(total) : 0
        let left = max(0, (total - track.lastPositionMs) / 1000)
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomTrailing) {
                Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: 520, crop: false))
                VStack {
                    Spacer()
                    DitherProgressBar(progress: fraction, height: 3).background(c.bg.opacity(0.75))
                }
                ZStack {
                    StarShape(.cookie9).fill(c.accent)
                    Glyph(.play, size: 20, color: c.onAccent)
                }
                .frame(width: 36, height: 36)
                .padding(.trailing, 10).padding(.bottom, 12)
            }
            .frame(width: 252, height: 252 * 9 / 16)
            .clipShape(RoundedRectangle(cornerRadius: Radius.l, style: .continuous))
            Text(track.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1).padding(.top, 10)
            Overline(total > 0 ? "\(Fmt.total(left)) left \u{00B7} \(track.channelName)" : track.channelName).padding(.top, 3).padding(.bottom, 4)
        }
        .frame(width: 252)
        .onTapAndHold(onTap, hold: onHold)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Resume")
    }
}

/// A favourite, cut into its own expressive shape; pressing gives it a springy turn.
private struct SquareTile: View {
    let track: Track
    let onTap: () -> Void
    let onHold: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        VStack(spacing: 0) {
            Color.clear.overlay(RemoteImage(url: track.thumbnailUrl, trackId: track.id, pixels: 300))
                .frame(width: 132, height: 132)
                .clipShape(StarShape(StarSpec.pick(track.id)))
            Text(track.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1).padding(.top, 10)
            Text(track.channelName).style(.monoSmall).foregroundColor(c.textTertiary).lineLimit(1).padding(.bottom, 4)
        }
        .frame(width: 132)
        .onTapAndHold(onTap, hold: onHold)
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
