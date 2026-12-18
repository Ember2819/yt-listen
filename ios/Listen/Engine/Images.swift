import UIKit
import ImageIO
import SwiftUI

/// Thumbnails and avatars: memory cache (decoded, downsampled to the size they're shown at), disk cache of the
/// original bytes, and request de-duplication. Downloaded tracks keep their artwork in Application Support so
/// it shows offline forever.
final class ImageLoader: @unchecked Sendable {
    static let shared = ImageLoader()

    private let memory = NSCache<NSString, UIImage>()
    private let lock = NSLock()
    private var inflight: [String: Task<Data?, Never>] = [:]
    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 15
        c.httpMaximumConnectionsPerHost = 4
        c.urlCache = nil
        return URLSession(configuration: c)
    }()

    init() {
        memory.totalCostLimit = 24 * 1024 * 1024
        NotificationCenter.default.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: nil) { [weak self] _ in
            self?.memory.removeAllObjects()
        }
    }

    private func diskURL(_ url: String) -> URL {
        var h: UInt64 = 1469598103934665603
        for b in url.utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
        return Paths.caches.appendingPathComponent(String(h, radix: 36))
    }

    /// A cached image, without any I/O. Used to show artwork on the first frame.
    func cached(_ url: String, pixels: Int) -> UIImage? {
        memory.object(forKey: "\(pixels)|\(url)" as NSString)
    }

    func image(_ url: String, pixels: Int, trackId: String? = nil) async -> UIImage? {
        let key = "\(pixels)|\(url)" as NSString
        if let m = memory.object(forKey: key) { return m }
        guard !Task.isCancelled, let data = await data(url, trackId: trackId), !Task.isCancelled else { return nil }
        let img = await Task.detached(priority: .userInitiated) { ImageLoader.downsample(data, maxPixels: pixels) }.value
        if let i = img { memory.setObject(i, forKey: key, cost: Int(i.size.width * i.size.height * i.scale * i.scale * 4)) }
        return img
    }

    func data(_ url: String, trackId: String? = nil) async -> Data? {
        if let id = trackId, let d = try? Data(contentsOf: Paths.artworkFile(id)) { return d }
        let disk = diskURL(url)
        if let d = try? Data(contentsOf: disk) { return d }
        if url.hasPrefix("demo:") { return nil }
        let task: Task<Data?, Never> = lock.locked {
            if let t = inflight[url] { return t }
            let t = Task<Data?, Never> {
                let address: URL?
                if NavidromeClient.isArtRef(url) { address = await NavidromeClient.shared.artURL(url) }
                else { address = URL(string: url) }
                guard let u = address else { return nil }
                var req = URLRequest(url: u)
                req.setValue(Http.browserUA, forHTTPHeaderField: "User-Agent")
                guard let (d, r) = try? await self.session.dataCompat(for: req), (r as? HTTPURLResponse)?.statusCode == 200, !d.isEmpty else { return nil }
                try? d.write(to: disk, options: .atomic)
                return d
            }
            inflight[url] = t
            return t
        }
        let d = await task.value
        lock.locked { inflight[url] = nil }
        return d
    }

    /// Keeps a downloaded track's artwork for offline use.
    func keepArtwork(_ url: String?, for id: String) async {
        guard let u = url, let d = await data(u) else { return }
        // Store a modest square-ish version: enough for the lock screen, small on disk.
        if let img = ImageLoader.downsample(d, maxPixels: 640), let jpg = img.jpegData(compressionQuality: 0.85) {
            try? jpg.write(to: Paths.artworkFile(id), options: .atomic)
        } else {
            try? d.write(to: Paths.artworkFile(id), options: .atomic)
        }
    }

    static func downsample(_ data: Data, maxPixels: Int) -> UIImage? {
        let opts = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let src = CGImageSourceCreateWithData(data as CFData, opts) else { return nil }
        let thumbOpts = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixels,
        ] as CFDictionary
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, thumbOpts) else { return nil }
        return UIImage(cgImage: cg)
    }

    /// YouTube's 4:3 thumbnails of 16:9 videos carry black bars; crop them so artwork fills its frame.
    static func cropLetterbox(_ img: UIImage) -> UIImage {
        guard let cg = img.cgImage else { return img }
        let w = cg.width, h = cg.height
        guard w > 0, h > 0, abs(Double(w) / Double(h) - 4.0 / 3.0) < 0.05 else { return img }
        // Check that the top band is (nearly) black before cropping.
        let band = Int(Double(h) * 0.125)
        guard band > 2, ImageLoader.isDark(cg, rect: CGRect(x: 0, y: 1, width: w, height: max(1, band - 3))) else { return img }
        guard let cropped = cg.cropping(to: CGRect(x: 0, y: band, width: w, height: h - 2 * band)) else { return img }
        return UIImage(cgImage: cropped, scale: img.scale, orientation: img.imageOrientation)
    }

    private static func isDark(_ cg: CGImage, rect: CGRect) -> Bool {
        guard let part = cg.cropping(to: rect) else { return false }
        return averageColor(part).map { $0.r + $0.g + $0.b < 0.09 } ?? false
    }

    struct RGB: Equatable { var r: Double; var g: Double; var b: Double }

    static func averageColor(_ cg: CGImage) -> RGB? {
        var px = [UInt8](repeating: 0, count: 4)
        guard let ctx = CGContext(data: &px, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        ctx.interpolationQuality = .medium
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        return RGB(r: Double(px[0]) / 255, g: Double(px[1]) / 255, b: Double(px[2]) / 255)
    }

    /// A few representative colors of an image (average of each quadrant + overall), for the Now Playing backdrop.
    static func palette(_ img: UIImage) -> [RGB] {
        guard let cg = img.cgImage else { return [] }
        let w = cg.width, h = cg.height
        var out: [RGB] = []
        if let all = averageColor(cg) { out.append(all) }
        for (x, y) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
            if let part = cg.cropping(to: CGRect(x: x * w / 2, y: y * h / 2, width: w / 2, height: h / 2)), let c = averageColor(part) { out.append(c) }
        }
        return out
    }
}

