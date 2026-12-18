import SwiftUI
import WebKit
import UIKit
import LocalAuthentication
import UserNotifications

extension Notification.Name {
    static let ammOpenURL = Notification.Name("ammOpenURL")
}

/* Native Face ID lock preference. Default OFF: only the Fils settings toggle turns it on (synced via the ammFaceID bridge), never the shell on its own. */ private enum FaceIDLock { static let enabledKey = "filsFaceIDEnabled"; static var isEnabled: Bool { UserDefaults.standard.bool(forKey: enabledKey) }; static func setEnabled(_ enabled: Bool) { UserDefaults.standard.set(enabled, forKey: enabledKey) } } 
struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var lockEnabled = FaceIDLock.isEnabled; @State private var isUnlocked = !FaceIDLock.isEnabled
    @State private var isAuthenticating = false
    @State private var authMessage = ""

    var body: some View {
        ZStack {
            WebView(isUnlocked: isUnlocked, onFaceIDEnabledChanged: { enabled in lockEnabled = enabled; if !enabled { isUnlocked = true } })
                .ignoresSafeArea()
                .background(Color.black)
            if lockEnabled && !isUnlocked {
                lockScreen
            }
        }
        .onOpenURL { url in
            NotificationCenter.default.post(name: .ammOpenURL, object: url)
            authenticate()
        }
        .onAppear {
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
            authenticate()
        }
        .onChange(of: scenePhase) { phase in
            if phase == .background {
                if lockEnabled { isUnlocked = false }
            } else if phase == .active {
                authenticate()
            }
        }
    }

    private var lockScreen: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VStack(spacing: 18) {
                Image(systemName: "faceid")
                    .font(.system(size: 64, weight: .light))
                    .foregroundColor(.white)
                Text("Fils")
                    .font(.system(size: 40, weight: .bold, design: .rounded))
                    .foregroundColor(.white)
                Text(authMessage.isEmpty ? "Locked. Unlock with Face ID to see your money." : authMessage)
                    .font(.subheadline)
                    .foregroundColor(.gray)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
                Button(action: authenticate) {
                    Text(isAuthenticating ? "Unlocking..." : "Unlock with Face ID")
                        .font(.headline)
                        .foregroundColor(.black)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 14)
                        .background(Color.white)
                        .clipShape(Capsule())
                }
                .disabled(isAuthenticating)
            }
        }
    }

    private func authenticate() {
        guard lockEnabled, !isUnlocked, !isAuthenticating else { return }
        let context = LAContext()
        context.localizedFallbackTitle = "Use Passcode"
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            isUnlocked = true
            return
        }
        isAuthenticating = true
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Unlock Fils") { success, _ in
            DispatchQueue.main.async {
                isAuthenticating = false
                if success {
                    authMessage = ""
                    isUnlocked = true
                } else {
                    authMessage = "Face ID did not match. Tap Unlock to try again, or use your passcode."
                }
            }
        }
    }
}

struct WebView: UIViewRepresentable {
    var isUnlocked: Bool; var onFaceIDEnabledChanged: (Bool) -> Void = { _ in }

    func makeCoordinator() -> Coordinator { Coordinator(onFaceIDEnabledChanged: onFaceIDEnabledChanged) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let ucc = WKUserContentController()
        ucc.add(context.coordinator, name: "notify")
        ucc.add(context.coordinator, name: "haptic")
        ucc.add(context.coordinator, name: "backup")
        ucc.add(context.coordinator, name: "ammFaceID")
        config.userContentController = ucc
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.isOpaque = false
        webView.backgroundColor = .black
        webView.scrollView.backgroundColor = .black
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.navigationDelegate = context.coordinator
        context.coordinator.webView = webView
        context.coordinator.observeURLs()
        if let url = Bundle.main.url(forResource: "app", withExtension: "html") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) { context.coordinator.onFaceIDEnabledChanged = onFaceIDEnabledChanged;
        context.coordinator.setUnlocked(isUnlocked)
    }

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate { var onFaceIDEnabledChanged: (Bool) -> Void; init(onFaceIDEnabledChanged: @escaping (Bool) -> Void = { _ in }) { self.onFaceIDEnabledChanged = onFaceIDEnabledChanged; super.init() }
        weak var webView: WKWebView?
        private var unlocked = false
        private var processing = false
        private enum Action {
            case js(String)
            case intake([URLQueryItem])
        }
        private var queue: [Action] = []

        func observeURLs() {
            NotificationCenter.default.addObserver(forName: .ammOpenURL, object: nil, queue: .main) { [weak self] note in
                guard let self, let url = note.object as? URL else { return }
                self.handle(url: url)
            }
        }

        func setUnlocked(_ value: Bool) {
            let wasUnlocked = unlocked
            unlocked = value
            if value && !wasUnlocked {
                drainPendingIntakes()
            }
            if value { processNext() }
        }

        private func handle(url: URL) {
            let host = (url.host ?? "").lowercased()
            let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let allowed: Set<String> = ["amount", "merchant", "note", "type", "add"]
            let intakeItems = items.filter { allowed.contains($0.name) && !($0.value ?? "").isEmpty }
            if host == "summary" {
                enqueue(.js("if(window.__ammDailySummary)window.__ammDailySummary();"))
            } else if !intakeItems.isEmpty {
                enqueue(.intake(intakeItems))
            } else {
                enqueue(.js("if(window.__ammQuickAdd)window.__ammQuickAdd();"))
            }
        }

        private func drainPendingIntakes() {
            let pending = UserDefaults.standard.array(forKey: "fils.pendingIntakes") as? [[String: String]] ?? []
            guard !pending.isEmpty else { return }
            UserDefaults.standard.removeObject(forKey: "fils.pendingIntakes")
            let order = ["amount", "merchant", "note", "type", "add"]
            for item in pending {
                let items = order.compactMap { key -> URLQueryItem? in
                    guard let value = item[key], !value.isEmpty else { return nil }
                    return URLQueryItem(name: key, value: value)
                }
                if !items.isEmpty { queue.append(.intake(items)) }
            }
        }

        private func enqueue(_ action: Action) {
            queue.append(action)
            processNext()
        }

        private func processNext() {
            guard unlocked, !processing, let webView, !webView.isLoading, !queue.isEmpty else { return }
            processing = true
            let action = queue.removeFirst()
            switch action {
            case .js(let script):
                webView.evaluateJavaScript(script) { [weak self] _, _ in
                    self?.processing = false
                    self?.processNext()
                }
            case .intake(let items):
                guard let fileURL = Bundle.main.url(forResource: "app", withExtension: "html"),
                      var components = URLComponents(url: fileURL, resolvingAgainstBaseURL: false) else {
                    processing = false
                    processNext()
                    return
                }
                components.queryItems = items
                guard let intakeURL = components.url else {
                    processing = false
                    processNext()
                    return
                }
                webView.loadFileURL(intakeURL, allowingReadAccessTo: fileURL.deletingLastPathComponent())
            }
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            processing = false
            if unlocked {
                drainPendingIntakes()
                processNext()
            }
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            processing = false
            processNext()
        }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            let body = message.body as? [String: Any] ?? [:]
            switch message.name {
            case "notify":
                scheduleNotification(body: body)
            case "ammFaceID":
            handleFaceID(body: body)
        case "backup":
                backup(body: body)
            case "haptic":
                haptic(body: body)
            default:
                break
            }
        }

