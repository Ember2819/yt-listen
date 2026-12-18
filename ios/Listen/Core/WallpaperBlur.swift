import Foundation

// Wallpaper blur, ported from the Android app's ui/theme/Wallpaper.kt. Pure pixel math so it is tested on Linux.

enum WallpaperBlur {
    /// Longest side of a saved photo and of a full-size preset, in pixels. Blurred and scrimmed, this is plenty.
    static let maxPixels = 480

    /// Box radius in pixels for a 0...1 blur amount: up to a tenth of the short side.
    static func radius(shortSide: Int, amount: Double) -> Int {
        guard amount > 0 else { return 0 }
        return max(1, Int((Double(shortSide) * 0.1 * min(1, amount)).rounded()))
    }

    /// Three separable box passes approximate a Gaussian. [pixels] are 0xAARRGGBB, opaque; blurred in place.
    static func blur(_ pixels: inout [UInt32], width w: Int, height h: Int, radius: Int) {
        guard radius > 0, w > 0, h > 0, pixels.count == w * h else { return }
        var scratch = [UInt32](repeating: 0, count: pixels.count)
        for _ in 0..<3 {
            blurRows(pixels, &scratch, width: w, height: h, radius: radius)
            blurRows(scratch, &pixels, width: h, height: w, radius: radius)
        }
    }

    /// Sliding window with clamped edges. Writes transposed so the second pass blurs columns.
    static func blurRows(_ src: [UInt32], _ dst: inout [UInt32], width: Int, height: Int, radius: Int) {
        let span = UInt32(2 * radius + 1)
        src.withUnsafeBufferPointer { s in
            dst.withUnsafeMutableBufferPointer { d in
                for y in 0..<height {
                    var red: UInt32 = 0, green: UInt32 = 0, blue: UInt32 = 0
                    let row = y * width
                    for i in -radius...radius {
                        let p = s[row + min(max(i, 0), width - 1)]
                        red += (p >> 16) & 255; green += (p >> 8) & 255; blue += p & 255
                    }
                    for x in 0..<width {
                        d[x * height + y] = 0xFF00_0000 | ((red / span) << 16) | ((green / span) << 8) | (blue / span)
                        let remove = s[row + max(x - radius, 0)]
                        let add = s[row + min(x + radius + 1, width - 1)]
                        red = red &+ ((add >> 16) & 255) &- ((remove >> 16) & 255)
                        green = green &+ ((add >> 8) & 255) &- ((remove >> 8) & 255)
                        blue = blue &+ (add & 255) &- (remove & 255)
                    }
                }
            }
        }
    }
}
