import SwiftUI
import UIKit

@MainActor
final class SearchModel: ObservableObject {
    enum Mode { case idle, suggesting, results }

    @Published var query = "" { didSet { if query != oldValue { queryChanged() } } }
    @Published private(set) var submitted: String?
    @Published private(set) var filter: SearchFilter = .all
    @Published private(set) var suggestions: [String] = []
    @Published private(set) var items: [SearchItem] = []
    @Published private(set) var loading = false
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var offline = false
    @Published private(set) var moreError: String?
    @Published private(set) var focused = false
    private var next: PageToken?
    private var suggestTask: Task<Void, Never>?
    private var searchTask: Task<Void, Never>?
    weak var app: AppModel?

    var mode: Mode {
        if focused && !query.isEmpty && query != submitted { return .suggesting }
        if submitted != nil { return .results }
        return query.isEmpty ? .idle : .suggesting
    }
    var hasMore: Bool { next != nil }

    func setFocused(_ f: Bool) { if focused != f { focused = f } }

    private func queryChanged() {
        suggestTask?.cancel()
        let text = query.trimmed()
        if text.isEmpty || MusicLinks.find(text) != nil || YouTubeLinks.parse(text) != nil {
            suggestions = []
            return
        }
        suggestTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 220_000_000)
            guard !Task.isCancelled, let self = self, let app = self.app else { return }
            let s = await app.search.suggestions(text)
            guard !Task.isCancelled else { return }
            var seen = Set<String>()
            self.suggestions = Array(s.filter { seen.insert($0).inserted }.prefix(10))
        }
    }

    /// Runs a search, or opens the text if it is a link.
    func submit(_ text: String) {
        let t = text.trimmed()
        guard !t.isEmpty, let app = app else { return }
        focused = false
        if app.openLink(t) { return }
        query = t
        submitted = t
        app.library.addRecentSearch(t)
        load()
    }

    func select(_ f: SearchFilter) {
        guard f != filter else { return }
        filter = f
        if submitted != nil { load() }
    }

    func load() {
        guard let q = submitted, let app = app else { return }
        searchTask?.cancel()
        items = []
        next = nil
        error = nil
        moreError = nil
        loading = true
        let f = filter
        searchTask = Task { [weak self] in
            do {
                let page = try await app.search.search(q, filter: f, page: nil)
                guard !Task.isCancelled, let self = self else { return }
                self.items = page.items
                self.next = page.next
                self.loading = false
            } catch {
                guard !Task.isCancelled, let self = self else { return }
                self.offline = ErrorText.isNetwork(error) || (error as? AllSourcesFailed)?.isNetworkOnly == true
                self.error = self.offline ? "Check your connection and try again." : ErrorText.describe(error)
                self.loading = false
            }
        }
    }

    func loadMore() {
        guard let q = submitted, let token = next, !loadingMore, let app = app else { return }
        loadingMore = true
        moreError = nil
        let f = filter
        Task { [weak self] in
            do {
                let page = try await app.search.search(q, filter: f, page: token)
                guard let self = self, self.submitted == q, self.filter == f else { return }
                var seen = Set(self.items.map(\.id))
                self.items += page.items.filter { seen.insert($0.id).inserted }
                self.next = page.items.isEmpty ? nil : page.next
                self.loadingMore = false
            } catch {
                self?.moreError = ErrorText.short(error)
                self?.loadingMore = false
            }
        }
    }

    func reset() {
        searchTask?.cancel()
        query = ""
        submitted = nil
        items = []
        error = nil
        loading = false
    }
}

