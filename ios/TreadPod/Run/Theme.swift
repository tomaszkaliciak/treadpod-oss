import SwiftUI

/// Dark sport style: true black, high-contrast numbers, and an accent that follows the heart-rate zone.
enum Theme {
    static let background = Color.black
    static let panel = Color(white: 0.10)
    static let raised = Color(white: 0.18)
    static let secondary = Color(white: 0.58)
    static let neutralAccent = Color(white: 0.94)
    static let paused = Color(red: 1.0, green: 0.62, blue: 0.04)
    static let danger = Color(red: 1.0, green: 0.27, blue: 0.23)

    /// Zone 1 blue, 2 green, 3 yellow, 4 orange, 5 red. Nil (no heart rate) is neutral.
    static func accent(forZone zone: Int?) -> Color {
        switch zone {
        case 1: Color(red: 0.30, green: 0.64, blue: 1.00)
        case 2: Color(red: 0.20, green: 0.84, blue: 0.40)
        case 3: Color(red: 1.00, green: 0.84, blue: 0.04)
        case 4: Color(red: 1.00, green: 0.58, blue: 0.04)
        case 5: Color(red: 1.00, green: 0.27, blue: 0.23)
        default: neutralAccent
        }
    }

    /// Tall, condensed figures like a race clock.
    static func number(_ size: CGFloat, weight: Font.Weight = .bold) -> Font {
        .system(size: size, weight: weight).width(.compressed).monospacedDigit()
    }

    static let label = Font.system(size: 13, weight: .semibold).width(.expanded)
}

/// Small uppercase label above or beside a figure.
struct FieldLabel: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text.uppercased())
            .font(Theme.label)
            .tracking(1)
            .foregroundStyle(Theme.secondary)
    }
}
