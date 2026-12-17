import Foundation
import UIKit
import PDFKit

/// Native iOS encoder for HP LaserJet / IP network printers (e.g. HP LaserJet Pro M402dw)
/// using HP PJL + Direct PDF 1.7 over TCP JetDirect port 9100 or LPR port 515.
final class HpPdfDirectEncoder {

    private static let a4Size = CGSize(width: 595, height: 842) // A4 in 72pt

    static func encodePDF(
        pdfURL: URL,
        outURL: URL,
        options: PrintOptions,
        jobName: String,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        let needsTransform = options.fromPage > 1
            || options.toPage < Int.max
            || options.pageFilter != .all
            || options.reverseOrder

        if !needsTransform {
            onProgress(40, "Đang đóng gói PDF trực tiếp cho HP LaserJet (PJL)...")
            let rawPDF = try Data(contentsOf: pdfURL)
            try writePjlWrapped(pdfData: rawPDF, to: outURL, copies: options.copies, jobName: jobName)
            onProgress(100, "Sẵn sàng gửi PDF trực tiếp tới máy in HP!")
            return
        }

        guard let doc = PDFDocument(url: pdfURL), doc.pageCount > 0 else {
            throw CanonG1010RasterEncoder.EncoderError.invalidPDF
        }
        let totalPages = doc.pageCount
        let startIdx = max(0, options.fromPage - 1)
        let endIdx = min(totalPages - 1, options.toPage - 1)
        let safeStart = startIdx <= endIdx ? startIdx : 0
        let safeEnd = startIdx <= endIdx ? endIdx : (totalPages - 1)

        var indices: [Int] = []
        for i in safeStart...safeEnd {
            let pNum = i + 1
            if options.pageFilter == .odd && pNum % 2 == 0 { continue }
            if options.pageFilter == .even && pNum % 2 != 0 { continue }
            indices.append(i)
        }
        if indices.isEmpty { throw CanonG1010RasterEncoder.EncoderError.noMatchingPages }
        if options.reverseOrder { indices.reverse() }

        let newDoc = PDFDocument()
        for (idxPos, pageIdx) in indices.enumerated() {
            if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
            onProgress((idxPos * 90) / max(1, indices.count), "Đang chuẩn bị trang \(pageIdx + 1)/\(totalPages) cho HP...")
            if let page = doc.page(at: pageIdx) {
                newDoc.insert(page, at: newDoc.pageCount)
            }
        }
        guard let pdfData = newDoc.dataRepresentation() else {
            throw CanonG1010RasterEncoder.EncoderError.ioError("Không thể tạo PDF lọc trang cho HP.")
        }
        try writePjlWrapped(pdfData: pdfData, to: outURL, copies: options.copies, jobName: jobName)
        onProgress(100, "Sẵn sàng gửi PDF tới máy in HP (\(indices.count) trang)")
    }

    static func encodeImages(
        images: [UIImage],
        outURL: URL,
        options: PrintOptions,
        jobName: String,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard !images.isEmpty else { throw CanonG1010RasterEncoder.EncoderError.invalidImage }
        let perPage = (options.photosPerPage == 2 || options.photosPerPage == 4) ? options.photosPerPage : 1
        let totalPages = (images.count + perPage - 1) / perPage
        let pageBounds = CGRect(origin: .zero, size: a4Size)
        let renderer = UIGraphicsPDFRenderer(bounds: pageBounds)

        let pdfData = renderer.pdfData { ctx in
            for p in 0..<totalPages {
                if isCancelled() { return }
                onProgress((p * 90) / max(1, totalPages), "Đang tạo trang PDF \(p + 1)/\(totalPages) cho HP...")
                ctx.beginPage()
                UIColor.white.setFill()
                ctx.fill(pageBounds)

                let margin: CGFloat = (options.scaleMode == .bindingWide) ? 26 : ((options.scaleMode == .fitMargin) ? 10 : 0)
                let availW = a4Size.width - margin * 2
                let availH = a4Size.height - margin * 2
                let gap = max(10, margin)
                let borderlessFill = (options.scaleMode == .fitPaper)
                let stretchFull = (options.scaleMode == .cropFill)

                let startImg = p * perPage
                let endImg = min(images.count, startImg + perPage)
                for k in 0..<(endImg - startImg) {
                    let img = images[startImg + k]
                    let cell: CGRect
                    if perPage == 1 {
                        cell = CGRect(x: margin, y: margin, width: availW, height: availH)
                    } else if perPage == 2 {
                        let ch = (availH - gap) / 2
                        cell = CGRect(x: margin, y: margin + CGFloat(k) * (ch + gap), width: availW, height: ch)
                    } else {
                        let cw = (availW - gap) / 2
                        let ch = (availH - gap) / 2
                        let col = CGFloat(k % 2)
                        let row = CGFloat(k / 2)
                        cell = CGRect(x: margin + col * (cw + gap), y: margin + row * (ch + gap), width: cw, height: ch)
                    }

                    let drawRect: CGRect
                    if stretchFull {
                        drawRect = cell
                    } else {
                        let scale = borderlessFill
                            ? max(cell.width / max(1, img.size.width), cell.height / max(1, img.size.height))
                            : min(cell.width / max(1, img.size.width), cell.height / max(1, img.size.height))
                        let dw = img.size.width * scale
                        let dh = img.size.height * scale
                        drawRect = CGRect(
                            x: cell.minX + (cell.width - dw) / 2,
                            y: cell.minY + (cell.height - dh) / 2,
                            width: dw,
                            height: dh
                        )
                    }
                    ctx.cgContext.saveGState()
                    ctx.cgContext.clip(to: cell)
                    img.draw(in: drawRect)
                    ctx.cgContext.restoreGState()
                }
            }
        }

        if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
        try writePjlWrapped(pdfData: pdfData, to: outURL, copies: options.copies, jobName: jobName)
        onProgress(100, "Sẵn sàng gửi tới máy in HP (\(totalPages) trang)")
    }

    private static func writePjlWrapped(pdfData: Data, to outURL: URL, copies: Int, jobName: String) throws {
        let cleaned = jobName
            .replacingOccurrences(of: "\"", with: "")
            .replacingOccurrences(of: "\r", with: "")
            .replacingOccurrences(of: "\n", with: "")
        let safeJob = String((cleaned.isEmpty ? "PrinterOne" : cleaned).prefix(40))
        let effCopies = max(1, copies)

        let header = "\u{1B}%-12345X@PJL JOB NAME=\"\(safeJob)\"\r\n"
            + "@PJL SET COPIES=\(effCopies)\r\n"
            + "@PJL ENTER LANGUAGE=PDF\r\n"
        let footer = "\r\n\u{1B}%-12345X@PJL EOJ NAME=\"\(safeJob)\"\r\n\u{1B}%-12345X"

        var outData = Data()
        outData.reserveCapacity(header.utf8.count + pdfData.count + footer.utf8.count)
        outData.append(Data(header.utf8))
        outData.append(pdfData)
        outData.append(Data(footer.utf8))
        try outData.write(to: outURL, options: .atomic)
    }
}
