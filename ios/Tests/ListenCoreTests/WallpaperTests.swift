import XCTest
@testable import ListenCore

final class WallpaperTests: XCTestCase {
    func testSliderAllowsUnblurredImagesAndScalesWithSize() {
        XCTAssertEqual(WallpaperBlur.radius(shortSide: 480, amount: 0), 0)
        XCTAssertEqual(WallpaperBlur.radius(shortSide: 1, amount: 0.01), 1)
        XCTAssertEqual(WallpaperBlur.radius(shortSide: 480, amount: 0.5), 24)
        XCTAssertEqual(WallpaperBlur.radius(shortSide: 480, amount: 1), 48)
        XCTAssertEqual(WallpaperBlur.radius(shortSide: 160, amount: 7), 16)
    }

    func testBlurClampsEdgesAndTransposesWithoutLeakingBetweenRows() {
        let black: UInt32 = 0xFF00_0000, blue: UInt32 = 0xFF00_00FF, red: UInt32 = 0xFFFF_0000
        let src = [blue, black, black, red, red, red]
        var dst = [UInt32](repeating: 0, count: src.count)
        WallpaperBlur.blurRows(src, &dst, width: 3, height: 2, radius: 1)
        XCTAssertEqual(dst, [black + 170, red, black + 85, red, black, red])
    }

    func testBlurSupportsVeryNarrowImages() {
        let src: [UInt32] = [0xFF12_3456, 0xFFFE_DCBA]
        var dst = [UInt32](repeating: 0, count: src.count)
        WallpaperBlur.blurRows(src, &dst, width: 1, height: 2, radius: 24)
        XCTAssertEqual(dst, src)
        var flat = [UInt32](repeating: 0xFF40_8020, count: 12)
        WallpaperBlur.blur(&flat, width: 3, height: 4, radius: 2)
        XCTAssertEqual(flat, [UInt32](repeating: 0xFF40_8020, count: 12))
    }

    func testSettingsDecodeOlderAndNewerVersions() throws {
        // 1.3 had no wallpaper, accents or separate visualizer; Light effects hid the visualizer.
        let old = try JSONDecoder().decode(AppSettings.self, from: Data(#"{"palette":"PLUM","lightEffects":true,"ditherIntensity":0.5}"#.utf8))
        XCTAssertEqual(old.palette, .plum)
        XCTAssertEqual(old.ditherIntensity, 0.5)
        XCTAssertFalse(old.visualizerEnabled)
        XCTAssertFalse(old.ditherAccents)
        XCTAssertEqual(old.wallpaperStyle, .photo)
        XCTAssertEqual(old.wallpaperBlur, 0.28)

        let odd = try JSONDecoder().decode(AppSettings.self, from: Data(#"{"palette":"FUTURE","wallpaperStyle":"AURORA","wallpaperBlur":7,"visualizerEnabled":true,"lightEffects":true}"#.utf8))
        XCTAssertEqual(odd.palette, .slate)
        XCTAssertEqual(odd.wallpaperStyle, .photo)
        XCTAssertEqual(odd.wallpaperBlur, 1)
        XCTAssertTrue(odd.visualizerEnabled)

        var s = AppSettings()
        s.palette = .citrus
        s.ditherAccents = true
        s.wallpaperStyle = .tide
        s.wallpaperBlur = 0.37
        s.visualizerEnabled = false
        XCTAssertEqual(try JSONDecoder().decode(AppSettings.self, from: JSONEncoder().encode(s)), s)
        XCTAssertEqual(ColorPalette.allCases.count, 15)
        XCTAssertEqual(ColorPalette.allCases.filter(\.isBright).count, 9)
        XCTAssertEqual(ColorPalette(rawValue: "BUBBLEGUM"), .bubblegum)
        XCTAssertEqual(ColorPalette.cobalt.label, "Cobalt")
        XCTAssertEqual(WallpaperStyle.allCases.filter(\.isPreset), [.eclipse, .dunes, .tide, .prism])
    }
}
