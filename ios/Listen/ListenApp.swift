import SwiftUI
import UIKit

@main
struct ListenApp: App {
    @StateObject private var model: AppModel
    @StateObject private var theme = Theme()

    init() {
        let demo = ProcessInfo.processInfo.arguments.contains("-demo")
        _model = StateObject(wrappedValue: AppModel(demo: demo))
        // Lists (the queue) draw their own backgrounds.
        UITableView.appearance().backgroundColor = .clear
        UITableViewCell.appearance().backgroundColor = .clear
        UICollectionView.appearance().backgroundColor = .clear
        UIScrollView.appearance().keyboardDismissMode = .interactive
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .background(BassFeedback(player: model.player))
                .environmentObject(model)
                .environmentObject(model.router)
                .environmentObject(model.library)
                .environmentObject(model.player)
                .environmentObject(model.settings)
                .environmentObject(model.server)
                .environmentObject(model.downloads)
                .environmentObject(model.updates)
                .environmentObject(theme)
                .tint(theme.colors.accent)
                .onAppear { DemoData.applyLaunchArguments(model) }
        }
    }
}

private struct BassFeedback: View {
    @ObservedObject var player: PlayerEngine
    @AppStorage("bassHaptics") private var enabled = false
    @Environment(\.scenePhase) private var phase
    @State private var feedback = UIImpactFeedbackGenerator(style: .rigid)

    var body: some View {
        Color.clear.task(id: enabled && player.isPlaying && phase == .active) {
            guard enabled && player.isPlaying && phase == .active else { return }
            player.spectrum.setHaptics(true)
            defer { player.spectrum.setHaptics(false) }
            while !Task.isCancelled {
                let frame = player.spectrum.snapshot()
                if frame.beatAge < 0.05 {
                    feedback.impactOccurred(intensity: CGFloat(min(1, frame.level + 0.35)))
                    try? await Task.sleep(nanoseconds: 100_000_000)
                }
                try? await Task.sleep(nanoseconds: 40_000_000)
            }
        }
    }
}
