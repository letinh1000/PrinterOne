package com.sureshkumar.PrintDemo.services;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import com.sureshkumar.PrintDemo.nativecore.NativePrintEngine;

/**
 * High-speed Canon PIXMA G1010 IJ Raster encoder.
 * Fixes PdfRenderer ARGB_8888 requirement, reuses a single page bitmap across all PDF pages
 * (with automatic 150 DPI OOM fallback for huge PDFs), and supports NetPrinter-inspired
 * options: page ranges, reverse order, Floyd-Steinberg / Ordered Bayer / Threshold dithering,
 * brightness adjustment, auto-rotate, multi-photo layout, and cooperative cancellation.
 */
public class CanonG1010RasterEncoder {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    // Canon G1010 printable area @ 600 DPI (4800 x 6408 px)
    private static final int PRINTER_WIDTH_PX = 4800;
    private static final int PRINTER_HEIGHT_PX = 6408;
    private static final int BAND_LINES = 8;

    // Default 300 DPI working canvas (2400 x 3204) mapped 2x to 600 DPI
    private static final int DEFAULT_RENDER_SCALE = 2;
    private static final int FALLBACK_RENDER_SCALE = 4; // 150 DPI (1200 x 1602) on low-RAM OOM
    private static final int RENDER_WIDTH_PX = PRINTER_WIDTH_PX / DEFAULT_RENDER_SCALE;   // 2400
    private static final int RENDER_HEIGHT_PX = PRINTER_HEIGHT_PX / DEFAULT_RENDER_SCALE; // 3204

    // 4x4 Bayer threshold matrix scaled to 0..255
    private static final int[][] BAYER_4X4 = new int[][]{
            {  8, 136,  40, 168},
            {200,  72, 232, 104},
            { 56, 184,  24, 152},
            {248, 120, 216,  88}
    };

    private static final byte[] ESC_T_DATA = new byte[]{
            (byte) 0x80, (byte) 0x80, 0x01,
            0x01, 0x00, 0x02,
            0x02, 0x00, 0x03,
            0x02, 0x00, 0x03,
            0x01, 0x00, 0x02,
            0x00, 0x00, 0x00,
            0x00, 0x00, 0x00,
            0x00, 0x00, 0x00
    };

    private static final byte[] ESC_P_LOWER_DATA = new byte[]{
            0x02, (byte) 0x82, 0x00, 0x00, 0x01, (byte) 0xE0, 0x00, 0x07,
            0x00, 0x00, 0x00, 0x00, 0x02, 0x58, 0x00, 0x00,
            0x00, (byte) 0x97, 0x00, 0x00, 0x00, 0x46, 0x00, 0x00,
            0x12, (byte) 0xC0, 0x00, 0x00, 0x19, 0x0C, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x13, (byte) 0xEC, 0x00, 0x00, 0x19, (byte) 0xC8
    };

    private static final byte[] ESC_P_UPPER_DATA = new byte[]{
            0x00, 0x0D, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, (byte) 0xFF
    };

    public interface EncodeProgressListener {
        void onEncodeProgress(int percent, String message);
    }

    public static class CancelledException extends IOException {
        public CancelledException() {
            super("Đã hủy lệnh in");
        }
    }

