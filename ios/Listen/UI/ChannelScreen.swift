import SwiftUI
import UIKit

@MainActor
final class ChannelModel: ObservableObject {
    @Published private(set) var details: ChannelDetails?
    @Published private(set) var videos: [VideoItem] = []
    @Published private(set) var loading = false
    @Published private(set) var error: String?
    @Published private(set) var offline = false
    @Published private(set) var loadingMore = false
    @Published private(set) var moreError: String?
    private var next: PageToken?
    private var loaded = false
    var hasMore: Bool { next != nil }

    func load(_ id: String, app: AppModel) {
        if app.isDemo {
            if let d = DemoData.channel(id) { details = d; videos = d.videos.items }
            return
        }
        loading = true
        error = nil
        Task {
            do {
                let d = try await app.search.channel(id)
                details = d
                videos = d.videos.items
                next = d.videos.next
            } catch {
                offline = ErrorText.isNetwork(error) || (error as? AllSourcesFailed)?.isNetworkOnly == true
                self.error = offline ? "Check your connection and try again." : ErrorText.describe(error)
            }
            loading = false
        }
    }

    func loadOnce(_ id: String, app: AppModel) {
        guard !loaded else { return }
        loaded = true
        load(id, app: app)
    }

    func loadMore(app: AppModel) {
        guard let d = details, let token = next, !loadingMore else { return }
        loadingMore = true
        moreError = nil
        Task {
            do {
                let page = try await app.search.channelVideos(d.channel.id, page: token)
                var seen = Set(videos.map(\.id))
                videos += page.items.filter { seen.insert($0.id).inserted }
                next = page.items.isEmpty ? nil : page.next
            } catch {
                moreError = ErrorText.short(error)
            }
            loadingMore = false
        }
    }
}

struct ChannelScreen: View {
    let channelId: String
    let preview: ChannelItem?
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @StateObject var model = ChannelModel()
    @State var offset: CGFloat = 0
    @State var expanded = false
    @State var selecting = false
    @State var selection: [String] = []

