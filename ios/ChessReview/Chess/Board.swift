// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
import Foundation

// MARK: - Square helpers (a1 = 0 … h8 = 63)

public enum Square {
    public static let count = 64

    public static func from(file: Int, rank: Int) -> Int {
        file + rank * 8
    }

    public static func file(_ sq: Int) -> Int { sq & 7 }
    public static func rank(_ sq: Int) -> Int { sq >> 3 }

    public static func name(_ sq: Int) -> String {
        guard sq >= 0, sq < 64 else { return "" }
        let f = Character(UnicodeScalar(97 + file(sq))!)
        let r = Character(UnicodeScalar(49 + rank(sq))!)
        return String([f, r])
    }

    public static func parse(_ name: String) -> Int? {
        let s = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard s.count == 2,
              let fc = s.first, let rc = s.last,
              let f = fc.asciiValue, let r = rc.asciiValue,
              f >= 97, f <= 104, r >= 49, r <= 56 else { return nil }
        return from(file: Int(f - 97), rank: Int(r - 49))
    }

    public static func isValid(_ sq: Int) -> Bool { sq >= 0 && sq < 64 }
}

// MARK: - Color / Piece

public enum ChessColor: Int, Codable, Sendable, CaseIterable {
    case white = 0
    case black = 1

    public var opposite: ChessColor { self == .white ? .black : .white }
    public var isWhite: Bool { self == .white }
}

public enum PieceKind: Int, Codable, Sendable, CaseIterable {
    case pawn = 0
    case knight = 1
    case bishop = 2
    case rook = 3
    case queen = 4
    case king = 5

    public var fenChar: Character {
        switch self {
        case .pawn: return "p"
        case .knight: return "n"
        case .bishop: return "b"
        case .rook: return "r"
        case .queen: return "q"
        case .king: return "k"
        }
    }

    public static func from(fenChar c: Character) -> PieceKind? {
        switch c.lowercased().first {
        case "p": return .pawn
        case "n": return .knight
        case "b": return .bishop
        case "r": return .rook
        case "q": return .queen
        case "k": return .king
        default: return nil
        }
    }
}

public struct Piece: Equatable, Hashable, Codable, Sendable {
    public var color: ChessColor
    public var kind: PieceKind

    public init(color: ChessColor, kind: PieceKind) {
        self.color = color
        self.kind = kind
    }

    public var fenChar: Character {
        let base = kind.fenChar
        return color.isWhite ? Character(base.uppercased()) : base
    }

    public static func from(fenChar c: Character) -> Piece? {
        guard let kind = PieceKind.from(fenChar: c) else { return nil }
        let isWhite = c.isUppercase
        return Piece(color: isWhite ? .white : .black, kind: kind)
    }
}

// MARK: - Move / Castling

public struct CastlingRights: OptionSet, Codable, Sendable, Hashable {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }

    public static let whiteKingSide = CastlingRights(rawValue: 1 << 0)
    public static let whiteQueenSide = CastlingRights(rawValue: 1 << 1)
    public static let blackKingSide = CastlingRights(rawValue: 1 << 2)
    public static let blackQueenSide = CastlingRights(rawValue: 1 << 3)
    public static let all: CastlingRights = [.whiteKingSide, .whiteQueenSide, .blackKingSide, .blackQueenSide]
    public static let none: CastlingRights = []

    public var fen: String {
        var s = ""
        if contains(.whiteKingSide) { s.append("K") }
        if contains(.whiteQueenSide) { s.append("Q") }
        if contains(.blackKingSide) { s.append("k") }
        if contains(.blackQueenSide) { s.append("q") }
        return s.isEmpty ? "-" : s
    }

    public static func from(fen: String) -> CastlingRights {
        if fen == "-" { return .none }
        var r: CastlingRights = .none
        for c in fen {
            switch c {
            case "K": r.insert(.whiteKingSide)
            case "Q": r.insert(.whiteQueenSide)
            case "k": r.insert(.blackKingSide)
            case "q": r.insert(.blackQueenSide)
            default: break
            }
        }
        return r
    }
}

