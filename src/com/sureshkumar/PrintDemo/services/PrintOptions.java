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

    public static final int ORIENTATION_AUTO = 0;
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_LANDSCAPE = 2;

    public static final int PAGE_FILTER_ALL = 0;
    public static final int PAGE_FILTER_ODD = 1;   // Manual duplex pass 1 (1, 3, 5...)
    public static final int PAGE_FILTER_EVEN = 2;  // Manual duplex pass 2 (2, 4, 6...)

    public static final int SCALE_FIT_MARGIN = 0;      // Fit inside paper with safe margin (no crop)
    public static final int SCALE_FIT_NO_MARGIN = 1;   // Fit inside paper edge-to-edge (no crop)
    public static final int SCALE_FILL_PAGE = SCALE_FIT_NO_MARGIN; // Backward-compatible alias
    public static final int SCALE_CROP_FILL = 2;       // Center-crop to fill 100% of paper

    public static final String PAPER_A4 = "ISO_A4";
    public static final String PAPER_A5 = "ISO_A5";
    public static final String PAPER_LETTER = "NA_LETTER";
    public static final String PAPER_4X6 = "PHOTO_4X6";

    public int copies = 1;
    public int fromPage = 1;
    public int toPage = Integer.MAX_VALUE;
    public int pageFilter = PAGE_FILTER_ALL;
    public boolean reverseOrder = false;
    public int ditherMode = DITHER_FLOYD_STEINBERG;
    public int brightness = 0; // -40 to +40
    public boolean autoRotate = true;
    public int orientation = ORIENTATION_AUTO;
    public int scaleMode = SCALE_FIT_MARGIN;
    public String paperSize = PAPER_A4;
    public int photosPerPage = 1; // 1, 2, or 4
    public boolean fastLowMemMode = false; // true = 150 DPI (4x scale), false = 300 DPI (2x scale)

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
        o.autoRotate = this.autoRotate;
        o.orientation = this.orientation;
        o.scaleMode = this.scaleMode;
        o.paperSize = this.paperSize;
        o.photosPerPage = this.photosPerPage;
        o.fastLowMemMode = this.fastLowMemMode;
        return o;
    }

    public static String getDitherName(int mode) {
        if (mode == DITHER_ORDERED_BAYER) return "Ordered Bayer (Nhanh)";
        if (mode == DITHER_THRESHOLD) return "Threshold (Văn bản sắc nét)";
        return "Floyd-Steinberg (Mịn nhất)";
    }

    public static String getPageFilterName(int filter) {
        if (filter == PAGE_FILTER_ODD) return "Chỉ trang lẻ (In 2 mặt - Lượt 1)";
        if (filter == PAGE_FILTER_EVEN) return "Chỉ trang chẵn (In 2 mặt - Lượt 2)";
        return "Tất cả các trang (1 mặt)";
    }

    public static String getScaleModeName(int mode) {
        if (mode == SCALE_FIT_NO_MARGIN) return "Sát mép tràn viền (Phủ kín 100% khổ giấy)";
        if (mode == SCALE_CROP_FILL) return "Khít tràn viền không cắt (Đầy 100% khổ giấy)";
        return "Vừa khổ giấy (Không cắt ảnh, đúng tỉ lệ)";
    }
}
