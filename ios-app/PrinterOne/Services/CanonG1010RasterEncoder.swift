import Foundation
import CoreGraphics
import UIKit
import PDFKit

/// Native iOS high-speed Canon PIXMA G1010 IJ Raster encoder.
/// Mirrors the battle-tested Android encoder:
/// - 600 DPI printable area (4800 x 6408 px), 8-line PackBits bands
/// - Single reusable RGBA bitmap buffer across all PDF pages (300 DPI or 150 DPI fast mode)
/// - Floyd-Steinberg, Ordered Bayer 4x4, and Threshold dithering
/// - Page ranges, Manual Duplex (Odd/Even), Reverse order, Brightness, Auto-rotate, N-up photos
final class CanonG1010RasterEncoder {

    enum EncoderError: LocalizedError {
        case invalidPDF
        case noMatchingPages
        case invalidImage
        case cancelled
        case ioError(String)

        var errorDescription: String? {
            switch self {
            case .invalidPDF: return "Không thể mở tập tin PDF."
            case .noMatchingPages: return "Không có trang nào phù hợp với bộ lọc trang."
            case .invalidImage: return "Không thể giải mã tập tin ảnh."
            case .cancelled: return "Đã hủy lệnh in."
            case .ioError(let msg): return msg
            }
        }
    }

    private static let printerWidthPx = 4800
    private static let printerHeightPx = 6408
    private static let bandLines = 8

    private static let bayer4x4: [[Int]] = [
        [  8, 136,  40, 168],
        [200,  72, 232, 104],
        [ 56, 184,  24, 152],
        [248, 120, 216,  88]
    ]

    private static let escTData: [UInt8] = [
        0x80, 0x80, 0x01,
        0x01, 0x00, 0x02,
        0x02, 0x00, 0x03,
        0x02, 0x00, 0x03,
        0x01, 0x00, 0x02,
        0x00, 0x00, 0x00,
        0x00, 0x00, 0x00,
        0x00, 0x00, 0x00
    ]

    private static let escPLowerData: [UInt8] = [
        0x02, 0x82, 0x00, 0x00, 0x01, 0xE0, 0x00, 0x07,
        0x00, 0x00, 0x00, 0x00, 0x02, 0x58, 0x00, 0x00,
        0x00, 0x97, 0x00, 0x00, 0x00, 0x46, 0x00, 0x00,
        0x12, 0xC0, 0x00, 0x00, 0x19, 0x0C, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x13, 0xEC, 0x00, 0x00, 0x19, 0xC8
    ]

    private static let escPUpperData: [UInt8] = [
        0x00, 0x0D, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0xFF
    ]

    static func pdfPageCount(url: URL) -> Int {
        guard let doc = PDFDocument(url: url) else { return 0 }
        return doc.pageCount
    }

    static func renderPDFPreview(url: URL, pageIndex: Int = 0, maxSize: CGSize = CGSize(width: 480, height: 640)) -> UIImage? {
        guard let doc = PDFDocument(url: url),
              pageIndex >= 0, pageIndex < doc.pageCount,
              let page = doc.page(at: pageIndex) else { return nil }
        return page.thumbnail(of: maxSize, for: .mediaBox)
    }

