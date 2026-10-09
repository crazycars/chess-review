import SwiftUI
import WebKit

/// Shows `Documents/.../chess-reviews/index.html` in a WKWebView (library / review archive).
struct ReviewView: View {
    @Environment(\.dismiss) private var dismiss

    @State private var missingIndex = false
    @State private var htmlFiles: [URL] = []
    @State private var showSharePicker = false
    @State private var shareItems: [Any] = []
    @State private var showShareSheet = false

    private var reviewsDir: URL { AppPaths.reviewsDirectory }
    private var indexURL: URL { reviewsDir.appendingPathComponent("index.html") }

    var body: some View {
        Group {
            if missingIndex {
                ContentUnavailableView(
                    "还没有复盘",
                    systemImage: "doc.text",
                    description: Text("先在首页生成一盘")
                )
            } else {
                ReviewWebView(indexURL: indexURL, readAccessURL: reviewsDir)
                    .ignoresSafeArea(edges: .bottom)
            }
        }
        .navigationTitle("复盘档案")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("分享") {
                    refreshHTMLFiles()
                    showSharePicker = true
                }
                .disabled(missingIndex || htmlFiles.isEmpty)
            }
        }
        .confirmationDialog("分享哪个文件？", isPresented: $showSharePicker, titleVisibility: .visible) {
            ForEach(htmlFiles, id: \.path) { file in
                Button(file.lastPathComponent) {
                    shareItems = [file]
                    showShareSheet = true
                }
            }
            Button("取消", role: .cancel) {}
        }
        .sheet(isPresented: $showShareSheet) {
            ActivityShareSheet(items: shareItems)
        }
        .onAppear {
            let exists = FileManager.default.fileExists(atPath: indexURL.path)
            if !exists {
                missingIndex = true
                // Dismiss after a beat so the message is visible briefly
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) {
                    dismiss()
                }
            } else {
                refreshHTMLFiles()
            }
        }
    }

    private func refreshHTMLFiles() {
        let files = (try? FileManager.default.contentsOfDirectory(
            at: reviewsDir,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        )) ?? []
        htmlFiles = files
            .filter { $0.pathExtension.lowercased() == "html" }
            .sorted { a, b in
                a.lastPathComponent > b.lastPathComponent
            }
    }
}

/// WKWebView wrapper — loads local file URL with directory read access for relative assets + localStorage.
struct ReviewWebView: UIViewRepresentable {
    let indexURL: URL
    let readAccessURL: URL

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        let pagePrefs = WKWebpagePreferences()
        pagePrefs.allowsContentJavaScript = true
        config.defaultWebpagePreferences = pagePrefs
        // localStorage / DOM storage enabled by default on WKWebView

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.loadFileURL(indexURL, allowingReadAccessTo: readAccessURL)
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

/// UIActivityViewController bridge for sharing review HTML files.
private struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
