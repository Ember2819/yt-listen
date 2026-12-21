import SwiftUI
import UIKit

// MARK: - Sign-in

/// A field styled like SlateField, with the keyboard and autofill a sign-in needs.
struct NavidromeField: View {
    let placeholder: String
    @Binding var text: String
    /// An SF Symbol name, drawn like Glyph.
    var icon: String
    var secure = false
    var keyboard: UIKeyboardType = .default
    var content: UITextContentType? = nil
    var submit: SubmitLabel = .next
    var onSubmit: () -> Void = {}
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 10) {
            Image(systemName: icon).font(.system(size: 16, weight: .semibold)).foregroundColor(c.textTertiary)
                .frame(width: 20, height: 20).accessibilityHidden(true)
            ZStack(alignment: .leading) {
                if text.isEmpty { Text(placeholder).style(.body).foregroundColor(c.textTertiary).lineLimit(1) }
                field
                    .font(TypeStyle.body.font)
                    .foregroundColor(c.text)
                    .accentColor(c.accent)
                    .disableAutocorrection(true)
                    .textInputAutocapitalization(.never)
                    .keyboardType(keyboard)
                    .textContentType(content)
                    .submitLabel(submit)
                    .onSubmit(onSubmit)
            }
            .accessibilityLabel(placeholder)
        }
        .padding(.horizontal, 16)
        .frame(height: 50)
        .background(Capsule().fill(c.raised))
        .overlay(Capsule().strokeBorder(c.hairlineStrong, lineWidth: 1))
    }

    @ViewBuilder private var field: some View {
        if secure { SecureField("", text: $text) } else { TextField("", text: $text) }
    }
}

/// Address, username and password. The form clears the password after connecting.
struct NavidromeConnectForm: View {
    var onConnected: (NavidromeServer) -> Void = { _ in }
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @State private var url = ""
    @State private var user = ""
    @State private var password = ""
    @State private var working = false
    @State private var error: String?

    private var ready: Bool { !url.trimmed().isEmpty && !user.trimmed().isEmpty && !password.isEmpty && !working }

    var body: some View {
        let c = theme.colors
        VStack(alignment: .leading, spacing: 10) {
            NavidromeField(placeholder: "Server address, e.g. music.example.com", text: $url, icon: "server.rack", keyboard: .URL, content: .URL)
            NavidromeField(placeholder: "Username", text: $user, icon: "person", content: .username)
            NavidromeField(placeholder: "Password", text: $password, icon: "key", secure: true, content: .password, submit: .go, onSubmit: connect)
            if let e = error {
                Text(e).style(.small).foregroundColor(c.danger).fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 6)
                    .transition(.opacity)
            }
            if Subsonic.normalizeUrl(url)?.hasPrefix("http://") == true {
                Text("HTTP sends your sign-in and music unencrypted. Use HTTPS whenever possible.")
                    .style(.small).foregroundColor(c.textTertiary).fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 6)
            }
            PillButton(working ? "Connecting" : "Connect", loading: working, enabled: ready, action: connect).expanded()
                .padding(.top, 4)
        }
        .animation(Motion.snappy, value: error)
        .onChange(of: url) { _ in error = nil }
        .onChange(of: user) { _ in error = nil }
        .onChange(of: password) { _ in error = nil }
    }

    @MainActor private func connect() {
        guard ready else { return }
        working = true
        error = nil
        let (u, n, p) = (url, user, password)
        Task {
            do {
                let s = try await server.connect(url: u, user: n, password: p)
                password = ""
                UINotificationFeedbackGenerator().notificationOccurred(.success)
                router.show("Connected to \(s.name)")
                onConnected(s)
            } catch {
                Haptics.heavy()
                self.error = NavidromeError.describe(error)
            }
            working = false
        }
    }
}

// MARK: - Rows and tiles

/// A song on the server: square art, title, artist and length.
struct NavidromeSongRow: View {
    let song: VideoItem
    var number: Int? = nil
    var isCurrent = false
    var isPlaying = false
    let onTap: () -> Void
    var onMore: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        HStack(spacing: 0) {
            ZStack {
                Artwork(url: song.thumbnailUrl, radius: Radius.xs, pixels: 144)
                if isCurrent {
                    RoundedRectangle(cornerRadius: Radius.xs, style: .continuous).fill(c.bg.opacity(0.66))
                    Equalizer(playing: isPlaying, color: c.accent, size: 18)
                }
            }
            .frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 3) {
                Text(song.title).style(.bodyStrong).foregroundColor(isCurrent ? c.accent : c.text).lineLimit(1)
                HStack(spacing: 8) {
                    if let n = number { Text("\(n)").style(.monoSmall).foregroundColor(c.textTertiary) }
                    Text(song.channelName).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                    if song.durationSec > 0 { Text(Fmt.duration(song.durationSec)).style(.monoSmall).foregroundColor(c.textTertiary).layoutPriority(1) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 14)
            if let more = onMore {
                CircleButton(.more, "More options for \(song.title)", size: .s, tint: c.textTertiary, action: more).padding(.leading, 6)
            }
        }
        .padding(.leading, 20).padding(.trailing, 8).padding(.vertical, 8)
        .onTapAndHold(onTap, hold: onMore)
    }
}

