import Foundation

// Shared models, ported from the Android app's core/Models.kt and core/Contracts.kt.

/// A search result or a song in an imported collection or server library.
struct VideoItem: Hashable, Codable, Identifiable {
    var id: String              // YouTube video ID, sc.artist.track or nd.song
    var title: String
    var channelName: String
    var channelId: String?      // "UC..." when known
    var durationSec: Int64      // -1 if unknown / live
    var thumbnailUrl: String?
    var viewCount: Int64 = -1
    var uploadedText: String? = nil
    var isLive: Bool = false

    var publicURL: String? {
        if YouTubeLinks.isVideoId(id) { return "https://www.youtube.com/watch?v=\(id)" }
        return SoundCloudID.url(id)
    }

    var artworkURL: String? { thumbnailUrl ?? (YouTubeLinks.isVideoId(id) ? YouTubeLinks.videoThumbnail(id) : nil) }
    var canDownload: Bool {
        !isLive && (YouTubeLinks.isVideoId(id) || SoundCloudID.isTrack(id) || NavidromeId.isSong(id))
    }
}

struct ChannelItem: Hashable, Codable, Identifiable {
    var id: String              // "UC..." channel id
    var name: String
    var avatarUrl: String?
    var subscriberCount: Int64 = -1
    var description: String? = nil
    var videoCount: Int64 = -1

    var url: String { "https://www.youtube.com/channel/\(id)" }
}

enum SearchItem: Hashable, Identifiable {
    case video(VideoItem)
    case channel(ChannelItem)

    var id: String {
        switch self {
        case .video(let v): return "v:" + v.id
        case .channel(let c): return "c:" + c.id
        }
    }
}

enum SearchFilter: String, CaseIterable { case all, videos, channels }

/// Shared music links. Public SoundCloud tracks play directly, other recordings are matched on YouTube.
enum MusicService: String, CaseIterable {
    case spotify, soundcloud, pandora
    var label: String {
        switch self {
        case .spotify: return "Spotify"
        case .soundcloud: return "SoundCloud"
        case .pandora: return "Pandora"
        }
    }
}

/// What a music link points to. ARTIST means the artist's top (or, on SoundCloud, latest) tracks.
enum MusicLinkKind: String, CaseIterable {
    case track, album, playlist, artist
    var noun: String {
        switch self {
        case .track: return "song"
        case .album: return "album"
        case .playlist: return "playlist"
        case .artist: return "artist"
        }
    }
}

/// The playable songs in a music link, in their original order.
struct MusicLinkMatches {
    var service: MusicService
    var kind: MusicLinkKind
    var name: String
    var items: [VideoItem]
    var total: Int
}

/// Opaque page cursor: always continued by the backend that produced it.
struct PageToken: Hashable {
    var backend: String
    var cursor: String
    var extra: String? = nil
}

struct Page<T> {
    var items: [T]
    var next: PageToken?
}

struct ChannelDetails {
    var channel: ChannelItem
    var bannerUrl: String?
    var videos: Page<VideoItem>
}

enum DownloadState: String, Codable {
    case streaming = "STREAMING"
    case queued = "QUEUED", resolving = "RESOLVING", downloading = "DOWNLOADING", done = "DONE", failed = "FAILED", paused = "PAUSED"

    var isActive: Bool { self == .queued || self == .resolving || self == .downloading }
}

/// A video saved in the library. Audio is stored locally once [downloadState] == done.
struct Track: Hashable, Codable, Identifiable {
    var id: String
    var title: String
    var channelName: String
    var channelId: String?
    var durationSec: Int64
    var thumbnailUrl: String?
    var addedAt: Int64
    var downloadState: DownloadState
    var progress: Double = 0           // 0...1 while downloading
    var fileName: String? = nil        // file name inside the audio directory once done
    var fileSizeBytes: Int64 = 0
    var errorMessage: String? = nil
    var lastPlayedAt: Int64? = nil
    var playCount: Int = 0
    var lastPositionMs: Int64 = 0      // resume position (used for long videos > 10 min)
    var favorite: Bool = false
    var sourceUsed: String? = nil      // which extraction backend succeeded
    var mimeType: String? = nil
    /// YouTube's loudness measurement (dB relative to its reference), for volume normalisation.
    var loudnessDb: Double? = nil

