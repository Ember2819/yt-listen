import SwiftUI
import UIKit

private let scrim = Color.black.opacity(0.52)

private struct HeightKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

/// A scroll view that is as tall as its content, up to [maxHeight].
struct FitScroll<C: View>: View {
    var maxHeight: CGFloat
    @ViewBuilder var content: () -> C
    @State var height: CGFloat = 0

    var body: some View {
        ScrollView(.vertical, showsIndicators: false) {
            content()
                .background(GeometryReader { g in Color.clear.preference(key: HeightKey.self, value: g.size.height) })
        }
        .frame(height: height > 0 ? min(height, maxHeight) : nil)
        .onPreferenceChange(HeightKey.self) { h in if abs(h - height) > 0.5 { height = h } }
    }
}

// MARK: - Sheet

/// The app's bottom sheet: a detached card that springs up over a scrim, dragged down to close.
struct SheetHost: View {
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var drag: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                if router.sheet != nil {
                    scrim.opacity(Double(1 - min(1, max(0, drag) / 400)))
                        .ignoresSafeArea()
                        .onTapGesture { router.dismissSheet() }
                        .transition(.opacity)
                        .accessibilityLabel("Close")
                        .accessibilityAddTraits(.isButton)
                }
                if let s = router.sheet {
                    card(s, maxHeight: geo.size.height * 0.86)
                        .id(s.id)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .bottom)
        }
        .onChange(of: router.sheet?.id) { _ in drag = 0 }
    }

    private func card(_ s: SheetKind, maxHeight: CGFloat) -> some View {
        let c = theme.colors
        return VStack(spacing: 0) {
            // The handle strip is the drag area, so lists inside the sheet still scroll.
            ZStack { Capsule().fill(c.hairlineStrong).frame(width: 40, height: 5) }
                .frame(maxWidth: .infinity, minHeight: 24)
                .contentShape(Rectangle())
                .gesture(dragGesture)
            SheetContent(kind: s, maxHeight: maxHeight - 40)
        }
        .padding(.bottom, 6)
        .frame(maxWidth: 560)
        .background(RoundedRectangle(cornerRadius: 28, style: .continuous).fill(c.surface))
        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(c.hairlineStrong, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .padding(.horizontal, 8)
        .padding(.bottom, 8)
        .offset(y: max(0, drag) + min(0, drag) * 0.15)
        .simultaneousGesture(dragGesture)
    }

    private var dragGesture: some Gesture {
        DragGesture(minimumDistance: 8)
            .onChanged { v in
                // Only downward drags that start vertically.
                guard abs(v.translation.height) > abs(v.translation.width) else { return }
                drag = v.translation.height
            }
            .onEnded { v in
                if v.translation.height > 110 || v.predictedEndTranslation.height > 320 {
                    router.dismissSheet()
                } else {
                    withAnimation(Motion.snappy) { drag = 0 }
                }
            }
    }
}

private struct SheetContent: View {
    let kind: SheetKind
    let maxHeight: CGFloat

    var body: some View {
        switch kind {
        case .trackActions(let t, let pid, let q, let sel): FitScroll(maxHeight: maxHeight) { TrackActionsSheet(track: t, playlistId: pid, showQueue: q, selectable: sel) }
        case .videoActions(let v): FitScroll(maxHeight: maxHeight) { VideoActionsSheet(video: v) }
        case .playlistPicker(let ts): PlaylistPickerSheet(tracks: ts, maxHeight: maxHeight)
        case .queue: QueueSheet(maxHeight: maxHeight)
        case .speed: SpeedSheet()
        case .sleep: SleepSheet()
        case .sharedLink: SharedLinkSheet(maxHeight: maxHeight)
        case .sort: SortSheet()
        case .addToPlaylist(let id): AddTracksSheet(playlistId: id, maxHeight: maxHeight)
        case .channelActions(let c): ChannelActionsSheet(channel: c)
        case .playlistActions(let p): PlaylistActionsSheet(playlist: p)
        }
    }
}

/// One row of a sheet menu. Every action wears its own soft shape, which turns under the finger.
struct SheetAction: View {
    let sym: Sym
    let label: String
    var danger = false
    var enabled = true
    var detail: String? = nil
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    init(_ sym: Sym, _ label: String, danger: Bool = false, enabled: Bool = true, detail: String? = nil, action: @escaping () -> Void) {
        self.sym = sym; self.label = label; self.danger = danger; self.enabled = enabled; self.detail = detail; self.action = action
    }

