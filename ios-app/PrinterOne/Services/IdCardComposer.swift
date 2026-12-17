import Foundation
import UIKit

/// Vietnamese CCCD / CMND (ISO/IEC 7810 ID-1: 85.6 x 54.0 mm) 2-sided composer
/// with automatic card border detection and exact-scale A4 PDF generation.
final class IdCardComposer {

    static let cardWidthMM: CGFloat = 85.6
    static let cardHeightMM: CGFloat = 54.0
    static let cardAspect: CGFloat = cardWidthMM / cardHeightMM

    private static let a4WidthMM: CGFloat = 210.0
    private static let a4Size = CGSize(width: 595, height: 842)

    static func composeToA4PDF(
        front: UIImage,
        back: UIImage?,
        autoCrop: Bool,
        frontRotDeg: Int,
        backRotDeg: Int,
        drawCutGuide: Bool,
        outURL: URL
    ) throws {
        let bounds = CGRect(origin: .zero, size: a4Size)
        let renderer = UIGraphicsPDFRenderer(bounds: bounds)
        let data = renderer.pdfData { ctx in
            ctx.beginPage()
            UIColor.white.setFill()
            ctx.fill(bounds)

            let ptPerMm = a4Size.width / a4WidthMM
            let cardW = cardWidthMM * ptPerMm
            let cardH = cardHeightMM * ptPerMm
            let gapPt = 16.0 * ptPerMm
            let left = (a4Size.width - cardW) / 2
            let top1 = 36.0 * ptPerMm
            let top2 = top1 + cardH + gapPt

            drawCard(front, autoCrop: autoCrop, rotDeg: frontRotDeg,
                     in: CGRect(x: left, y: top1, width: cardW, height: cardH),
                     cutGuide: drawCutGuide, ctx: ctx.cgContext)
            if let b = back {
                drawCard(b, autoCrop: autoCrop, rotDeg: backRotDeg,
                         in: CGRect(x: left, y: top2, width: cardW, height: cardH),
                         cutGuide: drawCutGuide, ctx: ctx.cgContext)
            }
        }
        try data.write(to: outURL, options: .atomic)
    }

    private static func drawCard(
        _ raw: UIImage,
        autoCrop: Bool,
        rotDeg: Int,
        in target: CGRect,
        cutGuide: Bool,
        ctx: CGContext
    ) {
        var img = autoCrop ? autoCropCard(raw) : raw
        let effRot = (rotDeg == 0 && img.size.height > img.size.width) ? 90 : rotDeg
        if effRot % 360 != 0 {
            img = rotateImage(img, degrees: effRot)
        }
        let scale = max(target.width / max(1, img.size.width), target.height / max(1, img.size.height))
        let dw = img.size.width * scale
        let dh = img.size.height * scale
        let drawRect = CGRect(
            x: target.minX + (target.width - dw) / 2,
            y: target.minY + (target.height - dh) / 2,
            width: dw,
            height: dh
        )
        ctx.saveGState()
        ctx.clip(to: target)
        img.draw(in: drawRect)
        ctx.restoreGState()

        if cutGuide {
            ctx.saveGState()
            ctx.setStrokeColor(UIColor(white: 0.45, alpha: 1).cgColor)
            ctx.setLineWidth(0.7)
            ctx.setLineDash(phase: 0, lengths: [4, 3])
            ctx.stroke(target)
            ctx.restoreGState()
        }
    }

    private static func rotateImage(_ img: UIImage, degrees: Int) -> UIImage {
        let rad = CGFloat(degrees) * .pi / 180
        let swapAxes = (abs(degrees) % 180) == 90
        let newSize = swapAxes ? CGSize(width: img.size.height, height: img.size.width) : img.size
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { ctx in
            ctx.cgContext.translateBy(x: newSize.width / 2, y: newSize.height / 2)
            ctx.cgContext.rotate(by: rad)
            img.draw(in: CGRect(x: -img.size.width / 2, y: -img.size.height / 2, width: img.size.width, height: img.size.height))
        }
    }

