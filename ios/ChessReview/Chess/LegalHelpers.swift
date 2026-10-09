// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
import Foundation

/// Helpers mirroring Android `android_bridge._legal_sans` / `_pv_san`.
public enum LegalHelpers {

    /// All legal moves from `fen` as SAN strings (order follows generation order).
    public static func legalSans(fen: String) -> [String] {
        guard let board = try? Board(fen: fen) else { return [] }
        return board.legalMoves().map { MoveSAN.formatSAN(board: board, move: $0) }
    }

    /// Convert a UCI PV into SAN from `fen`, up to `count` plies. Stops on the first illegal/unparseable move.
    public static func pvSan(fen: String, pvUci: [String], count: Int = 10) -> [String] {
        guard var board = try? Board(fen: fen), !pvUci.isEmpty else { return [] }
        var result: [String] = []
        for uci in pvUci.prefix(count) {
            guard let move = try? MoveSAN.parseUCI(uci), board.isLegal(move) else { break }
            result.append(MoveSAN.formatSAN(board: board, move: move))
            board.make(move)
        }
        return result
    }
}