    var body: some View {
        Button {
            Haptics.tick()
            action()
        } label: { SheetActionLabel(sym: sym, label: label, danger: danger, enabled: enabled, detail: detail) }
        .buttonStyle(SheetActionStyle())
        .disabled(!enabled)
    }
}

private struct SheetActionStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .environment(\.isPressedHint, configuration.isPressed)
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(Motion.press, value: configuration.isPressed)
    }
}

private struct PressedHintKey: EnvironmentKey { static let defaultValue = false }
private struct SheetRowInsetKey: EnvironmentKey { static let defaultValue: CGFloat = 18 }
extension EnvironmentValues {
    var isPressedHint: Bool {
        get { self[PressedHintKey.self] }
        set { self[PressedHintKey.self] = newValue }
    }
    /// How far a sheet action's content sits from its row's edges; a [SheetGroup] tightens it to keep the rail.
    var sheetRowInset: CGFloat {
        get { self[SheetRowInsetKey.self] }
        set { self[SheetRowInsetKey.self] = newValue }
    }
}

/// A rounded group of sheet actions, set off from the sheet by its fill alone: a raised step in the dark, a
/// recessed one in the light, where white on near-white would vanish. No outline.
struct SheetGroup<Content: View>: View {
    let content: () -> Content
    @EnvironmentObject var theme: Theme

    init(@ViewBuilder content: @escaping () -> Content) { self.content = content }

    var body: some View {
        let c = theme.colors
        VStack(spacing: 0) { content() }
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity)
            .environment(\.sheetRowInset, 10)
            .background(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).fill(c.isDark ? c.raised : c.bg))
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
    }
}

private struct SheetActionLabel: View {
    let sym: Sym
    let label: String
    let danger: Bool
    let enabled: Bool
    let detail: String?
    @EnvironmentObject var theme: Theme
    @Environment(\.isPressedHint) var pressed
    @Environment(\.sheetRowInset) var inset

    var body: some View {
        let c = theme.colors
        let tint = !enabled ? c.textTertiary : danger ? c.danger : c.text
        let glyph = danger ? c.danger : c.accent
        HStack(spacing: 14) {
            ZStack {
                StarShape(StarSpec.mark(label), spin: pressed ? 45 : 0)
                    .fill(danger ? c.danger.opacity(0.14) : c.accentWash)
                    .animation(Motion.springy, value: pressed)
                Glyph(sym, size: 19, color: enabled ? glyph : glyph.opacity(0.45))
            }
            .frame(width: 40, height: 40)
            Text(label).style(.body).foregroundColor(tint).frame(maxWidth: .infinity, alignment: .leading).lineLimit(2)
            if let d = detail { Text(d).style(d.contains { $0.isLetter } ? .small : .mono).foregroundColor(c.textTertiary).lineLimit(1) }
        }
        .padding(.horizontal, inset)
        .padding(.vertical, 3)
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }
}

struct SheetHeader: View {
    let artwork: String?
    var trackId: String? = nil
    let title: String
    let subtitle: String
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 16) {
            Color.clear.overlay(RemoteImage(url: artwork, trackId: trackId, pixels: 200))
                .frame(width: 64, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: Radius.s, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(title).style(.title).foregroundColor(c.text).lineLimit(2).fixedSize(horizontal: false, vertical: true)
                Text(subtitle).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 20)
        .padding(.top, 2)
        .padding(.bottom, 12)
    }
}

/// Runs [action] after the sheet has started to close, so the next screen or dialog doesn't fight it.
@MainActor
func closeThen(_ router: Router, _ action: @escaping () -> Void) {
    router.dismissSheet()
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { action() }
}

// MARK: - Menus

