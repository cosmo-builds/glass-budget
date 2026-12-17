import SwiftUI
import WebKit
import UIKit

extension Notification.Name {
    static let ammOpenURL = Notification.Name("ammOpenURL")
}

struct ContentView: View {
    var body: some View {
        WebView()
            .ignoresSafeArea()
            .background(Color.black)
            .onOpenURL { url in
                NotificationCenter.default.post(name: .ammOpenURL, object: url)
            }
    }
}

struct WebView: UIViewRepresentable {
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        // Default data store: localStorage (his money data) survives restarts
        // and reinstalls over the same bundle ID.
        config.websiteDataStore = .default()
        // Native haptic bridge: app.html posts {type: "save"|"delete", style: "light"}
        // to window.webkit.messageHandlers.ammHaptic — only on log/delete.
        config.userContentController.add(context.coordinator, name: "ammHaptic")
        config.userContentController.add(context.coordinator, name: "glassBudgetHaptic")
        config.userContentController.add(context.coordinator, name: "ammBackup")

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.isOpaque = false
        webView.backgroundColor = .black
        webView.scrollView.backgroundColor = .black
        webView.scrollView.bounces = false
        context.coordinator.webView = webView
        context.coordinator.observeURLs()
        if let url = Bundle.main.url(forResource: "app", withExtension: "html") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKScriptMessageHandler {
        weak var webView: WKWebView?
        private var observer: NSObjectProtocol?
        private var pendingJS: String?

        func observeURLs() {
            observer = NotificationCenter.default.addObserver(
                forName: .ammOpenURL, object: nil, queue: .main
            ) { [weak self] note in
                guard let url = note.object as? URL else { return }
                // amm://add -> logger, amm://summary -> today's summary toast
                let js: String
                switch url.host?.lowercased() {
                case "summary": js = "window.__ammDailySummary && window.__ammDailySummary();"
                default: js = "window.__ammQuickAdd && window.__ammQuickAdd();"
                }
                guard let webView = self?.webView else { return }
                if webView.isLoading {
                    self?.pendingJS = js
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) { [weak self] in
                        if let pending = self?.pendingJS {
                            self?.webView?.evaluateJavaScript(pending)
                            self?.pendingJS = nil
                        }
                    }
                } else {
                    webView.evaluateJavaScript(js)
                }
            }
        }

        func userContentController(
            _ userContentController: WKUserContentController,
            didReceive message: WKScriptMessage
        ) {
            if message.name == "ammBackup" {
                // One file, overwritten each night: Documents/amm-backup.json
                var json: String?
                if let body = message.body as? String { json = body }
                else if let body = message.body as? [String: Any],
                        let data = try? JSONSerialization.data(withJSONObject: body),
                        let str = String(data: data, encoding: .utf8) { json = str }
                if let json,
                   let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
                    try? json.write(to: docs.appendingPathComponent("amm-backup.json"), atomically: true, encoding: .utf8)
                }
                return
            }
            // Subtle only, per Ajmal: one light tap on log, slightly softer on delete.
            var type = "save"
            if let body = message.body as? [String: Any], let t = body["type"] as? String {
                type = t
            }
            let generator = UIImpactFeedbackGenerator(style: .light)
            generator.prepare()
            generator.impactOccurred(intensity: type == "delete" ? 0.45 : 0.6)
        }
    }
}
