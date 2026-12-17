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
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TSPL / TSPL2 Shipping Label Printer encoder (203 DPI, 100 x 150 mm A6 shipping label = 800 x 1200 dots).
 * Compatible with Xprinter XP-420B/470B/490B/350B/365B, Gprinter, HPRT N41/D45, TSC, Rongta via TCP port 9100.
 * Note: TSPL BITMAP uses 0 = black dot, 1 = white dot (inverted vs ESC/POS).
 */
public class ThermalTsplEncoder {

    private static final Charset ASCII = Charset.forName("US-ASCII");
    public static final int LABEL_W_MM = 100;
    public static final int LABEL_H_MM = 150;
    public static final int LABEL_W_PX = 800;  // 100 mm @ 203 DPI (divisible by 8)
    public static final int LABEL_H_PX = 1200; // 150 mm @ 203 DPI

    public static void encodeBitmap(Bitmap source, File outFile, PrintOptions options,
                                    AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        if (source == null) throw new IOException("Ảnh tem nhãn không hợp lệ.");
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
        try {
            if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
            if (listener != null) listener.onEncodeProgress(40, "Đang mã hóa tem vận đơn TSPL (100×150mm)...");
            writeSingleTsplLabel(out, source, Math.max(1, opts.copies), opts);
            out.flush();
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi máy in tem TSPL!");
        } finally {
            out.close();
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdf(File pdfFile, File outFile, PrintOptions options,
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

            out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
            int copies = Math.max(1, opts.copies);
            for (int i = start; i <= end; i++) {
                if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
                if (listener != null) {
                    listener.onEncodeProgress(((i - start) * 90) / Math.max(1, end - start + 1),
                            "Đang mã hóa tem TSPL trang " + (i + 1) + "/" + total + "...");
                }
                PdfRenderer.Page page = renderer.openPage(i);
                Bitmap bmp = null;
                try {
                    bmp = Bitmap.createBitmap(LABEL_W_PX, LABEL_H_PX, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                    writeSingleTsplLabel(out, bmp, copies, opts);
                } finally {
                    if (bmp != null) bmp.recycle();
                    page.close();
                }
            }
            out.flush();
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi máy in tem TSPL!");
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            if (renderer != null) try { renderer.close(); } catch (Exception ignored) {}
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) {}
        }
    }

    private static void writeSingleTsplLabel(OutputStream out, Bitmap src, int copies, PrintOptions opts) throws IOException {
        Bitmap scaled = (src.getWidth() == LABEL_W_PX && src.getHeight() == LABEL_H_PX)
                ? src : Bitmap.createScaledBitmap(src, LABEL_W_PX, LABEL_H_PX, true);
        try {
            int bytesPerRow = LABEL_W_PX / 8;
            String header = "SIZE " + LABEL_W_MM + " mm," + LABEL_H_MM + " mm\r\n"
                    + "GAP 2 mm,0 mm\r\n"
                    + "DIRECTION 1\r\n"
                    + "CLS\r\n"
                    + "BITMAP 0,0," + bytesPerRow + "," + LABEL_H_PX + ",0,";
            out.write(header.getBytes(ASCII));

            int[] pixels = new int[LABEL_W_PX];
            int[] err = new int[LABEL_W_PX + 2];
            int[] nextErr = new int[LABEL_W_PX + 2];
            int[] toneLut = PrintOptions.buildToneLut(opts.darkness, opts.contrast);
            int brightnessOffset = (opts.brightness * 255) / 100;
            byte[] rowBuf = new byte[bytesPerRow];

            for (int y = 0; y < LABEL_H_PX; y++) {
                scaled.getPixels(pixels, 0, LABEL_W_PX, 0, y, LABEL_W_PX, 1);
                // TSPL BITMAP: 1 = white, 0 = black -> fill 0xFF (white) and clear bits for black dots
                Arrays.fill(rowBuf, (byte) 0xFF);
                Arrays.fill(nextErr, 0);
                for (int x = 0; x < LABEL_W_PX; x++) {
                    int px = pixels[x];
                    int rv = (px >> 16) & 0xFF, gv = (px >> 8) & 0xFF, bv = px & 0xFF;
                    if (toneLut != null) { rv = toneLut[rv]; gv = toneLut[gv]; bv = toneLut[bv]; }
                    int lum = (77 * rv + 150 * gv + 29 * bv) >> 8;
                    int darkness = Math.max(0, Math.min(255, 255 - lum - brightnessOffset));
                    int val = darkness + (err[x + 1] >> 4);
                    int e;
                    if (val >= 128) {
                        rowBuf[x >> 3] &= (byte) ~(0x80 >> (x & 7)); // 0 = black dot in TSPL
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

            String footer = "\r\nPRINT " + Math.max(1, copies) + ",1\r\n";
            out.write(footer.getBytes(ASCII));
        } finally {
            if (scaled != src) scaled.recycle();
        }
    }
}