public struct Move: Equatable, Hashable, Codable, Sendable {
    public var from: Int
    public var to: Int
    /// Promotion piece kind (queen/rook/bishop/knight), nil otherwise.
    public var promotion: PieceKind?

    public init(from: Int, to: Int, promotion: PieceKind? = nil) {
        self.from = from
        self.to = to
        self.promotion = promotion
    }

    public var uci: String {
        var s = Square.name(from) + Square.name(to)
        if let p = promotion {
            s.append(p.fenChar)
        }
        return s
    }
}

private struct UndoInfo: Sendable {
    var move: Move
    var captured: Piece?
    var castling: CastlingRights
    var epSquare: Int?
    var halfmove: Int
    var fullmove: Int
    var wasEnPassant: Bool
    var wasCastle: Bool
}

// MARK: - Board

/// Mailbox chess board for standard chess (no Chess960).
public struct Board: Sendable {
    public private(set) var squares: [Piece?]
    public private(set) var sideToMove: ChessColor
    public private(set) var castling: CastlingRights
    /// Destination square of a double-pawn push (empty if none).
    public private(set) var epSquare: Int?
    public private(set) var halfmoveClock: Int
    public private(set) var fullmoveNumber: Int

    private var undoStack: [UndoInfo] = []

    public static let startFen =
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    public init() {
        squares = Array(repeating: nil, count: 64)
        sideToMove = .white
        castling = .all
        epSquare = nil
        halfmoveClock = 0
        fullmoveNumber = 1
        do {
            try setFen(Self.startFen)
        } catch {
            assertionFailure("start FEN must parse: \(error)")
        }
    }

    public init(fen: String) throws {
        squares = Array(repeating: nil, count: 64)
        sideToMove = .white
        castling = .none
        epSquare = nil
        halfmoveClock = 0
        fullmoveNumber = 1
        try setFen(fen)
    }

    // MARK: FEN

    public func fen() -> String {
        var ranks: [String] = []
        for rank in stride(from: 7, through: 0, by: -1) {
            var empty = 0
            var part = ""
            for file in 0..<8 {
                if let p = squares[Square.from(file: file, rank: rank)] {
                    if empty > 0 { part += String(empty); empty = 0 }
                    part.append(p.fenChar)
                } else {
                    empty += 1
                }
            }
            if empty > 0 { part += String(empty) }
            ranks.append(part)
        }
        let ep = epSquare.map { Square.name($0) } ?? "-"
        return "\(ranks.joined(separator: "/")) \(sideToMove.isWhite ? "w" : "b") \(castling.fen) \(ep) \(halfmoveClock) \(fullmoveNumber)"
    }

    public mutating func setFen(_ fen: String) throws {
        let parts = fen.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard parts.count >= 4 else {
            throw ChessError.invalidFen("FEN 字段不足：\(fen)")
        }
        let placement = parts[0]
        let turn = parts[1]
        let castle = parts[2]
        let ep = parts[3]
        let half = parts.count > 4 ? Int(parts[4]) ?? 0 : 0
        let full = parts.count > 5 ? Int(parts[5]) ?? 1 : 1

        var next = Array(repeating: Optional<Piece>.none, count: 64)
        let ranks = placement.split(separator: "/", omittingEmptySubsequences: false)
        guard ranks.count == 8 else {
            throw ChessError.invalidFen("FEN 行数不是 8：\(fen)")
        }
        for (ri, rankStr) in ranks.enumerated() {
            let rank = 7 - ri
            var file = 0
            for ch in rankStr {
                if let d = ch.wholeNumberValue {
                    file += d
                    if file > 8 { throw ChessError.invalidFen("FEN 行过宽：\(fen)") }
                } else if let piece = Piece.from(fenChar: ch) {
                    if file >= 8 { throw ChessError.invalidFen("FEN 行过宽：\(fen)") }
                    next[Square.from(file: file, rank: rank)] = piece
                    file += 1
                } else {
                    throw ChessError.invalidFen("非法棋子字符：\(ch)")
                }
            }
            if file != 8 {
                throw ChessError.invalidFen("FEN 行宽度不是 8：\(fen)")
            }
        }

        guard turn == "w" || turn == "b" else {
            throw ChessError.invalidFen("非法行棋方：\(turn)")
        }
        let epSq: Int?
        if ep == "-" {
            epSq = nil
        } else {
            guard let sq = Square.parse(ep) else {
                throw ChessError.invalidFen("非法吃过路兵格：\(ep)")
            }
            epSq = sq
        }

        squares = next
        sideToMove = turn == "w" ? .white : .black
        castling = CastlingRights.from(fen: castle)
        epSquare = epSq
        halfmoveClock = max(0, half)
        fullmoveNumber = max(1, full)
        undoStack.removeAll(keepingCapacity: true)
    }

