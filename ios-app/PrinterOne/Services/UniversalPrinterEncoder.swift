import Foundation
import UIKit
import PDFKit

/// Universal Swift encoder for iOS covering 11 printer protocols:
/// PCL 5/5e, PostScript Level 2 / BR-Script / KPDL, Brother Laser GDI (`brlaser`),
/// Epson ESC/P 24-pin, Zebra ZPL II, EPL2, CPCL, Godex EZPL, Brother QL Raster,
/// IEEE PWG-Raster (`RaS2`), and PCL 3/4.
final class UniversalPrinterEncoder {

    private static func canvasSpec(for mode: PrintColorMode) -> (w: Int, h: Int, dpi: Int) {
        switch mode {
        case .epsonEscp24: return (1440, 2000, 180)
        case .thermalZpl, .thermalEpl2, .thermalCpcl, .thermalEzpl: return (800, 1200, 203)
        case .thermalBrotherQl: return (720, 1180, 300)
        default: return (2360, 3360, 300)
        }
    }

    static func encodePDF(
        mode: PrintColorMode,
        pdfURL: URL,
        outURL: URL,
        options: PrintOptions,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard let doc = PDFDocument(url: pdfURL), doc.pageCount > 0 else {
            throw NSError(domain: "UniversalPrinterEncoder", code: 1, userInfo: [NSLocalizedDescriptionKey: "Không mở được PDF."])
        }
        let spec = canvasSpec(for: mode)
        let startIdx = max(0, min(doc.pageCount - 1, options.fromPage - 1))
        let endIdx = max(startIdx, min(doc.pageCount - 1, options.toPage - 1))
        var pages: [Int] = []
        for idx in startIdx...endIdx {
            let pNum = idx + 1
            if options.pageFilter == .odd && pNum % 2 == 0 { continue }
            if options.pageFilter == .even && pNum % 2 == 1 { continue }
            pages.append(idx)
        }
        if options.reverseOrder { pages.reverse() }
        if pages.isEmpty {
            throw NSError(domain: "UniversalPrinterEncoder", code: 2, userInfo: [NSLocalizedDescriptionKey: "Không có trang PDF phù hợp."])
        }

        let copies = max(1, options.copies)
        let total = pages.count * copies
        var done = 0
        var outData = Data()

        for _ in 0..<copies {
            for idx in pages {
                if isCancelled() { throw NetworkPrintClient.PrintError.cancelled }
                guard let page = doc.page(at: idx) else { continue }
                let img = renderPdfPage(page, width: spec.w, height: spec.h, scaleMode: options.scaleMode)
                let encoded = encodeSingleImage(
                    mode: mode, image: img, w: spec.w, h: spec.h, dpi: spec.dpi,
                    isFirst: done == 0, isLast: done == total - 1, options: options
                )
                outData.append(encoded)
                done += 1
                onProgress(min(98, (done * 100) / max(1, total)), "Đang mã hóa \(mode.displayName) (\(done)/\(total))...")
            }
        }
        try outData.write(to: outURL, options: .atomic)
    }

    static func encodeImages(
        mode: PrintColorMode,
        images: [UIImage],
        outURL: URL,
        options: PrintOptions,
        isCancelled: () -> Bool,
        onProgress: (Int, String) -> Void
    ) throws {
        guard !images.isEmpty else {
            throw NSError(domain: "UniversalPrinterEncoder", code: 3, userInfo: [NSLocalizedDescriptionKey: "Không có ảnh để in."])
        }
        let spec = canvasSpec(for: mode)
        let copies = max(1, options.copies)
        let total = images.count * copies
        var done = 0
        var outData = Data()

        for _ in 0..<copies {
            for img in images {
                if isCancelled() { throw NetworkPrintClient.PrintError.cancelled }
                let fitted = renderImage(img, width: spec.w, height: spec.h, scaleMode: options.scaleMode)
                let encoded = encodeSingleImage(
                    mode: mode, image: fitted, w: spec.w, h: spec.h, dpi: spec.dpi,
                    isFirst: done == 0, isLast: done == total - 1, options: options
                )
                outData.append(encoded)
                done += 1
                onProgress(min(98, (done * 100) / max(1, total)), "Đang mã hóa \(mode.displayName) (\(done)/\(total))...")
            }
        }
        try outData.write(to: outURL, options: .atomic)
    }

