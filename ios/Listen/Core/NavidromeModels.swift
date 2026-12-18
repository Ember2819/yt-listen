import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// The listener's own Navidrome (or any Subsonic) server, ported from the Android app's core/Models.kt,
// core/ServerMix.kt and extract/Navidrome.kt. Foundation-only, so it builds and tests on Linux.

/// Ids of songs streamed from the listener's Navidrome server: `nd.<song id>`. Server ids are letters, digits, `_`
/// and `-`, so they never collide with YouTube's (no dot) and are safe in file names (`nd.<id>.mp3`).
enum NavidromeId {
    static let prefix = "nd."

    /// The id of a server song, or nil when [songId] can't make a safe one.
    static func of(_ songId: String) -> String? { isSafe(songId) ? prefix + songId : nil }

    static func isSong(_ id: String) -> Bool { songId(id) != nil }

    /// The server's own id of the song, or nil when [id] isn't a Navidrome song's.
    static func songId(_ id: String) -> String? {
        guard id.hasPrefix(prefix) else { return nil }
        let s = String(id.dropFirst(prefix.count))
        return isSafe(s) ? s : nil
    }

    /// Songs on a private server have no public page to share.
    static func isShareable(_ id: String) -> Bool { !isSong(id) }

    private static func isSafe(_ s: String) -> Bool {
        let u = s.utf8
        guard (1...120).contains(u.count) else { return false }
        return u.allSatisfy { b in
            (b >= 48 && b <= 57) || (b >= 65 && b <= 90) || (b >= 97 && b <= 122) || b == 95 || b == 45 // 0-9 A-Z a-z _ -
        }
    }
}

/// A server the app is signed in to. [name] is what to call it: its host.
struct NavidromeServer: Hashable, Codable {
    var url: String
    var user: String
    var name: String
}

/// An album on the server. [coverUrl] is an art reference (`nd-art:`), never a signed address.
struct NavidromeAlbum: Hashable, Identifiable {
    var id: String
    var name: String
    var artist: String
    var artistId: String?
    var year: Int?
    var songCount: Int
    var durationSec: Int64
    var coverUrl: String?
}

struct NavidromeArtist: Hashable, Identifiable {
    var id: String
    var name: String
    var albumCount: Int
    var coverUrl: String?
}

struct NavidromePlaylist: Hashable, Identifiable {
    var id: String
    var name: String
    var songCount: Int
    var durationSec: Int64
    var coverUrl: String?
    var owner: String?
}

/// What an album, artist, playlist or mix holds. Songs are VideoItems with NavidromeIds, ready to play.
struct NavidromeCollection: Equatable {
    var name: String
    var subtitle: String
    var coverUrl: String?
    var songs: [VideoItem]
    /// An artist's albums; empty for albums, playlists and mixes.
    var albums: [NavidromeAlbum] = []
}

struct NavidromeSearchResults: Equatable {
    var artists: [NavidromeArtist] = []
    var albums: [NavidromeAlbum] = []
    var songs: [VideoItem] = []
    var isEmpty: Bool { artists.isEmpty && albums.isEmpty && songs.isEmpty }
}

/// How to list the server's albums; [api] is the Subsonic name.
enum NavidromeAlbumSort: String, CaseIterable, Hashable {
    case newest, recent, frequent, random, name

    var label: String {
        switch self {
        case .newest: return "Recently added"
        case .recent: return "Recently played"
        case .frequent: return "Most played"
        case .random: return "Random"
        case .name: return "A\u{2013}Z"
        }
    }

    var api: String { self == .name ? "alphabeticalByName" : rawValue }
}

/// Mixes built on the phone from the server's own lists. Nothing is written to the server until one is saved.
enum NavidromeMix: String, CaseIterable, Hashable {
    case random, onRepeat, fresh, starred

    var title: String {
        switch self {
        case .random: return "Random mix"
        case .onRepeat: return "On repeat"
        case .fresh: return "Fresh finds"
        case .starred: return "Starred mix"
        }
    }

    var description: String {
        switch self {
        case .random: return "Across your library"
        case .onRepeat: return "Your most played albums"
        case .fresh: return "Recently added albums"
        case .starred: return "Songs you\u{2019}ve starred"
        }
    }