    var body: some View {
        let c = theme.colors
        let ch = model.details?.channel ?? preview
        ZStack(alignment: .top) {
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: 0) {
                    OffsetReader(space: "channel")
                    header(ch)
                    if model.details == nil {
                        if model.loading || model.error == nil {
                            SkeletonRows(count: 6)
                        } else if let e = model.error {
                            ErrorState(message: e, offline: model.offline) { model.load(channelId, app: app) }.padding(.top, 24)
                        }
                    } else {
                        videosHeader
                        if model.videos.isEmpty {
                            EmptyState(title: "No videos", message: "This channel hasn't published anything we can play.", seed: "wave").padding(.top, 24)
                        }
                        ForEach(model.videos) { v in
                            VideoRow(video: v, showChannel: false, saved: app.isSaved(v.id), selectionMode: selecting, selected: selection.contains(v.id),
                                     onTap: {
                                         if selecting { toggle(v.id) } else { app.play([withChannel(v)]) }
                                     },
                                     onHold: { if !selecting { router.present(.videoActions(withChannel(v))) } },
                                     onAdd: { app.add(withChannel(v)) })
                                .onAppear { if v.id == model.videos.last?.id { model.loadMore(app: app) } }
                        }
                        if model.loadingMore { SkeletonRows(count: 2) }
                        else if let m = model.moreError {
                            HStack {
                                Text(m).style(.small).foregroundColor(c.textSecondary)
                                Spacer()
                                PillButton("Retry", style: .ghost, compact: true) { model.loadMore(app: app) }
                            }
                            .padding(.horizontal, 20).padding(.vertical, 10)
                        }
                    }
                    Spacer().frame(height: dockInset + (selecting ? 70 : 0))
                }
            }
            .coordinateSpace(name: "channel")
            .onPreferenceChange(ScrollOffsetKey.self) { offset = $0 }
            TopBar(title: ch?.name ?? "", showTitle: offset > 260)
            if selecting {
                VStack {
                    Spacer()
                    HStack(spacing: 8) {
                        PillButton(selection.count == model.videos.count ? "None" : "All", style: .secondary) {
                            selection = selection.count == model.videos.count ? [] : model.videos.map(\.id)
                        }
                        .frame(maxWidth: .infinity)
                        PillButton("Add \(selection.count)", sym: .add, enabled: !selection.isEmpty) {
                            app.add(model.videos.filter { selection.contains($0.id) }.map(withChannel))
                            selecting = false
                            selection = []
                        }
                        .frame(maxWidth: .infinity)
                    }
                    .padding(8)
                    .background(Capsule().fill(c.raised))
                    .overlay(Capsule().strokeBorder(c.hairlineStrong, lineWidth: 1))
                    .padding(.horizontal, 16)
                    .padding(.bottom, dockInset - 12)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(Motion.snappy, value: selecting)
        .onAppear { model.loadOnce(channelId, app: app) }
    }

    private func toggle(_ id: String) {
        Haptics.tick()
        if let i = selection.firstIndex(of: id) { selection.remove(at: i) } else { selection.append(id) }
    }

    /// Channel listings leave the channel out of each video; fill it in before saving.
    private func withChannel(_ v: VideoItem) -> VideoItem {
        var v = v
        if v.channelName.isEmpty { v.channelName = model.details?.channel.name ?? preview?.name ?? "" }
        if v.channelId == nil { v.channelId = channelId }
        return v
    }

    @ViewBuilder
    private func header(_ ch: ChannelItem?) -> some View {
        let c = theme.colors
        let saved = library.channel(channelId)
        let banner = model.details?.bannerUrl
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottom) {
                if let b = banner {
                    Color.clear.overlay(RemoteImage(url: b, trackId: nil, pixels: 900, crop: false))
                        .clipped()
                } else {
                    c.surface
                }
                DitherFade(color: c.bgRGB, solidEdge: .bottom, cell: 3).frame(height: 64)
            }
            .frame(height: 150)
            .clipped()
            ZStack {
                StarShape(.cookie12).fill(c.bg).frame(width: 100, height: 100)
                StarShape(.cookie12).stroke(c.hairlineStrong, lineWidth: 1.5).frame(width: 96, height: 96)
                Color.clear.overlay(RemoteImage(url: ch?.avatarUrl, trackId: nil, pixels: 240, crop: false))
                    .frame(width: 86, height: 86)
                    .clipShape(StarShape(.cookie12))
            }
            .padding(.leading, 14)
            .padding(.top, -50)
            Text(ch?.name ?? " ").style(.display).foregroundColor(c.text).lineLimit(2).minimumScaleFactor(0.6)
                .padding(.horizontal, 20).padding(.top, 14)
            let counts = [ch.flatMap { $0.subscriberCount >= 0 ? "\(Fmt.count($0.subscriberCount)) subscribers" : nil },
                          ch.flatMap { $0.videoCount >= 0 ? "\(Fmt.count($0.videoCount)) videos" : nil }].compactMap { $0 }
            if !counts.isEmpty { Overline(counts.joined(separator: "  \u{00B7}  ")).padding(.horizontal, 20).padding(.top, 6) }
            if let d = ch?.description?.trimmed(), !d.isEmpty {
                Text(d).style(.body).foregroundColor(c.textSecondary).lineLimit(expanded ? nil : 3).lineSpacing(4)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 20).padding(.top, 12)
                    .onTapGesture { withAnimation(Motion.gentle) { expanded.toggle() } }
            }
            if let ch = ch {
                HStack(spacing: 12) {
                    PillButton(saved == nil ? "Save channel" : "Saved", sym: saved == nil ? .add : .check, style: .secondary) {
                        if saved == nil { app.saveChannel(ch); router.show("Channel saved") }
                        else {
                            router.present(.confirm(title: "Remove \u{201C}\(ch.name)\u{201D}?", message: "Its tracks stay in your library.", confirm: "Remove", danger: true) {
                                library.removeChannel(ch.id)
                            })
                        }
                    }
                    .frame(maxWidth: .infinity)
                    CircleButton(.share, "Share channel", style: .outline) { app.shareLink(ch.name, ch.url) }
                }
                .padding(.horizontal, 20).padding(.top, 18)
                if let s = saved {
                    HStack(spacing: 16) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Auto-add new uploads").style(.bodyStrong).foregroundColor(c.text)
                            Text("New videos are downloaded when you refresh.").style(.small).foregroundColor(c.textTertiary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        SlateToggle(isOn: Binding(get: { library.channel(channelId)?.autoDownload ?? false }, set: { app.setAutoDownload(channelId, $0) }))
                    }
                    .padding(.horizontal, 16).padding(.vertical, 12)
                    .card(radius: Radius.xl)
                    .padding(.horizontal, 16).padding(.top, 10)
                    .id(s.id)
                }
            }
        }
        .padding(.bottom, 14)
    }

    private var videosHeader: some View {
        let c = theme.colors
        return HStack(spacing: 0) {
            SectionHeader(title: "Videos", note: model.videos.isEmpty ? nil : "\(model.videos.count)\(model.hasMore ? "+" : "")")
            if !model.videos.isEmpty {
                CircleButton(.checklist, selecting ? "Stop selecting" : "Select videos", active: selecting, tint: selecting ? nil : c.textSecondary) {
                    selecting.toggle()
                    selection = []
                }
                PillButton("Add all", sym: .add, style: .secondary, compact: true) {
                    router.present(.confirm(title: "Add \(plural(model.videos.count, "video"))?",
                                            message: "Every video listed so far from \(model.details?.channel.name ?? "this channel") will be added and its audio downloaded.",
                                            confirm: "Add all", danger: false) { app.add(model.videos.map(withChannel)) })
                }
                .padding(.leading, 4).padding(.trailing, 14)
            }
        }
    }
}