    // MARK: Queries

    public subscript(sq: Int) -> Piece? {
        get { Square.isValid(sq) ? squares[sq] : nil }
    }

    public func kingSquare(of color: ChessColor) -> Int? {
        for i in 0..<64 {
            if let p = squares[i], p.color == color, p.kind == .king { return i }
        }
        return nil
    }

    public func isCheck(for color: ChessColor? = nil) -> Bool {
        let c = color ?? sideToMove
        guard let k = kingSquare(of: c) else { return false }
        return isSquareAttacked(k, by: c.opposite)
    }

    public func isCheckmate() -> Bool {
        isCheck() && legalMoves().isEmpty
    }

    public func isStalemate() -> Bool {
        !isCheck() && legalMoves().isEmpty
    }

    /// Structural validity (exactly one king each, no opposite side in check on our turn, pawns not on back rank).
    public func isValid() -> Bool {
        var wk = 0, bk = 0
        for i in 0..<64 {
            guard let p = squares[i] else { continue }
            if p.kind == .king {
                if p.color == .white { wk += 1 } else { bk += 1 }
            }
            if p.kind == .pawn {
                let r = Square.rank(i)
                if r == 0 || r == 7 { return false }
            }
        }
        guard wk == 1, bk == 1 else { return false }
        // Side not to move must not be in check (illegal position).
        if isCheck(for: sideToMove.opposite) { return false }
        return true
    }

    // MARK: Move make / unmake

    public mutating func make(_ move: Move) {
        guard let moving = squares[move.from] else { return }
        let savedCastling = castling
        let savedEP = epSquare
        let savedHalf = halfmoveClock
        let savedFull = fullmoveNumber

        var captured: Piece? = squares[move.to]
        var wasEP = false
        var wasCastle = false

        // En passant
        if moving.kind == .pawn, let ep = epSquare, move.to == ep, captured == nil {
            let capSq = moving.color.isWhite ? move.to - 8 : move.to + 8
            captured = squares[capSq]
            squares[capSq] = nil
            wasEP = true
        }

        // Castling: move rook
        if moving.kind == .king {
            let df = Square.file(move.to) - Square.file(move.from)
            if abs(df) == 2 {
                wasCastle = true
                let rank = Square.rank(move.from)
                if df > 0 {
                    let rookFrom = Square.from(file: 7, rank: rank)
                    let rookTo = Square.from(file: 5, rank: rank)
                    squares[rookTo] = squares[rookFrom]
                    squares[rookFrom] = nil
                } else {
                    let rookFrom = Square.from(file: 0, rank: rank)
                    let rookTo = Square.from(file: 3, rank: rank)
                    squares[rookTo] = squares[rookFrom]
                    squares[rookFrom] = nil
                }
            }
        }

        squares[move.to] = moving
        squares[move.from] = nil

        if let promo = move.promotion, moving.kind == .pawn {
            squares[move.to] = Piece(color: moving.color, kind: promo)
        }

        updateCastlingRightsAfter(move: move, moving: moving)

        if moving.kind == .pawn, abs(Square.rank(move.to) - Square.rank(move.from)) == 2 {
            epSquare = Square.from(
                file: Square.file(move.from),
                rank: (Square.rank(move.from) + Square.rank(move.to)) / 2
            )
        } else {
            epSquare = nil
        }

        if moving.kind == .pawn || captured != nil {
            halfmoveClock = 0
        } else {
            halfmoveClock += 1
        }
        if !sideToMove.isWhite {
            fullmoveNumber += 1
        }
        sideToMove = sideToMove.opposite

        undoStack.append(UndoInfo(
            move: move,
            captured: captured,
            castling: savedCastling,
            epSquare: savedEP,
            halfmove: savedHalf,
            fullmove: savedFull,
            wasEnPassant: wasEP,
            wasCastle: wasCastle
        ))
    }

