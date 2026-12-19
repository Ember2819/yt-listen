import SwiftUI
import WidgetKit

private struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> WidgetState { WidgetState() }
    func getSnapshot(in context: Context, completion: @escaping (WidgetState) -> Void) { completion(.read()) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<WidgetState>) -> Void) {
        completion(Timeline(entries: [.read()], policy: .never))
    }
}

private struct PlayerView: View {
    var state: WidgetState
    @Environment(\.widgetFamily) var family
    private func control(_ command: String, _ icon: String) -> some View {
        Link(destination: URL(string: "listen://player/" + command)!) {
            Image(systemName: icon).frame(width: 40, height: 36)
        }
    }
    private var content: some View {
        HStack(spacing: 14) {
            if family != .systemSmall {
                Group {
                    if let data = state.artwork, let image = UIImage(data: data) {
                        Image(uiImage: image).resizable().scaledToFill()
                    } else { Image(systemName: "music.note").font(.largeTitle) }
                }.frame(width: 98, height: 98).background(Color.gray.opacity(0.15)).cornerRadius(14)
            }
            VStack(alignment: .leading, spacing: 5) {
                Text(state.title).font(.headline).lineLimit(2)
                Text(state.artist).font(.caption).foregroundColor(.secondary).lineLimit(1)
                if family != .systemSmall {
                    HStack(spacing: 0) {
                        control("previous", "backward.fill")
                        control("toggle", state.playing ? "pause.fill" : "play.fill")
                        control("next", "forward.fill")
                    }
                } else { Image(systemName: state.playing ? "pause.fill" : "play.fill") }
            }
        }.widgetURL(URL(string: family == .systemSmall ? "listen://player/toggle" : "listen://player/open"))
    }
    var body: some View {
        if #available(iOS 17, *) {
            content.containerBackground(for: .widget) { Color(uiColor: .systemBackground) }
        } else { content.padding(12) }
    }
}

@main
struct ListenWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ListenPlayer", provider: Provider()) { PlayerView(state: $0) }
            .configurationDisplayName("Listen")
            .description("See the current track and control playback.")
            .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}
