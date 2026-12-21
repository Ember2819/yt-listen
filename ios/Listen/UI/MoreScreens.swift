import SwiftUI
import UIKit

// MARK: - Playlist

struct PlaylistScreen: View {
    let playlistId: Int64
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var player: PlayerEngine
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @State var offset: CGFloat = 0

    var body: some View {
        let c = theme.colors
        if let p = library.playlist(playlistId) {
            let tracks = app.visibleTracks(library.tracks(in: p))
            let length = tracks.reduce(Int64(0)) { $0 + max(0, $1.durationSec) }
            ZStack(alignment: .top) {
                ScrollView(.vertical, showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        OffsetReader(space: "playlist")
                        Spacer().frame(height: 56)
                        // A stacked header with presence: a big mosaic, the name at display size, then a plain caption.
                        VStack(alignment: .leading, spacing: 0) {
                            PlaylistArt(tracks: tracks, radius: Radius.l).frame(width: 184, height: 184)
                            Text(p.name).style(.display).foregroundColor(c.text).lineLimit(3).lineSpacing(TypeStyle.display.lineSpacing)
                                .fixedSize(horizontal: false, vertical: true).padding(.top, 20)
                                .accessibilityAddTraits(.isHeader)
                            Text(plural(tracks.count, "track") + (length > 0 ? " \u{00B7} \(Fmt.total(length))" : ""))
                                .style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.top, 4)
                            HStack(spacing: 8) {
                                PillButton("Play", sym: .play, enabled: !tracks.isEmpty) { app.play(tracks) }.expanded()
                                PillButton("Shuffle", sym: .shuffle, style: .secondary, enabled: !tracks.isEmpty) { app.play(tracks, shuffle: true) }.expanded()
                                CircleButton(.add, "Add tracks", style: .tonal) { router.present(.addToPlaylist(p.id)) }
                            }
                            .padding(.top, 20)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 20)
                        .padding(.top, 4)
                        SectionHeader(title: "Tracks").padding(.top, 14)
                        if tracks.isEmpty {
                            EmptyState(title: "This playlist is empty", message: "Pick tracks from your library to fill it.", seed: p.name, action: "Add tracks") {
                                router.present(.addToPlaylist(p.id))
                            }
                            .padding(.top, 24)
                        }
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                            HStack(spacing: 0) {
                                TrackRow(track: t, isCurrent: player.current?.id == t.id, isPlaying: player.isPlaying,
                                         onTap: {
                                             if player.current?.id == t.id { withAnimation(Motion.sheet) { router.playerExpanded = true } }
                                             else { app.play(tracks, start: i) }
                                         },
                                         onHold: { router.present(.trackActions(t, playlistId: p.id)) },
                                         onMore: { router.present(.trackActions(t, playlistId: p.id)) },
                                         onRetry: { app.retry(t.id) }, onCancel: { app.cancelDownload(t.id) })
                                VStack(spacing: 0) {
                                    Button { move(p, i, -1) } label: { Glyph(.chevronDown, size: 14, color: c.textTertiary).rotationEffect(.degrees(180)).frame(width: 28, height: 26) }
                                        .disabled(i == 0).opacity(i == 0 ? 0.3 : 1).accessibilityLabel("Move up")
                                    Button { move(p, i, 1) } label: { Glyph(.chevronDown, size: 14, color: c.textTertiary).frame(width: 28, height: 26) }
                                        .disabled(i == tracks.count - 1).opacity(i == tracks.count - 1 ? 0.3 : 1).accessibilityLabel("Move down")
                                }
                                .buttonStyle(PressStyle(scale: 0.85))
                                .padding(.trailing, 6)
                            }
                        }
                        Spacer().frame(height: dockInset)
                    }
                }
                .coordinateSpace(name: "playlist")
                .onPreferenceChange(ScrollOffsetKey.self) { offset = $0 }
                TopBar(title: p.name, showTitle: offset > 290) {
                    if tracks.contains(where: { $0.asVideo.publicURL != nil }) {
                        CircleButton(.share, "Share playlist", tint: c.textSecondary) { app.sharePlaylist(p.name, tracks) }
                    }
                    CircleButton(.rename, "Rename playlist", tint: c.textSecondary) {
                        router.present(.name(title: "Rename playlist", initial: p.name, placeholder: "Name", confirm: "Rename") { library.renamePlaylist(p.id, $0) })
                    }
                    CircleButton(.trash, "Delete playlist", tint: c.textSecondary) {
                        router.present(.confirm(title: "Delete \u{201C}\(p.name)\u{201D}?", message: "The tracks stay in your library.", confirm: "Delete", danger: true) {
                            router.pop()
                            library.deletePlaylist(p.id)
                        })
                    }
                }
            }
        } else {
            VStack {
                TopBar()
                EmptyState(title: "Playlist not found", message: "It may have been deleted.", seed: "gone").padding(.top, 60)
                Spacer()
            }
        }
    }

    /// Moves a visible row one step, mapped back onto the playlist's own order (which may hold hidden tracks).
    private func move(_ p: Playlist, _ i: Int, _ dir: Int) {
        let visible = app.visibleTracks(library.tracks(in: p)).map(\.id)
        let j = i + dir
        guard visible.indices.contains(i), visible.indices.contains(j),
              let from = p.trackIds.firstIndex(of: visible[i]), let to = p.trackIds.firstIndex(of: visible[j]) else { return }
        Haptics.tick()
        withAnimation(Motion.snappy) {
            library.movePlaylistTrack(p.id, from: IndexSet(integer: from), to: dir > 0 ? to + 1 : to)
        }
    }
}

