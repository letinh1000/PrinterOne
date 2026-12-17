import Foundation

enum PrinterProtocol: String, Codable, CaseIterable, Identifiable {
    case raw = "RAW"
    case lpr = "LPR"
    case ipp = "IPP"
    var id: String { rawValue }
    var defaultPort: Int {
        switch self {
        case .raw: return 9100
        case .lpr: return 515
        case .ipp: return 631
        }
    }
    var displayName: String {
        switch self {
        case .raw: return "RAW (9100)"
        case .lpr: return "LPR (515)"
        case .ipp: return "IPP (631)"
        }
    }
}

enum PrintColorMode: String, Codable, CaseIterable, Identifiable {
    case bw = "CANON_G1010_BW"
    case color = "CANON_G1010_COLOR"
    case hpPdfDirect = "HP_PDF_DIRECT"
    case hpPdfColor = "HP_PDF_COLOR"
    case thermal80mm = "THERMAL_ESCPOS_80"
    case thermal58mm = "THERMAL_ESCPOS_58"
    case thermalTspl = "THERMAL_TSPL_100X150"
    case rawPassthrough = "RAW_PASSTHROUGH"
    var id: String { rawValue }
    var isHpPdfDirect: Bool { self == .hpPdfDirect || self == .hpPdfColor }
    var isThermalEscPos: Bool { self == .thermal80mm || self == .thermal58mm }
    var isThermalTspl: Bool { self == .thermalTspl }
    var thermalWidthPx: Int { self == .thermal58mm ? ThermalEscPosEncoder.width58mmPx : ThermalEscPosEncoder.width80mmPx }
    var supportsColor: Bool {
        switch self {
        case .hpPdfDirect, .thermal80mm, .thermal58mm, .thermalTspl, .rawPassthrough: return false
        case .bw, .color, .hpPdfColor: return true
        }
    }
    var displayName: String {
        switch self {
        case .bw: return "Canon PIXMA G-series (Đen trắng / Màu)"
        case .color: return "Canon PIXMA G-series (Màu mặc định)"
        case .hpPdfDirect: return "HP / Laser / AirPrint Đơn sắc (PDF/PJL)"
        case .hpPdfColor: return "HP / Epson / AirPrint Màu (PDF/PJL)"
        case .thermal80mm: return "Máy in nhiệt ESC/POS 80mm (Xprinter/Bill)"
        case .thermal58mm: return "Máy in nhiệt ESC/POS 58mm (Mini Bill)"
        case .thermalTspl: return "Máy in tem vận đơn TSPL (XP-420B/470B - 100×150mm)"
        case .rawPassthrough: return "Raw Pass-through (.prn / .pcl / TSPL)"
        }
    }
    static func suggestDriver(for name: String) -> PrintColorMode {
        let lower = name.lowercased()
        if lower.contains("420b") || lower.contains("470b") || lower.contains("490b")
            || lower.contains("350b") || lower.contains("365b") || lower.contains("tspl")
            || lower.contains("gprinter") || lower.contains("tsc") || lower.contains("n41")
            || lower.contains("label") || lower.contains("tem") {
            return .thermalTspl
        }
        if lower.contains("58mm") || lower.contains("xp-58") || lower.contains("k58") { return .thermal58mm }
        if lower.contains("xprinter") || lower.contains("80mm") || lower.contains("zywell")
            || lower.contains("hprt") || lower.contains("thermal") || lower.contains("escpos")
            || lower.contains("bill") || lower.contains("tm-t") {
            return .thermal80mm
        }
        if lower.contains("canon") || lower.contains("g1010") || lower.contains("g2010")
            || lower.contains("g3010") || lower.contains("pixma") {
            return .bw
        }
        if lower.contains("color") || lower.contains("officejet") || lower.contains("deskjet")
            || lower.contains("envy") || lower.contains("smart tank") || lower.contains("ecotank")
            || lower.contains("epson") {
            return .hpPdfColor
        }
        if lower.contains("hp") || lower.contains("m402") || lower.contains("m404")
            || lower.contains("m426") || lower.contains("m428") || lower.contains("laser")
            || lower.contains("brother") || lower.contains("kyocera") || lower.contains("ricoh")
            || lower.contains("esp32") || lower.contains("airprint") || lower.contains("lbp") {
            return .hpPdfDirect
        }
        return .bw
    }
}

enum DitherMode: Int, Codable, CaseIterable, Identifiable {
    case floydSteinberg = 0
    case orderedBayer = 1
    case threshold = 2
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .floydSteinberg: return "Floyd-Steinberg (Mịn nhất)"
        case .orderedBayer: return "Ordered Bayer (Nhanh)"
        case .threshold: return "Threshold (Văn bản sắc nét)"
        }
    }
}

