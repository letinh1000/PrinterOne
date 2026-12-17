import Foundation
import UIKit
import PDFKit

/// ESC/POS Thermal Receipt Printer encoder (80mm = 576 dots, 58mm = 384 dots) using GS v 0 raster graphics.
final class ThermalEscPosEncoder {

    static let width80mmPx = 576
    static let width58mmPx = 384

    static func encodeImages(
        images: [UIImage],
        outURL: URL,
        paperWidthPx: Int,
        options: PrintOptions,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        var out = Data()
        let copies = max(1, options.copies)
        for c in 0..<copies {
            for (idx, img) in images.enumerated() {
                if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
                onProgress(20 + ((c * images.count + idx) * 70) / max(1, copies * images.count),
                           "Đang mã hóa hóa đơn nhiệt ESC/POS...")
                out.append(contentsOf: [0x1B, 0x40]) // ESC @
                appendImageRaster(to: &out, image: img, targetW: paperWidthPx, options: options)
                out.append(contentsOf: [0x1B, 0x64, 0x04, 0x1D, 0x56, 0x42, 0x00]) // feed & cut
            }
        }
        try out.write(to: outURL, options: .atomic)
        onProgress(100, "Sẵn sàng gửi máy in nhiệt ESC/POS!")
    }

    static func encodePDF(
        pdfURL: URL,
        outURL: URL,
        paperWidthPx: Int,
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
        for i in s...e {
            if isCancelled() { throw CanonG1010RasterEncoder.EncoderError.cancelled }
            if let page = doc.page(at: i) {
                let rect = page.bounds(for: .mediaBox)
                let scale = CGFloat(paperWidthPx) / max(1, rect.width)
                let size = CGSize(width: CGFloat(paperWidthPx), height: max(1, rect.height * scale))
                let renderer = UIGraphicsImageRenderer(size: size)
                let img = renderer.image { ctx in
                    UIColor.white.setFill()
                    ctx.fill(CGRect(origin: .zero, size: size))
                    ctx.cgContext.translateBy(x: 0, y: size.height)
                    ctx.cgContext.scaleBy(x: scale, y: -scale)
                    page.draw(with: .mediaBox, to: ctx.cgContext)
                }
                imgs.append(img)
            }
        }
        try encodeImages(images: imgs, outURL: outURL, paperWidthPx: paperWidthPx, options: options,
                         isCancelled: isCancelled, onProgress: onProgress)
    }

    private static func appendImageRaster(to out: inout Data, image: UIImage, targetW: Int, options: PrintOptions) {
        let dstW = (targetW / 8) * 8
        let dstH = max(1, Int(CGFloat(dstW) * image.size.height / max(1, image.size.width)))
        var rgba = [UInt8](repeating: 255, count: dstW * dstH * 4)
        let cs = CGColorSpaceCreateDeviceRGB()
        rgba.withUnsafeMutableBytes { ptr in
            guard let ctx = CGContext(
                data: ptr.baseAddress, width: dstW, height: dstH, bitsPerComponent: 8,
                bytesPerRow: dstW * 4, space: cs, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return }
            ctx.translateBy(x: 0, y: CGFloat(dstH))
            ctx.scaleBy(x: 1, y: -1)
            UIGraphicsPushContext(ctx)
            UIColor.white.setFill()
            UIRectFill(CGRect(x: 0, y: 0, width: dstW, height: dstH))
            image.draw(in: CGRect(x: 0, y: 0, width: dstW, height: dstH))
            UIGraphicsPopContext()
        }

        let bytesPerRow = dstW / 8
        let toneLut = PrintOptions.buildToneLut(darkness: options.darkness, contrast: options.contrast)
        let brightnessOffset = (options.brightness * 255) / 100
        var err = [Int](repeating: 0, count: dstW + 2)
        var nextErr = [Int](repeating: 0, count: dstW + 2)

        let stripH = 128
        for y0 in stride(from: 0, to: dstH, by: stripH) {
            let rows = min(stripH, dstH - y0)
            out.append(contentsOf: [
                0x1D, 0x76, 0x30, 0x00,
                UInt8(bytesPerRow & 0xFF), UInt8((bytesPerRow >> 8) & 0xFF),
                UInt8(rows & 0xFF), UInt8((rows >> 8) & 0xFF)
            ])
            for r in 0..<rows {
                let y = y0 + r
                var rowBuf = [UInt8](repeating: 0, count: bytesPerRow)
                for i in 0..<nextErr.count { nextErr[i] = 0 }
                let rowOff = y * dstW * 4
                for x in 0..<dstW {
                    let p = rowOff + x * 4
                    var rv = Int(rgba[p]), gv = Int(rgba[p + 1]), bv = Int(rgba[p + 2])
                    if let lut = toneLut { rv = lut[rv]; gv = lut[gv]; bv = lut[bv] }
                    let lum = (77 * rv + 150 * gv + 29 * bv) >> 8
                    let darkness = max(0, min(255, 255 - lum - brightnessOffset))
                    let val = darkness + (err[x + 1] >> 4)
                    let e: Int
                    if val >= 128 {
                        rowBuf[x >> 3] |= UInt8(0x80 >> (x & 7))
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
        }
    }
}
