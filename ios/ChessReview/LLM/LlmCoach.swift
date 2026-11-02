import Foundation

/// Minimal OpenAI-compatible chat-completions client (GLM / OpenAI style).
/// Uses SSE streaming so mobile gateways do not reset long idle HTTP/2 streams.
final class LlmCoach: Sendable {
    let baseURL: String
    let apiKey: String
    let model: String
    let deepThink: Bool

    init(baseURL: String, apiKey: String, model: String, deepThink: Bool = false) {
        self.baseURL = baseURL
        self.apiKey = apiKey
        self.model = model
        self.deepThink = deepThink
    }

    /// Lightweight connectivity check (non-streaming, max_tokens=1).
    func testConnection() async throws -> String {
        let messages: [[String: Any]] = [
            ["role": "user", "content": "ping"],
        ]
        var body: [String: Any] = [
            "model": model,
            "messages": messages,
            "max_tokens": 1,
            "temperature": 0,
            "stream": false,
        ]
        let host = baseURL.lowercased()
        if host.contains("z.ai") || host.contains("bigmodel") {
            body["thinking"] = ["type": "disabled"]
        }
        let root = baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: root + "/chat/completions") else {
            throw URLError(.badURL)
        }
        var request = URLRequest(url: url, timeoutInterval: 45)
        request.httpMethod = "POST"
        request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (data, response) = try await URLSession.shared.data(for: request)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            let text = String(data: data, encoding: .utf8) ?? ""
            throw ChessError.message("连接失败 \(http.statusCode)：\(String(text.prefix(400)))")
        }
        var used = model
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let m = obj["model"] as? String, !m.isEmpty {
            used = m
        }
        return "连接成功 · 模型 \(used)"
    }

    /// Completes with one automatic retry on transient network errors.
    func complete(
        system: String,
        user: String,
        onProgress: @escaping @Sendable (Int, Int) -> Void = { _, _ in }
    ) async throws -> String {
        var last: Error?
        for _ in 0..<2 {
            do {
                return try await completeOnce(system: system, user: user, onProgress: onProgress)
            } catch let error as URLError {
                last = error
                continue
            } catch {
                let ns = error as NSError
                if ns.domain == NSURLErrorDomain {
                    last = error
                    continue
                }
                throw error
            }
        }
        throw last ?? URLError(.unknown)
    }

    private func completeOnce(
        system: String,
        user: String,
        onProgress: @escaping @Sendable (Int, Int) -> Void
    ) async throws -> String {
        let messages: [[String: Any]] = [
            ["role": "system", "content": system],
            ["role": "user", "content": user],
        ]
        var body: [String: Any] = [
            "model": model,
            "messages": messages,
            "temperature": 0.3,
            "stream": true,
        ]
        let host = baseURL.lowercased()
        if !deepThink && (host.contains("z.ai") || host.contains("bigmodel")) {
            body["thinking"] = ["type": "disabled"]
        }

        let root = baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: root + "/chat/completions") else {
            throw URLError(.badURL)
        }

        var request = URLRequest(url: url, timeoutInterval: 180)
        request.httpMethod = "POST"
        request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (bytes, response) = try await URLSession.shared.bytes(for: request)
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            var errBody = Data()
            for try await b in bytes {
                errBody.append(b)
                if errBody.count > 600 { break }
            }
            let text = String(data: errBody, encoding: .utf8) ?? ""
            throw ChessError.message("API 错误 \(http.statusCode)：\(String(text.prefix(600)))")
        }

        var content = ""
        var reasoning = 0
        var lastReport = -1

        for try await line in bytes.lines {
            guard line.hasPrefix("data:") else { continue }
            let payload = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            if payload.isEmpty { continue }
            if payload == "[DONE]" { break }

            guard let payloadData = payload.data(using: .utf8),
                  let obj = try? JSONSerialization.jsonObject(with: payloadData) as? [String: Any],
                  let choices = obj["choices"] as? [[String: Any]],
                  let first = choices.first,
                  let delta = first["delta"] as? [String: Any]
            else { continue }

            let think = delta["reasoning_content"] as? String ?? ""
            if !think.isEmpty { reasoning += think.count }
            let piece = delta["content"] as? String ?? ""
            if !piece.isEmpty { content.append(piece) }

            let total = reasoning + content.count
            if total - lastReport >= 200 || total == think.count + piece.count {
                lastReport = total
                onProgress(reasoning, content.count)
            }
        }

        if content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            throw ChessError.message("AI 返回了空内容")
        }
        return try Self.extractJSON(content)
    }

    /// LLMs like code fences; return the outermost `{...}` object only.
    static func extractJSON(_ content: String) throws -> String {
        let cleaned = content
            .replacingOccurrences(of: "```json", with: "")
            .replacingOccurrences(of: "```", with: "")
        guard let start = cleaned.firstIndex(of: "{"),
              let end = cleaned.lastIndex(of: "}"),
              start < end
        else {
            throw ChessError.message("AI 回复中没有找到 JSON 对象")
        }
        return String(cleaned[start...end])
    }
}
