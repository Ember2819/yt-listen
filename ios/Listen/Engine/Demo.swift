import SwiftUI
import UIKit

/// Procedural artwork for demo mode ("demo:<style>:<bg>,<a>,<b>"), so screenshots need no network.
enum DemoArt {
    private static let cache = NSCache<NSString, UIImage>()

    static func image(_ url: String, pixels: Int) -> UIImage? {
        let key = "\(pixels)|\(url)" as NSString
        if let c = cache.object(forKey: key) { return c }
        let parts = url.split(separator: ":")
        guard parts.count >= 3 else { return nil }
        let style = String(parts[1])
        let cols = parts[2].split(separator: ",").compactMap { UInt32($0, radix: 16) }.map { UIColor(rgb: $0) }
        guard cols.count >= 3 else { return nil }
        let side = CGFloat(max(64, min(pixels, 720)))
        let f = UIGraphicsImageRendererFormat()
        f.scale = 1
        f.opaque = true
        let img = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: f).image { ctx in
            let g = ctx.cgContext
            cols[0].setFill()
            g.fill(CGRect(x: 0, y: 0, width: side, height: side))
            let s = side
            switch style {
            case "sun":
                cols[1].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.07, y: s * 0.08, width: s * 0.64, height: s * 0.64))
                cols[0].setFill()
                g.fill(CGRect(x: 0, y: s * 0.62, width: s, height: s * 0.04))
                g.fill(CGRect(x: 0, y: s * 0.7, width: s, height: s * 0.04))
                cols[2].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.6, y: s * 0.15, width: s * 0.36, height: s * 0.36))
                cols[1].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.08, y: s * 0.76, width: s * 0.44, height: s * 0.12))
            case "bars":
                cols[1].setFill()
                for i in 0..<5 {
                    let h = s * (0.32 + 0.11 * CGFloat(i))
                    g.fill(CGRect(x: s * (0.06 + 0.19 * CGFloat(i)), y: s - h, width: s * 0.11, height: h))
                }
                cols[2].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.1, y: s * 0.08, width: s * 0.28, height: s * 0.28))
            case "arcs":
                g.setLineWidth(s * 0.07)
                cols[1].setStroke()
                for i in 0..<4 {
                    let r = s * (0.9 - 0.18 * CGFloat(i))
                    g.addArc(center: CGPoint(x: s * 0.62, y: s * 1.02), radius: r, startAngle: .pi, endAngle: 2 * .pi, clockwise: false)
                    g.strokePath()
                }
                cols[2].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.44, y: s * 0.4, width: s * 0.36, height: s * 0.36))
            case "moon":
                cols[1].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.06, y: s * 0.12, width: s * 0.72, height: s * 0.72))
                cols[0].setFill()
                g.fill(CGRect(x: 0, y: s * 0.62, width: s, height: s * 0.05))
                cols[2].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.5, y: s * 0.08, width: s * 0.4, height: s * 0.4))
            default:
                cols[1].setFill()
                g.fill(CGRect(x: 0, y: s * 0.55, width: s, height: s * 0.45))
                cols[2].setFill()
                g.fillEllipse(in: CGRect(x: s * 0.3, y: s * 0.2, width: s * 0.4, height: s * 0.4))
            }
        }
        cache.setObject(img, forKey: key)
        return img
    }
}

extension UIColor {
    convenience init(rgb: UInt32) {
        self.init(red: CGFloat((rgb >> 16) & 0xFF) / 255, green: CGFloat((rgb >> 8) & 0xFF) / 255, blue: CGFloat(rgb & 0xFF) / 255, alpha: 1)
    }
}

/// A sample library for screenshots and trying the app without a network (launch argument `-demo`).
@MainActor
enum DemoData {
    static let channelId = "UCdemoSlowHarbour000000"

    private static let items: [(String, String, String, Int64, String)] = [
        ("dmNightDrv1", "Night Drive \u{2014} ambient mix for late work", "Slow Harbour", 4382, "demo:sun:1E2A3A,4D6E8A,D8C9A7"),
        ("dmRainRoof2", "Rain on a station roof, 05:40", "Field Notes Radio", 1820, "demo:bars:22302A,5E7D66,D6DDC8"),
        ("dmDitherEx3", "The ordered dither: how computers fake color", "Pixel Archaeology", 1264, "demo:arcs:2B2320,8E5E4A,E6C3A0"),
        ("dmEtudeWin4", "\u{00C9}tude for an open window", "Clara Ves", 247, "demo:moon:262533,6E6A86,D2CEE0"),
        ("dmHarbour05", "Harbour loop no. 4 (reel to reel)", "Slow Harbour", 512, "demo:bars:162A2E,3E7C82,B8DDD6"),
        ("dmScanline6", "Scanlines, phosphor and the shape of light", "Pixel Archaeology", 981, "demo:bars:1F2A22,58705C,C9D6B8"),
        ("dmTideTbl07", "Tide tables (live at the pier)", "Slow Harbour", 2710, "demo:sun:1B2430,6A7F95,E2D2B0"),
        ("dmKilnSng08", "Kiln songs, side A", "Ember & Ash", 1498, "demo:arcs:2A2016,9A7040,EBD3A8"),
        ("dmLowLght09", "Low light, long lens", "Field Notes Radio", 2204, "demo:moon:1C2026,4F5A6A,C8D0DA"),
    ]