enum PrintOrientation: Int, Codable, CaseIterable, Identifiable {
    case auto = 0
    case portrait = 1
    case landscape = 2
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .auto: return "Tự động"
        case .portrait: return "Dọc"
        case .landscape: return "Ngang"
        }
    }
}

enum PageFilterMode: Int, Codable, CaseIterable, Identifiable {
    case all = 0
    case odd = 1
    case even = 2
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .all: return "Tất cả các trang (1 mặt)"
        case .odd: return "Chỉ trang lẻ (In 2 mặt - Lượt 1)"
        case .even: return "Chỉ trang chẵn (In 2 mặt - Lượt 2)"
        }
    }
}

enum ScaleMode: Int, Codable, CaseIterable, Identifiable {
    case fitMargin = 0
    case fitPaper = 1
    case cropFill = 2
    case bindingWide = 3
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .fitMargin: return "Vừa khổ giấy có lề (Khóa tỉ lệ, không cắt)"
        case .fitPaper: return "Sát mép tràn viền (Khóa tỉ lệ, phủ kín 100%)"
        case .cropFill: return "Tràn viền không cắt ảnh (Khóa tỉ lệ, 0 lề)"
        case .bindingWide: return "Lề rộng +8 mm (Đóng gáy tài liệu, khóa tỉ lệ)"
        }
    }
}

struct PrintOptions: Codable, Equatable {
    var copies: Int = 1
    var fromPage: Int = 1
    var toPage: Int = Int.max
    var pageFilter: PageFilterMode = .all
    var reverseOrder: Bool = false
    var ditherMode: DitherMode = .floydSteinberg
    var brightness: Int = 0  // -40 to +40
    var darkness: Int = 0    // -30 to +30 (ink density, keeps white 255 pure)
    var contrast: Int = 0    // -30 to +30 (sharpens faded receipts/scans)
    var orientation: PrintOrientation = .auto
    var scaleMode: ScaleMode = .fitMargin
    var photosPerPage: Int = 1 // 1, 2, or 4
    var nupBorder: Bool = false
    var fastLowMemMode: Bool = false // true = 150 DPI, false = 300 DPI

    static func buildToneLut(darkness: Int, contrast: Int) -> [Int]? {
        let d = max(-30, min(30, darkness))
        let c = max(-30, min(30, contrast))
        if d == 0 && c == 0 { return nil }
        var lut = [Int](repeating: 0, count: 256)
        let slope = 1.0 + Double(c) / 45.0
        let shift = -Double(d) * 2.2
        for i in 0..<255 {
            let v = Int(round((Double(i) - 128.0) * slope + 128.0 + shift))
            lut[i] = max(0, min(255, v))
        }
        lut[255] = 255
        return lut
    }
}

enum RemotePrintMode: Int, Codable, CaseIterable, Identifiable {
    case off = 0
    case ngrok = 1
    case openVpn = 2
    case auto = 3
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .off: return "Tắt (Chỉ in LAN nội bộ)"
        case .ngrok: return "Ngrok TCP (Internet - Không cần VPN)"
        case .openVpn: return "OpenVPN Server (Padavan)"
        case .auto: return "Tự động (Ngrok TCP + OpenVPN)"
        }
    }
}

struct PrinterProfile: Identifiable, Codable, Equatable {
    var id: String = UUID().uuidString
    var name: String
    var ip: String
    var remoteVpnIp: String = "10.8.0.1"
    var remotePort: Int = 0 // 0 = same as local port
    var remoteEnabled: Bool = true
    var ngrokEndpoint: String = ""
    var remoteMode: RemotePrintMode = .auto
    var `protocol`: PrinterProtocol
    var port: Int
    var queueName: String
    var colorMode: PrintColorMode
    var copies: Int = 1

    enum CodingKeys: String, CodingKey {
        case id, name, ip, remoteVpnIp, remotePort, remoteEnabled, ngrokEndpoint, remoteMode, `protocol`, port, queueName, colorMode, copies
    }

