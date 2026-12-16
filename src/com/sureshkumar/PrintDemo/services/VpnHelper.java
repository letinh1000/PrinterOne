package com.sureshkumar.PrintDemo.services;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;

/**
 * Helper for remote printing over Padavan's built-in OpenVPN Server.
 * Detects active VPN tunnels (tun/utun/ppp/wg), launches OpenVPN Connect,
 * and provides step-by-step Padavan OpenVPN Server configuration guidance.
 */
public class VpnHelper {

    public static final String DEFAULT_PADAVAN_VPN_IP = "10.8.0.1";

    private static final String PKG_OPENVPN_CONNECT = "net.openvpn.openvpn";
    private static final String PKG_OPENVPN_ANDROID = "de.blinkt.openvpn";

    public static boolean isVpnConnected(Context context) {
        if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network active = cm.getActiveNetwork();
                    if (active != null) {
                        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                            return true;
                        }
                    }
                    Network[] all = cm.getAllNetworks();
                    if (all != null) {
                        for (Network n : all) {
                            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return getActiveVpnInterfaceInfo() != null;
    }

    public static String getActiveVpnInterfaceInfo() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return null;
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName();
                if (name == null) continue;
                String lower = name.toLowerCase();
                if (lower.startsWith("tun") || lower.startsWith("tap") || lower.startsWith("ppp") || lower.startsWith("wg")) {
                    for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            return name + ": " + addr.getHostAddress();
                        }
                    }
                    return name;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String getVpnStatusSummary(Context context) {
        String iface = getActiveVpnInterfaceInfo();
        if (isVpnConnected(context)) {
            if (iface != null) {
                return "Đang kết nối OpenVPN (" + iface + ") • Sẵn sàng in từ xa";
            }
            return "Đang kết nối VPN • Sẵn sàng in từ xa";
        }
        return "Chưa bật OpenVPN (Bật OpenVPN Connect khi in qua 4G/5G từ xa)";
    }

    public static void openOpenVpnApp(Activity activity) {
        if (activity == null) return;
        try {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(PKG_OPENVPN_CONNECT);
            if (launch == null) {
                launch = activity.getPackageManager().getLaunchIntentForPackage(PKG_OPENVPN_ANDROID);
            }
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(launch);
                return;
            }
            // Not installed: open Google Play Store for OpenVPN Connect
            Intent market = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=" + PKG_OPENVPN_CONNECT));
            activity.startActivity(market);
            Toast.makeText(activity, "Hãy cài đặt OpenVPN Connect để kết nối tới Padavan", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(activity, "Không mở được OpenVPN Connect: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    public static String getPadavanSetupGuide() {
        return "1. Mở trang quản trị router Padavan (VD: http://192.168.11.10)\n"
                + "   → Vào mục VPN Server → bật Enable VPN Server.\n\n"
                + "2. Chọn giao thức OpenVPN (ổn định & bảo mật hơn PPTP/L2TP):\n"
                + "   • Mode: TUN (Router) • Protocol: UDP • Port: 1194\n"
                + "   • Bật 'Allow Clients to Access LAN' để truy cập được máy in.\n"
                + "   • Nhấn Apply và tạo chứng chỉ (Generate Certificates).\n\n"
                + "3. Mở Port / DDNS (nếu IP nhà là IP động):\n"
                + "   • Vào WAN → DDNS bật tên miền miễn phí (DuckDNS / No-IP / Asuscomm).\n"
                + "   • Xuất file cấu hình .ovpn (Export OpenVPN Client Config) và sửa dòng 'remote <ten-mien-DDNS> 1194'.\n\n"
                + "4. Trên điện thoại (Android / iOS):\n"
                + "   • Cài ứng dụng OpenVPN Connect và nhập file .ovpn.\n"
                + "   • Khi ra ngoài (4G/5G), chỉ cần gạt bật OpenVPN Connect.\n\n"
                + "5. Trong PrinterOne:\n"
                + "   • Điền IP qua OpenVPN Padavan là 10.8.0.1 (IP mặc định của VPN Server trên Padavan) hoặc giữ IP LAN (192.168.x.x).\n"
                + "   • PrinterOne sẽ tự động chuyển sang IP OpenVPN khi bạn không ở nhà!\n\n"
                + "Mẹo hiệu năng MT7620/MT7621: File in chỉ vài trăm KB – vài MB nên OpenVPN chạy rất mượt; có thể bật thêm 'Chế độ nhanh 150 DPI' cho PDF nhiều trang.";
    }

    public static String getPadavanNgrokSetupGuide() {
        return "In qua Internet bằng Ngrok TCP tích hợp sẵn trên Padavan (KHÔNG cần IP tĩnh, KHÔNG cần mở port modem nhà mạng, KHÔNG cần bật VPN trên điện thoại):\n\n"
                + "1. Mở trang cấu hình Ngrok trên router Padavan:\n"
                + "   http://192.168.11.10/Advanced_Extensions_ngrok.asp\n"
                + "   (Extended functionality → Intranet Penetration → Ngrok)\n\n"
                + "2. Điền thông tin tài khoản Ngrok (VD: ngrok.cc / Sunny-Ngrok hoặc Ngrok server riêng):\n"
                + "   • Bật 'Enable Ngrok NAT traversal'\n"
                + "   • Server address: server.ngrok.cc (hoặc host server của bạn)\n"
                + "   • Server port: 4443 • Server Token: dán Token của bạn\n\n"
                + "3. Bật 'TCP port forwarding mapping':\n"
                + "   • Cho Canon G1010 gắn USB router: trỏ Local IP = 127.0.0.1 (hoặc 192.168.11.10), Local Port = 9100 (RAW) hoặc 515 (LPR).\n"
                + "   • Cho HP M402dw trong mạng LAN: tạo thêm 1 đường hầm TCP trỏ Local IP = <IP máy HP>, Local Port = 9100.\n"
                + "   • Nhấn Apply để router kết nối đường hầm TCP.\n\n"
                + "4. Nhập vào PrinterOne (cho từng máy in riêng):\n"
                + "   • Vào Tab Add/Switch → bật 'Bật in từ xa cho máy in này'.\n"
                + "   • Dán thẳng địa chỉ Ngrok TCP vào ô IP/Host từ xa, VD:\n"
                + "     tcp://0.tcp.ap.ngrok.io:14523  hoặc  server.ngrok.cc:12345\n"
                + "   • PrinterOne tự động tách Host và Port! Khi bạn ra ngoài dùng 4G/5G, app tự gửi lệnh in thẳng qua Ngrok TCP về máy in ở nhà.";
    }
}