    var empty: String {
        switch self {
        case .random: return "Add songs to your server to make a mix."
        case .onRepeat: return "Play a few albums on your server to start this mix."
        case .fresh: return "Add some albums to your server to start this mix."
        case .starred: return "Star some songs on Navidrome to start this mix."
        }
    }

    static let size = 25

    /// Deals songs from the pools (albums, lists) in rounds, then spaces out artists where there's a choice.
    static func sequence<R: RandomNumberGenerator>(_ sources: [[VideoItem]], using rng: inout R) -> [VideoItem] {
        var pools: [[VideoItem]] = sources
            .map { $0.filter { NavidromeId.isSong($0.id) }.shuffled(using: &rng) }
            .filter { !$0.isEmpty }
        pools.shuffle(using: &rng)
        var seen = Set<String>()
        var unique: [VideoItem] = []
        var cursor = Array(repeating: 0, count: pools.count)
        var left = true
        while unique.count < size * 2 && left {
            left = false
            for p in pools.indices where cursor[p] < pools[p].count {
                let song = pools[p][cursor[p]]
                cursor[p] += 1
                if cursor[p] < pools[p].count { left = true }
                if seen.insert(song.id).inserted { unique.append(song) }
            }
        }
        var out: [VideoItem] = []
        out.reserveCapacity(size)
        while !unique.isEmpty && out.count < size {
            let previous = out.last?.channelName.lowercased()
            let next = unique.firstIndex { $0.channelName.lowercased() != previous } ?? 0
            out.append(unique.remove(at: next))
        }
        return out
    }

    static func sequence(_ sources: [[VideoItem]]) -> [VideoItem] {
        var rng = SystemRandomNumberGenerator()
        return sequence(sources, using: &rng)
    }
}

/// What the server answered with, or what went wrong reaching it, in words for the listener. Never carries an address.
struct NavidromeError: Error, LocalizedError, Equatable {
    /// Subsonic's code: 40 wrong sign-in, 41 no token sign-in, 50 not allowed, 70 not found; 0 otherwise.
    var code: Int
    var message: String

    init(_ code: Int, _ message: String) { self.code = code; self.message = message }

    var errorDescription: String? { message }

    static let notSignedIn = NavidromeError(0, "Not signed in to a Navidrome server")
    static let notAServer = NavidromeError(0, "No Navidrome or Subsonic server at that address")
    static let serverChanged = NavidromeError(0, "The server changed. Open the mix again.")

    static func friendly(_ code: Int, _ message: String?) -> String {
        switch code {
        case 40: return "Wrong username or password"
        case 41: return "The server doesn't accept token sign-in"
        case 50: return "This account isn't allowed to do that"
        case 70: return "The server doesn't have that any more"
        default: return message?.trimmed().isEmpty == false ? message! : "The server reported an error (\(code))"
        }
    }

    /// What went wrong talking to the server, for the UI.
    static func describe(_ error: Error) -> String {
        if let e = error as? NavidromeError { return e.message }
        if case HttpError.timeout = error { return "The server took too long to answer." }
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain {
            switch ns.code {
            case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed:
                return "Couldn't find that server. Check the address and your connection."
            case NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasBadDate,
                 NSURLErrorServerCertificateNotYetValid, NSURLErrorServerCertificateHasUnknownRoot, NSURLErrorClientCertificateRejected:
                return "Couldn't connect securely. If the server has no HTTPS, start the address with http://."
            case NSURLErrorTimedOut:
                return "The server took too long to answer."
            case NSURLErrorCannotConnectToHost, NSURLErrorNetworkConnectionLost:
                return "The server didn't answer. Is it running, and reachable from this network?"
            case NSURLErrorNotConnectedToInternet, NSURLErrorDataNotAllowed, NSURLErrorInternationalRoamingOff:
                return "No internet connection"
            case -1022: // NSURLErrorAppTransportSecurityRequiresSecureConnection
                return "This app can't use plain http:// for that address. Use the server's https:// address."
            case NSURLErrorCancelled:
                return "Cancelled"
            default: break
            }
        }
        return ErrorText.short(error)
    }
}
