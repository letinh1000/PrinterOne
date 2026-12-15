package com.sureshkumar.PrintDemo.services;

import android.app.Activity;
import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.AsyncTask;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.support.v4.app.Fragment;
import android.webkit.MimeTypeMap;
import android.widget.Toast;
import com.sureshkumar.PrintDemo.Constants;
import com.sureshkumar.PrintDemo.ObservableSingleton;
import com.sureshkumar.PrintDemo.observers.Observable;
import com.sureshkumar.PrintDemo.observers.Observer;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PrintUtility updated to print directly to a Canon PIXMA G1010 connected to an ASUS router USB port
 * via LPR/LPD (RFC 1179, port 515, queue "LPRServer" per ASUS FAQ 114024) or TCP/IP RAW (port 9100).
 */
public class PrintUtility implements Observer {

    public interface PrintCallback {
        void onStatusUpdate(int progressPercent, String message);

        void onSuccess(String message);

        void onError(String errorMessage);
    }

    private Activity mActivity;
    private Fragment mFragment = null;
    private WifiManager mWifiManager;
    private WifiScanner mWifiScanner;
    private List<ScanResult> mScanResults = new ArrayList<ScanResult>();
    private Observable mObservable;
    private AsyncTask<?, ?, ?> mActiveTask;

    public PrintUtility(Activity mActivity, WifiManager mWifiManager, WifiScanner mWifiScanner) {
        this.mActivity = mActivity;
        this.mWifiManager = mWifiManager;
        this.mWifiScanner = mWifiScanner;
        this.mObservable = ObservableSingleton.getInstance();
        this.mObservable.attach(this);
    }

    public PrintUtility(Activity mActivity, Fragment mFragment, WifiManager mWifiManager, WifiScanner mWifiScanner) {
        this.mActivity = mActivity;
        this.mFragment = mFragment;
        this.mWifiManager = mWifiManager;
        this.mWifiScanner = mWifiScanner;
        this.mObservable = ObservableSingleton.getInstance();
        this.mObservable.attach(this);
    }

    /**
     * Tests TCP reachability to the ASUS router's print server (default 192.168.11.10:515 or :9100).
     */
    public void testRouterConnection(final PrinterConfig config, final PrintCallback callback) {
        cancelActiveTask();
        mActiveTask = new AsyncTask<Void, String, String>() {
            private boolean connected = false;

            @Override
            protected void onPreExecute() {
                if (callback != null) {
                    callback.onStatusUpdate(10, "Checking " + config.getRouterIp() + ":" + config.getPort() + "...");
                }
            }

            @Override
            protected String doInBackground(Void... voids) {
                try {
                    connected = LprPrintClient.testConnection(config.getRouterIp(), config.getPort(), 5000);
                    if (connected) {
                        return "Connected to ASUS router " + config.getRouterIp() + ":" + config.getPort()
                                + " (" + config.getProtocol()
                                + (config.isLpr() ? ", Queue: " + config.getLprQueue() : "") + ")";
                    }
                    return "Cannot reach " + config.getRouterIp() + ":" + config.getPort();
                } catch (Exception e) {
                    return "Connection failed (" + config.getRouterIp() + ":" + config.getPort() + "): " + e.getMessage();
                }
            }

            @Override
            protected void onPostExecute(String result) {
                if (callback != null) {
                    if (connected) {
                        callback.onSuccess(result);
                    } else {
                        callback.onError(result);
                    }
                }
            }
        }.execute();
    }

