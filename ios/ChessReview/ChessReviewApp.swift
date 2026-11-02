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
    }
}

struct RootView: View {
    @State private var path = NavigationPath()
    @State private var showOnboarding = !Prefs.onboardingDone || !Prefs.privacyAck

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
        .fullScreenCover(isPresented: $showOnboarding) {
            OnboardingView { loadSample in
                showOnboarding = false
                if loadSample {
                    NotificationCenter.default.post(name: .loadSamplePGN, object: nil)
                }
            }
        }
        .onAppear {
            Prefs.ensureMigrated()
        }
    }
}

extension Notification.Name {
    static let loadSamplePGN = Notification.Name("loadSamplePGN")
}