    private static func renderPdfPage(_ page: PDFPage, width: Int, height: Int, scaleMode: ScaleMode) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1.0
        format.opaque = true
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format)
        return renderer.image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
            let cg = ctx.cgContext
            let box = page.bounds(for: .mediaBox)
            let margin: CGFloat = scaleMode == .bindingWide ? CGFloat(width / 18) : (scaleMode == .fitMargin ? CGFloat(width / 80) : 0)
            let availW = CGFloat(width) - margin * 2
            let availH = CGFloat(height) - margin * 2
            let scale = (scaleMode == .fitPaper)
                ? max(availW / max(1, box.width), availH / max(1, box.height))
                : min(availW / max(1, box.width), availH / max(1, box.height))
            let dw = box.width * scale
            let dh = box.height * scale
            let dx = margin + (availW - dw) / 2
            let dy = margin + (availH - dh) / 2
            cg.saveGState()
            cg.clip(to: CGRect(x: margin, y: margin, width: availW, height: availH))
            cg.translateBy(x: 0, y: CGFloat(height))
            cg.scaleBy(x: 1, y: -1)
            cg.translateBy(x: dx, y: dy)
            cg.scaleBy(x: scale, y: scale)
            cg.translateBy(x: -box.minX, y: -box.minY)
            page.draw(with: .mediaBox, to: cg)
            cg.restoreGState()
        }
    }

    private static func renderImage(_ image: UIImage, width: Int, height: Int, scaleMode: ScaleMode) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1.0
        format.opaque = true
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format)
        return renderer.image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
            let margin: CGFloat = scaleMode == .bindingWide ? CGFloat(width / 18) : (scaleMode == .fitMargin ? CGFloat(width / 80) : 0)
            let availW = CGFloat(width) - margin * 2
            let availH = CGFloat(height) - margin * 2
            let sw = max(1, image.size.width)
            let sh = max(1, image.size.height)
            let scale = (scaleMode == .fitPaper) ? max(availW / sw, availH / sh) : min(availW / sw, availH / sh)
            let dw = sw * scale
            let dh = sh * scale
            let rect = CGRect(x: margin + (availW - dw) / 2, y: margin + (availH - dh) / 2, width: dw, height: dh)
            ctx.cgContext.saveGState()
            ctx.cgContext.clip(to: CGRect(x: margin, y: margin, width: availW, height: availH))
            image.draw(in: rect)
            ctx.cgContext.restoreGState()
        }
    }

    private static func extractGrayscale(_ image: UIImage, w: Int, h: Int, options: PrintOptions) -> [UInt8] {
        var gray = [UInt8](repeating: 255, count: w * h)
        let colorSpace = CGColorSpaceCreateDeviceGray()
        gray.withUnsafeMutableBytes { ptr in
            if let ctx = CGContext(
                data: ptr.baseAddress, width: w, height: h,
                bitsPerComponent: 8, bytesPerRow: w, space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.none.rawValue
            ), let cgImg = image.cgImage {
                ctx.setFillColor(gray: 1.0, alpha: 1.0)
                ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
                ctx.draw(cgImg, in: CGRect(x: 0, y: 0, width: w, height: h))
            }
        }
        let cFactor = 1.0 + Double(max(-30, min(30, options.contrast))) / 45.0
        let dShift = Double(max(-30, min(30, options.darkness))) * 2.2
        let bShift = Double(max(-40, min(40, options.brightness))) * 2.55
        if options.contrast != 0 || options.darkness != 0 || options.brightness != 0 {
            var lut = [UInt8](repeating: 255, count: 256)
            for i in 0..<255 {
                let v = (Double(i) - 128.0) * cFactor + 128.0 - dShift + bShift
                lut[i] = UInt8(max(0, min(255, Int(v.rounded()))))
            }
            for i in 0..<gray.count { gray[i] = lut[Int(gray[i])] }
        }
        return gray
    }

    private static func dither1bpp(gray: [UInt8], w: Int, h: Int, zeroIsBlack: Bool) -> (bytes: [UInt8], stride: Int) {
        let stride = (w + 7) / 8
        var out = [UInt8](repeating: zeroIsBlack ? 0xFF : 0x00, count: stride * h)
        var errCur = [Int](repeating: 0, count: w + 2)
        var errNxt = [Int](repeating: 0, count: w + 2)

        for y in 0..<h {
            let rev = (y & 1) == 1
            let dir = rev ? -1 : 1
            let rowBase = y * w
            let outBase = y * stride
            for step in 0..<w {
                let x = rev ? (w - 1 - step) : step
                let ex = x + 1
                let ink = 255 - Int(gray[rowBase + x])
                let v = ink + (errCur[ex] >> 4)
                let dot = v >= 128
                let e = dot ? (v - 255) : v
                if e != 0 {
                    errCur[ex + dir] += e * 7
                    errNxt[ex - dir] += e * 3
                    errNxt[ex] += e * 5
                    errNxt[ex + dir] += e
                }
                if dot {
                    let bit = UInt8(0x80 >> (x & 7))
                    if zeroIsBlack {
                        out[outBase + (x >> 3)] &= ~bit
                    } else {
                        out[outBase + (x >> 3)] |= bit
                    }
                }
            }
            swap(&errCur, &errNxt)
            for i in 0..<errNxt.count { errNxt[i] = 0 }
        }
        return (out, stride)
    }

    private static func packBits(_ src: ArraySlice<UInt8>) -> [UInt8] {
        var out: [UInt8] = []
        let arr = Array(src)
        var i = 0
        while i < arr.count {
            let b = arr[i]
            var run = 1
            while i + run < arr.count && run < 128 && arr[i + run] == b { run += 1 }
            if run >= 3 {
                out.append(UInt8(257 - run))
                out.append(b)
                i += run
            } else {
                let start = i
                var lit = 0
                while i < arr.count && lit < 128 {
                    if i + 2 < arr.count && arr[i] == arr[i + 1] && arr[i] == arr[i + 2] { break }
                    i += 1
                    lit += 1
                }
                out.append(UInt8(lit - 1))
                out.append(contentsOf: arr[start..<(start + lit)])
            }
        }
        return out
    }

    private static func hexString(_ bytes: [UInt8]) -> Data {
        let hex: [UInt8] = Array("0123456789ABCDEF".utf8)
        var out = Data(capacity: bytes.count * 2)
        for b in bytes {
            out.append(hex[Int(b >> 4)])
            out.append(hex[Int(b & 0x0F)])
        }
        return out
    }

    private static func encodeSingleImage(
        mode: PrintColorMode,
        image: UIImage,
        w: Int,
        h: Int,
        dpi: Int,
        isFirst: Bool,
        isLast: Bool,
        options: PrintOptions
    ) -> Data {
        let gray = extractGrayscale(image, w: w, h: h, options: options)
        var out = Data()

        switch mode {
        case .pcl5, .pcl3:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            if isFirst {
                out.append(Data((mode == .pcl5 ? "\u{1B}%-12345X@PJL ENTER LANGUAGE=PCL\r\n\u{1B}E" : "\u{1B}E").utf8))
            }
            out.append(Data("\u{1B}&l26A\u{1B}&l0O\u{1B}*t\(dpi)R\u{1B}*r1A\u{1B}*b2M".utf8))
            for y in 0..<h {
                var eff = stride
                let base = y * stride
                while eff > 0 && mono[base + eff - 1] == 0 { eff -= 1 }
                let rle = eff > 0 ? packBits(mono[base..<(base + eff)]) : []
                out.append(Data("\u{1B}*b\(rle.count)W".utf8))
                out.append(contentsOf: rle)
            }
            out.append(Data("\u{1B}*rB\u{0C}".utf8))
            if isLast {
                out.append(Data((mode == .pcl5 ? "\u{1B}E\u{1B}%-12345X" : "\u{1B}E").utf8))
            }

        case .postScript:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            if isFirst {
                out.append(Data("%!PS-Adobe-3.0\n%%LanguageLevel: 2\n%%Pages: (atend)\n".utf8))
            }
            let ptW = min(559.0, Double(w) * 72.0 / Double(max(72, dpi)))
            let ptH = min(805.0, Double(h) * 72.0 / Double(max(72, dpi)))
            let header = "<< /PageSize [595.28 841.89] /Duplex false /NumCopies 1 >> setpagedevice\nsave gsave\n18 18 translate\n\(String(format: "%.2f %.2f", ptW, ptH)) scale\n/DeviceGray setcolorspace\n<< /ImageType 1 /Width \(w) /Height \(h) /BitsPerComponent 1 /Decode [1 0]\n/ImageMatrix [\(w) 0 0 -\(h) 0 \(h)]\n/DataSource currentfile /ASCIIHexDecode filter >> image\n"
            out.append(Data(header.utf8))
            for y in 0..<h {
                let row = Array(mono[(y * stride)..<((y + 1) * stride)])
                out.append(hexString(row))
                out.append(0x0A)
            }
            out.append(Data(">\ngrestore restore showpage\n".utf8))
            if isLast { out.append(Data("%%EOF\n".utf8)) }

        case .brotherBrlaser:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            if isFirst {
                let pjl = "\u{1B}%-12345X@PJL\r\n@PJL SET MEDIATYPE=REGULAR\r\n@PJL SET PAPER=A4\r\n@PJL SET RESOLUTION=\(dpi)\r\n@PJL ENTER LANGUAGE=PCL\r\n\u{1B}E"
                out.append(Data(pjl.utf8))
            }
            out.append(Data("\u{1B}&l26A\u{1B}*t\(dpi)R\u{1B}*r1A\u{1B}*b1030m".utf8))
            for y in 0..<h {
                var eff = stride
                let base = y * stride
                while eff > 0 && mono[base + eff - 1] == 0 { eff -= 1 }
                if eff == 0 {
                    out.append(Data("\u{1B}*b0W".utf8))
                } else {
                    let rle = packBits(mono[base..<(base + eff)])
                    out.append(Data("\u{1B}*b\(rle.count)W".utf8))
                    out.append(contentsOf: rle)
                }
            }
            out.append(Data("\u{1B}*rB\u{0C}".utf8))
            if isLast { out.append(Data("\u{1B}E\u{1B}%-12345X".utf8)) }

        case .epsonEscp24:
            let cols = min(w, 1440)
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            if isFirst { out.append(contentsOf: [0x1B, 0x40, 0x1B, 0x33, 24]) }
            var band = [UInt8](repeating: 0, count: cols * 3)
            var y = 0
            while y < h {
                for i in 0..<band.count { band[i] = 0 }
                var lastCol = 0
                for pin in 0..<24 {
                    let py = y + pin
                    if py >= h { break }
                    let base = py * stride
                    let byteOff = pin / 8
                    let mask = UInt8(0x80 >> (pin % 8))
                    for x in 0..<cols {
                        if (mono[base + (x >> 3)] & UInt8(0x80 >> (x & 7))) != 0 {
                            band[x * 3 + byteOff] |= mask
                            if x + 1 > lastCol { lastCol = x + 1 }
                        }
                    }
                }
                if lastCol > 0 {
                    out.append(contentsOf: [0x1B, 0x2A, 39, UInt8(lastCol & 0xFF), UInt8((lastCol >> 8) & 0xFF)])
                    out.append(contentsOf: band[0..<(lastCol * 3)])
                }
                out.append(contentsOf: [0x0D, 0x0A])
                y += 24
            }
            out.append(0x0C)
            if isLast { out.append(contentsOf: [0x1B, 0x40]) }

        case .thermalZpl:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            let total = stride * h
            out.append(Data("^XA^PW\(stride * 8)^LL\(h)^LH0,0^FO0,0^GFA,\(total),\(total),\(stride),".utf8))
            out.append(hexString(mono))
            out.append(Data("^FS^XZ\r\n".utf8))

        case .thermalEpl2:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: true)
            out.append(Data("\nN\nq\(stride * 8)\nQ\(h),16\nGW0,0,\(stride),\(h),".utf8))
            out.append(contentsOf: mono)
            out.append(Data("\nP1\n".utf8))

        case .thermalCpcl:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            out.append(Data("! 0 200 200 \(h) 1\r\nPW \(stride * 8)\r\nEG \(stride) \(h) 0 0 ".utf8))
            out.append(hexString(mono))
            out.append(Data("\r\nFORM\r\nPRINT\r\n".utf8))

        case .thermalEzpl:
            let (mono, stride) = dither1bpp(gray: gray, w: w, h: h, zeroIsBlack: false)
            let wMm = max(20, (stride * 8) * 254 / 2030)
            let hMm = max(20, h * 254 / 2030)
            out.append(Data("^Q\(hMm),2\r\n^W\(wMm)\r\n^H8\r\n^P1\r\n^S2\r\n^L\r\nQ0,0,\(stride),\(h)\r\n".utf8))
            out.append(contentsOf: mono)
            out.append(Data("\r\nE\r\n".utf8))

        case .thermalBrotherQl:
            let qlBytes = 90
            let (mono, stride) = dither1bpp(gray: gray, w: min(w, 720), h: h, zeroIsBlack: false)
            if isFirst {
                out.append(Data(repeating: 0x00, count: 200))
                out.append(contentsOf: [0x1B, 0x40, 0x1B, 0x69, 0x61, 0x01])
            }
            let lines = UInt32(h)
            out.append(contentsOf: [
                0x1B, 0x69, 0x7A, 0x86, 0x0A, 62, 0x00,
                UInt8(lines & 0xFF), UInt8((lines >> 8) & 0xFF),
                UInt8((lines >> 16) & 0xFF), UInt8((lines >> 24) & 0xFF),
                isFirst ? 0x00 : 0x01, 0x00,
                0x1B, 0x69, 0x4D, 0x40,
                0x1B, 0x69, 0x4B, 0x08,
                0x1B, 0x69, 0x64, 0x23, 0x00,
                0x4D, 0x00
            ])
            let copyLen = min(stride, qlBytes)
            let padLeft = (qlBytes - copyLen) / 2
            var qlRow = [UInt8](repeating: 0, count: qlBytes)
            for y in 0..<h {
                let base = y * stride
                var allZero = true
                for i in 0..<copyLen { if mono[base + i] != 0 { allZero = false; break } }
                if allZero {
                    out.append(0x5A)
                } else {
                    for i in 0..<qlBytes { qlRow[i] = 0 }
                    for i in 0..<copyLen { qlRow[padLeft + i] = mono[base + i] }
                    out.append(contentsOf: [0x67, 0x00, UInt8(qlBytes)])
                    out.append(contentsOf: qlRow)
                }
            }
            out.append(isLast ? 0x1A : 0x0C)

        case .pwgRaster:
            if isFirst { out.append(Data("RaS2".utf8)) }
            var hdr = [UInt8](repeating: 0, count: 1796)
            func putBE32(_ off: Int, _ val: UInt32) {
                hdr[off] = UInt8((val >> 24) & 0xFF)
                hdr[off + 1] = UInt8((val >> 16) & 0xFF)
                hdr[off + 2] = UInt8((val >> 8) & 0xFF)
                hdr[off + 3] = UInt8(val & 0xFF)
            }
            putBE32(276, UInt32(dpi)); putBE32(280, UInt32(dpi))
            putBE32(372, UInt32(w)); putBE32(376, UInt32(h))
            putBE32(384, 8); putBE32(388, 8); putBE32(392, UInt32(w))
            putBE32(400, 18); putBE32(420, 1)
            out.append(contentsOf: hdr)
            for y in 0..<h {
                out.append(0x00)
                let rle = packBits(gray[(y * w)..<((y + 1) * w)])
                out.append(contentsOf: rle)
            }

        default:
            break
        }
        return out
    }
}
