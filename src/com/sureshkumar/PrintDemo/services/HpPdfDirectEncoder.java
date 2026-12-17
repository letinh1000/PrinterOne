package com.sureshkumar.PrintDemo.services;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native HP LaserJet / IP Printer encoder (e.g. HP LaserJet Pro M402dw) using HP PJL + Direct PDF 1.7
 * over TCP port 9100 (JetDirect RAW) or LPR port 515.
 * - PDFs with default page selection are wrapped directly in PJL (lossless vector text, ultra-fast).
 * - Filtered PDFs (page range, manual duplex odd/even, reverse) and Images / Quick Text / Test Pages
 *   are rendered cleanly to PDF pages respecting ScaleMode (fit margin, fit edge-to-edge, crop fill).
 */
public class HpPdfDirectEncoder {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    // A4 in PDF points (72 DPI): 595 x 842
    private static final int A4_PT_W = 595;
    private static final int A4_PT_H = 842;

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public static void encodePdfForHp(File pdfFile, File outFile, PrintOptions options, String jobName,
                                      AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        boolean needsPageTransform = opts.fromPage > 1
                || opts.toPage < Integer.MAX_VALUE
                || opts.pageFilter != PrintOptions.PAGE_FILTER_ALL
                || opts.reverseOrder;

        if (!needsPageTransform || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            if (listener != null) {
                listener.onEncodeProgress(40, "Đang đóng gói PDF trực tiếp cho HP LaserJet (PJL)...");
            }
            wrapPdfFileWithPjl(pdfFile, outFile, Math.max(1, opts.copies), jobName);
            if (listener != null) {
                listener.onEncodeProgress(100, "Sẵn sàng gửi PDF trực tiếp tới máy in HP!");
            }
            return;
        }

        // Render selected/reordered pages into a clean PDF, then wrap with PJL
        File tmpPdf = new File(outFile.getParentFile(), "hp_tmp_" + System.currentTimeMillis() + ".pdf");
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        PdfDocument outDoc = new PdfDocument();
        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            int totalPages = renderer.getPageCount();
            if (totalPages <= 0) throw new IOException("Tập tin PDF không có trang nào.");

            int startIdx = Math.max(0, opts.fromPage - 1);
            int endIdx = Math.min(totalPages - 1, opts.toPage - 1);
            if (startIdx > endIdx) { startIdx = 0; endIdx = totalPages - 1; }

            List<Integer> indices = new ArrayList<Integer>();
            for (int i = startIdx; i <= endIdx; i++) {
                int pageNum = i + 1;
                if (opts.pageFilter == PrintOptions.PAGE_FILTER_ODD && (pageNum % 2 == 0)) continue;
                if (opts.pageFilter == PrintOptions.PAGE_FILTER_EVEN && (pageNum % 2 != 0)) continue;
                indices.add(i);
            }
            if (indices.isEmpty()) throw new IOException("Không có trang nào phù hợp bộ lọc trang.");
            if (opts.reverseOrder) Collections.reverse(indices);

            int[] paperPt = PrintOptions.getPaperSizePoints(opts.paperSize);
            int pageW = paperPt[0], pageH = paperPt[1];
            int outPageNum = 1;
            for (int k = 0; k < indices.size(); k++) {
                if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
                int idx = indices.get(k);
                if (listener != null) {
                    listener.onEncodeProgress((k * 90) / Math.max(1, indices.size()),
                            "Đang chuẩn bị trang " + (idx + 1) + "/" + totalPages + " cho HP...");
                }
                PdfRenderer.Page srcPage = renderer.openPage(idx);
                Bitmap bmp = null;
                try {
                    // Render at 216 DPI (3x of 72pt) for crisp HP laser output
                    int rw = Math.max(1, srcPage.getWidth() * 3);
                    int rh = Math.max(1, srcPage.getHeight() * 3);
                    bmp = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    srcPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);

                    PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, outPageNum++).create();
                    PdfDocument.Page pdfPage = outDoc.startPage(info);
                    drawBitmapOnPdfCanvas(pdfPage.getCanvas(), bmp, pageW, pageH, opts);
                    outDoc.finishPage(pdfPage);
                } finally {
                    if (bmp != null) bmp.recycle();
                    srcPage.close();
                }
            }

            OutputStream pdfOut = new BufferedOutputStream(new FileOutputStream(tmpPdf), 65536);
            try {
                outDoc.writeTo(pdfOut);
                pdfOut.flush();
            } finally {
                pdfOut.close();
            }
            wrapPdfFileWithPjl(tmpPdf, outFile, Math.max(1, opts.copies), jobName);
            if (listener != null) {
                listener.onEncodeProgress(100, "Sẵn sàng gửi PDF tới máy in HP (" + indices.size() + " trang)");
            }
        } finally {
            outDoc.close();
            if (renderer != null) try { renderer.close(); } catch (Exception ignored) {}
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) {}
            try { tmpPdf.delete(); } catch (Exception ignored) {}
        }
    }

    public static void encodeBitmapForHp(Bitmap bitmap, File outFile, PrintOptions options, String jobName,
                                         AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        if (bitmap == null) throw new IOException("Ảnh nguồn không hợp lệ.");
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
        if (listener != null) listener.onEncodeProgress(30, "Đang tạo trang PDF cho máy in HP...");

        int[] paperPt = PrintOptions.getPaperSizePoints(opts.paperSize);
        int pageW = paperPt[0], pageH = paperPt[1];
        PdfDocument doc = new PdfDocument();
        File tmpPdf = new File(outFile.getParentFile(), "hp_img_" + System.currentTimeMillis() + ".pdf");
        try {
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, 1).create();
            PdfDocument.Page page = doc.startPage(info);
            drawBitmapOnPdfCanvas(page.getCanvas(), bitmap, pageW, pageH, opts);
            doc.finishPage(page);

            OutputStream pdfOut = new BufferedOutputStream(new FileOutputStream(tmpPdf), 65536);
            try {
                doc.writeTo(pdfOut);
                pdfOut.flush();
            } finally {
                pdfOut.close();
            }
            wrapPdfFileWithPjl(tmpPdf, outFile, Math.max(1, opts.copies), jobName);
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi tới máy in HP!");
        } finally {
            doc.close();
            try { tmpPdf.delete(); } catch (Exception ignored) {}
        }
    }

    public static void encodeImageFilesForHp(List<File> imageFiles, File outFile, PrintOptions options, String jobName,
                                             AtomicBoolean cancelFlag, CanonG1010RasterEncoder.EncodeProgressListener listener)
            throws IOException {
        if (imageFiles == null || imageFiles.isEmpty()) throw new IOException("Không có ảnh nào để in.");
        PrintOptions opts = (options != null) ? options : new PrintOptions();
        int perPage = (opts.photosPerPage == 2 || opts.photosPerPage == 4) ? opts.photosPerPage : 1;
        int totalPages = (imageFiles.size() + perPage - 1) / perPage;

        PdfDocument doc = new PdfDocument();
        File tmpPdf = new File(outFile.getParentFile(), "hp_multi_" + System.currentTimeMillis() + ".pdf");
        try {
            for (int p = 0; p < totalPages; p++) {
                if (cancelFlag != null && cancelFlag.get()) throw new CanonG1010RasterEncoder.CancelledException();
                if (listener != null) {
                    listener.onEncodeProgress((p * 90) / Math.max(1, totalPages),
                            "Đang ghép trang ảnh " + (p + 1) + "/" + totalPages + " cho HP...");
                }
                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(A4_PT_W, A4_PT_H, p + 1).create();
                PdfDocument.Page page = doc.startPage(info);
                Canvas canvas = page.getCanvas();
                canvas.drawColor(Color.WHITE);

                int margin = (opts.scaleMode == PrintOptions.SCALE_BINDING_WIDE) ? 26
                        : ((opts.scaleMode == PrintOptions.SCALE_FIT_MARGIN) ? 10 : 0);
                int availW = A4_PT_W - margin * 2;
                int availH = A4_PT_H - margin * 2;
                int gap = Math.max(10, margin);

                int startImg = p * perPage;
                int endImg = Math.min(imageFiles.size(), startImg + perPage);
                for (int k = 0; k < (endImg - startImg); k++) {
                    Rect cell;
                    if (perPage == 1) {
                        cell = new Rect(margin, margin, margin + availW, margin + availH);
                    } else if (perPage == 2) {
                        int ch = (availH - gap) / 2;
                        int top = margin + k * (ch + gap);
                        cell = new Rect(margin, top, margin + availW, top + ch);
                    } else {
                        int cw = (availW - gap) / 2;
                        int ch = (availH - gap) / 2;
                        int col = k % 2;
                        int row = k / 2;
                        cell = new Rect(margin + col * (cw + gap), margin + row * (ch + gap),
                                margin + col * (cw + gap) + cw, margin + row * (ch + gap) + ch);
                    }
                    Bitmap src = CanonG1010RasterEncoder.decodeSampledBitmap(imageFiles.get(startImg + k), 2000, 2800);
                    if (src != null) {
                        try {
                            boolean rotate = false;
                            if (perPage == 1) {
                                if (opts.orientation == PrintOptions.ORIENTATION_LANDSCAPE) rotate = true;
                                else if (opts.orientation == PrintOptions.ORIENTATION_PORTRAIT) rotate = false;
                                else rotate = opts.autoRotate && (src.getWidth() > src.getHeight());
                            }
                            drawBitmapInCell(canvas, src, cell, rotate, opts.scaleMode);
                            if (opts.nupBorder && perPage > 1) {
                                Paint bp = new Paint();
                                bp.setColor(Color.DKGRAY);
                                bp.setStyle(Paint.Style.STROKE);
                                bp.setStrokeWidth(0.8f);
                                canvas.drawRect(cell, bp);
                            }
                        } finally {
                            src.recycle();
                        }
                    }
                }
                doc.finishPage(page);
            }

            OutputStream pdfOut = new BufferedOutputStream(new FileOutputStream(tmpPdf), 65536);
            try {
                doc.writeTo(pdfOut);
                pdfOut.flush();
            } finally {
                pdfOut.close();
            }
            wrapPdfFileWithPjl(tmpPdf, outFile, Math.max(1, opts.copies), jobName);
            if (listener != null) listener.onEncodeProgress(100, "Sẵn sàng gửi tới máy in HP (" + totalPages + " trang)");
        } finally {
            doc.close();
            try { tmpPdf.delete(); } catch (Exception ignored) {}
        }
    }

    private static void drawBitmapOnPdfCanvas(Canvas canvas, Bitmap src, int pageW, int pageH, PrintOptions opts) {
        canvas.drawColor(Color.WHITE);
        int margin = (opts.scaleMode == PrintOptions.SCALE_BINDING_WIDE) ? 26
                : ((opts.scaleMode == PrintOptions.SCALE_FIT_MARGIN) ? 10 : 0);
        Rect rect = new Rect(margin, margin, pageW - margin, pageH - margin);
        boolean rotate;
        if (opts.orientation == PrintOptions.ORIENTATION_LANDSCAPE) rotate = true;
        else if (opts.orientation == PrintOptions.ORIENTATION_PORTRAIT) rotate = false;
        else rotate = opts.autoRotate && (src.getWidth() > src.getHeight());
        drawBitmapInCell(canvas, src, rect, rotate, opts.scaleMode);
    }

    private static void drawBitmapInCell(Canvas canvas, Bitmap src, Rect target, boolean rotate, int scaleMode) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        boolean borderlessFill = (scaleMode == PrintOptions.SCALE_FIT_NO_MARGIN);
        boolean stretchFull = (scaleMode == PrintOptions.SCALE_CROP_FILL);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.save();
        canvas.clipRect(target);
        if (rotate) {
            Matrix m = new Matrix();
            m.postRotate(90f);
            m.postTranslate(srcH, 0f);
            if (stretchFull) {
                m.postScale((float) target.width() / srcH, (float) target.height() / srcW);
                m.postTranslate(target.left, target.top);
            } else {
                float scale = borderlessFill
                        ? Math.max((float) target.width() / srcH, (float) target.height() / srcW)
                        : Math.min((float) target.width() / srcH, (float) target.height() / srcW);
                float dstW = srcH * scale;
                float dstH = srcW * scale;
                float left = target.left + (target.width() - dstW) / 2f;
                float top = target.top + (target.height() - dstH) / 2f;
                m.postScale(scale, scale);
                m.postTranslate(left, top);
            }
            canvas.drawBitmap(src, m, paint);
        } else if (stretchFull) {
            canvas.drawBitmap(src, null, target, paint);
        } else {
            float scale = borderlessFill
                    ? Math.max((float) target.width() / srcW, (float) target.height() / srcH)
                    : Math.min((float) target.width() / srcW, (float) target.height() / srcH);
            int dstW = Math.round(srcW * scale);
            int dstH = Math.round(srcH * scale);
            int left = target.left + (target.width() - dstW) / 2;
            int top = target.top + (target.height() - dstH) / 2;
            canvas.drawBitmap(src, null, new Rect(left, top, left + dstW, top + dstH), paint);
        }
        canvas.restore();
    }

    private static void wrapPdfFileWithPjl(File pdfFile, File outFile, int copies, String jobName) throws IOException {
        String safeJob = (jobName != null && !jobName.trim().isEmpty())
                ? jobName.replace("\"", "").replace("\r", "").replace("\n", "")
                : "PrinterOne";
        if (safeJob.length() > 40) safeJob = safeJob.substring(0, 40);

        String pjlHeader = "\u001B%-12345X@PJL JOB NAME=\"" + safeJob + "\"\r\n"
                + "@PJL SET COPIES=" + Math.max(1, copies) + "\r\n"
                + "@PJL ENTER LANGUAGE=PDF\r\n";
        String pjlFooter = "\r\n\u001B%-12345X@PJL EOJ NAME=\"" + safeJob + "\"\r\n\u001B%-12345X";

        InputStream in = null;
        OutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(pdfFile), 65536);
            out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
            out.write(pjlHeader.getBytes(UTF8));
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.write(pjlFooter.getBytes(UTF8));
            out.flush();
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
    }
}
