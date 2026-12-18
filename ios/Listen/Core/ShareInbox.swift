import Foundation

/// App and Share extension own separate processes. Each share gets one atomic, uniquely named
/// file so new arrivals can't overwrite a link the app is reading. Only the app removes files.
struct ShareInbox {
    let directory: URL

    #if os(iOS)
    static var shared: ShareInbox? {
        guard let group = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.dev.ytlisten") else { return nil }
        return ShareInbox(directory: group.appendingPathComponent("Library/Caches/Incoming", isDirectory: true))
    }
    #endif

    func send(_ text: String) throws {
        let bytes = Data(text.utf8)
        guard !bytes.isEmpty, bytes.count <= 128 * 1024 else { throw CocoaError(.fileWriteUnknown) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let name = "\(Int64(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString).txt"
        try bytes.write(to: directory.appendingPathComponent(name), options: .atomic)
    }

    func take() -> String? {
        let fm = FileManager.default
        let contents = (try? fm.contentsOfDirectory(atPath: directory.path)) ?? []
        for name in contents.sorted() where name.hasSuffix(".txt") {
            let file = directory.appendingPathComponent(name)
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            do { try fm.removeItem(at: file) } catch { continue }
            if !text.isEmpty { return text }
        }
        return nil
    }
}
