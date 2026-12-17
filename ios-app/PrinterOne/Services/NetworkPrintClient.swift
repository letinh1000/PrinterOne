import Foundation
import Network

/// Native iOS network print client using Apple's Network.framework (NWConnection).
/// Supports RAW TCP/IP (port 9100) and LPR/LPD RFC 1179 (port 515, queue LPRServer).
/// Includes:
/// - Bidirectional drain loop on RAW 9100 (prevents TCP RST mid-page cutoffs on ASUS/Padavan p910nd)
/// - 16 KB chunk pacing + graceful half-close + EOF wait
/// - Automatic LPR (515) <-> RAW (9100) fallback on connection refused/timeout
final class NetworkPrintClient {

    enum PrintError: LocalizedError {
        case emptyFile
        case connectFailed(String)
        case protocolRejected(String)
        case cancelled

        var errorDescription: String? {
            switch self {
            case .emptyFile: return "Dữ liệu in rỗng hoặc không tồn tại."
            case .connectFailed(let m): return m
            case .protocolRejected(let m): return m
            case .cancelled: return "Đã hủy lệnh in."
            }
        }
    }

    private static let chunkSize = 32768 // 32KB chunks for faster throughput on Wi-Fi & large PDFs
    private static let connectTimeoutSec: Double = 8.0 // Internet / Ngrok TCP / OpenVPN-friendly connect timeout
    private static let maxConnectRetries = 3
    private static var jobCounter: Int = 1

