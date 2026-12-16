import SwiftUI
import UIKit

/// Ordered (Bayer) dithering, as in the Android app. Every effect is pre-rendered into a small bitmap and cached,
/// so on screen it costs one textured draw: no per-frame shader work, which keeps old phones cool.
enum Bayer {
    static let matrix: [Int] = {
        var size = 1
        var m = [0]
        while size < 8 {
            let s2 = size * 2
            var next = [Int](repeating: 0, count: s2 * s2)
            for y in 0..<size { for x in 0..<size {
                let v = m[y * size + x] * 4
                next[y * s2 + x] = v
                next[y * s2 + x + size] = v + 2
                next[(y + size) * s2 + x] = v + 3
                next[(y + size) * s2 + x + size] = v + 1
            } }
            m = next
            size = s2
        }
        return m
    }()

    /// Threshold in (0, 1) for the cell at x, y.
    static func threshold(_ x: Int, _ y: Int) -> Double { (Double(matrix[(y & 7) * 8 + (x & 7)]) + 0.5) / 64 }
}

enum DitherCache {
    private static let cache = NSCache<NSString, UIImage>()

    /// Renders a cells-wide × cells-high bitmap where each cell is `cell` points, filled with [color] where
    /// `density(x, y)` (0...1) beats the Bayer threshold. Cached by [key].
    static func image(_ key: String, cols: Int, rows: Int, cell: CGFloat, color: UInt32, alpha: Double = 1,
                      density: (Int, Int) -> Double) -> UIImage? {
        let k = "\(key)|\(cols)x\(rows)|\(cell)|\(color)|\(alpha)" as NSString
        if let c = cache.object(forKey: k) { return c }
        guard cols > 0, rows > 0, cols * rows < 400_000 else { return nil }
        var px = [UInt32](repeating: 0, count: cols * rows)
        let a = UInt32(max(0, min(255, alpha * 255)))
        let r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF
        // Premultiplied RGBA, little-endian: ABGR in memory order.
        let pr = r * a / 255, pg = g * a / 255, pb = b * a / 255
        let value = (a << 24) | (pb << 16) | (pg << 8) | pr
        for y in 0..<rows { for x in 0..<cols where density(x, y) > Bayer.threshold(x, y) { px[y * cols + x] = value } }
        let img: UIImage? = px.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: cols, height: rows, bitsPerComponent: 8, bytesPerRow: cols * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue),
                  let cg = ctx.makeImage() else { return nil }
            // One bitmap pixel per cell; drawn with interpolation off so cells stay crisp.
            return UIImage(cgImage: cg, scale: 1 / cell, orientation: .up)
        }
        if let i = img { cache.setObject(i, forKey: k) }
        return img
    }

    /// Multi-color variant: [colorAt] returns an RGB (or nil for transparent) per cell.
    static func imageRGB(_ key: String, cols: Int, rows: Int, cell: CGFloat, colorAt: (Int, Int) -> UInt32?) -> UIImage? {
        let k = "\(key)|\(cols)x\(rows)|\(cell)" as NSString
        if let c = cache.object(forKey: k) { return c }
        guard cols > 0, rows > 0 else { return nil }
        var px = [UInt32](repeating: 0, count: cols * rows)
        for y in 0..<rows { for x in 0..<cols {
            if let c = colorAt(x, y) {
                let r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF
                px[y * cols + x] = (0xFF << 24) | (b << 16) | (g << 8) | r
            }
        } }
        let img: UIImage? = px.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: cols, height: rows, bitsPerComponent: 8, bytesPerRow: cols * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue),
                  let cg = ctx.makeImage() else { return nil }
            return UIImage(cgImage: cg, scale: 1 / cell, orientation: .up)
        }
        if let i = img { cache.setObject(i, forKey: k) }
        return img
    }
}

struct DitherImage: View {
    let image: UIImage?
    var body: some View {
        if let i = image { Image(uiImage: i).interpolation(.none).resizable() } else { Color.clear }
    }
}

/// Fades content into [color] with a dithered ramp: solid at the [solidEdge], clear at the other end.
struct DitherFade: View {
    enum Edge { case top, bottom }
    var color: UInt32
    var solidEdge: Edge = .bottom
    var cell: CGFloat = 2
    @EnvironmentObject var theme: Theme