    static func encodePDF(
        pdfURL: URL,
        outPrnURL: URL,
        colorMode: Bool,
        options: PrintOptions,
        jobName: String,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard let doc = PDFDocument(url: pdfURL), doc.pageCount > 0 else {
            throw EncoderError.invalidPDF
        }
        let totalPages = doc.pageCount
        let startIdx = max(0, options.fromPage - 1)
        let endIdx = min(totalPages - 1, options.toPage - 1)
        let safeStart = startIdx <= endIdx ? startIdx : 0
        let safeEnd = startIdx <= endIdx ? endIdx : (totalPages - 1)

        var pageIndices: [Int] = []
        for idx in safeStart...safeEnd {
            let pageNum = idx + 1
            if options.pageFilter == .odd && pageNum % 2 == 0 { continue }
            if options.pageFilter == .even && pageNum % 2 != 0 { continue }
            pageIndices.append(idx)
        }
        if pageIndices.isEmpty { throw EncoderError.noMatchingPages }
        if options.reverseOrder { pageIndices.reverse() }

        let copies = max(1, options.copies)
        let totalWork = pageIndices.count * copies
        let renderScale = options.fastLowMemMode ? 4 : 2
        let renderW = printerWidthPx / renderScale
        let renderH = printerHeightPx / renderScale

        guard let outStream = OutputStream(url: outPrnURL, append: false) else {
            throw EncoderError.ioError("Không tạo được file đệm .prn")
        }
        outStream.open()
        defer { outStream.close() }

        // Single reusable RGBA pixel buffer across all pages
        var rgbaBuffer = [UInt8](repeating: 255, count: renderW * renderH * 4)
        let colorSpace = CGColorSpaceCreateDeviceRGB()

        try writeJobHeader(to: outStream, jobName: jobName)

        var isFirstPage = true
        var doneWork = 0

        for c in 0..<copies {
            for pageIndex in pageIndices {
                if isCancelled() { throw EncoderError.cancelled }
                let pct = (doneWork * 100) / max(1, totalWork)
                let copyText = copies > 1 ? " (Bản \(c + 1)/\(copies))" : ""
                onProgress(pct, "Đang xử lý trang \(pageIndex + 1)/\(totalPages)\(copyText)...")

                guard let page = doc.page(at: pageIndex) else { continue }
                let mediaBox = page.bounds(for: .mediaBox)
                let srcW = mediaBox.width
                let srcH = mediaBox.height

                let shouldRotate: Bool
                switch options.orientation {
                case .landscape: shouldRotate = true
                case .portrait: shouldRotate = false
                case .auto: shouldRotate = srcW > srcH
                }

                // Clear to white
                rgbaBuffer.withUnsafeMutableBytes { ptr in
                    memset(ptr.baseAddress!, 255, renderW * renderH * 4)
                }

                rgbaBuffer.withUnsafeMutableBytes { rawPtr in
                    guard let ctx = CGContext(
                        data: rawPtr.baseAddress,
                        width: renderW,
                        height: renderH,
                        bitsPerComponent: 8,
                        bytesPerRow: renderW * 4,
                        space: colorSpace,
                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                    ) else { return }

                    ctx.setFillColor(UIColor.white.cgColor)
                    ctx.fill(CGRect(x: 0, y: 0, width: renderW, height: renderH))

                    let margin: CGFloat = options.scaleMode == .bindingWide ? CGFloat(renderW / 18) : (options.scaleMode == .fitMargin ? CGFloat(renderW / 80) : 0)
                    let availW = CGFloat(renderW) - margin * 2
                    let availH = CGFloat(renderH) - margin * 2
                    let borderlessFill = (options.scaleMode == .fitPaper)
                    let stretchFull = (options.scaleMode == .cropFill)

                    ctx.saveGState()
                    ctx.clip(to: CGRect(x: margin, y: margin, width: availW, height: availH))
                    if shouldRotate {
                        if stretchFull {
                            ctx.translateBy(x: margin + availW, y: margin)
                            ctx.rotate(by: .pi / 2)
                            ctx.scaleBy(x: availH / srcW, y: availW / srcH)
                            ctx.translateBy(x: -mediaBox.minX, y: -mediaBox.minY)
                        } else {
                            let scale = borderlessFill ? max(availW / srcH, availH / srcW) : min(availW / srcH, availH / srcW)
                            let dstW = srcH * scale
                            let dstH = srcW * scale
                            let dx = margin + (availW - dstW) / 2
                            let dy = margin + (availH - dstH) / 2
                            ctx.translateBy(x: dx + dstW, y: dy)
                            ctx.rotate(by: .pi / 2)
                            ctx.scaleBy(x: scale, y: scale)
                            ctx.translateBy(x: -mediaBox.minX, y: -mediaBox.minY)
                        }
                    } else if stretchFull {
                        ctx.translateBy(x: margin, y: margin)
                        ctx.scaleBy(x: availW / srcW, y: availH / srcH)
                        ctx.translateBy(x: -mediaBox.minX, y: -mediaBox.minY)
                    } else {
                        let scale = borderlessFill ? max(availW / srcW, availH / srcH) : min(availW / srcW, availH / srcH)
                        let dstW = srcW * scale
                        let dstH = srcH * scale
                        let dx = margin + (availW - dstW) / 2
                        let dy = margin + (availH - dstH) / 2
                        ctx.translateBy(x: dx, y: dy)
                        ctx.scaleBy(x: scale, y: scale)
                        ctx.translateBy(x: -mediaBox.minX, y: -mediaBox.minY)
                    }
                    page.draw(with: .mediaBox, to: ctx)
                    ctx.restoreGState()
                }

                try encodeRGBABuffer(
                    to: outStream,
                    rgba: rgbaBuffer,
                    width: renderW,
                    height: renderH,
                    renderScale: renderScale,
                    colorMode: colorMode,
                    firstPage: isFirstPage,
                    options: options,
                    isCancelled: isCancelled
                )
                isFirstPage = false
                doneWork += 1
            }
        }

        try writeJobFooter(to: outStream)
        onProgress(100, "Sẵn sàng gửi máy in (\(totalWork) trang)")
    }

