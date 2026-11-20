import SwiftUI
import UIKit

/// Brings the COROS app to the front, which starts the watch's live heart-rate stream.
/// iOS can't open another app in the background. The bundled "Open COROS" shortcut opens COROS,
/// waits 15 seconds and returns to TreadPod; without it, the runner taps "◀ TreadPod" to come back.
@MainActor
enum CorosAppLauncher {
    /// Must match the bundled file name, which becomes the shortcut's name on import.
    static let shortcutName = "Open COROS"
    static let shortcutAddedKey = "corosShortcutAdded"

    /// Guesses at the COROS app's URL scheme; it isn't published. Must match LSApplicationQueriesSchemes.
    static let candidateSchemes = ["coros", "corosapp", "coros-app", "corosfit", "coroswatch", "yftech"]

    static var bundledShortcut: URL? {
        Bundle.main.url(forResource: shortcutName, withExtension: "shortcut")
    }

    static var runShortcutURL: URL? {
        var components = URLComponents(string: "shortcuts://run-shortcut")
        components?.queryItems = [URLQueryItem(name: "name", value: shortcutName)]
        return components?.url
    }

    /// The first guessed COROS scheme this phone can open, or nil if none works.
    static var directURL: URL? {
        candidateSchemes
            .compactMap { URL(string: "\($0)://") }
            .first { UIApplication.shared.canOpenURL($0) }
    }

    /// Runs the shortcut once it's been added, otherwise opens COROS directly if possible.
    static func open(shortcutAdded: Bool) {
        guard let url = shortcutAdded ? runShortcutURL : directURL else { return }
        UIApplication.shared.open(url)
    }
}

/// Share sheet for adding the bundled shortcut to the Shortcuts app.
struct ShortcutShareSheet: UIViewControllerRepresentable {
    let file: URL
    /// Called with true when the runner sent the file somewhere (normally Shortcuts).
    let onFinish: (Bool) -> Void

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        controller.completionWithItemsHandler = { _, completed, _, _ in onFinish(completed) }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
