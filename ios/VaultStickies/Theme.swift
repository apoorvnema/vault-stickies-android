import SwiftUI

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }
}

/// Note colors, the same as the desktop app's `common.css` and Android's `Theme.kt`.
struct Paper {
    let paper: Color, bar: Color, swatch: Color, ink: Color, faint: Color

    private static let dark = Color(hex: 0x202124)
    private static let light = Color(hex: 0xEDECE8)

    static let all: [String: Paper] = [
        "yellow": Paper(paper: Color(hex: 0xFFF6C4), bar: Color(hex: 0xFFEB8A), swatch: Color(hex: 0xFFE66E), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "green": Paper(paper: Color(hex: 0xE2F7D4), bar: Color(hex: 0xC4ECAC), swatch: Color(hex: 0xA8E08A), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "pink": Paper(paper: Color(hex: 0xFFE1EC), bar: Color(hex: 0xFFC3D8), swatch: Color(hex: 0xFF9FC1), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "purple": Paper(paper: Color(hex: 0xECE3FF), bar: Color(hex: 0xD8C7FF), swatch: Color(hex: 0xBFA5FF), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "blue": Paper(paper: Color(hex: 0xDDEFFF), bar: Color(hex: 0xBDDFFF), swatch: Color(hex: 0x94CBFF), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "gray": Paper(paper: Color(hex: 0xF1F0EC), bar: Color(hex: 0xDFDDD6), swatch: Color(hex: 0xC8C5BC), ink: dark, faint: Color(hex: 0x202124, alpha: 0.6)),
        "charcoal": Paper(paper: Color(hex: 0x3A3936), bar: Color(hex: 0x2C2B29), swatch: Color(hex: 0x4A4946), ink: light, faint: Color(hex: 0xEDECE8, alpha: 0.6)),
    ]

    static func of(_ color: String) -> Paper { all[color] ?? all["yellow"]! }
}

enum Theme {
    static let background = Color(hex: 0xFBFAF6)
    static let accent = Color(hex: 0x8A6D00)
}

/// A row of color dots to pick a note's color.
struct PaperPicker: View {
    let selected: String
    let pick: (String) -> Void

    var body: some View {
        HStack(spacing: 10) {
            ForEach(NoteFormat.colors, id: \.self) { c in
                Circle()
                    .fill(Paper.of(c).swatch)
                    .frame(width: 28, height: 28)
                    .overlay(Circle().stroke(Color.black.opacity(c == selected ? 0.7 : 0.15), lineWidth: c == selected ? 2 : 1))
                    .onTapGesture { pick(c) }
                    .accessibilityLabel(c)
                    .accessibilityAddTraits(c == selected ? .isSelected : [])
            }
        }
    }
}
