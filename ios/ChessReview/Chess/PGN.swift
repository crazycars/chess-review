// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
import Foundation

/// Parsed single-game PGN with validated mainline moves.
public struct PGNGame: Sendable {
    public var headers: [String: String]
    public var moves: [Move]
    public var startFen: String
    public var result: String

    public init(headers: [String: String], moves: [Move], startFen: String, result: String) {
        self.headers = headers
        self.moves = moves
        self.startFen = startFen
        self.result = result
    }
}

public enum PGN {

    /// Load and validate a single PGN game from string content.
    /// - Parameter gameIndex: optional zero-based index when the text contains multiple games.
    public static func load(_ text: String, gameIndex: Int? = nil) throws -> (game: PGNGame, normalized: String) {
        let games = splitGames(text)
        if games.isEmpty {
            throw ChessError.pgn("未找到 PGN 对局。")
        }
        if gameIndex == nil, games.count != 1 {
            throw ChessError.pgn("棋谱含多盘对局，请先拆成单盘再贴。")
        }
        let idx = gameIndex ?? 0
        guard idx >= 0, idx < games.count else {
            throw ChessError.pgn("对局序号越界：\(idx)（共 \(games.count) 盘）。")
        }
        let raw = games[idx]
        var headers = try parseHeaders(raw)
        let movetext = stripHeaders(raw)

        // Normalize Link markdown → bare URL
        if let link = headers["Link"],
           let url = extractMarkdownURL(link) {
            headers["Link"] = url
        }

        let startFen = headers["FEN"] ?? Board.startFen
        var board: Board
        do {
            board = try Board(fen: startFen)
        } catch {
            throw ChessError.pgn("无效起始局面：\(startFen)")
        }
        if !board.isValid() {
            throw ChessError.pgn("无效起始局面：\(board.fen())")
        }

        let tokens = tokenizeMovetext(movetext)
        var moves: [Move] = []
        for (i, token) in tokens.enumerated() {
            if isResultToken(token) {
                if headers["Result"] == nil {
                    headers["Result"] = token
                }
                break
            }
            do {
                let move = try MoveSAN.parseSAN(board: board, san: token)
                if !board.isLegal(move) {
                    throw ChessError.illegalMove("第 \(i + 1) 半回合非法着法：\(token)")
                }
                board.make(move)
                if !board.isValid() {
                    throw ChessError.pgn("第 \(i + 1) 半回合后局面非法。")
                }
                moves.append(move)
            } catch let e as ChessError {
                throw ChessError.pgn("棋谱着法非法（第 \(i + 1) 半回合：\(token)）：\(e.localizedDescription)")
            } catch {
                throw ChessError.pgn("棋谱着法非法（第 \(i + 1) 半回合：\(token)）。")
            }
        }

        if moves.isEmpty, headers["FEN"] == nil {
            throw ChessError.pgn("未找到着法。请提供棋谱，或提供已核验的 FEN 做单局面练习。")
        }

        let result = headers["Result"] ?? "*"
        let game = PGNGame(headers: headers, moves: moves, startFen: startFen, result: result)

        // Rebuild boards for export SAN
        let normalized = exportNormalized(game: game)
        return (game, normalized)
    }

    public static func loadFile(contentsOf url: URL, gameIndex: Int? = nil) throws -> (game: PGNGame, normalized: String) {
        let data = try Data(contentsOf: url)
        // Strip UTF-8 BOM if present
        var text = String(decoding: data, as: UTF8.self)
        if text.hasPrefix("\u{FEFF}") {
            text.removeFirst()
        }
        return try load(text, gameIndex: gameIndex)
    }

    // MARK: - Split games

    /// Split by Result tags / blank-line separated games (header blocks).
    static func splitGames(_ text: String) -> [String] {
        let normalized = text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")

        // Prefer counting Result headers: each [Result "..."] starts a new game when
        // accompanied by other headers. Also detect blank-line separated games.
        var chunks: [String] = []
        var current: [String] = []
        var inHeaders = false
        var sawMovetext = false

        let lines = normalized.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)

        func flush() {
            let body = current.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !body.isEmpty { chunks.append(body) }
            current = []
            inHeaders = false
            sawMovetext = false
        }

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            let isHeader = trimmed.hasPrefix("[") && trimmed.contains("\"") && trimmed.hasSuffix("]")