extension URLSession {
    /// `data(for:)` that also works on iOS 15.0 (where the async variant exists but this keeps one code path).
    func dataCompat(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await withCheckedThrowingContinuation { cont in
            dataTask(with: request) { d, r, e in
                if let e = e { cont.resume(throwing: e) } else { cont.resume(returning: (d ?? Data(), r ?? URLResponse())) }
            }.resume()
        }
    }
}

/// A remote image that loads off the main thread, sized to its frame. Shows [placeholder] until ready.
struct RemoteImage: View {
    let url: String?
    var trackId: String? = nil
    var pixels: Int = 240
    var crop: Bool = true
    @State var image: UIImage?
    @State var loadedKey: String?

    var body: some View {
        ZStack {
            if let img = image {
                Image(uiImage: img).resizable().scaledToFill()
            } else {
                ArtPlaceholder(seed: trackId ?? url ?? "")
            }
        }
        .task(id: key) { await load() }
    }

    private var key: String { "\(pixels)|\(trackId ?? "")|\(url ?? "")" }

    private func load() async {
        if loadedKey == key, image != nil { return }
        guard let u = url else { image = nil; return }
        if u.hasPrefix("demo:") { image = DemoArt.image(u, pixels: pixels); loadedKey = key; return }
        if let c = ImageLoader.shared.cached(u, pixels: pixels) { image = c; loadedKey = key; return }
        let img = await ImageLoader.shared.image(u, pixels: pixels, trackId: trackId)
        if Task.isCancelled { return }
        let shown = img.map { crop ? ImageLoader.cropLetterbox($0) : $0 }
        withAnimation(.easeOut(duration: 0.18)) { image = shown }
        loadedKey = key
    }
}

/// Quiet placeholder: a flat surface with a faint mark, never a spinner.
struct ArtPlaceholder: View {
    let seed: String
    @EnvironmentObject var theme: Theme

    var body: some View {
        ZStack {
            theme.colors.high
            ShapeMark(seed: seed).fill(theme.colors.hairlineStrong.opacity(0.6)).padding(18).frame(maxWidth: 60, maxHeight: 60)
        }
    }
}