    /**
     * Prints a generated Canon G1010 test page through the ASUS router.
     */
    public void printTestPage(final PrinterConfig config, final PrintCallback callback) {
        cancelActiveTask();
        mActiveTask = new AsyncTask<Void, Object, String>() {
            private boolean success = false;

            @Override
            protected String doInBackground(Void... voids) {
                File tempPrn = null;
                Bitmap testBmp = null;
                try {
                    publishProgress(5, "Generating Canon G1010 test page...");
                    testBmp = CanonG1010RasterEncoder.createTestPageBitmap(config);
                    tempPrn = new File(mActivity.getCacheDir(), "canon_g1010_test.prn");

                    CanonG1010RasterEncoder.encodeBitmapToPrn(
                            testBmp,
                            tempPrn,
                            config.isColorMode(),
                            "CanonG1010_TestPage",
                            new CanonG1010RasterEncoder.EncodeProgressListener() {
                                @Override
                                public void onEncodeProgress(int percent, String message) {
                                    publishProgress(percent / 2, message);
                                }
                            }
                    );

                    LprPrintClient.sendFile(
                            config,
                            tempPrn,
                            "CanonG1010_TestPage",
                            new LprPrintClient.ProgressListener() {
                                @Override
                                public void onProgress(int percent, String statusMessage) {
                                    publishProgress(50 + (percent / 2), statusMessage);
                                }
                            }
                    );
                    success = true;
                    return "Test page sent to Canon G1010 (" + config.getRouterIp() + ":" + config.getPort() + ")";
                } catch (Exception e) {
                    return "Print failed: " + e.getMessage();
                } finally {
                    if (testBmp != null) {
                        testBmp.recycle();
                    }
                    if (tempPrn != null && tempPrn.exists()) {
                        tempPrn.delete();
                    }
                }
            }

            @Override
            protected void onProgressUpdate(Object... values) {
                if (callback != null && values.length >= 2) {
                    callback.onStatusUpdate((Integer) values[0], (String) values[1]);
                }
            }

            @Override
            protected void onPostExecute(String result) {
                mObservable.notifyObserver(true);
                if (callback != null) {
                    if (success) {
                        callback.onSuccess(result);
                    } else {
                        callback.onError(result);
                    }
                }
            }
        }.execute();
    }

    /**
     * Prints a plain text note directly to Canon G1010 via ASUS Router.
     */
    public void printTextDocument(final String title, final String body, final PrinterConfig config,
                                  final int copies, final PrintCallback callback) {
        cancelActiveTask();
        mActiveTask = new AsyncTask<Void, Object, String>() {
            private boolean success = false;

            @Override
            protected String doInBackground(Void... voids) {
                File tempPrn = null;
                Bitmap textBmp = null;
                try {
                    publishProgress(5, "Rendering text document...");
                    textBmp = CanonG1010RasterEncoder.createTextDocumentBitmap(title, body);
                    tempPrn = new File(mActivity.getCacheDir(), "printerone_note.prn");

                    CanonG1010RasterEncoder.encodeBitmapToPrn(
                            textBmp,
                            tempPrn,
                            config.isColorMode(),
                            Math.max(1, copies),
                            "PrinterOne_Note",
                            new CanonG1010RasterEncoder.EncodeProgressListener() {
                                @Override
                                public void onEncodeProgress(int percent, String message) {
                                    publishProgress(percent / 2, message);
                                }
                            }
                    );

                    LprPrintClient.sendFile(
                            config,
                            tempPrn,
                            "PrinterOne_Note",
                            new LprPrintClient.ProgressListener() {
                                @Override
                                public void onProgress(int percent, String statusMessage) {
                                    publishProgress(50 + (percent / 2), statusMessage);
                                }
                            }
                    );
                    success = true;
                    return "Printed note to " + config.getRouterIp() + ":" + config.getPort();
                } catch (Exception e) {
                    return "Print failed: " + e.getMessage();
                } finally {
                    if (textBmp != null) textBmp.recycle();
                    if (tempPrn != null && tempPrn.exists()) tempPrn.delete();
                }
            }

            @Override
            protected void onProgressUpdate(Object... values) {
                if (callback != null && values.length >= 2) {
                    callback.onStatusUpdate((Integer) values[0], (String) values[1]);
                }
            }

            @Override
            protected void onPostExecute(String result) {
                mObservable.notifyObserver(true);
                if (callback != null) {
                    if (success) callback.onSuccess(result);
                    else callback.onError(result);
                }
            }
        }.execute();
    }

