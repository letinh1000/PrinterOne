package com.sureshkumar.PrintDemo.services;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Vietnamese CCCD / CMND (ISO/IEC 7810 ID-1: 85.6 x 54.0 mm) 2-sided composer with
 * automatic content-box detection (ported from ESP32-S3 AirPrint autocrop.ts) and PDF export.
 */
public class IdCardComposer {

    // Exact physical card size (ISO/IEC 7810 ID-1)
    public static final float CARD_WIDTH_MM = 85.6f;
    public static final float CARD_HEIGHT_MM = 54.0f;
    public static final float CARD_ASPECT = CARD_WIDTH_MM / CARD_HEIGHT_MM; // 1.585185

    // A4 physical size in mm and PDF points (72 pt/in)
    private static final float A4_W_MM = 210.0f;
    private static final float A4_H_MM = 297.0f;
    private static final int A4_PT_W = 595;
    private static final int A4_PT_H = 842;

    public static Bitmap autoCropCard(Bitmap src) {
        if (src == null) return null;
        int maxSample = 240;
        float scale = Math.min(1f, (float) maxSample / Math.max(src.getWidth(), src.getHeight()));
        int sw = Math.max(16, Math.round(src.getWidth() * scale));
        int sh = Math.max(16, Math.round(src.getHeight() * scale));
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        try {
            int[] px = new int[sw * sh];
            small.getPixels(px, 0, sw, 0, 0, sw, sh);
            int[] lum = new int[sw * sh];
            int[] sat = new int[sw * sh];
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                lum[i] = (77 * r + 150 * g + 29 * b) >> 8;
                sat[i] = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
            }

            // Median border luminance as background estimate
            int[] border = new int[(sw + sh) * 2];
            int bi = 0;
            for (int x = 0; x < sw; x++) {
                border[bi++] = lum[x];
                border[bi++] = lum[(sh - 1) * sw + x];
            }
            for (int y = 0; y < sh; y++) {
                border[bi++] = lum[y * sw];
                border[bi++] = lum[y * sw + (sw - 1)];
            }
            Arrays.sort(border);
            int bg = border[border.length / 2];

            int[] rows = new int[sh];
            int[] cols = new int[sw];
            for (int y = 0; y < sh; y++) {
                for (int x = 0; x < sw; x++) {
                    int idx = y * sw + x;
                    if (Math.abs(lum[idx] - bg) > 28 || sat[idx] > 40) {
                        rows[y]++;
                        cols[x]++;
                    }
                }
            }

            int[] ys = longestSpan(rows, Math.max(2, Math.round(sw * 0.02f)));
            int[] xs = longestSpan(cols, Math.max(2, Math.round(sh * 0.02f)));
            if (xs == null || ys == null) return src;
            int bw = xs[1] - xs[0] + 1;
            int bh = ys[1] - ys[0] + 1;
            if (bw < sw * 0.15f || bh < sh * 0.15f) return src;

            // Map back to original bitmap and grow to 85.6 : 54.0 aspect ratio
            float x0 = (float) xs[0] / sw * src.getWidth();
            float y0 = (float) ys[0] / sh * src.getHeight();
            float w = (float) bw / sw * src.getWidth();
            float h = (float) bh / sh * src.getHeight();
            float targetAspect = (w >= h) ? CARD_ASPECT : (1f / CARD_ASPECT);
            if (w / h > targetAspect) h = w / targetAspect;
            else w = h * targetAspect;
            float fit = Math.min(1f, Math.min(src.getWidth() / w, src.getHeight() / h));
            w *= fit;
            h *= fit;
            float cx = x0 + ((float) bw / sw * src.getWidth()) / 2f;
            float cy = y0 + ((float) bh / sh * src.getHeight()) / 2f;
            int left = Math.max(0, Math.min(src.getWidth() - Math.round(w), Math.round(cx - w / 2f)));
            int top = Math.max(0, Math.min(src.getHeight() - Math.round(h), Math.round(cy - h / 2f)));
            int cw = Math.max(1, Math.min(src.getWidth() - left, Math.round(w)));
            int ch = Math.max(1, Math.min(src.getHeight() - top, Math.round(h)));
            return Bitmap.createBitmap(src, left, top, cw, ch);
        } catch (Throwable ignored) {
            return src;
        } finally {
            if (small != src) small.recycle();
        }
    }

    private static int[] longestSpan(int[] counts, int minVal) {
        int[] best = null;
        int start = -1, gap = 0;
        int maxGap = Math.max(2, Math.round(counts.length * 0.04f));
        for (int i = 0; i <= counts.length; i++) {
            boolean busy = (i < counts.length) && (counts[i] >= minVal);
            if (busy) {
                if (start < 0) start = i;
                gap = 0;
            } else if (start >= 0 && (++gap > maxGap || i == counts.length)) {
                int end = i - gap;
                if (best == null || (end - start) > (best[1] - best[0])) {
                    best = new int[]{start, end};
                }
                start = -1;
                gap = 0;
            }
        }
        return best;
    }

    public static Bitmap rotateBitmap(Bitmap src, int degrees) {
        if (src == null || (degrees % 360) == 0) return src;
        Matrix m = new Matrix();
        m.postRotate(degrees);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    /**
     * Composes Front & Back CCCD/CMND onto an exact-scale A4 PDF (595 x 842 pt)
     * where each card measures exactly 85.6 x 54.0 mm (242.65 x 153.07 pt).
     */
    public static void composeToA4Pdf(Bitmap front, Bitmap back, boolean autoCrop, int frontRotDeg,
                                      int backRotDeg, boolean drawCutGuide, File outPdfFile) throws IOException {
        PdfDocument doc = new PdfDocument();
        try {
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(A4_PT_W, A4_PT_H, 1).create();
            PdfDocument.Page page = doc.startPage(info);
            Canvas canvas = page.getCanvas();
            canvas.drawColor(Color.WHITE);

            float ptPerMm = A4_PT_W / A4_W_MM; // 2.8333 pt/mm
            float cardW = CARD_WIDTH_MM * ptPerMm;   // ~242.65 pt
            float cardH = CARD_HEIGHT_MM * ptPerMm;  // ~153.07 pt
            float gapPt = 16.0f * ptPerMm;           // 16 mm vertical gap between front & back
            float left = (A4_PT_W - cardW) / 2f;
            float top1 = 36.0f * ptPerMm;            // 36 mm top margin
            float top2 = top1 + cardH + gapPt;

            drawCardInRect(canvas, front, autoCrop, frontRotDeg, new RectF(left, top1, left + cardW, top1 + cardH), drawCutGuide);
            if (back != null) {
                drawCardInRect(canvas, back, autoCrop, backRotDeg, new RectF(left, top2, left + cardW, top2 + cardH), drawCutGuide);
            }

            doc.finishPage(page);
            OutputStream out = new BufferedOutputStream(new FileOutputStream(outPdfFile), 65536);
            try {
                doc.writeTo(out);
                out.flush();
            } finally {
                out.close();
            }
        } finally {
            doc.close();
        }
    }

    private static void drawCardInRect(Canvas canvas, Bitmap raw, boolean autoCrop, int rotDeg,
                                       RectF target, boolean drawCutGuide) {
        if (raw == null) return;
        Bitmap work = raw;
        Bitmap cropped = null;
        Bitmap rotated = null;
        try {
            if (autoCrop) {
                cropped = autoCropCard(work);
                if (cropped != null) work = cropped;
            }
            int effRot = rotDeg;
            // Auto-orient portrait photo of a horizontal ID card to landscape
            if (effRot == 0 && work.getHeight() > work.getWidth()) {
                effRot = 90;
            }
            if ((effRot % 360) != 0) {
                rotated = rotateBitmap(work, effRot);
                if (rotated != null) work = rotated;
            }
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            canvas.save();
            canvas.clipRect(target);
            float scale = Math.max(target.width() / work.getWidth(), target.height() / work.getHeight());
            float dw = work.getWidth() * scale;
            float dh = work.getHeight() * scale;
            float dx = target.left + (target.width() - dw) / 2f;
            float dy = target.top + (target.height() - dh) / 2f;
            canvas.drawBitmap(work, null, new RectF(dx, dy, dx + dw, dy + dh), p);
            canvas.restore();

            if (drawCutGuide) {
                Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
                gp.setColor(0xFF64748B);
                gp.setStyle(Paint.Style.STROKE);
                gp.setStrokeWidth(0.7f);
                gp.setPathEffect(new DashPathEffect(new float[]{4f, 3f}, 0f));
                canvas.drawRect(target, gp);
            }
        } finally {
            if (rotated != null && rotated != raw && rotated != cropped) rotated.recycle();
            if (cropped != null && cropped != raw) cropped.recycle();
        }
    }
}
