import Foundation

/// Orchestrates prepare → Stockfish screening → LLM coaching → build+validate → archive → library.
/// LLM step retries up to 3 times with the builder's validation error (matching Android `Pipeline`).
enum Pipeline {

    struct Result: Sendable {
        let html: URL
        let pgn: URL
    }

    static func run(
        pgnText: String,
        userColor: String,
        onStep: @escaping @Sendable (String) -> Void,
        onProgress: @escaping @Sendable (Int, Int) -> Void
    ) async throws -> Result {
        let templateDir = try AppPaths.ensureTemplates()
        let work = try AppPaths.makeWorkDirectory()

        onStep("校验棋谱…")
        let prep = try GameModels.prepare(pgnText: pgnText, outDir: work)
        let headers = prep.headers
        let opponent: String
        if userColor == "white" {
            opponent = headers["Black"] ?? "?"
        } else {
            opponent = headers["White"] ?? "?"
        }
        onStep("校验通过：\(prep.verifiedPlies) 个半回合 · 对手 \(opponent)")

        onStep("启动内置 Stockfish…")
        let engine = WasmUciEngine()
        let analysis: [String: Any]
        do {
            try await engine.start()
            let threads = max(1, min(4, ProcessInfo.processInfo.activeProcessorCount / 2))
            try await engine.configure(threads: threads, hashMb: 128)
            onStep("\(engine.engineName) 全盘筛查…")

            let positionsURL = work.appendingPathComponent("positions.json")
            let positionsData = try Data(contentsOf: positionsURL)
            let positions = try JSONDecoder().decode(PositionsFile.self, from: positionsData)

            analysis = try await AnalysisRunner.analyze(
                engine: engine,
                positions: positions,
                userColor: userColor,
                screenMs: Prefs.screenMs,
                refineMs: Prefs.refineMs,
                onProgress: onProgress
            )
            try await engine.close()
        } catch {
            await engine.close()
            throw error
        }

        let analysisURL = work.appendingPathComponent("analysis.json")
        try AnalysisRunner.writeJSON(analysis, to: analysisURL)

        let positionsURL = work.appendingPathComponent("positions.json")
        let positions = try JSONDecoder().decode(
            PositionsFile.self,
            from: Data(contentsOf: positionsURL)
        )

        let archiveDate: String = {
            let f = DateFormatter()
            f.calendar = Calendar(identifier: .gregorian)
            f.locale = Locale(identifier: "en_US_POSIX")
            f.timeZone = .current
            f.dateFormat = "yyyy-MM-dd"
            return f.string(from: Date())
        }()
        let timezone = TimeZone.current.identifier

        let language = Prefs.resolveLanguage()

        func finish(reviewObject: [String: Any]) throws -> Result {
            var obj = reviewObject
            obj["language"] = language
            let data = try JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted])
            try data.write(to: work.appendingPathComponent("review.json"))
            let staging = work.appendingPathComponent("site-staging-final", isDirectory: true)
            try FileManager.default.createDirectory(at: staging, withIntermediateDirectories: true)
            onStep("构建并校验网页…")
            _ = try ReviewBuilder.build(
                pgnPath: work.appendingPathComponent("normalized.pgn"),
                reviewJSONPath: work.appendingPathComponent("review.json"),
                outDir: staging,
                templatePath: templateDir.appendingPathComponent("review-template.html"),
                analysisPath: analysisURL
            )
            onStep("归档到复盘档案…")
            let reviewsDir = AppPaths.reviewsDirectory
            let html = try archive(staging: staging, reviewsDir: reviewsDir)
            let pgn = html.deletingPathExtension().appendingPathExtension("pgn")
            _ = try LibraryBuilder.build(
                directory: reviewsDir,
                templatePath: templateDir.appendingPathComponent("library-template.html")
            )
            onStep("完成 ✓")
            return Result(html: html, pgn: pgn)
        }

        func runFallback(reason: String) throws -> Result {
            onStep("引擎离线复盘（\(reason)）…")
            let review = try FallbackReview.build(
                analysis: analysis,
                positions: positions,
                userColor: userColor,
                archiveDate: archiveDate,
                timezone: timezone,
                language: language
            )
            return try finish(reviewObject: review)
        }

        if Prefs.forceFallbackCoach || (!Prefs.useHostedCoach && !Prefs.hasApiKey) {
            return try runFallback(reason: Prefs.forceFallbackCoach ? "forced" : "no-key")
        }

        let prompt = CoachPrompt.build(
            positions: positions,
            analysis: analysis,
            userColor: userColor,
            archiveDate: archiveDate,
            timezone: timezone
        )
        let system = prompt.system
        let baseUser = prompt.user
        let coachURL = Prefs.useHostedCoach ? Prefs.hostedCoachURL : Prefs.baseURL
        let coachKey = Prefs.useHostedCoach
            ? "device-\(UUID().uuidString)"
            : Prefs.apiKey
        let coach = LlmCoach(
            baseURL: coachURL,
            apiKey: coachKey,
            model: Prefs.model,
            deepThink: Prefs.deepThink
        )

        var lastError: Error?
        let shownChars = ProgressCounter()
        for attempt in 1...3 {
            let user: String
            if attempt == 1 {
                user = baseUser
            } else {
                let msg = (lastError as? LocalizedError)?.errorDescription
                    ?? lastError?.localizedDescription
                    ?? String(describing: lastError)
                user = baseUser
                    + "\n\n上一次输出未能通过规则校验，错误是：\n"
                    + msg
                    + "\n请修正问题后重新输出完整的 JSON 对象。"
            }
            onStep(attempt == 1 ? "AI 撰写讲解…" : "AI 修正讲解…")

            let reviewJSON: String
            do {
                reviewJSON = try await coach.complete(system: system, user: user) { reasoning, content in
                    let total = shownChars.update(reasoning + content)
                    let step: String
                    if content > 0 {
                        step = "AI 正在撰写讲解（累计输出 \(total) 字）…"
                    } else if reasoning > 0 {
                        step = "AI 思考中（累计输出 \(total) 字，深度思考可能需要几分钟）…"
                    } else {
                        step = "等待 AI 响应…"
                    }
                    onStep(step)
                }
            } catch {
                return try runFallback(reason: error.localizedDescription)
            }

            do {
                guard let data = reviewJSON.data(using: .utf8),
                      var obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                    throw ChessError.message("invalid review json")
                }
                obj["language"] = language
                return try finish(reviewObject: obj)
            } catch {
                lastError = error
                if attempt == 3 {
                    return try runFallback(reason: error.localizedDescription)
                }
                continue
            }
        }
        return try runFallback(reason: lastError?.localizedDescription ?? "exhausted")
    }

    /// Copy staging HTML+PGN into chess-reviews/, suffixing `_02`/`_03`/… on name conflicts.
    private static func archive(staging: URL, reviewsDir: URL) throws -> URL {
        try FileManager.default.createDirectory(at: reviewsDir, withIntermediateDirectories: true)
        let staged = try FileManager.default.contentsOfDirectory(
            at: staging,
            includingPropertiesForKeys: nil
        )
        let stagedHTML = staged.filter { $0.pathExtension.lowercased() == "html" }
        guard stagedHTML.count == 1, let html = stagedHTML.first else {
            throw ChessError.message("暂存目录中没有生成 HTML")
        }

        var target = reviewsDir.appendingPathComponent(html.lastPathComponent)
        var n = 2
        while FileManager.default.fileExists(atPath: target.path) {
            let stem = html.deletingPathExtension().lastPathComponent
            let suffix = String(format: "_%02d", n)
            target = reviewsDir.appendingPathComponent(stem + suffix + ".html")
            n += 1
        }
        try FileManager.default.copyItem(at: html, to: target)

        let pgns = staged.filter { $0.pathExtension.lowercased() == "pgn" }
        for pgn in pgns {
            let dest = target.deletingPathExtension().appendingPathExtension("pgn")
            if !FileManager.default.fileExists(atPath: dest.path) {
                try FileManager.default.copyItem(at: pgn, to: dest)
            }
        }
        return target
    }
}

/// Monotonic character counter shared across LLM stream callbacks.
private final class ProgressCounter: @unchecked Sendable {
    private var value = 0
    private let lock = NSLock()

    func update(_ candidate: Int) -> Int {
        lock.lock()
        defer { lock.unlock() }
        value = max(value, candidate)
        return value
    }
}
