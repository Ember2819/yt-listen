import SwiftUI
import Combine

/// The Navidrome tab: sign-in when signed out; otherwise mixes, albums, artists, playlists and search, with album,
/// artist, playlist and mix pages pushed inside the tab.
struct NavidromeScreen: View {
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var theme: Theme
    @State private var now = NavidromeNowPlaying()

    var body: some View {
        Group {
            if server.connected {
                NavidromeLibraryHost(browser: server.browser, now: now)
            } else {
                NavidromeSignIn()
            }
        }
        // The player publishes position ticks; only the current song and play state matter here.
        .onReceive(app.player.objectWillChange.receive(on: RunLoop.main)) { _ in
            let n = NavidromeNowPlaying(id: app.player.current?.id, playing: app.player.isPlaying)
            if n != now { now = n }
        }
        .onAppear { now = NavidromeNowPlaying(id: app.player.current?.id, playing: app.player.isPlaying) }
    }
}

private struct NavidromeSignIn: View {
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset

    var body: some View {
        ScrollView(.vertical, showsIndicators: false) {
            VStack(alignment: .leading, spacing: 0) {
                LargeTitle(title: "Navidrome")
                EmptyState(title: "Connect your server",
                           message: "Stream your own music or download it for offline listening. Listen keeps your sign-in on this device.",
                           seed: "server")
                    .padding(.top, 8)
                NavidromeConnectForm()
                    .padding(16)
                    .card(radius: Radius.xl)
                    .padding(.horizontal, 16).padding(.top, 24)
                Spacer().frame(height: dockInset)
            }
        }
    }
}

/// The tab's first page with the pushed pages over it. Pages stay alive while open, so going back is instant.
private struct NavidromeLibraryHost: View {
    @ObservedObject var browser: NavidromeBrowser
    let now: NavidromeNowPlaying
    @EnvironmentObject var theme: Theme
    @State private var dragX: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            ZStack {
                NavidromeLibrary(browser: browser, now: now)
                    .opacity(browser.path.isEmpty ? 1 : 0)
                    .allowsHitTesting(browser.path.isEmpty)
                    .accessibilityHidden(!browser.path.isEmpty)
                ForEach(Array(browser.path.enumerated()), id: \.element.key) { i, route in
                    let top = i == browser.path.count - 1
                    NavidromeItemScreen(route: route, browser: browser, now: now)
                        .background(ZStack { theme.colors.bg.ignoresSafeArea(); WallpaperBackground() })
                        .opacity(top || (i == browser.path.count - 2 && dragX > 0) ? 1 : 0)
                        .offset(x: top ? dragX : 0)
                        .allowsHitTesting(top)
                        .accessibilityHidden(!top)
                        .overlay(alignment: .leading) { if top { edgeSwipe(width: geo.size.width) } }
                        .transition(.move(edge: .trailing))
                        .zIndex(Double(i + 1))
                }
            }
        }
        .onAppear { browser.appear() }
    }

    /// Swipe from the left edge to go back.
    private func edgeSwipe(width: CGFloat) -> some View {
        Color.clear
            .frame(width: 22)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 6, coordinateSpace: .global)
                    .onChanged { v in dragX = max(0, v.translation.width) }
                    .onEnded { v in
                        if v.translation.width > width * 0.3 || v.predictedEndTranslation.width > width * 0.6 {
                            withAnimation(.easeOut(duration: 0.2)) { dragX = width }
                            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
                                var t = Transaction(); t.disablesAnimations = true
                                withTransaction(t) { browser.back(); dragX = 0 }
                            }
                        } else {
                            withAnimation(Motion.snappy) { dragX = 0 }
                        }
                    }
            )
    }
}

// MARK: - Library

private struct NavidromeLibrary: View {
    @ObservedObject var browser: NavidromeBrowser
    let now: NavidromeNowPlaying
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @FocusState private var searchFocused: Bool

