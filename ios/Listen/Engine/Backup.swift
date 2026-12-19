import Foundation

enum Backup {
    static func export(_ archive: LibraryArchive) throws -> URL {
        try archive.validate()
        let data = try Gzip.transform(JSONEncoder().encode(archive), writing: true)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("Library.listen")
        try data.write(to: url, options: .atomic)
        return url
    }

    static func read(_ url: URL) throws -> LibraryArchive {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let data = try file.read(upToCount: 16 * 1024 * 1024 + 1) ?? Data()
        let archive = try JSONDecoder().decode(LibraryArchive.self, from: Gzip.transform(data, writing: false))
        try archive.validate()
        return archive
    }
}
