import Foundation

struct ImportedGame: Identifiable {
    let id: String
    let white: String
    let black: String
    let result: String
    let playedAt: String
    let pgn: String
    let source: String
}

enum PlatformImport {
    static func fetchLichessRecent(username: String, max: Int = 20) async throws -> [ImportedGame] {
        let user = username.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "@"))
        guard !user.isEmpty else { throw ChessError.message("Lichess username required") }
        var comps = URLComponents(string: "https://lichess.org/api/games/user/\(user)")!
        comps.queryItems = [
            URLQueryItem(name: "max", value: String(max)),
            URLQueryItem(name: "pgnInJson", value: "true"),
            URLQueryItem(name: "clocks", value: "false"),
            URLQueryItem(name: "evals", value: "false"),
            URLQueryItem(name: "opening", value: "true"),
        ]
        var req = URLRequest(url: comps.url!)
        req.setValue("application/x-ndjson", forHTTPHeaderField: "Accept")
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw ChessError.message("Lichess HTTP error")
        }
        let text = String(data: data, encoding: .utf8) ?? ""
        var out: [ImportedGame] = []
        for line in text.split(whereSeparator: \.isNewline) {
            guard let rowData = String(line).data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: rowData) as? [String: Any],
                  let pgn = obj["pgn"] as? String, !pgn.isEmpty else { continue }
            let players = obj["players"] as? [String: Any] ?? [:]
            let white = ((players["white"] as? [String: Any])?["user"] as? [String: Any])?["name"] as? String
                ?? "?"
            let black = ((players["black"] as? [String: Any])?["user"] as? [String: Any])?["name"] as? String
                ?? "?"
            out.append(
                ImportedGame(
                    id: obj["id"] as? String ?? UUID().uuidString,
                    white: white,
                    black: black,
                    result: obj["status"] as? String ?? "*",
                    playedAt: "\(obj["createdAt"] ?? "")",
                    pgn: pgn,
                    source: "lichess"
                )
            )
        }
        return out
    }

    static func fetchChessComRecent(username: String, max: Int = 20) async throws -> [ImportedGame] {
        let user = username.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !user.isEmpty else { throw ChessError.message("Chess.com username required") }
        var req = URLRequest(url: URL(string: "https://api.chess.com/pub/player/\(user)/games/archives")!)
        req.setValue("ChessReviewOpen/1.2", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await URLSession.shared.data(for: req)
        guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let archives = root["archives"] as? [String] else {
            throw ChessError.message("Chess.com archives error")
        }
        var out: [ImportedGame] = []
        for monthURL in archives.suffix(3).reversed() {
            if out.count >= max { break }
            var mreq = URLRequest(url: URL(string: monthURL)!)
            mreq.setValue("ChessReviewOpen/1.2", forHTTPHeaderField: "User-Agent")
            let (mdata, _) = try await URLSession.shared.data(for: mreq)
            guard let month = try JSONSerialization.jsonObject(with: mdata) as? [String: Any],
                  let games = month["games"] as? [[String: Any]] else { continue }
            for g in games.reversed() {
                if out.count >= max { break }
                guard let pgn = g["pgn"] as? String, !pgn.isEmpty else { continue }
                let white = (g["white"] as? [String: Any])?["username"] as? String ?? "?"
                let black = (g["black"] as? [String: Any])?["username"] as? String ?? "?"
                out.append(
                    ImportedGame(
                        id: g["uuid"] as? String ?? (g["url"] as? String ?? UUID().uuidString),
                        white: white,
                        black: black,
                        result: "*",
                        playedAt: "\(g["end_time"] ?? "")",
                        pgn: pgn,
                        source: "chesscom"
                    )
                )
            }
        }
        return out
    }
}
