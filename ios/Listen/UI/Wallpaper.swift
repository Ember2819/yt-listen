import SwiftUI
import UIKit
import PhotosUI
import ImageIO
import UniformTypeIdentifiers

/// The app's wallpaper: the user's own photo (a bounded copy kept in private storage) or a built-in picture, blurred
/// off the main thread into one small bitmap. On screen it is a single scaled image under a theme scrim, so it costs
/// next to nothing while scrolling. Ported from the Android app's ui/theme/Wallpaper.kt.
@MainActor
final class WallpaperStore: ObservableObject {
    static let shared = WallpaperStore()

    /// The saved photo, at most [WallpaperBlur.maxPixels] on its long side. Nil when there is none.
    @Published private(set) var photo: UIImage?
    /// Importing or removing a photo.
    @Published private(set) var busy = false
    /// The background to draw, already blurred. Nil means the theme background shows through.
    @Published private(set) var image: UIImage?
    /// The blur amount while the slider is held; it is saved to settings only on release.
    @Published var previewBlur: Double? { didSet { if previewBlur != oldValue { refresh() } } }

    private var loaded = false
    private var photoVersion = 0
    private var requested: (style: WallpaperStyle, blur: Double)?
    private var shownKey: RenderKey?
    private var pendingKey: RenderKey?
    private let worker = DispatchQueue(label: "wallpaper", qos: .userInitiated)
    private let latest = Generation()

    private struct RenderKey: Equatable {
        var style: WallpaperStyle
        var photoVersion: Int
        var radius: Int
    }

    init() {
        let url = Self.fileURL
        worker.async { [weak self] in
            let saved = (try? Data(contentsOf: url)).flatMap(UIImage.init(data:))
            Task { @MainActor in self?.finishLoading(saved) }
        }
    }

    private func finishLoading(_ saved: UIImage?) {
        if !loaded { setPhoto(saved) }
        loaded = true
        refresh()
    }

    /// Called by [WallpaperBackground] whenever the saved style or blur changes.
    func show(style: WallpaperStyle, blur: Double) {
        if let r = requested, r.style == style, r.blur == blur { return }
        requested = (style, blur)
        refresh()
    }

    /// The style actually showing: PHOTO with no photo saved shows nothing.
    func effective(_ style: WallpaperStyle) -> WallpaperStyle { style == .photo && photo == nil && loaded ? .none : style }

    private func setPhoto(_ p: UIImage?) {
        photo = p
        photoVersion += 1
    }

    private func refresh() {
        guard let r = requested else { return }
        let amount = previewBlur ?? r.blur
        let source: CGImage?
        switch r.style {
        case .none:
            source = nil
        case .photo:
            guard loaded else { return }
            source = photo?.cgImage
        default:
            source = nil
        }
        if r.style == .none || (r.style == .photo && source == nil) {
            latest.bump()
            shownKey = nil
            pendingKey = nil
            if image != nil { image = nil }
            return
        }
        let shortSide = source.map { min($0.width, $0.height) } ?? WallpaperBlur.maxPixels
        let key = RenderKey(style: r.style, photoVersion: r.style == .photo ? photoVersion : 0,
                            radius: WallpaperBlur.radius(shortSide: shortSide, amount: amount))
        if key == pendingKey || (pendingKey == nil && key == shownKey) { return }
        pendingKey = key
        let generation = latest.bump()
        let latest = self.latest
        // One worker: queued steps of a slider drag are skipped once a newer one arrives.
        worker.async { [weak self] in
            guard latest.isCurrent(generation) else { return }
            let base = source ?? WallpaperPresets.image(key.style, width: WallpaperBlur.maxPixels)?.cgImage
            guard let result = base.flatMap({ key.radius == 0 ? $0 : Self.blurred($0, radius: key.radius) }) else {
                Task { @MainActor in self?.finishRender(nil, key: key, generation: generation) }
                return
            }
            guard latest.isCurrent(generation) else { return }
            let ui = UIImage(cgImage: result)
            Task { @MainActor in self?.finishRender(ui, key: key, generation: generation) }
        }
    }

    private func finishRender(_ ui: UIImage?, key: RenderKey, generation: Int) {
        guard latest.isCurrent(generation) else { return }
        image = ui
        shownKey = ui == nil ? nil : key
        pendingKey = nil
    }

    // MARK: Import