    var body: some View {
        let query = Binding(get: { browser.query }, set: { browser.setQuery($0) })
        ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: 0) {
                // The title with the server's name under it in sentence case (LargeTitle's overline is set in capitals).
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Navidrome").style(.display).foregroundColor(theme.colors.text).lineLimit(1).minimumScaleFactor(0.7)
                            .accessibilityAddTraits(.isHeader)
                        if let name = server.server?.name, !name.isEmpty {
                            Text(name).style(.small).foregroundColor(theme.colors.textSecondary).lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    HStack(spacing: 4) {
                        CircleButton(.refresh, "Reload", tint: theme.colors.textSecondary) { browser.refresh() }
                        CircleButton(.shuffle, "Shuffle songs from the server", style: .tonal, enabled: !browser.shuffling) {
                            browser.shuffleAll(play: { app.play($0) }, message: { router.show($0) })
                        }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 28)
                .padding(.bottom, 12)
                SlateField(placeholder: "Search your server", text: query, sym: .search, onSubmit: { searchFocused = false }, focus: $searchFocused)
                    .padding(.horizontal, 16).padding(.bottom, 10)
                if browser.searching {
                    searchResults
                } else {
                    SegmentedTabs(items: NavidromeSection.allCases.map { ($0, $0.label) },
                                  selection: Binding(get: { browser.section }, set: { browser.select($0) }), height: 40)
                        .padding(.horizontal, 16).padding(.bottom, 6)
                    switch browser.section {
                    case .mixes: mixes
                    case .albums: albums
                    case .artists: artists
                    case .playlists: playlists
                    }
                }
                Spacer().frame(height: dockInset)
            }
        }
    }

    @ViewBuilder private func loaded<T, Content: View>(_ load: NavidromeLoad<T>, video: Bool = false, retry: @escaping () -> Void,
                                                         @ViewBuilder _ content: (T) -> Content) -> some View {
        switch load {
        case .loading: SkeletonRows(count: 6, video: video).padding(.top, 8)
        case .failed(let m): EmptyState(title: "Couldn't reach the server", message: m, seed: "error", action: "Try again", onAction: retry).padding(.top, 24)
        case .ready(let v): content(v)
        }
    }

    private var mixes: some View {
        Group {
            SectionHeader(title: "Made for you").padding(.top, 8)
            let all = NavidromeMix.allCases
            ForEach(Array(stride(from: 0, to: all.count, by: 2)), id: \.self) { i in
                HStack(spacing: 12) {
                    ForEach(all[i..<min(i + 2, all.count)], id: \.self) { m in
                        NavidromeMixTile(mix: m) { browser.open(.mix(m)) }.frame(maxWidth: .infinity)
                    }
                }
                .padding(.horizontal, 16).padding(.vertical, 6)
            }
            SectionHeader(title: browser.sort.label, action: "Albums") { browser.select(.albums) }.padding(.top, 10)
            loaded(browser.albums, retry: browser.loadAlbums) { list in
                if list.isEmpty {
                    EmptyState(title: "No albums yet", message: "New albums will appear here.", seed: "disc").padding(.top, 16)
                } else {
                    NavidromeAlbumGrid(albums: Array(list.prefix(4))) { a in browser.open(.album(id: a.id, name: a.name)) }
                }
            }
        }
    }

    private var albums: some View {
        Group {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(NavidromeAlbumSort.allCases, id: \.self) { s in
                        Chip(label: s.label, selected: browser.sort == s) { browser.select(s) }
                    }
                }
                .padding(.horizontal, 16).padding(.vertical, 8)
            }
            loaded(browser.albums, retry: browser.loadAlbums) { list in
                if list.isEmpty {
                    EmptyState(title: "No albums here", message: "Albums show up once the server has scanned some music.", seed: "disc").padding(.top, 16)
                } else {
                    NavidromeAlbumGrid(albums: list, onLast: { browser.loadMoreAlbums(onError: { router.show($0) }) }) { a in
                        browser.open(.album(id: a.id, name: a.name))
                    }
                    if !browser.albumsEnded {
                        LoadingIndicator(size: 28).frame(maxWidth: .infinity).padding(16)
                    }
                }
            }
        }
    }

    private var artists: some View {
        loaded(browser.artists, retry: browser.loadArtists) { list in
            if list.isEmpty {
                EmptyState(title: "No artists here", message: "Artists show up once the server has scanned some music.", seed: "disc").padding(.top, 16)
            }
            ForEach(list) { a in
                ChannelRow(name: a.name, avatarUrl: a.coverUrl, subtitle: plural(a.albumCount, "album")) { browser.open(.artist(id: a.id, name: a.name)) }
            }
        }
    }

    private var playlists: some View {
        loaded(browser.playlists, retry: browser.loadPlaylists) { list in
            if list.isEmpty {
                EmptyState(title: "No playlists yet", message: "Save a mix to listen to it here and on your other devices.", seed: "stack",
                           action: "Browse mixes") { browser.select(.mixes) }.padding(.top, 16)
            }
            ForEach(list) { p in
                NavidromePlaylistRow(playlist: p) { browser.open(.playlist(id: p.id, name: p.name)) }
            }
        }
    }

    private var searchResults: some View {
        loaded(browser.results, retry: browser.retrySearch) { r in
            if r.isEmpty {
                EmptyState(title: "Nothing found", message: "No songs, albums or artists on the server match that.", seed: "search").padding(.top, 24)
            }
            if !r.artists.isEmpty {
                SectionHeader(title: "Artists")
                ForEach(r.artists) { a in
                    ChannelRow(name: a.name, avatarUrl: a.coverUrl, subtitle: plural(a.albumCount, "album")) { browser.open(.artist(id: a.id, name: a.name)) }
                }
            }
            if !r.albums.isEmpty {
                SectionHeader(title: "Albums")
                NavidromeAlbumGrid(albums: r.albums) { a in browser.open(.album(id: a.id, name: a.name)) }
            }
            if !r.songs.isEmpty {
                SectionHeader(title: "Songs")
                ForEach(Array(r.songs.enumerated()), id: \.element.id) { i, s in
                    NavidromeSongRow(song: s, isCurrent: now.id == s.id, isPlaying: now.playing,
                                     onTap: { searchFocused = false; app.play(r.songs, start: i) },
                                     onMore: { router.present(.videoActions(s)) })
                }
            }
        }
    }
}

