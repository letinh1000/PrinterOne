import Foundation
import UIKit
import PDFKit

/// TSPL / TSPL2 Shipping Label Printer encoder (203 DPI, 100 x 150 mm = 800 x 1200 dots).
/// Compatible with Xprinter XP-420B/470B/490B/350B/365B, Gprinter, HPRT N41/D45, TSC via TCP port 9100.
final class ThermalTsplEncoder {

    static let labelWMM = 100
    static let labelHMM = 150
    static let labelWPx = 800
    static let labelHPx = 1200

    static func encodeImages(
        images: [UIImage],
        outURL: URL,
        options: PrintOptions,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        var out = Data()
        let copies = max(1, options.copies)
        for (idx, img) in images.enumerated() {
            if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
            onProgress(20 + (idx * 70) / max(1, images.count), "Đang mã hóa tem vận đơn TSPL (100×150mm)...")
            appendTsplLabel(to: &out, image: img, copies: copies, options: options)
        }
        try out.write(to: outURL, options: .atomic)
        onProgress(100, "Sẵn sàng gửi máy in tem TSPL!")
    }

    static func encodePDF(
        pdfURL: URL,
        outURL: URL,
        options: PrintOptions,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard let doc = PDFDocument(url: pdfURL), doc.pageCount > 0 else {
            throw CanonG1010RasterEncoder.EncoderError.invalidPDF
        }
        var imgs: [UIImage] = []
        let start = max(0, options.fromPage - 1)
        let end = min(doc.pageCount - 1, options.toPage - 1)
        let s = start <= end ? start : 0
        let e = start <= end ? end : (doc.pageCount - 1)
        let size = CGSize(width: labelWPx, height: labelHPx)
        for i in s...e {
            if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
            if let page = doc.page(at: i) {
                let rect = page.bounds(for: .mediaBox)
                let scale = min(size.width / max(1, rect.width), size.height / max(1, rect.height))
                let renderer = UIGraphicsImageRenderer(size: size)
                let img = renderer.image { ctx in
                    UIColor.white.setFill()
                    ctx.fill(CGRect(origin: .zero, size: size))
                    ctx.cgContext.translateBy(x: (size.width - rect.width * scale) / 2, y: size.height - (size.height - rect.height * scale) / 2)
                    ctx.cgContext.scaleBy(x: scale, y: -scale)
                    page.draw(with: .mediaBox, to: ctx.cgContext)
                }
                imgs.append(img)
            }
        }
        try encodeImages(images: imgs, outURL: outURL, options: options, isCancelled: isCancelled, onProgress: onProgress)
    }

    private static func appendTsplLabel(to out: inout Data, image: UIImage, copies: Int, options: PrintOptions) {
        let bytesPerRow = labelWPx / 8
        let header = "SIZE \(labelWMM) mm,\(labelHMM) mm\r\nGAP 2 mm,0 mm\r\nDIRECTION 1\r\nCLS\r\nBITMAP 0,0,\(bytesPerRow),\(labelHPx),0,"
        out.append(Data(header.utf8))

        var rgba = [UInt8](repeating: 255, count: labelWPx * labelHPx * 4)
        let cs = CGColorSpaceCreateDeviceRGB()
        rgba.withUnsafeMutableBytes { ptr in
            guard let ctx = CGContext(
                data: ptr.baseAddress, width: labelWPx, height: labelHPx, bitsPerComponent: 8,
                bytesPerRow: labelWPx * 4, space: cs, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return }
            ctx.translateBy(x: 0, y: CGFloat(labelHPx))
            ctx.scaleBy(x: 1, y: -1)
            UIGraphicsPushContext(ctx)
            UIColor.white.setFill()
            UIRectFill(CGRect(x: 0, y: 0, width: labelWPx, height: labelHPx))
            image.draw(in: CGRect(x: 0, y: 0, width: labelWPx, height: labelHPx))
            UIGraphicsPopContext()
        }

        let toneLut = PrintOptions.buildToneLut(darkness: options.darkness, contrast: options.contrast)
        let brightnessOffset = (options.brightness * 255) / 100
        var err = [Int](repeating: 0, count: labelWPx + 2)
        var nextErr = [Int](repeating: 0, count: labelWPx + 2)

        for y in 0..<labelHPx {
            var rowBuf = [UInt8](repeating: 0xFF, count: bytesPerRow) // 1 = white, 0 = black in TSPL
            for i in 0..<nextErr.count { nextErr[i] = 0 }
            let rowOff = y * labelWPx * 4
            for x in 0..<labelWPx {
                let p = rowOff + x * 4
                var rv = Int(rgba[p]), gv = Int(rgba[p + 1]), bv = Int(rgba[p + 2])
                if let lut = toneLut { rv = lut[rv]; gv = lut[gv]; bv = lut[bv] }
                let lum = (77 * rv + 150 * gv + 29 * bv) >> 8
                let darkness = max(0, min(255, 255 - lum - brightnessOffset))
                let val = darkness + (err[x + 1] >> 4)
                let e: Int
                if val >= 128 {
                    rowBuf[x >> 3] &= ~UInt8(0x80 >> (x & 7))
                    e = val - 255
                } else {
                    e = val
                }
                if e != 0 {
                    err[x + 2] += e * 7
                    nextErr[x] += e * 3
                    nextErr[x + 1] += e * 5
                    nextErr[x + 2] += e
                }
            }
            swap(&err, &nextErr)
            out.append(contentsOf: rowBuf)
        }
        out.append(Data("\r\nPRINT \(max(1, copies)),1\r\n".utf8))
    }
}