    public mutating func unmake() {
        guard let info = undoStack.popLast() else { return }
        let move = info.move
        sideToMove = sideToMove.opposite
        castling = info.castling
        epSquare = info.epSquare
        halfmoveClock = info.halfmove
        fullmoveNumber = info.fullmove

        let movingColor = sideToMove
        var piece = squares[move.to]
        if let promo = move.promotion {
            // Restore pawn
            piece = Piece(color: movingColor, kind: .pawn)
            _ = promo
        }

        squares[move.from] = piece
        squares[move.to] = nil

        if info.wasCastle {
            let rank = Square.rank(move.from)
            let df = Square.file(move.to) - Square.file(move.from)
            if df > 0 {
                let rookFrom = Square.from(file: 7, rank: rank)
                let rookTo = Square.from(file: 5, rank: rank)
                squares[rookFrom] = squares[rookTo]
                squares[rookTo] = nil
            } else {
                let rookFrom = Square.from(file: 0, rank: rank)
                let rookTo = Square.from(file: 3, rank: rank)
                squares[rookFrom] = squares[rookTo]
                squares[rookTo] = nil
            }
        }

        if info.wasEnPassant, let cap = info.captured {
            let capSq = movingColor.isWhite ? move.to - 8 : move.to + 8
            squares[capSq] = cap
        } else if let cap = info.captured {
            squares[move.to] = cap
        }
    }

    public mutating func pushCopy(_ move: Move) -> Board {
        var copy = self
        copy.undoStack = []
        copy.make(move)
        return copy
    }

    private mutating func updateCastlingRightsAfter(move: Move, moving: Piece) {
        if moving.kind == .king {
            if moving.color == .white {
                castling.remove([.whiteKingSide, .whiteQueenSide])
            } else {
                castling.remove([.blackKingSide, .blackQueenSide])
            }
        }
        func clearRookCorner(_ sq: Int) {
            switch sq {
            case 0: castling.remove(.whiteQueenSide)
            case 7: castling.remove(.whiteKingSide)
            case 56: castling.remove(.blackQueenSide)
            case 63: castling.remove(.blackKingSide)
            default: break
            }
        }
        if moving.kind == .rook {
            clearRookCorner(move.from)
        }
        // Capturing a rook (or vacating via capture on its square) clears that side's right.
        clearRookCorner(move.to)
    }

    // MARK: Attack detection

    public func isSquareAttacked(_ sq: Int, by color: ChessColor) -> Bool {
        // Pawns
        let pawnDir = color.isWhite ? 1 : -1
        for df in [-1, 1] {
            let f = Square.file(sq) - df
            let r = Square.rank(sq) - pawnDir
            if f >= 0, f < 8, r >= 0, r < 8 {
                let s = Square.from(file: f, rank: r)
                if let p = squares[s], p.color == color, p.kind == .pawn { return true }
            }
        }
        // Knights
        for (df, dr) in Self.knightDeltas {
            let f = Square.file(sq) + df
            let r = Square.rank(sq) + dr
            if f >= 0, f < 8, r >= 0, r < 8 {
                let s = Square.from(file: f, rank: r)
                if let p = squares[s], p.color == color, p.kind == .knight { return true }
            }
        }
        // King
        for (df, dr) in Self.kingDeltas {
            let f = Square.file(sq) + df
            let r = Square.rank(sq) + dr
            if f >= 0, f < 8, r >= 0, r < 8 {
                let s = Square.from(file: f, rank: r)
                if let p = squares[s], p.color == color, p.kind == .king { return true }
            }
        }
        // Bishop / Queen diagonals
        if slidingAttack(sq, by: color, deltas: Self.bishopDeltas, kinds: [.bishop, .queen]) { return true }
        // Rook / Queen orthogonals
        if slidingAttack(sq, by: color, deltas: Self.rookDeltas, kinds: [.rook, .queen]) { return true }
        return false
    }

