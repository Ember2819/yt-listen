import SwiftUI
import UIKit

/// The expressive shape set: soft polygons ("cookies", clovers, gems) in the spirit of Material 3's shape
/// library, built as rounded stars so they can be morphed and spun cheaply.
struct StarSpec: Equatable {
    var points: Int
    var inner: CGFloat       // inner radius / outer radius (1 = regular polygon)
    var round: CGFloat       // corner rounding 0...0.5 of an edge
    var rotation: Double = -90

    static let circle = StarSpec(points: 12, inner: 0.995, round: 0.5)
    static let cookie4 = StarSpec(points: 4, inner: 0.72, round: 0.42, rotation: 45)
    static let cookie6 = StarSpec(points: 6, inner: 0.8, round: 0.5)
    static let cookie9 = StarSpec(points: 9, inner: 0.84, round: 0.5)
    static let cookie12 = StarSpec(points: 12, inner: 0.86, round: 0.5)
    static let clover4 = StarSpec(points: 4, inner: 0.36, round: 0.5, rotation: 45)
    static let clover8 = StarSpec(points: 8, inner: 0.62, round: 0.36)
    static let sunny = StarSpec(points: 8, inner: 0.8, round: 0.14)
    static let burst = StarSpec(points: 12, inner: 0.74, round: 0.1)
    static let softBurst = StarSpec(points: 10, inner: 0.72, round: 0.24)
    static let flower = StarSpec(points: 6, inner: 0.55, round: 0.48)
    static let pentagon = StarSpec(points: 5, inner: 1, round: 0.26)
    static let gem = StarSpec(points: 6, inner: 1, round: 0.3, rotation: 0)
    static let square = StarSpec(points: 4, inner: 1, round: 0.36, rotation: 45)

    static let marks: [StarSpec] = [.cookie9, .clover4, .sunny, .flower, .gem, .cookie4, .pentagon, .softBurst, .clover8]
    static let assorted: [StarSpec] = [.cookie9, .clover4, .square, .sunny, .circle, .cookie4, .flower, .gem]
    static let loading: [StarSpec] = [.softBurst, .cookie9, .pentagon, .clover4, .sunny, .cookie4, .circle]

    static func mark(_ seed: String) -> StarSpec { marks[stableHash(seed) % marks.count] }
    static func pick(_ seed: String) -> StarSpec { assorted[stableHash(seed) % assorted.count] }
}

func stableHash(_ s: String) -> Int {
    var h: UInt32 = 2166136261
    for b in s.utf8 { h = (h ^ UInt32(b)) &* 16777619 }
    return Int(h % 1_000_003)
}

/// A rounded star, fitted to its rect. [inner], [round] and [spin] animate, so one shape can morph into another
/// with the same point count (e.g. a still circle swelling into a cookie when music plays).
struct StarShape: Shape {
    var points: Int
    var inner: CGFloat
    var round: CGFloat
    var rotation: Double
    var spin: Double = 0

    init(_ spec: StarSpec, spin: Double = 0) {
        points = spec.points; inner = spec.inner; round = spec.round; rotation = spec.rotation; self.spin = spin
    }

    var animatableData: AnimatablePair<AnimatablePair<CGFloat, CGFloat>, Double> {
        get { AnimatablePair(AnimatablePair(inner, round), spin) }
        set { inner = newValue.first.first; round = newValue.first.second; spin = newValue.second }
    }

    func path(in rect: CGRect) -> Path {
        let n = max(3, points)
        let isStar = inner < 0.999
        let count = isStar ? n * 2 : n
        let r = min(rect.width, rect.height) / 2
        let c = CGPoint(x: rect.midX, y: rect.midY)
        let start = (rotation + spin) * .pi / 180
        var verts: [CGPoint] = []
        verts.reserveCapacity(count)
        for i in 0..<count {
            let a = start + Double(i) * 2 * .pi / Double(count)
            let rr = isStar && i % 2 == 1 ? r * inner : r
            verts.append(CGPoint(x: c.x + rr * CGFloat(cos(a)), y: c.y + rr * CGFloat(sin(a))))
        }
        let k = min(0.5, max(0, round))
        var p = Path()
        func lerp(_ a: CGPoint, _ b: CGPoint, _ t: CGFloat) -> CGPoint { CGPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t) }
        for i in 0..<count {
            let prev = verts[(i + count - 1) % count], v = verts[i], next = verts[(i + 1) % count]
            let a = lerp(v, prev, k), b = lerp(v, next, k)
            if i == 0 { p.move(to: a) } else { p.addLine(to: a) }
            p.addQuadCurve(to: b, control: v)
        }
        p.closeSubpath()
        // Normalise: stars don't reach the bounding box edges at every angle; scale to fill it.
        let box = p.boundingRect
        guard box.width > 0, box.height > 0 else { return p }
        let s = min(rect.width / box.width, rect.height / box.height)
        let t = CGAffineTransform(translationX: -box.midX, y: -box.midY).concatenating(CGAffineTransform(scaleX: s, y: s)).concatenating(CGAffineTransform(translationX: rect.midX, y: rect.midY))
        return p.applying(t)
    }
}