    static func encodeImages(
        images: [UIImage],
        outPrnURL: URL,
        colorMode: Bool,
        options: PrintOptions,
        jobName: String,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard !images.isEmpty else { throw EncoderError.invalidImage }
        let perPage = (options.photosPerPage == 2 || options.photosPerPage == 4) ? options.photosPerPage : 1
        let totalPages = (images.count + perPage - 1) / perPage
        let copies = max(1, options.copies)
        let totalWork = totalPages * copies

        let renderScale = options.fastLowMemMode ? 4 : 2
        let renderW = printerWidthPx / renderScale
        let renderH = printerHeightPx / renderScale

        guard let outStream = OutputStream(url: outPrnURL, append: false) else {
            throw EncoderError.ioError("Không tạo được file đệm .prn")
        }
        outStream.open()
        defer { outStream.close() }

        var rgbaBuffer = [UInt8](repeating: 255, count: renderW * renderH * 4)
        let colorSpace = CGColorSpaceCreateDeviceRGB()

        try writeJobHeader(to: outStream, jobName: jobName)
        var isFirstPage = true
        var doneWork = 0

        for c in 0..<copies {
            for p in 0..<totalPages {
                if isCancelled() { throw EncoderError.cancelled }
                let pct = (doneWork * 100) / max(1, totalWork)
                onProgress(pct, "Đang mã hóa trang ảnh \(p + 1)/\(totalPages)...")

                rgbaBuffer.withUnsafeMutableBytes { ptr in
                    memset(ptr.baseAddress!, 255, renderW * renderH * 4)
                }

                rgbaBuffer.withUnsafeMutableBytes { rawPtr in
                    guard let ctx = CGContext(
                        data: rawPtr.baseAddress,
                        width: renderW,
                        height: renderH,
                        bitsPerComponent: 8,
                        bytesPerRow: renderW * 4,
                        space: colorSpace,
                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                    ) else { return }

                    // Flip to UIKit top-left coordinates for UIImage drawing
                    ctx.translateBy(x: 0, y: CGFloat(renderH))
                    ctx.scaleBy(x: 1, y: -1)
                    UIGraphicsPushContext(ctx)
                    UIColor.white.setFill()
                    UIRectFill(CGRect(x: 0, y: 0, width: renderW, height: renderH))

                    let margin: CGFloat = options.scaleMode == .bindingWide ? CGFloat(renderW / 18) : (options.scaleMode == .fitMargin ? CGFloat(renderW / 80) : 0)
                    let availW = CGFloat(renderW) - margin * 2
                    let availH = CGFloat(renderH) - margin * 2
                    let borderlessFill = (options.scaleMode == .fitPaper)
                    let stretchFull = (options.scaleMode == .cropFill)
                    let startImg = p * perPage
                    let endImg = min(images.count, startImg + perPage)

                    for k in 0..<(endImg - startImg) {
                        var img = images[startImg + k]
                        let cell: CGRect
                        let gap = max(CGFloat(renderW / 60), margin)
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

                        let rotate = (perPage == 1) && (
                            options.orientation == .landscape ||
                            (options.orientation == .auto && img.size.width > img.size.height)
                        )
                        if rotate, let rotated = img.rotated90Degrees() {
                            img = rotated
                        }

                        let drawRect: CGRect
                        if stretchFull {
                            drawRect = cell
                        } else {
                            let scale = borderlessFill
                                ? max(cell.width / img.size.width, cell.height / img.size.height)
                                : min(cell.width / img.size.width, cell.height / img.size.height)
                            let dw = img.size.width * scale
                            let dh = img.size.height * scale
                            drawRect = CGRect(
                                x: cell.minX + (cell.width - dw) / 2,
                                y: cell.minY + (cell.height - dh) / 2,
                                width: dw,
                                height: dh
                            )
                        }
                        ctx.saveGState()
                        ctx.clip(to: cell)
                        img.draw(in: drawRect)
                        ctx.restoreGState()
                        if options.nupBorder && perPage > 1 {
                            ctx.saveGState()
                            ctx.setStrokeColor(UIColor.darkGray.cgColor)
                            ctx.setLineWidth(max(2, CGFloat(renderW) / 600))
                            ctx.stroke(cell)
                            ctx.restoreGState()
                        }
                    }
                    UIGraphicsPopContext()
                }

                try encodeRGBABuffer(
                    to: outStream,
                    rgba: rgbaBuffer,
                    width: renderW,
                    height: renderH,
                    renderScale: renderScale,
                    colorMode: colorMode,
                    firstPage: isFirstPage,
                    options: options,
                    isCancelled: isCancelled
                )
                isFirstPage = false
                doneWork += 1
            }
        }

        try writeJobFooter(to: outStream)
        onProgress(100, "Sẵn sàng gửi máy in (\(totalWork) trang ảnh)")
    }