struct VideoActionsSheet: View {
    let video: VideoItem
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        let saved = app.isSaved(video.id)
        VStack(spacing: 0) {
            SheetHeader(artwork: video.thumbnailUrl, title: video.title, subtitle: video.channelName)
            SheetGroup {
                SheetAction(.play, "Play now", detail: saved ? nil : "Streams") { closeThen(router) { app.play([video]) } }
                SheetAction(.playlistPlay, "Play next") { closeThen(router) { app.playNext(app.transientTrack(video)) } }
                SheetAction(.queue, "Add to queue") { closeThen(router) { app.enqueue(app.transientTrack(video)) } }
                if saved, let state = library.track(video.id)?.downloadState, state == .failed || state == .paused || state == .streaming {
                    SheetAction(.download, state == .failed ? "Retry download" : state == .streaming ? "Download" : "Resume download") {
                        closeThen(router) { app.retry(video.id) }
                    }
                } else if saved {
                    SheetAction(.taskAlt, "In your library", enabled: false) {}
                } else {
                    SheetAction(.add, "Add to library") { closeThen(router) { app.add(video) } }
                }
                if let cid = video.channelId {
                    SheetAction(.person, "Open channel") { closeThen(router) { router.push(.channel(cid, nil)) } }
                }
                if let url = video.publicURL {
                    SheetAction(.link, "Copy link") { closeThen(router) { app.copyLink(url) } }
                    SheetAction(.share, "Share") { closeThen(router) { app.shareLink(video.title, url) } }
                }
            }
            Spacer().frame(height: 10)
        }
    }
}

struct TrackActionsSheet: View {
    let track: Track
    var playlistId: Int64? = nil
    var showQueue = true
    var selectable = false
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        let t = library.track(track.id) ?? track
        let saved = app.isSaved(t.id)
        VStack(spacing: 0) {
            SheetHeader(artwork: t.thumbnailUrl, trackId: t.id, title: t.title, subtitle: t.channelName)
            SheetGroup {
                // Groups keep each builder under ten children.
                Group {
                    if showQueue {
                        SheetAction(.playlistPlay, "Play next") { closeThen(router) { app.playNext(t) } }
                        SheetAction(.queue, "Add to queue") { closeThen(router) { app.enqueue(t) } }
                    }
                    SheetAction(.playlistAdd, "Add to playlist") { router.present(.playlistPicker([t])) }
                    if saved {
                        SheetAction(t.favorite ? .heartFill : .heart, t.favorite ? "Remove from favourites" : "Add to favourites") {
                            closeThen(router) { library.setFavorite(t.id, !t.favorite) }
                        }
                    } else {
                        SheetAction(.add, "Add to library") { closeThen(router) { app.add(t.asVideo) } }
                    }
                    if let cid = t.channelId {
                        SheetAction(.person, "Open channel") { closeThen(router) { router.push(.channel(cid, nil)) } }
                    }
                    if let url = t.asVideo.publicURL {
                        SheetAction(.link, "Copy link") { closeThen(router) { app.copyLink(url) } }
                        SheetAction(.share, "Share link") { closeThen(router) { app.shareLink(t.title, url) } }
                    }
                }
                Group {
                    if saved && (t.downloadState == .streaming || t.downloadState == .paused || t.downloadState == .failed) {
                        SheetAction(.download, t.downloadState == .failed ? "Retry download" : "Download") {
                            closeThen(router) { app.retry(t.id) }
                        }
                    }
                    if t.isDownloaded {
                        SheetAction(.note, "Share audio file") { closeThen(router) { app.shareAudioFile(t) } }
                    }
                    if saved {
                        SheetAction(.rename, "Rename") {
                            router.present(.name(title: "Rename track", initial: t.title, placeholder: "Title", confirm: "Rename") { name in
                                library.rename(t.id, name)
                            })
                        }
                    }
                    SheetAction(.info, "Details") { router.present(.details(t)) }
                    if selectable {
                        SheetAction(.checkCircle, "Select") { closeThen(router) { router.selectRequest = t.id } }
                    }
                    if let pid = playlistId {
                        SheetAction(.trash, "Remove from this playlist") { closeThen(router) { library.removeFromPlaylist(pid, t.id) } }
                    }
                }
            }
            if playlistId == nil && saved {
                SheetGroup {
                    SheetAction(.trash, "Remove from library", danger: true) { closeThen(router) { app.remove([t]) } }
                }
            }
            Spacer().frame(height: 10)
        }
    }
}

struct PlaylistPickerSheet: View {
    let tracks: [Track]
    let maxHeight: CGFloat
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        VStack(spacing: 0) {
            SectionHeader(title: "Add to playlist", count: tracks.count)
            SheetGroup {
                SheetAction(.add, "New playlist") {
                    router.present(.name(title: "New playlist", initial: "", placeholder: "Name", confirm: "Create") { name in
                        let id = library.createPlaylist(name)
                        app.addToPlaylist(id, tracks)
                    })
                }
            }
            if !library.playlists.isEmpty {
                FitScroll(maxHeight: min(360, maxHeight - 160)) {
                    SheetGroup {
                        ForEach(library.playlists) { p in
                            let all = tracks.allSatisfy { p.trackIds.contains($0.id) }
                            SheetAction(all ? .taskAlt : .queue, p.name, enabled: !all, detail: "\(p.trackIds.count)") {
                                closeThen(router) { app.addToPlaylist(p.id, tracks) }
                            }
                        }
                    }
                }
            }
            Spacer().frame(height: 10)
        }
    }
}

