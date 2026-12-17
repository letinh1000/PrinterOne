package com.sureshkumar.PrintDemo.services;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sureshkumar.PrintDemo.Constants;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Represents a saved or discovered IP printer profile (ASUS Router LPR/RAW, Canon G1010, etc.).
 */
public class PrinterProfile {

    private String id;
    private String name;
    private String ip;
    private String remoteVpnIp;    // Per-printer OpenVPN IP / DDNS
    private int remotePort;        // Per-printer OpenVPN remote port (0 = same as local port)
    private Boolean remoteEnabled; // Per-printer toggle (legacy compatibility)
    private String ngrokEndpoint;  // Per-printer Ngrok TCP endpoint (e.g. tcp://0.tcp.ap.ngrok.io:14523)
    private Integer remoteMode;    // Per-printer mode: OFF / NGROK / OPENVPN / AUTO
    private String protocol;      // LPR or RAW
    private int port;          // 515 or 9100
    private String queueName;  // LPRServer (for ASUS routers)
    private String printMode;  // CANON_G1010_BW, CANON_G1010_COLOR, RAW_PASSTHROUGH
    private int copies;
    private boolean online;

    public PrinterProfile() {
        this.id = UUID.randomUUID().toString();
        this.name = "Canon G1010 (ASUS Router)";
        this.ip = PrinterConfig.DEFAULT_ROUTER_IP;
        this.remoteVpnIp = PrinterConfig.DEFAULT_VPN_IP;
        this.protocol = PrinterConfig.PROTOCOL_LPR;
        this.port = PrinterConfig.DEFAULT_LPR_PORT;
        this.queueName = PrinterConfig.DEFAULT_LPR_QUEUE;
        this.printMode = PrinterConfig.MODE_CANON_G1010_BW;
        this.copies = 1;
        this.online = false;
    }

    public PrinterProfile(String name, String ip, String protocol, int port, String queueName, String printMode) {
        this.id = UUID.randomUUID().toString();
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : ("Printer " + ip);
        this.ip = (ip != null && !ip.trim().isEmpty()) ? ip.trim() : PrinterConfig.DEFAULT_ROUTER_IP;
        this.remoteVpnIp = PrinterConfig.DEFAULT_VPN_IP;
        this.protocol = PrinterConfig.PROTOCOL_IPP.equalsIgnoreCase(protocol)
                ? PrinterConfig.PROTOCOL_IPP
                : (PrinterConfig.PROTOCOL_RAW.equalsIgnoreCase(protocol)
                ? PrinterConfig.PROTOCOL_RAW : PrinterConfig.PROTOCOL_LPR);
        int defP = PrinterConfig.PROTOCOL_IPP.equals(this.protocol)
                ? PrinterConfig.DEFAULT_IPP_PORT
                : (PrinterConfig.PROTOCOL_RAW.equals(this.protocol)
                ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT);
        this.port = port > 0 ? port : defP;
        this.queueName = (queueName != null && !queueName.trim().isEmpty())
                ? queueName.trim() : PrinterConfig.DEFAULT_LPR_QUEUE;
        this.printMode = (printMode != null && !printMode.trim().isEmpty())
                ? printMode.trim() : PrinterConfig.MODE_CANON_G1010_BW;
        this.copies = 1;
        this.online = false;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getIp() { return ip; }
    public void setIp(String ip) { this.ip = ip; }

    public String getRemoteVpnIp() {
        return (remoteVpnIp != null && !remoteVpnIp.trim().isEmpty()) ? remoteVpnIp.trim() : "";
    }
    public void setRemoteVpnIp(String remoteVpnIp) {
        this.remoteVpnIp = (remoteVpnIp != null) ? remoteVpnIp.trim() : "";
    }

    public int getRemotePort() {
        return remotePort > 0 ? remotePort : port;
    }
    public int getRawRemotePort() {
        return remotePort;
    }
    public void setRemotePort(int remotePort) {
        this.remotePort = Math.max(0, remotePort);
    }

    public boolean isRemoteEnabled() {
        if (remoteEnabled != null) return remoteEnabled.booleanValue();
        return !getRemoteVpnIp().isEmpty();
    }
    public void setRemoteEnabled(boolean enabled) {
        this.remoteEnabled = enabled;
    }

    public boolean isHpPrinter() {
        return PrinterConfig.MODE_HP_PDF_DIRECT.equalsIgnoreCase(printMode)
                || PrinterConfig.MODE_HP_PDF_COLOR.equalsIgnoreCase(printMode);
    }

    public boolean supportsColor() {
        return toPrinterConfig().supportsColor();
    }

    public String getProtocol() { return protocol; }
    public void setProtocol(String protocol) { this.protocol = protocol; }

    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }

