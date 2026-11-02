import SwiftUI
import UniformTypeIdentifiers

/// Home screen: paste/pick PGN, choose color, run the review pipeline.
struct MainView: View {
    @Binding var path: NavigationPath

    @State private var pgnText = ""
    @State private var userColor: String? = nil
    @State private var gameInfo: String? = nil
    @State private var statusText = ""
    @State private var isBusy = false
    @State private var progressDone = 0
    @State private var progressTotal = 0
    @State private var showFileImporter = false
    @State private var alertMessage: String? = nil

    private static let pgnType = UTType(filenameExtension: "pgn") ?? .plainText

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if let gameInfo {
                    Text(gameInfo)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }

                TextEditor(text: $pgnText)
                    .font(.system(.caption, design: .monospaced))
                    .frame(minHeight: 180)
                    .scrollContentBackground(.hidden)
                    .padding(8)
                    .background(Color(.secondarySystemBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(alignment: .topLeading) {
                        if pgnText.isEmpty {
                            Text("在这里粘贴 PGN 棋谱…\n\nChess.com：对局页 → 分享 → PGN\nLichess：对局页下方 FEN & PGN")
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(.tertiary)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 16)
                                .allowsHitTesting(false)
                        }
                    }
                    .onChange(of: pgnText) { _, newValue in
                        updateHeaderPreview(newValue)
                    }

                HStack {
                    Button("选择 .pgn 文件") {
                        showFileImporter = true
                    }
                    .buttonStyle(.bordered)
                    Button("试用示例棋局") {
                        loadSamplePgn()
                    }
                    .buttonStyle(.borderless)
                }

                Text("这盘你执白还是执黑？")
                    .font(.subheadline)
                    .padding(.top, 4)

                Picker("执子颜色", selection: $userColor) {
                    Text("我执白").tag(String?.some("white"))
                    Text("我执黑").tag(String?.some("black"))
                }
                .pickerStyle(.segmented)

                Button {
                    startReview()
                } label: {
                    Text(isBusy ? "复盘进行中…" : "开始复盘")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(isBusy)
                .padding(.top, 4)

                if isBusy {
                    ProgressView(
                        value: Double(progressDone),
                        total: Double(max(progressTotal, 1))
                    )
                    .progressViewStyle(.linear)
                }

                if !statusText.isEmpty {
                    Text(statusText)
                        .font(.subheadline)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding()
        }
        .navigationTitle("国际象棋复盘")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 12) {
                    Button("打开复盘档案") {
                        path.append(AppRoute.review)
                    }
                    Button("设置") {
                        path.append(AppRoute.settings)
                    }
                }
            }
        }
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [Self.pgnType, .plainText, .data],
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case .success(let urls):
                guard let url = urls.first else { return }
                loadPGN(from: url)
            case .failure(let error):
                alertMessage = "读取文件失败：\(error.localizedDescription)"
            }
        }
        .alert("提示", isPresented: Binding(
            get: { alertMessage != nil },
            set: { if !$0 { alertMessage = nil } }
        )) {
            Button("好", role: .cancel) {}
        } message: {
            Text(alertMessage ?? "")
        }
        .onAppear {
            _ = AppPaths.reviewsDirectory
            Prefs.ensureMigrated()
            updateHeaderPreview(pgnText)
        }
        .onReceive(NotificationCenter.default.publisher(for: .loadSamplePGN)) { _ in
            loadSamplePgn()
        }
        .onOpenURL { url in
            // Opened via Files / AirDrop / document association (not Android ACTION_SEND).
            // Full “share text from other apps” would need a Share Extension.
            if url.isFileURL {
                loadPGN(from: url)
            }
        }
    }

    private func loadSamplePgn() {
        if let url = Bundle.main.url(forResource: "sample", withExtension: "pgn"),
           let text = try? String(contentsOf: url, encoding: .utf8) {
            pgnText = text
            userColor = "white"
            updateHeaderPreview(text)
            return
        }
        alertMessage = "找不到示例棋局资源"
    }

    private func loadPGN(from url: URL) {
        let accessed = url.startAccessingSecurityScopedResource()
        defer {
            if accessed { url.stopAccessingSecurityScopedResource() }
        }
        do {
            let text = try String(contentsOf: url, encoding: .utf8)
            pgnText = text
            updateHeaderPreview(text)
        } catch {
            alertMessage = "读取文件失败：\(error.localizedDescription)"
        }
    }

    /// Light header preview matching Android `showHeaderPreview`.
    private func updateHeaderPreview(_ text: String) {
        let white = firstCapture(#"\[White\s+"([^"]*)"\]"#, in: text)
        let black = firstCapture(#"\[Black\s+"([^"]*)"\]"#, in: text)
        let date = firstCapture(#"\[Date\s+"([^"]*)"\]"#, in: text)
        if white != nil || black != nil {
            var line = "白方 \(white ?? "?") · 黑方 \(black ?? "?")"
            if let date { line += " · \(date)" }
            gameInfo = line
        } else {
            gameInfo = nil
        }
    }

    private func firstCapture(_ pattern: String, in text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let range = NSRange(text.startIndex..., in: text)
        guard let match = regex.firstMatch(in: text, range: range),
              match.numberOfRanges > 1,
              let r = Range(match.range(at: 1), in: text) else { return nil }
        return String(text[r])
    }

    private func startReview() {
        let pgn = pgnText.trimmingCharacters(in: .whitespacesAndNewlines)
        if pgn.isEmpty {
            alertMessage = "请先粘贴 PGN 棋谱"
            return
        }
        guard let color = userColor else {
            alertMessage = "请选择你执白还是执黑"
            return
        }
        if !Prefs.privacyAck {
            alertMessage = "请先完成隐私说明确认（重新打开 App 可见引导）"
            return
        }
        if !Prefs.hasApiKey {
            statusText = "请先在设置里填写 API Key"
            path.append(AppRoute.settings)
            return
        }

        isBusy = true
        statusText = ""
        progressDone = 0
        progressTotal = 0

        Task {
            do {
                let result = try await Pipeline.run(
                    pgnText: pgn,
                    userColor: color,
                    onStep: { step in
                        Task { @MainActor in
                            statusText = step
                        }
                    },
                    onProgress: { done, total in
                        Task { @MainActor in
                            progressDone = done
                            progressTotal = total
                        }
                    }
                )
                await MainActor.run {
                    statusText = "完成：\(result.html.lastPathComponent)"
                    isBusy = false
                    path.append(AppRoute.review)
                }
            } catch {
                await MainActor.run {
                    statusText = "失败：\(error.localizedDescription)"
                    isBusy = false
                }
            }
        }
    }
}
