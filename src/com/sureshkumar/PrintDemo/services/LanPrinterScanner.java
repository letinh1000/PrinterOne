package com.sureshkumar.PrintDemo.services;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * High-speed concurrent LAN IP Printer Discovery scanner + Bonjour/mDNS (NsdManager).
 * Automatically detects the device's Wi-Fi IPv4 subnet (e.g. 192.168.11.x) and probes
 * all 254 hosts in parallel for LPR (port 515 - ASUS Router FAQ 114024), RAW (port 9100), and IPP (port 631),
 * while simultaneously listening for mDNS/ZeroConf printers (_printer._tcp., _pdl-datastream._tcp., _ipp._tcp.).
 */
public class LanPrinterScanner {

    public static class DiscoveredPrinter {
        public final String ip;
        public final String hostName;
        public final boolean hasLpr515;
        public final boolean hasRaw9100;
        public final boolean hasIpp631;
        public final String serviceName;

        public DiscoveredPrinter(String ip, String hostName, boolean hasLpr515, boolean hasRaw9100, boolean hasIpp631) {
            this(ip, hostName, hasLpr515, hasRaw9100, hasIpp631, null);
        }

        public DiscoveredPrinter(String ip, String hostName, boolean hasLpr515, boolean hasRaw9100,
                                 boolean hasIpp631, String serviceName) {
            this.ip = ip;
            this.hostName = hostName;
            this.hasLpr515 = hasLpr515;
            this.hasRaw9100 = hasRaw9100;
            this.hasIpp631 = hasIpp631;
            this.serviceName = serviceName;
        }

        public String getSuggestedName() {
            if (serviceName != null && !serviceName.trim().isEmpty()) {
                return serviceName.trim();
            }
            if (hasLpr515 && hasRaw9100) {
                return "ASUS Router / Canon Printer (" + ip + ")";
            } else if (hasLpr515) {
                return "LPR Network Printer (" + ip + ")";
            } else if (hasRaw9100) {
                return "RAW Network Printer (" + ip + ")";
            }
            return "Network Printer (" + ip + ")";
        }

        public String getPortsSummary() {
            StringBuilder sb = new StringBuilder();
            if (hasLpr515) sb.append("LPR:515 ");
            if (hasRaw9100) sb.append("RAW:9100 ");
            if (hasIpp631) sb.append("IPP:631");
            return sb.toString().trim();
        }

        public PrinterProfile toProfile() {
            // Prefer RAW (9100 / p910nd) over LPR (515) on routers because RAW 9100 is stateless and more reliable
            String proto = hasRaw9100 ? PrinterConfig.PROTOCOL_RAW : PrinterConfig.PROTOCOL_LPR;
            int port = hasRaw9100 ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT;
            return new PrinterProfile(
                    getSuggestedName(),
                    ip,
                    proto,
                    port,
                    PrinterConfig.DEFAULT_LPR_QUEUE,
                    PrinterConfig.MODE_CANON_G1010_BW
            );
        }
    }

    public interface ScanListener {
        void onScanStarted(String subnetPrefix);
        void onProgress(int scannedHosts, int totalHosts);
        void onPrinterFound(DiscoveredPrinter printer);
        void onScanFinished(List<DiscoveredPrinter> allFound);
    }

    private static final int PROBE_TIMEOUT_MS = 280;
    private static final int THREAD_POOL_SIZE = 48;
    private static final String[] MDNS_TYPES = new String[]{
            "_printer._tcp.",
            "_pdl-datastream._tcp.",
            "_ipp._tcp."
    };

    private ExecutorService executor;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private NsdManager nsdManager;
    private final List<NsdManager.DiscoveryListener> activeNsdListeners = new ArrayList<NsdManager.DiscoveryListener>();