// MARK: - Stats

struct StatsScreen: View {
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset

    var body: some View {
        StatsBody(stats: library.stats, dockInset: dockInset)
    }
}

private struct StatsBody: View {
    @ObservedObject var stats: StatsStore
    let dockInset: CGFloat
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let s = stats.stats
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                CircleButton(.back, "Back", style: .tonal) { router.pop() }
                Text("Listening stats").style(.headline).foregroundColor(c.text).frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 6)
                if !s.isEmpty {
                    CircleButton(.restart, "Reset stats", tint: c.textSecondary) {
                        router.present(.confirm(title: "Reset listening stats?",
                                                message: "This clears every minute and play counted so far. Your library and play counts on tracks stay as they are.",
                                                confirm: "Reset", danger: true) { stats.clear() })
                    }
                }
            }
            .padding(.horizontal, 12).padding(.top, 8)
            .frame(height: 72)
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    if s.isEmpty {
                        EmptyState(title: "Nothing counted yet", message: "Play something and your listening time shows up here.", seed: "stats").padding(.top, 60)
                    } else {
                        // One big number, the chart right under it, then the figures set like a printed table.
                        Hero(s: s)
                        DayBars(days: s.lastDays).padding(.top, 28)
                        SectionHeader(title: "Listening time").padding(.top, 20)
                        Figures(items: [
                            StatFigure(label: "Today", value: minutes(s.todayMs), unit: "min"),
                            StatFigure(label: "Last 7 days", value: minutes(s.weekMs), unit: "min"),
                            StatFigure(label: "Last 30 days", value: minutes(s.monthMs), unit: "min"),
                            StatFigure(label: "Daily average", value: minutes(s.activeDays > 0 ? s.totalMs / Int64(s.activeDays) : 0), unit: "min"),
                        ])
                        SectionHeader(title: "Plays and streaks").padding(.top, 20)
                        Streak(current: s.currentStreak, longest: s.longestStreak)
                        Figures(items: [
                            StatFigure(label: "Plays", value: count(s.plays), unit: nil),
                            StatFigure(label: "Tracks", value: count(s.distinctTracks), unit: nil),
                        ])
                        if !s.topTracks.isEmpty {
                            SectionHeader(title: "Top tracks").padding(.top, 20)
                            ForEach(Array(s.topTracks.enumerated()), id: \.element.id) { i, t in TopRow(rank: i + 1, item: t, detail: t.subtitle) }
                        }
                        if !s.topChannels.isEmpty {
                            SectionHeader(title: "Top channels").padding(.top, 14)
                            ForEach(Array(s.topChannels.enumerated()), id: \.element.id) { i, t in TopRow(rank: i + 1, item: t, detail: plural(t.plays, "play")) }
                        }
                    }
                    Spacer().frame(height: dockInset + 16)
                }
            }
        }
    }
}

