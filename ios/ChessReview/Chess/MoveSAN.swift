// SPDX-License-Identifier: GPL-3.0
import Foundation

/// SAN / UCI conversion against a concrete position.
public enum MoveSAN {

    // MARK: - UCI

    public static func parseUCI(_ text: String) throws -> Move {
        let s = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard s.count == 4 || s.count == 5 else {
            throw ChessError.parse("闈炴硶 UCI 鐫€娉曪細\(text)")
        }
        let fromStr = String(s.prefix(2))
        let toStr = String(s.dropFirst(2).prefix(2))
        guard let from = Square.parse(fromStr), let to = Square.parse(toStr) else {
            throw ChessError.parse("闈炴硶 UCI 鐫€娉曪細\(text)")
        }
        var promo: PieceKind?
        if s.count == 5 {
            guard let kind = PieceKind.from(fenChar: s.last!),
                  kind == .queen || kind == .rook || kind == .bishop || kind == .knight else {
                throw ChessError.parse("闈炴硶鍗囧彉锛歕(text)")
            }
            promo = kind
        }
        return Move(from: from, to: to, promotion: promo)
    }

    public static func formatUCI(_ move: Move) -> String {
        move.uci
    }

    // MARK: - SAN format

    /// Format a legal move as SAN (includes + / # when applicable).
    public static func formatSAN(board: Board, move: Move) -> String {
        var b = board
        guard let piece = b[move.from] else { return move.uci }

        // Castling
        if piece.kind == .king, abs(Square.file(move.to) - Square.file(move.from)) == 2 {
            let castle = Square.file(move.to) > Square.file(move.from) ? "O-O" : "O-O-O"
            b.make(move)
            return castle + checkSuffix(board: b)
        }

        var san = ""
        let isPawn = piece.kind == .pawn
        let isCapture: Bool = {
            if b[move.to] != nil { return true }
            if isPawn, let ep = b.epSquare, move.to == ep { return true }
            return false
        }()

        if !isPawn {
            san.append(pieceLetter(piece.kind))
            san += disambiguation(board: b, move: move, piece: piece)
        } else if isCapture {
            san.append(fileChar(Square.file(move.from)))
        }

        if isCapture {
            san.append("x")
        }

        san += Square.name(move.to)

        if let promo = move.promotion {
            san.append("=")
            san.append(pieceLetter(promo))
        }

        b.make(move)
        san += checkSuffix(board: b)
        return san
    }

    private static func checkSuffix(board: Board) -> String {
        if board.isCheckmate() { return "#" }
        if board.isCheck() { return "+" }
        return ""
    }

    private static func disambiguation(board: Board, move: Move, piece: Piece) -> String {
        let candidates = board.legalMoves().filter { m in
            m.to == move.to
                && m.promotion == move.promotion
                && board[m.from]?.kind == piece.kind
                && board[m.from]?.color == piece.color
                && m.from != move.from
        }
        if candidates.isEmpty { return "" }

        let sameFile = candidates.contains { Square.file($0.from) == Square.file(move.from) }
        let sameRank = candidates.contains { Square.rank($0.from) == Square.rank(move.from) }

        if !sameFile {
            return String(fileChar(Square.file(move.from)))
        }
        if !sameRank {
            return String(rankChar(Square.rank(move.from)))
        }
        return Square.name(move.from)
    }

    // MARK: - SAN parse

