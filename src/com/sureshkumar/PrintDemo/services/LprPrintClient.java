package com.sureshkumar.PrintDemo.services;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.sureshkumar.PrintDemo.kotlin.PrintWorkflowCoordinator;

/**
 * Network print client supporting:
 * 1) LPR / LPD (RFC 1179) on TCP port 515 with queue "LPRServer" (per ASUS FAQ 114024)
 * 2) TCP/IP RAW (AppSocket / JetDirect) on TCP port 9100 (also enabled on ASUS/Padavan routers)
 *
 * Includes automatic connect retry with backoff and automatic LPR <-> RAW fallback
 * when a router refuses one port (ECONNREFUSED) while the other port is open.
 */
public class LprPrintClient {

    private static final Charset US_ASCII = Charset.forName("US-ASCII");
    private static final int CONNECT_TIMEOUT_MS = 8000; // Internet / Ngrok TCP / OpenVPN-friendly connect timeout
    private static final int READ_TIMEOUT_MS = 120000; // 120s for slow router USB buffer flush
    private static final int BUFFER_SIZE = 32768; // 32KB chunks for faster throughput on Wi-Fi & large PDFs
    private static final int MAX_CONNECT_RETRIES = 4; // Progressive backoff when Padavan p910nd/lpd is busy flushing USB
    private static final AtomicInteger JOB_COUNTER = new AtomicInteger(1);

    public interface ProgressListener {
        void onProgress(int percent, String statusMessage);
    }

