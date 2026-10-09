import Foundation
import WebKit
#if canImport(UIKit)
import UIKit
#endif

/// Stockfish WASM spoken over UCI inside a hidden `WKWebView`, mirroring Android `UciEngine`.
final class WasmUciEngine: NSObject, WKScriptMessageHandler, @unchecked Sendable {

    struct EvalInfo: Sendable {
        let cp: Int?
        let mate: Int?
        let depth: Int?
        let pvUci: [String]
    }

    private(set) var engineName: String = "unknown"

    private let pump = LinePump()
    private var webView: WKWebView?
    #if canImport(UIKit)
    /// Keeps a tiny window alive so WKWebView actually runs JS off-screen.
    private var hostWindow: UIWindow?
    #endif
    private var started = false

    // MARK: - Lifecycle

    func start() async throws {
        if started { return }
        try await MainActor.run { try self.installWebView() }
        // Wait until JS posts __engine_ready__ (or error).
        while true {
            let line = await pump.next()
            if line.hasPrefix("__engine_error__:") {
                let msg = String(line.dropFirst("__engine_error__:".count))
                throw ChessError.message("Stockfish WASM 启动失败：\(msg)")
            }
            if line == "__engine_ready__" { break }
        }
        try await send("uci")
        var name = "unknown"
        try await readUntil("uciok") { line in
            if line.hasPrefix("id name ") {
                name = String(line.dropFirst("id name ".count)).trimmingCharacters(in: .whitespaces)
            }
        }
        engineName = name
        started = true
    }

    func configure(threads: Int, hashMb: Int) async throws {
        // WASM lite builds may ignore Threads; still send options and wait for readyok.
        try await send("setoption name Threads value \(threads)")
        try await send("setoption name Hash value \(hashMb)")
        try await send("isready")
        try await readUntil("readyok") { _ in }
    }

    func evaluate(fen: String, movetimeMs: Int) async throws -> EvalInfo {
        try await send("position fen \(fen)")
        try await send("go movetime \(movetimeMs)")
        var cp: Int?
        var mate: Int?
        var depth: Int?
        var pv: [String] = []
        try await readUntil("bestmove") { line in
            guard line.hasPrefix("info "),
                  !line.contains(" lowerbound "),
                  !line.contains(" upperbound "),
                  line.contains(" score "),
                  line.contains(" pv ")
            else { return }
            if let d = Self.firstInt(in: line, pattern: #" depth (\d+)"#) {
                depth = d
            }
            if let c = Self.firstInt(in: line, pattern: #" score cp (-?\d+)"#) {
                cp = c
                mate = nil
            } else if let m = Self.firstInt(in: line, pattern: #" score mate (-?\d+)"#) {
                mate = m
                cp = nil
            }
            if let range = line.range(of: " pv ") {
                let rest = line[range.upperBound...].trimmingCharacters(in: .whitespaces)
                pv = rest.split(separator: " ").map(String.init).filter { !$0.isEmpty }
            }
        }
        return EvalInfo(cp: cp, mate: mate, depth: depth, pvUci: pv)
    }

    func close() async {
        try? await send("quit")
        await MainActor.run {
            self.webView?.configuration.userContentController.removeScriptMessageHandler(forName: "uci")
            self.webView?.stopLoading()
            self.webView?.removeFromSuperview()
            self.webView = nil
            #if canImport(UIKit)
            self.hostWindow?.isHidden = true
            self.hostWindow = nil
            #endif
        }
        started = false
    }

    // MARK: - WKScriptMessageHandler

    func userContentController(
        _ userContentController: WKUserContentController,
        didReceive message: WKScriptMessage
    ) {
        guard message.name == "uci" else { return }
        let line: String
        if let s = message.body as? String {
            line = s
        } else {
            line = String(describing: message.body)
        }
        // Engine may emit multi-line blobs; split defensively.
        for part in line.split(whereSeparator: \.isNewline).map(String.init) where !part.isEmpty {
            Task { await pump.yield(part) }
        }
    }

    // MARK: - Private

    @MainActor
    private func installWebView() throws {
        let config = WKWebViewConfiguration()
        config.preferences.javaScriptEnabled = true
        if #available(iOS 14.0, *) {
            config.defaultWebpagePreferences.allowsContentJavaScript = true
        }
        // stockfish.wasm needs SharedArrayBuffer / COOP-COEP on some builds; file URL + same-dir
        // worker is the layout used by stockfish.wasm. Prefer non-persistent data store.
        config.websiteDataStore = .nonPersistent()
        let ucc = config.userContentController
        ucc.removeScriptMessageHandler(forName: "uci")
        ucc.add(self, name: "uci")

        let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: config)
        wv.isHidden = true
        self.webView = wv

        #if canImport(UIKit)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        window.windowLevel = .normal - 1
        window.isHidden = false
        window.addSubview(wv)
        self.hostWindow = window
        #endif

        guard let html = Bundle.main.url(
            forResource: "engine",
            withExtension: "html",
            subdirectory: "stockfish"
        ) ?? Bundle.main.url(forResource: "engine", withExtension: "html") else {
            throw ChessError.message("缺少 Stockfish engine.html")
        }
        let access = html.deletingLastPathComponent()
        wv.loadFileURL(html, allowingReadAccessTo: access)
    }

    private func send(_ cmd: String) async throws {
        let escaped = Self.jsonString(cmd)
        let js = "window.uciSend(\(escaped));"
        try await MainActor.run {
            guard let webView else { throw ChessError.message("引擎尚未启动") }
            // Fire-and-forget; UCI responses arrive via message handler.
            webView.evaluateJavaScript(js, completionHandler: nil)
        }
    }

    private func readUntil(_ stop: String, onLine: (String) -> Void) async throws {
        while true {
            let line = await pump.next()
            if line.hasPrefix("__engine_error__:") {
                let msg = String(line.dropFirst("__engine_error__:".count))
                throw ChessError.message("引擎错误：\(msg)")
            }
            if line.hasPrefix(stop) {
                onLine(line)
                return
            }
            onLine(line)
        }
    }

    private static func firstInt(in text: String, pattern: String) -> Int? {
        guard let re = try? NSRegularExpression(pattern: pattern) else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        guard let match = re.firstMatch(in: text, range: range),
              match.numberOfRanges >= 2,
              let r = Range(match.range(at: 1), in: text)
        else { return nil }
        return Int(text[r])
    }

    private static func jsonString(_ value: String) -> String {
        let data = try! JSONSerialization.data(withJSONObject: value, options: [])
        return String(data: data, encoding: .utf8)!
    }
}

// MARK: - Line pump

private actor LinePump {
    private var buffer: [String] = []
    private var waiters: [CheckedContinuation<String, Never>] = []

    func yield(_ line: String) {
        if !waiters.isEmpty {
            let cont = waiters.removeFirst()
            cont.resume(returning: line)
        } else {
            buffer.append(line)
        }
    }

    func next() async -> String {
        if !buffer.isEmpty {
            return buffer.removeFirst()
        }
        return await withCheckedContinuation { cont in
            waiters.append(cont)
        }
    }
}
