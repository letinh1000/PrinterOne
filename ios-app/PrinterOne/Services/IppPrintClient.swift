import Foundation

/// Lightweight IPP/1.1 Print-Job client (port 631 / AirPrint / ESP32-S3 AirPrint / CUPS).
final class IppPrintClient {

    static func sendPrintJob(
        host: String,
        port: Int,
        path: String = "/ipp/print",
        dataURL: URL,
        documentFormat: String = "application/pdf",
        jobName: String,
        copies: Int = 1,
        onProgress: @escaping (Int, String) -> Void
    ) async throws {
        let effPort = port > 0 ? port : 631
        let cleanPath = path.hasPrefix("/") ? path : "/\(path)"
        let printerUri = "ipp://\(host):\(effPort)\(cleanPath)"
        guard let url = URL(string: "http://\(host):\(effPort)\(cleanPath)") else {
            throw NetworkPrintClient.PrintError.connectFailed("Địa chỉ IPP không hợp lệ: \(host):\(effPort)")
        }

        onProgress(10, "Đang gửi IPP/AirPrint tới \(host):\(effPort)...")
        let payload = try Data(contentsOf: dataURL)
        var body = buildPrintJobHeader(printerUri: printerUri, jobName: jobName, docFormat: documentFormat, copies: max(1, copies))
        body.append(payload)

        var req = URLRequest(url: url, timeoutInterval: 120)
        req.httpMethod = "POST"
        req.setValue("application/ipp", forHTTPHeaderField: "Content-Type")
        req.setValue("application/ipp", forHTTPHeaderField: "Accept")
        req.httpBody = body

        let (_, response) = try await URLSession.shared.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw NetworkPrintClient.PrintError.protocolRejected("Máy chủ IPP trả về HTTP \(http.statusCode)")
        }
        onProgress(100, "Đã gửi xong lệnh in qua IPP/AirPrint (\(host):\(effPort))!")
    }

    private static func buildPrintJobHeader(printerUri: String, jobName: String, docFormat: String, copies: Int) -> Data {
        var d = Data()
        // IPP 1.1, Print-Job (0x0002), request-id = 1
        d.append(contentsOf: [0x01, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x01])
        d.append(0x01) // operation-attributes-tag
        appendAttr(&d, tag: 0x47, name: "attributes-charset", value: "utf-8")
        appendAttr(&d, tag: 0x48, name: "attributes-natural-language", value: "en")
        appendAttr(&d, tag: 0x45, name: "printer-uri", value: printerUri)
        appendAttr(&d, tag: 0x42, name: "requesting-user-name", value: "PrinterOne")
        appendAttr(&d, tag: 0x42, name: "job-name", value: jobName.isEmpty ? "PrinterOne" : jobName)
        appendAttr(&d, tag: 0x49, name: "document-format", value: docFormat)
        if copies > 1 {
            d.append(0x02) // job-attributes-tag
            d.append(0x21) // integer
            let n = Data("copies".utf8)
            d.append(UInt8((n.count >> 8) & 0xFF)); d.append(UInt8(n.count & 0xFF))
            d.append(n)
            d.append(contentsOf: [0x00, 0x04])
            var cBE = Int32(copies).bigEndian
            withUnsafeBytes(of: &cBE) { d.append(contentsOf: $0) }
        }
        d.append(0x03) // end-of-attributes-tag
        return d
    }

    private static func appendAttr(_ d: inout Data, tag: UInt8, name: String, value: String) {
        let nb = Data(name.utf8), vb = Data(value.utf8)
        d.append(tag)
        d.append(UInt8((nb.count >> 8) & 0xFF)); d.append(UInt8(nb.count & 0xFF))
        d.append(nb)
        d.append(UInt8((vb.count >> 8) & 0xFF)); d.append(UInt8(vb.count & 0xFF))
        d.append(vb)
    }
}
