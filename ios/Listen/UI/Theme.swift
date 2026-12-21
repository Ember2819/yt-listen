import SwiftUI
import UIKit
import CoreText

/// A color palette (slate is the original). Cool, flat, quiet: depth comes from one-step surface changes and
/// hairlines, never from shadows or gradients. Values match the Android app exactly (fifteen palettes as of 1.9).
struct SlateColors: Equatable {
    var isDark: Bool
    var bg, surface, raised, high, hairline, hairlineStrong, text, textSecondary, textTertiary, accent, onAccent, accentWash, danger, positive: Color
    var raw: [UInt32] // bg, surface, raised, high, accent: for dithering, which needs exact RGB

    init(dark: Bool, _ v: [UInt32]) {
        isDark = dark
        func c(_ x: UInt32) -> Color { Color(rgb: x) }
        bg = c(v[0]); surface = c(v[1]); raised = c(v[2]); high = c(v[3]); hairline = c(v[4]); hairlineStrong = c(v[5])
        text = c(v[6]); textSecondary = c(v[7]); textTertiary = c(v[8]); accent = c(v[9]); onAccent = c(v[10])
        accentWash = c(v[11]); danger = c(v[12]); positive = c(v[13])
        raw = v
    }

    var bgRGB: UInt32 { raw[0] }
    var accentRGB: UInt32 { raw[9] }
    var highRGB: UInt32 { raw[3] }
    var hairlineStrongRGB: UInt32 { raw[5] }
    var textTertiaryRGB: UInt32 { raw[8] }

    /// Dark with true black underneath: every surface steps down one level.
    func blackened() -> SlateColors {
        var v = raw
        v[3] = raw[2]; v[2] = raw[1]; v[1] = raw[0]; v[0] = 0x000000; v[10] = 0x000000
        return SlateColors(dark: true, v)
    }

    static func == (a: SlateColors, b: SlateColors) -> Bool { a.raw == b.raw && a.isDark == b.isDark }
}

extension Color {
    init(rgb: UInt32, opacity: Double = 1) {
        self.init(.sRGB, red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255, opacity: opacity)
    }
}