    public static String detectLocalSubnetPrefix(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                int ipInt = info != null ? info.getIpAddress() : 0;
                if (ipInt != 0) {
                    int b1 = ipInt & 0xFF;
                    int b2 = (ipInt >> 8) & 0xFF;
                    int b3 = (ipInt >> 16) & 0xFF;
                    return b1 + "." + b2 + "." + b3 + ".";
                }
            }
        } catch (Exception ignored) {
        }

        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        int lastDot = host != null ? host.lastIndexOf('.') : -1;
                        if (lastDot > 0) {
                            return host.substring(0, lastDot + 1);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        return "192.168.11.";
    }

    public void startScan(Context context, String customSubnetPrefix, final ScanListener listener) {
        stopScan();
        cancelled.set(false);

        final String prefix = (customSubnetPrefix != null && customSubnetPrefix.matches("\\d+\\.\\d+\\.\\d+\\."))
                ? customSubnetPrefix : detectLocalSubnetPrefix(context);

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onScanStarted(prefix);
            }
        });

        final List<DiscoveredPrinter> found = Collections.synchronizedList(new ArrayList<DiscoveredPrinter>());
        final Set<String> seenIps = Collections.synchronizedSet(new HashSet<String>());

        // Start Bonjour / mDNS discovery in parallel
        startMdnsDiscovery(context.getApplicationContext(), found, seenIps, listener);

        final AtomicInteger completed = new AtomicInteger(0);
        final int total = 254;
        executor = Executors.newFixedThreadPool(THREAD_POOL_SIZE);

        for (int host = 1; host <= total; host++) {
            final String targetIp = prefix + host;
            executor.submit(new Runnable() {
                @Override
                public void run() {
                    if (cancelled.get()) return;
                    try {
                        boolean has515 = isPortOpen(targetIp, 515, PROBE_TIMEOUT_MS);
                        boolean has9100 = isPortOpen(targetIp, 9100, PROBE_TIMEOUT_MS);
                        boolean has631 = (!has515 && !has9100) && isPortOpen(targetIp, 631, PROBE_TIMEOUT_MS);

                        if ((has515 || has9100 || has631) && !cancelled.get()) {
                            if (seenIps.add(targetIp)) {
                                String hostName = targetIp;
                                try {
                                    hostName = InetAddress.getByName(targetIp).getHostName();
                                } catch (Exception ignored) {
                                }
                                final DiscoveredPrinter dp = new DiscoveredPrinter(targetIp, hostName, has515, has9100, has631);
                                found.add(dp);
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (listener != null && !cancelled.get()) {
                                            listener.onPrinterFound(dp);
                                        }
                                    }
                                });
                            }
                        }
                    } finally {
                        final int done = completed.incrementAndGet();
                        if (done % 8 == 0 || done == total) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (listener != null && !cancelled.get()) {
                                        listener.onProgress(done, total);
                                    }
                                }
                            });
                        }
                        if (done == total) {
                            stopMdnsDiscovery();
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (listener != null && !cancelled.get()) {
                                        listener.onScanFinished(new ArrayList<DiscoveredPrinter>(found));
                                    }
                                }
                            });
                        }
                    }
                }
            });
        }
    }

    private void startMdnsDiscovery(Context appCtx, final List<DiscoveredPrinter> found,
                                    final Set<String> seenIps, final ScanListener listener) {
        try {
            nsdManager = (NsdManager) appCtx.getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;

            for (final String serviceType : MDNS_TYPES) {
                NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
                    @Override
                    public void onDiscoveryStarted(String regType) {}

                    @Override
                    public void onServiceFound(NsdServiceInfo serviceInfo) {
                        if (cancelled.get() || nsdManager == null) return;
                        try {
                            nsdManager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                                @Override
                                public void onResolveFailed(NsdServiceInfo si, int errorCode) {}

                                @Override
                                public void onServiceResolved(NsdServiceInfo si) {
                                    if (cancelled.get() || si.getHost() == null) return;
                                    String ip = si.getHost().getHostAddress();
                                    if (ip == null || ip.contains(":")) return; // IPv4 preferred
                                    if (seenIps.add(ip)) {
                                        int port = si.getPort();
                                        boolean isLpr = port == 515 || serviceType.contains("_printer");
                                        boolean isRaw = port == 9100 || serviceType.contains("_pdl-datastream");
                                        boolean isIpp = port == 631 || serviceType.contains("_ipp");
                                        final DiscoveredPrinter dp = new DiscoveredPrinter(
                                                ip, ip, isLpr, isRaw, isIpp, si.getServiceName());
                                        found.add(dp);
                                        mainHandler.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (listener != null && !cancelled.get()) {
                                                    listener.onPrinterFound(dp);
                                                }
                                            }
                                        });
                                    }
                                }
                            });
                        } catch (Exception ignored) {}
                    }

                    @Override
                    public void onServiceLost(NsdServiceInfo serviceInfo) {}

                    @Override
                    public void onDiscoveryStopped(String serviceType) {}

                    @Override
                    public void onStartDiscoveryFailed(String serviceType, int errorCode) {}

                    @Override
                    public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                };
                activeNsdListeners.add(dl);
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, dl);
            }
        } catch (Exception ignored) {
        }
    }

    private void stopMdnsDiscovery() {
        if (nsdManager != null) {
            for (NsdManager.DiscoveryListener dl : activeNsdListeners) {
                try {
                    nsdManager.stopServiceDiscovery(dl);
                } catch (Exception ignored) {}
            }
        }
        activeNsdListeners.clear();
    }

    public void stopScan() {
        cancelled.set(true);
        stopMdnsDiscovery();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private static boolean isPortOpen(String ip, int port, int timeoutMs) {
        Socket socket = null;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