/// A small decorative mark, its shape picked by a stable hash of [seed].
struct ShapeMark: Shape {
    let seed: String
    func path(in rect: CGRect) -> Path { StarShape(StarSpec.mark(seed)).path(in: rect) }
}

/// A sine wave along the middle of its rect, for the "playing" seek bar.
struct WaveLine: Shape {
    var phase: Double
    var amplitude: CGFloat
    var wavelength: CGFloat = 22

    var animatableData: AnimatablePair<Double, CGFloat> {
        get { AnimatablePair(phase, amplitude) }
        set { phase = newValue.first; amplitude = newValue.second }
    }

    func path(in rect: CGRect) -> Path {
        var p = Path()
        let mid = rect.midY
        let step: CGFloat = 2
        var x: CGFloat = rect.minX
        p.move(to: CGPoint(x: x, y: mid + amplitude * CGFloat(sin(phase))))
        while x < rect.maxX {
            x = min(rect.maxX, x + step)
            let y = mid + amplitude * CGFloat(sin(Double((x - rect.minX) / wavelength) * 2 * .pi + phase))
            p.addLine(to: CGPoint(x: x, y: y))
        }
        return p
    }
}

/// A square whose corners run from a circle (corner 0.5) to a soft squircle (smaller values), as on Android's
/// play button and player toggles. [corner] is the corner radius as a fraction of the shorter side and animates,
/// so one shape can breathe between round and square. Smaller corners also stretch each curve a little further
/// along its edges, so the square reads as a squircle rather than a rounded rectangle.
struct SoftSquare: Shape {
    var corner: CGFloat

    var animatableData: CGFloat {
        get { corner }
        set { corner = newValue }
    }

    func path(in rect: CGRect) -> Path {
        let half = min(rect.width, rect.height) / 2
        let f = min(0.5, max(0, corner))
        let smooth = (0.5 - f) / 0.5 // 0 for a circle, 1 for a sharp square
        let r = half * 2 * f
        // How far along each edge the corner's curve reaches, and how long its handles are.
        let e = min(half, r * (1 + 0.28 * smooth))
        let h = e * (0.5523 + 0.1 * smooth)
        let minX = rect.minX, maxX = rect.maxX, minY = rect.minY, maxY = rect.maxY
        var p = Path()
        p.move(to: CGPoint(x: minX + e, y: minY))
        p.addLine(to: CGPoint(x: maxX - e, y: minY))
        p.addCurve(to: CGPoint(x: maxX, y: minY + e),
                   control1: CGPoint(x: maxX - e + h, y: minY), control2: CGPoint(x: maxX, y: minY + e - h))
        p.addLine(to: CGPoint(x: maxX, y: maxY - e))
        p.addCurve(to: CGPoint(x: maxX - e, y: maxY),
                   control1: CGPoint(x: maxX, y: maxY - e + h), control2: CGPoint(x: maxX - e + h, y: maxY))
        p.addLine(to: CGPoint(x: minX + e, y: maxY))
        p.addCurve(to: CGPoint(x: minX, y: maxY - e),
                   control1: CGPoint(x: minX + e - h, y: maxY), control2: CGPoint(x: minX, y: maxY - e + h))
        p.addLine(to: CGPoint(x: minX, y: minY + e))
        p.addCurve(to: CGPoint(x: minX + e, y: minY),
                   control1: CGPoint(x: minX, y: minY + e - h), control2: CGPoint(x: minX + e - h, y: minY))
        p.closeSubpath()
        return p
    }
}
