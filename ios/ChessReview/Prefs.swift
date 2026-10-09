import Foundation

/// UserDefaults wrapper matching Android `Prefs` defaults and clamps.
enum Prefs {
    static let defaultBaseURL = "https://open.bigmodel.cn/api/paas/v4/"
    static let defaultModel = "glm-4.6"
    static let defaultScreenMs: Int = 300
    static let defaultRefineMs: Int = 1500

    private static let defaults = UserDefaults.standard

    private enum Key {
        static let baseURL = "base_url"
        static let apiKey = "api_key"
        static let model = "model"
        static let screenMs = "screen_ms"
        static let refineMs = "refine_ms"
        static let deepThink = "deep_think"
    }

    static var baseURL: String {
        get { defaults.string(forKey: Key.baseURL) ?? defaultBaseURL }
        set { defaults.set(newValue, forKey: Key.baseURL) }
    }

    static var apiKey: String {
        get { defaults.string(forKey: Key.apiKey) ?? "" }
        set { defaults.set(newValue, forKey: Key.apiKey) }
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
}
