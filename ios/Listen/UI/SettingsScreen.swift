import UniformTypeIdentifiers
import SwiftUI
import UIKit

struct SettingsScreen: View {
    @AppStorage("bassHaptics") private var bassHaptics = false
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var router: Router
    @EnvironmentObject var settings: SettingsStore
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var updates: UpdateManager
    @EnvironmentObject var theme: Theme
    @Environment(\.dockInset) var dockInset

    private func set(_ change: (inout AppSettings) -> Void) { settings.update(change) }

    private func toggle(_ key: WritableKeyPath<AppSettings, Bool>) -> Binding<Bool> {
        Binding(get: { settings.value[keyPath: key] }, set: { v in settings.update { $0[keyPath: key] = v } })
    }

    var body: some View {
        let s = settings.value
        let downloaded = library.tracks.filter { $0.downloadState == .done }
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    LargeTitle(title: "Settings").id("top")

                    SettingsGroup(title: "Appearance") {
                        VStack(alignment: .leading, spacing: 2) {
                            RowTitle("Theme")
                            RowDetail(themeDetail(s.themeMode))
                            SegmentedTabs(items: [(ThemeMode.system, "System"), (.light, "Light"), (.dark, "Dark"), (.black, "Black")],
                                          selection: Binding(get: { settings.value.themeMode }, set: { m in set { $0.themeMode = m } }))
                                .padding(.top, 12)
                        }
                        .padding(.horizontal, 20).padding(.vertical, 10)
                        PalettePicker(selected: s.palette, mode: s.themeMode) { p in set { $0.palette = p } }
                        WallpaperSetting(style: s.wallpaperStyle, blur: s.wallpaperBlur) { st in set { $0.wallpaperStyle = st } } onBlur: { b in
                            set { $0.wallpaperBlur = b }
                        }
                        ToggleRow(title: "Audio visualizer", detail: visualizerDetail, isOn: toggle(\.visualizerEnabled))
                        ToggleRow(title: "Dither accents",
                                  detail: s.ditherAccents && s.ditherIntensity == 0 ? "Raise Dither intensity below to see the effects."
                                      : "Add pixel shading to Now playing, progress bars and scrolling edges.",
                                  isOn: toggle(\.ditherAccents))
                        DitherSetting(saved: s.ditherIntensity) { v in set { $0.ditherIntensity = v } }
                        ToggleRow(title: "Light effects", detail: "Calmer motion and fewer animations, to save battery. On by default on older iPhones.",
                                  isOn: toggle(\.lightEffects))
                    }

                    SettingsGroup(title: "Downloads") {
                        ToggleRow(title: "Download on Wi-Fi only", detail: "Waits for an unmetered network.", isOn: toggle(\.downloadOnWifiOnly))
                        VStack(alignment: .leading, spacing: 2) {
                            RowTitle("Audio quality")
                            RowDetail(qualityDetail(s.audioQuality))
                            SegmentedTabs(items: [(AudioQuality.best, "Best"), (.balanced, "Balanced"), (.dataSaver, "Data saver")],
                                          selection: Binding(get: { settings.value.audioQuality }, set: { q in set { $0.audioQuality = q } }))
                                .padding(.top, 12)
                        }
                        .padding(.horizontal, 20).padding(.vertical, 10)
                    }

                    SettingsGroup(title: "Listening") {
                        ValueRow(title: "Listening stats", detail: "Minutes listened, streaks and your top tracks.", trailing: "\u{203A}") { router.push(.stats) }
                    }

                    SettingsGroup(title: "Playback") {
                        ToggleRow(title: "Haptic bass", detail: "Feel bass beats while Listen is open on a supported iPhone.", isOn: $bassHaptics)
                        ToggleRow(title: "Skip silence", detail: "Jumps over quiet gaps.", isOn: toggle(\.skipSilence))
                        ToggleRow(title: "Normalize volume", detail: "Evens out loud and quiet tracks.", isOn: toggle(\.normalizeVolume))
                        ToggleRow(title: "Loop playlists", detail: "Starts again from the first track when the queue ends.", isOn: toggle(\.loopQueue))
                    }

                    SettingsGroup(title: "Sources") {
                        ValueRow(title: "Piped instance", detail: s.pipedInstance ?? "Chosen automatically") { editPiped() }
                    }

                    NavidromeSettings(onBrowse: { router.select(.server) })

                    // Group keeps the builder under ten children.
                    Group {
                        BackupSettings()
                        SettingsGroup(title: "Storage") {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(Fmt.bytes(library.storageBytes)).font(Fonts.mono(36, 400)).tracking(-1.4).foregroundColor(theme.colors.text)
                                        .lineLimit(1).minimumScaleFactor(0.6)
                                    Overline(plural(downloaded.count, "downloaded track"))
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                PillButton("Clear downloads", style: .danger, enabled: !downloaded.isEmpty) {
                                    router.present(.confirm(title: "Clear all downloads?",
                                                            message: "This deletes the audio for \(plural(downloaded.count, "downloaded track")). They stay in your library and stream until you download them again.",
                                                            confirm: "Clear", danger: true) { app.clearAllDownloads() })
                                }
                            }
                            .padding(.horizontal, 20).padding(.vertical, 10)
                        }

                        SettingsGroup(title: "Updates") {
                            ValueRow(title: "Current version", detail: "The version installed on this device.", trailing: updates.currentVersion)
                            ValueRow(title: "GitHub repository", detail: s.updateRepo.flatMap(Releases.parseRepo) ?? "\(UpdateManager.defaultRepo) (default)") { editRepo() }
                            UpdateStatusCard()
                            ToggleRow(title: "Check automatically", detail: "Looks for a new release once a day.", isOn: toggle(\.autoCheckUpdates))
                            ToggleRow(title: "Include pre-releases", detail: "Offers beta and release-candidate builds too.", isOn: toggle(\.includePrereleases))
                        }

                        SettingsGroup(title: "About") {
                            ValueRow(title: "Listen", detail: "YouTube, SoundCloud and your own music server.", trailing: updates.currentVersion)
                            ValueRow(title: "Typefaces", detail: "Geist and Geist Mono, SIL Open Font License 1.1") {
                                router.present(.confirm(title: "Typefaces",
                                                        message: "Geist and Geist Mono are \u{00A9} Vercel, licensed under the SIL Open Font License, Version 1.1. The fonts may be used, studied, modified and redistributed freely, as long as they are not sold by themselves.",
                                                        confirm: "OK", danger: false) {})
                            }
                        }

                    }
                    Spacer().frame(height: dockInset)
                }
            }
            .onChange(of: router.reselect[.settings]) { _ in withAnimation(Motion.gentle) { proxy.scrollTo("top", anchor: .top) } }
        }
    }

    private var visualizerDetail: String {
        if theme.reduceMotion { return "Paused while Reduce Motion is on." }
        if theme.lowPower { return "Paused in Low Power Mode." }
        return "Show the live audio spectrum in Now playing."
    }

    private func qualityDetail(_ q: AudioQuality) -> String {
        switch q {
        case .best: return "The highest quality on offer. Largest files."
        case .balanced: return "Good sound at a moderate size."
        case .dataSaver: return "Smallest files, for tight storage or data."
        }
    }

    private func themeDetail(_ m: ThemeMode) -> String {
        switch m {
        case .system: return "Follows the system's light or dark setting."
        case .light: return "Always light."
        case .dark: return "Always dark."
        case .black: return "Dark on true black, easy on OLED screens."
        }
    }

    private func editPiped() {
        router.present(.text(title: "Piped instance", initial: settings.value.pipedInstance ?? "", placeholder: "https://", hint: "Leave empty to choose automatically.",
                             confirm: "Save", validate: { t in
                                 t.isEmpty || (t.hasPrefix("https://") && t.count > 11 && !t.contains(" ")) ? nil : "Enter a full https:// address."
                             }) { t in settings.update { $0.pipedInstance = t.isEmpty ? nil : t.trimTrailing("/") } })
    }

    private func editRepo() {
        router.present(.text(title: "Update repository", initial: settings.value.updateRepo ?? "", placeholder: "owner/repo",
                             hint: "A public GitHub repo or link whose releases carry an .ipa. Leave empty for the default.",
                             confirm: "Save", validate: { t in
                                 t.isEmpty || Releases.parseRepo(t) != nil ? nil : "Enter owner/repo or a github.com link."
                             }) { t in
            settings.update { $0.updateRepo = t.isEmpty ? nil : Releases.parseRepo(t) }
            updates.dismiss()
        })
    }
}