    var isDownloaded: Bool { downloadState == .done && fileName != nil }

    var asVideo: VideoItem {
        VideoItem(id: id, title: title, channelName: channelName, channelId: channelId, durationSec: durationSec, thumbnailUrl: thumbnailUrl)
    }
}

struct SavedChannel: Hashable, Codable, Identifiable {
    var id: String
    var name: String
    var avatarUrl: String?
    var addedAt: Int64
    /// When true, new uploads are auto-added to the library on refresh.
    var autoDownload: Bool
    var lastSeenVideoId: String? = nil
    var lastRefreshedAt: Int64 = 0
}

struct Playlist: Hashable, Codable, Identifiable {
    var id: Int64
    var name: String
    var trackIds: [String]
    var createdAt: Int64
}

enum RepeatMode: String, Codable { case off, all, one }

enum SortOrder: String, CaseIterable, Codable {
    case recentlyAdded, recentlyPlayed, title, channel, duration, mostPlayed

    var label: String {
        switch self {
        case .recentlyAdded: return "Recently added"
        case .recentlyPlayed: return "Recently played"
        case .title: return "Title"
        case .channel: return "Channel"
        case .duration: return "Duration"
        case .mostPlayed: return "Most played"
        }
    }
}

/// One day's listening to one track. [day] is a local epoch day.
struct ListenRecord: Hashable, Codable {
    var day: Int64
    var trackId: String
    var title: String
    var channelName: String
    var listenedMs: Int64
    var plays: Int
}

struct TopItem: Hashable {
    var id: String
    var title: String
    var subtitle: String
    var listenedMs: Int64
    var plays: Int
}

/// Listening totals derived from the records.
struct ListeningStats: Equatable {
    var totalMs: Int64 = 0
    var todayMs: Int64 = 0
    var weekMs: Int64 = 0
    var monthMs: Int64 = 0
    var plays: Int = 0
    var distinctTracks: Int = 0
    var activeDays: Int = 0
    var currentStreak: Int = 0
    var longestStreak: Int = 0
    var firstDay: Int64? = nil
    /// Milliseconds for each of the last 14 days, oldest first; the last entry is today.
    var lastDays: [Int64] = Array(repeating: 0, count: 14)
    var topTracks: [TopItem] = []
    var topChannels: [TopItem] = []

    var isEmpty: Bool { totalMs <= 0 && plays == 0 }

    /// A listening day needs at least this much playback to count toward a streak.
    static let streakMinMs: Int64 = 60_000

