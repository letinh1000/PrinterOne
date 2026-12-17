package com.sureshkumar.PrintDemo.services;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight IPP/1.1 Print-Job client (port 631 / AirPrint / ESP32-S3 AirPrint / CUPS).
 * Sends PDF or raw print streams directly to http://<host>:<port>/ipp/print.
 */
public class IppPrintClient {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static void sendPrintJob(String host, int port, String path, File dataFile,
                                    String documentFormat, String jobName, int copies,
                                    AtomicBoolean cancelFlag, LprPrintClient.ProgressListener listener)
            throws IOException {
        if (dataFile == null || !dataFile.exists() || dataFile.length() <= 0) {
            throw new IOException("Dữ liệu in IPP rỗng hoặc không tồn tại.");
        }
        String cleanPath = (path != null && !path.trim().isEmpty()) ? path.trim() : "/ipp/print";
        if (!cleanPath.startsWith("/")) cleanPath = "/" + cleanPath;
        int effPort = port > 0 ? port : 631;
        String printerUri = "ipp://" + host + ":" + effPort + cleanPath;
        String httpUrl = "http://" + host + ":" + effPort + cleanPath;

        byte[] ippHeader = buildPrintJobHeader(printerUri, jobName, documentFormat, Math.max(1, copies));
        long totalLen = ippHeader.length + dataFile.length();

        if (listener != null) listener.onProgress(8, "Đang kết nối IPP/AirPrint " + host + ":" + effPort + "...");

        HttpURLConnection conn = (HttpURLConnection) new URL(httpUrl).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(120000);
        conn.setDoOutput(true);
        conn.setDoInput(true);
        conn.setRequestProperty("Content-Type", "application/ipp");
        conn.setRequestProperty("Accept", "application/ipp");
        conn.setFixedLengthStreamingMode(totalLen);

        OutputStream out = null;
        InputStream in = null;
        try {
            out = conn.getOutputStream();
            out.write(ippHeader);
            in = new BufferedInputStream(new FileInputStream(dataFile), 32768);
            byte[] buf = new byte[32768];
            long sent = 0;
            long fileLen = dataFile.length();
            int read;
            int lastPct = 10;
            while ((read = in.read(buf)) != -1) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new CanonG1010RasterEncoder.CancelledException();
                }
                out.write(buf, 0, read);
                sent += read;
                int pct = 10 + (int) ((sent * 85L) / Math.max(1L, fileLen));
                if (pct > lastPct && listener != null) {
                    lastPct = pct;
                    listener.onProgress(pct, "Đang gửi IPP (" + (sent / 1024) + "/" + Math.max(1, fileLen / 1024) + " KB)...");
                }
            }
            out.flush();

            int httpCode = conn.getResponseCode();
            if (httpCode < 200 || httpCode >= 300) {
                throw new IOException("Máy chủ IPP trả về HTTP " + httpCode + " tại " + httpUrl);
            }
            if (listener != null) listener.onProgress(100, "Đã gửi xong lệnh in qua IPP/AirPrint (" + host + ":" + effPort + ")!");
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            conn.disconnect();
        }
    }

    private static byte[] buildPrintJobHeader(String printerUri, String jobName, String docFormat, int copies)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
        DataOutputStream dos = new DataOutputStream(baos);
        // IPP 1.1, Operation Print-Job (0x0002), Request ID = 1
        dos.writeByte(0x01);
        dos.writeByte(0x01);
        dos.writeShort(0x0002);
        dos.writeInt(1);
        // Operation attributes tag
        dos.writeByte(0x01);
        writeAttr(dos, 0x47, "attributes-charset", "utf-8");
        writeAttr(dos, 0x48, "attributes-natural-language", "en");
        writeAttr(dos, 0x45, "printer-uri", printerUri);
        writeAttr(dos, 0x42, "requesting-user-name", "PrinterOne");
        writeAttr(dos, 0x42, "job-name", (jobName != null && !jobName.trim().isEmpty()) ? jobName.trim() : "PrinterOne");
        writeAttr(dos, 0x49, "document-format", (docFormat != null && !docFormat.isEmpty()) ? docFormat : "application/pdf");
        if (copies > 1) {
            // Job attributes tag
            dos.writeByte(0x02);
            dos.writeByte(0x21); // integer
            byte[] n = "copies".getBytes(UTF8);
            dos.writeShort(n.length);
            dos.write(n);
            dos.writeShort(4);
            dos.writeInt(copies);
        }
        // End of attributes tag
        dos.writeByte(0x03);
        dos.flush();
        return baos.toByteArray();
    }

    private static void writeAttr(DataOutputStream dos, int valueTag, String name, String value) throws IOException {
        byte[] nb = name.getBytes(UTF8);
        byte[] vb = value.getBytes(UTF8);
        dos.writeByte(valueTag);
        dos.writeShort(nb.length);
        dos.write(nb);
        dos.writeShort(vb.length);
        dos.write(vb);
    }
}