private func minutes(_ ms: Int64) -> String {
    if ms <= 0 { return "0" }
    if ms < 60_000 { return "<1" }
    return count(Int(ms / 60_000))
}

private func count(_ n: Int) -> String {
    let f = NumberFormatter()
    f.numberStyle = .decimal
    return f.string(from: NSNumber(value: n)) ?? "\(n)"
}

private func days(_ n: Int) -> String { n == 1 ? "day" : "days" }

/// The figures in the table rows and the streak seal: mono, tabular, a little tighter than the mono scale.
private func figureFont(_ size: CGFloat) -> Font { Fonts.mono(size, 400) }

/// The one big number: total minutes, set large in Geist with tabular figures, no frame around it.
private struct Hero: View {
    let s: ListeningStats
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let total = minutes(s.totalMs)
        // Steps down for very long totals so it never wraps.
        let size: CGFloat = total.count <= 5 ? 96 : total.count <= 7 ? 76 : 60
        let hours = Double(s.totalMs) / 3_600_000
        var detail = ""
        if hours >= 1 { detail += String(format: "%.1f hours \u{00B7} ", hours) }
        detail += plural(s.activeDays, "day")
        if let first = s.firstDay {
            let d = Date(timeIntervalSince1970: Double(first) * 86_400 - Double(TimeZone.current.secondsFromGMT()))
            let f = DateFormatter(); f.setLocalizedDateFormatFromTemplate("MMM d, yyyy")
            detail += " since " + f.string(from: d)
        }
        return VStack(alignment: .leading, spacing: 0) {
            Text(total)
                .font(Fonts.sans(size, 750).monospacedDigit())
                .tracking(-0.055 * size)
                .foregroundColor(c.text)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
                // Trim the line box so the caption tucks right under the figures.
                .padding(.top, -size * 0.1)
                .padding(.bottom, -size * 0.14)
            Text("minutes listened").style(.title).foregroundColor(c.accent).padding(.leading, 2).padding(.top, 4)
            Text(detail).style(.small).foregroundColor(c.textSecondary).padding(.leading, 2).padding(.top, 4)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.leading, 18).padding(.trailing, 20).padding(.top, 20).padding(.bottom, 4)
        .accessibilityElement(children: .combine)
    }
}

private struct StatFigure: Hashable {
    let label: String
    let value: String
    let unit: String?
}

/// Figures set two to a line between hairline rules, like a printed table rather than a wall of tiles.
private struct Figures: View {
    let items: [StatFigure]

    var body: some View {
        let rows = stride(from: 0, to: items.count, by: 2).map { Array(items[$0..<min($0 + 2, items.count)]) }
        VStack(spacing: 0) {
            ForEach(rows.indices, id: \.self) { r in
                Hairline()
                HStack(alignment: .top, spacing: 0) {
                    ForEach(rows[r], id: \.self) { FigureCell(figure: $0) }
                    if rows[r].count == 1 { Color.clear.frame(maxWidth: .infinity, maxHeight: 1) }
                }
            }
            Hairline()
        }
        .padding(.horizontal, 20)
    }
}