    static func seed(_ app: AppModel) {
        let lib = app.library
        if lib.tracks.isEmpty {
            let videos = items.map { VideoItem(id: $0.0, title: $0.1, channelName: $0.2, channelId: $0.2 == "Slow Harbour" ? channelId : nil, durationSec: $0.3, thumbnailUrl: $0.4) }
            _ = lib.insert(videos)
            let now = nowMs()
            for (i, it) in items.enumerated() {
                lib.update(it.0) { t in
                    t.addedAt = now - Int64(i) * 3_600_000
                    switch it.0 {
                    case "dmEtudeWin4": t.downloadState = .downloading; t.progress = 0.47
                    case "dmHarbour05": t.downloadState = .queued
                    case "dmScanline6": t.downloadState = .failed; t.errorMessage = "No audio stream"
                    default:
                        t.downloadState = .done
                        t.fileName = "\(it.0).m4a"
                        t.fileSizeBytes = it.3 * 16_000
                        t.playCount = 12 - i
                        t.lastPlayedAt = now - Int64(i) * 7_200_000
                    }
                    if it.0 == "dmNightDrv1" { t.favorite = true; t.lastPositionMs = 1_622_000 }
                    if it.0 == "dmDitherEx3" { t.favorite = true; t.lastPositionMs = 360_000 }
                    if it.0 == "dmKilnSng08" { t.favorite = true }
                }
            }
            lib.saveChannel(ChannelItem(id: channelId, name: "Slow Harbour", avatarUrl: "demo:arcs:2A1E1A,8E5E4A,E6C3A0", subscriberCount: 412_000,
                                        description: "Long, unhurried mixes for late work and longer drives. A new set every other Friday.", videoCount: 186),
                            autoDownload: true)
            lib.saveChannel(ChannelItem(id: "UCdemoPixelArch0000000", name: "Pixel Archaeology", avatarUrl: "demo:bars:2B2320,8E5E4A,E6C3A0"), autoDownload: false)
            lib.saveChannel(ChannelItem(id: "UCdemoFieldNotes000000", name: "Field Notes Radio", avatarUrl: "demo:moon:22302A,5E7D66,D6DDC8"), autoDownload: false)
            let p = lib.createPlaylist("Late work")
            lib.addToPlaylist(p, ["dmNightDrv1", "dmTideTbl07", "dmLowLght09", "dmRainRoof2", "dmKilnSng08"])
            let q = lib.createPlaylist("Talks")
            lib.addToPlaylist(q, ["dmDitherEx3", "dmScanline6"])
            for s in ["ambient mix", "dither explained", "field recordings"] { lib.addRecentSearch(s) }
        }
        // 26 days of listening, for the stats screen.
        let today = epochDay()
        var records: [ListenRecord] = []
        for d in 0..<26 {
            let day = today - Int64(d)
            let ms = Int64(((d * 37) % 70 + 12) * 60_000)
            let it = items[d % 4 == 3 ? 2 : d % 3]
            records.append(ListenRecord(day: day, trackId: it.0, title: it.1, channelName: it.2, listenedMs: ms, plays: 3 + d % 4))
        }
        lib.stats.seedDemo(records)

        let done = lib.tracks.filter { $0.downloadState == .done }.sorted { $0.addedAt > $1.addedAt }
        let queue = [done.first { $0.id == "dmNightDrv1" }].compactMap { $0 } + done.filter { $0.id != "dmNightDrv1" }.prefix(4)
        app.player.showDemo(Array(queue), index: 0, positionMs: 1_622_000, playing: true)
        startFakeSpectrum(app.player.spectrum)
    }

