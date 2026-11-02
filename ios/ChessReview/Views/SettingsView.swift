import SwiftUI

/// AI / engine settings mirroring Android `SettingsActivity`.
struct SettingsView: View {
    @Environment(\.dismiss) private var dismiss

    @State private var baseURL = Prefs.baseURL
    @State private var apiKey = Prefs.apiKey
    @State private var model = Prefs.model
    @State private var screenMs = String(Prefs.screenMs)
    @State private var refineMs = String(Prefs.refineMs)
    @State private var deepThink = Prefs.deepThink
    @State private var alertMessage: String? = nil
    @State private var testResult = ""
    @State private var testing = false
    @State private var showPrivacy = false
    @State private var showSource = false

    var body: some View {
        Form {
            Section {
                LabeledContent("API 地址（OpenAI 兼容）") {
                    TextField("https://…", text: $baseURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .multilineTextAlignment(.trailing)
                }
                LabeledContent("API Key（钥匙串加密）") {
                    SecureField("sk-…", text: $apiKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .multilineTextAlignment(.trailing)
                }
                LabeledContent("模型名") {
                    TextField("model", text: $model)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .multilineTextAlignment(.trailing)
                }
                Button {
                    testConnection()
                } label: {
                    if testing {
                        ProgressView()
                    } else {
                        Text("测试连接")
                    }
                }
                .disabled(testing)
                if !testResult.isEmpty {
                    Text(testResult)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                }
            } footer: {
                Text("API Key 保存在本机钥匙串（This Device Only），不会写入明文 UserDefaults。")
            }

            Section {
                LabeledContent("全盘筛查每步毫秒数") {
                    TextField("300", text: $screenMs)
                        .keyboardType(.numberPad)
                        .multilineTextAlignment(.trailing)
                }
                LabeledContent("关键局面加深毫秒数") {
                    TextField("1500", text: $refineMs)
                        .keyboardType(.numberPad)
                        .multilineTextAlignment(.trailing)
                }
                Toggle("深度思考（讲解更深入，但可能多等几分钟）", isOn: $deepThink)
            }

            Section {
                Button("保存") {
                    save()
                }
                .frame(maxWidth: .infinity)
            }

            Section("隐私与合规") {
                Button("查看隐私政策") { showPrivacy = true }
                Button("GPL 源码提供说明") { showSource = true }
                Text(
                    "内置 Stockfish WASM（GPL-3.0）与项目自有棋子图形。"
                        + "App 仅限自用侧载；若公开分发需整体按 GPLv3 开源并提供对应源码。"
                )
                .font(.caption2)
                .foregroundStyle(.secondary)
            }
        }
        .navigationTitle("AI 与引擎设置")
        .navigationBarTitleDisplayMode(.inline)
        .alert("提示", isPresented: Binding(
            get: { alertMessage != nil },
            set: { if !$0 { alertMessage = nil } }
        )) {
            Button("好", role: .cancel) {}
        } message: {
            Text(alertMessage ?? "")
        }
        .sheet(isPresented: $showPrivacy) {
            NavigationStack {
                LegalDocumentView(resourceName: "privacy", title: "隐私政策")
            }
        }
        .sheet(isPresented: $showSource) {
            NavigationStack {
                LegalDocumentView(resourceName: "source-offer", title: "源码提供说明")
            }
        }
    }

    private func persistFields() -> Bool {
        let url = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard url.hasPrefix("https://") || url.hasPrefix("http://") else {
            alertMessage = "API 地址需要以 http(s):// 开头"
            return false
        }
        Prefs.baseURL = url
        Prefs.apiKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        Prefs.model = model.trimmingCharacters(in: .whitespacesAndNewlines)
        Prefs.screenMs = Int(screenMs) ?? Prefs.defaultScreenMs
        Prefs.refineMs = Int(refineMs) ?? Prefs.defaultRefineMs
        Prefs.deepThink = deepThink
        screenMs = String(Prefs.screenMs)
        refineMs = String(Prefs.refineMs)
        return true
    }

    private func testConnection() {
        guard persistFields() else { return }
        guard Prefs.hasApiKey else {
            alertMessage = "请先填写 API Key"
            return
        }
        testing = true
        testResult = "正在测试连接…"
        let coach = LlmCoach(
            baseURL: Prefs.baseURL,
            apiKey: Prefs.apiKey,
            model: Prefs.model,
            deepThink: Prefs.deepThink
        )
        Task {
            do {
                let msg = try await coach.testConnection()
                await MainActor.run {
                    testResult = msg
                    testing = false
                }
            } catch {
                await MainActor.run {
                    testResult = "连接失败：\(error.localizedDescription)"
                    testing = false
                }
            }
        }
    }

    private func save() {
        guard persistFields() else { return }
        dismiss()
    }
}