    /// Parse SAN in the given position into a legal `Move`.
    public static func parseSAN(board: Board, san raw: String) throws -> Move {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        // Strip trailing check / mate / NAGs-ish glyphs
        while let last = s.last, "+#!?".contains(last) {
            s.removeLast()
        }
        // Strip annotation suffixes like = / e.p. occasionally attached
        if s.hasSuffix("e.p.") {
            s = String(s.dropLast(4)).trimmingCharacters(in: .whitespaces)
        }

        let legal = board.legalMoves()

        // Castling
        let castleNorm = s
            .replacingOccurrences(of: "0", with: "O")
            .replacingOccurrences(of: "o", with: "O")
        if castleNorm == "O-O" || castleNorm == "O-O-O" {
            let kingSide = castleNorm == "O-O"
            let matches = legal.filter { m in
                guard let p = board[m.from], p.kind == .king else { return false }
                let df = Square.file(m.to) - Square.file(m.from)
                return kingSide ? df == 2 : df == -2
            }
            guard let move = matches.first, matches.count == 1 else {
                throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
            }
            return move
        }

        // Promotion: 鈥?Q or 鈥 at end
        var promotion: PieceKind?
        if let eq = s.lastIndex(of: "="), eq < s.endIndex {
            let after = s.index(after: eq)
            if after < s.endIndex, let kind = pieceKind(fromLetter: s[after]) {
                promotion = kind
                s = String(s[..<eq])
            }
        } else if let last = s.last, "NBRQ".contains(last),
                  s.count >= 2,
                  let prev = s.dropLast().last,
                  prev.isNumber || prev.isLetter {
            // Rare trailing letter without '=': e8Q
            if let kind = pieceKind(fromLetter: last),
               s.dropLast().last?.isNumber == true {
                promotion = kind
                s.removeLast()
            }
        }

        // Capture marker
        let isCapture = s.contains("x")
        s = s.replacingOccurrences(of: "x", with: "")

        guard !s.isEmpty else {
            throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
        }

        // Destination: last two chars are square
        guard s.count >= 2 else {
            throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
        }
        let toStr = String(s.suffix(2))
        guard let to = Square.parse(toStr) else {
            throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
        }
        var rest = String(s.dropLast(2))

        var kind: PieceKind = .pawn
        var fromFile: Int?
        var fromRank: Int?

        if let first = rest.first, "NBRQK".contains(first) {
            kind = pieceKind(fromLetter: first) ?? .pawn
            rest.removeFirst()
        }

        for ch in rest {
            if let f = fileIndex(ch) {
                fromFile = f
            } else if let r = rankIndex(ch) {
                fromRank = r
            } else {
                throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
            }
        }

        let matches = legal.filter { m in
            guard m.to == to else { return false }
            guard m.promotion == promotion else { return false }
            guard let p = board[m.from], p.kind == kind, p.color == board.sideToMove else { return false }
            if let ff = fromFile, Square.file(m.from) != ff { return false }
            if let fr = fromRank, Square.rank(m.from) != fr { return false }
            if isCapture {
                let cap = board[m.to] != nil || (p.kind == .pawn && board.epSquare == m.to)
                if !cap { return false }
            }
            return true
        }

        guard matches.count == 1 else {
            if matches.isEmpty {
                throw ChessError.illegalMove("闈炴硶鐫€娉曪細\(raw)")
            }
            throw ChessError.illegalMove("姝т箟鐫€娉曪細\(raw)")
        }
        return matches[0]
    }

    // MARK: - Helpers

    private static func pieceLetter(_ kind: PieceKind) -> Character {
        switch kind {
        case .pawn: return "P"
        case .knight: return "N"
        case .bishop: return "B"
        case .rook: return "R"
        case .queen: return "Q"
        case .king: return "K"
        }
    }

    private static func pieceKind(fromLetter c: Character) -> PieceKind? {
        switch c {
        case "N", "n": return .knight
        case "B", "b": return .bishop
        case "R", "r": return .rook
        case "Q", "q": return .queen
        case "K", "k": return .king
        case "P", "p": return .pawn
        default: return nil
        }
    }

    private static func fileChar(_ file: Int) -> Character {
        Character(UnicodeScalar(97 + file)!)
    }

    private static func rankChar(_ rank: Int) -> Character {
        Character(UnicodeScalar(49 + rank)!)
    }

    private static func fileIndex(_ c: Character) -> Int? {
        guard let v = c.asciiValue, v >= 97, v <= 104 else { return nil }
        return Int(v - 97)
    }

    private static func rankIndex(_ c: Character) -> Int? {
        guard let v = c.asciiValue, v >= 49, v <= 56 else { return nil }
        return Int(v - 49)
    }
}

public extension Board {
    func san(_ move: Move) -> String {
        MoveSAN.formatSAN(board: self, move: move)
    }

    mutating func parseSAN(_ text: String) throws -> Move {
        try MoveSAN.parseSAN(board: self, san: text)
    }
}