    var body: some View {
        GeometryReader { geo in
            let cols = max(1, Int(ceil(geo.size.width / cell)))
            let rows = max(1, Int(ceil(geo.size.height / cell)))
            let edge = solidEdge
            let strength = theme.dither
            if strength <= 0.01 {
                LinearGradient(colors: [Color(rgb: color, opacity: 0), Color(rgb: color)], startPoint: edge == .bottom ? .top : .bottom, endPoint: edge == .bottom ? .bottom : .top)
            } else {
                DitherImage(image: DitherCache.image("fade\(edge)", cols: cols, rows: rows, cell: cell, color: color) { _, y in
                    let t = Double(y) / Double(max(1, rows - 1))
                    let d = edge == .bottom ? t : 1 - t
                    return d * d * 1.15
                })
                .frame(width: CGFloat(cols) * cell, height: CGFloat(rows) * cell, alignment: .topLeading)
            }
        }
        .allowsHitTesting(false)
    }
}

/// Progress: a solid run, a short dithered tail, then a dotted track.
struct DitherProgressBar: View {
    var progress: Double
    var height: CGFloat = 3
    var indeterminate = false
    var fill: Color? = nil
    @EnvironmentObject var theme: Theme
    @State var sweep = false

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let p = CGFloat(min(1, max(0, progress)))
            let c = theme.colors
            ZStack(alignment: .leading) {
                DitherImage(image: DitherCache.image("track", cols: max(1, Int(w / 1.5)), rows: max(1, Int(height / 1.5)), cell: 1.5, color: c.hairlineStrongRGB) { _, _ in 0.5 })
                    .frame(width: CGFloat(max(1, Int(w / 1.5))) * 1.5, height: CGFloat(max(1, Int(height / 1.5))) * 1.5)
                if indeterminate {
                    Capsule().fill(fill ?? c.accent).frame(width: w * 0.28)
                        .offset(x: sweep ? w * 0.72 : 0)
                        .onAppear { withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { sweep = true } }
                } else {
                    Rectangle().fill(fill ?? c.accent).frame(width: max(0, w * p - 10))
                    DitherImage(image: DitherCache.image("tail", cols: 10, rows: max(1, Int(height / 1.5)), cell: 1.5, color: c.accentRGB) { x, _ in 1 - Double(x) / 10 })
                        .frame(width: 15, height: CGFloat(max(1, Int(height / 1.5))) * 1.5)
                        .offset(x: max(0, w * p - 10))
                        .opacity(p > 0.01 ? 1 : 0)
                }
            }
            .frame(height: height)
            .clipped()
        }
        .frame(height: height)
    }
}

/// A quiet dithered disc, for empty states and placeholders.
struct DitherDisc: View {
    var color: UInt32
    var cell: CGFloat = 3
    var body: some View {
        GeometryReader { geo in
            let n = max(4, Int(min(geo.size.width, geo.size.height) / cell))
            DitherImage(image: DitherCache.image("disc", cols: n, rows: n, cell: cell, color: color) { x, y in
                let dx = Double(x) - Double(n) / 2, dy = Double(y) - Double(n) / 2
                let d = sqrt(dx * dx + dy * dy) / (Double(n) / 2)
                return max(0, 0.95 - d * d)
            })
            .frame(width: CGFloat(n) * cell, height: CGFloat(n) * cell)
        }
    }
}

/// The Now Playing backdrop: the artwork's colors spread from the top, broken into Bayer dots.
enum Backdrop {
    static func image(key: String, palette: [ImageLoader.RGB], bg: UInt32, cols: Int, rows: Int, cell: CGFloat, intensity: Double) -> UIImage? {
        guard !palette.isEmpty else { return nil }
        func toRGB(_ c: ImageLoader.RGB, mix: Double) -> UInt32 {
            let br = Double((bg >> 16) & 0xFF) / 255, bgc = Double((bg >> 8) & 0xFF) / 255, bb = Double(bg & 0xFF) / 255
            let r = br + (c.r - br) * mix, g = bgc + (c.g - bgc) * mix, b = bb + (c.b - bb) * mix
            return (UInt32(max(0, min(1, r)) * 255) << 16) | (UInt32(max(0, min(1, g)) * 255) << 8) | UInt32(max(0, min(1, b)) * 255)
        }
        let tones = palette.prefix(5).map { toRGB($0, mix: 0.55) }
        return DitherCache.imageRGB("backdrop|\(key)|\(bg)|\(intensity)", cols: cols, rows: rows, cell: cell) { x, y in
            let fx = Double(x) / Double(cols), fy = Double(y) / Double(rows)
            // A soft glow from the top, stronger on one side, fading out by ~70% of the height.
            let fall = max(0, 1 - fy / 0.72)
            let side = 0.6 + 0.4 * sin(fx * .pi * 1.3 + 0.4)
            let d = fall * fall * side * intensity
            guard d > Bayer.threshold(x, y) else { return nil }
            let which = (Int(fx * 3) + Int(fy * 4)) % max(1, tones.count)
            return tones[which]
        }
    }
}
