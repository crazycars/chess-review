import SwiftUI

/// First-run wizard mirroring Android `OnboardingActivity`.
struct OnboardingView: View {
    var onFinished: (_ loadSample: Bool) -> Void

    @State private var privacyAck = Prefs.privacyAck
    @State private var alertMessage: String? = nil
    @State private var showPrivacy = false
    @State private var showSettings = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("把一盘棋变成互动复盘")
                        .font(.title2.bold())
                    Text("粘贴 PGN → 本机引擎分析 → 你的云端 AI 写讲解 → 离线互动网页。引擎全程在本机；讲解需要联网调用你配置的模型。")
                        .font(.body)
                        .foregroundStyle(.secondary)

                    Text("1. 了解数据如何离开本机")
                        .font(.headline)
                    Text("复盘时，棋谱摘要与引擎证据会发送到你在设置里填写的 AI 服务商（默认智谱 GLM）。本 App 不运营自有服务器，也不上传到 Mission Nine Lab。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Button("查看隐私政策") { showPrivacy = true }
                    Toggle("我已了解：PGN 相关内容会发送到我选择的 AI 服务商", isOn: $privacyAck)
                        .font(.subheadline)

                    Text("2. 配置你的 AI 账号")
                        .font(.headline)
                    Text("填写 OpenAI 兼容的 API 地址、Key 与模型，可用「测试连接」确认。Key 保存在本机钥匙串。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Button("打开设置并填写 API") { showSettings = true }
                        .buttonStyle(.bordered)

                    Text("3. 可选：先试一盘示例")
                        .font(.headline)
                    Text("载入一盘虚构短局，选执白后点「开始复盘」即可走通全流程。")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Button("载入示例并开始") {
                        finish(loadSample: true)
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding()
            }
            .navigationTitle("开始使用")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("稍后再说") { finish(loadSample: false) }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("我准备好了") {
                        if !Prefs.hasApiKey {
                            alertMessage = "请先在设置里填写 API Key"
                            showSettings = true
                            return
                        }
                        finish(loadSample: false)
                    }
                }
            }
            .sheet(isPresented: $showPrivacy) {
                NavigationStack {
                    LegalDocumentView(resourceName: "privacy", title: "隐私政策")
                }
            }
            .sheet(isPresented: $showSettings) {
                NavigationStack {
                    SettingsView()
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
        }
    }

    private func finish(loadSample: Bool) {
        guard privacyAck else {
            alertMessage = "请先勾选隐私说明"
            return
        }
        Prefs.privacyAck = true
        Prefs.onboardingDone = true
        onFinished(loadSample)
    }
}