/// An album as a square cover over its name and artist (or year).
struct NavidromeAlbumTile: View {
    let album: NavidromeAlbum
    var showArtist = true
    let onTap: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button(action: onTap) {
            VStack(alignment: .leading, spacing: 0) {
                Color.clear.aspectRatio(1, contentMode: .fit)
                    .overlay(Artwork(url: album.coverUrl, radius: Radius.l, pixels: 400))
                    .overlay(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).strokeBorder(c.hairline, lineWidth: 1))
                Text(album.name).style(.bodyStrong).foregroundColor(c.text).lineLimit(1).padding(.top, 8)
                let detail = showArtist ? album.artist : (album.year.map(String.init) ?? plural(album.songCount, "song"))
                if !detail.isEmpty { Text(detail).style(.small).foregroundColor(c.textSecondary).lineLimit(1).padding(.top, 2) }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle(scale: 0.97))
        .accessibilityLabel(album.artist.isEmpty ? album.name : "\(album.name), \(album.artist)")
    }
}

/// Albums two to a row; lazy, so long lists stay cheap.
struct NavidromeAlbumGrid: View {
    let albums: [NavidromeAlbum]
    var showArtist = true
    var onLast: (() -> Void)? = nil
    let onOpen: (NavidromeAlbum) -> Void

    var body: some View {
        let rows = stride(from: 0, to: albums.count, by: 2).map { Array(albums[$0..<min($0 + 2, albums.count)]) }
        ForEach(rows, id: \.first!.id) { row in
            HStack(alignment: .top, spacing: 14) {
                ForEach(row) { a in NavidromeAlbumTile(album: a, showArtist: showArtist) { onOpen(a) } }
                if row.count == 1 { Color.clear.frame(maxWidth: .infinity) }
            }
            .padding(.horizontal, 16).padding(.vertical, 6)
            .onAppear { if row.last?.id == albums.last?.id { onLast?() } }
        }
    }
}

/// A playlist row: art, name, song count and length.
struct NavidromePlaylistRow: View {
    let playlist: NavidromePlaylist
    let onTap: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button(action: onTap) {
            HStack(spacing: 14) {
                Artwork(url: playlist.coverUrl, radius: Radius.s, pixels: 156).frame(width: 52, height: 52)
                VStack(alignment: .leading, spacing: 3) {
                    Text(playlist.name).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                    let length = playlist.durationSec > 0 ? " \u{00B7} " + Fmt.total(playlist.durationSec) : ""
                    Text(plural(playlist.songCount, "song") + length).style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 20).padding(.vertical, 9)
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
    }
}

/// A mix's mark: a dithered disc behind its shape. The dither is rendered once and cached.
struct NavidromeMixArt: View {
    let mix: NavidromeMix
    @EnvironmentObject var theme: Theme

    var spec: StarSpec {
        switch mix {
        case .random: return .clover4
        case .onRepeat: return .cookie9
        case .fresh: return .sunny
        case .starred: return .flower
        }
    }

    var body: some View {
        let c = theme.colors
        GeometryReader { g in
            let side = min(g.size.width, g.size.height)
            ZStack {
                RoundedRectangle(cornerRadius: Radius.l, style: .continuous).fill(c.high)
                DitherDisc(color: c.hairlineStrongRGB, cell: 3).frame(width: side * 0.9, height: side * 0.9)
                StarShape(spec).fill(c.accent).frame(width: side * 0.42, height: side * 0.42)
            }
            .frame(width: g.size.width, height: g.size.height)
        }
        .clipShape(RoundedRectangle(cornerRadius: Radius.l, style: .continuous))
        .accessibilityHidden(true)
    }
}

struct NavidromeMixTile: View {
    let mix: NavidromeMix
    let onTap: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let c = theme.colors
        Button(action: onTap) {
            VStack(alignment: .leading, spacing: 0) {
                NavidromeMixArt(mix: mix).aspectRatio(1.35, contentMode: .fit)
                Text(mix.title).style(.bodyStrong).foregroundColor(c.text).lineLimit(1).padding(.top, 10)
                Text(mix.description).style(.small).foregroundColor(c.textTertiary).lineLimit(1).padding(.top, 1)
            }
            .padding(10)
            .card(radius: Radius.xl)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle(scale: 0.97))
        .accessibilityLabel("\(mix.title), \(mix.description)")
    }
}

/// Follows the player's current song without redrawing on every position tick.
struct NavidromeNowPlaying: Equatable {
    var id: String?
    var playing = false
}
