import SwiftUI

/// Navigation destinations shared by the root stack.
enum AppRoute: Hashable {
    case settings
    case review
}

@main
struct ChessReviewApp: App {
    var body: some Scene {
        WindowGroup {
            RootView()
        }
        // Prefer HTTPS API endpoints — no NSAppTransportSecurity exception needed.
        // Info.plist (separate): set UIFileSharingEnabled + LSSupportsOpeningDocumentsInPlace
        // so Documents/ChessReview/chess-reviews is visible in the Files app.
    }
}

struct RootView: View {
    @State private var path = NavigationPath()

    var body: some View {
        NavigationStack(path: $path) {
            MainView(path: $path)
                .navigationDestination(for: AppRoute.self) { route in
                    switch route {
                    case .settings:
                        SettingsView()
                    case .review:
                        ReviewView()
                    }
                }
        }
    }
}