    static func from(_ records: [ListenRecord], today: Int64, top: Int = 5) -> ListeningStats {
        if records.isEmpty { return ListeningStats() }
        var byDay: [Int64: Int64] = [:]
        for r in records { byDay[r.day, default: 0] += r.listenedMs }
        func since(_ days: Int64) -> Int64 { byDay.filter { $0.key > today - days && $0.key <= today }.values.reduce(0, +) }
        let active = byDay.filter { $0.value >= streakMinMs }.keys.sorted()
        var longest = 0, run = 0
        var prev: Int64? = nil
        for d in active {
            run = (prev != nil && d == prev! + 1) ? run + 1 : 1
            longest = max(longest, run)
            prev = d
        }
        let activeSet = Set(active)
        var streakEnd = activeSet.contains(today) ? today : today - 1
        var streak = 0
        while activeSet.contains(streakEnd) { streak += 1; streakEnd -= 1 }

        let trackGroups = Dictionary(grouping: records, by: { $0.trackId })
        let tracks: [TopItem] = trackGroups.map { id, rs in
            let latest = rs.max(by: { $0.day < $1.day })!
            return TopItem(id: id, title: latest.title.isEmpty ? id : latest.title, subtitle: latest.channelName,
                           listenedMs: rs.reduce(0) { $0 + $1.listenedMs }, plays: rs.reduce(0) { $0 + $1.plays })
        }
        let channelGroups = Dictionary(grouping: records.filter { !$0.channelName.trimmingCharacters(in: .whitespaces).isEmpty }, by: { $0.channelName })
        let channels: [TopItem] = channelGroups.map { name, rs in
            TopItem(id: name, title: name, subtitle: "", listenedMs: rs.reduce(0) { $0 + $1.listenedMs }, plays: rs.reduce(0) { $0 + $1.plays })
        }
        func best(_ items: [TopItem]) -> [TopItem] {
            Array(items.filter { $0.listenedMs > 0 }.sorted { a, b in
                a.listenedMs != b.listenedMs ? a.listenedMs > b.listenedMs : a.plays > b.plays
            }.prefix(top))
        }
        return ListeningStats(
            totalMs: byDay.values.reduce(0, +),
            todayMs: byDay[today] ?? 0,
            weekMs: since(7),
            monthMs: since(30),
            plays: records.reduce(0) { $0 + $1.plays },
            distinctTracks: tracks.filter { $0.listenedMs > 0 || $0.plays > 0 }.count,
            activeDays: byDay.filter { $0.value > 0 }.count,
            currentStreak: streak,
            longestStreak: longest,
            firstDay: byDay.keys.min(),
            lastDays: (0..<14).reversed().map { byDay[today - Int64($0)] ?? 0 },
            topTracks: best(tracks),
            topChannels: best(channels)
        )
    }
}

enum AudioQuality: String, Codable, CaseIterable { case best = "BEST", balanced = "BALANCED", dataSaver = "DATA_SAVER" }

/// Light or dark. BLACK is dark with true-black backgrounds, for OLED screens.
enum ThemeMode: String, Codable, CaseIterable { case system = "SYSTEM", light = "LIGHT", dark = "DARK", black = "BLACK" }

/// The app's color palette; each has a light and a dark variant. Raw values are persisted.
enum ColorPalette: String, Codable, CaseIterable {
    case slate = "SLATE", graphite = "GRAPHITE", moss = "MOSS", dune = "DUNE", plum = "PLUM", harbor = "HARBOR"
    case rose = "ROSE", cobalt = "COBALT", citrus = "CITRUS"
    // Saved by raw value: only ever append.
    case blossom = "BLOSSOM", bubblegum = "BUBBLEGUM", peach = "PEACH", lilac = "LILAC", mint = "MINT", butter = "BUTTER"
    var label: String { rawValue.prefix(1) + rawValue.dropFirst().lowercased() }
    /// A bright pastel or neon accent rather than a quiet tint; the picker groups these under Bright.
    var isBright: Bool { [.rose, .cobalt, .citrus, .blossom, .bubblegum, .peach, .lilac, .mint, .butter].contains(self) }
}

/// What sits behind every screen: nothing (the theme background), the user's own photo or a built-in picture.
/// Raw values are persisted and match the Android app.
enum WallpaperStyle: String, Codable, CaseIterable {
    case none = "NONE", photo = "PHOTO", eclipse = "ECLIPSE", dunes = "DUNES", tide = "TIDE", prism = "PRISM"
    var label: String { rawValue.prefix(1) + rawValue.dropFirst().lowercased() }
    /// A bright pastel or neon accent rather than a quiet tint; the picker groups these under Bright.
    var isBright: Bool { [.rose, .cobalt, .citrus, .blossom, .bubblegum, .peach, .lilac, .mint, .butter].contains(self) }
    /// Drawn by the app rather than chosen from the photo library.
    var isPreset: Bool { self != .none && self != .photo }
}

