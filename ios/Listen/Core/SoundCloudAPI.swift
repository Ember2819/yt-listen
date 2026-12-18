import Foundation

/// SoundCloud's public web API (api-v2), with the client id its own web player uses. The id is shared by link
/// reading and streaming, kept across launches, and fetched again only when SoundCloud stops accepting it.
actor SoundCloudAPI {
    static let shared = SoundCloudAPI()

    private static let base = "https://api-v2.soundcloud.com"
    private static let storeKey = "soundcloud.clientId"
    private var clientId: String?
    private var pending: Task<String, Error>?

    init() {
        clientId = UserDefaults.standard.string(forKey: Self.storeKey)
    }

    /// GETs [pathOrUrl] (a path under api-v2, or a full api-v2 URL) as JSON. 404 throws [notFound].
    func json(_ pathOrUrl: String, notFound: String) async throws -> JSON {
        let r = try await get(pathOrUrl)
        if r.status == 404 { throw AppError(notFound) }
        guard (200..<300).contains(r.status) else { throw HttpError.status(r.status, Self.url(pathOrUrl, clientId: "…")) }
        guard let j = JSON.parse(r.data) else { throw HttpError.invalidJson }
        return j
    }

    /// One retry with a fresh client id when SoundCloud refuses the stored one.
    func get(_ pathOrUrl: String) async throws -> Http.Response {
        var id = try await ensureClientId()
        for attempt in 0..<2 {
            let req = try Http.request(Self.url(pathOrUrl, clientId: id), headers: ["Accept": "application/json"])
            let r = try await Http.send(req, session: Http.apiSession)
            guard (r.status == 401 || r.status == 403) && attempt == 0 else { return r }
            forget(id)
            id = try await ensureClientId()
        }
        throw HttpError.status(401, pathOrUrl) // not reached
    }

    static func url(_ pathOrUrl: String, clientId: String) -> String {
        let full = pathOrUrl.hasPrefix("https://") ? pathOrUrl : base + pathOrUrl
        return full + (full.contains("?") ? "&" : "?") + "client_id=" + clientId
    }

    private func forget(_ id: String) {
        guard clientId == id else { return }
        clientId = nil
        UserDefaults.standard.removeObject(forKey: Self.storeKey)
    }

    private func ensureClientId() async throws -> String {
        if let c = clientId { return c }
        if let p = pending { return try await p.value }
        let task = Task { try await Self.fetchClientId() }
        pending = task
        defer { pending = nil }
        let id = try await task.value
        clientId = id
        UserDefaults.standard.set(id, forKey: Self.storeKey)
        return id
    }

    private static let scriptSrc = Rx(#"<script[^>]+src="(https://a-v2\.sndcdn\.com/assets/[^"]+\.js)""#)
    private static let clientIdRx = Rx(#"client_id\s*[:=]\s*"([A-Za-z0-9]{32})""#)

    /// The client id is in one of the web player's scripts, usually one of the last.
    private static func fetchClientId() async throws -> String {
        let html = try await Http.getText("https://soundcloud.com/")
        for src in scriptSrc.all(html).map({ $0.group(1) }).reversed() {
            try Task.checkCancellation()
            if let js = try? await Http.getText(src), let m = clientIdRx.first(js) { return m.group(1) }
        }
        throw AppError("Couldn't reach SoundCloud.")
    }
}