/// Picks library tracks to add to a playlist.
struct AddTracksSheet: View {
    let playlistId: Int64
    let maxHeight: CGFloat
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @State var picked: [String] = []
    @State var query = ""

    var body: some View {
        let existing = Set(library.playlist(playlistId)?.trackIds ?? [])
        let q = query.trimmed().lowercased()
        let candidates = app.visibleTracks(library.tracks).filter { !existing.contains($0.id) }
            .filter { q.isEmpty || $0.title.lowercased().contains(q) || $0.channelName.lowercased().contains(q) }
        VStack(spacing: 0) {
            SectionHeader(title: "Add tracks", count: picked.count)
            SlateField(placeholder: "Filter", text: $query, sym: .search).padding(.horizontal, 16).padding(.bottom, 8)
            if candidates.isEmpty {
                Text(existing.isEmpty ? "Your library is empty." : "Everything is already here.")
                    .style(.small).foregroundColor(theme.colors.textSecondary).padding(24)
            } else {
                ScrollView(showsIndicators: false) {
                    LazyVStack(spacing: 0) {
                        ForEach(candidates) { t in
                            let on = picked.contains(t.id)
                            TrackRow(track: t, selectionMode: true, selected: on, showDownload: false, onTap: {
                                Haptics.tick()
                                if on { picked.removeAll { $0 == t.id } } else { picked.append(t.id) }
                            })
                        }
                    }
                }
                .frame(maxHeight: max(200, maxHeight - 200))
            }
            HStack(spacing: 10) {
                PillButton("Cancel", style: .secondary) { router.dismissSheet() }.expanded()
                PillButton(picked.isEmpty ? "Add" : "Add \(picked.count)", enabled: !picked.isEmpty) {
                    let ts = picked.compactMap { library.track($0) }
                    closeThen(router) { app.addToPlaylist(playlistId, ts) }
                }
                .frame(maxWidth: .infinity)
            }
            .padding(.horizontal, 16).padding(.vertical, 10)
        }
    }
}

struct ChannelActionsSheet: View {
    let channel: SavedChannel
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        let ch = library.channel(channel.id) ?? channel
        VStack(spacing: 0) {
            SectionHeader(title: ch.name)
            SheetGroup {
                SheetAction(.person, "Open channel") {
                    closeThen(router) { router.push(.channel(ch.id, ChannelItem(id: ch.id, name: ch.name, avatarUrl: ch.avatarUrl))) }
                }
                SheetAction(ch.autoDownload ? .close : .add, ch.autoDownload ? "Stop auto-adding uploads" : "Auto-add new uploads") {
                    closeThen(router) { app.setAutoDownload(ch.id, !ch.autoDownload) }
                }
                SheetAction(.share, "Share channel") {
                    closeThen(router) { app.shareLink(ch.name, "https://www.youtube.com/channel/\(ch.id)") }
                }
            }
            SheetGroup {
                SheetAction(.trash, "Remove channel", danger: true) {
                    closeThen(router) {
                        library.removeChannel(ch.id)
                        router.show("Removed \u{201C}\(ch.name)\u{201D}")
                    }
                }
            }
            Spacer().frame(height: 10)
        }
    }
}

struct PlaylistActionsSheet: View {
    let playlist: Playlist
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        let p = library.playlist(playlist.id) ?? playlist
        VStack(spacing: 0) {
            SectionHeader(title: p.name)
            SheetGroup {
                if library.tracks(in: p).contains(where: { $0.asVideo.publicURL != nil }) {
                    SheetAction(.share, "Share playlist") { closeThen(router) { app.sharePlaylist(p.name, library.tracks(in: p)) } }
                }
                SheetAction(.rename, "Rename") {
                    router.present(.name(title: "Rename playlist", initial: p.name, placeholder: "Name", confirm: "Rename") { library.renamePlaylist(p.id, $0) })
                }
            }
            SheetGroup {
                SheetAction(.trash, "Delete playlist", danger: true) {
                    router.present(.confirm(title: "Delete \u{201C}\(p.name)\u{201D}?", message: "The tracks stay in your library.", confirm: "Delete", danger: true) {
                        library.deletePlaylist(p.id)
                        if router.stack(router.tab).last == .playlist(p.id) { router.pop() }
                    })
                }
            }
            Spacer().frame(height: 10)
        }
    }
}

