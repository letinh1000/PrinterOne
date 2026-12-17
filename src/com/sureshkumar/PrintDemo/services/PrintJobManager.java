package com.sureshkumar.PrintDemo.services;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.sureshkumar.PrintDemo.kotlin.PrintWorkflowCoordinator;
import com.sureshkumar.PrintDemo.kotlin.UniversalDriverEncoder;
import com.sureshkumar.PrintDemo.nativecore.HeavyFileInfo;

/**
 * Singleton disk-buffered background print spooler & queue manager.
 * Allows the UI to remain 100% responsive while large PDFs/photos are buffered,
 * rasterized, and streamed to the network printer sequentially in the background.
 */
public class PrintJobManager {

    public interface QueueListener {
        void onQueueUpdated(List<PrintJob> jobs, PrintJob activeJob, int pendingCount);
        void onJobFinished(PrintJob job);
    }

    private static final int MAX_HISTORY = 20;
    private static volatile PrintJobManager sInstance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService printExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(2);
    private final List<PrintJob> jobs = Collections.synchronizedList(new ArrayList<PrintJob>());
    private final CopyOnWriteArrayList<QueueListener> listeners = new CopyOnWriteArrayList<QueueListener>();
    private final AtomicInteger idCounter = new AtomicInteger(1);

    private PrintJobManager() {
    }

    public static PrintJobManager getInstance() {
        if (sInstance == null) {
            synchronized (PrintJobManager.class) {
                if (sInstance == null) {
                    sInstance = new PrintJobManager();
                }
            }
        }
        return sInstance;
    }

