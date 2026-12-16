package com.sureshkumar.PrintDemo.services;

import android.content.Context;
import android.content.SharedPreferences;
import com.sureshkumar.PrintDemo.Constants;

/**
 * Configuration for printing to a USB printer (Canon PIXMA G1010)
 * connected to an ASUS / Padavan wireless router via LPR (FAQ 114024) or RAW TCP/IP.
 */
public class PrinterConfig {

    public static final String PROTOCOL_LPR = "LPR";
    public static final String PROTOCOL_RAW = "RAW";

    public static final String MODE_CANON_G1010_BW = "CANON_G1010_BW";
    public static final String MODE_CANON_G1010_COLOR = "CANON_G1010_COLOR";
    public static final String MODE_HP_PDF_DIRECT = "HP_PDF_DIRECT";
    public static final String MODE_RAW_PASSTHROUGH = "RAW_PASSTHROUGH";

    public static final String DEFAULT_ROUTER_IP = "192.168.11.10";
    public static final String DEFAULT_VPN_IP = "10.8.0.1";
    public static final int DEFAULT_LPR_PORT = 515;
    public static final int DEFAULT_RAW_PORT = 9100;
    public static final String DEFAULT_LPR_QUEUE = "LPRServer";

    private static final String KEY_ROUTER_IP = "asus_router_ip";
    private static final String KEY_VPN_IP = "asus_router_vpn_ip";
    private static final String KEY_VPN_PORT = "asus_router_vpn_port";
    private static final String KEY_VPN_ENABLED = "asus_router_vpn_enabled";
    private static final String KEY_PROTOCOL = "asus_printer_protocol";
    private static final String KEY_PORT = "asus_printer_port";
    private static final String KEY_LPR_QUEUE = "asus_lpr_queue";
    private static final String KEY_PRINT_MODE = "asus_print_mode";

    private String routerIp;
    private String remoteVpnIp;
    private int remotePort; // 0 = same as local port
    private boolean remoteEnabled;
    private String protocol;
    private int port;
    private String lprQueue;
    private String printMode;

    public PrinterConfig() {
        this.routerIp = DEFAULT_ROUTER_IP;
        this.remoteVpnIp = DEFAULT_VPN_IP;
        this.remotePort = 0;
        this.remoteEnabled = true;
        this.protocol = PROTOCOL_LPR;
        this.port = DEFAULT_LPR_PORT;
        this.lprQueue = DEFAULT_LPR_QUEUE;
        this.printMode = MODE_CANON_G1010_BW;
    }

    public PrinterConfig(String routerIp, String protocol, int port, String lprQueue, String printMode) {
        this(routerIp, DEFAULT_VPN_IP, 0, true, protocol, port, lprQueue, printMode);
    }

    public PrinterConfig(String routerIp, String remoteVpnIp, String protocol, int port, String lprQueue, String printMode) {
        this(routerIp, remoteVpnIp, 0, remoteVpnIp != null && !remoteVpnIp.trim().isEmpty(), protocol, port, lprQueue, printMode);
    }

    public PrinterConfig(String routerIp, String remoteVpnIp, int remotePort, boolean remoteEnabled,
                         String protocol, int port, String lprQueue, String printMode) {
        this.routerIp = (routerIp != null && !routerIp.trim().isEmpty()) ? routerIp.trim() : DEFAULT_ROUTER_IP;
        this.remoteVpnIp = (remoteVpnIp != null) ? remoteVpnIp.trim() : "";
        this.remotePort = Math.max(0, remotePort);
        this.remoteEnabled = remoteEnabled;
        this.protocol = PROTOCOL_RAW.equalsIgnoreCase(protocol) ? PROTOCOL_RAW : PROTOCOL_LPR;
        this.port = port > 0 ? port : (PROTOCOL_RAW.equals(this.protocol) ? DEFAULT_RAW_PORT : DEFAULT_LPR_PORT);
        this.lprQueue = (lprQueue != null && !lprQueue.trim().isEmpty()) ? lprQueue.trim() : DEFAULT_LPR_QUEUE;
        this.printMode = (printMode != null && !printMode.trim().isEmpty()) ? printMode.trim() : MODE_CANON_G1010_BW;
    }

    public String getRouterIp() {
        return routerIp;
    }

    public void setRouterIp(String routerIp) {
        this.routerIp = routerIp;
    }

    public String getRemoteVpnIp() {
        return remoteVpnIp != null ? remoteVpnIp : "";
    }

    /**
     * Parses a remote endpoint that may be a raw IP ("10.8.0.1"), hostname ("my.ddns.net"),
     * or a pasted Ngrok TCP URL ("tcp://0.tcp.ap.ngrok.io:14523" or "server.ngrok.cc:12345").
     */
    public String getResolvedRemoteHost() {
        String raw = getRemoteVpnIp().trim();
        if (raw.isEmpty()) return "";
        String cleaned = stripSchemeAndPath(raw);
        int colon = cleaned.lastIndexOf(':');
        if (colon > 0 && colon < cleaned.length() - 1) {
            String portPart = cleaned.substring(colon + 1);
            if (isDigitsOnly(portPart)) {
                return cleaned.substring(0, colon).trim();
            }
        }
        return cleaned;
    }

