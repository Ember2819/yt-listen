import SwiftUI

/// The Navidrome group in Settings: connect (inline, no sheet), browse, or sign out.
struct NavidromeSettings: View {
    /// Opens the Navidrome tab. When nil the browse row isn't shown.
    var onBrowse: (() -> Void)? = nil
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State private var expanded = false

    var body: some View {
        SettingsGroup(title: "Navidrome") {
            if server.connected, let s = server.server {
                if let browse = onBrowse {
                    ValueRow(title: "Browse \(s.name)", detail: "Signed in as \(s.user). Songs stream from the server.", trailing: "\u{203A}", action: browse)
                } else {
                    ValueRow(title: s.name, detail: "Signed in as \(s.user). Songs stream from the server.")
                }
                ValueRow(title: "Disconnect", detail: "Signs out of the server. Songs you added to your library stay.") { confirmDisconnect(s) }
            } else {
                ValueRow(title: "Connect a server",
                         detail: "Stream or download songs from a Navidrome or Subsonic server.",
                         trailing: expanded ? "\u{2212}" : "\u{203A}") {
                    withAnimation(Motion.snappy) { expanded.toggle() }
                }
                if expanded {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Listen keeps your sign-in on this device. Use HTTPS outside a trusted local network.")
                            .style(.small).foregroundColor(theme.colors.textTertiary).fixedSize(horizontal: false, vertical: true)
                            .padding(.horizontal, 6)
                        NavidromeConnectForm { _ in withAnimation(Motion.snappy) { expanded = false } }
                    }
                    .padding(.horizontal, 14).padding(.bottom, 12)
                    .transition(.opacity.combined(with: .move(edge: .top)))
                }
            }
        }
    }

    @MainActor private func confirmDisconnect(_ s: NavidromeServer) {
        router.present(.confirm(title: "Disconnect from \(s.name)?",
                                message: "Downloads stay playable. Sign back in to stream other server songs.",
                                confirm: "Disconnect", danger: true) {
            Task { await server.disconnect(); router.show("Disconnected") }
        })
    }
}
