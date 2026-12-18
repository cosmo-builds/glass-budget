import SwiftUI
import AppIntents
import Foundation

@main
struct GlassBudgetApp: App {
    var body: some Scene {
        WindowGroup { ContentView() }
    }
}

/// Shortcuts / Siri intake: Log Expense in Fils.
/// Queued in UserDefaults, applied by ContentView after Face ID unlock
/// via the existing app.html intake handler.
struct LogExpenseIntent: AppIntent {
    static var title: LocalizedStringResource = "Log Expense in Fils"
    static var description = IntentDescription("Log an expense in Fils from Shortcuts, Siri or an automation. It is added after you unlock Fils with Face ID.")
    static var openAppWhenRun: Bool = true
    @Parameter(title: "Amount (AED)") var amount: Double
    @Parameter(title: "Merchant") var merchant: String?
    @Parameter(title: "Note") var note: String?
    @Parameter(title: "Type (expense or income)") var type: String?
    func perform() async throws -> some IntentResult & ProvidesDialog {
        var item: [String: String] = ["amount": String(format: "%.2f", amount)]
        if let merchant, !merchant.isEmpty { item["merchant"] = merchant }
        if let note, !note.isEmpty { item["note"] = note }
        if let type, !type.isEmpty { item["type"] = type }
        var queue = UserDefaults.standard.array(forKey: "fils.pendingIntakes") as? [[String: String]] ?? []
        queue.append(item)
        UserDefaults.standard.set(queue, forKey: "fils.pendingIntakes")
        return .result(dialog: "Queued in Fils. Unlock with Face ID to add it.")
    }
}

struct FilsShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: LogExpenseIntent(), phrases: ["Log an expense in \(.applicationName)", "Add an expense to \(.applicationName)", "Log spending in \(.applicationName)"], shortTitle: "Log Expense", systemImageName: "plus.circle.fill")
    }
}
