import SwiftUI
import Shared

// UNVERIFIED: written on Windows, never compiled. See HANDOFF.md ("iOS milestone 2").

@main
struct OpenDartsApp: App {
    init() {
        Bridges.register()
    }

    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea()
        }
    }
}

/// Hosts the Compose Multiplatform UI of the :shared module.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.makeMainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