private struct FigureCell: View {
    let figure: StatFigure
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .firstTextBaseline, spacing: 5) {
                Text(figure.value).font(figureFont(28)).tracking(-0.03 * 28).foregroundColor(c.text).lineLimit(1).minimumScaleFactor(0.6)
                if let u = figure.unit { Text(u).style(.small).foregroundColor(c.textTertiary).lineLimit(1) }
            }
            Text(figure.label).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
        }
        .padding(.top, 14).padding(.bottom, 14).padding(.trailing, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// The current streak sits in a scalloped seal: a small award for showing up day after day.
private struct Streak: View {
    let current: Int
    let longest: Int
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let lit = current > 0
        HStack(spacing: 16) {
            ZStack {
                StarShape(.cookie12).fill(lit ? c.accent : c.accentWash)
                Text("\(current)").font(figureFont(24)).tracking(-0.03 * 24).foregroundColor(lit ? c.onAccent : c.accent)
                    .lineLimit(1).minimumScaleFactor(0.5).padding(.horizontal, 8)
            }
            .frame(width: 64, height: 64)
            VStack(alignment: .leading, spacing: 2) {
                Text("Current streak").style(.bodyStrong).foregroundColor(c.text)
                Text("\(current) \(days(current)) in a row \u{00B7} longest \(longest) \(days(longest))")
                    .style(.small).foregroundColor(c.textSecondary).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 20).padding(.top, 2).padding(.bottom, 14)
        .accessibilityElement(children: .combine)
    }
}

/// Fourteen solid pills: past days quieter, today at full strength. Only today and the busiest day carry a number.
private struct DayBars: View {
    let days: [Int64]
    @EnvironmentObject var theme: Theme
    @State var grown = false

    private let plot: CGFloat = 128

    var body: some View {
        let c = theme.colors
        let top = days.max() ?? 0
        let maxMs = max(1, top)
        let peak: Int? = top > 0 ? days.firstIndex(of: top) : nil
        let cal = Calendar.current
        let today = Date()
        let dates = days.indices.map { cal.date(byAdding: .day, value: -(days.count - 1 - $0), to: today) ?? today }
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .lastTextBaseline) {
                Text("Last 14 days").style(.bodyStrong).foregroundColor(c.text)
                Spacer(minLength: 8)
                Text("min per day").style(.small).foregroundColor(c.textTertiary)
            }
            HStack(alignment: .bottom, spacing: 6) {
                ForEach(days.indices, id: \.self) { i in
                    bar(i, maxMs: maxMs, labelled: i == days.count - 1 || i == peak)
                }
            }
            .padding(.top, 12)
            HStack(spacing: 6) {
                ForEach(days.indices, id: \.self) { i in
                    let isToday = i == days.count - 1
                    Text(String(cal.veryShortWeekdaySymbols[cal.component(.weekday, from: dates[i]) - 1]))
                        .font(Fonts.sans(11, isToday ? 600 : 400))
                        .foregroundColor(isToday ? c.text : c.textTertiary)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                }
            }
            .padding(.top, 8)
        }
        .padding(.horizontal, 20)
        .onAppear { grown = true }
        .accessibilityElement()
        .accessibilityLabel(summary(dates))
    }

    private func bar(_ i: Int, maxMs: Int64, labelled: Bool) -> some View {
        let c = theme.colors
        let ms = days[i]
        let isToday = i == days.count - 1
        let target: Double = ms <= 0 ? 0 : min(1, max(0.05, Double(ms) / Double(maxMs)))
        let height: CGFloat = plot * CGFloat(grown ? target : 0)
        let fill: Color = isToday ? c.accent : c.accent.opacity(0.42)
        let delay: Double = 0.12 + Double(i) * 0.035
        return VStack(spacing: 4) {
            Text(labelled ? minutes(ms) : " ")
                .style(.monoSmall)
                .foregroundColor(isToday ? c.accent : c.textTertiary)
                .lineLimit(1)
                .fixedSize()
                .frame(width: 1)
            ZStack(alignment: .bottom) {
                if target > 0 {
                    Capsule().fill(fill).frame(height: max(0, height))
                } else {
                    // A dot, so a day with nothing still reads as a day.
                    Circle().fill(c.hairlineStrong).frame(width: 6, height: 6)
                }
            }
            .frame(maxWidth: .infinity)
            .frame(height: plot, alignment: .bottom)
        }
        .frame(maxWidth: .infinity)
        .animation(theme.richMotion ? Motion.springy.delay(delay) : nil, value: grown)
    }

    private func summary(_ dates: [Date]) -> String {
        let f = DateFormatter()
        f.setLocalizedDateFormatFromTemplate("EEE d")
        return "Last 14 days: " + days.indices.map { "\(f.string(from: dates[$0])), \(minutes(days[$0])) min" }.joined(separator: "; ")
    }
}