    /**
     * Prints a document or image selected via Android's document picker (Uri).
     */
    public void printUri(final Uri uri, final PrinterConfig config, final PrintCallback callback) {
        printUri(uri, config, 1, callback);
    }

    public void printUri(final Uri uri, final PrinterConfig config, final int copies, final PrintCallback callback) {
        if (uri == null) {
            if (callback != null) {
                callback.onError("Please select a PDF or image file first.");
            }
            return;
        }
        cancelActiveTask();
        mActiveTask = new AsyncTask<Void, Object, String>() {
            private boolean success = false;

            @Override
            protected String doInBackground(Void... voids) {
                File cachedSource = null;
                File tempPrn = null;
                try {
                    String displayName = resolveDisplayName(uri);
                    String mimeType = mActivity.getContentResolver().getType(uri);
                    String ext = resolveExtension(displayName, mimeType);

                    publishProgress(5, "Reading " + displayName + "...");
                    cachedSource = copyUriToCache(uri, "print_src" + (ext.isEmpty() ? ".bin" : "." + ext));

                    File payloadToSend;
                    if (config.isRawPassthrough() || "prn".equalsIgnoreCase(ext)) {
                        payloadToSend = cachedSource;
                    } else {
                        tempPrn = new File(mActivity.getCacheDir(), "canon_g1010_job.prn");
                        boolean isPdf = "pdf".equalsIgnoreCase(ext)
                                || (mimeType != null && mimeType.toLowerCase(Locale.US).contains("pdf"));

                        if (isPdf) {
                            CanonG1010RasterEncoder.encodePdfToPrn(
                                    cachedSource,
                                    tempPrn,
                                    config.isColorMode(),
                                    Math.max(1, copies),
                                    1,
                                    Integer.MAX_VALUE,
                                    displayName,
                                    new CanonG1010RasterEncoder.EncodeProgressListener() {
                                        @Override
                                        public void onEncodeProgress(int percent, String message) {
                                            publishProgress(10 + (percent * 45 / 100), message);
                                        }
                                    }
                            );
                        } else {
                            Bitmap bmp = decodeSampledBitmap(cachedSource, 2400, 3204);
                            if (bmp == null) {
                                throw new IOException("Unsupported file format: " + displayName
                                        + ". Please select a PDF, JPG, PNG, or PRN file.");
                            }
                            try {
                                CanonG1010RasterEncoder.encodeBitmapToPrn(
                                        bmp,
                                        tempPrn,
                                        config.isColorMode(),
                                        Math.max(1, copies),
                                        displayName,
                                        new CanonG1010RasterEncoder.EncodeProgressListener() {
                                            @Override
                                            public void onEncodeProgress(int percent, String message) {
                                                publishProgress(10 + (percent * 45 / 100), message);
                                            }
                                        }
                                );
                            } finally {
                                bmp.recycle();
                            }
                        }
                        payloadToSend = tempPrn;
                    }

                    LprPrintClient.sendFile(
                            config,
                            payloadToSend,
                            displayName,
                            new LprPrintClient.ProgressListener() {
                                @Override
                                public void onProgress(int percent, String statusMessage) {
                                    publishProgress(55 + (percent * 45 / 100), statusMessage);
                                }
                            }
                    );
                    success = true;
                    return "Printed '" + displayName + "' via " + config.getProtocol()
                            + " (" + config.getRouterIp() + ":" + config.getPort() + ")";
                } catch (Exception e) {
                    return "Print failed: " + e.getMessage();
                } finally {
                    if (cachedSource != null && cachedSource.exists()) {
                        cachedSource.delete();
                    }
                    if (tempPrn != null && tempPrn.exists()) {
                        tempPrn.delete();
                    }
                }
            }

            @Override
            protected void onProgressUpdate(Object... values) {
                if (callback != null && values.length >= 2) {
                    callback.onStatusUpdate((Integer) values[0], (String) values[1]);
                }
            }

            @Override
            protected void onPostExecute(String result) {
                mObservable.notifyObserver(true);
                if (callback != null) {
                    if (success) {
                        callback.onSuccess(result);
                    } else {
                        callback.onError(result);
                    }
                }
            }
        }.execute();
    }

