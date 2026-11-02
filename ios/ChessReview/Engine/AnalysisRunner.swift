import Foundation

/// Kotlin/Python port of the screening loop: brief eval of every position, rank-score loss from
/// the user's perspective, then refine the worst user moves. Output schema matches Android
/// `AnalysisRunner` (`pv_uci` kept as UCI).
enum AnalysisRunner {

    private static let mateSentinel: Int64 = 100_000
    private static let refineCount = 8

    /// python-chess `Mate.score(mate_score=100000)` semantics, flipped to the user's POV.
    private static func rankScore(
        cp: Int?,
        mate: Int?,
        whiteToMove: Bool,
        userIsWhite: Bool
    ) -> Int64 {
        let raw: Int64
        if let mate {
            if mate > 0 {
                raw = mateSentinel - Int64(mate - 1)
            } else if mate < 0 {
                raw = -mateSentinel - Int64(mate + 1)
            } else {
                raw = 0
            }
        } else {
            raw = Int64(cp ?? 0)
        }
        // Engine scores are side-to-move POV; convert like python-chess Score.pov(color).
        return whiteToMove == userIsWhite ? raw : -raw
    }

    private struct E {
        let cp: Int?
        let mate: Int?
        let depth: Int?
        let pv: [String]
        let rank: Int64
    }

    static func analyze(
        engine: WasmUciEngine,
        positions: PositionsFile,
        userColor: String,
        screenMs: Int,
        refineMs: Int,
        onProgress: @escaping (Int, Int) -> Void
    ) async throws -> [String: Any] {
        let states = positions.states
        let plies = positions.plies
        let userIsWhite = userColor == "white"
        let total = (plies + 1) + 2 * refineCount
        var done = 0

        func evalState(_ i: Int, ms: Int) async throws -> E {
            let st = states[i]
            let whiteToMove = st.color == "white"
            let info = try await engine.evaluate(fen: st.fen, movetimeMs: ms)
            return E(
                cp: info.cp,
                mate: info.mate,
                depth: info.depth,
                pv: info.pvUci,
                rank: rankScore(
                    cp: info.cp,
                    mate: info.mate,
                    whiteToMove: whiteToMove,
                    userIsWhite: userIsWhite
                )
            )
        }

        func evalJSON(_ e: E) -> [String: Any] {
            [
                "cp": e.cp.map { $0 as Any } ?? NSNull(),
                "mate": e.mate.map { $0 as Any } ?? NSNull(),
                "rank_score": e.rank,
                "depth": e.depth.map { $0 as Any } ?? NSNull(),
                "pv_uci": e.pv,
            ]
        }

        var evals: [E] = []
        evals.reserveCapacity(plies + 1)
        for i in 0...plies {
            evals.append(try await evalState(i, ms: screenMs))
            done += 1
            onProgress(done, total)
        }

        var rows: [[String: Any]] = []
        var userLosses: [(Int, Int64)] = []
        for i in 0..<plies {
            let before = evals[i]
            let after = evals[i + 1]
            let st = states[i]
            let side = st.color
            let isUser = side == userColor
            let loss = before.rank - after.rank
            // prepare() stores full labels like "12. Nf3" in san — use as-is (avoid double prefix).
            let moveLabel = states[i + 1].san.isEmpty
                ? "\(st.number)" + (side == "white" ? ". " : "… ") + "?"
                : states[i + 1].san
            rows.append([
                "ply": i,
                "move": moveLabel,
                "side": side,
                "is_user": isUser,
                "before": evalJSON(before),
                "after": evalJSON(after),
                "loss_rank": loss,
            ])
            if isUser {
                userLosses.append((i, loss))
            }
        }

        let refined = userLosses.sorted { $0.1 > $1.1 }.prefix(refineCount)
        var refinedPlies: [Int] = []
        for (ply, _) in refined {
            var row = rows[ply]
            let beforeR = try await evalState(ply, ms: refineMs)
            let afterR = try await evalState(ply + 1, ms: refineMs)
            row["before_refined"] = evalJSON(beforeR)
            row["after_refined"] = evalJSON(afterR)
            row["loss_rank_refined"] = beforeR.rank - afterR.rank
            rows[ply] = row
            refinedPlies.append(ply)
            done += 1
            onProgress(done, total)
            done += 1
            onProgress(done, total)
        }

        // Preserve header dictionary as JSON-compatible map.
        let headersJSON: [String: Any] = positions.headers.reduce(into: [:]) { $0[$1.key] = $1.value }

        var analysis: [String: Any] = [
            "engine": engine.engineName,
            "perspective": userColor,
            "screen_seconds": Double(screenMs) / 1000.0,
            "refine_seconds": Double(refineMs) / 1000.0,
            "note": "Scores are from the requested player perspective. rank_score uses an internal mate sentinel; never display it as pawn evaluation. Candidate ranking is not a coaching verdict. classification/accuracy are product heuristics.",
            "headers": headersJSON,
            "rows": rows,
            "refined_plies": refinedPlies,
        ]
        var bookPlies = Set<Int>()
        let eco = (headersJSON["ECO"] as? String) ?? ""
        let opening = (headersJSON["Opening"] as? String) ?? ""
        if !eco.isEmpty || !opening.isEmpty {
            for row in rows {
                if (row["is_user"] as? Bool) == true, let ply = row["ply"] as? Int, ply < 8 {
                    bookPlies.insert(ply)
                }
            }
        }
        Classify.annotate(&analysis, bookPlies: bookPlies)
        return analysis
    }

    /// Pretty-print analysis JSON (UTF-8).
    static func writeJSON(_ analysis: [String: Any], to url: URL) throws {
        let data = try JSONSerialization.data(
            withJSONObject: analysis,
            options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        )
        guard let text = String(data: data, encoding: .utf8) else {
            throw ChessError.message("analysis.json 编码失败")
        }
        try text.write(to: url, atomically: true, encoding: .utf8)
    }
}