enum Palettes {
    //                         bg        surface   raised    high      hairline  hairlineS text      text2     text3     accent    onAccent  wash      danger    positive
    static let darkSlate = [0x0B0E12, 0x11151B, 0x171C24, 0x1E242E, 0x232A35, 0x333D4B, 0xE6EAF0, 0x9AA4B2, 0x6B7585, 0xA9C1D9, 0x0B0E12, 0x18222D, 0xD99A92, 0x9DC2B0] as [UInt32]
    static let lightSlate = [0xF1F3F6, 0xF9FAFB, 0xFFFFFF, 0xE6EAEF, 0xDAE0E7, 0xC2CBD6, 0x12171E, 0x495466, 0x6F7A8A, 0x39546E, 0xF6F8FA, 0xE1E8F0, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkGraphite = [0x0E0E0F, 0x141415, 0x1A1A1C, 0x222224, 0x2A2A2D, 0x3B3B3F, 0xE8E8EA, 0xA1A1A6, 0x6F6F75, 0xCACACF, 0x0E0E0F, 0x1E1E21, 0xD99A92, 0x9DC2B0] as [UInt32]
    static let lightGraphite = [0xF2F2F3, 0xFAFAFA, 0xFFFFFF, 0xE7E7E9, 0xDCDCDF, 0xC6C6CB, 0x161618, 0x4B4B52, 0x76767D, 0x3A3A40, 0xF7F7F8, 0xE6E6E9, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkMoss = [0x0B0F0D, 0x111613, 0x171E1A, 0x1E2621, 0x232C26, 0x344038, 0xE5ECE7, 0x9AA89F, 0x6B7A71, 0xA9CDB4, 0x0B0F0D, 0x172219, 0xD99A92, 0xC4CF9E] as [UInt32]
    static let lightMoss = [0xF0F4F1, 0xF8FAF8, 0xFFFFFF, 0xE3EAE5, 0xD7E0DA, 0xBECBC2, 0x111814, 0x46554B, 0x6C7A71, 0x3B5E48, 0xF5F8F6, 0xDFEAE2, 0xA2483D, 0x5A6B2E] as [UInt32]
    static let darkDune = [0x100E0C, 0x171411, 0x1E1A16, 0x26211C, 0x2D2722, 0x3F372F, 0xEDE7E0, 0xABA195, 0x7B7268, 0xD9BC9A, 0x100E0C, 0x241D16, 0xE0998C, 0xA9C29D] as [UInt32]
    static let lightDune = [0xF5F2EE, 0xFBF9F6, 0xFFFFFF, 0xECE6DF, 0xE1D9D0, 0xCDC2B5, 0x1C1712, 0x574C40, 0x7F7366, 0x7A5532, 0xFAF7F3, 0xEFE4D8, 0xA2483D, 0x4A6B3C] as [UInt32]
    static let darkPlum = [0x0E0C11, 0x151219, 0x1C1822, 0x241F2B, 0x2A2432, 0x3B3446, 0xEAE6F0, 0xA39CB0, 0x736C82, 0xC3B4DB, 0x0E0C11, 0x201A2A, 0xDE9A9F, 0x9DC2B0] as [UInt32]
    static let lightPlum = [0xF3F1F6, 0xFAF9FC, 0xFFFFFF, 0xE8E4EE, 0xDDD8E5, 0xC7C0D3, 0x17131D, 0x4E4759, 0x766E83, 0x5A4677, 0xF8F6FA, 0xE8E1F1, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkHarbor = [0x0A0F10, 0x101617, 0x161E20, 0x1C2629, 0x212C2F, 0x314246, 0xE3ECEE, 0x96A8AC, 0x67797D, 0x9CCFD2, 0x0A0F10, 0x142225, 0xD99A92, 0xB4C99A] as [UInt32]
    static let lightHarbor = [0xEEF4F4, 0xF8FBFB, 0xFFFFFF, 0xE0E9EA, 0xD3DFE0, 0xB9CACC, 0x0F181A, 0x435659, 0x697C7F, 0x2E5F64, 0xF4F9F9, 0xDAE9EA, 0xA2483D, 0x4A6B3C] as [UInt32]
    // The brighter accents keep the feedback colours (danger, positive) of the palette they grew from.
    static let darkRose = [0x160F13, 0x21161B, 0x2D1E24, 0x3E2931, 0x422C34, 0x65404C, 0xFFF3F5, 0xD4B6C1, 0xB1919D, 0xFF9FBA, 0x32101C, 0x482333, 0xDE9A9F, 0x9DC2B0] as [UInt32]
    static let lightRose = [0xFFF6F7, 0xFFFBFC, 0xFFFFFF, 0xF4E1E7, 0xEBD9DE, 0xD9B6C1, 0x27151D, 0x684956, 0x795966, 0xAD2758, 0xFFFFFF, 0xFFDEE8, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkCobalt = [0x080D1A, 0x10182B, 0x18233B, 0x213053, 0x253453, 0x3B507F, 0xF0F4FF, 0xB5C3E2, 0x8D9EC6, 0x92B7FF, 0x081737, 0x1B3365, 0xD99A92, 0x9DC2B0] as [UInt32]
    static let lightCobalt = [0xF4F7FF, 0xFAFBFF, 0xFFFFFF, 0xE4EBFC, 0xD3DFF8, 0xB2C3E7, 0x0F1B39, 0x3E5077, 0x56688C, 0x174FD0, 0xFFFFFF, 0xDDE8FF, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkCitrus = [0x10120C, 0x181B12, 0x22261A, 0x303523, 0x363C29, 0x4F5939, 0xF7FBEF, 0xC5CEB4, 0x9DA889, 0xC4F563, 0x142000, 0x304112, 0xD99A92, 0xC4CF9E] as [UInt32]
    static let lightCitrus = [0xFAFCEF, 0xFEFFF7, 0xFFFFFF, 0xEAF0D7, 0xDBE4C2, 0xBCC99A, 0x1B210B, 0x475430, 0x5E6B48, 0x46670B, 0xFFFFFF, 0xE1F4B9, 0xA2483D, 0x5A6B2E] as [UInt32]

    // Pastel and neon accents that stay light on deep, hue-tinted darks (Android 1.9).
    static let darkBlossom = [0x141013, 0x1D171B, 0x272025, 0x342A31, 0x382D35, 0x54434F, 0xFBF1F5, 0xD2BFC8, 0xA8939E, 0xF6C2D7, 0x3A1828, 0x3A2632, 0xFFA894, 0x9DC2B0] as [UInt32]
    static let lightBlossom = [0xFFF7FA, 0xFFFBFD, 0xFFFFFF, 0xF6E6ED, 0xEEDCE4, 0xDDBFCC, 0x2A1820, 0x6B4D5A, 0x7D5F6C, 0xA33A68, 0xFFFFFF, 0xFBE1EC, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkBubblegum = [0x140C14, 0x1F1220, 0x2B192C, 0x3B213D, 0x3F2541, 0x623A65, 0xFFF0FC, 0xDDB5D8, 0xB78FB2, 0xFF8AD8, 0x3D0832, 0x4D1C45, 0xFFA894, 0x9DC2B0] as [UInt32]
    static let lightBubblegum = [0xFFF5FC, 0xFFFAFE, 0xFFFFFF, 0xF7E0F2, 0xEFD5EA, 0xDDB0D4, 0x2A0F25, 0x6E3F64, 0x7F5576, 0xB0167F, 0xFFFFFF, 0xFFDDF4, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkPeach = [0x150F0D, 0x201714, 0x2C201C, 0x3C2B25, 0x402E28, 0x62463C, 0xFFF3EE, 0xDDBCB0, 0xB4968A, 0xFFB59A, 0x3D1505, 0x4A2619, 0xFF8E9E, 0xA9C29D] as [UInt32]
    static let lightPeach = [0xFFF7F3, 0xFFFBF9, 0xFFFFFF, 0xF8E6DE, 0xF0D9CF, 0xE0BBAB, 0x2A1710, 0x6E4A3C, 0x7F5D50, 0xA8401A, 0xFFFFFF, 0xFFE2D6, 0xA2483D, 0x4A6B3C] as [UInt32]
    static let darkLilac = [0x100D17, 0x1A1524, 0x241D32, 0x312744, 0x342A47, 0x51436D, 0xF6F1FF, 0xC9BDE3, 0xA396BF, 0xCDB6FF, 0x240D4D, 0x372A5C, 0xDE9A9F, 0x9DC2B0] as [UInt32]
    static let lightLilac = [0xF8F5FF, 0xFCFAFF, 0xFFFFFF, 0xECE5FB, 0xE1D8F4, 0xC8B8E8, 0x1C1230, 0x54467A, 0x68598C, 0x6A3FD0, 0xFFFFFF, 0xEAE0FF, 0xA2483D, 0x3C6E57] as [UInt32]
    static let darkMint = [0x0B1310, 0x111D19, 0x182822, 0x21362E, 0x243A31, 0x38594B, 0xEEFFF7, 0xB3D6C7, 0x8CB1A1, 0x8EF0C4, 0x00321F, 0x1A4334, 0xD99A92, 0xC4CF9E] as [UInt32]
    static let lightMint = [0xF2FBF7, 0xF8FDFB, 0xFFFFFF, 0xE0F2EA, 0xD2E9DF, 0xA9D1BF, 0x0D221A, 0x3B5C4F, 0x517366, 0x0F7350, 0xFFFFFF, 0xD3F5E6, 0xA2483D, 0x5A6B2E] as [UInt32]
    static let darkButter = [0x13110A, 0x1D1A10, 0x282418, 0x363022, 0x3A3425, 0x5A5038, 0xFFFBEB, 0xDCD2AE, 0xB4AA88, 0xFFE08A, 0x332600, 0x463B16, 0xE0998C, 0xA9C29D] as [UInt32]
    static let lightButter = [0xFFFBEF, 0xFFFDF7, 0xFFFFFF, 0xF5EDD3, 0xEDE3C4, 0xD9CA9A, 0x231D08, 0x5E5232, 0x716546, 0x7A5F00, 0xFFFFFF, 0xFFF0BF, 0xA2483D, 0x4A6B3C] as [UInt32]

    static func variant(_ p: ColorPalette, dark: Bool) -> SlateColors {
        let v: [UInt32]
        switch p {
        case .slate: v = dark ? darkSlate : lightSlate
        case .graphite: v = dark ? darkGraphite : lightGraphite
        case .moss: v = dark ? darkMoss : lightMoss
        case .dune: v = dark ? darkDune : lightDune
        case .plum: v = dark ? darkPlum : lightPlum
        case .harbor: v = dark ? darkHarbor : lightHarbor
        case .rose: v = dark ? darkRose : lightRose
        case .cobalt: v = dark ? darkCobalt : lightCobalt
        case .citrus: v = dark ? darkCitrus : lightCitrus
        case .blossom: v = dark ? darkBlossom : lightBlossom
        case .bubblegum: v = dark ? darkBubblegum : lightBubblegum
        case .peach: v = dark ? darkPeach : lightPeach
        case .lilac: v = dark ? darkLilac : lightLilac
        case .mint: v = dark ? darkMint : lightMint
        case .butter: v = dark ? darkButter : lightButter
        }
        return SlateColors(dark: dark, v)
    }

    static func colors(_ p: ColorPalette, mode: ThemeMode, systemDark: Bool) -> SlateColors {
        switch mode {
        case .system: return variant(p, dark: systemDark)
        case .light: return variant(p, dark: false)
        case .dark: return variant(p, dark: true)
        case .black: return variant(p, dark: true).blackened()
        }
    }
}

/// The active theme, shared through the environment.
@MainActor
final class Theme: ObservableObject {
    @Published private(set) var colors = Palettes.variant(.slate, dark: true)
    @Published private(set) var dither: Double = 1
    @Published private(set) var lightEffects = false
    /// Strength of the opt-in dither accents: the dither intensity when Dither accents is on, otherwise 0.
    @Published private(set) var ditherAccents: Double = 0
    /// The user wants the live spectrum in Now playing (still subject to [richMotion]).
    @Published private(set) var visualizer = true
    @Published private(set) var reduceMotion = UIAccessibility.isReduceMotionEnabled
    @Published private(set) var lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled

    init() {
        NotificationCenter.default.addObserver(forName: UIAccessibility.reduceMotionStatusDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolatedCompat { self?.reduceMotion = UIAccessibility.isReduceMotionEnabled }
        }
        NotificationCenter.default.addObserver(forName: Notification.Name.NSProcessInfoPowerStateDidChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolatedCompat { self?.lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled }
        }
    }

    func apply(_ s: AppSettings, systemDark: Bool) {
        let c = Palettes.colors(s.palette, mode: s.themeMode, systemDark: systemDark)
        if c != colors { colors = c }
        if s.ditherIntensity != dither { dither = s.ditherIntensity }
        if s.lightEffects != lightEffects { lightEffects = s.lightEffects }
        let accents = s.ditherAccents ? s.ditherIntensity : 0
        if accents != ditherAccents { ditherAccents = accents }
        if s.visualizerEnabled != visualizer { visualizer = s.visualizerEnabled }
    }

    /// Continuous animation (visualizer, morphing) is allowed: off in Low Power Mode and with Reduce Motion.
    var richMotion: Bool { !reduceMotion && !lowPower }
}

// MARK: - Typography

/// Geist and Geist Mono (SIL OFL 1.1), bundled as variable fonts; weights are set through the variation axis.
enum Fonts {
    private static var cache: [String: UIFont] = [:]
    private static let wght: Int = 0x77676874 // 'wght'

    static func ui(_ mono: Bool, _ size: CGFloat, _ weight: CGFloat) -> UIFont {
        let key = "\(mono)|\(size)|\(weight)"
        if let f = cache[key] { return f }
        let name = mono ? "GeistMono-Regular" : "Geist-Regular"
        let base = UIFont(name: name, size: size) ?? UIFont(name: mono ? "Geist Mono" : "Geist", size: size)
        var font: UIFont
        if let b = base {
            let desc = b.fontDescriptor.addingAttributes([UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [wght: weight]])
            font = UIFont(descriptor: desc, size: size)
        } else {
            font = mono ? UIFont.monospacedSystemFont(ofSize: size, weight: uiWeight(weight)) : UIFont.systemFont(ofSize: size, weight: uiWeight(weight))
        }
        if mono {
            // Tabular figures for durations and counters.
            let features: [[UIFontDescriptor.FeatureKey: Int]] = [[.featureIdentifier: kNumberSpacingType, .typeIdentifier: kMonospacedNumbersSelector]]
            font = UIFont(descriptor: font.fontDescriptor.addingAttributes([.featureSettings: features]), size: size)
        }
        cache[key] = font
        return font
    }

    private static func uiWeight(_ w: CGFloat) -> UIFont.Weight {
        switch w {
        case ..<450: return .regular
        case ..<575: return .medium
        case ..<675: return .semibold
        default: return .bold
        }
    }

    static func sans(_ size: CGFloat, _ weight: CGFloat) -> Font { Font(ui(false, size, weight) as CTFont) }
    static func mono(_ size: CGFloat, _ weight: CGFloat) -> Font { Font(ui(true, size, weight) as CTFont) }
}

/// The type scale, matching the Android app. Tracking is in points (em × size).
enum TypeStyle {
    case display, headline, title, body, bodyStrong, small, button, overline, mono, monoSmall, monoLarge

    var font: Font {
        switch self {
        case .display: return Fonts.sans(36, 700)
        case .headline: return Fonts.sans(23, 650)
        case .title: return Fonts.sans(18, 600)
        case .body: return Fonts.sans(15, 400)
        case .bodyStrong: return Fonts.sans(15, 550)
        case .small: return Fonts.sans(13, 400)
        case .button: return Fonts.sans(14, 600)
        // A quiet sentence-case label (metadata, captions): sans, a touch heavier than small. Shown as written.
        case .overline: return Fonts.sans(12, 500)
        case .mono: return Fonts.mono(12, 400)
        case .monoSmall: return Fonts.mono(10, 500)
        case .monoLarge: return Fonts.mono(44, 400)
        }
    }

    var tracking: CGFloat {
        switch self {
        case .display: return -0.04 * 36
        case .headline: return -0.025 * 23
        case .title: return -0.015 * 18
        case .bodyStrong: return -0.01 * 15
        case .button: return 0.005 * 14
        case .overline: return 0.005 * 12
        case .monoSmall: return 0.04 * 10
        case .monoLarge: return -0.04 * 44
        default: return 0
        }
    }

    var lineSpacing: CGFloat {
        switch self {
        case .display: return 6
        case .headline: return 6
        case .body, .small: return 5
        default: return 3
        }
    }
}

extension Text {
    func style(_ s: TypeStyle) -> Text { self.font(s.font).tracking(s.tracking) }
}

extension View {
    func textStyle(_ s: TypeStyle, _ color: Color? = nil) -> some View {
        self.font(s.font).foregroundColor(color)
    }
}

enum Radius {
    static let xs: CGFloat = 8
    static let s: CGFloat = 12
    static let m: CGFloat = 16
    static let l: CGFloat = 22
    static let xl: CGFloat = 28
}

enum Motion {
    static let snappy = Animation.spring(response: 0.32, dampingFraction: 0.82)
    static let gentle = Animation.spring(response: 0.45, dampingFraction: 0.9)
    static let sheet = Animation.spring(response: 0.38, dampingFraction: 0.86)
    static let bouncy = Animation.spring(response: 0.3, dampingFraction: 0.6)
    static let springy = Animation.spring(response: 0.42, dampingFraction: 0.58)
    static let press = Animation.spring(response: 0.2, dampingFraction: 0.5)
}

enum Haptics {
    private static let light = UIImpactFeedbackGenerator(style: .light)
    private static let soft = UIImpactFeedbackGenerator(style: .soft)
    private static let selection = UISelectionFeedbackGenerator()

    static func tap() { light.impactOccurred(intensity: 0.7) }
    static func tick() { selection.selectionChanged() }
    static func toggle() { soft.impactOccurred() }
    static func heavy() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
}
