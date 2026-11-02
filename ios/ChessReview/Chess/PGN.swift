// SPDX-License-Identifier: GPL-3.0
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
            throw ChessError.pgn("鏈壘鍒?PGN 瀵瑰眬銆?)
        }
        if gameIndex == nil, games.count != 1 {
            throw ChessError.pgn("妫嬭氨鍚鐩樺灞€锛岃鍏堟媶鎴愬崟鐩樺啀璐淬€?)
        }
        let idx = gameIndex ?? 0
        guard idx >= 0, idx < games.count else {
            throw ChessError.pgn("瀵瑰眬搴忓彿瓒婄晫锛歕(idx)锛堝叡 \(games.count) 鐩橈級銆?)
        }
        let raw = games[idx]
        var headers = try parseHeaders(raw)
        let movetext = stripHeaders(raw)

        // Normalize Link markdown 鈫?bare URL
        if let link = headers["Link"],
           let url = extractMarkdownURL(link) {
            headers["Link"] = url
        }

        let startFen = headers["FEN"] ?? Board.startFen
        var board: Board
        do {
            board = try Board(fen: startFen)
        } catch {
            throw ChessError.pgn("鏃犳晥璧峰灞€闈細\(startFen)")
        }
        if !board.isValid() {
            throw ChessError.pgn("鏃犳晥璧峰灞€闈細\(board.fen())")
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
                    throw ChessError.illegalMove("绗?\(i + 1) 鍗婂洖鍚堥潪娉曠潃娉曪細\(token)")
                }
                board.make(move)
                if !board.isValid() {
                    throw ChessError.pgn("绗?\(i + 1) 鍗婂洖鍚堝悗灞€闈㈤潪娉曘€?)
                }
                moves.append(move)
            } catch let e as ChessError {
                throw ChessError.pgn("妫嬭氨鐫€娉曢潪娉曪紙绗?\(i + 1) 鍗婂洖鍚堬細\(token)锛夛細\(e.localizedDescription)")
            } catch {
                throw ChessError.pgn("妫嬭氨鐫€娉曢潪娉曪紙绗?\(i + 1) 鍗婂洖鍚堬細\(token)锛夈€?)
            }
        }

        if moves.isEmpty, headers["FEN"] == nil {
            throw ChessError.pgn("鏈壘鍒扮潃娉曘€傝鎻愪緵妫嬭氨锛屾垨鎻愪緵宸叉牳楠岀殑 FEN 鍋氬崟灞€闈㈢粌涔犮€?)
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
                    // blank line after headers 鈥?still same game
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
            // Strip glued move numbers: "12.e4" / "12...e5" / "12鈥5"
            if let r = t.range(of: #"^\d+\.{1,3}"#, options: .regularExpression) {
                t = String(t[r.upperBound...])
            } else if let r = t.range(of: #"^\d+鈥?#, options: .regularExpression) {
                t = String(t[r.upperBound...])
            }
            t = t.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !t.isEmpty else { return }
            if isMoveNumber(t) { return }
            // Skip NAGs ($1, $3, 鈥? and bare ellipsis leftovers
            if t.hasPrefix("$") { return }
            if t == "..." || t == "鈥? { return }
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
                // rest of line comment 鈥?skip to newline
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
        // 1.  12.  12...  12鈥?
        let pattern = #"^\d+\.(\.\.)?$"#
        if t.range(of: pattern, options: .regularExpression) != nil { return true }
        // 12鈥?(unicode ellipsis)
        if t.range(of: #"^\d+鈥?"#, options: .regularExpression) != nil { return true }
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
