package com.sureshkumar.PrintDemo.services;

import java.io.Serializable;

/**
 * Print job options inspired by NetPrinter and Android's native Print UI:
 * paper size, orientation, copies, page range, manual duplex (odd/even),
 * reverse order, scaling/margins, dithering algorithm, brightness, and fast DPI mode.
 */
public class PrintOptions implements Serializable {
    public static final int DITHER_FLOYD_STEINBERG = 0;
    public static final int DITHER_ORDERED_BAYER = 1;
    public static final int DITHER_THRESHOLD = 2;
    public static final int DITHER_PHOTO_JJN = 3; // Rust 12-neighbor Jarvis-Judice-Ninke + Smooth GCR

    public static final int ORIENTATION_AUTO = 0;
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_LANDSCAPE = 2;

    public static final int PAGE_FILTER_ALL = 0;
    public static final int PAGE_FILTER_ODD = 1;   // Manual duplex pass 1 (1, 3, 5...)
    public static final int PAGE_FILTER_EVEN = 2;  // Manual duplex pass 2 (2, 4, 6...)

    public static final int SCALE_FIT_MARGIN = 0;      // Fit inside paper with thin margin (no crop)
    public static final int SCALE_FIT_NO_MARGIN = 1;   // Edge-to-edge full bleed (Math.max)
    public static final int SCALE_FILL_PAGE = SCALE_FIT_NO_MARGIN; // Backward-compatible alias
    public static final int SCALE_CROP_FILL = 2;       // Stretch-fill 100% no crop
    public static final int SCALE_BINDING_WIDE = 3;    // Wide binding margin (+8mm left & safe border)

    public static final String PAPER_A4 = "ISO_A4";
    public static final String PAPER_A5 = "ISO_A5";
    public static final String PAPER_A6 = "ISO_A6";
    public static final String PAPER_B5 = "JIS_B5";
    public static final String PAPER_LETTER = "NA_LETTER";
    public static final String PAPER_LEGAL = "NA_LEGAL";
    public static final String PAPER_EXECUTIVE = "NA_EXECUTIVE";
    public static final String PAPER_16K = "PRC_16K";
    public static final String PAPER_ENV_DL = "ENV_DL";
    public static final String PAPER_ENV_C5 = "ENV_C5";
    public static final String PAPER_ENV_10 = "ENV_10";
    public static final String PAPER_ENV_MONARCH = "ENV_MONARCH";
    public static final String PAPER_INDEX_3X5 = "INDEX_3X5";
    public static final String PAPER_4X6 = "PHOTO_4X6";

    public static final String[] ALL_PAPER_CODES = new String[]{
            PAPER_A4, PAPER_A5, PAPER_A6, PAPER_B5,
            PAPER_LETTER, PAPER_LEGAL, PAPER_EXECUTIVE, PAPER_16K,
            PAPER_ENV_DL, PAPER_ENV_C5, PAPER_ENV_10, PAPER_ENV_MONARCH,
            PAPER_INDEX_3X5, PAPER_4X6
    };

    public static final String[] ALL_PAPER_LABELS = new String[]{
            "A4 (210 × 297 mm)", "A5 (148 × 210 mm)", "A6 (105 × 148 mm)", "B5 JIS (182 × 257 mm)",
            "Letter (216 × 279 mm)", "Legal (216 × 356 mm)", "Executive (184 × 267 mm)", "16K (146 × 215 mm)",
            "Phong bì DL (110 × 220 mm)", "Phong bì C5 (162 × 229 mm)", "Phong bì #10 (105 × 241 mm)",
            "Phong bì Monarch (98 × 191 mm)", "Thẻ 3×5\" (76 × 127 mm)", "Ảnh 4×6\" (102 × 152 mm)"
    };

    public int copies = 1;
    public int fromPage = 1;
    public int toPage = Integer.MAX_VALUE;
    public int pageFilter = PAGE_FILTER_ALL;
    public boolean reverseOrder = false;
    public int ditherMode = DITHER_FLOYD_STEINBERG;
    public int brightness = 0;  // -40 to +40
    public int darkness = 0;    // -30 (lighter) to +30 (darker ink, preserves pure white 255)
    public int contrast = 0;    // -30 to +30 (sharpens faded receipts/scans)
    public boolean autoRotate = true;
    public int orientation = ORIENTATION_AUTO;
    public int scaleMode = SCALE_FIT_MARGIN;
    public String paperSize = PAPER_A4;
    public int photosPerPage = 1; // 1, 2, or 4 (N-up)
    public boolean nupBorder = false; // Draw thin frame border around each N-up cell
    public boolean fastLowMemMode = false; // true = 150 DPI (4x scale), false = 300 DPI (2x scale)
    public boolean photoColorEnhance = false; // Enabled automatically when DITHER_PHOTO_JJN is chosen