// MARK: - Rows

struct SettingsGroup<Content: View>: View {
    let title: String
    @ViewBuilder var content: () -> Content
    @EnvironmentObject var theme: Theme

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader(title: title).padding(.top, 14)
            VStack(alignment: .leading, spacing: 0) { content() }
                .padding(.vertical, 6)
                .frame(maxWidth: .infinity, alignment: .leading)
                .card(radius: Radius.xl)
                .padding(.horizontal, 16)
                .padding(.top, 4)
        }
    }
}

private struct RowTitle: View {
    let text: String
    @EnvironmentObject var theme: Theme
    init(_ t: String) { text = t }
    var body: some View { Text(text).style(.bodyStrong).foregroundColor(theme.colors.text) }
}

private struct RowDetail: View {
    let text: String
    @EnvironmentObject var theme: Theme
    init(_ t: String) { text = t }
    var body: some View { Text(text).style(.small).foregroundColor(theme.colors.textTertiary).fixedSize(horizontal: false, vertical: true) }
}

struct ToggleRow: View {
    let title: String
    let detail: String
    @Binding var isOn: Bool
    @EnvironmentObject var theme: Theme

    var body: some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 2) {
                RowTitle(title)
                RowDetail(detail)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            SlateToggle(isOn: $isOn)
        }
        .padding(.leading, 18).padding(.trailing, 10).padding(.vertical, 10)
        .frame(minHeight: 64)
        .contentShape(Rectangle())
        .onTapGesture { Haptics.toggle(); isOn.toggle() }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityValue(isOn ? "On" : "Off")
    }
}

