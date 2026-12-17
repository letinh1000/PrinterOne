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
    public static final String PROTOCOL_IPP = "IPP";

    public static final String MODE_CANON_G1010_BW = "CANON_G1010_BW";
    public static final String MODE_CANON_G1010_COLOR = "CANON_G1010_COLOR";
    public static final String MODE_HP_PDF_DIRECT = "HP_PDF_DIRECT";       // HP / Laser Mono (e.g. M402dw)
    public static final String MODE_HP_PDF_COLOR = "HP_PDF_COLOR";         // HP / Brother / Epson Color IP (PDF/PJL)
    public static final String MODE_THERMAL_80MM = "THERMAL_ESCPOS_80";    // ESC/POS Thermal 80mm (576px)
    public static final String MODE_THERMAL_58MM = "THERMAL_ESCPOS_58";    // ESC/POS Thermal 58mm (384px)
    public static final String MODE_THERMAL_TSPL = "THERMAL_TSPL_100X150"; // TSPL/TSPL2 Shipping label 100x150mm
    public static final String MODE_PCL5 = "GENERIC_PCL5";                 // PCL 5 / 5e / 5c (HP/Ricoh/Lexmark/Pantum)
    public static final String MODE_POSTSCRIPT = "GENERIC_POSTSCRIPT";     // PostScript Level 2 / BR-Script / KPDL
    public static final String MODE_BROTHER_BRLASER = "BROTHER_BRLASER";   // Brother Laser GDI (HL/DCP/MFC)
    public static final String MODE_EPSON_ESCP24 = "EPSON_ESCP24";         // Epson ESC/P 24-pin (LQ-310/300+II/350/590)
    public static final String MODE_THERMAL_ZPL = "THERMAL_ZPL";           // Zebra ZPL II (^GFA)
    public static final String MODE_THERMAL_EPL2 = "THERMAL_EPL2";         // Zebra / Eltron EPL2 (GW)
    public static final String MODE_THERMAL_CPCL = "THERMAL_CPCL";         // CPCL Mobile Label (EG)
    public static final String MODE_THERMAL_EZPL = "THERMAL_EZPL";         // Godex EZPL (Q)
    public static final String MODE_THERMAL_BROTHER_QL = "THERMAL_BROTHER_QL"; // Brother QL Raster (300 dpi)
    public static final String MODE_PWG_RASTER = "GENERIC_PWG";            // IEEE PWG-Raster (RaS2)
    public static final String MODE_PCL3 = "GENERIC_PCL3";                 // PCL 3 / PCL 4 Legacy
    public static final String MODE_RAW_PASSTHROUGH = "RAW_PASSTHROUGH";

    public static final String DEFAULT_ROUTER_IP = "192.168.11.10";
    public static final String DEFAULT_VPN_IP = "10.8.0.1";
    public static final int DEFAULT_LPR_PORT = 515;
    public static final int DEFAULT_RAW_PORT = 9100;
    public static final int DEFAULT_IPP_PORT = 631;
    public static final String DEFAULT_LPR_QUEUE = "LPRServer";

    public static final int REMOTE_MODE_OFF = 0;
    public static final int REMOTE_MODE_NGROK = 1;
    public static final int REMOTE_MODE_OPENVPN = 2;
    public static final int REMOTE_MODE_AUTO = 3; // Try OpenVPN -> Ngrok TCP

    private static final String KEY_ROUTER_IP = "asus_router_ip";
    private static final String KEY_VPN_IP = "asus_router_vpn_ip";
    private static final String KEY_VPN_PORT = "asus_router_vpn_port";
    private static final String KEY_VPN_ENABLED = "asus_router_vpn_enabled";
    private static final String KEY_NGROK_ENDPOINT = "asus_router_ngrok_endpoint";
    private static final String KEY_REMOTE_MODE = "asus_router_remote_mode";
    private static final String KEY_PROTOCOL = "asus_printer_protocol";
    private static final String KEY_PORT = "asus_printer_port";
    private static final String KEY_LPR_QUEUE = "asus_lpr_queue";
    private static final String KEY_PRINT_MODE = "asus_print_mode";

    private String routerIp;
    private String remoteVpnIp;
    private int remotePort; // 0 = same as local port
    private boolean remoteEnabled;
    private String ngrokEndpoint; // Per-printer Ngrok TCP endpoint (e.g. tcp://0.tcp.ap.ngrok.io:14523)
    private int remoteMode;
    private String protocol;
    private int port;
    private String lprQueue;
    private String printMode;

    public PrinterConfig() {
        this.routerIp = DEFAULT_ROUTER_IP;
        this.remoteVpnIp = DEFAULT_VPN_IP;
        this.remotePort = 0;
        this.remoteEnabled = true;
        this.ngrokEndpoint = "";
        this.remoteMode = REMOTE_MODE_AUTO;
        this.protocol = PROTOCOL_LPR;
        this.port = DEFAULT_LPR_PORT;
        this.lprQueue = DEFAULT_LPR_QUEUE;
        this.printMode = MODE_CANON_G1010_BW;
    }

    public PrinterConfig(String routerIp, String protocol, int port, String lprQueue, String printMode) {
        this(routerIp, DEFAULT_VPN_IP, 0, true, "", REMOTE_MODE_AUTO, protocol, port, lprQueue, printMode);
    }

    public PrinterConfig(String routerIp, String remoteVpnIp, String protocol, int port, String lprQueue, String printMode) {
        this(routerIp, remoteVpnIp, 0, remoteVpnIp != null && !remoteVpnIp.trim().isEmpty(), "", REMOTE_MODE_AUTO, protocol, port, lprQueue, printMode);
    }

    public PrinterConfig(String routerIp, String remoteVpnIp, int remotePort, boolean remoteEnabled,
                         String protocol, int port, String lprQueue, String printMode) {
        this(routerIp, remoteVpnIp, remotePort, remoteEnabled, "", remoteEnabled ? REMOTE_MODE_AUTO : REMOTE_MODE_OFF,
                protocol, port, lprQueue, printMode);
    }

    public PrinterConfig(String routerIp, String remoteVpnIp, int remotePort, boolean remoteEnabled,
                         String ngrokEndpoint, int remoteMode,
                         String protocol, int port, String lprQueue, String printMode) {
        this.routerIp = (routerIp != null && !routerIp.trim().isEmpty()) ? routerIp.trim() : DEFAULT_ROUTER_IP;
        this.remoteVpnIp = (remoteVpnIp != null) ? remoteVpnIp.trim() : "";
        this.remotePort = Math.max(0, remotePort);
        this.remoteEnabled = remoteEnabled;
        this.ngrokEndpoint = (ngrokEndpoint != null) ? ngrokEndpoint.trim() : "";
        this.remoteMode = remoteEnabled ? remoteMode : REMOTE_MODE_OFF;
        this.protocol = PROTOCOL_IPP.equalsIgnoreCase(protocol) ? PROTOCOL_IPP
                : (PROTOCOL_RAW.equalsIgnoreCase(protocol) ? PROTOCOL_RAW : PROTOCOL_LPR);
        int defP = PROTOCOL_IPP.equals(this.protocol) ? DEFAULT_IPP_PORT
                : (PROTOCOL_RAW.equals(this.protocol) ? DEFAULT_RAW_PORT : DEFAULT_LPR_PORT);
        this.port = port > 0 ? port : defP;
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

    public String getNgrokEndpoint() {
        return ngrokEndpoint != null ? ngrokEndpoint : "";
    }

    public void setNgrokEndpoint(String ngrokEndpoint) {
        this.ngrokEndpoint = (ngrokEndpoint != null) ? ngrokEndpoint.trim() : "";
    }

    public int getRemoteMode() {
        return remoteEnabled ? remoteMode : REMOTE_MODE_OFF;
    }

    public void setRemoteMode(int remoteMode) {
        this.remoteMode = remoteMode;
        this.remoteEnabled = (remoteMode != REMOTE_MODE_OFF);
    }

    public String getResolvedNgrokHost() {
        return parseHost(getNgrokEndpoint());
    }

    public int getResolvedNgrokPort() {
        int parsed = parsePort(getNgrokEndpoint());
        return parsed > 0 ? parsed : port;
    }

    public boolean hasNgrokEndpoint() {
        int m = getRemoteMode();
        if (m != REMOTE_MODE_NGROK && m != REMOTE_MODE_AUTO) return false;
        String host = getResolvedNgrokHost();
        return !host.isEmpty();
    }

    public String getResolvedRemoteHost() {
        return parseHost(getRemoteVpnIp());
    }

    public int getRemotePort() {
        if (remotePort > 0) return remotePort;
        int parsed = parsePort(getRemoteVpnIp());
        return parsed > 0 ? parsed : port;
    }

    public static String parseHost(String raw) {
        if (raw == null) return "";
        String cleaned = stripSchemeAndPath(raw);
        if (cleaned.isEmpty()) return "";
        int colon = cleaned.lastIndexOf(':');
        if (colon > 0 && colon < cleaned.length() - 1) {
            String portPart = cleaned.substring(colon + 1);
            if (isDigitsOnly(portPart)) {
                return cleaned.substring(0, colon).trim();
            }
        }
        return cleaned;
    }

    public static int parsePort(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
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
        return 0;
    }

    public boolean hasOpenVpnEndpoint() {
        int m = getRemoteMode();
        if (m != REMOTE_MODE_OPENVPN && m != REMOTE_MODE_AUTO) return false;
        String host = getResolvedRemoteHost();
        if (host.isEmpty()) return false;
        return !host.equals(routerIp) || getRemotePort() != port;
    }

    public boolean hasAnyRemoteEndpoint() {
        return hasNgrokEndpoint() || hasOpenVpnEndpoint();
    }

    public static String getRemoteModeName(int mode) {
        if (mode == REMOTE_MODE_NGROK) return "Ngrok TCP (Qua Internet - Không cần VPN)";
        if (mode == REMOTE_MODE_OPENVPN) return "OpenVPN Server (Padavan)";
        if (mode == REMOTE_MODE_AUTO) return "Tự động (Ngrok TCP + OpenVPN)";
        return "Tắt (Chỉ in mạng LAN nội bộ)";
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
        this.protocol = PROTOCOL_IPP.equalsIgnoreCase(protocol) ? PROTOCOL_IPP
                : (PROTOCOL_RAW.equalsIgnoreCase(protocol) ? PROTOCOL_RAW : PROTOCOL_LPR);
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

    public boolean isIpp() {
        return PROTOCOL_IPP.equalsIgnoreCase(protocol);
    }

    public boolean isThermalEscPos() {
        return MODE_THERMAL_80MM.equalsIgnoreCase(printMode)
                || MODE_THERMAL_58MM.equalsIgnoreCase(printMode);
    }

    public int getThermalWidthPx() {
        return MODE_THERMAL_58MM.equalsIgnoreCase(printMode)
                ? ThermalEscPosEncoder.WIDTH_58MM_PX : ThermalEscPosEncoder.WIDTH_80MM_PX;
    }

    public boolean isColorMode() {
        return MODE_CANON_G1010_COLOR.equalsIgnoreCase(printMode);
    }

    public boolean isHpPdfDirect() {
        return MODE_HP_PDF_DIRECT.equalsIgnoreCase(printMode)
                || MODE_HP_PDF_COLOR.equalsIgnoreCase(printMode);
    }

    public boolean isRawPassthrough() {
        return MODE_RAW_PASSTHROUGH.equalsIgnoreCase(printMode);
    }

    /**
     * Returns true if this printer's driver/model supports Color printing (e.g. Canon G-series, Color IP PDF).
     * Monochrome laser & thermal printers return false.
     */
    public boolean isThermalTspl() {
        return MODE_THERMAL_TSPL.equalsIgnoreCase(printMode);
    }

    public boolean supportsColor() {
        if (MODE_HP_PDF_DIRECT.equalsIgnoreCase(printMode)) return false;
        if (isThermalEscPos() || isThermalTspl()) return false;
        if (MODE_RAW_PASSTHROUGH.equalsIgnoreCase(printMode)) return false;
        return true;
    }

    public int getUniversalRustDriverId() {
        if (MODE_PCL5.equalsIgnoreCase(printMode)) return 1;
        if (MODE_POSTSCRIPT.equalsIgnoreCase(printMode)) return 2;
        if (MODE_BROTHER_BRLASER.equalsIgnoreCase(printMode)) return 3;
        if (MODE_EPSON_ESCP24.equalsIgnoreCase(printMode)) return 4;
        if (MODE_THERMAL_ZPL.equalsIgnoreCase(printMode)) return 5;
        if (MODE_THERMAL_EPL2.equalsIgnoreCase(printMode)) return 6;
        if (MODE_THERMAL_CPCL.equalsIgnoreCase(printMode)) return 7;
        if (MODE_THERMAL_EZPL.equalsIgnoreCase(printMode)) return 8;
        if (MODE_THERMAL_BROTHER_QL.equalsIgnoreCase(printMode)) return 9;
        if (MODE_PWG_RASTER.equalsIgnoreCase(printMode)) return 10;
        if (MODE_PCL3.equalsIgnoreCase(printMode)) return 11;
        return 0;
    }

    /**
     * Smart driver auto-detection based on printer name / model string.
     */
    public static String suggestDriverForName(String printerName) {
        if (printerName == null || printerName.trim().isEmpty()) return MODE_CANON_G1010_BW;
        String lower = printerName.toLowerCase();
        // Brother QL thermal label printers
        if (lower.contains("ql-5") || lower.contains("ql-6") || lower.contains("ql-7")
                || lower.contains("ql-8") || lower.contains("brother ql")) {
            return MODE_THERMAL_BROTHER_QL;
        }
        // Zebra ZPL II / EPL2 / CPCL / Godex EZPL
        if (lower.contains("zpl") || lower.contains("zebra") || lower.contains("zd2")
                || lower.contains("zd4") || lower.contains("zd6") || lower.contains("gk420")
                || lower.contains("zt230") || lower.contains("zt410") || lower.contains("honeywell")
                || lower.contains("pc42")) {
            return MODE_THERMAL_ZPL;
        }
        if (lower.contains("epl") || lower.contains("lp2844") || lower.contains("tlp2844") || lower.contains("eltron")) {
            return MODE_THERMAL_EPL2;
        }
        if (lower.contains("cpcl") || lower.contains("qln") || lower.contains("rw420") || lower.contains("spp-")) {
            return MODE_THERMAL_CPCL;
        }
        if (lower.contains("ezpl") || lower.contains("godex") || lower.contains("g500")
                || lower.contains("g300") || lower.contains("ez1100") || lower.contains("rt700")) {
            return MODE_THERMAL_EZPL;
        }
        // TSPL/TSPL2 Shipping label printers (XP-420B/470B/350B/365B, HPRT N41, TSC, Gprinter)
        if (lower.contains("420b") || lower.contains("470b") || lower.contains("490b")
                || lower.contains("350b") || lower.contains("365b") || lower.contains("tspl")
                || lower.contains("gprinter") || lower.contains("tsc") || lower.contains("n41")
                || lower.contains("label") || lower.contains("tem")) {
            return MODE_THERMAL_TSPL;
        }
        // Thermal ESC/POS receipt printers
        if (lower.contains("58mm") || lower.contains("xp-58") || lower.contains("k58")) {
            return MODE_THERMAL_58MM;
        }
        if (lower.contains("xprinter") || lower.contains("80mm") || lower.contains("zywell")
                || lower.contains("hprt") || lower.contains("thermal") || lower.contains("escpos")
                || lower.contains("pos-") || lower.contains("bill") || lower.contains("tm-t")) {
            return MODE_THERMAL_80MM;
        }
        // Epson 24-pin Dot Matrix (LQ-310, LQ-300+II, LQ-350, LQ-590, LQ-2190)
        if (lower.contains("lq-3") || lower.contains("lq-5") || lower.contains("lq-6")
                || lower.contains("lq-2") || lower.contains("escp") || lower.contains("kim")) {
            return MODE_EPSON_ESCP24;
        }
        // Brother Laser GDI (brlaser)
        if (lower.contains("hl-11") || lower.contains("hl-12") || lower.contains("hl-20")
                || lower.contains("hl-21") || lower.contains("hl-22") || lower.contains("hl-l23")
                || lower.contains("dcp-15") || lower.contains("dcp-16") || lower.contains("dcp-70")
                || lower.contains("dcp-l25") || lower.contains("mfc-73") || lower.contains("mfc-l27")
                || lower.contains("brlaser")) {
            return MODE_BROTHER_BRLASER;
        }
        // PostScript / BR-Script / KPDL (Kyocera, Brother Enterprise)
        if (lower.contains("postscript") || lower.contains("br-script") || lower.contains("kpdl")
                || lower.contains("kyocera") || lower.contains("ecosys") || lower.contains("hl-l5")) {
            return MODE_POSTSCRIPT;
        }
        // PCL 5 / PCL 3 / PWG-Raster
        if (lower.contains("pcl5") || lower.contains("1320") || lower.contains("p2015")
                || lower.contains("p2055") || lower.contains("ricoh") || lower.contains("lexmark")
                || lower.contains("pantum") || lower.contains("xerox")) {
            return MODE_PCL5;
        }
        if (lower.contains("pcl3") || lower.contains("pcl4")) {
            return MODE_PCL3;
        }
        if (lower.contains("pwg") || lower.contains("urf")) {
            return MODE_PWG_RASTER;
        }
        // Canon PIXMA G-series / Inkjet / Padavan router
        if (lower.contains("canon") || lower.contains("g1010") || lower.contains("g2010")
                || lower.contains("g3010") || lower.contains("pixma")) {
            return MODE_CANON_G1010_BW;
        }
        // Color IP printers (Color LaserJet, OfficeJet, DeskJet, Smart Tank, Epson EcoTank, Brother Color)
        if (lower.contains("color") || lower.contains("officejet") || lower.contains("deskjet")
                || lower.contains("envy") || lower.contains("smart tank") || lower.contains("ecotank")
                || lower.contains("epson")) {
            return MODE_HP_PDF_COLOR;
        }
        // Monochrome Laser printers & ESP32 AirPrint
        if (lower.contains("hp") || lower.contains("m402") || lower.contains("m404") || lower.contains("m426")
                || lower.contains("m428") || lower.contains("m102") || lower.contains("m12") || lower.contains("laser")
                || lower.contains("brother") || lower.contains("esp32") || lower.contains("airprint")
                || lower.contains("lbp")) {
            return MODE_HP_PDF_DIRECT;
        }
        return MODE_CANON_G1010_BW;
    }

    public static String getDriverDisplayName(String mode) {
        if (MODE_HP_PDF_DIRECT.equalsIgnoreCase(mode)) return "HP / Laser / AirPrint Đơn sắc (PDF/PJL)";
        if (MODE_HP_PDF_COLOR.equalsIgnoreCase(mode)) return "HP / Epson / AirPrint Màu (PDF/PJL)";
        if (MODE_PCL5.equalsIgnoreCase(mode)) return "Văn phòng chuẩn PCL 5/5e (HP/Ricoh/Pantum/Lexmark)";
        if (MODE_POSTSCRIPT.equalsIgnoreCase(mode)) return "PostScript L2 / BR-Script / Kyocera KPDL";
        if (MODE_BROTHER_BRLASER.equalsIgnoreCase(mode)) return "Brother Laser GDI (brlaser: HL/DCP/MFC)";
        if (MODE_EPSON_ESCP24.equalsIgnoreCase(mode)) return "Máy in kim Epson LQ 24-pin (ESC/P)";
        if (MODE_PWG_RASTER.equalsIgnoreCase(mode)) return "IEEE PWG-Raster Driverless (RaS2)";
        if (MODE_PCL3.equalsIgnoreCase(mode)) return "PCL 3 / PCL 4 (HP DeskJet / LaserJet đời cũ)";
        if (MODE_THERMAL_TSPL.equalsIgnoreCase(mode)) return "Tem vận đơn TSPL/TSPL2 (XP-420B/470B/TSC)";
        if (MODE_THERMAL_ZPL.equalsIgnoreCase(mode)) return "Tem công nghiệp Zebra ZPL II (ZD/GK/ZT/Honeywell)";
        if (MODE_THERMAL_EPL2.equalsIgnoreCase(mode)) return "Tem Zebra / Eltron EPL2 (LP2844/TLP2844)";
        if (MODE_THERMAL_CPCL.equalsIgnoreCase(mode)) return "Tem di động CPCL (Zebra QLn/HPRT/Bixolon)";
        if (MODE_THERMAL_EZPL.equalsIgnoreCase(mode)) return "Tem Godex EZPL (G500/G300/EZ1100+/RT700)";
        if (MODE_THERMAL_BROTHER_QL.equalsIgnoreCase(mode)) return "Tem Brother QL Raster (QL-500 → QL-820NWB)";
        if (MODE_THERMAL_80MM.equalsIgnoreCase(mode)) return "Hóa đơn nhiệt ESC/POS 80mm (K80)";
        if (MODE_THERMAL_58MM.equalsIgnoreCase(mode)) return "Hóa đơn nhiệt ESC/POS 58mm (K58)";
        if (MODE_CANON_G1010_COLOR.equalsIgnoreCase(mode)) return "Canon PIXMA G-series (Màu mặc định)";
        if (MODE_RAW_PASSTHROUGH.equalsIgnoreCase(mode)) return "Raw Pass-through (.prn / .pcl / TSPL)";
        return "Canon PIXMA G-series (Đen trắng / Màu)";
    }

    public void save(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        prefs.edit()
                .putString(KEY_ROUTER_IP, routerIp)
                .putString(KEY_VPN_IP, getRemoteVpnIp())
                .putInt(KEY_VPN_PORT, remotePort)
                .putBoolean(KEY_VPN_ENABLED, remoteEnabled)
                .putString(KEY_NGROK_ENDPOINT, getNgrokEndpoint())
                .putInt(KEY_REMOTE_MODE, getRemoteMode())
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
        String ngrok = prefs.getString(KEY_NGROK_ENDPOINT, "");
        int rMode = prefs.getInt(KEY_REMOTE_MODE, vpnEnabled ? REMOTE_MODE_AUTO : REMOTE_MODE_OFF);
        String proto = prefs.getString(KEY_PROTOCOL, PROTOCOL_LPR);
        int defaultPort = PROTOCOL_RAW.equalsIgnoreCase(proto) ? DEFAULT_RAW_PORT : DEFAULT_LPR_PORT;
        int port = prefs.getInt(KEY_PORT, defaultPort);
        String queue = prefs.getString(KEY_LPR_QUEUE, DEFAULT_LPR_QUEUE);
        String mode = prefs.getString(KEY_PRINT_MODE, MODE_CANON_G1010_BW);
        return new PrinterConfig(ip, vpnIp, vpnPort, vpnEnabled, ngrok, rMode, proto, port, queue, mode);
    }
}