        private func scheduleNotification(body: [String: Any]) {
            let hour = body["hour"] as? Int ?? 21
            let minute = body["minute"] as? Int ?? 0
            let center = UNUserNotificationCenter.current()
            center.removePendingNotificationRequests(withIdentifiers: ["amm-daily"])
            let content = UNMutableNotificationContent()
            content.title = "Fils"
            content.body = "Tap to log today's spending."
            content.sound = .default
            var date = DateComponents()
            date.hour = hour
            date.minute = minute
            let trigger = UNCalendarNotificationTrigger(dateMatching: date, repeats: true)
            center.add(UNNotificationRequest(identifier: "amm-daily", content: content, trigger: trigger))
        }

        private func backup(body: [String: Any]) {
            guard let json = body["json"] as? String else { return }
            let file = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first?.appendingPathComponent("amm-backup.json")
            if let file { try? json.write(to: file, atomically: true, encoding: .utf8) }
        }

        private func haptic(body: [String: Any]) {
            let type = body["type"] as? String ?? "save"
            if type == "delete" {
                UINotificationFeedbackGenerator().notificationOccurred(.warning)
            } else {
                UIImpactFeedbackGenerator(style: .medium).impactOccurred(intensity: 0.5)
            }
        }
    }
}

// MARK: - Face ID bridge (ammFaceID)
//
// JS contract:
//   postMessage({ action: "authenticate", reason: "Unlock AMM" }) scans once; { action: "setEnabled", enabled: Bool } syncs the Fils settings toggle to the native lock (default OFF) without scanning and without a result callback.
//   A plain string "authenticate", an empty object, or a missing reason also work;
//   the reason defaults to "Unlock AMM".
// The result is delivered back to JS in two ways:
//   window.__ammFaceIDResult(success, errorMessageOrNull)
//   window.dispatchEvent(new CustomEvent("ammFaceIDResult", { detail: { success: Bool, error: StringOrNull } }))
// Authentication uses .deviceOwnerAuthentication, so Face ID / Touch ID is
// offered first with device-passcode fallback. NSFaceIDUsageDescription is
// declared in project.yml (Info.plist properties).
extension WebView.Coordinator {
    func handleFaceID(body: [String: Any]) { if (body["action"] as? String) == "setEnabled" { let enabled = (body["enabled"] as? Bool) ?? false; FaceIDLock.setEnabled(enabled); DispatchQueue.main.async { [weak self] in self?.onFaceIDEnabledChanged(enabled) }; return }
        let reason = (body["reason"] as? String) ?? "Unlock AMM"
        let context = LAContext()
        context.localizedFallbackTitle = "Use Passcode"
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            sendFaceIDResult(success: false, error: error?.localizedDescription ?? "Authentication is not available on this device.")
            return
        }
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) { [weak self] success, authError in
            DispatchQueue.main.async {
                self?.sendFaceIDResult(success: success, error: success ? nil : (authError?.localizedDescription ?? "Authentication failed."))
            }
        }
    }

    private func sendFaceIDResult(success: Bool, error: String?) {
        let payload: [String: Any] = ["success": success, "error": error ?? NSNull()]
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
              let json = String(data: data, encoding: .utf8) else { return }
        let js = "(function(d){if(window.__ammFaceIDResult){window.__ammFaceIDResult(d.success,d.error);}window.dispatchEvent(new CustomEvent('ammFaceIDResult',{detail:d}));})(\(json));"
        DispatchQueue.main.async { [weak self] in
            self?.webView?.evaluateJavaScript(js, completionHandler: nil)
        }
    }
}
