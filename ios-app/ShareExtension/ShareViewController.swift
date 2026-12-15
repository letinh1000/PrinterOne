import UIKit
import UniformTypeIdentifiers

/// iOS Share Extension: copies a shared PDF/Image into the App Group container
/// and opens the main PrinterOne app directly to the Print Options preview sheet.
final class ShareViewController: UIViewController {

    private let appGroupId = "group.com.printerone.ios"

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        handleSharedItems()
    }

    private func handleSharedItems() {
        guard let extensionItem = extensionContext?.inputItems.first as? NSExtensionItem,
              let attachments = extensionItem.attachments, !attachments.isEmpty else {
            finish()
            return
        }

        let supportedTypes = [UTType.pdf.identifier, UTType.image.identifier, UTType.data.identifier]
        guard let provider = attachments.first(where: { att in
            supportedTypes.contains(where: { att.hasItemConformingToTypeIdentifier($0) })
        }) else {
            finish()
            return
        }

        let matchedType = supportedTypes.first(where: { provider.hasItemConformingToTypeIdentifier($0) }) ?? UTType.data.identifier

        provider.loadFileRepresentation(forTypeIdentifier: matchedType) { [weak self] url, _ in
            guard let self = self, let srcURL = url else {
                self?.finish()
                return
            }
            if let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: self.appGroupId) {
                let inbox = container.appendingPathComponent("ShareInbox", isDirectory: true)
                try? FileManager.default.removeItem(at: inbox)
                try? FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)
                let dest = inbox.appendingPathComponent(srcURL.lastPathComponent)
                try? FileManager.default.copyItem(at: srcURL, to: dest)
            }
            DispatchQueue.main.async {
                self.openHostApp()
            }
        }
    }

    private func openHostApp() {
        guard let url = URL(string: "printerone://share") else {
            finish()
            return
        }
        let openSelector = sel_registerName("openURL:")
        var responder: UIResponder? = self
        while let r = responder {
            if r.responds(to: openSelector) {
                _ = r.perform(openSelector, with: url)
                finish()
                return
            }
            responder = r.next
        }
        finish()
    }

    private func finish() {
        DispatchQueue.main.async {
            self.extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
        }
    }
}