    public void addListener(QueueListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
            notifyQueueUpdated();
        }
    }

    public void removeListener(QueueListener listener) {
        listeners.remove(listener);
    }

    public File getSpoolDir(Context context) {
        File dir = new File(context.getApplicationContext().getCacheDir(), "print_spool");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public List<PrintJob> getJobsSnapshot() {
        synchronized (jobs) {
            return new ArrayList<PrintJob>(jobs);
        }
    }

    public PrintJob getActiveJob() {
        synchronized (jobs) {
            for (PrintJob j : jobs) {
                if (j.isRunning()) return j;
            }
            for (PrintJob j : jobs) {
                if (j.status == PrintJob.STATUS_QUEUED) return j;
            }
        }
        return null;
    }

    public int getPendingCount() {
        int count = 0;
        synchronized (jobs) {
            for (PrintJob j : jobs) {
                if (j.isActive()) count++;
            }
        }
        return count;
    }

    /**
     * Copies a URI to spool cache on a background thread and enqueues it as a PrintJob.
     */
    public void enqueueUri(final Context context, final Uri uri, final PrinterConfig config,
                           final PrintOptions options) {
        final Context appCtx = context.getApplicationContext();
        final String displayName = resolveDisplayName(appCtx, uri);
        final String mimeType = appCtx.getContentResolver().getType(uri);
        final String ext = resolveExtension(displayName, mimeType);
        final String jobId = nextJobId();

        ioExecutor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    File spoolFile = copyUriToSpool(appCtx, uri, "src_" + jobId + (ext.isEmpty() ? ".bin" : "." + ext));
                    int type = detectJobType(spoolFile, ext, mimeType, config);
                    List<File> files = new ArrayList<File>();
                    files.add(spoolFile);
                    PrintJob job = new PrintJob(jobId, displayName, type, files, null, null, config, options);
                    enqueueJobInternal(appCtx, job);
                } catch (Exception e) {
                    PrintJob failedJob = new PrintJob(jobId, displayName, PrintJob.TYPE_PDF, null, null, null, config, options);
                    failedJob.status = PrintJob.STATUS_FAILED;
                    failedJob.errorMessage = "Không đọc được file: " + e.getMessage();
                    failedJob.statusMessage = failedJob.errorMessage;
                    addJobToList(failedJob);
                    notifyQueueUpdated();
                    notifyJobFinished(failedJob);
                }
            }
        });
    }

    /**
     * Enqueues a local spool file directly (e.g., already copied for preview or from Android PrintService).
     */
    public PrintJob enqueueSpoolFile(Context context, File spoolFile, String displayName, int jobType,
                                     PrinterConfig config, PrintOptions options,
                                     PrintJob.CompletionCallback completionCallback) {
        Context appCtx = context.getApplicationContext();
        String jobId = nextJobId();
        List<File> files = new ArrayList<File>();
        files.add(spoolFile);
        PrintJob job = new PrintJob(jobId, displayName, jobType, files, null, null, config, options);
        job.completionCallback = completionCallback;
        enqueueJobInternal(appCtx, job);
        return job;
    }

    /**
     * Copies multiple image URIs to spool cache and enqueues them as a single multi-photo job.
     */
    public void enqueueMultipleImages(final Context context, final List<Uri> uris, final PrinterConfig config,
                                      final PrintOptions options) {
        if (uris == null || uris.isEmpty()) return;
        if (uris.size() == 1) {
            enqueueUri(context, uris.get(0), config, options);
            return;
        }
        final Context appCtx = context.getApplicationContext();
        final String jobId = nextJobId();
        final String title = "Album " + uris.size() + " ảnh";

        ioExecutor.submit(new Runnable() {
            @Override
            public void run() {
                List<File> files = new ArrayList<File>();
                try {
                    for (int i = 0; i < uris.size(); i++) {
                        Uri u = uris.get(i);
                        File f = copyUriToSpool(appCtx, u, "img_" + jobId + "_" + i + ".img");
                        files.add(f);
                    }
                    PrintJob job = new PrintJob(jobId, title, PrintJob.TYPE_MULTI_IMAGE, files, null, null, config, options);
                    enqueueJobInternal(appCtx, job);
                } catch (Exception e) {
                    for (File f : files) {
                        try { f.delete(); } catch (Exception ignored) {}
                    }
                    PrintJob failedJob = new PrintJob(jobId, title, PrintJob.TYPE_MULTI_IMAGE, null, null, null, config, options);
                    failedJob.status = PrintJob.STATUS_FAILED;
                    failedJob.errorMessage = "Không đọc được ảnh: " + e.getMessage();
                    failedJob.statusMessage = failedJob.errorMessage;
                    addJobToList(failedJob);
                    notifyQueueUpdated();
                    notifyJobFinished(failedJob);
                }
            }
        });
    }

    public PrintJob enqueueText(Context context, String title, String body,
                                PrinterConfig config, PrintOptions options) {
        Context appCtx = context.getApplicationContext();
        String jobName = (title != null && !title.trim().isEmpty()) ? title.trim() : "Ghi chú nhanh";
        PrintJob job = new PrintJob(nextJobId(), jobName, PrintJob.TYPE_TEXT, null, title, body, config, options);
        enqueueJobInternal(appCtx, job);
        return job;
    }

    public PrintJob enqueueTestPage(Context context, PrinterConfig config) {
        Context appCtx = context.getApplicationContext();
        PrintJob job = new PrintJob(nextJobId(), "Trang in thử (Test Page)", PrintJob.TYPE_TEST_PAGE, null, null, null, config, new PrintOptions());
        enqueueJobInternal(appCtx, job);
        return job;
    }

    public void cancelJob(String jobId) {
        synchronized (jobs) {
            for (PrintJob j : jobs) {
                if (j.id.equals(jobId) && j.isActive()) {
                    j.cancelFlag.set(true);
                    if (j.status == PrintJob.STATUS_QUEUED) {
                        j.status = PrintJob.STATUS_CANCELLED;
                        j.statusMessage = "Đã hủy trong hàng đợi";
                        j.cleanupSourceFiles();
                        if (j.completionCallback != null) {
                            j.completionCallback.onCancelled(j);
                        }
                        notifyJobFinished(j);
                    } else {
                        j.statusMessage = "Đang hủy...";
                    }
                    break;
                }
            }
        }
        notifyQueueUpdated();
    }

    public void cancelAll() {
        synchronized (jobs) {
            for (PrintJob j : jobs) {
                if (j.isActive()) {
                    j.cancelFlag.set(true);
                    if (j.status == PrintJob.STATUS_QUEUED) {
                        j.status = PrintJob.STATUS_CANCELLED;
                        j.statusMessage = "Đã hủy";
                        j.cleanupSourceFiles();
                        if (j.completionCallback != null) {
                            j.completionCallback.onCancelled(j);
                        }
                    }
                }
            }
        }
        notifyQueueUpdated();
    }

    public boolean retryJob(Context context, String jobId) {
        PrintJob target = null;
        synchronized (jobs) {
            for (PrintJob j : jobs) {
                if (j.id.equals(jobId) && j.status == PrintJob.STATUS_FAILED) {
                    target = j;
                    break;
                }
            }
        }
        if (target == null) return false;

        // Verify source files still exist if needed
        if (target.type != PrintJob.TYPE_TEXT && target.type != PrintJob.TYPE_TEST_PAGE) {
            if (target.sourceFiles.isEmpty()) return false;
            for (File f : target.sourceFiles) {
                if (f == null || !f.exists()) return false;
            }
        }

        // Refresh router IP/protocol/port from latest active printer profile while preserving job's color mode
        PrinterProfile activeProfile = PrinterProfile.getActive(context);
        if (activeProfile != null) {
            String prevMode = target.printerConfig.getPrintMode();
            PrinterConfig updated = activeProfile.toPrinterConfig();
            if (prevMode != null) updated.setPrintMode(prevMode);
            target.printerConfig = updated;
        }

        target.cancelFlag.set(false);
        target.status = PrintJob.STATUS_QUEUED;
        target.progress = 0;
        target.errorMessage = null;
        target.statusMessage = "Đang chờ in lại...";
        notifyQueueUpdated();
        startSpoolerService(context.getApplicationContext());
        submitToExecutor(context.getApplicationContext(), target);
        return true;
    }

    public void clearFinished() {
        synchronized (jobs) {
            Iterator<PrintJob> it = jobs.iterator();
            while (it.hasNext()) {
                PrintJob j = it.next();
                if (!j.isActive()) {
                    j.cleanupSourceFiles();
                    it.remove();
                }
            }
        }
        notifyQueueUpdated();
    }

    private void enqueueJobInternal(final Context appCtx, final PrintJob job) {
        addJobToList(job);
        notifyQueueUpdated();
        startSpoolerService(appCtx);
        submitToExecutor(appCtx, job);
    }

    private void addJobToList(PrintJob job) {
        synchronized (jobs) {
            jobs.add(0, job);
            // Trim old finished jobs beyond MAX_HISTORY
            int finishedCount = 0;
            for (int i = jobs.size() - 1; i >= 0; i--) {
                if (!jobs.get(i).isActive()) {
                    finishedCount++;
                    if (finishedCount > MAX_HISTORY) {
                        jobs.get(i).cleanupSourceFiles();
                        jobs.remove(i);
                    }
                }
            }
        }
    }

    private void submitToExecutor(final Context appCtx, final PrintJob job) {
        printExecutor.submit(new Runnable() {
            @Override
            public void run() {
                if (job.cancelFlag.get() || job.status == PrintJob.STATUS_CANCELLED) {
                    return;
                }
                executeJob(appCtx, job);
            }
        });
    }

    private void executeJob(Context appCtx, final PrintJob job) {
        File tempPrn = null;
        PowerManager.WakeLock wakeLock = null;
        WifiManager.WifiLock wifiLock = null;
        try {
            try {
                PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrinterOne:PrintJob");
                    wakeLock.acquire(10 * 60 * 1000L);
                }
                WifiManager wm = (WifiManager) appCtx.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PrinterOne:WifiPrint");
                    wifiLock.acquire();
                }
            } catch (Exception ignored) {}

            job.status = PrintJob.STATUS_ENCODING;
            job.progress = 2;
            job.statusMessage = "Bắt đầu xử lý " + job.title + "...";
            if (job.completionCallback != null) {
                job.completionCallback.onStarted(job);
            }
            notifyQueueUpdated();

            // Re-verify magic bytes & heavy file stats via Rust zero-OOM streaming inspector
            int effectiveType = job.type;
            if ((effectiveType == PrintJob.TYPE_IMAGE || effectiveType == PrintJob.TYPE_PDF)
                    && !job.sourceFiles.isEmpty() && !job.printerConfig.isRawPassthrough()) {
                HeavyFileInfo heavyInfo = PrintWorkflowCoordinator.inspectIncomingFile(job.sourceFiles.get(0));
                if ("PDF".equals(heavyInfo.getDetectedType())) {
                    effectiveType = PrintJob.TYPE_PDF;
                    if (heavyInfo.isHeavyPdf()) {
                        job.options.fastLowMemMode = true;
                        job.statusMessage = "PDF nặng (" + PrintWorkflowCoordinator.formatFileSizeMb(heavyInfo.getSizeBytes())
                                + ") — bật luồng tối ưu RAM...";
                        notifyQueueUpdated();
                    }
                } else if ("PRN".equals(heavyInfo.getDetectedType())) {
                    effectiveType = PrintJob.TYPE_RAW_PRN;
                } else {
                    int sniffed = sniffFileMagicType(job.sourceFiles.get(0));
                    if (sniffed == PrintJob.TYPE_PDF) {
                        effectiveType = PrintJob.TYPE_PDF;
                    } else if (sniffed == PrintJob.TYPE_RAW_PRN) {
                        effectiveType = PrintJob.TYPE_RAW_PRN;
                    }
                }
            }

            // Large PDF Streaming Pipeline for Canon G1010:
            // Auto-enables 150 DPI fast mode (>10 pages or >12MB) and streams 4-page batches
            // concurrently (Encoder thread || Network sender thread) so page 1 prints in ~2-3s!
            if (effectiveType == PrintJob.TYPE_PDF
                    && !job.printerConfig.isRawPassthrough()
                    && !job.printerConfig.isHpPdfDirect()
                    && job.printerConfig.getUniversalRustDriverId() == 0
                    && !job.printerConfig.isThermalTspl()
                    && !job.printerConfig.isThermalEscPos()
                    && !job.sourceFiles.isEmpty()) {
                File pdfFile = job.sourceFiles.get(0);
                int totalPdfPages = CanonG1010RasterEncoder.getPdfPageCount(pdfFile);
                int startP = Math.max(1, job.options.fromPage);
                int endP = (totalPdfPages > 0) ? Math.min(totalPdfPages, job.options.toPage) : totalPdfPages;
                int spanPages = (endP >= startP) ? (endP - startP + 1) : totalPdfPages;
                if (totalPdfPages > 10 || pdfFile.length() > (12L * 1024L * 1024L)) {
                    job.options.fastLowMemMode = true;
                }
                if (spanPages > 6 && job.options.pageFilter == PrintOptions.PAGE_FILTER_ALL && !job.options.reverseOrder) {
                    streamLargePdfInBatches(appCtx, job, pdfFile, startP, endP);
                    job.status = PrintJob.STATUS_COMPLETED;
                    job.progress = 100;
                    job.statusMessage = "Đã in xong '" + job.title + "' (" + spanPages + " trang • " + job.printerConfig.getRouterIp() + ")";
                    job.cleanupSourceFiles();
                    if (job.completionCallback != null) {
                        job.completionCallback.onCompleted(job);
                    }
                    notifyQueueUpdated();
                    notifyJobFinished(job);
                    return;
                }
            }

            File payloadToSend;
            if (effectiveType == PrintJob.TYPE_RAW_PRN || job.printerConfig.isRawPassthrough()) {
                if (job.sourceFiles.isEmpty()) {
                    throw new IOException("Không tìm thấy file dữ liệu thô.");
                }
                payloadToSend = job.sourceFiles.get(0);
            } else {
                tempPrn = new File(getSpoolDir(appCtx), "out_" + job.id + ".prn");
                CanonG1010RasterEncoder.EncodeProgressListener encodeListener = new CanonG1010RasterEncoder.EncodeProgressListener() {
                    @Override
                    public void onEncodeProgress(int percent, String message) {
                        job.progress = Math.max(2, (percent * 50) / 100);
                        job.statusMessage = message;
                        notifyQueueUpdated();
                    }
                };

                int universalDriverId = job.printerConfig.getUniversalRustDriverId();
                if (universalDriverId > 0) {
                    job.statusMessage = "Đang mã hóa bằng Rust NDK (" + PrinterConfig.getDriverDisplayName(job.printerConfig.getPrintMode()) + ")...";
                    notifyQueueUpdated();
                    if (effectiveType == PrintJob.TYPE_PDF) {
                        UniversalDriverEncoder.encodePdf(
                                universalDriverId, job.sourceFiles.get(0), tempPrn,
                                job.options.fromPage, job.options.toPage, job.options.pageFilter,
                                job.options.reverseOrder, job.options.copies, job.options.scaleMode,
                                job.options.ditherMode, job.options.brightness, job.options.darkness,
                                job.options.contrast, job.cancelFlag);
                    } else if (effectiveType == PrintJob.TYPE_IMAGE || effectiveType == PrintJob.TYPE_MULTI_IMAGE) {
                        Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), 2400, 3400);
                        if (bmp == null) throw new IOException("Không giải mã được ảnh: " + job.title);
                        try {
                            UniversalDriverEncoder.encodeBitmap(
                                    universalDriverId, bmp, tempPrn, job.options.copies, job.options.scaleMode,
                                    job.options.ditherMode, job.options.brightness, job.options.darkness,
                                    job.options.contrast, job.cancelFlag);
                        } finally {
                            bmp.recycle();
                        }
                    } else if (effectiveType == PrintJob.TYPE_TEXT) {
                        Bitmap textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(job.textTitle, job.textBody);
                        try {
                            UniversalDriverEncoder.encodeBitmap(
                                    universalDriverId, textBmp, tempPrn, job.options.copies, job.options.scaleMode,
                                    job.options.ditherMode, job.options.brightness, job.options.darkness,
                                    job.options.contrast, job.cancelFlag);
                        } finally {
                            textBmp.recycle();
                        }
                    } else {
                        Bitmap testBmp = CanonG1010RasterEncoder.createTestPageBitmap(job.printerConfig);
                        try {
                            UniversalDriverEncoder.encodeBitmap(
                                    universalDriverId, testBmp, tempPrn, job.options.copies, job.options.scaleMode,
                                    job.options.ditherMode, job.options.brightness, job.options.darkness,
                                    job.options.contrast, job.cancelFlag);
                        } finally {
                            testBmp.recycle();
                        }
                    }
                } else if (job.printerConfig.isThermalTspl()) {
                    if (effectiveType == PrintJob.TYPE_PDF) {
                        ThermalTsplEncoder.encodePdf(job.sourceFiles.get(0), tempPrn, job.options, job.cancelFlag, encodeListener);
                    } else if (effectiveType == PrintJob.TYPE_IMAGE || effectiveType == PrintJob.TYPE_MULTI_IMAGE) {
                        Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), 1600, 2400);
                        if (bmp == null) throw new IOException("Không giải mã được ảnh tem: " + job.title);
                        try {
                            ThermalTsplEncoder.encodeBitmap(bmp, tempPrn, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            bmp.recycle();
                        }
                    } else if (effectiveType == PrintJob.TYPE_TEXT) {
                        Bitmap textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(job.textTitle, job.textBody);
                        try {
                            ThermalTsplEncoder.encodeBitmap(textBmp, tempPrn, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            textBmp.recycle();
                        }
                    } else {
                        Bitmap testBmp = CanonG1010RasterEncoder.createTestPageBitmap(job.printerConfig);
                        try {
                            ThermalTsplEncoder.encodeBitmap(testBmp, tempPrn, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            testBmp.recycle();
                        }
                    }
                } else if (job.printerConfig.isThermalEscPos()) {
                    int wPx = job.printerConfig.getThermalWidthPx();
                    if (effectiveType == PrintJob.TYPE_PDF) {
                        ThermalEscPosEncoder.encodePdf(job.sourceFiles.get(0), tempPrn, wPx, job.options, job.cancelFlag, encodeListener);
                    } else if (effectiveType == PrintJob.TYPE_IMAGE || effectiveType == PrintJob.TYPE_MULTI_IMAGE) {
                        Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), wPx * 2, 4096);
                        if (bmp == null) throw new IOException("Không giải mã được ảnh hóa đơn: " + job.title);
                        try {
                            ThermalEscPosEncoder.encodeBitmap(bmp, tempPrn, wPx, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            bmp.recycle();
                        }
                    } else if (effectiveType == PrintJob.TYPE_TEXT) {
                        Bitmap textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(job.textTitle, job.textBody);
                        try {
                            ThermalEscPosEncoder.encodeBitmap(textBmp, tempPrn, wPx, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            textBmp.recycle();
                        }
                    } else {
                        Bitmap testBmp = CanonG1010RasterEncoder.createTestPageBitmap(job.printerConfig);
                        try {
                            ThermalEscPosEncoder.encodeBitmap(testBmp, tempPrn, wPx, job.options, job.cancelFlag, encodeListener);
                        } finally {
                            testBmp.recycle();
                        }
                    }
                } else if (job.printerConfig.isHpPdfDirect() || job.printerConfig.isIpp()) {
                    if (effectiveType == PrintJob.TYPE_PDF) {
                        HpPdfDirectEncoder.encodePdfForHp(
                                job.sourceFiles.get(0), tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                    } else if (effectiveType == PrintJob.TYPE_MULTI_IMAGE) {
                        HpPdfDirectEncoder.encodeImageFilesForHp(
                                job.sourceFiles, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                    } else if (effectiveType == PrintJob.TYPE_IMAGE) {
                        Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), 2400, 3204);
                        if (bmp == null) throw new IOException("Không giải mã được ảnh: " + job.title);
                        try {
                            HpPdfDirectEncoder.encodeBitmapForHp(bmp, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                        } finally {
                            bmp.recycle();
                        }
                    } else if (effectiveType == PrintJob.TYPE_TEXT) {
                        Bitmap textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(job.textTitle, job.textBody);
                        try {
                            HpPdfDirectEncoder.encodeBitmapForHp(textBmp, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                        } finally {
                            textBmp.recycle();
                        }
                    } else {
                        Bitmap testBmp = CanonG1010RasterEncoder.createTestPageBitmap(job.printerConfig);
                        try {
                            HpPdfDirectEncoder.encodeBitmapForHp(testBmp, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                        } finally {
                            testBmp.recycle();
                        }
                    }
                } else if (effectiveType == PrintJob.TYPE_PDF) {
                    CanonG1010RasterEncoder.encodePdfToPrn(
                            job.sourceFiles.get(0),
                            tempPrn,
                            job.printerConfig.isColorMode(),
                            job.options,
                            job.title,
                            job.cancelFlag,
                            encodeListener
                    );
                } else if (effectiveType == PrintJob.TYPE_MULTI_IMAGE) {
                    CanonG1010RasterEncoder.encodeImageFilesToPrn(
                            job.sourceFiles,
                            tempPrn,
                            job.printerConfig.isColorMode(),
                            job.options,
                            job.title,
                            job.cancelFlag,
                            encodeListener
                    );
                } else if (effectiveType == PrintJob.TYPE_IMAGE) {
                    Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), 2400, 3204);
                    if (bmp == null) {
                        throw new IOException("Không giải mã được ảnh: " + job.title);
                    }
                    try {
                        CanonG1010RasterEncoder.encodeBitmapToPrn(
                                bmp,
                                tempPrn,
                                job.printerConfig.isColorMode(),
                                job.options,
                                job.title,
                                job.cancelFlag,
                                encodeListener
                        );
                    } finally {
                        bmp.recycle();
                    }
                } else if (job.type == PrintJob.TYPE_TEXT) {
                    Bitmap textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(job.textTitle, job.textBody);
                    try {
                        CanonG1010RasterEncoder.encodeBitmapToPrn(
                                textBmp,
                                tempPrn,
                                job.printerConfig.isColorMode(),
                                job.options,
                                job.title,
                                job.cancelFlag,
                                encodeListener
                        );
                    } finally {
                        textBmp.recycle();
                    }
                } else {
                    // TYPE_TEST_PAGE
                    Bitmap testBmp = CanonG1010RasterEncoder.createTestPageBitmap(job.printerConfig);
                    try {
                        CanonG1010RasterEncoder.encodeBitmapToPrn(
                                testBmp,
                                tempPrn,
                                job.printerConfig.isColorMode(),
                                job.options,
                                job.title,
                                job.cancelFlag,
                                encodeListener
                        );
                    } finally {
                        testBmp.recycle();
                    }
                }
                payloadToSend = tempPrn;
            }

            if (job.cancelFlag.get()) {
                throw new CanonG1010RasterEncoder.CancelledException();
            }

            job.status = PrintJob.STATUS_SENDING;
            job.progress = 52;
            job.statusMessage = "Đang đẩy dữ liệu tới " + job.printerConfig.getRouterIp() + "...";
            notifyQueueUpdated();

            LprPrintClient.sendFile(
                    job.printerConfig,
                    payloadToSend,
                    job.title,
                    job.cancelFlag,
                    new LprPrintClient.ProgressListener() {
                        @Override
                        public void onProgress(int percent, String statusMessage) {
                            job.progress = 50 + (percent / 2);
                            job.statusMessage = statusMessage;
                            notifyQueueUpdated();
                        }
                    }
            );

            job.status = PrintJob.STATUS_COMPLETED;
            job.progress = 100;
            job.statusMessage = "Đã in xong '" + job.title + "' (" + job.printerConfig.getRouterIp() + ")";
            job.cleanupSourceFiles();
            if (job.completionCallback != null) {
                job.completionCallback.onCompleted(job);
            }
            notifyQueueUpdated();
            notifyJobFinished(job);

        } catch (CanonG1010RasterEncoder.CancelledException ce) {
            job.status = PrintJob.STATUS_CANCELLED;
            job.statusMessage = "Đã hủy: " + job.title;
            job.cleanupSourceFiles();
            if (job.completionCallback != null) {
                job.completionCallback.onCancelled(job);
            }
            notifyQueueUpdated();
            notifyJobFinished(job);
        } catch (Throwable t) {
            job.status = PrintJob.STATUS_FAILED;
            String msg = (t.getMessage() != null && !t.getMessage().isEmpty()) ? t.getMessage() : t.getClass().getSimpleName();
            job.errorMessage = msg;
            job.statusMessage = "Lỗi in '" + job.title + "': " + msg;
            // Keep sourceFiles on failure so user can tap Retry!
            if (job.completionCallback != null) {
                job.completionCallback.onFailed(job, msg);
            }
            notifyQueueUpdated();
            notifyJobFinished(job);
        } finally {
            if (tempPrn != null && tempPrn.exists()) {
                try { tempPrn.delete(); } catch (Exception ignored) {}
            }
            if (wifiLock != null && wifiLock.isHeld()) {
                try { wifiLock.release(); } catch (Exception ignored) {}
            }
            if (wakeLock != null && wakeLock.isHeld()) {
                try { wakeLock.release(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Producer-Consumer 4-page batch pipeline for large PDFs on Canon G1010:
     * Encodes next 4 pages in parallel while the router/printer is printing the current 4 pages.
     * Keeps temp disk usage tiny (~2-5 MB) and drops time-to-first-page from ~40s to ~2-3s.
     */
    private void streamLargePdfInBatches(final Context appCtx, final PrintJob job, final File pdfFile,
                                         final int startPage1Based, final int endPage1Based) throws IOException {
        final int batchSize = 4;
        final int copies = Math.max(1, job.options.copies);
        final List<int[]> batches = new ArrayList<int[]>();
        for (int c = 0; c < copies; c++) {
            for (int p = startPage1Based; p <= endPage1Based; p += batchSize) {
                int pEnd = Math.min(endPage1Based, p + batchSize - 1);
                batches.add(new int[]{p, pEnd, c + 1});
            }
        }
        final int totalBatches = batches.size();
        final File sentinel = new File(getSpoolDir(appCtx), "__EOF__");
        final LinkedBlockingQueue<File> queue = new LinkedBlockingQueue<File>(2);
        final AtomicReference<Throwable> producerError = new AtomicReference<Throwable>(null);

        Thread encoderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    for (int b = 0; b < totalBatches; b++) {
                        if (job.cancelFlag.get()) {
                            throw new CanonG1010RasterEncoder.CancelledException();
                        }
                        int[] range = batches.get(b);
                        PrintOptions batchOpts = job.options.copy();
                        batchOpts.copies = 1;
                        batchOpts.fromPage = range[0];
                        batchOpts.toPage = range[1];

                        File batchPrn = new File(getSpoolDir(appCtx), "batch_" + job.id + "_" + b + ".prn");
                        try {
                            CanonG1010RasterEncoder.encodePdfToPrn(
                                    pdfFile,
                                    batchPrn,
                                    job.printerConfig.isColorMode(),
                                    batchOpts,
                                    job.title + "_p" + range[0] + "-" + range[1],
                                    job.cancelFlag,
                                    null
                            );
                            queue.put(batchPrn);
                        } catch (Throwable t) {
                            try { batchPrn.delete(); } catch (Exception ignored) {}
                            throw t;
                        }
                    }
                } catch (Throwable t) {
                    producerError.set(t);
                } finally {
                    try { queue.put(sentinel); } catch (InterruptedException ignored) {}
                }
            }
        }, "PrinterOne-PdfBatchEncoder");
        encoderThread.start();

        int sentBatches = 0;
        try {
            while (true) {
                if (job.cancelFlag.get()) {
                    throw new CanonG1010RasterEncoder.CancelledException();
                }
                File nextPrn;
                try {
                    nextPrn = queue.take();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new CanonG1010RasterEncoder.CancelledException();
                }
                if (nextPrn == sentinel) {
                    break;
                }
                try {
                    int[] range = batches.get(sentBatches);
                    final int batchIdx = sentBatches;
                    final String rangeLabel = "trang " + range[0] + "-" + range[1] + "/" + endPage1Based
                            + (copies > 1 ? (" (Bản " + range[2] + "/" + copies + ")") : "");
                    job.status = PrintJob.STATUS_SENDING;
                    job.progress = Math.max(5, (sentBatches * 100) / totalBatches);
                    job.statusMessage = "In cuốn chiếu " + rangeLabel + " (150 DPI nhanh)...";
                    notifyQueueUpdated();

                    LprPrintClient.sendFile(
                            job.printerConfig,
                            nextPrn,
                            job.title + "_p" + range[0] + "-" + range[1],
                            job.cancelFlag,
                            new LprPrintClient.ProgressListener() {
                                @Override
                                public void onProgress(int percent, String statusMessage) {
                                    int overall = ((batchIdx * 100) + percent) / Math.max(1, totalBatches);
                                    job.progress = Math.max(5, Math.min(99, overall));
                                    job.statusMessage = "In cuốn chiếu " + rangeLabel + " (" + percent + "%)";
                                    notifyQueueUpdated();
                                }
                            }
                    );
                    sentBatches++;
                } finally {
                    try { nextPrn.delete(); } catch (Exception ignored) {}
                }
            }

            Throwable err = producerError.get();
            if (err != null) {
                if (err instanceof CanonG1010RasterEncoder.CancelledException) {
                    throw (CanonG1010RasterEncoder.CancelledException) err;
                }
                if (err instanceof IOException) {
                    throw (IOException) err;
                }
                throw new IOException("Lỗi mã hóa PDF lớn: " + err.getMessage(), err);
            }
        } finally {
            encoderThread.interrupt();
            // Drain & delete any leftover queued batch files on cancel/error
            File leftover;
            while ((leftover = queue.poll()) != null) {
                if (leftover != sentinel) {
                    try { leftover.delete(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private void startSpoolerService(Context appCtx) {
        try {
            Intent intent = new Intent(appCtx, PrintSpoolerService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(intent);
            } else {
                appCtx.startService(intent);
            }
        } catch (Exception ignored) {
            // Even if ForegroundService start is restricted, printExecutor still runs in background!
        }
    }

    private void notifyQueueUpdated() {
        final List<PrintJob> snapshot = getJobsSnapshot();
        final PrintJob active = getActiveJob();
        final int pending = getPendingCount();
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (QueueListener l : listeners) {
                    try {
                        l.onQueueUpdated(snapshot, active, pending);
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    private void notifyJobFinished(final PrintJob job) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (QueueListener l : listeners) {
                    try {
                        l.onJobFinished(job);
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    private String nextJobId() {
        return System.currentTimeMillis() + "_" + idCounter.getAndIncrement();
    }

    public File copyUriToSpool(Context context, Uri uri, String fileName) throws IOException {
        File outFile = new File(getSpoolDir(context), fileName);
        InputStream in = null;
        OutputStream out = null;
        try {
            in = context.getContentResolver().openInputStream(uri);
            if (in == null) {
                throw new IOException("Không thể mở tập tin đã chọn.");
            }
            out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
            return outFile;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
    }

    public static int detectJobType(String ext, String mimeType, PrinterConfig config) {
        return detectJobType(null, ext, mimeType, config);
    }

    /**
     * Detects actual job type using BOTH extension/MIME and file magic-byte sniffing.
     * Fixes files like "downloadfile.bin" (application/octet-stream) that are actually PDFs or PRN files!
     */
    public static int detectJobType(File file, String ext, String mimeType, PrinterConfig config) {
        if ((config != null && config.isRawPassthrough()) || "prn".equalsIgnoreCase(ext)) {
            return PrintJob.TYPE_RAW_PRN;
        }
        if (file != null && file.exists() && file.length() >= 4) {
            int magicType = sniffFileMagicType(file);
            if (magicType != -1) {
                return magicType;
            }
        }
        if ("pdf".equalsIgnoreCase(ext) || (mimeType != null && mimeType.toLowerCase(Locale.US).contains("pdf"))) {
            return PrintJob.TYPE_PDF;
        }
        return PrintJob.TYPE_IMAGE;
    }

    /**
     * Inspects the first bytes of a file to identify PDF (%PDF-), Raw PRN (PJL / Canon ivec XML),
     * or standard image headers (JPEG, PNG, GIF, BMP, WEBP). Returns -1 if unknown.
     */
    public static int sniffFileMagicType(File file) {
        if (file == null || !file.exists() || file.length() < 4) return -1;
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] hdr = new byte[64];
            int n = in.read(hdr);
            if (n < 4) return -1;

            // 1. PDF signature: "%PDF-" (may appear within first 64 bytes if BOM/leading whitespace exists)
            String ascii = new String(hdr, 0, n, "ISO-8859-1");
            if (ascii.contains("%PDF-")) {
                return PrintJob.TYPE_PDF;
            }
            // 2. Raw PRN / PJL / Canon IJ XML header
            if (ascii.contains("%-12345X") || ascii.contains("@PJL") || ascii.contains("ivec:operation")) {
                return PrintJob.TYPE_RAW_PRN;
            }
            // 3. JPEG (FF D8 FF), PNG (89 50 4E 47), GIF (GIF8), BMP (BM), WEBP (RIFF....WEBP)
            int b0 = hdr[0] & 0xFF, b1 = hdr[1] & 0xFF, b2 = hdr[2] & 0xFF, b3 = hdr[3] & 0xFF;
            if ((b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF)
                    || (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47)
                    || ascii.startsWith("GIF8")
                    || ascii.startsWith("BM")
                    || (ascii.startsWith("RIFF") && n >= 12 && ascii.substring(8, 12).equals("WEBP"))) {
                return PrintJob.TYPE_IMAGE;
            }
        } catch (Exception ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
        return -1;
    }

    public static String resolveDisplayName(Context context, Uri uri) {
        String name = null;
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            Cursor cursor = null;
            try {
                cursor = context.getContentResolver().query(uri, null, null, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        name = cursor.getString(idx);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
        }
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return (name != null && !name.trim().isEmpty()) ? name : "document";
    }

    public static String resolveExtension(String fileName, String mimeType) {
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                return fileName.substring(dot + 1).toLowerCase(Locale.US);
            }
        }
        if (mimeType != null) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
            if (ext != null) {
                return ext.toLowerCase(Locale.US);
            }
        }
        return "";
    }
}
