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