struct ValueRow: View {
    let title: String
    let detail: String
    var trailing: String? = nil
    var action: (() -> Void)? = nil
    @EnvironmentObject var theme: Theme

    var body: some View {
        let inner = HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 2) {
                RowTitle(title)
                Text(detail).style(.small).foregroundColor(theme.colors.textTertiary).lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let t = trailing { Text(t).style(.mono).foregroundColor(theme.colors.textSecondary) }
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
        .frame(minHeight: 64)
        .contentShape(Rectangle())
        if let a = action {
            Button { Haptics.tick(); a() } label: { inner }.buttonStyle(RowPressStyle())
        } else {
            inner
        }
    }
}

private struct PalettePicker: View {
    let selected: ColorPalette
    let mode: ThemeMode
    let onSelect: (ColorPalette) -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        let all = ColorPalette.allCases
        VStack(alignment: .leading, spacing: 0) {
            RowTitle("Palette")
            RowDetail("Colors for the whole app, in light and dark.")
            VStack(spacing: 8) {
                ForEach(0..<((all.count + 2) / 3), id: \.self) { r in
                    HStack(spacing: 8) {
                        ForEach(0..<3, id: \.self) { col in
                            let i = r * 3 + col
                            if i < all.count {
                                let p = all[i]
                                let base = Palettes.variant(p, dark: theme.colors.isDark)
                                PaletteTile(label: p.label, swatch: mode == .black ? base.blackened() : base, active: p == selected) {
                                    Haptics.tick()
                                    onSelect(p)
                                }
                            } else {
                                Color.clear.frame(maxWidth: .infinity)
                            }
                        }
                    }
                }
            }
            .padding(.top, 10)
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
    }
}

