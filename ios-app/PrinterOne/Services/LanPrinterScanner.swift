import Foundation
import Network
import Combine

struct DiscoveredPrinter: Identifiable, Hashable {
    var id: String { ip }
    let ip: String
    let serviceName: String?
    let hasRaw9100: Bool
    let hasLpr515: Bool
    let hasIpp631: Bool

    var suggestedName: String {
        if let name = serviceName, !name.isEmpty { return name }
        if hasRaw9100 && hasLpr515 { return "ASUS Router / Canon Printer (\(ip))" }
        if hasRaw9100 { return "RAW Network Printer (\(ip))" }
        if hasLpr515 { return "LPR Network Printer (\(ip))" }
        return "Network Printer (\(ip))"
    }

    var portsSummary: String {
        var parts: [String] = []
        if hasRaw9100 { parts.append("RAW:9100") }
        if hasLpr515 { parts.append("LPR:515") }
        if hasIpp631 { parts.append("IPP:631") }
        return parts.joined(separator: " ")
    }

    func toProfile() -> PrinterProfile {
        let proto: PrinterProtocol = hasRaw9100 ? .raw : .lpr
        return PrinterProfile(
            name: suggestedName,
            ip: ip,
            protocol: proto,
            port: proto.defaultPort,
            queueName: "LPRServer",
            colorMode: .bw,
            copies: 1
        )
    }
}

/// Concurrent LAN subnet scanner (RAW 9100 / LPR 515) + Bonjour/mDNS (NWBrowser) for iOS.
@MainActor
final class LanPrinterScanner: ObservableObject {
    @Published var isScanning = false
    @Published var progress: Double = 0
    @Published var statusText = "Quét tự động Bonjour/mDNS và toàn bộ dải IP Wi-Fi (RAW 9100 / LPR 515)"
    @Published var discovered: [DiscoveredPrinter] = []

    private var scanTask: Task<Void, Never>?
    private var browsers: [NWBrowser] = []

    func startScan() {
        stopScan()
        isScanning = true
        progress = 0
        discovered = []

        let prefix = Self.detectLocalSubnetPrefix()
        statusText = "Đang quét Bonjour/mDNS & mạng LAN \(prefix)1 - 254..."

        startBonjourDiscovery()

        scanTask = Task {
            var completed = 0
            let total = 254

            await withTaskGroup(of: DiscoveredPrinter?.self) { group in
                let maxConcurrent = 40
                var nextHost = 1

                for _ in 0..<maxConcurrent {
                    if nextHost <= total {
                        let ip = "\(prefix)\(nextHost)"
                        nextHost += 1
                        group.addTask { await Self.probeHost(ip: ip) }
                    }
                }

                for await result in group {
                    if Task.isCancelled { break }
                    completed += 1
                    if completed % 6 == 0 || completed == total {
                        self.progress = Double(completed) / Double(total)
                    }
                    if let found = result {
                        self.addUniquePrinter(found)
                    }
                    if nextHost <= total {
                        let ip = "\(prefix)\(nextHost)"
                        nextHost += 1
                        group.addTask { await Self.probeHost(ip: ip) }
                    }
                }
            }

            self.stopBonjourDiscovery()
            self.isScanning = false
            self.progress = 1.0
            if self.discovered.isEmpty {
                self.statusText = "Không tìm thấy máy in tự động. Hãy nhập IP thủ công bên dưới (VD: 192.168.11.10)."
            } else {
                self.statusText = "Tìm thấy \(self.discovered.count) thiết bị in trong mạng LAN. Chạm để chọn:"
            }
        }
    }

    func stopScan() {
        scanTask?.cancel()
        scanTask = nil
        stopBonjourDiscovery()
        isScanning = false
    }

    private func addUniquePrinter(_ printer: DiscoveredPrinter) {
        if !discovered.contains(where: { $0.ip == printer.ip }) {
            discovered.append(printer)
        }
    }

    private func startBonjourDiscovery() {
        let types = ["_pdl-datastream._tcp", "_printer._tcp", "_ipp._tcp"]
        let queue = DispatchQueue(label: "PrinterOne.Bonjour")
        for type in types {
            let browser = NWBrowser(for: .bonjour(type: type, domain: nil), using: .tcp)
            browser.browseResultsChangedHandler = { [weak self] results, _ in
                for result in results {
                    if case let .service(name, svcType, _, _) = result.endpoint {
                        let conn = NWConnection(to: result.endpoint, using: .tcp)
                        conn.stateUpdateHandler = { state in
                            if case .ready = state {
                                if let remote = conn.currentPath?.remoteEndpoint,
                                   case let .hostPort(host, _) = remote {
                                    let ip = "\(host)".components(separatedBy: "%").first ?? ""
                                    if !ip.isEmpty && !ip.contains(":") {
                                        let dp = DiscoveredPrinter(
                                            ip: ip,
                                            serviceName: name,
                                            hasRaw9100: svcType.contains("pdl-datastream"),
                                            hasLpr515: svcType.contains("_printer"),
                                            hasIpp631: svcType.contains("_ipp")
                                        )
                                        Task { @MainActor [weak self] in
                                            self?.addUniquePrinter(dp)
                                        }
                                    }
                                }
                                conn.cancel()
                            } else if case .failed = state {
                                conn.cancel()
                            }
                        }
                        conn.start(queue: queue)
                    }
                }
            }
            browser.start(queue: queue)
            browsers.append(browser)
        }
    }

    private func stopBonjourDiscovery() {
        for b in browsers { b.cancel() }
        browsers.removeAll()
    }

    private static func probeHost(ip: String) async -> DiscoveredPrinter? {
        let has9100 = await NetworkPrintClient.testConnection(host: ip, port: 9100, timeout: 0.35)
        let has515 = await NetworkPrintClient.testConnection(host: ip, port: 515, timeout: 0.35)
        if has9100 || has515 {
            return DiscoveredPrinter(ip: ip, serviceName: nil, hasRaw9100: has9100, hasLpr515: has515, hasIpp631: false)
        }
        return nil
    }

    /// Reads the active Wi-Fi IPv4 interface (`en0`) subnet prefix (e.g. "192.168.11.").
    static func detectLocalSubnetPrefix() -> String {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return "192.168.11." }
        defer { freeifaddrs(ifaddr) }

        var ptr = firstAddr
        while true {
            let interface = ptr.pointee
            let addrFamily = interface.ifa_addr.pointee.sa_family
            if addrFamily == UInt8(AF_INET) {
                let name = String(cString: interface.ifa_name)
                if name == "en0" || name == "en1" {
                    var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    getnameinfo(interface.ifa_addr, socklen_t(interface.ifa_addr.pointee.sa_len),
                                &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST)
                    let ip = String(cString: hostname)
                    let parts = ip.split(separator: ".")
                    if parts.count == 4 {
                        return "\(parts[0]).\(parts[1]).\(parts[2])."
                    }
                }
            }
            if let next = interface.ifa_next { ptr = next } else { break }
        }
        return "192.168.11."
    }
}
