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
    private static let cache: NSCache<NSString, UIImage> = {
        let images = NSCache<NSString, UIImage>()
        images.totalCostLimit = 6 * 1024 * 1024
        images.countLimit = 80
        return images
    }()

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
        if let i = img { cache.setObject(i, forKey: k, cost: cols * rows * 4) }
        return img
    }

    /// Multi-color variant: [colorAt] returns an RGB (or nil for transparent) per cell.
    static func imageRGB(_ key: String, cols: Int, rows: Int, cell: CGFloat, colorAt: (Int, Int) -> UInt32?) -> UIImage? {
        let k = "\(key)|\(cols)x\(rows)|\(cell)" as NSString
        if let c = cache.object(forKey: k) { return c }
        guard cols > 0, rows > 0, cols * rows < 400_000 else { return nil }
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
        if let i = img { cache.setObject(i, forKey: k, cost: cols * rows * 4) }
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

/// Progress on a plain rounded track. With dithering on, the played run's front dissolves into the track in Bayer
/// dots over about 22 points, so it ends at nothing rather than at a hard edge. No texture along the rest.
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
            let tint = fill ?? c.accent
            let end = w * p
            ZStack(alignment: .leading) {
                c.hairlineStrong
                if indeterminate {
                    Capsule().fill(tint).frame(width: w * 0.28)
                        .offset(x: sweep ? w * 0.72 : 0)
                        .onAppear { withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { sweep = true } }
                } else if theme.dither <= 0 {
                    // Dithering off: a plain bar.
                    Rectangle().fill(tint).frame(width: max(0, end))
                } else {
                    let cell: CGFloat = 1.5
                    let cols = 15
                    let rows = max(1, Int(ceil(height / cell)))
                    let tail = min(CGFloat(cols) * cell, end)
                    Rectangle().fill(tint).frame(width: max(0, end - tail))
                    // The dense end of the ramp meets the solid run; the sparse end thins out to nothing.
                    DitherImage(image: DitherCache.image("progressTail", cols: cols, rows: rows, cell: cell, color: c.accentRGB) { x, _ in
                        1 - (Double(x) + 0.5) / Double(cols)
                    })
                    .frame(width: CGFloat(cols) * cell, height: CGFloat(rows) * cell)
                    .frame(width: tail, height: height, alignment: .leading)
                    .clipped()
                    .offset(x: max(0, end - tail))
                    .opacity(fill == nil && p > 0.005 ? 1 : 0)
                    // A custom fill colour can't use the accent-coloured cells, so it ends plainly.
                    if fill != nil { Rectangle().fill(tint).frame(width: tail).offset(x: max(0, end - tail)) }
                }
            }
            .frame(width: w, height: height, alignment: .leading)
            .clipShape(Capsule())
        }
        .frame(height: height)
    }
}

/// A horizontal shelf. With Dither accents on, its edges dissolve into the background in Bayer dots, only on a side
/// with more to scroll to. With accents off it is a plain ScrollView and tracks nothing.
struct DitherShelf<Content: View>: View {
    let spacing: CGFloat
    let alignment: VerticalAlignment
    let inset: CGFloat
    let edge: CGFloat
    let content: () -> Content
    @EnvironmentObject var theme: Theme
    @State private var space = UUID()
    @State private var extent = Extent()
    @State private var fades = (left: false, right: false)

    init(spacing: CGFloat = 14, alignment: VerticalAlignment = .top, inset: CGFloat = 20, edge: CGFloat = 44,
         @ViewBuilder content: @escaping () -> Content) {
        self.spacing = spacing; self.alignment = alignment; self.inset = inset; self.edge = edge; self.content = content
    }

    private final class Extent { var width: CGFloat = 0; var minX: CGFloat = 0; var maxX: CGFloat = 0 }
    private struct WidthKey: PreferenceKey {
        static var defaultValue: CGFloat { 0 }
        static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
    }
    private struct FrameKey: PreferenceKey {
        static var defaultValue: CGRect { .zero }
        static func reduce(value: inout CGRect, nextValue: () -> CGRect) { value = nextValue() }
    }

    var body: some View {
        let strength = theme.ditherAccents
        if strength > 0 {
            ScrollView(.horizontal, showsIndicators: false) {
                row.background(GeometryReader { g in Color.clear.preference(key: FrameKey.self, value: g.frame(in: .named(space))) })
            }
            .coordinateSpace(name: space)
            .background(GeometryReader { g in Color.clear.preference(key: WidthKey.self, value: g.size.width) })
            .onPreferenceChange(WidthKey.self) { w in extent.width = w; update() }
            .onPreferenceChange(FrameKey.self) { f in extent.minX = f.minX; extent.maxX = f.maxX; update() }
            .overlay(edges(strength))
        } else {
            ScrollView(.horizontal, showsIndicators: false) { row }
        }
    }

    private var row: some View {
        LazyHStack(alignment: alignment, spacing: spacing) { content() }.padding(.horizontal, inset)
    }

    // State changes only when an edge appears or goes, not on every scrolled point.
    private func update() {
        let next = (left: extent.minX < -1, right: extent.maxX > extent.width + 1)
        if next != fades { fades = next }
    }

    private func edges(_ strength: Double) -> some View {
        GeometryReader { g in
            let cell: CGFloat = 1.5
            let cols = max(2, Int((edge * (0.5 + 0.5 * strength) / cell).rounded()))
            let rows = max(1, Int(ceil(g.size.height / cell)))
            let bg = theme.colors.bgRGB
            let ramp = { (flip: Bool) in
                DitherImage(image: DitherCache.image("shelf\(flip)", cols: cols, rows: rows, cell: cell, color: bg) { x, _ in
                    let t = Double(flip ? x : cols - 1 - x) / Double(max(1, cols - 1))
                    return t * t * 1.1
                })
                .frame(width: CGFloat(cols) * cell, height: CGFloat(rows) * cell)
                .opacity(0.55 + 0.45 * strength)
            }
            HStack(spacing: 0) {
                ramp(false).opacity(fades.left ? 1 : 0)
                Spacer(minLength: 0)
                ramp(true).opacity(fades.right ? 1 : 0)
            }
            .frame(width: g.size.width, height: g.size.height, alignment: .top)
            .animation(.easeOut(duration: 0.18), value: fades.left)
            .animation(.easeOut(duration: 0.18), value: fades.right)
        }
        .allowsHitTesting(false)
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
            // A soft glow behind the artwork, stronger on one side. It rises in from nothing below the top bar,
            // thins out towards both sides and is gone by ~70% of the height, so no edge of it stops on a line.
            let fall = max(0, 1 - fy / 0.72)
            let rise = min(1, max(0, (fy - 0.11) / 0.14))
            let edge = min(1, min(fx, 1 - fx) / 0.14)
            let side = 0.6 + 0.4 * sin(fx * .pi * 1.3 + 0.4)
            let d = fall * fall * rise * edge * side * intensity
            guard d > Bayer.threshold(x, y) else { return nil }
            let which = (Int(fx * 3) + Int(fy * 4)) % max(1, tones.count)
            return tones[which]
        }
    }
}
