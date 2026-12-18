import Foundation

/// A signed-in Navidrome (Subsonic) account. Requests are signed with `t = md5(password + salt)` and `s = salt`, so the
/// password itself is never kept. Servers that can't check tokens (LDAP or reverse-proxy sign-in) get the password
/// hex-encoded as `p=enc:…`, which Subsonic defines for them: then [salt] is empty and [token] is that value.
///
/// Signed addresses are only ever built for a request and handed to URLSession or AVPlayer; nothing that is stored
/// (library, image cache keys, downloads) holds one. Printing an account shows no secret.
struct NavidromeAccount: Codable, Equatable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    let url: String
    let user: String
    let salt: String
    let token: String

    var server: NavidromeServer { NavidromeServer(url: url, user: user, name: URLComponents(string: url)?.host ?? url) }

    /// A short, stable, non-secret tag for the server and user, so art references from one account never load from another.
    var fingerprint: String { Self.fingerprint(url: url, user: user) }

    static func fingerprint(url: String, user: String) -> String {
        var h: UInt64 = 1469598103934665603
        for b in (url.lowercased() + "\n" + user).utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
        return String(h, radix: 36)
    }

    /// `<url>/rest/<method>` with the sign-in and [params] (repeated keys allowed). Every value is strictly
    /// percent-encoded, so `+`, `&` and non-ASCII text survive every server.
    func endpoint(_ method: String, _ params: [(String, String)] = []) -> URL? {
        var q: [(String, String)] = [("u", user)]
        if salt.isEmpty { q.append(("p", token)) } else { q.append(("t", token)); q.append(("s", salt)) }
        q += [("v", Subsonic.apiVersion), ("c", Subsonic.client), ("f", "json")]
        q += params
        let query = q.map { Subsonic.encode($0.0) + "=" + Subsonic.encode($0.1) }.joined(separator: "&")
        return URL(string: "\(url)/rest/\(method)?\(query)")
    }

    /// An account signed with a fresh salt.
    static func withToken(url: String, user: String, password: String, salt: String = Subsonic.randomSalt()) -> NavidromeAccount {
        NavidromeAccount(url: url, user: user, salt: salt, token: MD5.hex(Array((password + salt).utf8)))
    }

    /// An account for servers that only take the password (Subsonic error 41).
    static func withPassword(url: String, user: String, password: String) -> NavidromeAccount {
        NavidromeAccount(url: url, user: user, salt: "", token: "enc:" + MD5.toHex(Array(password.utf8)))
    }

    var description: String { "NavidromeAccount(\(user) @ \(server.name))" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: ["user": user, "server": server.name], displayStyle: .struct) }
}

/// Artwork references kept in VideoItems, tracks and image-cache keys: `nd-art:<fingerprint>:<pixels>:<cover id>`.
/// They hold no sign-in; NavidromeClient.artURL turns one into a signed `getCoverArt` address when the image loads.
enum NavidromeArt {
    static let scheme = "nd-art:"

    static func isRef(_ s: String) -> Bool { s.hasPrefix(scheme) }

    static func ref(_ coverId: String?, size: Int, fingerprint: String) -> String? {
        guard let id = coverId?.trimmed(), !id.isEmpty, id.utf8.count <= 200 else { return nil }
        return "\(scheme)\(fingerprint):\(size):\(Subsonic.encode(id))"
    }

    static func parse(_ ref: String) -> (fingerprint: String, size: Int, coverId: String)? {
        guard isRef(ref) else { return nil }
        let parts = ref.dropFirst(scheme.count).split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count == 3, let size = Int(parts[1]), (16...2000).contains(size),
              let id = String(parts[2]).removingPercentEncoding, !id.isEmpty else { return nil }
        return (String(parts[0]), size, id)
    }

    /// The signed address for [ref], or nil when it belongs to another account.
    static func url(_ ref: String, account: NavidromeAccount) -> URL? {
        guard let p = parse(ref), p.fingerprint == account.fingerprint else { return nil }
        return account.endpoint("getCoverArt", [("id", p.coverId), ("size", "\(p.size)")])
    }
}

enum Subsonic {
    static let apiVersion = "1.16.1"
    static let client = "Listen"

    private static let unreserved: Set<UInt8> = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~".utf8)

    /// Strict RFC 3986 encoding: everything but unreserved ASCII becomes `%XX`.
    static func encode(_ s: String) -> String {
        var out = ""
        out.reserveCapacity(s.utf8.count)
        for b in s.utf8 {
            if unreserved.contains(b) { out.unicodeScalars.append(Unicode.Scalar(b)) } else { out += String(format: "%%%02X", b) }
        }
        return out
    }

    static func randomSalt() -> String {
        var rng = SystemRandomNumberGenerator()
        return MD5.toHex((0..<8).map { _ in UInt8.random(in: 0...255, using: &rng) })
    }