    init(
        id: String = UUID().uuidString,
        name: String,
        ip: String,
        remoteVpnIp: String = "10.8.0.1",
        remotePort: Int = 0,
        remoteEnabled: Bool = true,
        ngrokEndpoint: String = "",
        remoteMode: RemotePrintMode? = nil,
        protocol: PrinterProtocol,
        port: Int,
        queueName: String,
        colorMode: PrintColorMode,
        copies: Int = 1
    ) {
        self.id = id
        self.name = name
        self.ip = ip
        self.remoteVpnIp = remoteVpnIp
        self.remotePort = max(0, remotePort)
        let resolvedMode = remoteMode ?? (remoteEnabled ? .auto : .off)
        self.remoteMode = resolvedMode
        self.remoteEnabled = (resolvedMode != .off)
        self.ngrokEndpoint = ngrokEndpoint
        self.protocol = `protocol`
        self.port = port
        self.queueName = queueName
        self.colorMode = colorMode
        self.copies = copies
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        name = try c.decode(String.self, forKey: .name)
        ip = try c.decode(String.self, forKey: .ip)
        remoteVpnIp = try c.decodeIfPresent(String.self, forKey: .remoteVpnIp) ?? "10.8.0.1"
        remotePort = try c.decodeIfPresent(Int.self, forKey: .remotePort) ?? 0
        let decodedEnabled = try c.decodeIfPresent(Bool.self, forKey: .remoteEnabled) ?? !remoteVpnIp.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        ngrokEndpoint = try c.decodeIfPresent(String.self, forKey: .ngrokEndpoint) ?? ""
        remoteMode = try c.decodeIfPresent(RemotePrintMode.self, forKey: .remoteMode) ?? (decodedEnabled ? .auto : .off)
        remoteEnabled = (remoteMode != .off)
        `protocol` = try c.decode(PrinterProtocol.self, forKey: .protocol)
        port = try c.decode(Int.self, forKey: .port)
        queueName = try c.decode(String.self, forKey: .queueName)
        colorMode = try c.decode(PrintColorMode.self, forKey: .colorMode)
        copies = try c.decodeIfPresent(Int.self, forKey: .copies) ?? 1
    }

    var resolvedNgrokHost: String {
        Self.parseHost(ngrokEndpoint)
    }

    var resolvedNgrokPort: Int {
        let p = Self.parsePort(ngrokEndpoint)
        return p > 0 ? p : port
    }

    var hasNgrokEndpoint: Bool {
        guard remoteMode == .ngrok || remoteMode == .auto else { return false }
        return !resolvedNgrokHost.isEmpty
    }

    var resolvedRemoteHost: String {
        Self.parseHost(remoteVpnIp)
    }

    var effectiveRemotePort: Int {
        if remotePort > 0 { return remotePort }
        let p = Self.parsePort(remoteVpnIp)
        return p > 0 ? p : port
    }

    var hasOpenVpnEndpoint: Bool {
        guard remoteMode == .openVpn || remoteMode == .auto else { return false }
        let host = resolvedRemoteHost
        guard !host.isEmpty else { return false }
        return host != ip.trimmingCharacters(in: .whitespacesAndNewlines) || effectiveRemotePort != port
    }

    var hasDistinctVpnIp: Bool {
        hasNgrokEndpoint || hasOpenVpnEndpoint
    }

    private static func parseHost(_ raw: String) -> String {
        let cleaned = stripSchemeAndPath(raw)
        guard !cleaned.isEmpty else { return "" }
        if let colon = cleaned.lastIndex(of: ":") {
            let portStr = String(cleaned[cleaned.index(after: colon)...])
            if !portStr.isEmpty, Int(portStr) != nil {
                return String(cleaned[..<colon]).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return cleaned
    }

    private static func parsePort(_ raw: String) -> Int {
        let cleaned = stripSchemeAndPath(raw)
        if let colon = cleaned.lastIndex(of: ":") {
            let portStr = String(cleaned[cleaned.index(after: colon)...])
            if let parsed = Int(portStr), parsed > 0, parsed <= 65535 {
                return parsed
            }
        }
        return 0
    }

    private static func stripSchemeAndPath(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let range = s.range(of: "://") {
            s = String(s[range.upperBound...])
        }
        if let slash = s.firstIndex(of: "/") {
            s = String(s[..<slash])
        }
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var subtitle: String {
        let driverTag: String
        switch colorMode {
        case .hpPdfDirect: driverTag = "HP Laser Đen trắng"
        case .hpPdfColor: driverTag = "IP Màu PDF/PJL"
        case .rawPassthrough: driverTag = "Raw (.prn)"
        default: driverTag = (`protocol` == .lpr) ? "Canon LPR (\(queueName))" : "Canon RAW"
        }
        let base = "\(ip):\(port) • \(driverTag)"
        if hasNgrokEndpoint && hasOpenVpnEndpoint {
            return "\(base) • Ngrok: \(resolvedNgrokHost):\(resolvedNgrokPort) • VPN: \(resolvedRemoteHost)"
        } else if hasNgrokEndpoint {
            return "\(base) • Ngrok: \(resolvedNgrokHost):\(resolvedNgrokPort)"
        } else if hasOpenVpnEndpoint {
            return "\(base) • VPN: \(resolvedRemoteHost):\(effectiveRemotePort)"
        }
        return base
    }

    static var defaultCanonG1010: PrinterProfile {
        PrinterProfile(
            name: "Canon G1010 series",
            ip: "192.168.11.10",
            remoteVpnIp: "10.8.0.1",
            protocol: .raw,
            port: 9100,
            queueName: "LPRServer",
            colorMode: .bw,
            copies: 1
        )
    }
}