// MARK: - Album, artist, playlist and mix pages

private struct NavidromeItemScreen: View {
    let route: NavidromeRoute
    @ObservedObject var browser: NavidromeBrowser
    let now: NavidromeNowPlaying
    @EnvironmentObject var server: NavidromeStore
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset
    @StateObject private var model = NavidromeItemModel()
    @State private var offset: CGFloat = 0

    private var mix: NavidromeMix? { if case .mix(let m) = route { return m } else { return nil } }

    private var previewTitle: String {
        switch route {
        case .album(_, let n), .artist(_, let n), .playlist(_, let n): return n ?? ""
        case .mix(let m): return m.title
        }
    }

    var body: some View {
        let c = theme.colors
        ZStack(alignment: .top) {
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: 0) {
                    OffsetReader(space: "nd-item")
                    Spacer().frame(height: 56)
                    switch model.state {
                    case .loading:
                        SkeletonRows(count: 8, video: false)
                    case .failed(let m):
                        EmptyState(title: "Couldn't reach the server", message: m, seed: "error", action: "Try again") { reload() }.padding(.top, 24)
                    case .ready(let col):
                        header(col)
                        if !col.albums.isEmpty {
                            SectionHeader(title: "Albums", count: col.albums.count).padding(.top, 10)
                            NavidromeAlbumGrid(albums: col.albums, showArtist: false) { a in browser.open(.album(id: a.id, name: a.name)) }
                        }
                        SectionHeader(title: "Songs").padding(.top, 10)
                        if col.songs.isEmpty {
                            EmptyState(title: "No songs", message: mix?.empty ?? "There's nothing to play here yet.", seed: "stack").padding(.top, 16)
                        }
                        let numbered: Bool = { if case .album = route { return true } else { return false } }()
                        ForEach(Array(col.songs.enumerated()), id: \.offset) { i, s in
                            NavidromeSongRow(song: s, number: numbered ? i + 1 : nil, isCurrent: now.id == s.id, isPlaying: now.playing,
                                             onTap: { app.play(col.songs, start: i) },
                                             onMore: { router.present(.videoActions(s)) })
                        }
                    }
                    Spacer().frame(height: dockInset)
                }
            }
            .coordinateSpace(name: "nd-item")
            .onPreferenceChange(ScrollOffsetKey.self) { offset = $0 }
            topBar(c)
        }
        .onAppear { model.loadOnce(route, server: server.server, client: server.client) }
    }

    @MainActor private func reload() { model.load(route, server: server.server, client: server.client) }

    private func topBar(_ c: SlateColors) -> some View {
        let showTitle = offset > 250
        return HStack(spacing: 8) {
            CircleButton(.back, "Back", style: .tonal) { browser.back() }
            Text(mix != nil ? "Made for you" : (model.state.value?.name ?? previewTitle)).style(.bodyStrong).foregroundColor(c.text).lineLimit(1)
                .opacity(mix != nil || showTitle ? 1 : 0)
                .frame(maxWidth: .infinity, alignment: .leading)
                .animation(.easeOut(duration: 0.18), value: showTitle)
            if mix != nil {
                CircleButton(.refresh, "Make another mix", enabled: !model.saving && !model.state.isLoading) { reload() }
            }
        }
        .padding(.horizontal, 12)
        .frame(height: 56)
        .background(c.bg.opacity(showTitle ? 1 : 0).ignoresSafeArea(edges: .top))
    }

    @ViewBuilder private func header(_ col: NavidromeCollection) -> some View {
        let c = theme.colors
        let songs = col.songs
        let length = songs.reduce(Int64(0)) { $0 + max(0, $1.durationSec) }
        // Stacked like a library playlist: a big cover, the name at display size, then plain sentence-case lines.
        VStack(alignment: .leading, spacing: 0) {
            Group {
                if let m = mix {
                    NavidromeMixArt(mix: m)
                } else if case .artist = route {
                    Color.clear.overlay(RemoteImage(url: col.coverUrl, pixels: 552)).clipShape(Circle())
                } else {
                    Artwork(url: col.coverUrl, radius: Radius.l, pixels: 552)
                }
            }
            .frame(width: 184, height: 184)
            Text(col.name).style(.display).foregroundColor(c.text).lineLimit(3).lineSpacing(TypeStyle.display.lineSpacing)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .padding(.top, 20)
            if !col.subtitle.isEmpty {
                Text(col.subtitle).style(.small).foregroundColor(c.textSecondary).lineLimit(2).padding(.top, 4)
            }
            Text(plural(songs.count, "song") + (length > 0 ? " \u{00B7} " + Fmt.total(length) : ""))
                .style(.small).foregroundColor(c.textSecondary).lineLimit(1)
                .padding(.top, col.subtitle.isEmpty ? 4 : 0)
            if !songs.isEmpty {
                HStack(spacing: 8) {
                    PillButton("Play", sym: .play) { app.play(songs) }.expanded()
                    if let m = mix {
                        let saved = model.savedName != nil
                        PillButton(saved ? "Saved" : "Save", sym: saved ? .check : .playlistAdd, style: .secondary,
                                   loading: model.saving, enabled: !saved) { save(m) }.expanded()
                    } else {
                        PillButton("Shuffle", sym: .shuffle, style: .secondary) {
                            app.play(songs.map(app.transientTrack), shuffle: true)
                        }.expanded()
                    }
                }
                .padding(.top, 20)
            }
        }
        .padding(.horizontal, 20).padding(.top, 4).padding(.bottom, 4)
    }

    @MainActor private func save(_ m: NavidromeMix) {
        router.present(.name(title: "Save to Navidrome", initial: m.title, placeholder: "Playlist name", confirm: "Save") { name in
            model.save(name, client: server.client) { router.show($0) }
        })
    }
}