    /// Turns what a listener types into the server's base address: adds a scheme (http for local addresses, https
    /// otherwise), and drops a trailing slash, `/rest` or the web player's `/app/#/…`, which people tend to paste.
    /// Any user:password typed into the address is dropped. Returns nil when it isn't an address.
    static func normalizeUrl(_ input: String) -> String? {
        var s = input.trimmed()
        if let hash = s.firstIndex(of: "#") { s = String(s[..<hash]) }
        while s.hasSuffix("/") { s.removeLast() }
        if s.isEmpty || s.contains(where: { $0.isWhitespace }) { return nil }
        if !s.contains("://") {
            let hostPart = s.split(separator: "/", maxSplits: 1).first.map(String.init) ?? s
            let host = hostPart.split(separator: "@").last.map(String.init) ?? hostPart
            let bare = host.hasPrefix("[") ? host : (host.split(separator: ":").first.map(String.init) ?? host)
            s = (isLocal(bare) ? "http://" : "https://") + s
        }
        guard let c = URLComponents(string: s), let scheme = c.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let rawHost = c.host, !rawHost.isEmpty else { return nil }
        var host = rawHost.lowercased()
        if host.contains(":") && !host.hasPrefix("[") { host = "[\(host)]" }
        var segments = c.path.split(separator: "/").map(String.init).filter { !$0.isEmpty }
        while let last = segments.last, last == "app" || last == "rest" { segments.removeLast() }
        let defaultPort = scheme == "https" ? 443 : 80
        let port = c.port.flatMap { $0 == defaultPort ? nil : ":\($0)" } ?? ""
        let path = segments.isEmpty ? "" : "/" + segments.joined(separator: "/")
        return "\(scheme)://\(host)\(port)\(path)"
    }

    static func isLocal(_ host: String) -> Bool {
        let h = host.lowercased()
        if h == "localhost" || h.hasSuffix(".local") || h.hasSuffix(".lan") || h.hasSuffix(".home.arpa") || !h.contains(".") { return true }
        let parts = h.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4 else { return false }
        return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && (16...31).contains(parts[1])) || (parts[0] == 100 && (64...127).contains(parts[1])) // the last: Tailscale
    }

    /// The `subsonic-response` of a reply, or a NavidromeError when the server reports a failure.
    static func response(_ root: JSON?) throws -> JSON {
        guard let r = root?["subsonic-response"], r.object != nil else { throw NavidromeError.notAServer }
        if r["status"].string != "ok" {
            let code = r["error"]["code"].int ?? 0
            throw NavidromeError(code, NavidromeError.friendly(code, r["error"]["message"].string))
        }
        return r
    }

    // MARK: parsing

    /// The items under [key]; some servers send a lone item as an object.
    static func list(_ parent: JSON, _ key: String) -> [JSON] {
        let v = parent[key]
        if let a = v.array { return a.filter { $0.object != nil } }
        if v.object != nil { return [v] }
        return []
    }

    static func song(_ o: JSON, fingerprint fp: String) -> VideoItem? {
        guard let raw = o["id"].string, let id = NavidromeId.of(raw), o["isVideo"].bool != true,
              let title = o["title"].string ?? o["name"].string else { return nil }
        return VideoItem(
            id: id,
            title: title,
            channelName: o["artist"].string ?? o["displayArtist"].string ?? o["album"].string ?? "Unknown artist",
            channelId: nil,
            durationSec: o["duration"].int64 ?? -1,
            // Navidrome serves a song's own cover, else its album's; the id fallback keeps every song with an art ref.
            thumbnailUrl: NavidromeArt.ref(o["coverArt"].string ?? o["albumId"].string ?? raw, size: 600, fingerprint: fp)
        )
    }

    static func songs(_ parent: JSON, _ key: String, fingerprint fp: String) -> [VideoItem] {
        list(parent, key).compactMap { song($0, fingerprint: fp) }
    }

    static func album(_ o: JSON, fingerprint fp: String) -> NavidromeAlbum? {
        guard let id = o["id"].string, let name = o["name"].string ?? o["title"].string ?? o["album"].string else { return nil }
        return NavidromeAlbum(
            id: id, name: name,
            artist: o["artist"].string ?? o["displayArtist"].string ?? "",
            artistId: o["artistId"].string,
            year: o["year"].int.flatMap { $0 > 0 ? $0 : nil },
            songCount: o["songCount"].int ?? 0,
            durationSec: o["duration"].int64 ?? 0,
            coverUrl: NavidromeArt.ref(o["coverArt"].string ?? id, size: 400, fingerprint: fp)
        )
    }

    static func albums(_ parent: JSON, _ key: String, fingerprint fp: String) -> [NavidromeAlbum] {
        list(parent, key).compactMap { album($0, fingerprint: fp) }
    }

    static func artist(_ o: JSON, fingerprint fp: String) -> NavidromeArtist? {
        guard let id = o["id"].string, let name = o["name"].string else { return nil }
        let external = o["artistImageUrl"].string.flatMap { $0.lowercased().hasPrefix("https://") ? $0 : nil }
        return NavidromeArtist(
            id: id, name: name,
            albumCount: o["albumCount"].int ?? 0,
            coverUrl: NavidromeArt.ref(o["coverArt"].string, size: 300, fingerprint: fp) ?? external
                ?? NavidromeArt.ref(id, size: 300, fingerprint: fp)
        )
    }

    static func artists(_ parent: JSON, _ key: String, fingerprint fp: String) -> [NavidromeArtist] {
        list(parent, key).compactMap { artist($0, fingerprint: fp) }
    }

    static func indexedArtists(_ response: JSON, fingerprint fp: String) -> [NavidromeArtist] {
        list(response["artists"], "index").flatMap { artists($0, "artist", fingerprint: fp) }
    }

    static func playlist(_ o: JSON, fingerprint fp: String) -> NavidromePlaylist? {
        guard let id = o["id"].string, let name = o["name"].string else { return nil }
        return NavidromePlaylist(
            id: id, name: name,
            songCount: o["songCount"].int ?? 0,
            durationSec: o["duration"].int64 ?? 0,
            coverUrl: NavidromeArt.ref(o["coverArt"].string, size: 400, fingerprint: fp),
            owner: o["owner"].string
        )
    }

    static func playlists(_ parent: JSON, _ key: String, fingerprint fp: String) -> [NavidromePlaylist] {
        list(parent, key).compactMap { playlist($0, fingerprint: fp) }
    }
}