    static func channel(_ id: String) -> ChannelDetails? {
        guard id == channelId else { return nil }
        let ch = ChannelItem(id: channelId, name: "Slow Harbour", avatarUrl: "demo:arcs:2A1E1A,8E5E4A,E6C3A0", subscriberCount: 412_000,
                             description: "Long, unhurried mixes for late work and longer drives. A new set every other Friday.", videoCount: 186)
        let videos = [
            VideoItem(id: "dmNightDrv1", title: "Night Drive \u{2014} ambient mix for late work", channelName: "", channelId: nil, durationSec: 4382, thumbnailUrl: "demo:sun:1E2A3A,4D6E8A,D8C9A7", viewCount: 918_000, uploadedText: "3 days ago"),
            VideoItem(id: "dmLongExp10", title: "Long exposure \u{2014} two hours of night music", channelName: "", channelId: nil, durationSec: 7240, thumbnailUrl: "demo:arcs:2C2A1C,8C8450,E4DCA8", viewCount: 1_240_000, uploadedText: "2 weeks ago"),
            VideoItem(id: "dmHarbour05", title: "Harbour loop no. 4 (reel to reel)", channelName: "", channelId: nil, durationSec: 512, thumbnailUrl: "demo:bars:162A2E,3E7C82,B8DDD6", viewCount: 88_000, uploadedText: "1 month ago"),
            VideoItem(id: "dmTideTbl07", title: "Tide tables (live at the pier)", channelName: "", channelId: nil, durationSec: 2710, thumbnailUrl: "demo:sun:1B2430,6A7F95,E2D2B0", viewCount: 301_000, uploadedText: "2 months ago"),
            VideoItem(id: "dmFogHorn11", title: "Fog horn choir", channelName: "", channelId: nil, durationSec: 1933, thumbnailUrl: "demo:moon:1C2026,4F5A6A,C8D0DA", viewCount: 54_000, uploadedText: "3 months ago"),
        ]
        return ChannelDetails(channel: ch, bannerUrl: "demo:arcs:2C2A1C,8C8450,E4DCA8", videos: Page(items: videos, next: nil))
    }

    /// Applies `-demoScreen <name>` and `-demoTheme <mode>` once the UI is up.
    static func applyLaunchArguments(_ app: AppModel) {
        guard app.isDemo else { return }
        let args = ProcessInfo.processInfo.arguments
        func value(_ flag: String) -> String? { args.firstIndex(of: flag).flatMap { args.indices.contains($0 + 1) ? args[$0 + 1] : nil } }
        if let theme = value("-demoTheme") {
            app.settings.update { s in
                switch theme {
                case "light": s.themeMode = .light
                case "black": s.themeMode = .black
                default: s.themeMode = .dark
                }
                if let p = value("-demoPalette"), let pal = ColorPalette(rawValue: p.uppercased()) { s.palette = pal }
                s.lightEffects = args.contains("-demoLightEffects")
                s.ditherAccents = args.contains("-demoAccents")
                s.wallpaperStyle = value("-demoWallpaper").flatMap { WallpaperStyle(rawValue: $0.uppercased()) } ?? .none
            }
        }
        let r = app.router
        switch value("-demoScreen") ?? "home" {
        case "nowplaying": r.playerExpanded = true
        case "queue": r.playerExpanded = true; r.present(.queue)
        case "library": r.tab = .library
        case "settings": r.tab = .settings
        case "search": r.tab = .search
        case "stats": r.push(.stats)
        case "channel": r.push(.channel(channelId, nil))
        case "playlist":
            r.tab = .library
            if let p = app.library.playlists.first { r.push(.playlist(p.id)) }
        case "actions":
            if let t = app.library.tracks.first(where: { $0.id == "dmNightDrv1" }) { r.present(.trackActions(t)) }
        default: break
        }
    }

    private static var spectrumTimer: Timer?

    /// Music-like levels with a beat, so the visualizer moves in the simulator.
    private static func startFakeSpectrum(_ bus: SpectrumBus) {
        spectrumTimer?.invalidate()
        let start = Date()
        var lastBeat = -1
        spectrumTimer = Timer.scheduledTimer(withTimeInterval: 1.0 / 30, repeats: true) { _ in
            guard bus.analyze else { return }
            let t = Date().timeIntervalSince(start)
            let beatIndex = Int(t / 0.5)
            let beat = beatIndex != lastBeat
            lastBeat = beatIndex
            let since = t - Double(beatIndex) * 0.5
            let kick = Float(exp(-since * 7))
            var bands = [Float](repeating: 0, count: SpectrumBus.bandCount)
            for i in 0..<bands.count {
                let x = Float(i) / Float(bands.count)
                let base = 0.55 * (1 - x) + 0.12
                let wobble = 0.18 * Float(sin(t * 2.3 + Double(i) * 0.45)) + 0.1 * Float(sin(t * 5.1 + Double(i) * 1.3))
                bands[i] = max(0, min(1, base + wobble + kick * (1 - x) * 0.5))
            }
            bus.publish(bands: bands, level: 0.4 + kick * 0.3, beatNow: beat)
        }
    }
}