struct SortSheet: View {
    @AppStorage("library.sort") var sort: SortOrder = .recentlyAdded
    @EnvironmentObject var router: Router

    var body: some View {
        VStack(spacing: 0) {
            SectionHeader(title: "Sort by")
            SheetGroup {
                ForEach(SortOrder.allCases, id: \.self) { o in
                    SheetAction(o == sort ? .check : sym(o), o.label, detail: o == sort ? "\u{25CF}" : nil) {
                        sort = o
                        router.dismissSheet()
                    }
                }
            }
            Spacer().frame(height: 10)
        }
    }

    private func sym(_ o: SortOrder) -> Sym {
        switch o {
        case .recentlyAdded: return .add
        case .recentlyPlayed: return .history
        case .title: return .sortAlpha
        case .channel: return .person
        case .duration: return .timer
        case .mostPlayed: return .sparkle
        }
    }
}

// MARK: - Modal

struct ModalHost: View {
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme

    var body: some View {
        ZStack {
            if router.modal != nil {
                scrim.ignoresSafeArea().onTapGesture { router.dismissModal() }.transition(.opacity)
            }
            if let m = router.modal {
                ModalCard(kind: m)
                    .id(m.id)
                    .transition(.scale(scale: 0.92).combined(with: .opacity))
            }
        }
    }
}

private struct ModalCard: View {
    let kind: ModalKind
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var text = ""
    @State var error: String?
    @FocusState private var focused: Bool

    var body: some View {
        let c = theme.colors
        VStack(alignment: .leading, spacing: 0) {
            Text(title).style(.title).foregroundColor(c.text)
            content.padding(.top, 12)
            HStack(spacing: 10) { buttons }.padding(.top, 20)
        }
        .padding(.horizontal, 22).padding(.top, 22).padding(.bottom, 16)
        .frame(maxWidth: 400)
        .background(RoundedRectangle(cornerRadius: 28, style: .continuous).fill(c.surface))
        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(c.hairlineStrong, lineWidth: 1))
        .padding(24)
        .onAppear {
            switch kind {
            case .name(_, let initial, _, _, _): text = initial; focusSoon()
            case .text(_, let initial, _, _, _, _, _): text = initial; focusSoon()
            default: break
            }
        }
    }

    private func focusSoon() { DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { focused = true } }

    private var title: String {
        switch kind {
        case .confirm(let t, _, _, _, _), .name(let t, _, _, _, _), .text(let t, _, _, _, _, _, _): return t
        case .details: return "Details"
        }
    }

    @ViewBuilder private var content: some View {
        let c = theme.colors
        switch kind {
        case .confirm(_, let message, _, _, _):
            Text(message).style(.body).foregroundColor(c.textSecondary).lineSpacing(4).fixedSize(horizontal: false, vertical: true)
        case .name(_, _, let placeholder, _, _):
            field(placeholder)
        case .text(_, _, let placeholder, let hint, _, _, _):
            VStack(alignment: .leading, spacing: 8) {
                field(placeholder)
                Text(error ?? hint).style(.small).foregroundColor(error == nil ? c.textTertiary : c.danger).fixedSize(horizontal: false, vertical: true)
            }
        case .details(let t):
            VStack(alignment: .leading, spacing: 10) {
                Text(t.title).style(.bodyStrong).foregroundColor(c.text).fixedSize(horizontal: false, vertical: true)
                // Figures and ids in mono; names and words in the text face.
                ForEach(detailRows(t), id: \.0) { row in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text(row.0).style(.small).foregroundColor(c.textTertiary).lineLimit(1).frame(width: 78, alignment: .leading)
                        Text(row.1).style(row.2 ? .mono : .small).foregroundColor(c.text).frame(maxWidth: .infinity, alignment: .leading)
                            .textSelection(.enabled)
                    }
                }
            }
        }
    }

    private func field(_ placeholder: String) -> some View {
        let c = theme.colors
        return ZStack(alignment: .leading) {
            if text.isEmpty { Text(placeholder).style(.body).foregroundColor(c.textTertiary) }
            TextField("", text: $text)
                .font(TypeStyle.body.font)
                .foregroundColor(c.text)
                .accentColor(c.accent)
                .focused($focused)
                .submitLabel(.done)
                .onSubmit { confirm() }
                .disableAutocorrection(true)
        }
        .padding(.horizontal, 16)
        .frame(height: 50)
        .background(RoundedRectangle(cornerRadius: Radius.m, style: .continuous).fill(c.raised))
        .overlay(RoundedRectangle(cornerRadius: Radius.m, style: .continuous).strokeBorder(focused ? c.accent : c.hairlineStrong, lineWidth: 1))
    }

    @ViewBuilder private var buttons: some View {
        switch kind {
        case .details:
            PillButton("Close", style: .secondary) { router.dismissModal() }.expanded()
        case .confirm(_, _, let label, let danger, _):
            PillButton("Cancel", style: .secondary) { router.dismissModal() }.expanded()
            PillButton(label, style: danger ? .danger : .primary) { confirm() }.expanded()
        case .name(_, _, _, let label, _), .text(_, _, _, _, let label, _, _):
            PillButton("Cancel", style: .secondary) { router.dismissModal() }.expanded()
            PillButton(label, enabled: !text.trimmed().isEmpty) { confirm() }.expanded()
        }
    }

    private func confirm() {
        switch kind {
        case .confirm(_, _, _, _, let action):
            router.dismissModal(); action()
        case .name(_, _, _, _, let action):
            let t = text.trimmed()
            guard !t.isEmpty else { return }
            router.dismissModal(); action(t)
        case .text(_, _, _, _, _, let validate, let action):
            let t = text.trimmed()
            if let e = validate(t) { error = e; return }
            router.dismissModal(); action(t)
        case .details:
            router.dismissModal()
        }
    }

    /// Label, value, and whether the value is a figure (shown in mono).
    private func detailRows(_ t: Track) -> [(String, String, Bool)] {
        var rows: [(String, String, Bool)] = [("Channel", t.channelName, false), ("Length", Fmt.duration(t.durationSec), true),
                                              ("Status", Fmt.downloadStatus(t), false)]
        if t.fileSizeBytes > 0 { rows.append(("Size", Fmt.bytes(t.fileSizeBytes), true)) }
        if let s = t.sourceUsed { rows.append(("Source", s, false)) }
        if let m = t.mimeType { rows.append(("Format", m, true)) }
        if t.addedAt > 0 {
            let f = DateFormatter(); f.dateStyle = .medium
            rows.append(("Added", f.string(from: Date(timeIntervalSince1970: Double(t.addedAt) / 1000)), false))
        }
        rows.append(("Plays", "\(t.playCount)", true))
        rows.append(("Track ID", t.id, true))
        return rows
    }
}