    private static func autoCropCard(_ src: UIImage) -> UIImage {
        guard let cg = src.cgImage else { return src }
        let maxS: CGFloat = 200
        let sc = min(1, maxS / max(CGFloat(cg.width), CGFloat(cg.height)))
        let sw = max(16, Int(CGFloat(cg.width) * sc))
        let sh = max(16, Int(CGFloat(cg.height) * sc))
        var rgba = [UInt8](repeating: 255, count: sw * sh * 4)
        let cs = CGColorSpaceCreateDeviceRGB()
        rgba.withUnsafeMutableBytes { ptr in
            if let ctx = CGContext(
                data: ptr.baseAddress, width: sw, height: sh, bitsPerComponent: 8,
                bytesPerRow: sw * 4, space: cs, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) {
                ctx.draw(cg, in: CGRect(x: 0, y: 0, width: sw, height: sh))
            }
        }
        var lum = [Int](repeating: 255, count: sw * sh)
        var sat = [Int](repeating: 0, count: sw * sh)
        for i in 0..<(sw * sh) {
            let p = i * 4
            let r = Int(rgba[p]), g = Int(rgba[p + 1]), b = Int(rgba[p + 2])
            lum[i] = (77 * r + 150 * g + 29 * b) >> 8
            sat[i] = max(r, max(g, b)) - min(r, min(g, b))
        }
        var border: [Int] = []
        border.reserveCapacity((sw + sh) * 2)
        for x in 0..<sw { border.append(lum[x]); border.append(lum[(sh - 1) * sw + x]) }
        for y in 0..<sh { border.append(lum[y * sw]); border.append(lum[y * sw + (sw - 1)]) }
        border.sort()
        let bg = border[border.count / 2]

        var rows = [Int](repeating: 0, count: sh)
        var cols = [Int](repeating: 0, count: sw)
        for y in 0..<sh {
            for x in 0..<sw {
                let i = y * sw + x
                if abs(lum[i] - bg) > 28 || sat[i] > 40 {
                    rows[y] += 1; cols[x] += 1
                }
            }
        }
        guard let ys = longestSpan(rows, minVal: max(2, Int(Double(sw) * 0.02))),
              let xs = longestSpan(cols, minVal: max(2, Int(Double(sh) * 0.02))) else { return src }
        let bw = xs.1 - xs.0 + 1
        let bh = ys.1 - ys.0 + 1
        if Double(bw) < Double(sw) * 0.15 || Double(bh) < Double(sh) * 0.15 { return src }

        let origW = CGFloat(cg.width), origH = CGFloat(cg.height)
        let rx = CGFloat(xs.0) / CGFloat(sw) * origW
        let ry = CGFloat(ys.0) / CGFloat(sh) * origH
        let rw = CGFloat(bw) / CGFloat(sw) * origW
        let rh = CGFloat(bh) / CGFloat(sh) * origH
        let cropRect = CGRect(x: rx, y: ry, width: rw, height: rh).integral
        guard let croppedCG = cg.cropping(to: cropRect) else { return src }
        return UIImage(cgImage: croppedCG, scale: src.scale, orientation: src.imageOrientation)
    }

    private static func longestSpan(_ counts: [Int], minVal: Int) -> (Int, Int)? {
        var best: (Int, Int)?
        var start = -1
        var gap = 0
        let maxGap = max(2, Int(Double(counts.count) * 0.04))
        for i in 0...counts.count {
            let busy = i < counts.count && counts[i] >= minVal
            if busy {
                if start < 0 { start = i }
                gap = 0
            } else if start >= 0 {
                gap += 1
                if gap > maxGap || i == counts.count {
                    let end = i - gap
                    if best == nil || (end - start) > (best!.1 - best!.0) {
                        best = (start, end)
                    }
                    start = -1; gap = 0
                }
            }
        }
        return best
    }
}
