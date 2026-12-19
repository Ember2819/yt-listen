import Foundation
import zlib

enum Backup {
    static func export(_ archive: LibraryArchive) throws -> URL {
        try archive.validate()
        let data = try gzip(JSONEncoder().encode(archive), writing: true)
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
        let archive = try JSONDecoder().decode(LibraryArchive.self, from: gzip(data, writing: false))
        try archive.validate()
        return archive
    }

    static func gzip(_ input: Data, writing: Bool) throws -> Data {
        let invalid = CocoaError(.fileReadCorruptFile)
        guard !input.isEmpty, input.count <= (writing ? 24 : 16) * 1024 * 1024 else { throw invalid }
        var stream = z_stream()
        let size = Int32(MemoryLayout<z_stream>.size)
        let status = writing
            ? deflateInit2_(&stream, Z_DEFAULT_COMPRESSION, Z_DEFLATED, 31, 8, Z_DEFAULT_STRATEGY, ZLIB_VERSION, size)
            : inflateInit2_(&stream, 31, ZLIB_VERSION, size)
        guard status == Z_OK else { throw invalid }
        defer { if writing { deflateEnd(&stream) } else { inflateEnd(&stream) } }
        var output = Data(count: (writing ? 16 : 24) * 1024 * 1024 + 1)
        stream.avail_in = uInt(input.count)
        stream.avail_out = uInt(output.count)
        try input.withUnsafeBytes { (src: UnsafeRawBufferPointer) in
            try output.withUnsafeMutableBytes { (dst: UnsafeMutableRawBufferPointer) in
                stream.next_in = UnsafeMutablePointer(mutating: src.bindMemory(to: Bytef.self).baseAddress)
                stream.next_out = dst.bindMemory(to: Bytef.self).baseAddress
                let result = writing ? deflate(&stream, Z_FINISH) : inflate(&stream, Z_FINISH)
                guard result == Z_STREAM_END, stream.avail_in == 0, stream.avail_out > 0 else { throw invalid }
            }
        }
        output.count = Int(stream.total_out)
        return output
    }
}
