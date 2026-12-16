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
import java.util.concurrent.atomic.AtomicInteger;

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
                    int type = detectJobType(ext, mimeType, config);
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

            File payloadToSend;
            if (job.type == PrintJob.TYPE_RAW_PRN || job.printerConfig.isRawPassthrough()) {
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

                if (job.printerConfig.isHpPdfDirect()) {
                    if (job.type == PrintJob.TYPE_PDF) {
                        HpPdfDirectEncoder.encodePdfForHp(
                                job.sourceFiles.get(0), tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                    } else if (job.type == PrintJob.TYPE_MULTI_IMAGE) {
                        HpPdfDirectEncoder.encodeImageFilesForHp(
                                job.sourceFiles, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                    } else if (job.type == PrintJob.TYPE_IMAGE) {
                        Bitmap bmp = CanonG1010RasterEncoder.decodeSampledBitmap(job.sourceFiles.get(0), 2400, 3204);
                        if (bmp == null) throw new IOException("Không giải mã được ảnh: " + job.title);
                        try {
                            HpPdfDirectEncoder.encodeBitmapForHp(bmp, tempPrn, job.options, job.title, job.cancelFlag, encodeListener);
                        } finally {
                            bmp.recycle();
                        }
                    } else if (job.type == PrintJob.TYPE_TEXT) {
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
                } else if (job.type == PrintJob.TYPE_PDF) {
                    CanonG1010RasterEncoder.encodePdfToPrn(
                            job.sourceFiles.get(0),
                            tempPrn,
                            job.printerConfig.isColorMode(),
                            job.options,
                            job.title,
                            job.cancelFlag,
                            encodeListener
                    );
                } else if (job.type == PrintJob.TYPE_MULTI_IMAGE) {
                    CanonG1010RasterEncoder.encodeImageFilesToPrn(
                            job.sourceFiles,
                            tempPrn,
                            job.printerConfig.isColorMode(),
                            job.options,
                            job.title,
                            job.cancelFlag,
                            encodeListener
                    );
                } else if (job.type == PrintJob.TYPE_IMAGE) {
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
        if ((config != null && config.isRawPassthrough()) || "prn".equalsIgnoreCase(ext)) {
            return PrintJob.TYPE_RAW_PRN;
        }
        if ("pdf".equalsIgnoreCase(ext) || (mimeType != null && mimeType.toLowerCase(Locale.US).contains("pdf"))) {
            return PrintJob.TYPE_PDF;
        }
        return PrintJob.TYPE_IMAGE;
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