private struct TopRow: View {
    let rank: Int
    let item: TopItem
    let detail: String
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        // The podium sits in shapes; the rest of the ranks are plain numerals.
        let podium: StarSpec? = rank == 1 ? .cookie9 : rank == 2 ? .clover4 : rank == 3 ? .sunny : nil
        HStack(spacing: 0) {
            ZStack {
                if let p = podium {
                    StarShape(p).fill(rank == 1 ? c.accent : c.accentWash)
                    Text("\(rank)").style(.mono).foregroundColor(rank == 1 ? c.onAccent : c.accent)
                } else {
                    Text("\(rank)").style(.mono).foregroundColor(c.textTertiary)
                }
            }
            .frame(width: 34, height: 34)
            .frame(width: 48, alignment: .leading)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                if !detail.trimmed().isEmpty { Text(detail).style(.small).foregroundColor(c.textTertiary).lineLimit(1) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            HStack(alignment: .firstTextBaseline, spacing: 0) {
                Text(minutes(item.listenedMs)).style(.mono).foregroundColor(c.textSecondary)
                Text(" min").font(Fonts.sans(12, 400)).foregroundColor(c.textTertiary)
            }
            .padding(.leading, 12)
        }
        .padding(.horizontal, 20).padding(.vertical, 8)
        .frame(minHeight: 56)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Shared link

/// What a shared or pasted link points to, with the obvious next step.
struct SharedLinkSheet: View {
    @State private var downloadAudio = false
    let maxHeight: CGFloat
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader(title: "From a link")
            FitScroll(maxHeight: maxHeight - 60) {
                content.padding(.bottom, 18)
            }
        }
        .onDisappear { app.cancelSharedLink() }
    }

    @ViewBuilder private var content: some View {
        switch app.sharedLink {
        case .none:
            Color.clear.frame(height: 1)
        case .loading(let text):
            resolving(text, progress: nil)
        case .progress(let text, let done, let total):
            resolving(text, progress: total > 0 ? Double(done) / Double(total) : nil)
        case .failed(let message):
            EmptyState(title: "Couldn't open that link", message: message, seed: "link")
        case .video(let v):
            foundVideo(v, note: nil)
        case .channel(let ch):
            foundChannel(ch)
        case .collection(let name, let items):
            foundCollection(name ?? "Shared playlist", items, note: nil)
        case .music(let name, let service, let kind, let items, let total):
            if kind == .track, let v = items.first {
                foundVideo(v, note: SoundCloudID.isTrack(v.id) ? "From SoundCloud" : "Matched from \(service.label)")
            } else if items.isEmpty {
                EmptyState(title: "No songs found", message: "None of the songs on this \(service.label) \(kind.noun) could be found on YouTube.", seed: "link")
            } else {
                foundCollection(name, items, note: items.count < total ? "Found \(items.count) of \(total) songs" : "From \(service.label)")
            }
        }
    }

    private func resolving(_ text: String, progress: Double?) -> some View {
        let c = theme.colors
        return VStack(alignment: .leading, spacing: 12) {
            RoundedRectangle(cornerRadius: Radius.l, style: .continuous).fill(c.raised).aspectRatio(16 / 9, contentMode: .fit)
                .overlay(LoadingIndicator(size: 40))
            Capsule().fill(c.raised).frame(height: 18).frame(maxWidth: .infinity).padding(.trailing, 60)
            if let p = progress {
                DitherProgressBar(progress: p, height: 3)
            }
            Text(text).style(.small).foregroundColor(c.textTertiary).lineLimit(1)
        }
        .padding(.horizontal, 20).padding(.vertical, 8)
    }

