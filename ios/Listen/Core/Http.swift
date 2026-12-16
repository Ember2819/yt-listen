import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Shared HTTP plumbing. No personal data is ever sent; User-Agents are generic strings.
enum Http {
    /// Generic desktop Firefox UA, the same NewPipe uses for YouTube web requests.
    static let browserUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 45
        c.httpMaximumConnectionsPerHost = 6
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        return URLSession(configuration: c)
    }()

    /// Tighter timeouts for API backends (Piped / Invidious) so dead instances fail fast.
    static let apiSession: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 10
        c.timeoutIntervalForResource = 15
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        return URLSession(configuration: c)
    }()

    struct Response {
        var data: Data
        var status: Int
        var url: URL?
        var headers: [AnyHashable: Any]
        var text: String { String(decoding: data, as: UTF8.self) }
    }

    /// Runs [request] with cooperative cancellation. Never throws on HTTP status: callers decide.
    static func send(_ request: URLRequest, session: URLSession = Http.session) async throws -> Response {
        let box = TaskBox()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Response, Error>) in
                let task = session.dataTask(with: request) { data, response, error in
                    if let error = error {
                        cont.resume(throwing: error)
                        return
                    }
                    let http = response as? HTTPURLResponse
                    cont.resume(returning: Response(data: data ?? Data(), status: http?.statusCode ?? 0, url: http?.url, headers: http?.allHeaderFields ?? [:]))
                }
                box.set(task)
                task.resume()
            }
        } onCancel: {
            box.cancel()
        }
    }

    static func request(_ url: String, method: String = "GET", headers: [String: String] = [:], body: Data? = nil, timeout: TimeInterval? = nil) throws -> URLRequest {
        guard let u = URL(string: url) else { throw HttpError.badUrl(url) }
        var r = URLRequest(url: u)
        r.httpMethod = method
        r.setValue(browserUA, forHTTPHeaderField: "User-Agent")
        for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
        r.httpBody = body
        if let t = timeout { r.timeoutInterval = t }
        return r
    }

    /// GETs [url]; throws on non-2xx.
    static func get(_ url: String, headers: [String: String] = [:], session: URLSession = Http.session) async throws -> Response {
        let r = try await send(try request(url, headers: headers), session: session)
        guard (200..<300).contains(r.status) else { throw HttpError.status(r.status, url) }
        return r
    }

    static func getText(_ url: String, headers: [String: String] = [:]) async throws -> String {
        try await get(url, headers: headers).text
    }

    static func getJson(_ url: String, headers: [String: String] = [:], session: URLSession = Http.apiSession) async throws -> JSON {
        var h = headers
        if h["Accept"] == nil { h["Accept"] = "application/json" }
        let r = try await get(url, headers: h, session: session)
        guard let j = JSON.parse(r.data) else { throw HttpError.invalidJson }
        return j
    }

    static func postJson(_ url: String, body: [String: Any], headers: [String: String] = [:], session: URLSession = Http.session) async throws -> JSON {
        var h = headers
        h["Content-Type"] = "application/json"
        let data = try JSONSerialization.data(withJSONObject: body)
        let r = try await send(try request(url, method: "POST", headers: h, body: data), session: session)
        guard (200..<300).contains(r.status) else { throw HttpError.status(r.status, url) }
        guard let j = JSON.parse(r.data) else { throw HttpError.invalidJson }
        return j
    }

    static func encode(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }
}

private final class TaskBox: @unchecked Sendable {
    private let lock = NSLock()
    private var task: URLSessionTask?
    private var cancelled = false

    func set(_ t: URLSessionTask) {
        lock.lock(); defer { lock.unlock() }
        task = t
        if cancelled { t.cancel() }
    }

    func cancel() {
        lock.lock(); defer { lock.unlock() }
        cancelled = true
        task?.cancel()
    }
}

enum HttpError: Error, LocalizedError {
    case status(Int, String)
    case badUrl(String)
    case invalidJson
    case timeout

    var errorDescription: String? {
        switch self {
        case .status(let c, _): return "HTTP \(c)"
        case .badUrl: return "Bad address"
        case .invalidJson: return "Invalid response"
        case .timeout: return "timeout"
        }
    }
}

/// A user-readable failure.
struct AppError: Error, LocalizedError {
    var message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// Thrown when every backend failed. [message] is user-readable.
struct AllSourcesFailed: Error, LocalizedError {
    var message: String
    var failures: [(String, Error)]
    var errorDescription: String? { message }
    var isNetworkOnly: Bool { !failures.isEmpty && failures.allSatisfy { ErrorText.isNetwork($0.1) } }
}

/// Turns errors into short strings users can read ("HTTP 403", "timeout", "no connection"…).
enum ErrorText {
    static func isNetwork(_ e: Error) -> Bool {
        if case HttpError.timeout = e { return true }
        if let f = e as? AllSourcesFailed { return f.isNetworkOnly }
        let ns = e as NSError
        guard ns.domain == NSURLErrorDomain else { return false }
        return [NSURLErrorNotConnectedToInternet, NSURLErrorTimedOut, NSURLErrorCannotFindHost, NSURLErrorCannotConnectToHost,
                NSURLErrorNetworkConnectionLost, NSURLErrorDNSLookupFailed, NSURLErrorDataNotAllowed, NSURLErrorInternationalRoamingOff]
            .contains(ns.code)
    }