    /// Keeps an orientation-correct copy, no larger than needed, and replaces the old one atomically so a failed
    /// import leaves the previous photo in place.
    func replace(with provider: NSItemProvider) async throws {
        busy = true
        defer { busy = false }
        let data = try await Self.downsampledPNG(provider)
        let url = Self.fileURL
        let image: UIImage = try await withCheckedThrowingContinuation { cont in
            worker.async {
                do {
                    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try data.write(to: url, options: .atomic)
                    var u = url
                    var values = URLResourceValues()
                    values.isExcludedFromBackup = true
                    try? u.setResourceValues(values)
                    guard let img = UIImage(data: data) else { throw WallpaperError.unreadable }
                    cont.resume(returning: img)
                } catch {
                    cont.resume(throwing: error)
                }
            }
        }
        loaded = true
        setPhoto(image)
        refresh()
    }

    func removePhoto() {
        let url = Self.fileURL
        worker.async { try? FileManager.default.removeItem(at: url) }
        loaded = true
        setPhoto(nil)
        refresh()
    }

    enum WallpaperError: LocalizedError {
        case unreadable
        var errorDescription: String? { "Couldn\u{2019}t open that image. Try another photo." }
    }

    nonisolated private static var fileURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return dir.appendingPathComponent("wallpaper.png")
    }

    nonisolated private static func downsampledPNG(_ provider: NSItemProvider) async throws -> Data {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Data, Error>) in
            // A file representation lets ImageIO decode straight to the small size, without the full photo in memory.
            provider.loadFileRepresentation(forTypeIdentifier: UTType.image.identifier) { url, _ in
                if let url = url, let data = downsample(url) {
                    cont.resume(returning: data)
                    return
                }
                provider.loadObject(ofClass: UIImage.self) { object, _ in
                    guard let img = object as? UIImage, let data = downsample(img) else {
                        cont.resume(throwing: WallpaperError.unreadable)
                        return
                    }
                    cont.resume(returning: data)
                }
            }
        }
    }

    nonisolated private static func downsample(_ url: URL) -> Data? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
              let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceShouldCacheImmediately: true,
                  kCGImageSourceThumbnailMaxPixelSize: WallpaperBlur.maxPixels,
              ] as CFDictionary) else { return nil }
        return opaque(cg).flatMap { UIImage(cgImage: $0).pngData() }
    }

    nonisolated private static func downsample(_ img: UIImage) -> Data? {
        let longest = max(img.size.width * img.scale, img.size.height * img.scale)
        guard longest > 0 else { return nil }
        let k = min(1, CGFloat(WallpaperBlur.maxPixels) / longest)
        let size = CGSize(width: max(1, (img.size.width * img.scale * k).rounded()), height: max(1, (img.size.height * img.scale * k).rounded()))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in img.draw(in: CGRect(origin: .zero, size: size)) }.pngData()
    }

    /// Flattens onto black, as the blur treats every pixel as opaque.
    nonisolated private static func opaque(_ cg: CGImage) -> CGImage? {
        withPixels(cg) { _, _, _ in }
    }

    nonisolated private static func blurred(_ cg: CGImage, radius: Int) -> CGImage? {
        withPixels(cg) { px, w, h in WallpaperBlur.blur(&px, width: w, height: h, radius: radius) }
    }

    /// Draws [cg] into 0xAARRGGBB words (BGRA in memory), lets [change] edit them and makes an image of the result.
    nonisolated private static func withPixels(_ cg: CGImage, _ change: (inout [UInt32], Int, Int) -> Void) -> CGImage? {
        let w = cg.width, h = cg.height
        guard w > 0, h > 0 else { return nil }
        var px = [UInt32](repeating: 0xFF00_0000, count: w * h)
        let info = CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        let space = CGColorSpaceCreateDeviceRGB()
        let drawn: Bool = px.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: space, bitmapInfo: info) else { return false }
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard drawn else { return nil }
        change(&px, w, h)
        return px.withUnsafeMutableBytes { buf in
            CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                      space: space, bitmapInfo: info)?.makeImage()
        }
    }
}

/// A counter shared with the worker queue, so stale renders are dropped without touching the main actor.
private final class Generation: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    @discardableResult func bump() -> Int { lock.lock(); defer { lock.unlock() }; value += 1; return value }
    func isCurrent(_ v: Int) -> Bool { lock.lock(); defer { lock.unlock() }; return value == v }
}

// MARK: - Background

/// The wallpaper with its theme scrim, for the root to place over the base backdrop and under every screen.
/// Fully transparent (and free) when the wallpaper is off or no photo is saved.
struct WallpaperBackground: View {
    @EnvironmentObject var settings: SettingsStore
    @EnvironmentObject var theme: Theme
    @ObservedObject var wallpaper = WallpaperStore.shared