struct SearchScreen: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @StateObject var model = SearchModel()
    @FocusState var fieldFocused: Bool

    var body: some View {
        let c = theme.colors
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                SlateField(placeholder: "Search or paste a link", text: $model.query, sym: .search, onSubmit: { model.submit(model.query) }, focus: $fieldFocused)
                if model.submitted != nil || !model.query.isEmpty || fieldFocused {
                    Button {
                        fieldFocused = false
                        model.reset()
                    } label: { Text("Cancel").style(.button).foregroundColor(c.accent).frame(minHeight: 44) }
                    .buttonStyle(PressStyle())
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
            .padding(.horizontal, 16).padding(.top, 12)
            .animation(Motion.snappy, value: fieldFocused)
            HStack(spacing: 8) {
                Chip(label: "All", selected: model.filter == .all) { model.select(.all) }
                Chip(label: "Videos", selected: model.filter == .videos) { model.select(.videos) }
                Chip(label: "Channels", selected: model.filter == .channels) { model.select(.channels) }
                Spacer()
            }
            .padding(.horizontal, 16).padding(.vertical, 6)
            Hairline()
            ZStack {
                switch model.mode {
                case .idle: recents
                case .suggesting: suggestions
                case .results: results
                }
            }
            .frame(maxHeight: .infinity)
        }
        .onAppear { model.app = app }
        .onChange(of: fieldFocused) { model.setFocused($0) }
        .onChange(of: router.searchFocusRequest) { _ in fieldFocused = true }
    }

    // MARK: idle

    private var recents: some View {
        let c = theme.colors
        return ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: 0) {
                if library.recentSearches.isEmpty {
                    EmptyState(title: "Find something to hear",
                               message: "Search YouTube channels and videos, or paste a YouTube, Spotify, SoundCloud or Pandora link. Tap the plus to keep the audio on this device.",
                               seed: "search")
                        .padding(.top, 48)
                } else {
                    SectionHeader(title: "Recent", action: "Clear") { library.clearRecentSearches() }.padding(.top, 6)
                    ForEach(library.recentSearches, id: \.self) { text in
                        HStack(spacing: 14) {
                            Glyph(.history, size: 20, color: c.textTertiary)
                            Text(text).style(.body).foregroundColor(c.text).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                            CircleButton(.northWest, "Edit this search", tint: c.textTertiary, iconSize: 17) {
                                model.query = text + " "
                                fieldFocused = true
                            }
                        }
                        .padding(.leading, 20).padding(.trailing, 8)
                        .frame(minHeight: 52)
                        .onTapAndHold({ model.submit(text) }, hold: {
                            library.removeRecentSearch(text)
                            router.show("Removed from recent searches")
                        })
                    }
                }
                Spacer().frame(height: dockInset)
            }
        }
        .simultaneousGesture(DragGesture().onChanged { _ in fieldFocused = false })
    }

    // MARK: suggestions

    private var suggestions: some View {
        let c = theme.colors
        return ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: 0) {
                ForEach(model.suggestions, id: \.self) { text in
                    HStack(spacing: 14) {
                        Glyph(.search, size: 20, color: c.textTertiary)
                        Text(text).style(.body).foregroundColor(c.text).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                        CircleButton(.northWest, "Fill in \(text)", tint: c.textTertiary, iconSize: 17) { model.query = text + " " }
                    }
                    .padding(.leading, 20).padding(.trailing, 8)
                    .frame(minHeight: 52)
                    .onTapAndHold({ model.submit(text) }, hold: nil)
                }
                Spacer().frame(height: dockInset + 300)
            }
        }
        .simultaneousGesture(DragGesture().onChanged { _ in fieldFocused = false })
    }

    // MARK: results

    private var results: some View {
        ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: 0) {
                if model.loading {
                    SkeletonRows(count: 8)
                } else if let e = model.error {
                    ErrorState(message: e, offline: model.offline) { model.load() }.padding(.top, 32)
                } else if model.items.isEmpty {
                    EmptyState(title: "No matches", message: "Nothing came back for \u{201C}\(model.submitted ?? "")\u{201D}. Try fewer words or another filter.", seed: "nomatch")
                        .padding(.top, 32)
                } else {
                    ForEach(model.items) { item in
                        Group {
                            switch item {
                            case .video(let v):
                                VideoRow(video: v, saved: app.isSaved(v.id), onTap: { app.play([v]) },
                                         onHold: { router.present(.videoActions(v)) }, onAdd: { app.add(v) })
                            case .channel(let ch):
                                ChannelResult(channel: ch)
                            }
                        }
                        .onAppear { if item.id == model.items.last?.id { model.loadMore() } }
                    }
                    if model.loadingMore { SkeletonRows(count: 2) }
                    else if let m = model.moreError {
                        HStack {
                            Text(m).style(.small).foregroundColor(theme.colors.textSecondary)
                            Spacer()
                            PillButton("Retry", style: .ghost, compact: true) { model.loadMore() }
                        }
                        .padding(.horizontal, 20).padding(.vertical, 10)
                    } else if !model.hasMore {
                        Text("End of results").style(.small).foregroundColor(theme.colors.textTertiary)
                            .frame(maxWidth: .infinity).padding(24)
                    }
                }
                Spacer().frame(height: dockInset)
            }
        }
        .simultaneousGesture(DragGesture().onChanged { _ in fieldFocused = false })
    }
}