    static func short(_ e: Error) -> String {
        if let h = e as? HttpError { return h.errorDescription ?? "error" }
        if let a = e as? AppError { return a.message }
        if let f = e as? AllSourcesFailed { return f.message }
        let ns = e as NSError
        if ns.domain == NSURLErrorDomain {
            switch ns.code {
            case NSURLErrorTimedOut: return "timeout"
            case NSURLErrorNotConnectedToInternet, NSURLErrorDataNotAllowed: return "no connection"
            case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed: return "no connection"
            case NSURLErrorCannotConnectToHost, NSURLErrorNetworkConnectionLost: return "unreachable"
            case NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasBadDate: return "TLS error"
            case NSURLErrorCancelled: return "cancelled"
            default: break
            }
        }
        let msg = (e as? LocalizedError)?.errorDescription ?? ns.localizedDescription
        let line = msg.split(separator: "\n").first.map(String.init) ?? msg
        return String(line.prefix(90))
    }

    /// A message for the UI.
    static func describe(_ e: Error) -> String {
        if isNetwork(e) && !(e is AllSourcesFailed) { return "No internet connection" }
        return short(e)
    }
}

/// Runs [op] with a deadline; throws HttpError.timeout when it runs over.
func withTimeout<T>(_ seconds: Double, _ op: @escaping () async throws -> T) async throws -> T {
    try await withThrowingTaskGroup(of: T.self) { group in
        group.addTask { try await op() }
        group.addTask {
            try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            throw HttpError.timeout
        }
        defer { group.cancelAll() }
        guard let first = try await group.next() else { throw HttpError.timeout }
        return first
    }
}

// MARK: - Regex helpers (NSRegularExpression; Swift Regex needs iOS 16)

struct Rx {
    let re: NSRegularExpression

    init(_ pattern: String, _ options: NSRegularExpression.Options = []) {
        // Patterns are compile-time constants; a bad one is a programming error.
        re = try! NSRegularExpression(pattern: pattern, options: options)
    }

    struct Match {
        let range: NSRange
        let groups: [String?]
        var value: String { groups[0] ?? "" }
        func group(_ i: Int) -> String { i < groups.count ? (groups[i] ?? "") : "" }
        var start: Int { range.location }
    }

    func matches(_ s: String) -> Bool {
        re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }

    func first(_ s: String, from: Int = 0) -> Match? {
        let ns = s as NSString
        guard from <= ns.length, let m = re.firstMatch(in: s, range: NSRange(location: from, length: ns.length - from)) else { return nil }
        return Rx.convert(m, ns)
    }

    func all(_ s: String) -> [Match] {
        let ns = s as NSString
        return re.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { Rx.convert($0, ns) }
    }

    func replace(_ s: String, with template: String = "") -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: template)
    }

    func split(_ s: String) -> [String] {
        let ns = s as NSString
        var out: [String] = []
        var last = 0
        for m in re.matches(in: s, range: NSRange(location: 0, length: ns.length)) {
            out.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
            last = m.range.location + m.range.length
        }
        out.append(ns.substring(from: last))
        return out
    }

    private static func convert(_ m: NSTextCheckingResult, _ ns: NSString) -> Match {
        var groups: [String?] = []
        for i in 0..<m.numberOfRanges {
            let r = m.range(at: i)
            groups.append(r.location == NSNotFound ? nil : ns.substring(with: r))
        }
        return Match(range: m.range, groups: groups)
    }
}

extension String {
    func trimmed() -> String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var nilIfBlank: String? { trimmed().isEmpty ? nil : self }

    func trimTrailing(_ chars: String) -> String {
        var s = self
        while let last = s.last, chars.contains(last) { s.removeLast() }
        return s
    }

    func substringAfter(_ sep: String) -> String {
        guard let r = range(of: sep) else { return self }
        return String(self[r.upperBound...])
    }

    func substringBefore(_ sep: String) -> String {
        guard let r = range(of: sep) else { return self }
        return String(self[..<r.lowerBound])
    }

    func substringAfterLast(_ sep: String) -> String {
        guard let r = range(of: sep, options: .backwards) else { return self }
        return String(self[r.upperBound...])
    }
}

extension Substring {
    func trimmed() -> String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