    var body: some View {
        let s = settings.value
        let c = theme.colors
        ZStack {
            if let img = wallpaper.image {
                GeometryReader { g in
                    Image(uiImage: img).resizable().scaledToFill()
                        .frame(width: g.size.width, height: g.size.height)
                        .clipped()
                }
                c.bg.opacity(c.isDark ? 0.67 : 0.77)
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .onAppear { wallpaper.show(style: s.wallpaperStyle, blur: s.wallpaperBlur) }
        .onChange(of: s.wallpaperStyle) { st in wallpaper.show(style: st, blur: settings.value.wallpaperBlur) }
        .onChange(of: s.wallpaperBlur) { b in wallpaper.show(style: settings.value.wallpaperStyle, blur: b) }
    }
}

// MARK: - Built-in pictures

/// The built-in wallpapers, drawn with Core Graphics on a 480 × 840 canvas (as on Android) and cached per width.
enum WallpaperPresets {
    private static let cache = NSCache<NSString, UIImage>()

    /// Thread-safe; call off the main thread for full-size images.
    static func image(_ style: WallpaperStyle, width: Int) -> UIImage? {
        guard style.isPreset, width > 0 else { return nil }
        let key = "\(style.rawValue)|\(width)" as NSString
        if let hit = cache.object(forKey: key) { return hit }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let size = CGSize(width: width, height: width * 7 / 4)
        let img = UIGraphicsImageRenderer(size: size, format: format).image { r in
            let ctx = r.cgContext
            ctx.scaleBy(x: CGFloat(width) / 480, y: CGFloat(width) / 480)
            draw(style, ctx)
        }
        cache.setObject(img, forKey: key)
        return img
    }

    private static func color(_ argb: UInt32, alpha: UInt32? = nil) -> CGColor {
        let a = alpha ?? (argb >> 24) & 0xFF
        return CGColor(srgbRed: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255,
                       blue: CGFloat(argb & 0xFF) / 255, alpha: CGFloat(a) / 255)
    }

    private static func gradient(_ colors: [CGColor], _ locations: [CGFloat]? = nil) -> CGGradient? {
        CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors as CFArray, locations: locations)
    }

    private static let clamp: CGGradientDrawingOptions = [.drawsBeforeStartLocation, .drawsAfterEndLocation]

    private static func draw(_ style: WallpaperStyle, _ ctx: CGContext) {
        var seed: UInt64 = 141
        func random() -> CGFloat { // SplitMix64, so the stars are the same on every launch
            seed &+= 0x9E37_79B9_7F4A_7C15
            var z = seed
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return CGFloat((z ^ (z >> 31)) >> 11) / CGFloat(1 << 53)
        }
        func sky(_ stops: UInt32...) {
            if let g = gradient(stops.map { color($0) }) {
                ctx.drawLinearGradient(g, start: .zero, end: CGPoint(x: 0, y: 840), options: clamp)
            }
        }
        func glow(_ x: CGFloat, _ y: CGFloat, _ radius: CGFloat, _ c: UInt32) {
            if let g = gradient([color(c), color(c, alpha: 0)]) {
                ctx.drawRadialGradient(g, startCenter: CGPoint(x: x, y: y), startRadius: 0, endCenter: CGPoint(x: x, y: y), endRadius: radius, options: [])
            }
        }
        func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> CGRect { CGRect(x: x - r, y: y - r, width: r * 2, height: r * 2) }
        func fill(_ c: UInt32) { ctx.setFillColor(color(c)) }

        switch style {
        case .eclipse:
            sky(0xFF07051E, 0xFF241658, 0xFF080B26)
            for i in 0..<310 {
                fill(i % 5 == 0 ? 0xAAFFFAFF : 0x55AEBAFF)
                let x = random() * 480, y = random() * 840, r = 0.3 + random()
                ctx.fillEllipse(in: circle(x, y, r))
            }
            glow(190, 380, 316, 0xFF7948FF)
            glow(339, 432, 213, 0xFF56DAFA)
            fill(0xFFD8E2FF)
            ctx.fillEllipse(in: circle(239, 391, 159))
            ctx.saveGState()
            ctx.addEllipse(in: circle(235, 386, 158))
            ctx.clip()
            if let g = gradient([color(0xFF080622), color(0xFF261459)]) {
                ctx.drawLinearGradient(g, start: CGPoint(x: 100, y: 230), end: CGPoint(x: 340, y: 530), options: clamp)
            }
            ctx.restoreGState()
            glow(368, 485, 88, 0xFFD1EDFF)
        case .dunes:
            sky(0xFF35103A, 0xFFEC4164, 0xFFFFAC68, 0xFF632044)
            glow(312, 350, 219, 0xFFFFBC62)
            fill(0xFFFFE4A4)
            ctx.fillEllipse(in: circle(312, 350, 89))
            let ridges: [UInt32] = [0xFFE56342, 0xFFBD3854, 0xFF812554, 0xFF49173E, 0xFF210E2D]
            for (i, c) in ridges.enumerated() {
                let y = 398 + CGFloat(i) * 68
                let slope: CGFloat = i % 2 == 0 ? 92 : -100
                fill(c)
                let p = CGMutablePath()
                p.move(to: CGPoint(x: 0, y: y + slope / 2))
                p.addCurve(to: CGPoint(x: 480, y: y - slope / 2), control1: CGPoint(x: 185, y: y - slope), control2: CGPoint(x: 305, y: y + slope))
                p.addLine(to: CGPoint(x: 480, y: 840))
                p.addLine(to: CGPoint(x: 0, y: 840))
                p.closeSubpath()
                ctx.addPath(p)
                ctx.fillPath()
            }
        case .tide:
            sky(0xFF061432, 0xFF007A84, 0xFF052541, 0xFF060D29)
            glow(0, 412, 333, 0xFF61EABD)
            glow(476, 313, 279, 0xFF208EF4)
            ctx.setLineWidth(1.45)
            for i in 0..<120 {
                let y = 62 + CGFloat(i) * 6.2
                let shift = CGFloat(sin(Double(i) * 0.052)) * 155
                ctx.setStrokeColor(color(i % 7 == 0 ? 0xA5BCFFF2 : 0x50CAFFFB))
                ctx.move(to: CGPoint(x: -10, y: y + 75))
                ctx.addCurve(to: CGPoint(x: 490, y: y - 85), control1: CGPoint(x: 156, y: y - 260 + shift), control2: CGPoint(x: 320, y: y + 250 - shift))
                ctx.strokePath()
            }
        case .prism:
            sky(0xFF090A0B, 0xFF181A22, 0xFF08070C)
            ctx.translateBy(x: 240, y: 420)
            ctx.rotate(by: -32 * .pi / 180)
            ctx.translateBy(x: -240, y: -420)
            let bands: [UInt32] = [0xFFBCFF35, 0xFFF2FFAE, 0xFF55C9E5, 0xFF3E46FF, 0xFF9454FF]
            for (i, c) in bands.enumerated() {
                let x = 50 + CGFloat(i) * 77
                let y = 250 + CGFloat(i % 3) * 118
                ctx.saveGState()
                ctx.clip(to: CGRect(x: x, y: y - 344, width: 77, height: 524))
                if let g = gradient([color(c, alpha: 0), color(c), color(0xFF090B10)], [0, 0.65, 1]) {
                    ctx.drawLinearGradient(g, start: CGPoint(x: x, y: y - 344), end: CGPoint(x: x, y: y + 180), options: clamp)
                }
                ctx.restoreGState()
            }
        default:
            break
        }
    }
}

/// A small preset preview, drawn off the main thread the first time it is shown.
struct WallpaperPresetThumb: View {
    let style: WallpaperStyle
    @State var image: UIImage?

    var body: some View {
        ZStack {
            if let i = image { Image(uiImage: i).resizable().scaledToFill() }
        }
        .onAppear {
            guard image == nil else { return }
            let style = self.style
            DispatchQueue.global(qos: .userInitiated).async {
                let img = WallpaperPresets.image(style, width: 160)
                DispatchQueue.main.async { image = img }
            }
        }
    }
}

// MARK: - Photo picker

/// The system photo picker (iOS 14+), which needs no photo library permission: only the chosen image is shared.
struct WallpaperPhotoPicker: UIViewControllerRepresentable {
    let onPick: (NSItemProvider?) -> Void

    func makeUIViewController(context: Context) -> PHPickerViewController {
        var config = PHPickerConfiguration()
        config.filter = .images
        config.selectionLimit = 1
        let vc = PHPickerViewController(configuration: config)
        vc.delegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ vc: PHPickerViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    final class Coordinator: NSObject, PHPickerViewControllerDelegate {
        let onPick: (NSItemProvider?) -> Void
        init(onPick: @escaping (NSItemProvider?) -> Void) { self.onPick = onPick }
        func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
            onPick(results.first?.itemProvider)
        }
    }
}