    public String getQueueName() { return queueName; }
    public void setQueueName(String queueName) { this.queueName = queueName; }

    public String getPrintMode() { return printMode; }
    public void setPrintMode(String printMode) { this.printMode = printMode; }

    public int getCopies() { return copies > 0 ? copies : 1; }
    public void setCopies(int copies) { this.copies = Math.max(1, Math.min(20, copies)); }

    public boolean isOnline() { return online; }
    public void setOnline(boolean online) { this.online = online; }

    public boolean isLpr() {
        return PrinterConfig.PROTOCOL_LPR.equalsIgnoreCase(protocol);
    }

    public boolean isIpp() {
        return PrinterConfig.PROTOCOL_IPP.equalsIgnoreCase(protocol);
    }

    public String getNgrokEndpoint() {
        return (ngrokEndpoint != null) ? ngrokEndpoint.trim() : "";
    }
    public void setNgrokEndpoint(String ngrokEndpoint) {
        this.ngrokEndpoint = (ngrokEndpoint != null) ? ngrokEndpoint.trim() : "";
    }

    public int getRemoteMode() {
        if (remoteMode != null) return remoteMode.intValue();
        return isRemoteEnabled() ? PrinterConfig.REMOTE_MODE_AUTO : PrinterConfig.REMOTE_MODE_OFF;
    }
    public void setRemoteMode(int mode) {
        this.remoteMode = mode;
        this.remoteEnabled = (mode != PrinterConfig.REMOTE_MODE_OFF);
    }

    public PrinterConfig toPrinterConfig() {
        return new PrinterConfig(ip, getRemoteVpnIp(), remotePort, isRemoteEnabled(),
                getNgrokEndpoint(), getRemoteMode(), protocol, port, queueName, printMode);
    }

    public String getSubtitle() {
        String driverTag;
        if (PrinterConfig.MODE_HP_PDF_DIRECT.equalsIgnoreCase(printMode)) driverTag = isIpp() ? "IPP/AirPrint Đơn sắc" : "HP Laser Đen trắng";
        else if (PrinterConfig.MODE_HP_PDF_COLOR.equalsIgnoreCase(printMode)) driverTag = isIpp() ? "IPP/AirPrint Màu" : "IP Màu PDF/PJL";
        else if (PrinterConfig.MODE_THERMAL_80MM.equalsIgnoreCase(printMode)) driverTag = "ESC/POS 80mm";
        else if (PrinterConfig.MODE_THERMAL_58MM.equalsIgnoreCase(printMode)) driverTag = "ESC/POS 58mm";
        else if (PrinterConfig.MODE_THERMAL_TSPL.equalsIgnoreCase(printMode)) driverTag = "Tem TSPL 100×150";
        else if (PrinterConfig.MODE_RAW_PASSTHROUGH.equalsIgnoreCase(printMode)) driverTag = "Raw (.prn)";
        else driverTag = isIpp() ? "IPP/AirPrint" : (isLpr() ? ("Canon LPR (" + queueName + ")") : "Canon RAW");
        String base = ip + ":" + port + " • " + driverTag;
        PrinterConfig cfg = toPrinterConfig();
        if (cfg.hasNgrokEndpoint() && cfg.hasOpenVpnEndpoint()) {
            return base + " • Ngrok: " + cfg.getResolvedNgrokHost() + ":" + cfg.getResolvedNgrokPort()
                    + " • VPN: " + cfg.getResolvedRemoteHost();
        } else if (cfg.hasNgrokEndpoint()) {
            return base + " • Ngrok: " + cfg.getResolvedNgrokHost() + ":" + cfg.getResolvedNgrokPort();
        } else if (cfg.hasOpenVpnEndpoint()) {
            return base + " • VPN: " + cfg.getResolvedRemoteHost() + ":" + cfg.getRemotePort();
        }
        return base;
    }

