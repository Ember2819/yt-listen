import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

struct Lyric {
    let time: Int64?
    let text: String

    static func parse(_ source: String) -> [Lyric] {
        var lines = [Lyric]()
        for row in source.split(whereSeparator: { $0.isNewline }) {
            var text = row[...]
            var times = [Int64]()
            while text.first == "[", let end = text.firstIndex(of: "]") {
                let parts = text[text.index(after: text.startIndex)..<end].split(separator: ":")
                guard parts.count == 2, let m = Int(parts[0]), (0...1440).contains(m),
                      let s = Double(parts[1]), (0..<60).contains(s) else { break }
                times.append(Int64((Double(m * 60) + s) * 1000 + 0.5))
                text = text[text.index(after: end)...]
            }
            for time in times { lines.append(Lyric(time: time, text: String(text).trimmed())) }
        }
        if lines.isEmpty { return source.components(separatedBy: .newlines).map { Lyric(time: nil, text: $0) } }
        return lines.sorted { ($0.time ?? 0) < ($1.time ?? 0) }
    }

    static func load(_ track: Track) async throws -> [Lyric] {
        if let id = NavidromeId.songId(track.id) {
            let client = NavidromeClient.shared
            guard let account = await client.account() else { return [] }
            if let ref = track.thumbnailUrl, NavidromeArt.parse(ref)?.fingerprint != account.fingerprint { return [] }
            if let result = try? await client.call(account, "getLyricsBySongId", [("id", id)]),
               let lyrics = result.at("lyricsList", "structuredLyrics", 0, "line").array, !lyrics.isEmpty {
                return lyrics.map { Lyric(time: $0["start"].int64, text: $0["value"].string ?? "") }
            }
            let result = try await client.call(account, "getLyrics", [("artist", track.channelName), ("title", track.title)])
            return parse(result.at("lyrics", "value").string ?? "")
        }
        var url = URLComponents(string: "https://lrclib.net/api/search")!
        let artist = track.channelName.replacingOccurrences(of: " - Topic", with: "")
        let parts = track.title.components(separatedBy: " - ")
        url.queryItems = [URLQueryItem(name: "track_name", value: parts.last),
                          URLQueryItem(name: "artist_name", value: parts.count > 1 ? parts.first : artist)]
        var request = URLRequest(url: url.url!)
        request.setValue("Listen/1.8 (https://github.com/Ember2819/yt-listen)", forHTTPHeaderField: "User-Agent")
        let (data, _) = try await URLSession.shared.data(for: request)
        let results = JSON.parse(data)?.array ?? []
        func distance(_ row: JSON) -> Double {
            abs(Double(row["duration"].int64 ?? 0) - Double(track.durationSec))
        }
        guard let row = results.min(by: { distance($0) < distance($1) }) else { return [] }
        return parse(row["syncedLyrics"].string?.nilIfBlank ?? row["plainLyrics"].string ?? "")
    }
}