            if isHeader {
                // New game if we already finished headers+moves, or if we see Event after movetext
                if sawMovetext {
                    flush()
                } else if !current.isEmpty, !inHeaders, trimmed.hasPrefix("[Event") {
                    flush()
                }
                inHeaders = true
                current.append(line)
                continue
            }

            if trimmed.isEmpty {
                if inHeaders {
                    // blank line after headers — still same game
                    current.append(line)
                    inHeaders = false
                } else if sawMovetext {
                    // blank after movetext may separate games
                    // peek: keep blank inside current; next Event header will flush
                    current.append(line)
                } else {
                    current.append(line)
                }
                continue
            }

            // Movetext
            inHeaders = false
            sawMovetext = true
            current.append(line)
        }
        flush()

        // Fallback: if still one blob but multiple [Result] tags, split on Result boundaries carefully
        if chunks.count <= 1 {
            let resultMatches = matches(of: #"\[Result\s+"[^"]*"\]"#, in: normalized)
            if resultMatches.count > 1 {
                // Split by [Event ...] occurrences
                let eventRanges = matches(of: #"\[Event\s+"#, in: normalized)
                if eventRanges.count > 1 {
                    var parts: [String] = []
                    for i in 0..<eventRanges.count {
                        let start = eventRanges[i]
                        let end = i + 1 < eventRanges.count ? eventRanges[i + 1] : normalized.endIndex
                        let part = String(normalized[start..<end]).trimmingCharacters(in: .whitespacesAndNewlines)
                        if !part.isEmpty { parts.append(part) }
                    }
                    if parts.count > 1 { return parts }
                }
            }
        }

        return chunks.filter { chunk in
            // Keep if has headers or movetext tokens
            let t = chunk.trimmingCharacters(in: .whitespacesAndNewlines)
            return !t.isEmpty
        }
    }

    private static func matches(of pattern: String, in text: String) -> [String.Index] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: []) else { return [] }
        let ns = text as NSString
        return re.matches(in: text, options: [], range: NSRange(location: 0, length: ns.length)).compactMap {
            Range($0.range, in: text)?.lowerBound
        }
    }

    // MARK: - Headers

    static func parseHeaders(_ text: String) throws -> [String: String] {
        var headers: [String: String] = [:]
        let re = try NSRegularExpression(
            pattern: #"\[\s*([A-Za-z0-9_]+)\s+"((?:\\.|[^"\\])*)"\s*\]"#,
            options: []
        )
        let ns = text as NSString
        re.enumerateMatches(in: text, options: [], range: NSRange(location: 0, length: ns.length)) { match, _, _ in
            guard let match, match.numberOfRanges >= 3,
                  let tagR = Range(match.range(at: 1), in: text),
                  let valR = Range(match.range(at: 2), in: text) else { return }
            let tag = String(text[tagR])
            var value = String(text[valR])
            value = value.replacingOccurrences(of: "\\\"", with: "\"")
            value = value.replacingOccurrences(of: "\\\\", with: "\\")
            headers[tag] = value
        }
        return headers
    }

    private static func stripHeaders(_ text: String) -> String {
        var lines: [String] = []
        var pastHeaders = false
        for line in text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init) {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if !pastHeaders {
                if trimmed.hasPrefix("[") && trimmed.hasSuffix("]") { continue }
                if trimmed.isEmpty { continue }
                pastHeaders = true
            }
            lines.append(line)
        }
        return lines.joined(separator: "\n")
    }

    private static func extractMarkdownURL(_ link: String) -> String? {
        // [text](https://...)
        let pattern = #"^\[.*?\]\((https?://[^\s)]+)\)$"#
        guard let re = try? NSRegularExpression(pattern: pattern, options: []),
              let match = re.firstMatch(in: link, options: [], range: NSRange(location: 0, length: (link as NSString).length)),
              let r = Range(match.range(at: 1), in: link) else {
            return nil
        }
        return String(link[r])
    }

    // MARK: - Movetext tokenization

    /// Tokenize mainline SAN tokens; strip `{comments}` and reject/skip `(variations)`.
    static func tokenizeMovetext(_ text: String) -> [String] {
        var result: [String] = []
        var i = text.startIndex
        var depthParen = 0
        var inComment = false
        var token = ""

        func flush() {
            var t = token.trimmingCharacters(in: .whitespacesAndNewlines)
            token = ""
            guard !t.isEmpty else { return }
            // Strip glued move numbers: "12.e4" / "12...e5" / "12…e5"
            if let r = t.range(of: #"^\d+\.{1,3}"#, options: .regularExpression) {
                t = String(t[r.upperBound...])
            } else if let r = t.range(of: #"^\d+…"#, options: .regularExpression) {
                t = String(t[r.upperBound...])
            }
            t = t.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !t.isEmpty else { return }
            if isMoveNumber(t) { return }
            // Skip NAGs ($1, $3, …) and bare ellipsis leftovers
            if t.hasPrefix("$") { return }
            if t == "..." || t == "…" { return }
            result.append(t)
        }

        while i < text.endIndex {
            let ch = text[i]
            if inComment {
                if ch == "}" { inComment = false }
                i = text.index(after: i)
                continue
            }
            if depthParen > 0 {
                if ch == "(" { depthParen += 1 }
                else if ch == ")" { depthParen -= 1 }
                i = text.index(after: i)
                continue
            }
            switch ch {
            case "{":
                flush()
                inComment = true
            case "(":
                flush()
                depthParen = 1
            case ";", "%":
                // rest of line comment — skip to newline
                flush()
                while i < text.endIndex, text[i] != "\n" {
                    i = text.index(after: i)
                }
                continue
            case " ", "\t", "\n", "\r":
                flush()
            default:
                token.append(ch)
            }
            i = text.index(after: i)
        }
        flush()
        return result
    }

    private static func isMoveNumber(_ t: String) -> Bool {
        // 1.  12.  12...  12…
        let pattern = #"^\d+\.(\.\.)?$"#
        if t.range(of: pattern, options: .regularExpression) != nil { return true }
        // 12… (unicode ellipsis)
        if t.range(of: #"^\d+…$"#, options: .regularExpression) != nil { return true }
        return false
    }

    private static func isResultToken(_ t: String) -> Bool {
        ["1-0", "0-1", "1/2-1/2", "*"].contains(t)
    }

    // MARK: - Export

    /// Export headers + mainline SAN, wrapped near 84 columns (python-chess style).
    public static func exportNormalized(game: PGNGame) -> String {
        var board = (try? Board(fen: game.startFen)) ?? Board()
        var sans: [String] = []
        for move in game.moves {
            sans.append(MoveSAN.formatSAN(board: board, move: move))
            board.make(move)
        }

        var out = ""
        // Stable-ish header order: common tags first, then the rest alphabetically
        let preferred = [
            "Event", "Site", "Date", "Round", "White", "Black", "Result",
            "UTCDate", "UTCTime", "WhiteElo", "BlackElo", "TimeControl",
            "ECO", "Opening", "Termination", "Annotator", "FEN", "SetUp", "Link"
        ]
        var remaining = Set(game.headers.keys)
        for key in preferred {
            if let v = game.headers[key] {
                out += "[\(key) \"\(escapeHeader(v))\"]\n"
                remaining.remove(key)
            }
        }
        for key in remaining.sorted() {
            if let v = game.headers[key] {
                out += "[\(key) \"\(escapeHeader(v))\"]\n"
            }
        }
        if !game.headers.isEmpty {
            out += "\n"
        }

        // Build movetext with numbers
        board = (try? Board(fen: game.startFen)) ?? Board()
        var tokens: [String] = []
        var moveNo = board.fullmoveNumber
        var whiteToMove = board.sideToMove.isWhite
        for (i, san) in sans.enumerated() {
            if whiteToMove {
                tokens.append("\(moveNo).")
                tokens.append(san)
            } else {
                if i == 0 {
                    tokens.append("\(moveNo)...")
                }
                tokens.append(san)
                moveNo += 1
            }
            whiteToMove.toggle()
        }
        let result = game.headers["Result"] ?? game.result
        tokens.append(result)

        out += wrapTokens(tokens, columns: 84)
        if !out.hasSuffix("\n") { out += "\n" }
        return out
    }

    private static func escapeHeader(_ v: String) -> String {
        v.replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "\"", with: "\\\"")
    }

    private static func wrapTokens(_ tokens: [String], columns: Int) -> String {
        var lines: [String] = []
        var line = ""
        for tok in tokens {
            let next = line.isEmpty ? tok : line + " " + tok
            if next.count > columns, !line.isEmpty {
                lines.append(line)
                line = tok
            } else {
                line = next
            }
        }
        if !line.isEmpty { lines.append(line) }
        return lines.joined(separator: "\n")
    }
}
