// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
import Foundation

/// One ply snapshot matching Android / prepare_game.py `positions.json`.
public struct PositionState: Codable, Sendable, Equatable {
    public var fen: String
    public var san: String
    public var from: String
    public var to: String
    public var turn: String
    public var color: String
    public var number: Int
    public var check: String
    public var mate: Bool

    public init(
        fen: String,
        san: String = "",
        from: String = "",
        to: String = "",
        turn: String,
        color: String,
        number: Int,
        check: String = "",
        mate: Bool = false
    ) {
        self.fen = fen
        self.san = san
        self.from = from
        self.to = to
        self.turn = turn
        self.color = color
        self.number = number
        self.check = check
        self.mate = mate
    }
}

public struct PositionsFile: Codable, Sendable, Equatable {
    public var headers: [String: String]
    public var plies: Int
    public var result: String
    public var states: [PositionState]

    public init(headers: [String: String], plies: Int, result: String, states: [PositionState]) {
        self.headers = headers
        self.plies = plies
        self.result = result
        self.states = states
    }
}

public enum GameModels {

    /// e.g. `"12. Nf3"` / `"12… e5"` (unicode ellipsis, matching python-chess style labels).
    public static func label(board: Board, move: Move) -> String {
        let num = board.fullmoveNumber
        let prefix = board.sideToMove.isWhite ? ". " : "… "
        return "\(num)\(prefix)\(MoveSAN.formatSAN(board: board, move: move))"
    }

    /// Snapshot of `board` (current side to move). `move` is the move that produced this position.
    public static func snapshot(board: Board, move: Move? = nil, san: String = "") -> PositionState {
        let inCheck = board.isCheck()
        let checkSq: String
        if inCheck, let k = board.kingSquare(of: board.sideToMove) {
            checkSq = Square.name(k)
        } else {
            checkSq = ""
        }
        return PositionState(
            fen: board.fen(),
            san: san,
            from: move.map { Square.name($0.from) } ?? "",
            to: move.map { Square.name($0.to) } ?? "",
            turn: board.sideToMove.isWhite ? "白方" : "黑方",
            color: board.sideToMove.isWhite ? "white" : "black",
            number: board.fullmoveNumber,
            check: checkSq,
            mate: board.isCheckmate()
        )
    }

    /// Validate one PGN and write `input.pgn`, `normalized.pgn`, `positions.json` under `outDir`.
    @discardableResult
    public static func prepare(pgnText: String, outDir: URL, gameIndex: Int? = nil) throws -> (verifiedPlies: Int, headers: [String: String]) {
        let fm = FileManager.default
        try fm.createDirectory(at: outDir, withIntermediateDirectories: true)

        let inputURL = outDir.appendingPathComponent("input.pgn")
        guard let inputData = pgnText.data(using: .utf8) else {
            throw ChessError.pgn("棋谱校验失败：无法编码 PGN 文本。")
        }
        try inputData.write(to: inputURL)

        let game: PGNGame
        let normalized: String
        do {
            (game, normalized) = try PGN.load(pgnText, gameIndex: gameIndex)
        } catch {
            let msg = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            throw ChessError.pgn("棋谱校验失败：\(msg)")
        }

        let normalizedURL = outDir.appendingPathComponent("normalized.pgn")
        guard let normalizedData = normalized.data(using: .utf8) else {
            throw ChessError.pgn("棋谱校验失败：无法编码规范化 PGN。")
        }
        try normalizedData.write(to: normalizedURL)

        var board = try Board(fen: game.startFen)
        var states: [PositionState] = [snapshot(board: board)]
        for move in game.moves {
            let sanLabel = label(board: board, move: move)
            board.make(move)
            states.append(snapshot(board: board, move: move, san: sanLabel))
        }

        let positions = PositionsFile(
            headers: game.headers,
            plies: game.moves.count,
            result: game.headers["Result"] ?? game.result,
            states: states
        )

        // Keep Chinese readable (no escaping non-ASCII) — JSONSerialization matches ensure_ascii=False
        let obj: [String: Any] = [
            "headers": positions.headers,
            "plies": positions.plies,
            "result": positions.result,
            "states": positions.states.map { state -> [String: Any] in
                [
                    "fen": state.fen,
                    "san": state.san,
                    "from": state.from,
                    "to": state.to,
                    "turn": state.turn,
                    "color": state.color,
                    "number": state.number,
                    "check": state.check,
                    "mate": state.mate
                ]
            }
        ]
        let data = try JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted, .sortedKeys])
        try data.write(to: outDir.appendingPathComponent("positions.json"))

        return (verifiedPlies: game.moves.count, headers: game.headers)
    }
}