    public int getRemotePort() {
        if (remotePort > 0) return remotePort;
        String raw = getRemoteVpnIp().trim();
        if (!raw.isEmpty()) {
            String cleaned = stripSchemeAndPath(raw);
            int colon = cleaned.lastIndexOf(':');
            if (colon > 0 && colon < cleaned.length() - 1) {
                String portPart = cleaned.substring(colon + 1);
                if (isDigitsOnly(portPart)) {
                    try {
                        int parsed = Integer.parseInt(portPart);
                        if (parsed > 0 && parsed <= 65535) return parsed;
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return port;
    }

    private static String stripSchemeAndPath(String input) {
        String s = input.trim();
        int schemeIdx = s.indexOf("://");
        if (schemeIdx >= 0) {
            s = s.substring(schemeIdx + 3);
        }
        int slashIdx = s.indexOf('/');
        if (slashIdx >= 0) {
            s = s.substring(0, slashIdx);
        }
        return s.trim();
    }

    private static boolean isDigitsOnly(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public void setRemoteVpnIp(String remoteVpnIp) {
        this.remoteVpnIp = (remoteVpnIp != null) ? remoteVpnIp.trim() : "";
    }

    public int getRawRemotePort() {
        return remotePort;
    }

    public void setRemotePort(int remotePort) {
        this.remotePort = Math.max(0, remotePort);
    }

    public boolean isRemoteEnabled() {
        return remoteEnabled;
    }

    public void setRemoteEnabled(boolean remoteEnabled) {
        this.remoteEnabled = remoteEnabled;
    }

    public boolean hasRemoteVpnIp() {
        if (!remoteEnabled) return false;
        String host = getResolvedRemoteHost();
        if (host.isEmpty()) return false;
        return !host.equals(routerIp) || getRemotePort() != port;
    }

    public String getProtocol() {
        return protocol;
    }

    public void setProtocol(String protocol) {
        this.protocol = PROTOCOL_RAW.equalsIgnoreCase(protocol) ? PROTOCOL_RAW : PROTOCOL_LPR;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getLprQueue() {
        return lprQueue;
    }

    public void setLprQueue(String lprQueue) {
        this.lprQueue = lprQueue;
    }

    public String getPrintMode() {
        return printMode;
    }

    public void setPrintMode(String printMode) {
        this.printMode = printMode;
    }

    public boolean isLpr() {
        return PROTOCOL_LPR.equalsIgnoreCase(protocol);
    }

    public boolean isColorMode() {
        return MODE_CANON_G1010_COLOR.equalsIgnoreCase(printMode);
    }

    public boolean isHpPdfDirect() {
        return MODE_HP_PDF_DIRECT.equalsIgnoreCase(printMode);
    }

    public boolean isRawPassthrough() {
        return MODE_RAW_PASSTHROUGH.equalsIgnoreCase(printMode);
    }

    public void save(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        prefs.edit()
                .putString(KEY_ROUTER_IP, routerIp)
                .putString(KEY_VPN_IP, getRemoteVpnIp())
                .putInt(KEY_VPN_PORT, remotePort)
                .putBoolean(KEY_VPN_ENABLED, remoteEnabled)
                .putString(KEY_PROTOCOL, protocol)
                .putInt(KEY_PORT, port)
                .putString(KEY_LPR_QUEUE, lprQueue)
                .putString(KEY_PRINT_MODE, printMode)
                .apply();
    }

    public static PrinterConfig load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        String ip = prefs.getString(KEY_ROUTER_IP, DEFAULT_ROUTER_IP);
        String vpnIp = prefs.getString(KEY_VPN_IP, DEFAULT_VPN_IP);
        int vpnPort = prefs.getInt(KEY_VPN_PORT, 0);
        boolean vpnEnabled = prefs.getBoolean(KEY_VPN_ENABLED, true);
        String proto = prefs.getString(KEY_PROTOCOL, PROTOCOL_LPR);
        int defaultPort = PROTOCOL_RAW.equalsIgnoreCase(proto) ? DEFAULT_RAW_PORT : DEFAULT_LPR_PORT;
        int port = prefs.getInt(KEY_PORT, defaultPort);
        String queue = prefs.getString(KEY_LPR_QUEUE, DEFAULT_LPR_QUEUE);
        String mode = prefs.getString(KEY_PRINT_MODE, MODE_CANON_G1010_BW);
        return new PrinterConfig(ip, vpnIp, vpnPort, vpnEnabled, proto, port, queue, mode);
    }
}