private struct PaletteTile: View {
    let label: String
    let swatch: SlateColors
    let active: Bool
    let action: () -> Void
    @EnvironmentObject var theme: Theme

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 10) {
                // Overlapping swatches; the tick sits in an overlay so three tiles fit a 320pt-wide phone.
                HStack(spacing: -6) {
                    ForEach(Array([swatch.bg, swatch.high, swatch.accent].enumerated()), id: \.offset) { _, col in
                        Circle().fill(col).overlay(Circle().strokeBorder(swatch.hairlineStrong, lineWidth: 1))
                            .frame(width: 20, height: 20)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .overlay(alignment: .trailing) {
                    StarShape(.sunny, spin: active ? 0 : -120)
                        .fill(swatch.accent)
                        .frame(width: 18, height: 18)
                        .scaleEffect(active ? 1 : 0.01)
                        .opacity(active ? 1 : 0)
                        .animation(Motion.springy, value: active)
                }
                Text(label).style(.button).foregroundColor(swatch.text).lineLimit(1).minimumScaleFactor(0.8)
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).fill(swatch.surface))
            .overlay(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).strokeBorder(active ? theme.colors.accent : theme.colors.hairline, lineWidth: active ? 1.5 : 1))
        }
        .buttonStyle(PressStyle(scale: 0.95))
        .accessibilityLabel("\(label) palette")
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

private struct WallpaperSetting: View {
    let style: WallpaperStyle
    let blur: Double
    let onSelect: (WallpaperStyle) -> Void
    let onBlur: (Double) -> Void
    @EnvironmentObject var router: Router
    @EnvironmentObject var theme: Theme
    @ObservedObject var wallpaper = WallpaperStore.shared
    @State var picking = false

