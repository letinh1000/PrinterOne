import Foundation

enum PrinterProtocol: String, Codable, CaseIterable, Identifiable {
    case raw = "RAW"
    case lpr = "LPR"
    var id: String { rawValue }
    var defaultPort: Int { self == .raw ? 9100 : 515 }
    var displayName: String { self == .raw ? "RAW (9100)" : "LPR (515)" }
}

enum PrintColorMode: String, Codable, CaseIterable, Identifiable {
    case bw = "CANON_G1010_BW"
    case color = "CANON_G1010_COLOR"
    case rawPassthrough = "RAW_PASSTHROUGH"
    var id: String { rawValue }
    var displayName: String {
        switch self {
        case .bw: return "Đen trắng (Tốc độ cao)"
        case .color: return "In màu (CMYK)"
        case .rawPassthrough: return "Raw Pass-through (.prn)"
        }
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
    var id: Int { rawValue }
    var displayName: String {
        switch self {
        case .fitMargin: return "Vừa khổ giấy - Có lề (Không cắt ảnh)"
        case .fitPaper: return "Vừa khổ giấy - Sát mép (Không cắt ảnh)"
        case .cropFill: return "Phóng đầy trang (Cắt viền tràn lề)"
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
    var brightness: Int = 0 // -40 to +40
    var orientation: PrintOrientation = .auto
    var scaleMode: ScaleMode = .fitMargin
    var photosPerPage: Int = 1 // 1, 2, or 4
    var fastLowMemMode: Bool = false // true = 150 DPI, false = 300 DPI
}

struct PrinterProfile: Identifiable, Codable, Equatable {
    var id: String = UUID().uuidString
    var name: String
    var ip: String
    var remoteVpnIp: String = "10.8.0.1"
    var `protocol`: PrinterProtocol
    var port: Int
    var queueName: String
    var colorMode: PrintColorMode
    var copies: Int = 1

    enum CodingKeys: String, CodingKey {
        case id, name, ip, remoteVpnIp, `protocol`, port, queueName, colorMode, copies
    }

    init(
        id: String = UUID().uuidString,
        name: String,
        ip: String,
        remoteVpnIp: String = "10.8.0.1",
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
        `protocol` = try c.decode(PrinterProtocol.self, forKey: .protocol)
        port = try c.decode(Int.self, forKey: .port)
        queueName = try c.decode(String.self, forKey: .queueName)
        colorMode = try c.decode(PrintColorMode.self, forKey: .colorMode)
        copies = try c.decodeIfPresent(Int.self, forKey: .copies) ?? 1
    }

    var hasDistinctVpnIp: Bool {
        let trimmed = remoteVpnIp.trimmingCharacters(in: .whitespacesAndNewlines)
        return !trimmed.isEmpty && trimmed != ip.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var subtitle: String {
        let base = (`protocol` == .lpr)
            ? "\(ip):\(port) • LPR (\(queueName))"
            : "\(ip):\(port) • RAW TCP/IP"
        if hasDistinctVpnIp {
            return "\(base) • VPN: \(remoteVpnIp)"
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
