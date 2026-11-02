import Foundation

/// UserDefaults wrapper matching Android `Prefs` defaults and clamps.
/// API key lives in Keychain (`KeychainStore`), not UserDefaults.
enum Prefs {
    static let defaultBaseURL = "https://open.bigmodel.cn/api/paas/v4/"
    static let defaultModel = "glm-4.6"
    static let defaultScreenMs: Int = 300
    static let defaultRefineMs: Int = 1500

    private static let defaults = UserDefaults.standard
    private static var migrated = false

    private enum Key {
        static let baseURL = "base_url"
        static let model = "model"
        static let screenMs = "screen_ms"
        static let refineMs = "refine_ms"
        static let deepThink = "deep_think"
        static let onboardingDone = "onboarding_done"
        static let privacyAck = "privacy_ack"
        static let useHostedCoach = "use_hosted_coach"
        static let forceFallbackCoach = "force_fallback_coach"
        static let language = "language"
        static let lichessUsername = "lichess_username"
        static let chessComUsername = "chesscom_username"
    }

    static let hostedCoachURL = "https://coach.mission9lab.com/v1/"

    static func ensureMigrated() {
        guard !migrated else { return }
        KeychainStore.migrateFromUserDefaultsIfNeeded()
        migrated = true
    }

    static var baseURL: String {
        get { defaults.string(forKey: Key.baseURL) ?? defaultBaseURL }
        set { defaults.set(newValue, forKey: Key.baseURL) }
    }

    static var apiKey: String {
        get {
            ensureMigrated()
            return KeychainStore.apiKey
        }
        set {
            ensureMigrated()
            KeychainStore.apiKey = newValue
        }
    }

    static var model: String {
        get { defaults.string(forKey: Key.model) ?? defaultModel }
        set { defaults.set(newValue, forKey: Key.model) }
    }

    static var screenMs: Int {
        get {
            if let raw = defaults.string(forKey: Key.screenMs), let v = Int(raw) { return v }
            if defaults.object(forKey: Key.screenMs) != nil {
                return defaults.integer(forKey: Key.screenMs)
            }
            return defaultScreenMs
        }
        set { defaults.set(String(max(50, newValue)), forKey: Key.screenMs) }
    }

    static var refineMs: Int {
        get {
            if let raw = defaults.string(forKey: Key.refineMs), let v = Int(raw) { return v }
            if defaults.object(forKey: Key.refineMs) != nil {
                return defaults.integer(forKey: Key.refineMs)
            }
            return defaultRefineMs
        }
        set { defaults.set(String(max(100, newValue)), forKey: Key.refineMs) }
    }

    static var deepThink: Bool {
        get { defaults.bool(forKey: Key.deepThink) }
        set { defaults.set(newValue, forKey: Key.deepThink) }
    }

    static var onboardingDone: Bool {
        get { defaults.bool(forKey: Key.onboardingDone) }
        set { defaults.set(newValue, forKey: Key.onboardingDone) }
    }

    static var privacyAck: Bool {
        get { defaults.bool(forKey: Key.privacyAck) }
        set { defaults.set(newValue, forKey: Key.privacyAck) }
    }

    static var hasApiKey: Bool {
        !apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    static var useHostedCoach: Bool {
        get {
            if defaults.object(forKey: Key.useHostedCoach) == nil { return true }
            return defaults.bool(forKey: Key.useHostedCoach)
        }
        set { defaults.set(newValue, forKey: Key.useHostedCoach) }
    }

    static var forceFallbackCoach: Bool {
        get { defaults.bool(forKey: Key.forceFallbackCoach) }
        set { defaults.set(newValue, forKey: Key.forceFallbackCoach) }
    }

    static var language: String {
        get { defaults.string(forKey: Key.language) ?? "system" }
        set { defaults.set(newValue, forKey: Key.language) }
    }

    static var lichessUsername: String {
        get { defaults.string(forKey: Key.lichessUsername) ?? "" }
        set { defaults.set(newValue, forKey: Key.lichessUsername) }
    }

    static var chessComUsername: String {
        get { defaults.string(forKey: Key.chessComUsername) ?? "" }
        set { defaults.set(newValue, forKey: Key.chessComUsername) }
    }

    static var canStartReview: Bool { privacyAck }

    static func resolveLanguage() -> String {
        if language != "system" { return language }
        let tag = Locale.current.language.languageCode?.identifier ?? "en"
        if tag.hasPrefix("zh") { return "zh" }
        if tag == "ja" { return "ja" }
        return "en"
    }
}
