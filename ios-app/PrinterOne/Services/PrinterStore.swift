import Foundation
import Combine

/// Persists saved network printer profiles and active printer selection (shared with Share Extension via App Group if configured).
@MainActor
final class PrinterStore: ObservableObject {
    private static let printersKey = "printerone_saved_printers"
    private static let activeIdKey = "printerone_active_printer_id"
    static let appGroupId = "group.com.printerone.ios"

    @Published var printers: [PrinterProfile] = []
    @Published var activePrinter: PrinterProfile = .defaultCanonG1010
    @Published var onlineStatusText: String = "Đang kiểm tra..."
    @Published var isOnline: Bool = false

    private let defaults: UserDefaults

    init() {
        self.defaults = UserDefaults(suiteName: Self.appGroupId) ?? .standard
        load()
    }

    func load() {
        if let data = defaults.data(forKey: Self.printersKey),
           let decoded = try? JSONDecoder().decode([PrinterProfile].self, from: data),
           !decoded.isEmpty {
            printers = decoded
        } else {
            printers = [.defaultCanonG1010]
            save()
        }
        let activeId = defaults.string(forKey: Self.activeIdKey) ?? ""
        if let found = printers.first(where: { $0.id == activeId }) {
            activePrinter = found
        } else {
            activePrinter = printers[0]
            defaults.set(activePrinter.id, forKey: Self.activeIdKey)
        }
    }

    func save() {
        if let data = try? JSONEncoder().encode(printers) {
            defaults.set(data, forKey: Self.printersKey)
        }
        defaults.set(activePrinter.id, forKey: Self.activeIdKey)
    }

    func select(_ profile: PrinterProfile) {
        activePrinter = profile
        defaults.set(profile.id, forKey: Self.activeIdKey)
        checkActivePrinterOnline()
    }

    func upsertAndSelect(_ profile: PrinterProfile) {
        var p = profile
        if let idx = printers.firstIndex(where: { $0.id == p.id || ($0.ip == p.ip && $0.port == p.port) }) {
            p.id = printers[idx].id
            printers[idx] = p
        } else {
            printers.insert(p, at: 0)
        }
        activePrinter = p
        save()
        checkActivePrinterOnline()
    }

    func delete(_ profile: PrinterProfile) {
        guard printers.count > 1 else { return }
        printers.removeAll { $0.id == profile.id }
        if activePrinter.id == profile.id {
            activePrinter = printers[0]
        }
        save()
        checkActivePrinterOnline()
    }

    func checkActivePrinterOnline() {
        let target = activePrinter
        onlineStatusText = "Đang kiểm tra..."
        Task {
            let ok = await NetworkPrintClient.testConnection(host: target.ip, port: target.port, timeout: 2.5)
            if ok {
                self.isOnline = true
                self.onlineStatusText = "Online"
            } else {
                let altProto: PrinterProtocol = target.protocol == .lpr ? .raw : .lpr
                let altOk = await NetworkPrintClient.testConnection(host: target.ip, port: altProto.defaultPort, timeout: 2.5)
                if altOk {
                    self.isOnline = true
                    self.onlineStatusText = "Online qua \(altProto.rawValue):\(altProto.defaultPort) (Cổng \(target.port) đóng)"
                } else if target.hasNgrokEndpoint || target.hasOpenVpnEndpoint {
                    if target.hasNgrokEndpoint {
                        let ngHost = target.resolvedNgrokHost
                        let ngPort = target.resolvedNgrokPort
                        if await NetworkPrintClient.testConnection(host: ngHost, port: ngPort, timeout: 4.0) {
                            self.isOnline = true
                            self.onlineStatusText = "Online qua Ngrok (\(ngHost):\(ngPort))"
                            return
                        }
                    }
                    if target.hasOpenVpnEndpoint {
                        let vpnIp = target.resolvedRemoteHost
                        let vpnPort = target.effectiveRemotePort
                        let vpnPrimary = await NetworkPrintClient.testConnection(host: vpnIp, port: vpnPort, timeout: 4.0)
                        let isStdPort = (vpnPort == 515 || vpnPort == 9100)
                        let vpnAlt = (vpnPrimary || !isStdPort) ? vpnPrimary : await NetworkPrintClient.testConnection(host: vpnIp, port: altProto.defaultPort, timeout: 3.0)
                        if vpnPrimary || vpnAlt {
                            self.isOnline = true
                            self.onlineStatusText = "Online qua OpenVPN (\(vpnIp):\(vpnPort))"
                            return
                        }
                    }
                    self.isOnline = false
                    self.onlineStatusText = "Offline (Chạm để thử lại hoặc kiểm tra Ngrok/VPN)"
                } else {
                    self.isOnline = false
                    self.onlineStatusText = "Offline (Chạm để thử lại)"
                }
            }
        }
    }
}
