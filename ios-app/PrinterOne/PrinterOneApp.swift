import SwiftUI

@main
struct PrinterOneApp: App {
    @StateObject private var printerStore = PrinterStore()
    @StateObject private var jobManager = PrintJobManager.shared
    @StateObject private var appSettings = AppSettings.shared
    @State private var incomingURL: URL?

    var body: some Scene {
        WindowGroup {
            ContentView(incomingURL: $incomingURL)
                .environmentObject(printerStore)
                .environmentObject(jobManager)
                .environmentObject(appSettings)
                .preferredColorScheme(appSettings.preferredColorScheme)
                .onOpenURL { url in
                    if url.scheme == "printerone" {
                        // Handoff from Share Extension via App Group shared folder
                        if let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: PrinterStore.appGroupId) {
                            let inbox = container.appendingPathComponent("ShareInbox", isDirectory: true)
                            if let files = try? FileManager.default.contentsOfDirectory(at: inbox, includingPropertiesForKeys: nil),
                               let first = files.first {
                                incomingURL = first
                            }
                        }
                    } else {
                        incomingURL = url
                    }
                }
        }
    }
}