    // ---- Repository helpers backed by SharedPreferences ----

    private static final String KEY_PRINTERS_JSON = "printerone_saved_printers";
    private static final String KEY_ACTIVE_ID = "printerone_active_printer_id";

    public static List<PrinterProfile> loadAll(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_PRINTERS_JSON, "");
        List<PrinterProfile> list = null;
        if (!json.isEmpty()) {
            try {
                Type type = new TypeToken<ArrayList<PrinterProfile>>() {}.getType();
                list = new Gson().fromJson(json, type);
            } catch (Exception ignored) {
            }
        }
        if (list == null || list.isEmpty()) {
            list = new ArrayList<PrinterProfile>();
            // Pre-populate default Canon G1010 on ASUS Router 192.168.11.10 (FAQ 114024)
            PrinterProfile defaultProfile = new PrinterProfile(
                    "Canon G1010 series",
                    PrinterConfig.DEFAULT_ROUTER_IP,
                    PrinterConfig.PROTOCOL_LPR,
                    PrinterConfig.DEFAULT_LPR_PORT,
                    PrinterConfig.DEFAULT_LPR_QUEUE,
                    PrinterConfig.MODE_CANON_G1010_BW
            );
            list.add(defaultProfile);
            saveAll(context, list);
            setActiveId(context, defaultProfile.getId());
        }
        return list;
    }

    public static void saveAll(Context context, List<PrinterProfile> printers) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        String json = new Gson().toJson(printers);
        prefs.edit().putString(KEY_PRINTERS_JSON, json).apply();
    }

    public static PrinterProfile getActive(Context context) {
        List<PrinterProfile> all = loadAll(context);
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        String activeId = prefs.getString(KEY_ACTIVE_ID, "");
        for (PrinterProfile p : all) {
            if (p.getId() != null && p.getId().equals(activeId)) {
                return p;
            }
        }
        PrinterProfile first = all.get(0);
        setActiveId(context, first.getId());
        return first;
    }

    public static void setActiveId(Context context, String id) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_ACTIVE_ID, id).apply();
        // Keep legacy PrinterConfig in sync
        for (PrinterProfile p : loadAll(context)) {
            if (p.getId() != null && p.getId().equals(id)) {
                p.toPrinterConfig().save(context);
                break;
            }
        }
    }

    public static void upsertAndSelect(Context context, PrinterProfile profile) {
        List<PrinterProfile> all = loadAll(context);
        boolean updated = false;
        for (int i = 0; i < all.size(); i++) {
            PrinterProfile existing = all.get(i);
            if (existing.getId().equals(profile.getId())
                    || (existing.getIp().equals(profile.getIp()) && existing.getPort() == profile.getPort())) {
                profile.setId(existing.getId());
                all.set(i, profile);
                updated = true;
                break;
            }
        }
        if (!updated) {
            all.add(0, profile);
        }
        saveAll(context, all);
        setActiveId(context, profile.getId());
    }

    public static void delete(Context context, String id) {
        List<PrinterProfile> all = loadAll(context);
        if (all.size() <= 1) {
            return; // Keep at least 1 printer
        }
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).getId().equals(id)) {
                all.remove(i);
                break;
            }
        }
        saveAll(context, all);
        setActiveId(context, all.get(0).getId());
    }
}
