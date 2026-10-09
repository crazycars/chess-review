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
                LabeledContent("API Key（仅保存在本机）") {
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

            Section {
                Text(
                    "内置 Stockfish WASM（GPL-3.0）、Burnett 棋子图形（GPL-3.0+）。"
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
    }

    private func save() {
        let url = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard url.hasPrefix("https://") || url.hasPrefix("http://") else {
            alertMessage = "API 地址需要以 http(s):// 开头"
            return
        }
        Prefs.baseURL = url
        Prefs.apiKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        Prefs.model = model.trimmingCharacters(in: .whitespacesAndNewlines)
        // Prefs setters clamp screenMs ≥ 50, refineMs ≥ 100
        Prefs.screenMs = Int(screenMs) ?? Prefs.defaultScreenMs
        Prefs.refineMs = Int(refineMs) ?? Prefs.defaultRefineMs
        Prefs.deepThink = deepThink
        // Refresh displayed clamped values
        screenMs = String(Prefs.screenMs)
        refineMs = String(Prefs.refineMs)
        dismiss()
    }
}