    private func slidingAttack(_ sq: Int, by color: ChessColor, deltas: [(Int, Int)], kinds: Set<PieceKind>) -> Bool {
        for (df, dr) in deltas {
            var f = Square.file(sq) + df
            var r = Square.rank(sq) + dr
            while f >= 0, f < 8, r >= 0, r < 8 {
                let s = Square.from(file: f, rank: r)
                if let p = squares[s] {
                    if p.color == color, kinds.contains(p.kind) { return true }
                    break
                }
                f += df
                r += dr
            }
        }
        return false
    }

    // MARK: Legal move generation

    public func legalMoves() -> [Move] {
        var result: [Move] = []
        let us = sideToMove
        for from in 0..<64 {
            guard let p = squares[from], p.color == us else { continue }
            generatePseudoLegal(from: from, piece: p, into: &result)
        }
        // Filter: leave own king safe
        var legal: [Move] = []
        legal.reserveCapacity(result.count)
        var board = self
        board.undoStack = []
        for m in result {
            board.make(m)
            let safe = !board.isCheck(for: us)
            board.unmake()
            if safe { legal.append(m) }
        }
        return legal
    }

    public func isLegal(_ move: Move) -> Bool {
        legalMoves().contains(move)
    }

    private func generatePseudoLegal(from: Int, piece: Piece, into moves: inout [Move]) {
        switch piece.kind {
        case .pawn:
            generatePawn(from: from, color: piece.color, into: &moves)
        case .knight:
            generateLeaper(from: from, color: piece.color, deltas: Self.knightDeltas, into: &moves)
        case .bishop:
            generateSlider(from: from, color: piece.color, deltas: Self.bishopDeltas, into: &moves)
        case .rook:
            generateSlider(from: from, color: piece.color, deltas: Self.rookDeltas, into: &moves)
        case .queen:
            generateSlider(from: from, color: piece.color, deltas: Self.queenDeltas, into: &moves)
        case .king:
            generateLeaper(from: from, color: piece.color, deltas: Self.kingDeltas, into: &moves)
            generateCastling(from: from, color: piece.color, into: &moves)
        }
    }

    private func generatePawn(from: Int, color: ChessColor, into moves: inout [Move]) {
        let dir = color.isWhite ? 1 : -1
        let startRank = color.isWhite ? 1 : 6
        let promoRank = color.isWhite ? 7 : 0
        let f = Square.file(from)
        let r = Square.rank(from)

        // Single push
        let r1 = r + dir
        if r1 >= 0, r1 < 8 {
            let to = Square.from(file: f, rank: r1)
            if squares[to] == nil {
                addPawnMoves(from: from, to: to, promoRank: promoRank, into: &moves)
                // Double push
                if r == startRank {
                    let r2 = r + 2 * dir
                    let to2 = Square.from(file: f, rank: r2)
                    if squares[to2] == nil {
                        moves.append(Move(from: from, to: to2))
                    }
                }
            }
        }
        // Captures
        for df in [-1, 1] {
            let nf = f + df
            let nr = r + dir
            if nf < 0 || nf > 7 || nr < 0 || nr > 7 { continue }
            let to = Square.from(file: nf, rank: nr)
            if let victim = squares[to], victim.color != color {
                addPawnMoves(from: from, to: to, promoRank: promoRank, into: &moves)
            } else if let ep = epSquare, to == ep {
                moves.append(Move(from: from, to: to))
            }
        }
    }

    private func addPawnMoves(from: Int, to: Int, promoRank: Int, into moves: inout [Move]) {
        if Square.rank(to) == promoRank {
            for kind in [PieceKind.queen, .rook, .bishop, .knight] {
                moves.append(Move(from: from, to: to, promotion: kind))
            }
        } else {
            moves.append(Move(from: from, to: to))
        }
    }

