import SwiftUI
import WebKit

/// Loads bundled `legal/*.html` (privacy / source-offer) in a WKWebView.
struct LegalDocumentView: View {
    let resourceName: String
    let title: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let url = Bundle.main.url(forResource: resourceName, withExtension: "html", subdirectory: "legal")
                ?? Bundle.main.url(forResource: resourceName, withExtension: "html") {
                LegalWebView(url: url)
            } else {
                Text("无法加载文档")
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("关闭") { dismiss() }
            }
        }
    }
}

private struct LegalWebView: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> WKWebView {
        let web = WKWebView()
        web.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
