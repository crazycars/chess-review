import Foundation

/// Port of `scripts/move_notes.py`: deterministic per-move replay notes.
enum MoveNotes {

    private static let lossQuiet = 40
    private static let lossSlip = 150

    /// Keys are post-move state indices as strings ("1"…"N"), matching the HTML movelist.
    static func build(
        boards: [Board],
        moves: [Move],
        lessons: [[String: Any]],
        userColor: String,
        analysis: [String: Any]?
    ) -> [String: [String: String]] {
        let userIsWhite = userColor == "white"
        var refined = Set<Int>()
        if let list = analysis?["refined_plies"] as? [Int] {
            refined = Set(list)
        } else if let list = analysis?["refined_plies"] as? [NSNumber] {
            refined = Set(list.map(\.intValue))
        }

        var lossByPly: [Int: Int] = [:]
        if let rows = analysis?["rows"] as? [[String: Any]] {
            for row in rows {
                let ply: Int?
                if let p = row["ply"] as? Int { ply = p }
                else if let n = row["ply"] as? NSNumber { ply = n.intValue }
                else { ply = nil }
                guard let ply else { continue }
                if let refinedLoss = row["loss_rank_refined"] as? Int {
                    lossByPly[ply] = refinedLoss
                } else if let n = row["loss_rank_refined"] as? NSNumber {
                    lossByPly[ply] = n.intValue
                } else if let loss = row["loss_rank"] as? Int {
                    lossByPly[ply] = loss
                } else if let n = row["loss_rank"] as? NSNumber {
                    lossByPly[ply] = n.intValue
                }
            }
        }

        var lessonByAfter: [Int: [String: Any]] = [:]
        for lesson in lessons {
            let ply: Int?
            if let p = lesson["ply"] as? Int { ply = p }
            else if let n = lesson["ply"] as? NSNumber { ply = n.intValue }
            else { ply = nil }
            guard let ply, ply >= 0, ply < moves.count else { continue }
            lessonByAfter[ply + 1] = lesson
        }

        var notes: [String: [String: String]] = [:]
        for (i, move) in moves.enumerated() {
            let afterPly = i + 1
            let before = boards[i]
            let after = boards[i + 1]
            let isUser = before.sideToMove.isWhite == userIsWhite

            if let lesson = lessonByAfter[afterPly] {
                let tag = (lesson["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                let summary = (lesson["summary"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                let text = tag.isEmpty ? summary : "\(tag) · \(summary)"
                let kind = (lesson["positive"] as? Bool) == true ? "positive" : "critical"
                notes[String(afterPly)] = ["text": text, "kind": kind]
                continue
            }

            var (fact, kind) = factSentence(before: before, after: after, move: move)
            var classification: String?
            if isUser, let rows = analysis?["rows"] as? [[String: Any]] {
                let row = rows.first { ($0["ply"] as? Int) == i || ($0["ply"] as? NSNumber)?.intValue == i }
                if let cls = row?["classification"] as? String {
                    classification = cls
                    fact += " \(cls)."
                    if ["inaccuracy", "mistake", "blunder", "miss"].contains(cls) {
                        kind = "slip"
                    }
                } else {
                    let loss = lossByPly[i] ?? 0
                    let (tail, qkind) = qualityTail(loss: loss, isRefined: refined.contains(i))
                    if !tail.isEmpty { fact += tail }
                    if let qkind { kind = qkind }
                }
            }
            var note: [String: String] = ["text": fact, "kind": kind]
            if let classification {
                note["classification"] = classification
            }
            notes[String(afterPly)] = note
        }
        return notes
    }

    private static func sideName(_ board: Board) -> String {
        board.sideToMove.isWhite ? "白方" : "黑方"
    }

    private static func pieceName(_ kind: PieceKind) -> String {
        switch kind {
        case .king: return "王"
        case .queen: return "后"
        case .rook: return "车"
        case .bishop: return "象"
        case .knight: return "马"
        case .pawn: return "兵"
        }
    }

    private static func isCapture(board: Board, move: Move) -> Bool {
        if board[move.to] != nil { return true }
        if let piece = board[move.from], piece.kind == .pawn, let ep = board.epSquare, move.to == ep {
            return true
        }
        return false
    }

    private static func isCastle(board: Board, move: Move) -> (kingside: Bool)? {
        guard let piece = board[move.from], piece.kind == .king else { return nil }
        let df = Square.file(move.to) - Square.file(move.from)
        if abs(df) != 2 { return nil }
        return (kingside: df > 0)
    }

    private static func factSentence(before: Board, after: Board, move: Move) -> (String, String) {
        let side = sideName(before)
        let piece = before[move.from]
        let pname = pieceName(piece?.kind ?? .pawn)
        let toSq = Square.name(move.to)

        var text: String
        var kind: String

        if let castle = isCastle(board: before, move: move) {
            kind = "quiet"
            text = castle.kingside ? "\(side)短易位。" : "\(side)长易位。"
        } else {
            let capture = isCapture(board: before, move: move)
            if let promo = move.promotion {
                let promoName = pieceName(promo)
                if capture {
                    text = "\(side)\(pname)吃到 \(toSq) 并升变为\(promoName)。"
                } else {
                    text = "\(side)\(pname)走到 \(toSq) 并升变为\(promoName)。"
                }
            } else if capture {
                text = "\(side)\(pname)吃到 \(toSq)。"
            } else {
                text = "\(side)\(pname)走到 \(toSq)。"
            }
            kind = capture ? "capture" : "quiet"
        }

        if after.isCheckmate() {
            kind = "check"
            text += " 将死。"
        } else if after.isCheck() {
            kind = "check"
            text += " 将军。"
        }
        return (text, kind)
    }

    private static func qualityTail(loss: Int, isRefined: Bool) -> (String, String?) {
        if isRefined || loss >= lossSlip {
            return (" 值得重点看。", "slip")
        }
        if loss >= lossQuiet {
            return (" 这步后形势变差。", "slip")
        }
        return (" 局面平稳。", nil)
    }
}