// MARK: - Toast

struct ToastHost: View {
    var bottomInset: CGFloat
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State var drag: CGSize = .zero

    var body: some View {
        VStack {
            Spacer()
            if let t = router.toast {
                toast(t)
                    .id(t.id)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .padding(.bottom, bottomInset)
    }

    private func toast(_ t: Toast) -> some View {
        let c = theme.colors
        return HStack(spacing: 10) {
            Text(t.message).style(.body).foregroundColor(c.text).lineLimit(3).padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let label = t.actionLabel {
                Button {
                    Haptics.tap()
                    t.action?()
                    withAnimation(.easeOut(duration: 0.2)) { router.toast = nil }
                } label: {
                    Text(label).style(.button).foregroundColor(c.accent).padding(.horizontal, 14).frame(minHeight: 40).contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(.leading, 20).padding(.trailing, t.actionLabel != nil ? 8 : 20)
        .frame(minHeight: 52)
        .background(RoundedRectangle(cornerRadius: 26, style: .continuous).fill(c.high))
        .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous).strokeBorder(c.hairlineStrong, lineWidth: 1))
        .frame(maxWidth: 520)
        .padding(.horizontal, 16)
        .offset(x: drag.width, y: max(0, drag.height))
        .opacity(1 - min(0.9, Double(abs(drag.width)) / 240 + Double(max(0, drag.height)) / 112))
        .gesture(
            DragGesture()
                .onChanged { drag = $0.translation }
                .onEnded { v in
                    if abs(v.translation.width) > 96 || v.translation.height > 28 || abs(v.predictedEndTranslation.width) > 240 {
                        withAnimation(.easeOut(duration: 0.2)) { router.toast = nil }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { drag = .zero }
                    } else {
                        withAnimation(Motion.snappy) { drag = .zero }
                    }
                }
        )
    }
}
