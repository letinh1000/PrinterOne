package com.sureshkumar.PrintDemo.services;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Represents a buffered print job managed by PrintJobManager in the background.
 */
public class PrintJob {

    public static final int TYPE_PDF = 1;
    public static final int TYPE_IMAGE = 2;
    public static final int TYPE_MULTI_IMAGE = 3;
    public static final int TYPE_TEXT = 4;
    public static final int TYPE_TEST_PAGE = 5;
    public static final int TYPE_RAW_PRN = 6;

    public static final int STATUS_QUEUED = 0;
    public static final int STATUS_ENCODING = 1;
    public static final int STATUS_SENDING = 2;
    public static final int STATUS_COMPLETED = 3;
    public static final int STATUS_FAILED = 4;
    public static final int STATUS_CANCELLED = 5;

    public interface CompletionCallback {
        void onStarted(PrintJob job);
        void onCompleted(PrintJob job);
        void onFailed(PrintJob job, String error);
        void onCancelled(PrintJob job);
    }

    public final String id;
    public final String title;
    public final int type;
    public final List<File> sourceFiles;
    public final String textTitle;
    public final String textBody;
    public PrinterConfig printerConfig;
    public final PrintOptions options;
    public final long createdAt;
    public final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    public CompletionCallback completionCallback;

    public volatile int status = STATUS_QUEUED;
    public volatile int progress = 0;
    public volatile String statusMessage = "Đang chờ trong hàng đợi...";
    public volatile String errorMessage = null;

    public PrintJob(String id, String title, int type, List<File> sourceFiles,
                    String textTitle, String textBody,
                    PrinterConfig printerConfig, PrintOptions options) {
        this.id = id;
        this.title = (title != null && !title.trim().isEmpty()) ? title.trim() : "Tài liệu";
        this.type = type;
        this.sourceFiles = (sourceFiles != null) ? new ArrayList<File>(sourceFiles) : new ArrayList<File>();
        this.textTitle = textTitle;
        this.textBody = textBody;
        this.printerConfig = printerConfig;
        this.options = (options != null) ? options.copy() : new PrintOptions();
        this.createdAt = System.currentTimeMillis();
    }

    public boolean isActive() {
        return status == STATUS_QUEUED || status == STATUS_ENCODING || status == STATUS_SENDING;
    }

    public boolean isRunning() {
        return status == STATUS_ENCODING || status == STATUS_SENDING;
    }

    public String getStatusLabel() {
        switch (status) {
            case STATUS_QUEUED: return "Đang chờ";
            case STATUS_ENCODING: return "Đang xử lý";
            case STATUS_SENDING: return "Đang gửi";
            case STATUS_COMPLETED: return "Hoàn tất";
            case STATUS_FAILED: return "Lỗi";
            case STATUS_CANCELLED: return "Đã hủy";
            default: return "";
        }
    }

    public void cleanupSourceFiles() {
        for (File f : sourceFiles) {
            if (f != null && f.exists()) {
                try { f.delete(); } catch (Exception ignored) {}
            }
        }
    }
}
