import Foundation
import WidgetKit

struct WidgetState: TimelineEntry, Codable {
    var date = Date()
    var title = "Listen"
    var artist = "Open your library"
    var playing = false
    var artwork: Data?

    static var file: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.dev.ytlisten")?.appendingPathComponent("player.json")
    }

    static func read() -> Self {
        guard let file = file, let data = try? Data(contentsOf: file),
              let state = try? JSONDecoder().decode(Self.self, from: data) else { return Self() }
        return state
    }

    func publish() {
        guard let file = Self.file, let data = try? JSONEncoder().encode(self),
              (try? data.write(to: file, options: .atomic)) != nil else { return }
        WidgetCenter.shared.reloadTimelines(ofKind: "ListenPlayer")
    }
}
