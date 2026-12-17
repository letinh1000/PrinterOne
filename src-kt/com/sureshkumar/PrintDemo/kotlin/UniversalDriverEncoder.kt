package com.sureshkumar.PrintDemo.kotlin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.sureshkumar.PrintDemo.nativecore.NativePrintEngine
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Universal Kotlin + Rust NDK encoder for 11 major printer protocols:
 *  1  = PCL 5 / 5e / 5c
 *  2  = PostScript Level 2 / BR-Script / KPDL
 *  3  = Brother Laser GDI (`brlaser` 1030m)
 *  4  = Epson ESC/P 24-pin Dot Matrix (LQ-310 / LQ-300+II / LQ-350 / LQ-590 / LQ-2190)
 *  5  = Zebra ZPL II (^GFA)
 *  6  = Zebra / Eltron EPL2 (GW)
 *  7  = CPCL (EG)
 *  8  = Godex EZPL (Q)
 *  9  = Brother QL Raster (300 dpi, 720 dots)
 *  10 = IEEE PWG-Raster (RaS2)
 *  11 = PCL 3 / PCL 4
 */
object UniversalDriverEncoder {

    private fun canvasSpecForDriver(driverId: Int): Triple<Int, Int, Int> {
        return when (driverId) {
            4 -> Triple(1440, 2000, 180)       // Epson ESC/P 24-pin 180 DPI
            5, 6, 7, 8 -> Triple(800, 1200, 203) // ZPL / EPL2 / CPCL / EZPL 100x150mm @ 203 DPI
            9 -> Triple(720, 1180, 300)        // Brother QL 62x100mm @ 300 DPI
            else -> Triple(2360, 3360, 300)    // PCL5 / PCL3 / PS / brlaser / PWG @ 300 DPI A4
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun encodeBitmap(
        driverId: Int,
        src: Bitmap,
        outFile: File,
        copies: Int,
        scaleMode: Int,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int,
        cancelFlag: AtomicBoolean?
    ) {
        if (!NativePrintEngine.isAvailable) {
            throw IOException("Driver đa hãng yêu cầu lõi Rust NDK (không khả dụng trên thiết bị này).")
        }
        val (w, h, dpi) = canvasSpecForDriver(driverId)
        val pageBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(pageBmp)
            canvas.drawColor(Color.WHITE)
            drawAspectLocked(canvas, src, w, h, scaleMode)

            val pixels = IntArray(w * h)
            pageBmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val totalCopies = copies.coerceAtLeast(1)

            BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
                for (c in 0 until totalCopies) {
                    if (cancelFlag?.get() == true) throw IOException("Đã hủy lệnh in.")
                    val bytes = NativePrintEngine.encodeUniversalPageOrNull(
                        driverId, pixels, w, h, dpi,
                        c == 0, c == totalCopies - 1,
                        ditherMode, brightness, darkness, contrast
                    ) ?: throw IOException("Lỗi mã hóa Rust NDK cho driver #$driverId.")
                    out.write(bytes)
                }
                out.flush()
            }
        } finally {
            pageBmp.recycle()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun encodePdf(
        driverId: Int,
        pdfFile: File,
        outFile: File,
        fromPage: Int,
        toPage: Int,
        pageFilter: Int,
        reverseOrder: Boolean,
        copies: Int,
        scaleMode: Int,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int,
        cancelFlag: AtomicBoolean?
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            throw IOException("In PDF yêu cầu Android 5.0 trở lên.")
        }
        if (!NativePrintEngine.isAvailable) {
            throw IOException("Driver đa hãng yêu cầu lõi Rust NDK.")
        }
        val (w, h, dpi) = canvasSpecForDriver(driverId)
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        val pageBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)

        try {
            val total = renderer.pageCount
            val startIdx = (fromPage - 1).coerceIn(0, (total - 1).coerceAtLeast(0))
            val endIdx = (toPage - 1).coerceIn(startIdx, (total - 1).coerceAtLeast(0))
            val indices = mutableListOf<Int>()
            for (i in startIdx..endIdx) {
                val pageNum = i + 1
                if (pageFilter == 1 && pageNum % 2 == 0) continue
                if (pageFilter == 2 && pageNum % 2 == 1) continue
                indices.add(i)
            }
            if (reverseOrder) indices.reverse()
            if (indices.isEmpty()) throw IOException("Không có trang PDF nào phù hợp bộ lọc.")

            val totalCopies = copies.coerceAtLeast(1)
            val totalJobs = indices.size * totalCopies
            var emitted = 0

            BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
                for (c in 0 until totalCopies) {
                    for (idx in indices) {
                        if (cancelFlag?.get() == true) throw IOException("Đã hủy lệnh in.")
                        pageBmp.eraseColor(Color.WHITE)
                        val page = renderer.openPage(idx)
                        try {
                            val margin = when (scaleMode) {
                                3 -> w / 18 // Wide binding +8mm
                                0 -> w / 80 // Fit margin
                                else -> 0
                            }
                            val availW = (w - margin * 2).toFloat()
                            val availH = (h - margin * 2).toFloat()
                            val pw = page.width.toFloat().coerceAtLeast(1f)
                            val ph = page.height.toFloat().coerceAtLeast(1f)
                            val scale = if (scaleMode == 1) maxOf(availW / pw, availH / ph) else minOf(availW / pw, availH / ph)
                            val dw = pw * scale
                            val dh = ph * scale
                            val matrix = Matrix().apply {
                                postScale(scale, scale)
                                postTranslate(margin + (availW - dw) / 2f, margin + (availH - dh) / 2f)
                            }
                            page.render(pageBmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        } finally {
                            page.close()
                        }

                        pageBmp.getPixels(pixels, 0, w, 0, 0, w, h)
                        val bytes = NativePrintEngine.encodeUniversalPageOrNull(
                            driverId, pixels, w, h, dpi,
                            emitted == 0, emitted == totalJobs - 1,
                            ditherMode, brightness, darkness, contrast
                        ) ?: throw IOException("Lỗi mã hóa Rust NDK trang ${idx + 1}.")
                        out.write(bytes)
                        emitted++
                    }
                }
                out.flush()
            }
        } finally {
            pageBmp.recycle()
            try { renderer.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }
    }

    private fun drawAspectLocked(canvas: Canvas, src: Bitmap, w: Int, h: Int, scaleMode: Int) {
        val margin = when (scaleMode) {
            3 -> w / 18
            0 -> w / 80
            else -> 0
        }
        val availW = w - margin * 2
        val availH = h - margin * 2
        val sw = src.width.toFloat().coerceAtLeast(1f)
        val sh = src.height.toFloat().coerceAtLeast(1f)
        val scale = if (scaleMode == 1) maxOf(availW / sw, availH / sh) else minOf(availW / sw, availH / sh)
        val dw = (sw * scale).toInt()
        val dh = (sh * scale).toInt()
        val left = margin + (availW - dw) / 2
        val top = margin + (availH - dh) / 2
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.clipRect(margin, margin, margin + availW, margin + availH)
        canvas.drawBitmap(src, null, Rect(left, top, left + dw, top + dh), paint)
        canvas.restore()
    }
}