    public static boolean testConnection(String host, int port, int timeoutMs) throws IOException {
        Socket socket = null;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return socket.isConnected();
        } finally {
            closeQuietly(socket);
        }
    }

    public static void sendFile(PrinterConfig config, File dataFile, String jobName, ProgressListener listener)
            throws IOException {
        sendFile(config, dataFile, jobName, null, listener);
    }

    /**
     * Sends print data with automatic connect retry and automatic LPR(515) <-> RAW(9100) fallback
     * on ECONNREFUSED, plus clear Vietnamese diagnostics if both ports are refused.
     */
    public static void sendFile(PrinterConfig config, File dataFile, String jobName,
                                AtomicBoolean cancelFlag, ProgressListener listener) throws IOException {
        if (dataFile == null || !dataFile.exists() || dataFile.length() <= 0) {
            throw new IOException("Dữ liệu in rỗng hoặc không tồn tại.");
        }

        String host = config.getRouterIp();
        try {
            sendToHostWithProtocolFallback(host, config.getPort(), config, dataFile, jobName, cancelFlag, listener);
            return;
        } catch (CanonG1010RasterEncoder.CancelledException ce) {
            throw ce;
        } catch (IOException primaryErr) {
            if (!isConnectFailure(primaryErr) || !config.hasAnyRemoteEndpoint()) {
                throw primaryErr;
            }

            // Per-printer remote fallback:
            // 1) Try Ngrok TCP endpoint (if mode is NGROK or AUTO and ngrokEndpoint is configured)
            if (config.hasNgrokEndpoint()) {
                String ngrokHost = config.getResolvedNgrokHost();
                int ngrokPort = config.getResolvedNgrokPort();
                notifyProgress(listener, 6, "LAN " + host + " không phản hồi, chuyển sang Ngrok TCP " + ngrokHost + ":" + ngrokPort + "...");
                try {
                    sendToHostWithProtocolFallback(ngrokHost, ngrokPort, config, dataFile, jobName, cancelFlag, listener);
                    return;
                } catch (CanonG1010RasterEncoder.CancelledException ce) {
                    throw ce;
                } catch (IOException ngrokErr) {
                    if (!isConnectFailure(ngrokErr) || !config.hasOpenVpnEndpoint()) {
                        if (isConnectFailure(ngrokErr)) {
                            throw new IOException(
                                    "Không thể kết nối qua LAN (" + host + ":" + config.getPort()
                                            + ") lẫn Ngrok TCP (" + ngrokHost + ":" + ngrokPort + ").\n"
                                            + "Kiểm tra đường hầm Ngrok TCP trên Padavan hoặc kết nối mạng."
                            );
                        }
                        throw ngrokErr;
                    }
                }
            }

            // 2) Try OpenVPN endpoint (if mode is OPENVPN or AUTO and remoteVpnIp is configured)
            if (config.hasOpenVpnEndpoint()) {
                String remoteHost = config.getResolvedRemoteHost();
                int remotePort = config.getRemotePort();
                notifyProgress(listener, 7, "Đang thử in từ xa qua OpenVPN " + remoteHost + ":" + remotePort + "...");
                try {
                    sendToHostWithProtocolFallback(remoteHost, remotePort, config, dataFile, jobName, cancelFlag, listener);
                    return;
                } catch (CanonG1010RasterEncoder.CancelledException ce) {
                    throw ce;
                } catch (IOException vpnErr) {
                    if (isConnectFailure(vpnErr)) {
                        throw new IOException(
                                "Không thể kết nối máy in qua LAN (" + host + ":" + config.getPort()
                                        + ") lẫn từ xa (" + remoteHost + ":" + remotePort + ").\n"
                                        + "Hãy kiểm tra: (1) Nếu ở nhà: cùng Wi-Fi với " + host + ", "
                                        + "(2) Nếu dùng Ngrok TCP: kiểm tra 'TCP port forwarding' trên Padavan, "
                                        + "(3) Nếu dùng OpenVPN: đã bật OpenVPN Connect chưa."
                        );
                    }
                    throw vpnErr;
                }
            }
            throw primaryErr;
        }
    }

    private static void sendToHostWithProtocolFallback(String host, int primaryPort, PrinterConfig config, File dataFile,
                                                       String jobName, AtomicBoolean cancelFlag,
                                                       ProgressListener listener) throws IOException {
        if (config.isIpp()) {
            String docFmt = (PrintJobManager.sniffFileMagicType(dataFile) == PrintJob.TYPE_PDF)
                    ? "application/pdf" : "application/octet-stream";
            IppPrintClient.sendPrintJob(host, primaryPort, "/ipp/print", dataFile, docFmt, jobName, 1, cancelFlag, listener);
            return;
        }
        boolean primaryIsLpr = config.isLpr();

        IOException lastError = null;
        for (int attempt = 1; attempt <= MAX_CONNECT_RETRIES; attempt++) {
            checkCancelled(cancelFlag);
            try {
                if (primaryIsLpr) {
                    sendViaLpr(host, primaryPort, config.getLprQueue(), dataFile, jobName, cancelFlag, listener);
                } else {
                    sendViaRaw(host, primaryPort, dataFile, cancelFlag, listener);
                }
                return; // Success!
            } catch (CanonG1010RasterEncoder.CancelledException ce) {
                throw ce;
            } catch (IOException ioe) {
                lastError = ioe;
                if (isConnectFailure(ioe) && attempt < MAX_CONNECT_RETRIES) {
                    long backoffMs = 1500L * attempt;
                    notifyProgress(listener, 5, "Cổng " + primaryPort + " tạm bận (thử lại " + (attempt + 1) + "/" + MAX_CONNECT_RETRIES + ")...");
                    sleepQuietly(backoffMs, cancelFlag);
                    continue;
                }
                break;
            }
        }

        // Only auto-fallback LPR(515) <-> RAW(9100) on standard printer ports (do NOT fallback on custom Ngrok TCP ports!)
        boolean isStandardPort = (primaryPort == PrinterConfig.DEFAULT_LPR_PORT || primaryPort == PrinterConfig.DEFAULT_RAW_PORT);
        if (lastError != null && isConnectFailure(lastError) && isStandardPort) {
            int fallbackPort = primaryIsLpr ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT;
            String fallbackProto = primaryIsLpr ? "RAW" : "LPR";
            notifyProgress(listener, 8, "Cổng " + primaryPort + " không phản hồi, tự động chuyển sang " + fallbackProto + ":" + fallbackPort + "...");
            try {
                if (primaryIsLpr) {
                    sendViaRaw(host, fallbackPort, dataFile, cancelFlag, listener);
                } else {
                    sendViaLpr(host, fallbackPort, config.getLprQueue(), dataFile, jobName, cancelFlag, listener);
                }
                return; // Fallback succeeded!
            } catch (CanonG1010RasterEncoder.CancelledException ce) {
                throw ce;
            } catch (IOException fallbackErr) {
                if (isConnectFailure(fallbackErr)) {
                    throw new IOException(
                            "Không thể kết nối " + host + " (cả LPR:" + PrinterConfig.DEFAULT_LPR_PORT
                                    + " và RAW:" + PrinterConfig.DEFAULT_RAW_PORT + " đều không phản hồi).\n"
                                    + "Hãy kiểm tra: (1) Máy in đã bật nguồn & cắm cáp USB vào router chưa, "
                                    + "(2) Router đã bật dịch vụ máy in LPR/RAW chưa, "
                                    + "(3) Điện thoại đang cùng Wi-Fi hoặc đã bật OpenVPN Connect tới Padavan."
                    );
                }
                throw fallbackErr;
            }
        }

        if (lastError != null) {
            throw lastError;
        }
    }

    private static boolean isConnectionRefused(IOException e) {
        if (e instanceof ConnectException) return true;
        String msg = e.getMessage();
        return msg != null && (msg.contains("ECONNREFUSED") || msg.contains("Connection refused"));
    }

    private static boolean isConnectFailure(IOException e) {
        if (isConnectionRefused(e)) return true;
        if (e instanceof java.net.SocketTimeoutException) return true;
        String msg = e.getMessage();
        return msg != null && (msg.contains("timed out") || msg.contains("EHOSTUNREACH") || msg.contains("failed to connect"));
    }

    private static void sleepQuietly(long ms, AtomicBoolean cancelFlag) throws CanonG1010RasterEncoder.CancelledException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            checkCancelled(cancelFlag);
            try {
                Thread.sleep(150);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new CanonG1010RasterEncoder.CancelledException();
            }
        }
    }

    public static void sendViaLpr(String host, int port, String queueName, File dataFile,
                                  String jobName, AtomicBoolean cancelFlag, ProgressListener listener) throws IOException {
        String queue = (queueName != null && !queueName.trim().isEmpty())
                ? queueName.trim() : PrinterConfig.DEFAULT_LPR_QUEUE;
        String safeJobName = sanitizeAscii(jobName != null ? jobName : "AndroidPrintJob");
        String clientHost = "android";
        String userName = "android";
        int jobNum = JOB_COUNTER.getAndIncrement() % 1000;
        if (jobNum <= 0) {
            jobNum = 1;
        }
        String jobId = String.format(Locale.US, "%03d", jobNum);
        String controlFileName = "cfA" + jobId + clientHost;
        String dataFileName = "dfA" + jobId + clientHost;

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("H").append(clientHost).append("\n");
        controlBuilder.append("P").append(userName).append("\n");
        controlBuilder.append("J").append(safeJobName).append("\n");
        controlBuilder.append("l").append(dataFileName).append("\n");
        controlBuilder.append("U").append(dataFileName).append("\n");
        controlBuilder.append("N").append(safeJobName).append("\n");
        byte[] controlBytes = controlBuilder.toString().getBytes(US_ASCII);

        long dataLength = dataFile.length();

        Socket socket = null;
        InputStream fileIn = null;
        try {
            checkCancelled(cancelFlag);
            notifyProgress(listener, 5, "Đang kết nối LPR " + host + ":" + port + " (" + queue + ")...");
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.setSendBufferSize(BUFFER_SIZE);
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);

            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE);
            InputStream in = new BufferedInputStream(socket.getInputStream());

            // Step 1: Receive printer job command
            out.write(0x02);
            out.write((queue + "\n").getBytes(US_ASCII));
            out.flush();
            expectAck(in, "LPR queue '" + queue + "' bị từ chối");

            // Step 2: Send control file header
            checkCancelled(cancelFlag);
            notifyProgress(listener, 10, "Đang gửi tiêu đề LPR...");
            String ctrlHeader = controlBytes.length + " " + controlFileName + "\n";
            out.write(0x02);
            out.write(ctrlHeader.getBytes(US_ASCII));
            out.flush();
            expectAck(in, "LPR control header bị từ chối");

            // Send control file body + NUL terminator
            out.write(controlBytes);
            out.write(0x00);
            out.flush();
            expectAck(in, "LPR control body bị từ chối");

            // Step 3: Send data file header
            checkCancelled(cancelFlag);
            notifyProgress(listener, 15, "Đang truyền dữ liệu (" + formatSize(dataLength) + ")...");
            String dataHeader = dataLength + " " + dataFileName + "\n";
            out.write(0x03);
            out.write(dataHeader.getBytes(US_ASCII));
            out.flush();
            expectAck(in, "LPR data header bị từ chối");

            // Stream data file bytes
            fileIn = new BufferedInputStream(new FileInputStream(dataFile), BUFFER_SIZE);
            byte[] buffer = new byte[BUFFER_SIZE];
            long totalSent = 0;
            int read;
            int lastPercent = 15;
            while ((read = fileIn.read(buffer)) != -1) {
                checkCancelled(cancelFlag);
                out.write(buffer, 0, read);
                totalSent += read;
                int pct = 15 + (int) ((totalSent * 80L) / Math.max(1L, dataLength));
                if (pct > lastPercent) {
                    lastPercent = pct;
                    notifyProgress(listener, pct, "Đang gửi dữ liệu (" + formatSize(totalSent) + "/" + formatSize(dataLength) + ")...");
                }
            }
            // End-of-data NUL byte
            out.write(0x00);
            out.flush();
            notifyProgress(listener, 97, "Đang chờ router xác nhận hoàn tất...");
            expectAckAllowEof(in, "LPR không nhận được xác nhận sau khi gửi dữ liệu");

            notifyProgress(listener, 100, "Đã gửi lệnh in qua LPR (" + queue + ")!");
        } finally {
            closeQuietly(fileIn);
            closeQuietly(socket);
        }
    }

    public static void sendViaRaw(String host, int port, File dataFile,
                                  AtomicBoolean cancelFlag, ProgressListener listener) throws IOException {
        long dataLength = dataFile.length();
        checkCancelled(cancelFlag);
        // Fast native Rust 32 KiB paced TCP streaming path (zero GC, router-friendly flow control)
        notifyProgress(listener, 10, "Đang truyền RAW tốc độ cao (Rust NDK • " + formatSize(dataLength) + ")...");
        long startNs = System.nanoTime();
        long nativeResult = PrintWorkflowCoordinator.streamRawTcpWithStatus(dataFile, host, port, CONNECT_TIMEOUT_MS);
        if (nativeResult >= 0L) {
            double sec = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
            String speed = formatSize((long) (nativeResult / sec)) + "/s";
            notifyProgress(listener, 100, "Đã truyền xong qua Rust NDK (" + formatSize(dataLength) + " • " + speed + ")!");
            return;
        }
        if (nativeResult == PrintWorkflowCoordinator.STREAM_MID_ERROR) {
            throw new IOException("Kết nối tới máy in " + host + ":" + port + " bị gián đoạn giữa chừng (không tự gửi lặp để tránh in trang thừa).");
        }
        Socket socket = null;
        InputStream fileIn = null;
        Thread drainThread = null;
        final AtomicBoolean drainDone = new AtomicBoolean(false);
        try {
            checkCancelled(cancelFlag);
            notifyProgress(listener, 5, "Đang kết nối RAW " + host + ":" + port + "...");
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setSendBufferSize(BUFFER_SIZE * 2);
            try {
                socket.setSoLinger(true, 60);
            } catch (Exception ignored) {}
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);

            // CRITICAL for ASUS/Padavan p910nd (-b bidirectional mode) + Canon G1010:
            // Continuously drain any printer status bytes returned by the router so Android's
            // TCP receive buffer stays empty. Otherwise, closing the socket with unread bytes
            // sends a TCP RST that makes p910nd abort mid-page!
            final InputStream sockIn = socket.getInputStream();
            drainThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] sink = new byte[1024];
                    try {
                        while (sockIn.read(sink) != -1) {
                            // Discard bidirectional status bytes
                        }
                    } catch (IOException ignored) {
                    } finally {
                        drainDone.set(true);
                    }
                }
            }, "RawPrinterDrain");
            drainThread.setDaemon(true);
            drainThread.start();

            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE);
            fileIn = new BufferedInputStream(new FileInputStream(dataFile), BUFFER_SIZE);

            byte[] buffer = new byte[BUFFER_SIZE];
            long totalSent = 0;
            int read;
            int lastPercent = 10;
            notifyProgress(listener, 10, "Đang truyền RAW (" + formatSize(dataLength) + ")...");
            while ((read = fileIn.read(buffer)) != -1) {
                checkCancelled(cancelFlag);
                out.write(buffer, 0, read);
                out.flush();
                totalSent += read;
                int pct = 10 + (int) ((totalSent * 85L) / Math.max(1L, dataLength));
                if (pct > lastPercent) {
                    lastPercent = pct;
                    notifyProgress(listener, pct, "Đang gửi dữ liệu (" + formatSize(totalSent) + "/" + formatSize(dataLength) + ")...");
                }
            }
            out.flush();
            notifyProgress(listener, 97, "Đang chờ máy in nhận hết dữ liệu...");
            try {
                socket.shutdownOutput();
            } catch (IOException ignored) {
            }

            // Wait for p910nd to finish flushing to USB and close its end (EOF), up to 60s
            long waitDeadline = System.currentTimeMillis() + 60000L;
            while (!drainDone.get() && System.currentTimeMillis() < waitDeadline) {
                checkCancelled(cancelFlag);
                try {
                    drainThread.join(250);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new CanonG1010RasterEncoder.CancelledException();
                }
            }

            notifyProgress(listener, 100, "Đã gửi xong lệnh in qua RAW port " + port + "!");
        } finally {
            closeQuietly(fileIn);
            closeQuietly(socket);
        }
    }

    private static void expectAck(InputStream in, String errorContext) throws IOException {
        int ack = in.read();
        if (ack != 0) {
            throw new IOException(errorContext + " (router trả mã: " + ack + ")");
        }
    }

    private static void expectAckAllowEof(InputStream in, String errorContext) throws IOException {
        int ack = in.read();
        if (ack != 0 && ack != -1) {
            throw new IOException(errorContext + " (router trả mã: " + ack + ")");
        }
    }

    private static void checkCancelled(AtomicBoolean cancelFlag) throws CanonG1010RasterEncoder.CancelledException {
        if ((cancelFlag != null && cancelFlag.get()) || Thread.currentThread().isInterrupted()) {
            throw new CanonG1010RasterEncoder.CancelledException();
        }
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return Math.max(1L, bytes / 1024L) + " KB";
    }

    private static String sanitizeAscii(String input) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length() && sb.length() < 32; i++) {
            char c = input.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            }
        }
        return sb.length() > 0 ? sb.toString() : "document";
    }

    private static void notifyProgress(ProgressListener listener, int percent, String msg) {
        if (listener != null) {
            listener.onProgress(percent, msg);
        }
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try { is.close(); } catch (IOException ignored) {}
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
