import Foundation

/// Application Support / Documents layout mirroring Android `filesDir`.
enum AppPaths {
    private static let rootName = "ChessReview"

    /// `Library/Application Support/ChessReview/`
    static var applicationSupport: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        let root = base.appendingPathComponent(rootName, isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    /// `Documents/ChessReview/` — published reviews for Files-app visibility.
    static var documents: URL {
        let base = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let root = base.appendingPathComponent(rootName, isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    /// Ephemeral per-run work directory: `Application Support/.../work/{timestamp}/`
    static func makeWorkDirectory() throws -> URL {
        let work = applicationSupport
            .appendingPathComponent("work", isDirectory: true)
            .appendingPathComponent(String(Int(Date().timeIntervalSince1970 * 1000)), isDirectory: true)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        return work
    }

    /// Archived review HTML + PGN.
    static var reviewsDirectory: URL {
        let dir = documents.appendingPathComponent("chess-reviews", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// Cached HTML templates (copied from Bundle on first use).
    static var templatesDirectory: URL {
        applicationSupport.appendingPathComponent("templates", isDirectory: true)
    }

    /// Ensures `review-template.html` and `library-template.html` exist under templates/.
    @discardableResult
    static func ensureTemplates() throws -> URL {
        let dir = templatesDirectory
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        for name in ["review-template.html", "library-template.html"] {
            let out = dir.appendingPathComponent(name)
            if FileManager.default.fileExists(atPath: out.path) { continue }
            guard let src = bundleHTML(named: name) else {
                throw ChessError.message("缺少模板资源：\(name)")
            }
            try FileManager.default.copyItem(at: src, to: out)
        }
        return dir
    }

    private static func bundleHTML(named name: String) -> URL? {
        let stem = String(name.dropLast(5)) // strip ".html"
        if let url = Bundle.main.url(forResource: stem, withExtension: "html") { return url }
        if let url = Bundle.main.url(forResource: stem, withExtension: "html", subdirectory: "Resources") {
            return url
        }
        return Bundle.main.urls(forResourcesWithExtension: "html", subdirectory: nil)?
            .first(where: { $0.lastPathComponent == name })
    }
}
