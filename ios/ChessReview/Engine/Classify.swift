import Foundation

/// Swift mirror of skills/.../scripts/classify.py — keep thresholds in sync.
enum Classify {
    private static let best = 10
    private static let excellent = 25
    private static let good = 50
    private static let inaccuracy = 100
    private static let mistake = 200

    static func classifyCpl(_ cpl: Int, isBook: Bool = false) -> String {
        if isBook { return "book" }
        let loss = max(0, cpl)
        switch loss {
        case ...best: return "best"
        case ...excellent: return "excellent"
        case ...good: return "good"
        case ...inaccuracy: return "inaccuracy"
        case ...mistake: return "mistake"
        default: return "blunder"
        }
    }

    @discardableResult
    static func annotate(_ analysis: inout [String: Any], bookPlies: Set<Int> = []) -> Double? {
        guard var rows = analysis["rows"] as? [[String: Any]] else { return nil }
        var counts: [String: Int] = [
            "best": 0, "excellent": 0, "good": 0, "book": 0,
            "inaccuracy": 0, "mistake": 0, "blunder": 0, "miss": 0,
        ]
        var userCpls: [Int] = []
        for i in rows.indices {
            var row = rows[i]
            guard (row["is_user"] as? Bool) == true else {
                row["cpl"] = NSNull()
                row["classification"] = NSNull()
                rows[i] = row
                continue
            }
            let raw: Int
            if let refined = row["loss_rank_refined"] as? Int {
                raw = refined
            } else if let refined = row["loss_rank_refined"] as? Double {
                raw = Int(refined)
            } else if let loss = row["loss_rank"] as? Int {
                raw = loss
            } else if let loss = row["loss_rank"] as? Double {
                raw = Int(loss)
            } else {
                raw = 0
            }
            let display = min(max(0, raw), 1000)
            let ply = row["ply"] as? Int ?? -1
            var cls = classifyCpl(display, isBook: bookPlies.contains(ply))
            let before = (row["before_refined"] as? [String: Any]) ?? (row["before"] as? [String: Any])
            let after = (row["after_refined"] as? [String: Any]) ?? (row["after"] as? [String: Any])
            let beforeMate = before?["mate"] as? Int
            let afterMate = after?["mate"] as? Int
            if let bm = beforeMate, bm > 0, (afterMate == nil || afterMate! <= 0), display >= mistake {
                cls = "miss"
            }
            row["cpl"] = display
            row["classification"] = cls
            counts[cls, default: 0] += 1
            userCpls.append(display)
            rows[i] = row
        }
        analysis["rows"] = rows
        analysis["classification_counts"] = counts
        let accuracy = userCpls.isEmpty ? nil : accuracyFromCpls(userCpls)
        if let accuracy {
            analysis["accuracy"] = accuracy
        } else {
            analysis["accuracy"] = NSNull()
        }
        return accuracy
    }

    static func accuracyFromCpls(_ cpls: [Int]) -> Double {
        let scores = cpls.map { cpl -> Double in
            let x = Double(max(0, min(1000, cpl)))
            return 1.0 / (1.0 + pow(x / 90.0, 1.35))
        }
        return (1000.0 * scores.reduce(0, +) / Double(scores.count)).rounded() / 10.0
    }
}
