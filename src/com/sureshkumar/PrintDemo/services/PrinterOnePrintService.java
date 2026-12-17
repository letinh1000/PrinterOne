package com.sureshkumar.PrintDemo.services;

import android.annotation.TargetApi;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintJobId;
import android.print.PrintJobInfo;
import android.print.PrinterCapabilitiesInfo;
import android.print.PrinterId;
import android.print.PrinterInfo;
import android.printservice.PrintDocument;
import android.printservice.PrintService;
import android.printservice.PrinterDiscoverySession;
import com.sureshkumar.PrintDemo.ui.activities.AdvancedPrintOptionsActivity;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Android System PrintService (inspired by NetPrinter).
 * Exposes all saved PrinterOne LAN printers to Android's native Print dialog
 * with Paper Size, Color/B&W, Orientation, Duplex, Page Ranges, and "Tùy chọn khác"
 * (AdvancedPrintOptionsActivity), forwarding jobs to our non-blocking PrintJobManager.
 */
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
public class PrinterOnePrintService extends PrintService {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<PrintJobId, String> activeJobMap = Collections.synchronizedMap(new HashMap<PrintJobId, String>());

    @Override
    protected PrinterDiscoverySession onCreatePrinterDiscoverySession() {
        return new PrinterDiscoverySession() {
            private final Map<PrinterId, PrinterProfile> knownPrinters = new HashMap<PrinterId, PrinterProfile>();

            @Override
            public void onStartPrinterDiscovery(List<PrinterId> priorityList) {
                List<PrinterProfile> profiles = PrinterProfile.loadAll(PrinterOnePrintService.this);
                List<PrinterInfo> printers = new ArrayList<PrinterInfo>();
                for (PrinterProfile p : profiles) {
                    PrinterId pid = generatePrinterId(p.getId());
                    knownPrinters.put(pid, p);
                    printers.add(buildPrinterInfo(pid, p, false));
                }
                addPrinters(printers);
            }

            @Override
            public void onStopPrinterDiscovery() {
            }

            @Override
            public void onValidatePrinters(List<PrinterId> printerIds) {
                List<PrinterInfo> updated = new ArrayList<PrinterInfo>();
                for (PrinterId pid : printerIds) {
                    PrinterProfile p = findProfileById(pid.getLocalId());
                    if (p != null) {
                        knownPrinters.put(pid, p);
                        updated.add(buildPrinterInfo(pid, p, true));
                    }
                }
                if (!updated.isEmpty()) {
                    addPrinters(updated);
                }
            }

            @Override
            public void onStartPrinterStateTracking(PrinterId printerId) {
                PrinterProfile p = findProfileById(printerId.getLocalId());
                if (p == null) {
                    p = knownPrinters.get(printerId);
                }
                if (p != null) {
                    List<PrinterInfo> list = new ArrayList<PrinterInfo>();
                    list.add(buildPrinterInfo(printerId, p, true));
                    addPrinters(list);
                }
            }

            @Override
            public void onStopPrinterStateTracking(PrinterId printerId) {
            }

            @Override
            public void onDestroy() {
                knownPrinters.clear();
            }
        };
    }