    /**
     * Prints a local File through the ASUS router using saved PrinterConfig.
     */
    public void printFileViaRouter(final File file, final PrinterConfig config, final PrintCallback callback) {
        if (file == null || !file.exists()) {
            mObservable.notifyObserver(true);
            String msg = "File not found: " + (file != null ? file.getAbsolutePath() : "null");
            if (callback != null) {
                callback.onError(msg);
            } else {
                Toast.makeText(mActivity, msg, Toast.LENGTH_LONG).show();
            }
            return;
        }
        printUri(Uri.fromFile(file), config, callback);
    }

    /**
     * Legacy entry point kept compatible with existing Activities/Fragments.
     */
    public void downloadAndPrint(String fileUrl, final String fileName) {
        new FileDownloader(mActivity, fileUrl, fileName) {
            @Override
            protected void onPostExecute(Boolean result) {
                if (!result) {
                    mObservable.notifyObserver(true);
                    Toast.makeText(mActivity, "Download failed!", Toast.LENGTH_LONG).show();
                } else {
                    String externalStorageDirectory = Environment.getExternalStorageDirectory().toString();
                    File folder = new File(externalStorageDirectory, Constants.CONTROLLER_PDF_FOLDER);
                    File downloaded = new File(folder, fileName);
                    print(downloaded);
                }
            }
        }.execute("");
    }

    /**
     * Legacy entry point updated to print via ASUS Router LPR/RAW instead of Wi-Fi Direct SSID switching.
     */
    public void print(final File pdfFile) {
        PrinterConfig config = PrinterConfig.load(mActivity);
        printFileViaRouter(pdfFile, config, new PrintCallback() {
            @Override
            public void onStatusUpdate(int progressPercent, String message) {
                // Status handled by caller or progress dialog
            }

            @Override
            public void onSuccess(String message) {
                Toast.makeText(mActivity, message, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String errorMessage) {
                Toast.makeText(mActivity, errorMessage, Toast.LENGTH_LONG).show();
            }
        });
    }

    public void cancelActiveTask() {
        if (mActiveTask != null && mActiveTask.getStatus() != AsyncTask.Status.FINISHED) {
            mActiveTask.cancel(true);
        }
        mActiveTask = null;
    }

    public void getPrinterConfigAndPrint() {
        // Legacy callback no-op: printer now connects directly via ASUS router IP (LPR/RAW).
        mObservable.notifyObserver(true);
    }

    public void completePrintJob() {
        mObservable.notifyObserver(true);
    }

    public void setScanResults(List<ScanResult> scanResults) {
        this.mScanResults = scanResults;
    }

    public void onPrintCancelled() {
        cancelActiveTask();
        mObservable.notifyObserver(true);
    }

    private File copyUriToCache(Uri uri, String cacheName) throws IOException {
        File outFile = new File(mActivity.getCacheDir(), cacheName);
        InputStream in = null;
        OutputStream out = null;
        try {
            in = mActivity.getContentResolver().openInputStream(uri);
            if (in == null) {
                throw new IOException("Cannot open selected file.");
            }
            out = new BufferedOutputStream(new FileOutputStream(outFile), 16384);
            byte[] buf = new byte[16384];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
            return outFile;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private String resolveDisplayName(Uri uri) {
        String name = null;
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            Cursor cursor = null;
            try {
                cursor = mActivity.getContentResolver().query(uri, null, null, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        name = cursor.getString(idx);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
        }
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return (name != null && !name.trim().isEmpty()) ? name : "document";
    }

    private String resolveExtension(String fileName, String mimeType) {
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

    private Bitmap decodeSampledBitmap(File imageFile, int reqWidth, int reqHeight) {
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
        return BitmapFactory.decodeFile(imageFile.getAbsolutePath(), opts);
    }

    @Override
    public void update() {
        mObservable.detach(this);
    }

    @Override
    public void updateObserver(boolean bool) {
    }

    @Override
    public void updateObserverProgress(int percentage) {
    }
}