    private func foundVideo(_ v: VideoItem, note: String?) -> some View {
        let c = theme.colors
        let saved = app.isSaved(v.id)
        let meta = [Fmt.videoMeta(v).nilIfBlank, note].compactMap { $0 }.joined(separator: " \u{00B7} ")
        return VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomTrailing) {
                Color.clear.overlay(RemoteImage(url: v.thumbnailUrl, trackId: nil, pixels: 640, crop: false))
                DurationBadge(text: v.isLive ? "LIVE" : Fmt.duration(v.durationSec)).padding(8)
            }
            .aspectRatio(16 / 9, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: Radius.l, style: .continuous))
            Text(v.title).style(.headline).foregroundColor(c.text).lineLimit(3).padding(.top, 14)
            Text(v.channelName).style(.body).foregroundColor(c.textSecondary).padding(.top, 4)
            if !meta.isEmpty { Text(meta).style(.small).foregroundColor(c.textTertiary).lineLimit(1).padding(.top, 4) }
            if saved, let state = library.track(v.id)?.downloadState, state == .failed || state == .paused || state == .streaming {
                PillButton(state == .failed ? "Retry download" : state == .streaming ? "Download" : "Resume download", sym: .download) { app.retry(v.id) }
                    .expanded().padding(.top, 18)
            } else {
                PillButton(saved ? "In your library" : "Add to library", sym: saved ? .check : .add, style: saved ? .secondary : .primary, enabled: !saved) { app.add(v) }
                    .expanded().padding(.top, 18)
            }
            HStack(spacing: 8) {
                PillButton("Play now", sym: .play, style: .secondary) { closeThen(router) { app.play([v]) } }.expanded()
                if let cid = v.channelId {
                    PillButton("Channel", style: .secondary) { closeThen(router) { router.push(.channel(cid, nil)) } }.expanded()
                }
            }
            .padding(.top, 8)
        }
        .padding(.horizontal, 20)
    }

    private func foundCollection(_ name: String, _ items: [VideoItem], note: String?) -> some View {
        let c = theme.colors
        let tracks = items.map { app.transientTrack($0) }
        let length = items.reduce(Int64(0)) { $0 + max(0, $1.durationSec) }
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 16) {
                PlaylistArt(tracks: tracks, radius: Radius.l).frame(width: 96, height: 96)
                VStack(alignment: .leading, spacing: 0) {
                    Text(name).style(.headline).foregroundColor(c.text).lineLimit(3).fixedSize(horizontal: false, vertical: true)
                    Text(plural(items.count, "track") + (length > 0 ? " \u{00B7} \(Fmt.total(length))" : ""))
                        .style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.top, 4)
                    if let n = note { Text(n).style(.small).foregroundColor(c.textTertiary).padding(.top, 4) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(spacing: 12) {
                Text("Download \(plural(items.count, "track")) for offline listening").style(.bodyStrong).foregroundColor(c.text)
                    .frame(maxWidth: .infinity, alignment: .leading)
                SlateToggle(isOn: $downloadAudio)
            }
            .frame(minHeight: 56)
            .contentShape(Rectangle())
            .onTapGesture { Haptics.toggle(); downloadAudio.toggle() }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Download \(plural(items.count, "track")) for offline listening")
            .accessibilityValue(downloadAudio ? "On" : "Off")
            .accessibilityAddTraits(.isButton)
            .padding(.top, 10)
            PillButton("Save as playlist", sym: .add) {
                closeThen(router) {
                    let id = library.createPlaylist(name)
                    if downloadAudio { app.add(items, announce: false) }
                    else { library.insert(items, download: false) }
                    library.addToPlaylist(id, items.map(\.id))
                    router.show("Saved \u{201C}\(name)\u{201D}")
                    router.push(.playlist(id))
                }
            }
            .expanded().padding(.top, 18)
            PillButton("Play now", sym: .play, style: .secondary) { closeThen(router) { app.play(items) } }
                .expanded().padding(.top, 8)
        }
        .padding(.horizontal, 20)
    }

    private func foundChannel(_ ch: ChannelItem) -> some View {
        let c = theme.colors
        let saved = library.channel(ch.id) != nil
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 16) {
                Avatar(url: ch.avatarUrl, seed: ch.name).overlay(Circle().strokeBorder(c.hairlineStrong, lineWidth: 1)).frame(width: 72, height: 72)
                VStack(alignment: .leading, spacing: 0) {
                    Text(ch.name).style(.headline).foregroundColor(c.text).lineLimit(2)
                    if ch.subscriberCount >= 0 {
                        Text("\(Fmt.count(ch.subscriberCount)) subscribers").style(.small).foregroundColor(c.textSecondary).padding(.top, 4)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            PillButton("Open channel") { closeThen(router) { router.push(.channel(ch.id, ch)) } }.expanded().padding(.top, 18)
            PillButton(saved ? "Saved" : "Save channel", sym: saved ? .check : .add, style: .secondary, enabled: !saved) { app.saveChannel(ch) }
                .expanded().padding(.top, 8)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 20)
    }
}