    private func generateLeaper(from: Int, color: ChessColor, deltas: [(Int, Int)], into moves: inout [Move]) {
        for (df, dr) in deltas {
            let f = Square.file(from) + df
            let r = Square.rank(from) + dr
            if f < 0 || f > 7 || r < 0 || r > 7 { continue }
            let to = Square.from(file: f, rank: r)
            if let p = squares[to] {
                if p.color != color { moves.append(Move(from: from, to: to)) }
            } else {
                moves.append(Move(from: from, to: to))
            }
        }
    }

    private func generateSlider(from: Int, color: ChessColor, deltas: [(Int, Int)], into moves: inout [Move]) {
        for (df, dr) in deltas {
            var f = Square.file(from) + df
            var r = Square.rank(from) + dr
            while f >= 0, f < 8, r >= 0, r < 8 {
                let to = Square.from(file: f, rank: r)
                if let p = squares[to] {
                    if p.color != color { moves.append(Move(from: from, to: to)) }
                    break
                }
                moves.append(Move(from: from, to: to))
                f += df
                r += dr
            }
        }
    }

    private func generateCastling(from: Int, color: ChessColor, into moves: inout [Move]) {
        // Only from e1 / e8 in standard chess
        let expected = color.isWhite ? Square.parse("e1")! : Square.parse("e8")!
        guard from == expected else { return }
        let rank = Square.rank(from)
        let enemy = color.opposite

        func pathClear(_ files: [Int]) -> Bool {
            for file in files {
                if squares[Square.from(file: file, rank: rank)] != nil { return false }
            }
            return true
        }
        func safeThrough(_ files: [Int]) -> Bool {
            // King may not castle out of, through, or into check
            if isSquareAttacked(from, by: enemy) { return false }
            for file in files {
                let sq = Square.from(file: file, rank: rank)
                if isSquareAttacked(sq, by: enemy) { return false }
            }
            return true
        }

        if color.isWhite {
            if castling.contains(.whiteKingSide),
               pathClear([5, 6]),
               squares[7]?.kind == .rook, squares[7]?.color == .white,
               safeThrough([5, 6]) {
                moves.append(Move(from: from, to: Square.from(file: 6, rank: rank)))
            }
            if castling.contains(.whiteQueenSide),
               pathClear([1, 2, 3]),
               squares[0]?.kind == .rook, squares[0]?.color == .white,
               safeThrough([2, 3]) {
                moves.append(Move(from: from, to: Square.from(file: 2, rank: rank)))
            }
        } else {
            if castling.contains(.blackKingSide),
               pathClear([5, 6]),
               squares[63]?.kind == .rook, squares[63]?.color == .black,
               safeThrough([5, 6]) {
                moves.append(Move(from: from, to: Square.from(file: 6, rank: rank)))
            }
            if castling.contains(.blackQueenSide),
               pathClear([1, 2, 3]),
               squares[56]?.kind == .rook, squares[56]?.color == .black,
               safeThrough([2, 3]) {
                moves.append(Move(from: from, to: Square.from(file: 2, rank: rank)))
            }
        }
    }

    private static let knightDeltas: [(Int, Int)] = [
        (-1, 2), (1, 2), (-2, 1), (2, 1), (-2, -1), (2, -1), (-1, -2), (1, -2)
    ]
    private static let kingDeltas: [(Int, Int)] = [
        (-1, -1), (0, -1), (1, -1), (-1, 0), (1, 0), (-1, 1), (0, 1), (1, 1)
    ]
    private static let bishopDeltas: [(Int, Int)] = [(-1, -1), (1, -1), (-1, 1), (1, 1)]
    private static let rookDeltas: [(Int, Int)] = [(0, -1), (0, 1), (-1, 0), (1, 0)]
    private static let queenDeltas: [(Int, Int)] = bishopDeltas + rookDeltas
}

// MARK: - Errors

public enum ChessError: Error, LocalizedError, Sendable {
    case invalidFen(String)
    case illegalMove(String)
    case pgn(String)
    case parse(String)
    case message(String)

    public var errorDescription: String? {
        switch self {
        case .invalidFen(let m): return m
        case .illegalMove(let m): return m
        case .pgn(let m): return m
        case .parse(let m): return m
        case .message(let m): return m
        }
    }
}
