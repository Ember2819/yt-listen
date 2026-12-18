import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Progressive audio transfers. URLSession spools each response to a temporary file, so a server
/// ignoring Range can't put a whole album in RAM. Only validated chunks advance the resume point.
struct AudioDownload {
    typealias Transfer = (URLRequest) async throws -> (URL, URLResponse)
    private let transfer: Transfer
    private let chunkSize: Int64
    private let retryDelay: UInt64

    init(chunkSize: Int64 = 2 * 1024 * 1024, retryDelay: UInt64 = 500_000_000,
         transfer: @escaping Transfer = { try await session.download(for: $0) }) {
        self.chunkSize = chunkSize
        self.retryDelay = retryDelay
        self.transfer = transfer
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 900
        config.urlCache = nil
        config.httpMaximumConnectionsPerHost = 3
        return URLSession(configuration: config)
    }()

    // Never persist signed URLs or headers. Unknown-length/transcoded tracks restart cleanly.
    private struct Identity: Codable, Equatable {
        let source: String
        let ext: String
        let bytes: Int64
        let bitrate: Int
    }

    static func metadata(_ file: URL) -> URL { file.appendingPathExtension("json") }

    static func discard(_ file: URL) {
        try? FileManager.default.removeItem(at: file)
        try? FileManager.default.removeItem(at: metadata(file))
    }

    func download(_ stream: ResolvedStream, to file: URL, wifiOnly: Bool,
                  progress: @Sendable (Double) async -> Void = { _ in }) async throws -> Int64 {
        guard let url = URL(string: stream.url), let host = url.host?.lowercased(),
              ["http", "https"].contains(url.scheme) else { throw HttpError.badUrl("audio") }
        let meta = Self.metadata(file)
        let key = Identity(source: stream.source, ext: stream.ext, bytes: stream.contentLength, bitrate: stream.bitrate)
        let previous = try? JSONDecoder().decode(Identity.self, from: Data(contentsOf: meta))
        var total = stream.contentLength
        let fm = FileManager.default
        if total <= 0 || previous != key || !fm.fileExists(atPath: file.path) {
            Self.discard(file)
            try Data().write(to: file)
            try JSONEncoder().encode(key).write(to: meta, options: .atomic)
        }
        let output = try FileHandle(forWritingTo: file)
        defer { try? output.close() }
        var offset = Int64(try output.seekToEnd())
        if total > 0 && offset > total {
            try output.truncate(atOffset: 0)
            offset = 0
        }

        // Googlevideo accepts a query range and returns a 200 for just those bytes. Preserve the
        // original escaping of the signed URL. Some hosts only support the standard Range header.
        var queryRange = total > 0 && (host == "googlevideo.com" || host.hasSuffix(".googlevideo.com"))
        var failures = 0
        while total <= 0 || offset < total {
            try Task.checkCancellation()
            let count = total > 0 ? min(chunkSize, total - offset) : chunkSize
            let range = "\(offset)-\(offset + count - 1)"
            var request = URLRequest(url: url)
            if queryRange {
                guard let ranged = URL(string: stream.url + (url.query == nil ? "?" : "&") + "range=" + range) else {
                    throw HttpError.badUrl("audio")
                }
                request.url = ranged
            } else {
                request.setValue("bytes=" + range, forHTTPHeaderField: "Range")
            }
            request.setValue(Http.browserUA, forHTTPHeaderField: "User-Agent")
            stream.headers.forEach { request.setValue($1, forHTTPHeaderField: $0) }
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            request.allowsCellularAccess = !wifiOnly
            #if !os(Linux)
            request.allowsExpensiveNetworkAccess = !wifiOnly
            #endif
            do {
                let (chunk, response) = try await transfer(request)
                defer { try? fm.removeItem(at: chunk) }
                try Task.checkCancellation()
                guard let http = response as? HTTPURLResponse else { throw AppError("Invalid audio response") }
                let status = http.statusCode
                let cr = http.value(forHTTPHeaderField: "Content-Range")
                if status == 416, offset > 0, total <= 0, cr == "bytes */\(offset)" { break }
                if queryRange && [400, 403, 416].contains(status) {
                    queryRange = false
                    continue
                }
                guard status == 200 || status == 206 else { throw HttpError.status(status, host) }
                let type = http.mimeType?.lowercased() ?? ""
                guard !type.hasPrefix("text/"), !type.contains("json"), !type.contains("xml"),
                      !type.contains("mpegurl") else { throw AppError("Source returned a page instead of audio") }
                let bytes = Int64(try chunk.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
                guard bytes > 0 else { throw AppError("Empty audio response") }
                let full = status == 200 && cr == nil && (!queryRange || bytes == total)
                if full {
                    guard total <= 0 || bytes == total else { throw AppError("Incomplete audio file") }
                    total = bytes
                    offset = 0
                } else if let cr = cr {
                    guard let m = Self.contentRange.first(cr), Int64(m.group(1)) == offset,
                          Int64(m.group(2)) == offset + bytes - 1, bytes <= count else {
                        throw AppError("Incorrect audio byte range")
                    }
                    if let length = Int64(m.group(3)) {
                        guard length >= offset + bytes, total <= 0 || total == length else { throw AppError("Audio size changed") }
                        total = length
                    }
                } else if !queryRange || bytes != count {
                    throw AppError("Incomplete audio range")
                }

                let input = try FileHandle(forReadingFrom: chunk)
                defer { try? input.close() }
                try output.seek(toOffset: UInt64(offset))
                do {
                    var copied: Int64 = 0
                    while let data = try input.read(upToCount: 64 * 1024), !data.isEmpty {
                        try Task.checkCancellation()
                        try output.write(contentsOf: data)
                        copied += Int64(data.count)
                    }
                    guard copied == bytes else { throw AppError("Incomplete audio file") }
                } catch {
                    try? output.truncate(atOffset: UInt64(offset))
                    throw error
                }
                offset += bytes
                failures = 0
                if total > 0 { await progress(Double(offset) / Double(total)) }
            } catch {
                try Task.checkCancellation()
                let temporary: Bool
                if case HttpError.status(let code, _) = error {
                    temporary = [408, 429, 500, 502, 503, 504].contains(code)
                } else {
                    temporary = ErrorText.isNetwork(error)
                }
                guard temporary, failures < 3 else { throw error }
                try await Task.sleep(nanoseconds: retryDelay << failures)
                failures += 1
            }
        }
        try Task.checkCancellation()
        guard offset > 0, total <= 0 || offset == total else { throw AppError("Incomplete audio file") }
        return offset
    }

    private static let contentRange = Rx(#"^bytes (\d+)-(\d+)/(\d+|\*)$"#, [.caseInsensitive])
}