/// User preferences.
struct AppSettings: Codable, Equatable {
    var downloadOnWifiOnly: Bool = false
    var audioQuality: AudioQuality = .best
    var ditherIntensity: Double = 1
    var themeMode: ThemeMode = .system
    var palette: ColorPalette = .slate
    var skipSilence: Bool = false
    var normalizeVolume: Bool = false
    /// When the queue runs out (and repeat is off), start again from its first track.
    var loopQueue: Bool = false
    var pipedInstance: String? = nil
    /// Public GitHub repo to pull app updates from ("owner/repo").
    var updateRepo: String? = nil
    var autoCheckUpdates: Bool = true
    var includePrereleases: Bool = false
    /// Reduce animation work (morphing, spinning) to save battery. Turned on automatically on older phones.
    var lightEffects: Bool = false
    /// Show the live audio spectrum in Now playing. Independent of [lightEffects].
    var visualizerEnabled: Bool = true
    /// Opt in to extra player and navigation textures at the existing dither intensity.
    var ditherAccents: Bool = false
    /// With no photo saved, PHOTO shows the theme background, like NONE.
    var wallpaperStyle: WallpaperStyle = .photo
    /// 0 = sharp, 1 = the strongest blur.
    var wallpaperBlur: Double = AppSettings.defaultWallpaperBlur

    static let defaultWallpaperBlur = 0.28

    init() {}

    // Tolerant decoding: a field added in a later version must not reset everything else.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = AppSettings.defaults
        downloadOnWifiOnly = (try? c.decode(Bool.self, forKey: .downloadOnWifiOnly)) ?? d.downloadOnWifiOnly
        audioQuality = (try? c.decode(AudioQuality.self, forKey: .audioQuality)) ?? d.audioQuality
        ditherIntensity = AppSettings.unit(try? c.decode(Double.self, forKey: .ditherIntensity)) ?? d.ditherIntensity
        themeMode = (try? c.decode(ThemeMode.self, forKey: .themeMode)) ?? d.themeMode
        palette = (try? c.decode(ColorPalette.self, forKey: .palette)) ?? d.palette
        skipSilence = (try? c.decode(Bool.self, forKey: .skipSilence)) ?? d.skipSilence
        normalizeVolume = (try? c.decode(Bool.self, forKey: .normalizeVolume)) ?? d.normalizeVolume
        loopQueue = (try? c.decode(Bool.self, forKey: .loopQueue)) ?? d.loopQueue
        pipedInstance = try? c.decode(String.self, forKey: .pipedInstance)
        updateRepo = try? c.decode(String.self, forKey: .updateRepo)
        autoCheckUpdates = (try? c.decode(Bool.self, forKey: .autoCheckUpdates)) ?? d.autoCheckUpdates
        includePrereleases = (try? c.decode(Bool.self, forKey: .includePrereleases)) ?? d.includePrereleases
        lightEffects = (try? c.decode(Bool.self, forKey: .lightEffects)) ?? d.lightEffects
        // Before 1.7, Light effects also hid the visualizer: keep it hidden for those who had it on.
        visualizerEnabled = (try? c.decode(Bool.self, forKey: .visualizerEnabled)) ?? !lightEffects
        ditherAccents = (try? c.decode(Bool.self, forKey: .ditherAccents)) ?? d.ditherAccents
        wallpaperStyle = (try? c.decode(WallpaperStyle.self, forKey: .wallpaperStyle)) ?? d.wallpaperStyle
        wallpaperBlur = AppSettings.unit(try? c.decode(Double.self, forKey: .wallpaperBlur)) ?? d.wallpaperBlur
    }

    /// A finite value clamped to 0...1, or nil.
    static func unit(_ v: Double?) -> Double? {
        guard let v = v, v.isFinite else { return nil }
        return min(1, max(0, v))
    }

    static let defaults = AppSettings()
}

/// A release found on the configured GitHub repo.
struct AppUpdate: Equatable {
    var versionName: String
    var title: String
    var notes: String
    var publishedAt: Date?
    var ipaUrl: String
    var ipaSizeBytes: Int64
    var htmlUrl: String
}

enum UpdateState: Equatable {
    case idle
    case checking
    case upToDate(checkedAt: Date)
    case available(AppUpdate)
    case failed(String)
}

func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

/// Local epoch day (days since 1970-01-01 in the device's time zone).
func epochDay(_ date: Date = Date()) -> Int64 {
    let offset = TimeZone.current.secondsFromGMT(for: date)
    return Int64(floor((date.timeIntervalSince1970 + Double(offset)) / 86_400))
}