    public PrintOptions() {
    }

    public PrintOptions copy() {
        PrintOptions o = new PrintOptions();
        o.copies = this.copies;
        o.fromPage = this.fromPage;
        o.toPage = this.toPage;
        o.pageFilter = this.pageFilter;
        o.reverseOrder = this.reverseOrder;
        o.ditherMode = this.ditherMode;
        o.brightness = this.brightness;
        o.darkness = this.darkness;
        o.contrast = this.contrast;
        o.autoRotate = this.autoRotate;
        o.orientation = this.orientation;
        o.scaleMode = this.scaleMode;
        o.paperSize = this.paperSize;
        o.photosPerPage = this.photosPerPage;
        o.nupBorder = this.nupBorder;
        o.fastLowMemMode = this.fastLowMemMode;
        o.photoColorEnhance = this.photoColorEnhance;
        return o;
    }

    /**
     * Returns [widthPt, heightPt] in 72 DPI PostScript points for the selected paper size.
     */
    public static int[] getPaperSizePoints(String paperCode) {
        if (PAPER_A5.equals(paperCode)) return new int[]{420, 595};
        if (PAPER_A6.equals(paperCode)) return new int[]{298, 420};
        if (PAPER_B5.equals(paperCode)) return new int[]{516, 729};
        if (PAPER_LETTER.equals(paperCode)) return new int[]{612, 792};
        if (PAPER_LEGAL.equals(paperCode)) return new int[]{612, 1008};
        if (PAPER_EXECUTIVE.equals(paperCode)) return new int[]{522, 756};
        if (PAPER_16K.equals(paperCode)) return new int[]{414, 609};
        if (PAPER_ENV_DL.equals(paperCode)) return new int[]{312, 624};
        if (PAPER_ENV_C5.equals(paperCode)) return new int[]{459, 649};
        if (PAPER_ENV_10.equals(paperCode)) return new int[]{297, 684};
        if (PAPER_ENV_MONARCH.equals(paperCode)) return new int[]{279, 540};
        if (PAPER_INDEX_3X5.equals(paperCode)) return new int[]{216, 360};
        if (PAPER_4X6.equals(paperCode)) return new int[]{288, 432};
        return new int[]{595, 842}; // ISO A4 default
    }

    /**
     * Builds a 256-entry tone LUT (ported from ESP32-S3 AirPrint print-options.ts).
     * Keeps pure white (255) untouched so page backgrounds never fog gray.
     */
    public static int[] buildToneLut(int darkness, int contrast) {
        int d = Math.max(-30, Math.min(30, darkness));
        int c = Math.max(-30, Math.min(30, contrast));
        if (d == 0 && c == 0) return null;
        int[] lut = new int[256];
        double slope = 1.0 + (c / 45.0);
        double shift = -d * 2.2;
        for (int i = 0; i < 255; i++) {
            int v = (int) Math.round((i - 128) * slope + 128 + shift);
            lut[i] = Math.max(0, Math.min(255, v));
        }
        lut[255] = 255;
        return lut;
    }

    public static String getDitherName(int mode) {
        if (mode == DITHER_ORDERED_BAYER) return "Ordered Bayer (Nhanh)";
        if (mode == DITHER_THRESHOLD) return "Threshold (Văn bản sắc nét)";
        if (mode == DITHER_PHOTO_JJN) return "In ảnh màu sáng đẹp (Rust Clean UCR + Gamma)";
        return "Mặc định (Floyd-Steinberg chuẩn)";
    }

    public static String getPageFilterName(int filter) {
        if (filter == PAGE_FILTER_ODD) return "Chỉ trang lẻ (In 2 mặt - Lượt 1)";
        if (filter == PAGE_FILTER_EVEN) return "Chỉ trang chẵn (In 2 mặt - Lượt 2)";
        return "Tất cả các trang (1 mặt)";
    }

    public static String getScaleModeName(int mode) {
        if (mode == SCALE_FIT_NO_MARGIN) return "Sát mép tràn viền (Khóa tỉ lệ, phủ kín 100%)";
        if (mode == SCALE_CROP_FILL) return "Tràn viền không cắt ảnh (Khóa tỉ lệ, 0 lề)";
        if (mode == SCALE_BINDING_WIDE) return "Lề rộng +8 mm (Đóng gáy tài liệu, khóa tỉ lệ)";
        return "Vừa khổ giấy có lề (Khóa tỉ lệ, không cắt)";
    }
}