private struct ChannelResult: View {
    let channel: ChannelItem
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore

    var body: some View {
        let saved = library.channel(channel.id) != nil
        var parts: [String] = []
        if channel.subscriberCount >= 0 { parts.append("\(Fmt.count(channel.subscriberCount)) subscribers") }
        if channel.videoCount >= 0 { parts.append("\(Fmt.count(channel.videoCount)) videos") }
        let subtitle = parts.isEmpty ? "Channel" : parts.joined(separator: " \u{00B7} ")
        return ChannelRow(name: channel.name, avatarUrl: channel.avatarUrl, subtitle: subtitle, onTap: { router.push(.channel(channel.id, channel)) }) {
            SaveChannelPill(saved: saved) {
                if saved { router.push(.channel(channel.id, channel)) } else { app.saveChannel(channel); router.show("Channel saved") }
            }
            .padding(.trailing, 6)
        }
    }
}

/// Save sits as a quiet tonal pill; once saved it drops back to a check and a word in the accent, with no fill,
/// so a row of results never shouts.
private struct SaveChannelPill: View {
    let saved: Bool
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        let tint = saved ? c.accent : c.text
        Button {
            Haptics.tick()
            action()
        } label: {
            HStack(spacing: 6) {
                Glyph(saved ? .check : .add, size: 16, color: tint)
                Text(saved ? "Saved" : "Save").style(.button).foregroundColor(tint).lineLimit(1)
            }
            .padding(.leading, 12).padding(.trailing, 14)
            .frame(height: 34)
            .background(Capsule().fill(saved ? Color.clear : searchTonal(c)))
            .frame(minHeight: 44)
            .contentShape(Rectangle())
            .animation(Motion.snappy, value: saved)
        }
        .buttonStyle(PressStyle(scale: 0.94))
        .accessibilityLabel(saved ? "Saved. Open channel" : "Save channel")
    }
}

/// The fill of tonal controls (Android 1.9's `tonal`): one step up from the surface, leaning a little toward the accent.
private func searchTonal(_ c: SlateColors) -> Color {
    let t = c.isDark ? 0.07 : 0.05
    let a = c.highRGB, b = c.accentRGB
    func mix(_ shift: UInt32) -> Double {
        let x = Double((a >> shift) & 0xFF) / 255, y = Double((b >> shift) & 0xFF) / 255
        return x + (y - x) * t
    }
    return Color(.sRGB, red: mix(16), green: mix(8), blue: mix(0), opacity: 1)
}

/// Quiet placeholder rows while results load.
struct SkeletonRows: View {
    let count: Int
    var video = true
    @EnvironmentObject var theme: Theme
    @State var dim = false

    var body: some View {
        let c = theme.colors
        VStack(spacing: 0) {
            ForEach(0..<count, id: \.self) { i in
                HStack(spacing: 14) {
                    RoundedRectangle(cornerRadius: Radius.s, style: .continuous).fill(c.raised).frame(width: video ? 120 : 52, height: video ? 68 : 52)
                    VStack(alignment: .leading, spacing: 8) {
                        Capsule().fill(c.raised).frame(height: 12).frame(maxWidth: .infinity)
                        Capsule().fill(c.raised).frame(width: 120, height: 10)
                    }
                    .padding(.trailing, 40)
                }
                .padding(.horizontal, 20).padding(.vertical, 10)
                .opacity(dim ? 0.45 : 1)
                .animation(theme.richMotion ? .easeInOut(duration: 0.9).repeatForever().delay(Double(i) * 0.08) : nil, value: dim)
            }
        }
        .onAppear { dim = true }
        .accessibilityLabel("Loading")
    }
}
