package com.sureshkumar.PrintDemo.services;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ESC/POS Thermal Receipt Printer encoder (80mm = 576 dots, 58mm = 384 dots @ 203 DPI).
 * Supports Xprinter, Zywell, Epson TM, HPRT, Gprinter via TCP port 9100 using GS v 0 raster graphics.
 */
public class ThermalEscPosEncoder {

    public static final int WIDTH_80MM_PX = 576;
    public static final int WIDTH_58MM_PX = 384;

    public static void encodeBitmap(Bitmap source, File outFile, int paperWidthPx, PrintOptions options,
                                    AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        if (source == null) throw new IOException("Ảnh nguồn không hợp lệ.");
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile), 32768);
        try {
            int copies = Math.max(1, opts.copies);
            for (int c = 0; c < copies; c++) {
                if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
                if (listener != null) listener.onEncodeProgress(30 + (c * 60 / copies), "Đang mã hóa hóa đơn nhiệt ESC/POS...");
                writeInit(out);
                writeBitmapRaster(out, source, paperWidthPx, opts);
                writeFeedAndCut(out);
            }
            out.flush();
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi máy in nhiệt ESC/POS!");
        } finally {
            out.close();
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdf(File pdfFile, File outFile, int paperWidthPx, PrintOptions options,
                                 AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        OutputStream out = null;
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            int total = renderer.getPageCount();
            int start = Math.max(0, opts.fromPage - 1);
            int end = Math.min(total - 1, opts.toPage - 1);
            if (start > end) { start = 0; end = total - 1; }

            out = new BufferedOutputStream(new FileOutputStream(outFile), 32768);
            int copies = Math.max(1, opts.copies);
            for (int c = 0; c < copies; c++) {
                for (int i = start; i <= end; i++) {
                    if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
                    if (listener != null) {
                        listener.onEncodeProgress(((i - start) * 90) / Math.max(1, end - start + 1),
                                "Đang mã hóa trang " + (i + 1) + "/" + total + " cho máy in nhiệt...");
                    }
                    PdfRenderer.Page page = renderer.openPage(i);
                    Bitmap bmp = null;
                    try {
                        float scale = (float) paperWidthPx / Math.max(1, page.getWidth());
                        int h = Math.max(1, Math.round(page.getHeight() * scale));
                        bmp = Bitmap.createBitmap(paperWidthPx, h, Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(Color.WHITE);
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        writeInit(out);
                        writeBitmapRaster(out, bmp, paperWidthPx, opts);
                        writeFeedAndCut(out);
                    } finally {
                        if (bmp != null) bmp.recycle();
                        page.close();
                    }
                }
            }
            out.flush();
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi máy in nhiệt ESC/POS!");
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            if (renderer != null) try { renderer.close(); } catch (Exception ignored) {}
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) {}
        }
    }

    private static void writeInit(OutputStream out) throws IOException {
        out.write(new byte[]{0x1B, 0x40}); // ESC @
    }

    private static void writeFeedAndCut(OutputStream out) throws IOException {
        out.write(new byte[]{0x1B, 0x64, 0x04}); // Feed 4 lines
        out.write(new byte[]{0x1D, 0x56, 0x42, 0x00}); // GS V 66 0 (partial cut)
    }

    private static void writeBitmapRaster(OutputStream out, Bitmap src, int targetW, PrintOptions opts) throws IOException {
        int dstW = (targetW / 8) * 8;
        int dstH = Math.max(1, Math.round((float) src.getHeight() * dstW / Math.max(1, src.getWidth())));
        Bitmap scaled = (src.getWidth() == dstW && src.getHeight() == dstH)
                ? src : Bitmap.createScaledBitmap(src, dstW, dstH, true);
        try {
            int bytesPerRow = dstW / 8;
            int[] pixels = new int[dstW];
            int[] err = new int[dstW + 2];
            int[] nextErr = new int[dstW + 2];
            int[] toneLut = PrintOptions.buildToneLut(opts.darkness, opts.contrast);
            int brightnessOffset = (opts.brightness * 255) / 100;

            // Send in 128-line strips to stay friendly to thermal printer RAM
            int stripH = 128;
            for (int y0 = 0; y0 < dstH; y0 += stripH) {
                int rows = Math.min(stripH, dstH - y0);
                // GS v 0 m xL xH yL yH
                out.write(new byte[]{
                        0x1D, 0x76, 0x30, 0x00,
                        (byte) (bytesPerRow & 0xFF), (byte) ((bytesPerRow >> 8) & 0xFF),
                        (byte) (rows & 0xFF), (byte) ((rows >> 8) & 0xFF)
                });
                byte[] rowBuf = new byte[bytesPerRow];
                for (int r = 0; r < rows; r++) {
                    int y = y0 + r;
                    scaled.getPixels(pixels, 0, dstW, 0, y, dstW, 1);
                    java.util.Arrays.fill(rowBuf, (byte) 0);
                    java.util.Arrays.fill(nextErr, 0);
                    for (int x = 0; x < dstW; x++) {
                        int px = pixels[x];
                        int rv = (px >> 16) & 0xFF, gv = (px >> 8) & 0xFF, bv = px & 0xFF;
                        if (toneLut != null) { rv = toneLut[rv]; gv = toneLut[gv]; bv = toneLut[bv]; }
                        int lum = (77 * rv + 150 * gv + 29 * bv) >> 8;
                        int darkness = Math.max(0, Math.min(255, 255 - lum - brightnessOffset));
                        int val = darkness + (err[x + 1] >> 4);
                        int e;
                        if (val >= 128) {
                            rowBuf[x >> 3] |= (byte) (0x80 >> (x & 7));
                            e = val - 255;
                        } else {
                            e = val;
                        }
                        if (e != 0) {
                            err[x + 2] += e * 7;
                            nextErr[x] += e * 3;
                            nextErr[x + 1] += e * 5;
                            nextErr[x + 2] += e;
                        }
                    }
                    int[] tmp = err; err = nextErr; nextErr = tmp;
                    out.write(rowBuf);
                }
            }
        } finally {
            if (scaled != src) scaled.recycle();
        }
    }
}
