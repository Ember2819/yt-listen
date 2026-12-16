import Foundation

/// Picks the YouTube upload that is the same recording as a song from a music link. Pure functions, no network.
/// See the Android TrackMatcher for the reasoning behind each rule; the scores are identical.
enum TrackMatcher {
    static let minScore = 50.0

    private static let variantWords: Set<String> = [
        "live", "cover", "remix", "karaoke", "instrumental", "acoustic", "sped", "slowed", "reverb", "nightcore",
        "8d", "reaction", "extended", "hour", "hours", "loop", "boosted", "tutorial", "lesson", "mashup", "parody",
        "concert", "rehearsal", "demo", "chipmunk", "16d", "trailer", "teaser", "snippet", "preview",
    ]

    private static let noiseWords: Set<String> = [
        "the", "a", "an", "and", "feat", "ft", "featuring", "with", "official", "video", "audio", "music", "lyrics",
        "lyric", "visualizer", "hd", "hq", "4k", "mv", "topic", "vevo", "remaster", "remastered", "version",
    ]

    private static let featuring = Rx(#"\s*[(\[][^)\]]*\b(?:feat|ft|featuring|with)\b\.?[^)\]]*[)\]]"#, [.caseInsensitive])
    private static let editionSuffix = Rx(#"\s+-\s+[^-]*\b(?:remaster(?:ed)?|mono|stereo|radio edit|single version|album version)\b.*$"#, [.caseInsensitive])
    private static let subtitle = Rx(#"\s+[-(\[].*$"#)
    private static let channelSuffix = Rx(#"(?i)\s*(?:-\s*topic|vevo|official)\s*$"#)
    private static let marks = Rx(#"\p{M}+"#)
    private static let splitRx = Rx(#"[^\p{L}\p{N}]+"#)

    static func coreTitle(_ title: String) -> String {
        let t = editionSuffix.replace(featuring.replace(title)).trimmed()
        return t.isEmpty ? title : t
    }

    static func mainTitle(_ title: String) -> String {
        let core = coreTitle(title)
        let t = subtitle.replace(core).trimmed()
        return t.isEmpty ? core : t
    }

    static func query(_ track: MusicTrack) -> String {
        (Array(track.artists.prefix(2)) + [coreTitle(track.title)]).joined(separator: " ")
    }

    static func tokens(_ text: String) -> Set<String> {
        let decomposed = text.replacingOccurrences(of: "&", with: " and ").decomposedStringWithCompatibilityMapping
        let stripped = marks.replace(decomposed).lowercased()
        return Set(splitRx.split(stripped).filter { !$0.isEmpty && !noiseWords.contains($0) })
    }

    private static func compact(_ text: String) -> String {
        // Order matters for "rickastley"; tokens() is a set, so rebuild in order here.
        let decomposed = channelSuffix.replace(text).replacingOccurrences(of: "&", with: " and ").decomposedStringWithCompatibilityMapping
        let stripped = marks.replace(decomposed).lowercased()
        return splitRx.split(stripped).filter { !$0.isEmpty && !noiseWords.contains($0) }.joined()
    }

    static func score(_ track: MusicTrack, _ video: VideoItem) -> Double? {
        if video.isLive { return nil }
        let songWords = tokens(track.title)
        var core = tokens(coreTitle(track.title))
        if core.isEmpty { core = songWords }
        let titleWords = tokens(video.title)
        let channelWords = tokens(channelSuffix.replace(video.channelName))
        let uploadWords = titleWords.union(channelWords)

        let coverage = core.isEmpty ? 0.5 : Double(core.filter { uploadWords.contains($0) }.count) / Double(core.count)
        if coverage < 0.5 { return nil }
        let main = tokens(mainTitle(track.title))
        if !main.isEmpty && Double(main.filter { uploadWords.contains($0) }.count) / Double(main.count) < 0.75 { return nil }

        let artistNamed = track.artists.contains { a in
            let t = tokens(a)
            return !t.isEmpty && t.isSubset(of: uploadWords)
        }
        let channelIsArtist = !video.channelName.trimmed().isEmpty && track.artists.contains { a in
            let c = compact(a)
            return !c.isEmpty && c == compact(video.channelName)
        }

        let songSec: Int64 = track.durationMs > 0 ? track.durationMs / 1000 : -1
        let gap: Int64 = (songSec > 0 && video.durationSec > 0) ? abs(video.durationSec - songSec) : -1
        if !artistNamed && !(0...5).contains(gap) { return nil }

        var score = 45 * coverage
        if artistNamed { score += 20 }
        if channelIsArtist { score += 15 }
        switch gap {
        case ..<0: break
        case 0...2: score += 30
        case 3...5: score += 22
        case 6...10: score += 12
        case 11...20: break
        case 21...60: score -= 15
        default: score -= 40
        }
        let variants = titleWords.filter { variantWords.contains($0) && !songWords.contains($0) }.count
        score -= 20.0 * Double(min(variants, 2))
        let artistWords = Set(track.artists.flatMap { tokens($0) })
        let extra = titleWords.filter { !songWords.contains($0) && !artistWords.contains($0) && !variantWords.contains($0) }.count
        score -= 2.0 * Double(min(extra, 5))
        return score
    }

    static func best(_ track: MusicTrack, _ candidates: [VideoItem]) -> VideoItem? {
        var best: (VideoItem, Double)? = nil
        for v in candidates {
            guard let s = score(track, v), s >= minScore else { continue }
            if best == nil || s > best!.1 { best = (v, s) }
        }
        return best?.0
    }
}