    static func createTestPageImage(profile: PrinterProfile) -> UIImage {
        let size = CGSize(width: 2400, height: 3204)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))

            UIColor.black.setStroke()
            let border = UIBezierPath(rect: CGRect(x: 80, y: 80, width: 2240, height: 1200))
            border.lineWidth = 6
            border.stroke()

            let titleAttrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.boldSystemFont(ofSize: 82),
                .foregroundColor: UIColor.black
            ]
            "PrinterOne iOS - Canon G1010 Test".draw(at: CGPoint(x: 140, y: 150), withAttributes: titleAttrs)

            let bodyAttrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 52),
                .foregroundColor: UIColor.black
            ]
            let df = DateFormatter()
            df.dateFormat = "yyyy-MM-dd HH:mm:ss"
            let lines = [
                "Router IP  : \(profile.ip)",
                "Protocol   : \(profile.protocol.rawValue) (Port \(profile.port))",
                "LPR Queue  : \(profile.queueName)",
                "Print Mode : \(profile.colorMode.displayName)",
                "Timestamp  : \(df.string(from: Date()))",
                "Status     : iOS Native Raster + Background Spooler Ready!"
            ]
            for (i, line) in lines.enumerated() {
                line.draw(at: CGPoint(x: 140, y: 300 + i * 86), withAttributes: bodyAttrs)
            }

            let colors: [UIColor] = [.cyan, .magenta, .yellow, .black]
            for (i, col) in colors.enumerated() {
                col.setFill()
                ctx.fill(CGRect(x: 140 + i * 540, y: 980, width: 500, height: 160))
            }

            // 8-step Grayscale Calibration Ramp
            let grays: [CGFloat] = [0, 36, 72, 108, 144, 180, 216, 240]
            for (i, g) in grays.enumerated() {
                UIColor(white: g / 255.0, alpha: 1.0).setFill()
                let rect = CGRect(x: 140 + i * 268, y: 1180, width: 260, height: 110)
                ctx.fill(rect)
                UIColor.black.setStroke()
                UIBezierPath(rect: rect).stroke()
            }

            // Font clarity test (7pt .. 18pt)
            let pts: [CGFloat] = [7, 9, 11, 14, 18]
            var fy: CGFloat = 1360
            for pt in pts {
                let fSize = pt * (300.0 / 72.0)
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: UIFont.systemFont(ofSize: fSize),
                    .foregroundColor: UIColor.black
                ]
                "\(Int(pt))pt: PrinterOne Calibration — Kiểm tra độ sắc nét tiếng Việt 0123456789".draw(at: CGPoint(x: 140, y: fy), withAttributes: attrs)
                fy += fSize * 1.45 + 12
            }
        }
    }

    static func createTextDocumentImage(title: String, body: String) -> UIImage {
        let size = CGSize(width: 2400, height: 3204)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            let margin: CGFloat = 160
            var curY = margin
            let contentW = size.width - margin * 2

            let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedTitle.isEmpty {
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: UIFont.boldSystemFont(ofSize: 76),
                    .foregroundColor: UIColor.black
                ]
                trimmedTitle.draw(in: CGRect(x: margin, y: curY, width: contentW, height: 110), withAttributes: attrs)
                curY += 120
                UIColor.darkGray.setFill()
                ctx.fill(CGRect(x: margin, y: curY, width: contentW, height: 4))
                curY += 50
            }

            let bodyAttrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 52),
                .foregroundColor: UIColor.black
            ]
            body.draw(in: CGRect(x: margin, y: curY, width: contentW, height: size.height - curY - margin), withAttributes: bodyAttrs)
        }
    }

    // MARK: - Core Canon G1010 Raster Band Encoder

    private static func encodeRGBABuffer(
        to out: OutputStream,
        rgba: [UInt8],
        width srcW: Int,
        height srcH: Int,
        renderScale: Int,
        colorMode: Bool,
        firstPage: Bool,
        options: PrintOptions,
        isCancelled: () -> Bool
    ) throws {
        if !firstPage {
            try writeBytes(out, [0x1B, 0x5B, 0x4B, 0x02, 0x00, 0x00, 0x0F])
        }
        try writePageSetup(to: out, colorMode: colorMode)
        if colorMode {
            try writeEscParen(out, cmd: "L", data: [0x43, 0x4D, 0x59, 0x4B]) // CMYK
        } else {
            try writeEscParen(out, cmd: "L", data: [0x4B]) // K
        }

        let useFloyd = options.ditherMode == .floydSteinberg
        let brightnessOffset = (options.brightness * 255) / 100
        let toneLut = PrintOptions.buildToneLut(darkness: options.darkness, contrast: options.contrast)
        let bytes1bpp = printerWidthPx / 8
        let bytes2bpp = printerWidthPx / 4

        var bandK = [[UInt8]](repeating: [UInt8](repeating: 0, count: bytes1bpp), count: bandLines)
        var bandC = colorMode ? [[UInt8]](repeating: [UInt8](repeating: 0, count: bytes2bpp), count: bandLines) : []
        var bandM = colorMode ? [[UInt8]](repeating: [UInt8](repeating: 0, count: bytes2bpp), count: bandLines) : []
        var bandY = colorMode ? [[UInt8]](repeating: [UInt8](repeating: 0, count: bytes1bpp), count: bandLines) : []

        var errK = useFloyd ? [Int](repeating: 0, count: srcW + 2) : []
        var nextErrK = useFloyd ? [Int](repeating: 0, count: srcW + 2) : []
        var errC = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []
        var nextErrC = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []
        var errM = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []
        var nextErrM = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []
        var errY = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []
        var nextErrY = (useFloyd && colorMode) ? [Int](repeating: 0, count: srcW + 2) : []

        var pendingSkipLines = 0
        let srcBandRows = bandLines / renderScale
        let scale4 = renderScale == 4
        var compressedBuf = [UInt8]()
        compressedBuf.reserveCapacity(8192)

        for srcY in stride(from: 0, to: srcH, by: srcBandRows) {
            if (srcY & 31) == 0 && isCancelled() { throw EncoderError.cancelled }
            var bandHasData = false

            for r in 0..<bandLines {
                bandK[r].withUnsafeMutableBytes { memset($0.baseAddress!, 0, bytes1bpp) }
                if colorMode {
                    bandC[r].withUnsafeMutableBytes { memset($0.baseAddress!, 0, bytes2bpp) }
                    bandM[r].withUnsafeMutableBytes { memset($0.baseAddress!, 0, bytes2bpp) }
                    bandY[r].withUnsafeMutableBytes { memset($0.baseAddress!, 0, bytes1bpp) }
                }
            }

            for r in 0..<srcBandRows {
                let y = srcY + r
                if y >= srcH { continue }
                let outRowStart = r * renderScale
                let bayerRow = bayer4x4[y & 3]
                let rowOffset = y * srcW * 4

                if useFloyd {
                    nextErrK.withUnsafeMutableBytes { memset($0.baseAddress!, 0, (srcW + 2) * MemoryLayout<Int>.stride) }
                    if colorMode {
                        nextErrC.withUnsafeMutableBytes { memset($0.baseAddress!, 0, (srcW + 2) * MemoryLayout<Int>.stride) }
                        nextErrM.withUnsafeMutableBytes { memset($0.baseAddress!, 0, (srcW + 2) * MemoryLayout<Int>.stride) }
                        nextErrY.withUnsafeMutableBytes { memset($0.baseAddress!, 0, (srcW + 2) * MemoryLayout<Int>.stride) }
                    }
                }

                if !colorMode {
                    for x in 0..<srcW {
                        let p = rowOffset + x * 4
                        var rVal = Int(rgba[p])
                        var gVal = Int(rgba[p + 1])
                        var bVal = Int(rgba[p + 2])
                        if let lut = toneLut {
                            rVal = lut[rVal]; gVal = lut[gVal]; bVal = lut[bVal]
                        }
                        let exIdx = x + 1
                        let ek = useFloyd ? errK[exIdx] : 0
                        if rVal == 255 && gVal == 255 && bVal == 255 && ek == 0 && brightnessOffset >= 0 { continue }

                        var darkness = 255 - ((77 * rVal + 150 * gVal + 29 * bVal) >> 8) - brightnessOffset
                        if darkness < 0 { darkness = 0 } else if darkness > 255 { darkness = 255 }

                        let dot: Bool
                        if useFloyd {
                            let val = darkness + (ek >> 4)
                            let err: Int
                            if val >= 128 { dot = true; err = val - 255 } else { dot = false; err = val }
                            if err != 0 {
                                errK[exIdx + 1] += err * 7
                                nextErrK[exIdx - 1] += err * 3
                                nextErrK[exIdx] += err * 5
                                nextErrK[exIdx + 1] += err
                            }
                        } else if options.ditherMode == .orderedBayer {
                            dot = darkness > bayerRow[x & 3]
                        } else {
                            dot = darkness >= 128
                        }

                        if dot {
                            bandHasData = true
                            write1bppDot(&bandK, outRowStart: outRowStart, renderScale: renderScale, scale4: scale4, x: x)
                        }
                    }
                } else {
                    for x in 0..<srcW {
                        let p = rowOffset + x * 4
                        let rawR = Int(rgba[p])
                        let rawG = Int(rgba[p + 1])
                        let rawB = Int(rgba[p + 2])
                        let exIdx = x + 1
                        if rawR == 255 && rawG == 255 && rawB == 255 && brightnessOffset >= 0
                            && (!useFloyd || (errK[exIdx] == 0 && errC[exIdx] == 0 && errM[exIdx] == 0 && errY[exIdx] == 0)) {
                            continue
                        }
                        let rVal = max(0, min(255, rawR + brightnessOffset))
                        let gVal = max(0, min(255, rawG + brightnessOffset))
                        let bVal = max(0, min(255, rawB + brightnessOffset))

                        var cVal = 255 - rVal
                        var mVal = 255 - gVal
                        var yVal = 255 - bVal
                        let kVal = min(cVal, min(mVal, yVal))
                        if kVal >= 254 {
                            cVal = 0; mVal = 0; yVal = 0
                        } else if kVal > 0 {
                            let denom = 255 - kVal
                            cVal = ((cVal - kVal) * 255) / denom
                            mVal = ((mVal - kVal) * 255) / denom
                            yVal = ((yVal - kVal) * 255) / denom
                        }
                        let thresh = options.ditherMode == .orderedBayer ? bayerRow[x & 3] : 128

                        // K (1-bit)
                        let dotK: Bool
                        if useFloyd {
                            let vk = kVal + (errK[exIdx] >> 4)
                            let ek = vk >= 128 ? (vk - 255) : vk
                            dotK = vk >= 128
                            if ek != 0 {
                                errK[exIdx + 1] += ek * 7
                                nextErrK[exIdx - 1] += ek * 3
                                nextErrK[exIdx] += ek * 5
                                nextErrK[exIdx + 1] += ek
                            }
                        } else {
                            dotK = options.ditherMode == .orderedBayer ? (kVal > thresh) : (kVal >= 128)
                        }
                        if dotK {
                            bandHasData = true
                            write1bppDot(&bandK, outRowStart: outRowStart, renderScale: renderScale, scale4: scale4, x: x)
                        }

                        // C (2-bit)
                        let dc: Int
                        if useFloyd {
                            let vc = cVal + (errC[exIdx] >> 4)
                            dc = vc >= 170 ? 2 : (vc >= 85 ? 1 : 0)
                            let ec = vc - (dc == 2 ? 255 : (dc == 1 ? 128 : 0))
                            if ec != 0 {
                                errC[exIdx + 1] += ec * 7
                                nextErrC[exIdx - 1] += ec * 3
                                nextErrC[exIdx] += ec * 5
                                nextErrC[exIdx + 1] += ec
                            }
                        } else if options.ditherMode == .orderedBayer {
                            dc = cVal > ((thresh >> 1) + 128) ? 2 : (cVal > (thresh >> 1) ? 1 : 0)
                        } else {
                            dc = cVal >= 170 ? 2 : (cVal >= 85 ? 1 : 0)
                        }
                        if dc > 0 {
                            bandHasData = true
                            write2bppDot(&bandC, outRowStart: outRowStart, renderScale: renderScale, scale4: scale4, x: x, level: dc)
                        }

                        // M (2-bit)
                        let dm: Int
                        if useFloyd {
                            let vm = mVal + (errM[exIdx] >> 4)
                            dm = vm >= 170 ? 2 : (vm >= 85 ? 1 : 0)
                            let em = vm - (dm == 2 ? 255 : (dm == 1 ? 128 : 0))
                            if em != 0 {
                                errM[exIdx + 1] += em * 7
                                nextErrM[exIdx - 1] += em * 3
                                nextErrM[exIdx] += em * 5
                                nextErrM[exIdx + 1] += em
                            }
                        } else if options.ditherMode == .orderedBayer {
                            dm = mVal > ((thresh >> 1) + 128) ? 2 : (mVal > (thresh >> 1) ? 1 : 0)
                        } else {
                            dm = mVal >= 170 ? 2 : (mVal >= 85 ? 1 : 0)
                        }
                        if dm > 0 {
                            bandHasData = true
                            write2bppDot(&bandM, outRowStart: outRowStart, renderScale: renderScale, scale4: scale4, x: x, level: dm)
                        }

                        // Y (1-bit)
                        let dotY: Bool
                        if useFloyd {
                            let vy = yVal + (errY[exIdx] >> 4)
                            let ey = vy >= 128 ? (vy - 255) : vy
                            dotY = vy >= 128
                            if ey != 0 {
                                errY[exIdx + 1] += ey * 7
                                nextErrY[exIdx - 1] += ey * 3
                                nextErrY[exIdx] += ey * 5
                                nextErrY[exIdx + 1] += ey
                            }
                        } else {
                            dotY = options.ditherMode == .orderedBayer ? (yVal > thresh) : (yVal >= 128)
                        }
                        if dotY {
                            bandHasData = true
                            write1bppDot(&bandY, outRowStart: outRowStart, renderScale: renderScale, scale4: scale4, x: x)
                        }
                    }
                }

                if useFloyd {
                    swap(&errK, &nextErrK)
                    if colorMode {
                        swap(&errC, &nextErrC)
                        swap(&errM, &nextErrM)
                        swap(&errY, &nextErrY)
                    }
                }
            }

            if !bandHasData {
                pendingSkipLines += bandLines
            } else {
                if pendingSkipLines > 0 {
                    try writeVerticalSkip(out, lines: pendingSkipLines)
                    pendingSkipLines = 0
                }
                if colorMode {
                    try writeCompressedBand(out, bandLines: bandC, buf: &compressedBuf)
                    try writeCompressedBand(out, bandLines: bandM, buf: &compressedBuf)
                    try writeCompressedBand(out, bandLines: bandY, buf: &compressedBuf)
                    try writeCompressedBand(out, bandLines: bandK, buf: &compressedBuf)
                } else {
                    try writeCompressedBand(out, bandLines: bandK, buf: &compressedBuf)
                }
            }
        }

        try writeBytes(out, [0x0C]) // Form Feed
    }

    private static func write1bppDot(_ band: inout [[UInt8]], outRowStart: Int, renderScale: Int, scale4: Bool, x: Int) {
        if !scale4 {
            let px0 = x << 1
            let byteIdx = px0 >> 3
            let mask = UInt8(0x03 << (6 - (px0 & 6)))
            band[outRowStart][byteIdx] |= mask
            band[outRowStart + 1][byteIdx] |= mask
        } else {
            let px0 = x << 2
            let byteIdx = px0 >> 3
            let mask: UInt8 = (px0 & 4) == 0 ? 0xF0 : 0x0F
            for k in 0..<renderScale {
                band[outRowStart + k][byteIdx] |= mask
            }
        }
    }

    private static func write2bppDot(_ band: inout [[UInt8]], outRowStart: Int, renderScale: Int, scale4: Bool, x: Int, level: Int) {
        if !scale4 {
            let px0 = x << 1
            let bi = px0 >> 2
            let pair = (level << 2) | level
            let mask = UInt8((px0 & 2) == 0 ? (pair << 4) : pair)
            band[outRowStart][bi] |= mask
            band[outRowStart + 1][bi] |= mask
        } else {
            let px0 = x << 2
            let bi = px0 >> 2
            let mask = UInt8((level << 6) | (level << 4) | (level << 2) | level)
            for k in 0..<renderScale {
                band[outRowStart + k][bi] |= mask
            }
        }
    }

    private static func writeJobHeader(to out: OutputStream, jobName: String) throws {
        let safeName = jobName.replacingOccurrences(of: "]]>", with: "")
        let df = DateFormatter()
        df.dateFormat = "yyyyMMddHHmmss"
        df.locale = Locale(identifier: "en_US_POSIX")
        let ts = df.string(from: Date())

        let xml = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
            + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\" "
            + "xmlns:vcn=\"http://www.canon.com/ns/cmd/2008/07/canon/\">"
            + "<ivec:contents><ivec:operation>StartJob</ivec:operation>"
            + "<ivec:param_set servicetype=\"print\">"
            + "<ivec:jobID>00000001</ivec:jobID><ivec:bidi>0</ivec:bidi>"
            + "<ivec:jobname><![CDATA[\(safeName.isEmpty ? "document" : safeName)]]></ivec:jobname>"
            + "<ivec:username><![CDATA[PrinterOne]]></ivec:username>"
            + "<ivec:computername><![CDATA[IOS]]></ivec:computername>"
            + "<vcn:host_environment>windows</vcn:host_environment>"
            + "</ivec:param_set></ivec:contents></cmd>"
            + "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
            + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\">"
            + "<ivec:contents><ivec:operation>SetJobConfiguration</ivec:operation>"
            + "<ivec:param_set servicetype=\"print\">"
            + "<ivec:jobID>00000001</ivec:jobID><ivec:datetime>\(ts)</ivec:datetime>"
            + "</ivec:param_set></ivec:contents></cmd>"
            + "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
            + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\" "
            + "xmlns:vcn=\"http://www.canon.com/ns/cmd/2008/07/canon/\">"
            + "<ivec:contents><ivec:operation>VendorCmd</ivec:operation>"
            + "<ivec:param_set servicetype=\"print\">"
            + "<vcn:ijoperation>ModeShift</vcn:ijoperation><vcn:ijmode>1</vcn:ijmode>"
            + "<ivec:jobID>00000001</ivec:jobID>"
            + "</ivec:param_set></ivec:contents></cmd>"

        try writeBytes(out, Array(xml.utf8))
        try writeBytes(out, [0x1B, 0x5B, 0x4B, 0x02, 0x00, 0x00, 0x0F])
    }

    private static func writePageSetup(to out: OutputStream, colorMode: Bool) throws {
        try writeEscParen(out, cmd: "T", data: [0x03, 0x04, 0x04])
        try writeEscParen(out, cmd: "b", data: [0x01])
        try writeEscParen(out, cmd: "c", data: [colorMode ? 0x30 : 0x31, 0x00, 0x02])
        try writeEscParen(out, cmd: "d", data: [0x02, 0x58, 0x02, 0x58])
        try writeEscParen(out, cmd: "t", data: escTData)
        try writeEscParen(out, cmd: "p", data: escPLowerData)
        try writeEscParen(out, cmd: "P", data: escPUpperData)
        try writeEscParen(out, cmd: "l", data: [0x34, 0x00, 0x00])
        try writeEscParen(out, cmd: "v", data: [0x00])
        try writeEscParen(out, cmd: "w", data: [0x00])
        try writeEscParen(out, cmd: "C", data: [colorMode ? 0x00 : 0x01])
        try writeEscParen(out, cmd: "q", data: [0x01])
        try writeEscParen(out, cmd: "y", data: [0x00, 0x00, 0x00, 0x01])
        try writeEscParen(out, cmd: "b", data: [0x01])
        try writeEscParen(out, cmd: "I", data: [0x01])
        try writeEscParen(out, cmd: "J", data: [UInt8(bandLines)])
    }

    private static func writeJobFooter(to out: OutputStream) throws {
        try writeEscParen(out, cmd: "b", data: [0x00])
        try writeBytes(out, [0x1B, 0x40])
        let endXml = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
            + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\">"
            + "<ivec:contents><ivec:operation>EndJob</ivec:operation>"
            + "<ivec:param_set servicetype=\"print\">"
            + "<ivec:jobID>00000001</ivec:jobID>"
            + "</ivec:param_set></ivec:contents></cmd>"
        try writeBytes(out, Array(endXml.utf8))
    }

    private static func writeEscParen(_ out: OutputStream, cmd: Character, data: [UInt8]) throws {
        let len = data.count
        let header: [UInt8] = [0x1B, 0x28, cmd.asciiValue ?? 0x46, UInt8(len & 0xFF), UInt8((len >> 8) & 0xFF)]
        try writeBytes(out, header)
        if len > 0 { try writeBytes(out, data) }
    }

    private static func writeVerticalSkip(_ out: OutputStream, lines: Int) throws {
        var rem = lines
        while rem > 0 {
            let chunk = min(rem, 65535)
            try writeEscParen(out, cmd: "e", data: [UInt8((chunk >> 8) & 0xFF), UInt8(chunk & 0xFF)])
            rem -= chunk
        }
    }

    private static func writeCompressedBand(_ out: OutputStream, bandLines: [[UInt8]], buf: inout [UInt8]) throws {
        buf.removeAll(keepingCapacity: true)
        for line in bandLines {
            var effectiveLen = line.count
            while effectiveLen > 0 && line[effectiveLen - 1] == 0 { effectiveLen -= 1 }
            if effectiveLen > 0 {
                packBitsCompress(line, len: effectiveLen, out: &buf)
            }
            buf.append(0x80)
        }
        try writeEscParen(out, cmd: "F", data: buf)
    }

    private static func packBitsCompress(_ src: [UInt8], len: Int, out: inout [UInt8]) {
        var i = 0
        while i < len {
            var runLen = 1
            let b = src[i]
            while i + runLen < len && runLen < 128 && src[i + runLen] == b { runLen += 1 }
            if runLen >= 3 {
                out.append(UInt8(257 - runLen))
                out.append(b)
                i += runLen
            } else {
                let litStart = i
                var litLen = 0
                while i < len && litLen < 128 {
                    if i + 2 < len && src[i] == src[i + 1] && src[i] == src[i + 2] { break }
                    i += 1
                    litLen += 1
                }
                out.append(UInt8(litLen - 1))
                out.append(contentsOf: src[litStart..<(litStart + litLen)])
            }
        }
    }

    private static func writeBytes(_ out: OutputStream, _ bytes: [UInt8]) throws {
        var offset = 0
        let total = bytes.count
        try bytes.withUnsafeBufferPointer { ptr in
            guard let base = ptr.baseAddress else { return }
            while offset < total {
                let written = out.write(base.advanced(by: offset), maxLength: total - offset)
                if written <= 0 {
                    throw EncoderError.ioError("Lỗi ghi dữ liệu đệm .prn")
                }
                offset += written
            }
        }
    }
}

private extension UIImage {
    func rotated90Degrees() -> UIImage? {
        let newSize = CGSize(width: size.height, height: size.width)
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { ctx in
            ctx.cgContext.translateBy(x: newSize.width / 2, y: newSize.height / 2)
            ctx.cgContext.rotate(by: .pi / 2)
            draw(in: CGRect(x: -size.width / 2, y: -size.height / 2, width: size.width, height: size.height))
        }
    }
}