    var body: some View {
        let c = theme.colors
        let active = wallpaper.effective(style)
        let all = WallpaperStyle.allCases
        VStack(alignment: .leading, spacing: 0) {
            RowTitle("Wallpaper")
            RowDetail("A picture behind every screen, softened by the theme.")
            VStack(spacing: 8) {
                ForEach(0..<((all.count + 2) / 3), id: \.self) { r in
                    HStack(spacing: 8) {
                        ForEach(0..<3, id: \.self) { col in
                            let i = r * 3 + col
                            if i < all.count { tile(all[i], selected: all[i] == active) } else { Color.clear.frame(maxWidth: .infinity) }
                        }
                    }
                }
            }
            .padding(.top, 10)
            if active == .photo {
                HStack(spacing: 8) {
                    PillButton("Change photo", style: .secondary, compact: true, loading: wallpaper.busy, enabled: !wallpaper.busy) { picking = true }
                        .expanded()
                    PillButton("Remove", style: .ghost, compact: true, enabled: !wallpaper.busy) {
                        wallpaper.removePhoto()
                        onSelect(.none)
                    }
                }
                .padding(.top, 4)
            }
            if active != .none {
                let amount = wallpaper.previewBlur ?? blur
                HStack {
                    RowTitle("Wallpaper blur")
                    Spacer()
                    Text("\(Int((amount * 100).rounded()))%").style(.mono).foregroundColor(c.textSecondary)
                }
                .padding(.top, 14)
                SeekBar(fraction: amount, onScrub: { v in wallpaper.previewBlur = v }) { v in
                    onBlur(v)
                    // Show the saved value at once, before the slider lets go of its preview.
                    wallpaper.show(style: style, blur: v)
                }
                .accessibilityLabel("Wallpaper blur")
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
        .onDisappear { wallpaper.previewBlur = nil }
        .sheet(isPresented: $picking) {
            WallpaperPhotoPicker { provider in
                picking = false
                guard let provider = provider else { return }
                Task {
                    do {
                        try await wallpaper.replace(with: provider)
                        onSelect(.photo)
                    } catch {
                        router.show("Couldn\u{2019}t open that image. Try another photo.")
                    }
                }
            }
            .ignoresSafeArea()
        }
    }

    private func tile(_ option: WallpaperStyle, selected: Bool) -> some View {
        let c = theme.colors
        let needsPhoto = option == .photo && wallpaper.photo == nil
        return Button {
            Haptics.tick()
            if needsPhoto { picking = true } else { onSelect(option) }
        } label: {
            VStack(spacing: 0) {
                ZStack {
                    c.high
                    if selected, option != .none, let shown = wallpaper.image {
                        Image(uiImage: shown).resizable().scaledToFill()
                    } else if option.isPreset {
                        WallpaperPresetThumb(style: option)
                    } else if option == .photo, let p = wallpaper.photo {
                        Image(uiImage: p).resizable().scaledToFill()
                    } else {
                        Image(systemName: option == .none ? "nosign" : "photo.on.rectangle")
                            .font(.system(size: 19, weight: .semibold)).foregroundColor(c.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity)
                .frame(height: 62)
                .clipped()
                .overlay(alignment: .topTrailing) {
                    if selected {
                        Glyph(.check, size: 18, color: c.onAccent, weight: .bold)
                            .background(Circle().fill(c.accent))
                            .padding(6)
                    }
                }
                Text(needsPhoto ? "Add photo" : option.label).style(.small).foregroundColor(c.text).lineLimit(1).minimumScaleFactor(0.8)
                    .padding(.vertical, 5)
            }
            .background(c.raised)
            .clipShape(RoundedRectangle(cornerRadius: Radius.s, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Radius.s, style: .continuous)
                .strokeBorder(selected ? c.accent : c.hairline, lineWidth: selected ? 1.5 : 1))
        }
        .buttonStyle(PressStyle(scale: 0.95))
        .disabled(wallpaper.busy)
        .accessibilityLabel(needsPhoto ? "Add a photo wallpaper" : "\(option.label) wallpaper")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct DitherSetting: View {
    let saved: Double
    let onSave: (Double) -> Void
    @EnvironmentObject var theme: Theme
    @State var local: Double?

    private func snap(_ v: Double) -> Double { v < 0.04 ? 0 : v }

    var body: some View {
        let c = theme.colors
        let value = local ?? saved
        let shown = snap(value)
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomLeading) {
                c.bg
                GeometryReader { g in
                    let cell: CGFloat = 4
                    DitherImage(image: Backdrop.image(key: "preview", palette: previewPalette, bg: c.bgRGB,
                                                      cols: Int(g.size.width / cell) + 1, rows: Int(g.size.height / cell) + 1,
                                                      cell: cell, intensity: shown <= 0 ? 0 : 0.42 * shown + 0.08))
                        .frame(width: CGFloat(Int(g.size.width / cell) + 1) * cell, height: CGFloat(Int(g.size.height / cell) + 1) * cell, alignment: .topLeading)
                }
                VStack(alignment: .leading, spacing: 8) {
                    Overline("Preview", color: c.textSecondary)
                    DitherProgressBar(progress: 0.62)
                }
                .padding(14)
                Circle().fill(c.accent).frame(width: 8, height: 8).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing).padding(12)
            }
            .frame(height: 168)
            .clipShape(RoundedRectangle(cornerRadius: Radius.l, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: Radius.l, style: .continuous).strokeBorder(c.hairline, lineWidth: 1))
            HStack {
                RowTitle("Dither intensity")
                Spacer()
                Text(shown == 0 ? "Off" : "\(Int((value * 100).rounded()))%").style(.mono).foregroundColor(c.textSecondary)
            }
            .padding(.top, 14)
            SeekBar(fraction: value, onScrub: { v in local = v }) { v in
                local = nil
                onSave(snap(v))
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 4)
    }

    private var previewPalette: [ImageLoader.RGB] {
        [ImageLoader.RGB(r: 0.31, g: 0.45, b: 0.56), ImageLoader.RGB(r: 0.84, g: 0.78, b: 0.66), ImageLoader.RGB(r: 0.45, g: 0.55, b: 0.62)]
    }
}

private struct UpdateStatusCard: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var updates: UpdateManager
    @EnvironmentObject var theme: Theme
    @State var expanded = false

    var body: some View {
        let c = theme.colors
        let repo = updates.repo
        VStack(alignment: .leading, spacing: 12) {
            switch updates.state {
            case .idle:
                status("Not checked yet", "Releases from \(repo)", dot: nil)
                PillButton("Check for updates", style: .secondary, compact: true) { Task { await updates.check() } }
            case .checking:
                status("Checking\u{2026}", "Asking GitHub for the newest release of \(repo)", dot: nil)
                PillButton("Checking", style: .secondary, compact: true, loading: true, enabled: false) {}
            case .upToDate(let at):
                status("You're up to date", "Checked \(repo) at \(timeText(at))", dot: c.positive)
                PillButton("Check again", style: .ghost, compact: true) { Task { await updates.check() } }
            case .available(let u):
                Overline("Update available", color: c.accent)
                Text(u.title.isEmpty ? "Listen \(u.versionName)" : u.title).style(.title).foregroundColor(c.text).lineLimit(2)
                Text("\(u.versionName)  \u{00B7}  \(Fmt.bytes(u.ipaSizeBytes))").style(.mono).foregroundColor(c.textTertiary)
                if !u.notes.trimmed().isEmpty {
                    Text(u.notes.trimmed()).style(.small).foregroundColor(c.textSecondary).lineLimit(expanded ? nil : 4)
                        .fixedSize(horizontal: false, vertical: true)
                    if !expanded && u.notes.count > 200 {
                        Button { expanded = true } label: { Text("Show all notes").style(.small).foregroundColor(c.accent) }.buttonStyle(PressStyle())
                    }
                }
                Text("Download the IPA, then choose TrollStore in the share sheet. If it’s missing, save to Files and open the IPA from TrollStore.").style(.small).foregroundColor(c.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 8) {
                    PillButton("Download IPA", compact: true, loading: updates.downloading, enabled: !updates.downloading) {
                        Task {
                            if let file = await updates.download(u) { app.share([file]) }
                        }
                    }
                    PillButton("Later", style: .ghost, compact: true, enabled: !updates.downloading) { updates.dismiss() }
                }
                if let error = updates.downloadError {
                    Text(error).style(.small).foregroundColor(c.danger)
                }
                Button {
                    if let url = URL(string: u.htmlUrl) { UIApplication.shared.open(url) }
                } label: { Text("View release on GitHub").style(.small).foregroundColor(c.accent) }
                .buttonStyle(PressStyle())
            case .failed(let m):
                status("Update problem", m, dot: c.danger)
                HStack(spacing: 8) {
                    PillButton("Try again", style: .secondary, compact: true) { Task { await updates.check() } }
                    PillButton("Dismiss", style: .ghost, compact: true) { updates.dismiss() }
                }
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .card(radius: Radius.l, fill: c.raised)
        .padding(.horizontal, 12).padding(.vertical, 6)
        .animation(Motion.snappy, value: updates.state)
    }

    private func status(_ title: String, _ detail: String, dot: Color?) -> some View {
        HStack(alignment: .top, spacing: 10) {
            if let d = dot { Circle().fill(d).frame(width: 8, height: 8).padding(.top, 7) }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).style(.bodyStrong).foregroundColor(theme.colors.text)
                Text(detail).style(.small).foregroundColor(theme.colors.textTertiary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func timeText(_ d: Date) -> String {
        let f = DateFormatter()
        f.timeStyle = .short
        f.dateStyle = Calendar.current.isDateInToday(d) ? .none : .short
        return f.string(from: d)
    }
}

private struct BackupSettings: View {
    @EnvironmentObject var app: AppModel
    @EnvironmentObject var library: LibraryStore
    @EnvironmentObject var router: Router
    @State private var importing = false
    @State private var busy = false

    var body: some View {
        SettingsGroup(title: "Library backup") {
            Text("Merge tracks, favourites, playlists, channels and play history. Audio and sign-in details stay on this device.")
                .font(.footnote).foregroundColor(.secondary)
            HStack {
                Button("Export .listen") {
                    busy = true
                    let archive = LibraryArchive(tracks: library.tracks, playlists: library.playlists, channels: library.channels)
                    Task {
                        defer { busy = false }
                        do {
                            let url = try await Task.detached { try Backup.export(archive) }.value
                            app.share([url])
                        } catch { router.show("Couldn’t export this library") }
                    }
                }
                Spacer()
                if busy { ProgressView() }
                Button("Import backup") { importing = true }
            }.disabled(busy).padding(.vertical, 10)
        }.fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            guard case .success(let url) = result else { return }
            busy = true
            Task {
                defer { busy = false }
                do {
                    let archive = try await Task.detached { try Backup.read(url) }.value
                    router.present(.confirm(title: "Merge library?", message: "This backup contains \(archive.tracks?.count ?? 0) tracks and \(archive.playlists?.count ?? 0) playlists. Existing downloads will be kept.", confirm: "Merge", danger: false) {
                        library.merge(archive)
                        router.show("Library merged")
                    })
                } catch { router.show("Couldn’t read this Listen backup") }
            }
        }
    }
}