/// How a song streams for a quality setting. AVPlayer (and the hardware decoder the iPhone 6s relies on) is kept to
/// MP3 and AAC/ALAC: anything else (FLAC, Ogg, Opus, WMA…) is transcoded to MP3 by the server.
enum NavidromeStreamPlan: Equatable {
    case raw
    case mp3(kbps: Int)

    static let playableSuffixes: Set<String> = ["mp3", "m4a", "aac", "mp4", "m4b"]

    static func choose(suffix: String?, contentType: String?, bitRateKbps: Int, quality: AudioQuality) -> NavidromeStreamPlan {
        let mime = contentType?.lowercased() ?? ""
        let playable = suffix.map { playableSuffixes.contains($0.lowercased()) }
            ?? (!mime.isEmpty && AudioPicker.playable(mime))
        switch quality {
        case .dataSaver: return .mp3(kbps: 128)
        case .balanced: return playable && (bitRateKbps <= 0 || bitRateKbps <= 256) ? .raw : .mp3(kbps: 192)
        case .best: return playable ? .raw : .mp3(kbps: 320)
        }
    }
}

/// MD5 for Subsonic's token sign-in (the protocol requires it; it is not used for anything else). Pure Swift, so the
/// core builds on Linux without CryptoKit.
enum MD5 {
    private static let s: [UInt32] = [7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
                                      5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
                                      4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
                                      6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21]
    private static let k: [UInt32] = (0..<64).map { UInt32(truncatingIfNeeded: Int64(abs(sin(Double($0 + 1))) * 4294967296.0)) }

    static func digest(_ message: [UInt8]) -> [UInt8] {
        var a0: UInt32 = 0x67452301, b0: UInt32 = 0xefcdab89, c0: UInt32 = 0x98badcfe, d0: UInt32 = 0x10325476
        var msg = message
        let bitLength = UInt64(message.count) &* 8
        msg.append(0x80)
        while msg.count % 64 != 56 { msg.append(0) }
        for i in 0..<8 { msg.append(UInt8(truncatingIfNeeded: bitLength >> (8 * UInt64(i)))) }
        var m = [UInt32](repeating: 0, count: 16)
        for chunk in stride(from: 0, to: msg.count, by: 64) {
            for i in 0..<16 {
                let j = chunk + i * 4
                m[i] = UInt32(msg[j]) | UInt32(msg[j + 1]) << 8 | UInt32(msg[j + 2]) << 16 | UInt32(msg[j + 3]) << 24
            }
            var a = a0, b = b0, c = c0, d = d0
            for i in 0..<64 {
                var f: UInt32
                let g: Int
                switch i {
                case 0..<16: f = (b & c) | (~b & d); g = i
                case 16..<32: f = (d & b) | (~d & c); g = (5 * i + 1) % 16
                case 32..<48: f = b ^ c ^ d; g = (3 * i + 5) % 16
                default: f = c ^ (b | ~d); g = (7 * i) % 16
                }
                f = f &+ a &+ k[i] &+ m[g]
                a = d; d = c; c = b
                b = b &+ ((f << s[i]) | (f >> (32 - s[i])))
            }
            a0 = a0 &+ a; b0 = b0 &+ b; c0 = c0 &+ c; d0 = d0 &+ d
        }
        return [a0, b0, c0, d0].flatMap { v in (0..<4).map { UInt8(truncatingIfNeeded: v >> (8 * UInt32($0))) } }
    }

    static func hex(_ message: [UInt8]) -> String { toHex(digest(message)) }

    static func toHex(_ bytes: [UInt8]) -> String {
        let digits = Array("0123456789abcdef".utf8)
        var out = [UInt8]()
        out.reserveCapacity(bytes.count * 2)
        for b in bytes { out.append(digits[Int(b >> 4)]); out.append(digits[Int(b & 0x0f)]) }
        return String(decoding: out, as: UTF8.self)
    }
}