    @Override
    protected void onPrintJobQueued(final android.printservice.PrintJob systemPrintJob) {
        if (systemPrintJob == null) return;

        PrintJobInfo info = systemPrintJob.getInfo();
        PrinterId pid = info.getPrinterId();
        PrinterProfile profile = (pid != null) ? findProfileById(pid.getLocalId()) : null;
        if (profile == null) {
            profile = PrinterProfile.getActive(this);
        }

        PrinterConfig config = profile.toPrinterConfig();
        PrintOptions opts = new PrintOptions();
        opts.copies = Math.max(1, info.getCopies());

        PrintAttributes attrs = info.getAttributes();
        if (attrs != null) {
            if (!config.isHpPdfDirect() && !config.isRawPassthrough()) {
                int colorMode = attrs.getColorMode();
                if (colorMode == PrintAttributes.COLOR_MODE_COLOR) {
                    config.setPrintMode(PrinterConfig.MODE_CANON_G1010_COLOR);
                } else if (colorMode == PrintAttributes.COLOR_MODE_MONOCHROME) {
                    config.setPrintMode(PrinterConfig.MODE_CANON_G1010_BW);
                }
            }
            PrintAttributes.MediaSize media = attrs.getMediaSize();
            if (media != null) {
                opts.orientation = media.isPortrait()
                        ? PrintOptions.ORIENTATION_PORTRAIT
                        : PrintOptions.ORIENTATION_LANDSCAPE;
            }
        }

        // Page ranges selected in Android Print UI
        PageRange[] pages = info.getPages();
        if (pages != null && pages.length > 0 && !PageRange.ALL_PAGES.equals(pages[0])) {
            opts.fromPage = pages[0].getStart() + 1;
            opts.toPage = pages[pages.length - 1].getEnd() + 1;
        }

        // Advanced options ("Tùy chọn khác")
        if (Build.VERSION.SDK_INT >= 24) {
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_PAGE_FILTER)) {
                opts.pageFilter = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_PAGE_FILTER);
            }
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_REVERSE_ORDER)) {
                opts.reverseOrder = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_REVERSE_ORDER) != 0;
            }
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_SCALE_MODE)) {
                opts.scaleMode = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_SCALE_MODE);
            }
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_DITHER_MODE)) {
                opts.ditherMode = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_DITHER_MODE);
            }
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_BRIGHTNESS)) {
                opts.brightness = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_BRIGHTNESS);
            }
            if (info.hasAdvancedOption(AdvancedPrintOptionsActivity.OPT_FAST_MODE)) {
                opts.fastLowMemMode = info.getAdvancedIntOption(AdvancedPrintOptionsActivity.OPT_FAST_MODE) != 0;
            }
        }

        PrintDocument doc = systemPrintJob.getDocument();
        ParcelFileDescriptor pfd = (doc != null) ? doc.getData() : null;
        if (pfd == null) {
            systemPrintJob.fail("Không đọc được dữ liệu tài liệu từ hệ thống.");
            return;
        }

        String label = info.getLabel();
        if (label == null || label.trim().isEmpty()) {
            label = "Android_Print_Job.pdf";
        }

        File spoolFile = new File(PrintJobManager.getInstance().getSpoolDir(this),
                "sys_" + System.currentTimeMillis() + ".pdf");
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(pfd.getFileDescriptor()), 65536);
            out = new BufferedOutputStream(new FileOutputStream(spoolFile), 65536);
            byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
        } catch (IOException e) {
            try { spoolFile.delete(); } catch (Exception ignored) {}
            systemPrintJob.fail("Lỗi đọc tài liệu PDF: " + e.getMessage());
            return;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            try { pfd.close(); } catch (IOException ignored) {}
        }

        if (systemPrintJob.isQueued()) {
            systemPrintJob.start();
        }

        final PrintJobId sysId = systemPrintJob.getId();
        PrintJob internalJob = PrintJobManager.getInstance().enqueueSpoolFile(
                this,
                spoolFile,
                label,
                PrintJob.TYPE_PDF,
                config,
                opts,
                new PrintJob.CompletionCallback() {
                    @Override
                    public void onStarted(PrintJob job) {}

                    @Override
                    public void onCompleted(PrintJob job) {
                        activeJobMap.remove(sysId);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (!systemPrintJob.isCompleted() && !systemPrintJob.isCancelled()) {
                                        systemPrintJob.complete();
                                    }
                                } catch (Exception ignored) {}
                            }
                        });
                    }

                    @Override
                    public void onFailed(PrintJob job, final String error) {
                        activeJobMap.remove(sysId);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (!systemPrintJob.isFailed() && !systemPrintJob.isCancelled()) {
                                        systemPrintJob.fail(error != null ? error : "Lỗi gửi máy in");
                                    }
                                } catch (Exception ignored) {}
                            }
                        });
                    }

                    @Override
                    public void onCancelled(PrintJob job) {
                        activeJobMap.remove(sysId);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (!systemPrintJob.isCancelled()) {
                                        systemPrintJob.cancel();
                                    }
                                } catch (Exception ignored) {}
                            }
                        });
                    }
                }
        );

        activeJobMap.put(sysId, internalJob.id);
    }

    @Override
    protected void onRequestCancelPrintJob(android.printservice.PrintJob systemPrintJob) {
        if (systemPrintJob == null) return;
        String internalId = activeJobMap.remove(systemPrintJob.getId());
        if (internalId != null) {
            PrintJobManager.getInstance().cancelJob(internalId);
        }
        try {
            systemPrintJob.cancel();
        } catch (Exception ignored) {}
    }

    private PrinterProfile findProfileById(String id) {
        if (id == null) return null;
        for (PrinterProfile p : PrinterProfile.loadAll(this)) {
            if (id.equals(p.getId())) {
                return p;
            }
        }
        return null;
    }

    private PrinterInfo buildPrinterInfo(PrinterId pid, PrinterProfile profile, boolean includeCaps) {
        PrinterInfo.Builder builder = new PrinterInfo.Builder(pid, profile.getName(), PrinterInfo.STATUS_IDLE)
                .setDescription(profile.getSubtitle());

        if (includeCaps) {
            boolean supportsColor = profile.supportsColor();
            int supportedColors = supportsColor
                    ? (PrintAttributes.COLOR_MODE_MONOCHROME | PrintAttributes.COLOR_MODE_COLOR)
                    : PrintAttributes.COLOR_MODE_MONOCHROME;
            int defaultColor = (supportsColor && PrinterConfig.MODE_CANON_G1010_COLOR.equals(profile.getPrintMode()))
                    ? PrintAttributes.COLOR_MODE_COLOR
                    : PrintAttributes.COLOR_MODE_MONOCHROME;

            PrinterCapabilitiesInfo.Builder capsBuilder = new PrinterCapabilitiesInfo.Builder(pid)
                    .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                    .addMediaSize(PrintAttributes.MediaSize.ISO_A5, false)
                    .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
                    .addMediaSize(PrintAttributes.MediaSize.NA_LEGAL, false)
                    .addMediaSize(PrintAttributes.MediaSize.NA_INDEX_4X6, false)
                    .addMediaSize(PrintAttributes.MediaSize.ISO_B5, false)
                    .addResolution(new PrintAttributes.Resolution("600dpi", "600 DPI", 600, 600), true)
                    .addResolution(new PrintAttributes.Resolution("300dpi", "300 DPI (Nhanh)", 300, 300), false)
                    .setColorModes(supportedColors, defaultColor)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS);

            if (Build.VERSION.SDK_INT >= 23) {
                capsBuilder.setDuplexModes(
                        PrintAttributes.DUPLEX_MODE_NONE
                                | PrintAttributes.DUPLEX_MODE_LONG_EDGE
                                | PrintAttributes.DUPLEX_MODE_SHORT_EDGE,
                        PrintAttributes.DUPLEX_MODE_NONE
                );
            }
            builder.setCapabilities(capsBuilder.build());
        }
        return builder.build();
    }
}
