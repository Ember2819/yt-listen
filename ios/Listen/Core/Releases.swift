import Foundation

/// GitHub Releases of a public repo (unauthenticated API). On iOS an update is an `.ipa` asset, installed through
/// TrollStore's URL scheme.
enum Releases {
    /// "owner/repo" or a github.com URL → normalised "owner/repo"; nil when it isn't one.
    static func parseRepo(_ input: String) -> String? {
        var s = input.trimmed()
        if s.isEmpty { return nil }
        for p in ["https://", "http://", "www."] where s.lowercased().hasPrefix(p) { s = String(s.dropFirst(p.count)) }
        if s.lowercased().hasPrefix("github.com/") { s = String(s.dropFirst("github.com/".count)) }
        let parts = s.split(separator: "/").map(String.init)
        guard parts.count >= 2 else { return nil }
        var repo = parts[1]
        if repo.hasSuffix(".git") { repo = String(repo.dropLast(4)) }
        let valid = Rx("^[A-Za-z0-9_.-]+$")
        guard valid.matches(parts[0]), valid.matches(repo) else { return nil }
        return "\(parts[0])/\(repo)"
    }

    /// Compares dotted versions with optional pre-release suffixes ("1.3.0" > "1.3.0-beta.2" > "1.2.9").
    static func compare(_ a: String, _ b: String) -> Int {
        func split(_ v: String) -> ([Int], String?) {
            var s = v.trimmed()
            if s.hasPrefix("v") || s.hasPrefix("V") { s.removeFirst() }
            let main = s.substringBefore("-")
            let pre = s.contains("-") ? s.substringAfter("-") : nil
            return (main.split(separator: ".").map { Int($0.filter(\.isNumber)) ?? 0 }, pre)
        }
        let (ma, pa) = split(a), (mb, pb) = split(b)
        for i in 0..<max(ma.count, mb.count) {
            let x = i < ma.count ? ma[i] : 0, y = i < mb.count ? mb[i] : 0
            if x != y { return x < y ? -1 : 1 }
        }
        switch (pa, pb) {
        case (nil, nil): return 0
        case (nil, _): return 1
        case (_, nil): return -1
        case let (x?, y?):
            let px = x.split(separator: ".").map(String.init), py = y.split(separator: ".").map(String.init)
            for i in 0..<max(px.count, py.count) {
                guard i < px.count else { return -1 }
                guard i < py.count else { return 1 }
                if let ix = Int(px[i]), let iy = Int(py[i]) { if ix != iy { return ix < iy ? -1 : 1 } } else if px[i] != py[i] { return px[i] < py[i] ? -1 : 1 }
            }
            return 0
        }
    }

    /// The newest release with an .ipa asset that is newer than [current]; nil when up to date.
    static func latest(repo: String, current: String, includePrereleases: Bool) async throws -> AppUpdate? {
        let r = try await Http.send(try Http.request("https://api.github.com/repos/\(repo)/releases?per_page=20",
                                                    headers: ["Accept": "application/vnd.github+json"]), session: Http.apiSession)
        if r.status == 404 { throw AppError("Repository not found") }
        if r.status == 403 { throw AppError("GitHub rate limit reached. Try again later.") }
        guard (200..<300).contains(r.status), let arr = JSON.parse(r.data)?.array else { throw HttpError.status(r.status, repo) }
        let iso = ISO8601DateFormatter()
        for rel in arr {
            if rel["draft"].bool == true { continue }
            if rel["prerelease"].bool == true && !includePrereleases { continue }
            guard let tag = rel["tag_name"].string else { continue }
            let assets = rel["assets"].array ?? []
            guard let ipa = assets.first(where: { ($0["name"].string ?? "").lowercased().hasSuffix(".ipa") }),
                  let url = ipa["browser_download_url"].string else { continue }
            let version = tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
            if compare(version, current) <= 0 { return nil }
            return AppUpdate(versionName: version, title: rel["name"].string ?? tag, notes: rel["body"].string ?? "",
                             publishedAt: rel["published_at"].string.flatMap { iso.date(from: $0) }, ipaUrl: url,
                             ipaSizeBytes: ipa["size"].int64 ?? 0, htmlUrl: rel["html_url"].string ?? "https://github.com/\(repo)/releases")
        }
        return nil
    }
}