    /// Detects active iOS VPN tunnel interfaces (utun / tun / ppp / ipsec) with an IPv4 address.
    static func activeVpnInterfaceSummary() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var ptr = firstAddr
        while true {
            let iface = ptr.pointee
            let flags = Int32(iface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0 && (flags & IFF_RUNNING) != 0
            if isUp, let addr = iface.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: iface.ifa_name)
                if name.hasPrefix("utun") || name.hasPrefix("tun") || name.hasPrefix("ppp") || name.hasPrefix("ipsec") {
                    var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    getnameinfo(addr, socklen_t(addr.pointee.sa_len),
                                &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST)
                    let ip = String(cString: hostname)
                    if !ip.isEmpty && !ip.hasPrefix("127.") {
                        return "\(name): \(ip)"
                    }
                }
            }
            if let next = iface.ifa_next { ptr = next } else { break }
        }
        return nil
    }

    static func testConnection(host: String, port: Int, timeout: TimeInterval = 3.0) async -> Bool {
        guard let nwPort = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else { return false }
        let conn = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: .tcp)
        return await withCheckedContinuation { cont in
            let lock = NSLock()
            var resumed = false
            let finish: (Bool) -> Void = { ok in
                lock.lock()
                defer { lock.unlock() }
                if !resumed {
                    resumed = true
                    conn.cancel()
                    cont.resume(returning: ok)
                }
            }

            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    finish(true)
                case .failed(_), .cancelled:
                    finish(false)
                default:
                    break
                }
            }
            let queue = DispatchQueue(label: "PrinterOne.Probe.\(host).\(port)")
            conn.start(queue: queue)
            queue.asyncAfter(deadline: .now() + timeout) {
                finish(false)
            }
        }
    }

    static func sendFile(
        profile: PrinterProfile,
        dataURL: URL,
        jobName: String,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int, String) -> Void
    ) async throws {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: dataURL.path),
              let size = attrs[.size] as? Int64, size > 0 else {
            throw PrintError.emptyFile
        }

        do {
            try await sendToHostWithProtocolFallback(
                host: profile.ip, primaryPort: profile.port, profile: profile, dataURL: dataURL, dataSize: size,
                jobName: jobName, isCancelled: isCancelled, onProgress: onProgress
            )
        } catch PrintError.connectFailed(_) {
            // 1) Try per-printer Ngrok TCP endpoint
            if profile.hasNgrokEndpoint {
                let ngrokHost = profile.resolvedNgrokHost
                let ngrokPort = profile.resolvedNgrokPort
                onProgress(6, "LAN \(profile.ip) không phản hồi, chuyển sang Ngrok TCP \(ngrokHost):\(ngrokPort)...")
                do {
                    try await sendToHostWithProtocolFallback(
                        host: ngrokHost, primaryPort: ngrokPort, profile: profile, dataURL: dataURL, dataSize: size,
                        jobName: jobName, isCancelled: isCancelled, onProgress: onProgress
                    )
                    return
                } catch PrintError.connectFailed(_) {
                    if !profile.hasOpenVpnEndpoint {
                        throw PrintError.connectFailed(
                            "Không thể kết nối qua LAN (\(profile.ip):\(profile.port)) lẫn Ngrok TCP (\(ngrokHost):\(ngrokPort)). "
                            + "Kiểm tra đường hầm Ngrok TCP trên Padavan."
                        )
                    }
                }
            }
            // 2) Try per-printer OpenVPN endpoint
            if profile.hasOpenVpnEndpoint {
                let vpnHost = profile.resolvedRemoteHost
                let vpnPort = profile.effectiveRemotePort
                onProgress(7, "Đang thử in từ xa qua OpenVPN \(vpnHost):\(vpnPort)...")
                do {
                    try await sendToHostWithProtocolFallback(
                        host: vpnHost, primaryPort: vpnPort, profile: profile, dataURL: dataURL, dataSize: size,
                        jobName: jobName, isCancelled: isCancelled, onProgress: onProgress
                    )
                    return
                } catch PrintError.connectFailed(_) {
                    throw PrintError.connectFailed(
                        "Không thể kết nối máy in qua LAN (\(profile.ip):\(profile.port)) lẫn từ xa (\(vpnHost):\(vpnPort)). "
                        + "Hãy kiểm tra Ngrok TCP trên Padavan hoặc bật OpenVPN Connect trước."
                    )
                }
            }
            throw PrintError.connectFailed(
                "Không thể kết nối \(profile.ip) (cả LPR:515 và RAW:9100 đều không phản hồi). "
                + "Hãy kiểm tra máy in đã bật nguồn/kết nối mạng và iPhone đang cùng Wi-Fi hoặc đã bật Ngrok/OpenVPN."
            )
        }
    }

    private static func sendToHostWithProtocolFallback(
        host: String,
        primaryPort: Int,
        profile: PrinterProfile,
        dataURL: URL,
        dataSize: Int64,
        jobName: String,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int, String) -> Void
    ) async throws {
        if profile.protocol == .ipp {
            try await IppPrintClient.sendPrintJob(
                host: host, port: primaryPort, path: "/ipp/print",
                dataURL: dataURL, documentFormat: "application/pdf",
                jobName: jobName, copies: 1, onProgress: onProgress
            )
            return
        }
        var lastConnectError: Error?
        for attempt in 1...maxConnectRetries {
            if isCancelled() { throw PrintError.cancelled }
            do {
                if profile.protocol == .lpr {
                    try await sendViaLPR(
                        host: host, port: primaryPort, queueName: profile.queueName,
                        dataURL: dataURL, dataSize: dataSize, jobName: jobName,
                        isCancelled: isCancelled, onProgress: onProgress
                    )
                } else {
                    try await sendViaRAW(
                        host: host, port: primaryPort,
                        dataURL: dataURL, dataSize: dataSize,
                        isCancelled: isCancelled, onProgress: onProgress
                    )
                }
                return
            } catch PrintError.connectFailed(let errMsg) {
                lastConnectError = PrintError.connectFailed(errMsg)
                if attempt < maxConnectRetries {
                    onProgress(5, "Cổng \(primaryPort) tạm bận (thử lại \(attempt + 1)/\(maxConnectRetries))...")
                    try? await Task.sleep(nanoseconds: UInt64(attempt) * 1_500_000_000)
                    continue
                }
            }
        }

        if let err = lastConnectError {
            // Only auto-fallback LPR(515) <-> RAW(9100) on standard printer ports (not custom Ngrok TCP ports)
            guard primaryPort == 515 || primaryPort == 9100 else {
                throw err
            }
            let fallbackIsRaw = (profile.protocol == .lpr)
            let fallbackPort = fallbackIsRaw ? 9100 : 515
            let fallbackName = fallbackIsRaw ? "RAW" : "LPR"
            onProgress(8, "Cổng \(primaryPort) không phản hồi, tự động chuyển sang \(fallbackName):\(fallbackPort)...")
            if fallbackIsRaw {
                try await sendViaRAW(
                    host: host, port: fallbackPort,
                    dataURL: dataURL, dataSize: dataSize,
                    isCancelled: isCancelled, onProgress: onProgress
                )
            } else {
                try await sendViaLPR(
                    host: host, port: fallbackPort, queueName: profile.queueName,
                    dataURL: dataURL, dataSize: dataSize, jobName: jobName,
                    isCancelled: isCancelled, onProgress: onProgress
                )
            }
        }
    }

    // MARK: - RAW TCP/IP (Port 9100) with Bidirectional Drain & Graceful EOF

    private static func sendViaRAW(
        host: String,
        port: Int,
        dataURL: URL,
        dataSize: Int64,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int, String) -> Void
    ) async throws {
        onProgress(5, "Đang kết nối RAW \(host):\(port)...")
        let conn = try await openConnection(host: host, port: port)
        defer { conn.cancel() }

        // Start continuous bidirectional drain so Canon/p910nd status bytes never cause TCP RST
        let drainTask = Task.detached {
            while !Task.isCancelled {
                let done = await receiveAndDiscard(conn)
                if done { break }
            }
        }

        let handle = try FileHandle(forReadingFrom: dataURL)
        defer { try? handle.close() }

        var totalSent: Int64 = 0
        var lastPct = 10
        onProgress(10, "Đang truyền RAW (\(formatSize(dataSize)))...")

        while true {
            if isCancelled() {
                drainTask.cancel()
                throw PrintError.cancelled
            }
            let chunk = handle.readData(ofLength: chunkSize)
            if chunk.isEmpty { break }
            try await sendData(conn, data: chunk, isComplete: false)
            totalSent += Int64(chunk.count)
            let pct = 10 + Int((totalSent * 85) / max(1, dataSize))
            if pct > lastPct {
                lastPct = pct
                onProgress(pct, "Đang gửi dữ liệu (\(formatSize(totalSent))/\(formatSize(dataSize)))...")
            }
        }

        // Send graceful TCP FIN (half-close) and wait briefly for p910nd to flush USB and close
        onProgress(97, "Đang chờ máy in nhận hết dữ liệu...")
        try await sendData(conn, data: Data(), isComplete: true)

        let waitDeadline = Date().addingTimeInterval(30.0)
        while !drainTask.isCancelled && Date() < waitDeadline {
            if isCancelled() {
                drainTask.cancel()
                throw PrintError.cancelled
            }
            try? await Task.sleep(nanoseconds: 250_000_000)
            // Check if connection closed cleanly by peer
            if conn.state == .cancelled { break }
        }
        drainTask.cancel()
        onProgress(100, "Đã gửi xong lệnh in qua RAW port \(port)!")
    }

    // MARK: - LPR / LPD (RFC 1179, Port 515)

    private static func sendViaLPR(
        host: String,
        port: Int,
        queueName: String,
        dataURL: URL,
        dataSize: Int64,
        jobName: String,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int, String) -> Void
    ) async throws {
        let queue = queueName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "LPRServer" : queueName
        let safeJob = sanitizeASCII(jobName)
        jobCounter = (jobCounter % 999) + 1
        let jobId = String(format: "%03d", jobCounter)
        let ctrlFile = "cfA\(jobId)ios"
        let dataFile = "dfA\(jobId)ios"

        let controlBody = "Hios\nPios\nJ\(safeJob)\nl\(dataFile)\nU\(dataFile)\nN\(safeJob)\n"
        let controlData = Data(controlBody.utf8)

        onProgress(5, "Đang kết nối LPR \(host):\(port) (\(queue))...")
        let conn = try await openConnection(host: host, port: port)
        defer { conn.cancel() }

        // 1. Receive printer job
        var cmd1 = Data([0x02])
        cmd1.append(Data("\(queue)\n".utf8))
        try await sendData(conn, data: cmd1, isComplete: false)
        try await expectAck(conn, context: "LPR queue '\(queue)' bị từ chối")

        // 2. Control file header + body
        onProgress(10, "Đang gửi tiêu đề LPR...")
        var cmd2 = Data([0x02])
        cmd2.append(Data("\(controlData.count) \(ctrlFile)\n".utf8))
        try await sendData(conn, data: cmd2, isComplete: false)
        try await expectAck(conn, context: "LPR control header bị từ chối")

        var bodyWithNul = controlData
        bodyWithNul.append(0x00)
        try await sendData(conn, data: bodyWithNul, isComplete: false)
        try await expectAck(conn, context: "LPR control body bị từ chối")

        // 3. Data file header + stream
        onProgress(15, "Đang truyền dữ liệu (\(formatSize(dataSize)))...")
        var cmd3 = Data([0x03])
        cmd3.append(Data("\(dataSize) \(dataFile)\n".utf8))
        try await sendData(conn, data: cmd3, isComplete: false)
        try await expectAck(conn, context: "LPR data header bị từ chối")

        let handle = try FileHandle(forReadingFrom: dataURL)
        defer { try? handle.close() }

        var totalSent: Int64 = 0
        var lastPct = 15
        while true {
            if isCancelled() { throw PrintError.cancelled }
            let chunk = handle.readData(ofLength: chunkSize)
            if chunk.isEmpty { break }
            try await sendData(conn, data: chunk, isComplete: false)
            totalSent += Int64(chunk.count)
            let pct = 15 + Int((totalSent * 80) / max(1, dataSize))
            if pct > lastPct {
                lastPct = pct
                onProgress(pct, "Đang gửi dữ liệu (\(formatSize(totalSent))/\(formatSize(dataSize)))...")
            }
        }

        try await sendData(conn, data: Data([0x00]), isComplete: false)
        onProgress(97, "Đang chờ router xác nhận hoàn tất...")
        try await expectAck(conn, context: "LPR không nhận được xác nhận", allowEOF: true)
        onProgress(100, "Đã gửi xong lệnh in qua LPR (\(queue))!")
    }

    // MARK: - NWConnection Async Helpers

    private static func openConnection(host: String, port: Int) async throws -> NWConnection {
        guard let nwPort = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else {
            throw PrintError.connectFailed("Cổng mạng không hợp lệ: \(port)")
        }
        let params = NWParameters.tcp
        if let tcp = params.defaultProtocolStack.transportProtocol as? NWProtocolTCP.Options {
            tcp.noDelay = true
            tcp.enableKeepalive = true
            tcp.connectionTimeout = Int(connectTimeoutSec)
        }
        let conn = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: params)

        return try await withCheckedThrowingContinuation { cont in
            let lock = NSLock()
            var resumed = false
            let finish: (Result<NWConnection, Error>) -> Void = { res in
                lock.lock()
                defer { lock.unlock() }
                if !resumed {
                    resumed = true
                    if case .failure = res { conn.cancel() }
                    cont.resume(with: res)
                }
            }
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    finish(.success(conn))
                case .failed(let err):
                    finish(.failure(PrintError.connectFailed("Kết nối \(host):\(port) thất bại: \(err.localizedDescription)")))
                case .waiting(let err):
                    finish(.failure(PrintError.connectFailed("Không thể kết nối \(host):\(port): \(err.localizedDescription)")))
                default:
                    break
                }
            }
            let queue = DispatchQueue(label: "PrinterOne.Conn.\(host).\(port)")
            conn.start(queue: queue)
            queue.asyncAfter(deadline: .now() + connectTimeoutSec) {
                finish(.failure(PrintError.connectFailed("Hết thời gian kết nối tới \(host):\(port)")))
            }
        }
    }

    private static func sendData(_ conn: NWConnection, data: Data, isComplete: Bool) async throws {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            conn.send(content: data, contentContext: isComplete ? .finalMessage : .defaultMessage, isComplete: isComplete, completion: .contentProcessed { error in
                if let error = error {
                    cont.resume(throwing: PrintError.protocolRejected("Lỗi gửi dữ liệu: \(error.localizedDescription)"))
                } else {
                    cont.resume()
                }
            })
        }
    }

    private static func expectAck(_ conn: NWConnection, context: String, allowEOF: Bool = false) async throws {
        let ackByte: UInt8? = try await withCheckedThrowingContinuation { cont in
            conn.receive(minimumIncompleteLength: 1, maximumLength: 1) { data, _, isComplete, error in
                if let error = error {
                    cont.resume(throwing: PrintError.protocolRejected("\(context): \(error.localizedDescription)"))
                    return
                }
                if let b = data?.first {
                    cont.resume(returning: b)
                } else if isComplete {
                    cont.resume(returning: nil)
                } else {
                    cont.resume(returning: nil)
                }
            }
        }
        if let b = ackByte {
            if b != 0 { throw PrintError.protocolRejected("\(context) (mã router: \(b))") }
        } else if !allowEOF {
            throw PrintError.protocolRejected("\(context) (router đóng kết nối)")
        }
    }

    private static func receiveAndDiscard(_ conn: NWConnection) async -> Bool {
        await withCheckedContinuation { cont in
            conn.receive(minimumIncompleteLength: 1, maximumLength: 1024) { _, _, isComplete, error in
                cont.resume(returning: isComplete || error != nil)
            }
        }
    }

    private static func sanitizeASCII(_ input: String) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "_-."))
        let cleaned = String(input.unicodeScalars.filter { allowed.contains($0) }.prefix(32))
        return cleaned.isEmpty ? "document" : cleaned
    }

    private static func formatSize(_ bytes: Int64) -> String {
        if bytes >= 1024 * 1024 {
            return String(format: "%.1f MB", Double(bytes) / (1024.0 * 1024.0))
        }
        return "\(max(1, bytes / 1024)) KB"
    }
}