    /**
     * Quickly reads the page count of a local PDF file (returns -1 on failure).
     */
    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static int getPdfPageCount(File pdfFile) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || pdfFile == null || !pdfFile.exists()) {
            return -1;
        }
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            return renderer.getPageCount();
        } catch (Exception e) {
            return -1;
        } finally {
            if (renderer != null) {
                try { renderer.close(); } catch (Exception ignored) {}
            }
            if (pfd != null) {
                try { pfd.close(); } catch (IOException ignored) {}
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdfToPrn(File pdfFile, File outPrnFile, boolean colorMode,
                                      String jobName, EncodeProgressListener listener) throws IOException {
        encodePdfToPrn(pdfFile, outPrnFile, colorMode, new PrintOptions(), jobName, null, listener);
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdfToPrn(File pdfFile, File outPrnFile, boolean colorMode,
                                      int copies, int fromPage1Based, int toPage1Based,
                                      String jobName, EncodeProgressListener listener) throws IOException {
        PrintOptions opts = new PrintOptions();
        opts.copies = copies;
        opts.fromPage = fromPage1Based;
        opts.toPage = toPage1Based;
        encodePdfToPrn(pdfFile, outPrnFile, colorMode, opts, jobName, null, listener);
    }

    /**
     * Quickly renders a single PDF page preview thumbnail (ARGB_8888) for the print dialog.
     */
    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static Bitmap renderPdfPagePreview(File pdfFile, int pageIndex, int maxWidth, int maxHeight) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || pdfFile == null || !pdfFile.exists()) {
            return null;
        }
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            int count = renderer.getPageCount();
            if (count <= 0) return null;
            int idx = Math.max(0, Math.min(count - 1, pageIndex));
            PdfRenderer.Page page = renderer.openPage(idx);
            try {
                float scale = Math.min((float) maxWidth / page.getWidth(), (float) maxHeight / page.getHeight());
                int w = Math.max(1, Math.round(page.getWidth() * scale));
                int h = Math.max(1, Math.round(page.getHeight() * scale));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return bmp;
            } finally {
                page.close();
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (renderer != null) try { renderer.close(); } catch (Exception ignored) {}
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) {}
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdfToPrn(File pdfFile, File outPrnFile, boolean colorMode,
                                      PrintOptions options, String jobName,
                                      AtomicBoolean cancelFlag, EncodeProgressListener listener) throws IOException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            throw new IOException("PDF rasterization requires Android 5.0 (API 21)+.");
        }
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        OutputStream out = null;
        Bitmap reusablePageBitmap = null;
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            int totalPages = renderer.getPageCount();
            if (totalPages <= 0) {
                throw new IOException("Tập tin PDF không có trang nào.");
            }
            int startIdx = Math.max(0, opts.fromPage - 1);
            int endIdx = Math.min(totalPages - 1, opts.toPage - 1);
            if (startIdx > endIdx) {
                startIdx = 0;
                endIdx = totalPages - 1;
            }

            // Build exact list of 0-based page indices respecting range, manual duplex odd/even filter, and reverse order
            java.util.List<Integer> pageIndices = new java.util.ArrayList<Integer>();
            for (int idx = startIdx; idx <= endIdx; idx++) {
                int pageNum1Based = idx + 1;
                if (opts.pageFilter == PrintOptions.PAGE_FILTER_ODD && (pageNum1Based % 2 == 0)) continue;
                if (opts.pageFilter == PrintOptions.PAGE_FILTER_EVEN && (pageNum1Based % 2 != 0)) continue;
                pageIndices.add(idx);
            }
            if (pageIndices.isEmpty()) {
                throw new IOException("Không có trang nào phù hợp với bộ lọc trang đã chọn.");
            }
            if (opts.reverseOrder) {
                java.util.Collections.reverse(pageIndices);
            }

            int effectiveCopies = Math.max(1, opts.copies);
            int totalWork = pageIndices.size() * effectiveCopies;
            int doneWork = 0;

            // PdfRenderer.Page.render() strictly requires Bitmap.Config.ARGB_8888!
            int renderScale = opts.fastLowMemMode ? FALLBACK_RENDER_SCALE : DEFAULT_RENDER_SCALE;
            int renderW = PRINTER_WIDTH_PX / renderScale;
            int renderH = PRINTER_HEIGHT_PX / renderScale;
            try {
                reusablePageBitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError oom) {
                System.gc();
                renderScale = FALLBACK_RENDER_SCALE;
                renderW = PRINTER_WIDTH_PX / renderScale;
                renderH = PRINTER_HEIGHT_PX / renderScale;
                reusablePageBitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888);
            }

            out = new BufferedOutputStream(new FileOutputStream(outPrnFile), 65536);
            writeJobHeader(out, jobName);

            boolean isFirstOutputPage = true;
            for (int c = 0; c < effectiveCopies; c++) {
                for (int pi = 0; pi < pageIndices.size(); pi++) {
                    int pageIndex = pageIndices.get(pi);
                    checkCancelled(cancelFlag);
                    notifyEncode(listener, (doneWork * 100) / Math.max(1, totalWork),
                            "Đang xử lý trang " + (pageIndex + 1) + "/" + totalPages
                                    + (effectiveCopies > 1 ? (" (Bản " + (c + 1) + "/" + effectiveCopies + ")") : "") + "...");

                    reusablePageBitmap.eraseColor(Color.WHITE);

                    PdfRenderer.Page page = renderer.openPage(pageIndex);
                    try {
                        int srcW = page.getWidth();
                        int srcH = page.getHeight();
                        boolean shouldRotate;
                        if (opts.orientation == PrintOptions.ORIENTATION_LANDSCAPE) {
                            shouldRotate = true;
                        } else if (opts.orientation == PrintOptions.ORIENTATION_PORTRAIT) {
                            shouldRotate = false;
                        } else {
                            shouldRotate = opts.autoRotate && (srcW > srcH);
                        }

                        int margin = (opts.scaleMode == PrintOptions.SCALE_BINDING_WIDE) ? (renderW / 18)
                                : ((opts.scaleMode == PrintOptions.SCALE_FIT_MARGIN) ? (renderW / 80) : 0);
                        int availW = renderW - margin * 2;
                        int availH = renderH - margin * 2;
                        boolean borderlessFill = (opts.scaleMode == PrintOptions.SCALE_FIT_NO_MARGIN);
                        boolean stretchFull = (opts.scaleMode == PrintOptions.SCALE_CROP_FILL);

                        Matrix matrix = new Matrix();
                        if (shouldRotate) {
                            if (stretchFull) {
                                matrix.postRotate(90f);
                                matrix.postTranslate(srcH, 0f);
                                matrix.postScale((float) availW / srcH, (float) availH / srcW);
                                matrix.postTranslate(margin, margin);
                            } else {
                                float scale = borderlessFill
                                        ? Math.max((float) availW / srcH, (float) availH / srcW)
                                        : Math.min((float) availW / srcH, (float) availH / srcW);
                                float dstW = srcH * scale;
                                float dstH = srcW * scale;
                                float dx = margin + (availW - dstW) / 2f;
                                float dy = margin + (availH - dstH) / 2f;
                                matrix.postRotate(90f);
                                matrix.postTranslate(srcH, 0f);
                                matrix.postScale(scale, scale);
                                matrix.postTranslate(dx, dy);
                            }
                            page.render(reusablePageBitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        } else if (stretchFull) {
                            Rect destClip = new Rect(margin, margin, margin + availW, margin + availH);
                            page.render(reusablePageBitmap, destClip, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        } else if (borderlessFill) {
                            float scale = Math.max((float) availW / srcW, (float) availH / srcH);
                            float dstW = srcW * scale;
                            float dstH = srcH * scale;
                            float dx = margin + (availW - dstW) / 2f;
                            float dy = margin + (availH - dstH) / 2f;
                            matrix.postScale(scale, scale);
                            matrix.postTranslate(dx, dy);
                            page.render(reusablePageBitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        } else {
                            float scale = Math.min((float) availW / srcW, (float) availH / srcH);
                            int dstW = Math.round(srcW * scale);
                            int dstH = Math.round(srcH * scale);
                            int left = margin + (availW - dstW) / 2;
                            int top = margin + (availH - dstH) / 2;
                            Rect destClip = new Rect(left, top, left + dstW, top + dstH);
                            page.render(reusablePageBitmap, destClip, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        }
                    } finally {
                        page.close();
                    }

                    encodePageBitmapFast(out, reusablePageBitmap, renderScale, colorMode, isFirstOutputPage, opts, cancelFlag);
                    isFirstOutputPage = false;
                    doneWork++;
                }
            }

            writeJobFooter(out);
            out.flush();
            notifyEncode(listener, 100, "Sẵn sàng gửi máy in (" + totalWork + " trang)");
        } finally {
            closeQuietly(out);
            if (reusablePageBitmap != null) {
                reusablePageBitmap.recycle();
            }
            if (renderer != null) {
                try { renderer.close(); } catch (Exception ignored) {}
            }
            if (pfd != null) {
                try { pfd.close(); } catch (IOException ignored) {}
            }
        }
    }

    public static void encodeBitmapToPrn(Bitmap sourceBitmap, File outPrnFile, boolean colorMode,
                                         String jobName, EncodeProgressListener listener) throws IOException {
        encodeBitmapToPrn(sourceBitmap, outPrnFile, colorMode, new PrintOptions(), jobName, null, listener);
    }

    public static void encodeBitmapToPrn(Bitmap sourceBitmap, File outPrnFile, boolean colorMode,
                                         int copies, String jobName, EncodeProgressListener listener) throws IOException {
        PrintOptions opts = new PrintOptions();
        opts.copies = copies;
        encodeBitmapToPrn(sourceBitmap, outPrnFile, colorMode, opts, jobName, null, listener);
    }

    public static void encodeBitmapToPrn(Bitmap sourceBitmap, File outPrnFile, boolean colorMode,
                                         PrintOptions options, String jobName,
                                         AtomicBoolean cancelFlag, EncodeProgressListener listener) throws IOException {
        if (sourceBitmap == null) {
            throw new IOException("Ảnh nguồn không hợp lệ.");
        }
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        OutputStream out = null;
        Bitmap pageBitmap = null;
        try {
            checkCancelled(cancelFlag);
            notifyEncode(listener, 10, "Đang căn chỉnh ảnh cho Canon G1010...");
            int renderScale = opts.fastLowMemMode ? FALLBACK_RENDER_SCALE : DEFAULT_RENDER_SCALE;
            try {
                pageBitmap = fitBitmapToPage(sourceBitmap, PRINTER_WIDTH_PX / renderScale, PRINTER_HEIGHT_PX / renderScale, opts);
            } catch (OutOfMemoryError oom) {
                System.gc();
                renderScale = FALLBACK_RENDER_SCALE;
                pageBitmap = fitBitmapToPage(sourceBitmap, PRINTER_WIDTH_PX / renderScale, PRINTER_HEIGHT_PX / renderScale, opts);
            }

            out = new BufferedOutputStream(new FileOutputStream(outPrnFile), 65536);
            writeJobHeader(out, jobName);
            int effectiveCopies = Math.max(1, opts.copies);
            for (int c = 0; c < effectiveCopies; c++) {
                checkCancelled(cancelFlag);
                notifyEncode(listener, 20 + (c * 75 / effectiveCopies),
                        "Đang mã hóa ảnh" + (effectiveCopies > 1 ? (" (Bản " + (c + 1) + "/" + effectiveCopies + ")") : "") + "...");
                encodePageBitmapFast(out, pageBitmap, renderScale, colorMode, c == 0, opts, cancelFlag);
            }
            writeJobFooter(out);
            out.flush();
            notifyEncode(listener, 100, "Sẵn sàng gửi máy in!");
        } finally {
            closeQuietly(out);
            if (pageBitmap != null && pageBitmap != sourceBitmap) {
                pageBitmap.recycle();
            }
        }
    }

    /**
     * Encodes multiple image files into a single PRN job (supports 1, 2, or 4 photos per page).
     */
    public static void encodeImageFilesToPrn(List<File> imageFiles, File outPrnFile, boolean colorMode,
                                             PrintOptions options, String jobName,
                                             AtomicBoolean cancelFlag, EncodeProgressListener listener) throws IOException {
        if (imageFiles == null || imageFiles.isEmpty()) {
            throw new IOException("Không có ảnh nào để in.");
        }
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        int perPage = (opts.photosPerPage == 2 || opts.photosPerPage == 4) ? opts.photosPerPage : 1;
        int totalPages = (imageFiles.size() + perPage - 1) / perPage;
        int effectiveCopies = Math.max(1, opts.copies);
        int totalWork = totalPages * effectiveCopies;

        int renderScale = DEFAULT_RENDER_SCALE;
        int renderW = PRINTER_WIDTH_PX / renderScale;
        int renderH = PRINTER_HEIGHT_PX / renderScale;

        OutputStream out = null;
        Bitmap pageBitmap = null;
        try {
            try {
                pageBitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.RGB_565);
            } catch (OutOfMemoryError oom) {
                System.gc();
                renderScale = FALLBACK_RENDER_SCALE;
                renderW = PRINTER_WIDTH_PX / renderScale;
                renderH = PRINTER_HEIGHT_PX / renderScale;
                pageBitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.RGB_565);
            }

            out = new BufferedOutputStream(new FileOutputStream(outPrnFile), 65536);
            writeJobHeader(out, jobName);
            boolean isFirstOutputPage = true;
            int doneWork = 0;

            for (int c = 0; c < effectiveCopies; c++) {
                for (int p = 0; p < totalPages; p++) {
                    checkCancelled(cancelFlag);
                    notifyEncode(listener, (doneWork * 100) / Math.max(1, totalWork),
                            "Đang ghép & mã hóa trang ảnh " + (p + 1) + "/" + totalPages + "...");

                    Canvas canvas = new Canvas(pageBitmap);
                    canvas.drawColor(Color.WHITE);
                    int margin = (opts.scaleMode == PrintOptions.SCALE_BINDING_WIDE) ? (renderW / 18)
                            : ((opts.scaleMode == PrintOptions.SCALE_FIT_MARGIN) ? (renderW / 80) : 0);
                    int availW = renderW - margin * 2;
                    int availH = renderH - margin * 2;

                    int startImg = p * perPage;
                    int endImg = Math.min(imageFiles.size(), startImg + perPage);
                    int countOnPage = endImg - startImg;

                    for (int k = 0; k < countOnPage; k++) {
                        File imgFile = imageFiles.get(startImg + k);
                        Rect cellRect;
                        int gap = Math.max(renderW / 60, margin);
                        if (perPage == 1) {
                            cellRect = new Rect(margin, margin, margin + availW, margin + availH);
                        } else if (perPage == 2) {
                            int cellH = (availH - gap) / 2;
                            int top = margin + k * (cellH + gap);
                            cellRect = new Rect(margin, top, margin + availW, top + cellH);
                        } else {
                            int cellW = (availW - gap) / 2;
                            int cellH = (availH - gap) / 2;
                            int col = k % 2;
                            int row = k / 2;
                            int left = margin + col * (cellW + gap);
                            int top = margin + row * (cellH + gap);
                            cellRect = new Rect(left, top, left + cellW, top + cellH);
                        }

                        Bitmap src = decodeSampledBitmap(imgFile, cellRect.width(), cellRect.height());
                        if (src != null) {
                            try {
                                boolean shouldRotate = false;
                                if (perPage == 1) {
                                    if (opts.orientation == PrintOptions.ORIENTATION_LANDSCAPE) {
                                        shouldRotate = true;
                                    } else if (opts.orientation == PrintOptions.ORIENTATION_PORTRAIT) {
                                        shouldRotate = false;
                                    } else {
                                        shouldRotate = opts.autoRotate && (src.getWidth() > src.getHeight());
                                    }
                                }
                                drawBitmapInRect(canvas, src, cellRect, shouldRotate, opts.scaleMode);
                                if (opts.nupBorder && perPage > 1) {
                                    Paint borderPaint = new Paint();
                                    borderPaint.setColor(Color.DKGRAY);
                                    borderPaint.setStyle(Paint.Style.STROKE);
                                    borderPaint.setStrokeWidth(Math.max(2f, renderW / 600f));
                                    canvas.drawRect(cellRect, borderPaint);
                                }
                            } finally {
                                src.recycle();
                            }
                        }
                    }

                    encodePageBitmapFast(out, pageBitmap, renderScale, colorMode, isFirstOutputPage, opts, cancelFlag);
                    isFirstOutputPage = false;
                    doneWork++;
                }
            }

            writeJobFooter(out);
            out.flush();
            notifyEncode(listener, 100, "Sẵn sàng gửi máy in (" + totalWork + " trang ảnh)");
        } finally {
            closeQuietly(out);
            if (pageBitmap != null) {
                pageBitmap.recycle();
            }
        }
    }

    public static Bitmap decodeSampledBitmap(File imageFile, int reqWidth, int reqHeight) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            return null;
        }
        int inSampleSize = 1;
        while ((opts.outHeight / inSampleSize) > reqHeight * 2
                || (opts.outWidth / inSampleSize) > reqWidth * 2) {
            inSampleSize *= 2;
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = inSampleSize;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        try {
            return BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
        } catch (OutOfMemoryError oom) {
            System.gc();
            opts.inSampleSize = inSampleSize * 2;
            return BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
        }
    }

    public static Bitmap createTestPageBitmap(PrinterConfig config) {
        Bitmap bmp = Bitmap.createBitmap(RENDER_WIDTH_PX, RENDER_HEIGHT_PX, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);

        Paint borderPaint = new Paint();
        borderPaint.setColor(Color.BLACK);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(6f);
        canvas.drawRect(80, 80, RENDER_WIDTH_PX - 80, 1280, borderPaint);

        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(Color.BLACK);
        titlePaint.setTextSize(88f);
        titlePaint.setFakeBoldText(true);
        canvas.drawText("PrinterOne - Canon G1010 Test", 140, 230, titlePaint);

        Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setColor(Color.BLACK);
        bodyPaint.setTextSize(54f);
        String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        canvas.drawText("Router IP  : " + config.getRouterIp(), 140, 360, bodyPaint);
        canvas.drawText("Protocol   : " + config.getProtocol() + " (Port " + config.getPort() + ")", 140, 450, bodyPaint);
        canvas.drawText("LPR Queue  : " + config.getLprQueue(), 140, 540, bodyPaint);
        canvas.drawText("Print Mode : " + config.getPrintMode(), 140, 630, bodyPaint);
        canvas.drawText("Timestamp  : " + timeStr, 140, 720, bodyPaint);
        canvas.drawText("Status     : Background Spooler + PDF ARGB_8888 Ready!", 140, 850, bodyPaint);

        Paint barPaint = new Paint();
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(Color.CYAN);
        canvas.drawRect(140, 980, 640, 1140, barPaint);
        barPaint.setColor(Color.MAGENTA);
        canvas.drawRect(680, 980, 1180, 1140, barPaint);
        barPaint.setColor(Color.YELLOW);
        canvas.drawRect(1220, 980, 1720, 1140, barPaint);
        barPaint.setColor(Color.BLACK);
        canvas.drawRect(1760, 980, 2260, 1140, barPaint);

        // 8-step Grayscale Calibration Ramp (ported from ESP32-S3 AirPrint test-sheet.ts)
        int[] grays = new int[]{0, 36, 72, 108, 144, 180, 216, 240};
        int gw = 260;
        for (int i = 0; i < grays.length; i++) {
            int g = grays[i];
            barPaint.setColor(Color.rgb(g, g, g));
            int gx = 140 + i * (gw + 8);
            canvas.drawRect(gx, 1180, gx + gw, 1290, barPaint);
            canvas.drawRect(gx, 1180, gx + gw, 1290, borderPaint);
        }

        // Font clarity calibration (7pt .. 18pt at 300 DPI)
        int[] pts = new int[]{7, 9, 11, 14, 18};
        int fy = 1390;
        for (int pt : pts) {
            Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
            fp.setColor(Color.BLACK);
            fp.setTextSize(pt * (300f / 72f));
            canvas.drawText(pt + "pt: PrinterOne Calibration — Kiểm tra độ sắc nét tiếng Việt 0123456789", 140, fy, fp);
            fy += Math.round(pt * (300f / 72f) * 1.45f) + 12;
        }

        return bmp;
    }

    /**
     * Renders plain text / quick notes onto a crisp A4-proportioned bitmap for direct printing.
     */
    public static Bitmap createTextDocumentBitmap(String title, String bodyText) {
        Bitmap bmp = Bitmap.createBitmap(RENDER_WIDTH_PX, RENDER_HEIGHT_PX, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);

        int margin = 160;
        int contentWidth = RENDER_WIDTH_PX - margin * 2;
        int curY = margin;

        if (title != null && !title.trim().isEmpty()) {
            Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            titlePaint.setColor(Color.BLACK);
            titlePaint.setTextSize(78f);
            titlePaint.setFakeBoldText(true);
            canvas.drawText(title.trim(), margin, curY + 78, titlePaint);
            curY += 130;

            Paint divider = new Paint();
            divider.setColor(Color.DKGRAY);
            divider.setStrokeWidth(4f);
            canvas.drawLine(margin, curY, RENDER_WIDTH_PX - margin, curY, divider);
            curY += 60;
        }

        TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.BLACK);
        textPaint.setTextSize(54f);
        String text = (bodyText != null) ? bodyText : "";

        StaticLayout layout = new StaticLayout(
                text, textPaint, contentWidth, Layout.Alignment.ALIGN_NORMAL, 1.35f, 0f, false);
        canvas.save();
        canvas.translate(margin, curY);
        layout.draw(canvas);
        canvas.restore();

        return bmp;
    }

    private static Bitmap fitBitmapToPage(Bitmap src, int targetW, int targetH, PrintOptions opts) {
        if (src.getWidth() == targetW && src.getHeight() == targetH
                && (opts == null || opts.orientation != PrintOptions.ORIENTATION_LANDSCAPE)) {
            return src;
        }
        Bitmap page = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(page);
        canvas.drawColor(Color.WHITE);

        int scaleMode = (opts != null) ? opts.scaleMode : PrintOptions.SCALE_FIT_MARGIN;
        int margin = (scaleMode == PrintOptions.SCALE_BINDING_WIDE) ? (targetW / 18)
                : ((scaleMode == PrintOptions.SCALE_FIT_MARGIN) ? (targetW / 80) : 0);
        Rect rect = new Rect(margin, margin, targetW - margin, targetH - margin);
        boolean rotate;
        if (opts != null && opts.orientation == PrintOptions.ORIENTATION_LANDSCAPE) {
            rotate = true;
        } else if (opts != null && opts.orientation == PrintOptions.ORIENTATION_PORTRAIT) {
            rotate = false;
        } else {
            rotate = (opts == null || opts.autoRotate) && (src.getWidth() > src.getHeight());
        }
        drawBitmapInRect(canvas, src, rect, rotate, scaleMode);
        return page;
    }

    private static void drawBitmapInRect(Canvas canvas, Bitmap src, Rect targetRect, boolean rotate, int scaleMode) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        boolean borderlessFill = (scaleMode == PrintOptions.SCALE_FIT_NO_MARGIN);
        boolean stretchFull = (scaleMode == PrintOptions.SCALE_CROP_FILL);

        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.save();
        canvas.clipRect(targetRect);
        if (rotate) {
            Matrix m = new Matrix();
            m.postRotate(90f);
            m.postTranslate(srcH, 0f);
            if (stretchFull) {
                m.postScale((float) targetRect.width() / srcH, (float) targetRect.height() / srcW);
                m.postTranslate(targetRect.left, targetRect.top);
            } else {
                float scale = borderlessFill
                        ? Math.max((float) targetRect.width() / srcH, (float) targetRect.height() / srcW)
                        : Math.min((float) targetRect.width() / srcH, (float) targetRect.height() / srcW);
                float dstW = srcH * scale;
                float dstH = srcW * scale;
                float left = targetRect.left + (targetRect.width() - dstW) / 2f;
                float top = targetRect.top + (targetRect.height() - dstH) / 2f;
                m.postScale(scale, scale);
                m.postTranslate(left, top);
            }
            canvas.drawBitmap(src, m, paint);
        } else if (stretchFull) {
            canvas.drawBitmap(src, null, targetRect, paint);
        } else {
            float scale = borderlessFill
                    ? Math.max((float) targetRect.width() / srcW, (float) targetRect.height() / srcH)
                    : Math.min((float) targetRect.width() / srcW, (float) targetRect.height() / srcH);
            int dstW = Math.round(srcW * scale);
            int dstH = Math.round(srcH * scale);
            int left = targetRect.left + (targetRect.width() - dstW) / 2;
            int top = targetRect.top + (targetRect.height() - dstH) / 2;
            canvas.drawBitmap(src, null, new Rect(left, top, left + dstW, top + dstH), paint);
        }
        canvas.restore();
    }

    private static void writeJobHeader(OutputStream out, String jobName) throws IOException {
        String safeName = (jobName != null && !jobName.trim().isEmpty())
                ? jobName.replace("]]>", "") : "document";
        String timestamp = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new Date());

        String headerXml = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
                + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\" "
                + "xmlns:vcn=\"http://www.canon.com/ns/cmd/2008/07/canon/\">"
                + "<ivec:contents><ivec:operation>StartJob</ivec:operation>"
                + "<ivec:param_set servicetype=\"print\">"
                + "<ivec:jobID>00000001</ivec:jobID>"
                + "<ivec:bidi>0</ivec:bidi>"
                + "<ivec:jobname><![CDATA[" + safeName + "]]></ivec:jobname>"
                + "<ivec:username><![CDATA[PrinterOne]]></ivec:username>"
                + "<ivec:computername><![CDATA[ANDROID]]></ivec:computername>"
                + "<vcn:host_environment>windows</vcn:host_environment>"
                + "</ivec:param_set></ivec:contents></cmd>"
                + "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
                + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\">"
                + "<ivec:contents><ivec:operation>SetJobConfiguration</ivec:operation>"
                + "<ivec:param_set servicetype=\"print\">"
                + "<ivec:jobID>00000001</ivec:jobID>"
                + "<ivec:datetime>" + timestamp + "</ivec:datetime>"
                + "</ivec:param_set></ivec:contents></cmd>"
                + "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
                + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\" "
                + "xmlns:vcn=\"http://www.canon.com/ns/cmd/2008/07/canon/\">"
                + "<ivec:contents><ivec:operation>VendorCmd</ivec:operation>"
                + "<ivec:param_set servicetype=\"print\">"
                + "<vcn:ijoperation>ModeShift</vcn:ijoperation>"
                + "<vcn:ijmode>1</vcn:ijmode>"
                + "<ivec:jobID>00000001</ivec:jobID>"
                + "</ivec:param_set></ivec:contents></cmd>";

        out.write(headerXml.getBytes(UTF8));
        out.write(new byte[]{0x1B, 0x5B, 0x4B, 0x02, 0x00, 0x00, 0x0F});
    }

    private static void writePageSetup(OutputStream out, boolean colorMode) throws IOException {
        writeEscParen(out, 'T', new byte[]{0x03, 0x04, 0x04});
        writeEscParen(out, 'b', new byte[]{0x01});
        writeEscParen(out, 'c', new byte[]{(byte) (colorMode ? 0x30 : 0x31), 0x00, 0x02});
        writeEscParen(out, 'd', new byte[]{0x02, 0x58, 0x02, 0x58});
        writeEscParen(out, 't', ESC_T_DATA);
        writeEscParen(out, 'p', ESC_P_LOWER_DATA);
        writeEscParen(out, 'P', ESC_P_UPPER_DATA);
        writeEscParen(out, 'l', new byte[]{0x34, 0x00, 0x00});
        writeEscParen(out, 'v', new byte[]{0x00});
        writeEscParen(out, 'w', new byte[]{0x00});
        writeEscParen(out, 'C', new byte[]{(byte) (colorMode ? 0x00 : 0x01)});
        writeEscParen(out, 'q', new byte[]{0x01});
        writeEscParen(out, 'y', new byte[]{0x00, 0x00, 0x00, 0x01});
        writeEscParen(out, 'b', new byte[]{0x01});
        writeEscParen(out, 'I', new byte[]{0x01});
        writeEscParen(out, 'J', new byte[]{BAND_LINES});
    }

    private static void encodePageBitmapFast(OutputStream out, Bitmap bitmap, int renderScale,
                                             boolean colorMode, boolean firstPage,
                                             PrintOptions opts, AtomicBoolean cancelFlag)
            throws IOException {
        if (!firstPage) {
            out.write(new byte[]{0x1B, 0x5B, 0x4B, 0x02, 0x00, 0x00, 0x0F});
        }
        writePageSetup(out, colorMode);

        if (colorMode) {
            writeEscParen(out, 'L', new byte[]{'C', 'M', 'Y', 'K'});
        } else {
            writeEscParen(out, 'L', new byte[]{'K'});
        }

        final int srcW = bitmap.getWidth();
        final int srcH = bitmap.getHeight();

        // High-speed Rust NDK Native Engine path:
        // Runs perceptual color enhancement + Smooth GCR/UCR + Serpentine JJN/FS dithering
        // + PackBits RLE in native Rust memory (10x-30x faster, zero GC pressure).
        if (NativePrintEngine.isAvailable()) {
            final int srcBandRows = BAND_LINES / renderScale;
            final int stripeRows = srcBandRows * 16; // 64 rows @ 300 DPI, 32 rows @ 150 DPI
            final int[] stripePixels = new int[srcW * stripeRows];
            final int dMode = (opts != null) ? opts.ditherMode : PrintOptions.DITHER_FLOYD_STEINBERG;
            final int bright = (opts != null) ? opts.brightness : 0;
            final int dark = (opts != null) ? opts.darkness : 0;
            final int cont = (opts != null) ? opts.contrast : 0;
            final boolean photoEnh = (opts == null) || opts.photoColorEnhance;

            boolean nativeOk = true;
            for (int y = 0; y < srcH; y += stripeRows) {
                checkCancelled(cancelFlag);
                int rows = Math.min(stripeRows, srcH - y);
                bitmap.getPixels(stripePixels, 0, srcW, 0, y, srcW, rows);
                byte[] encoded = NativePrintEngine.encodeCanonStripeOrNull(
                        stripePixels, srcW, rows, PRINTER_WIDTH_PX, renderScale,
                        colorMode, dMode, bright, dark, cont, photoEnh);
                if (encoded == null) {
                    nativeOk = false;
                    break;
                }
                if (encoded.length > 0) {
                    out.write(encoded);
                }
            }
            if (nativeOk) {
                out.write(0x0C); // Form Feed
                return;
            }
        }

        final int[] rowPixels = new int[srcW];
        final int ditherMode = (opts != null) ? opts.ditherMode : PrintOptions.DITHER_FLOYD_STEINBERG;
        final int brightnessOffset = (opts != null) ? (opts.brightness * 255 / 100) : 0; // positive = brighter (less ink)
        final boolean useFloyd = (ditherMode == PrintOptions.DITHER_FLOYD_STEINBERG);

        final int bytes1bpp = PRINTER_WIDTH_PX / 8;
        final int bytes2bpp = PRINTER_WIDTH_PX / 4;

        final int[] toneLut = PrintOptions.buildToneLut(opts.darkness, opts.contrast);
        final byte[][] bandK = new byte[BAND_LINES][bytes1bpp];
        final byte[][] bandC = colorMode ? new byte[BAND_LINES][bytes2bpp] : null;
        final byte[][] bandM = colorMode ? new byte[BAND_LINES][bytes2bpp] : null;
        final byte[][] bandY = colorMode ? new byte[BAND_LINES][bytes1bpp] : null;

        int[] errK = useFloyd ? new int[srcW + 2] : null;
        int[] nextErrK = useFloyd ? new int[srcW + 2] : null;
        int[] errC = (useFloyd && colorMode) ? new int[srcW + 2] : null;
        int[] nextErrC = (useFloyd && colorMode) ? new int[srcW + 2] : null;
        int[] errM = (useFloyd && colorMode) ? new int[srcW + 2] : null;
        int[] nextErrM = (useFloyd && colorMode) ? new int[srcW + 2] : null;
        int[] errY = (useFloyd && colorMode) ? new int[srcW + 2] : null;
        int[] nextErrY = (useFloyd && colorMode) ? new int[srcW + 2] : null;

        int pendingSkipLines = 0;
        final ByteArrayOutputStream blockBuf = new ByteArrayOutputStream(8192);
        final int srcBandRows = BAND_LINES / renderScale; // 4 for scale 2, 2 for scale 4
        final boolean scale4 = (renderScale == 4);

        for (int srcY = 0; srcY < srcH; srcY += srcBandRows) {
            if ((srcY & 31) == 0) {
                checkCancelled(cancelFlag);
            }
            boolean bandHasData = false;

            for (int r = 0; r < BAND_LINES; r++) {
                Arrays.fill(bandK[r], (byte) 0);
                if (colorMode) {
                    Arrays.fill(bandC[r], (byte) 0);
                    Arrays.fill(bandM[r], (byte) 0);
                    Arrays.fill(bandY[r], (byte) 0);
                }
            }

            for (int r = 0; r < srcBandRows; r++) {
                final int y = srcY + r;
                if (y >= srcH) {
                    continue;
                }
                final int outRowStart = r * renderScale;
                final int[] bayerRow = BAYER_4X4[y & 3];

                bitmap.getPixels(rowPixels, 0, srcW, 0, y, srcW, 1);
                if (useFloyd) {
                    Arrays.fill(nextErrK, 0);
                    if (colorMode) {
                        Arrays.fill(nextErrC, 0);
                        Arrays.fill(nextErrM, 0);
                        Arrays.fill(nextErrY, 0);
                    }
                }

                if (!colorMode) {
                    for (int x = 0; x < srcW; x++) {
                        final int px = rowPixels[x];
                        final int exIdx = x + 1;
                        final int ek = useFloyd ? errK[exIdx] : 0;
                        if ((px & 0x00FFFFFF) == 0x00FFFFFF && ek == 0 && brightnessOffset >= 0) {
                            continue;
                        }
                        int rVal = (px >> 16) & 0xFF;
                        int gVal = (px >> 8) & 0xFF;
                        int bVal = px & 0xFF;
                        if (toneLut != null) {
                            rVal = toneLut[rVal];
                            gVal = toneLut[gVal];
                            bVal = toneLut[bVal];
                        }
                        int darkness = 255 - ((77 * rVal + 150 * gVal + 29 * bVal) >> 8) - brightnessOffset;
                        if (darkness < 0) darkness = 0;
                        else if (darkness > 255) darkness = 255;

                        boolean dot;
                        if (useFloyd) {
                            final int val = darkness + (ek >> 4);
                            final int err;
                            if (val >= 128) {
                                dot = true;
                                err = val - 255;
                            } else {
                                dot = false;
                                err = val;
                            }
                            if (err != 0) {
                                errK[exIdx + 1] += err * 7;
                                nextErrK[exIdx - 1] += err * 3;
                                nextErrK[exIdx] += err * 5;
                                nextErrK[exIdx + 1] += err;
                            }
                        } else if (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) {
                            dot = darkness > bayerRow[x & 3];
                        } else {
                            dot = darkness >= 128;
                        }

                        if (dot) {
                            bandHasData = true;
                            write1bppDot(bandK, outRowStart, renderScale, scale4, x);
                        }
                    }
                } else {
                    for (int x = 0; x < srcW; x++) {
                        final int px = rowPixels[x];
                        final int exIdx = x + 1;
                        if ((px & 0x00FFFFFF) == 0x00FFFFFF && brightnessOffset >= 0
                                && (!useFloyd || (errK[exIdx] == 0 && errC[exIdx] == 0
                                && errM[exIdx] == 0 && errY[exIdx] == 0))) {
                            continue;
                        }
                        int rVal = ((px >> 16) & 0xFF) + brightnessOffset;
                        int gVal = ((px >> 8) & 0xFF) + brightnessOffset;
                        int bVal = (px & 0xFF) + brightnessOffset;
                        if (rVal < 0) rVal = 0; else if (rVal > 255) rVal = 255;
                        if (gVal < 0) gVal = 0; else if (gVal > 255) gVal = 255;
                        if (bVal < 0) bVal = 0; else if (bVal > 255) bVal = 255;

                        int cVal = 255 - rVal;
                        int mVal = 255 - gVal;
                        int yVal = 255 - bVal;
                        final int kVal = Math.min(cVal, Math.min(mVal, yVal));
                        if (kVal >= 254) {
                            cVal = 0; mVal = 0; yVal = 0;
                        } else if (kVal > 0) {
                            final int denom = 255 - kVal;
                            cVal = ((cVal - kVal) * 255) / denom;
                            mVal = ((mVal - kVal) * 255) / denom;
                            yVal = ((yVal - kVal) * 255) / denom;
                        }

                        final int thresh = (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) ? bayerRow[x & 3] : 128;

                        // K (1-bit)
                        boolean dotK;
                        if (useFloyd) {
                            int vk = kVal + (errK[exIdx] >> 4);
                            int ek;
                            if (vk >= 128) { dotK = true; ek = vk - 255; }
                            else { dotK = false; ek = vk; }
                            if (ek != 0) {
                                errK[exIdx + 1] += ek * 7;
                                nextErrK[exIdx - 1] += ek * 3;
                                nextErrK[exIdx] += ek * 5;
                                nextErrK[exIdx + 1] += ek;
                            }
                        } else {
                            dotK = (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) ? (kVal > thresh) : (kVal >= 128);
                        }
                        if (dotK) {
                            bandHasData = true;
                            write1bppDot(bandK, outRowStart, renderScale, scale4, x);
                        }

                        // C (2-bit: 0, 1, 2)
                        int dc;
                        if (useFloyd) {
                            int vc = cVal + (errC[exIdx] >> 4);
                            dc = vc >= 170 ? 2 : (vc >= 85 ? 1 : 0);
                            int ec = vc - (dc == 2 ? 255 : (dc == 1 ? 128 : 0));
                            if (ec != 0) {
                                errC[exIdx + 1] += ec * 7;
                                nextErrC[exIdx - 1] += ec * 3;
                                nextErrC[exIdx] += ec * 5;
                                nextErrC[exIdx + 1] += ec;
                            }
                        } else if (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) {
                            dc = cVal > ((thresh >> 1) + 128) ? 2 : (cVal > (thresh >> 1) ? 1 : 0);
                        } else {
                            dc = cVal >= 170 ? 2 : (cVal >= 85 ? 1 : 0);
                        }
                        if (dc > 0) {
                            bandHasData = true;
                            write2bppDot(bandC, outRowStart, renderScale, scale4, x, dc);
                        }

                        // M (2-bit: 0, 1, 2)
                        int dm;
                        if (useFloyd) {
                            int vm = mVal + (errM[exIdx] >> 4);
                            dm = vm >= 170 ? 2 : (vm >= 85 ? 1 : 0);
                            int em = vm - (dm == 2 ? 255 : (dm == 1 ? 128 : 0));
                            if (em != 0) {
                                errM[exIdx + 1] += em * 7;
                                nextErrM[exIdx - 1] += em * 3;
                                nextErrM[exIdx] += em * 5;
                                nextErrM[exIdx + 1] += em;
                            }
                        } else if (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) {
                            dm = mVal > ((thresh >> 1) + 128) ? 2 : (mVal > (thresh >> 1) ? 1 : 0);
                        } else {
                            dm = mVal >= 170 ? 2 : (mVal >= 85 ? 1 : 0);
                        }
                        if (dm > 0) {
                            bandHasData = true;
                            write2bppDot(bandM, outRowStart, renderScale, scale4, x, dm);
                        }

                        // Y (1-bit)
                        boolean dotY;
                        if (useFloyd) {
                            int vy = yVal + (errY[exIdx] >> 4);
                            int ey;
                            if (vy >= 128) { dotY = true; ey = vy - 255; }
                            else { dotY = false; ey = vy; }
                            if (ey != 0) {
                                errY[exIdx + 1] += ey * 7;
                                nextErrY[exIdx - 1] += ey * 3;
                                nextErrY[exIdx] += ey * 5;
                                nextErrY[exIdx + 1] += ey;
                            }
                        } else {
                            dotY = (ditherMode == PrintOptions.DITHER_ORDERED_BAYER) ? (yVal > thresh) : (yVal >= 128);
                        }
                        if (dotY) {
                            bandHasData = true;
                            write1bppDot(bandY, outRowStart, renderScale, scale4, x);
                        }
                    }
                }

                if (useFloyd) {
                    int[] tmp = errK; errK = nextErrK; nextErrK = tmp;
                    if (colorMode) {
                        tmp = errC; errC = nextErrC; nextErrC = tmp;
                        tmp = errM; errM = nextErrM; nextErrM = tmp;
                        tmp = errY; errY = nextErrY; nextErrY = tmp;
                    }
                }
            }

            if (!bandHasData) {
                pendingSkipLines += BAND_LINES;
            } else {
                if (pendingSkipLines > 0) {
                    writeVerticalSkip(out, pendingSkipLines);
                    pendingSkipLines = 0;
                }
                if (colorMode) {
                    writeCompressedBand(out, bandC, blockBuf);
                    writeCompressedBand(out, bandM, blockBuf);
                    writeCompressedBand(out, bandY, blockBuf);
                    writeCompressedBand(out, bandK, blockBuf);
                } else {
                    writeCompressedBand(out, bandK, blockBuf);
                }
            }
        }

        out.write(0x0C); // Form Feed
    }

    private static void write1bppDot(byte[][] band, int outRowStart, int renderScale, boolean scale4, int x) {
        if (!scale4) {
            final int px0 = x << 1;
            final int byteIdx = px0 >> 3;
            final byte mask = (byte) (0x03 << (6 - (px0 & 6)));
            band[outRowStart][byteIdx] |= mask;
            band[outRowStart + 1][byteIdx] |= mask;
        } else {
            final int px0 = x << 2;
            final int byteIdx = px0 >> 3;
            final byte mask = (byte) ((px0 & 4) == 0 ? 0xF0 : 0x0F);
            for (int k = 0; k < renderScale; k++) {
                band[outRowStart + k][byteIdx] |= mask;
            }
        }
    }

    private static void write2bppDot(byte[][] band, int outRowStart, int renderScale, boolean scale4, int x, int level) {
        if (!scale4) {
            final int px0 = x << 1;
            final int bi = px0 >> 2;
            final int pair = (level << 2) | level;
            final byte mask = (byte) ((px0 & 2) == 0 ? (pair << 4) : pair);
            band[outRowStart][bi] |= mask;
            band[outRowStart + 1][bi] |= mask;
        } else {
            final int px0 = x << 2;
            final int bi = px0 >> 2;
            final byte mask = (byte) ((level << 6) | (level << 4) | (level << 2) | level);
            for (int k = 0; k < renderScale; k++) {
                band[outRowStart + k][bi] |= mask;
            }
        }
    }

    private static void writeJobFooter(OutputStream out) throws IOException {
        writeEscParen(out, 'b', new byte[]{0x00});
        out.write(new byte[]{0x1B, 0x40});
        String endJobXml = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>"
                + "<cmd xmlns:ivec=\"http://www.canon.com/ns/cmd/2008/07/common/\">"
                + "<ivec:contents><ivec:operation>EndJob</ivec:operation>"
                + "<ivec:param_set servicetype=\"print\">"
                + "<ivec:jobID>00000001</ivec:jobID>"
                + "</ivec:param_set></ivec:contents></cmd>";
        out.write(endJobXml.getBytes(UTF8));
    }

    private static void writeEscParen(OutputStream out, char cmd, byte[] data) throws IOException {
        int len = data.length;
        out.write(0x1B);
        out.write('(');
        out.write((byte) cmd);
        out.write(len & 0xFF);
        out.write((len >> 8) & 0xFF);
        if (len > 0) {
            out.write(data);
        }
    }

    private static void writeVerticalSkip(OutputStream out, int lines) throws IOException {
        while (lines > 0) {
            int chunk = Math.min(lines, 65535);
            writeEscParen(out, 'e', new byte[]{(byte) ((chunk >> 8) & 0xFF), (byte) (chunk & 0xFF)});
            lines -= chunk;
        }
    }

    private static void writeCompressedBand(OutputStream out, byte[][] bandLines, ByteArrayOutputStream buf)
            throws IOException {
        buf.reset();
        for (int i = 0; i < bandLines.length; i++) {
            byte[] line = bandLines[i];
            int effectiveLen = line.length;
            while (effectiveLen > 0 && line[effectiveLen - 1] == 0) {
                effectiveLen--;
            }
            if (effectiveLen > 0) {
                packBitsCompress(line, effectiveLen, buf);
            }
            buf.write(0x80);
        }
        byte[] compressed = buf.toByteArray();
        writeEscParen(out, 'F', compressed);
    }

    private static void packBitsCompress(byte[] src, int len, ByteArrayOutputStream out) {
        int i = 0;
        while (i < len) {
            int runLen = 1;
            final byte b = src[i];
            while (i + runLen < len && runLen < 128 && src[i + runLen] == b) {
                runLen++;
            }
            if (runLen >= 3) {
                out.write((byte) (257 - runLen));
                out.write(b);
                i += runLen;
            } else {
                int litStart = i;
                int litLen = 0;
                while (i < len && litLen < 128) {
                    if (i + 2 < len && src[i] == src[i + 1] && src[i] == src[i + 2]) {
                        break;
                    }
                    i++;
                    litLen++;
                }
                out.write((byte) (litLen - 1));
                out.write(src, litStart, litLen);
            }
        }
    }

    private static void checkCancelled(AtomicBoolean cancelFlag) throws CancelledException {
        if ((cancelFlag != null && cancelFlag.get()) || Thread.currentThread().isInterrupted()) {
            throw new CancelledException();
        }
    }

    private static void notifyEncode(EncodeProgressListener listener, int percent, String msg) {
        if (listener != null) {
            listener.onEncodeProgress(percent, msg);
        }
    }

    private static void closeQuietly(OutputStream out) {
        if (out != null) {
            try { out.close(); } catch (IOException ignored) {}
        }
    }
}
