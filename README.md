# PrinterOne

[![Latest Release](https://img.shields.io/github/v/release/letinh1000/PrinterOne?label=Release&color=2563eb)](https://github.com/letinh1000/PrinterOne/releases/latest)
[![Platform](https://img.shields.io/badge/Platform-Android%20%7C%20iOS%20%7C%20Windows-10b981)](#tải-về-nhanh)
[![GitHub Actions](https://img.shields.io/github/actions/workflow/status/letinh1000/PrinterOne/release.yml?label=Auto%20Build)](https://github.com/letinh1000/PrinterOne/actions)

**PrinterOne** là giải pháp in không dây đa nền tảng (**Android**, **iOS** và **Windows**) cho phép in trực tiếp tài liệu PDF, hình ảnh và thẻ CCCD qua mạng Wi-Fi LAN hoặc từ xa qua Internet (Ngrok TCP / OpenVPN). Ứng dụng hỗ trợ đa dạng dòng máy in từ **Canon PIXMA G1010**, **HP LaserJet M402dw**, **ESP32 AirPrint / IPP**, đến **máy in hóa đơn nhiệt ESC/POS** và **máy in tem vận đơn TSPL/TSPL2**.

---

## Tải về nhanh

Tải bản cài đặt mới nhất (được tự động biên dịch và đóng gói đồng bộ phiên bản bởi GitHub Actions) tại trang [**GitHub Releases**](https://github.com/letinh1000/PrinterOne/releases/latest):

| Nền tảng | Tập tin | Yêu cầu & Ghi chú |
| :--- | :--- | :--- |
| **Android** | `PrinterOne.apk` | Android 5.0+ (tích hợp Android System Print Service & Share) |
| **iOS** | `PrinterOne-iOS.ipa` | iOS 16.0+ (cài qua AltStore / SideStore / Sideloadly / TrollStore) |
| **Windows** | `Printer.exe` | Windows 10 / 11 (chạy trực tiếp, không cần cài đặt) |

---

## Hệ sinh thái Driver & Giao thức hỗ trợ

PrinterOne tự động nhận diện dòng máy in thông minh dựa trên tên/địa chỉ máy in và ẩn/hiện tùy chọn in màu tương ứng với phần cứng:

| Nhóm máy in | Driver / Chế độ in | Giao thức mặc định | Thiết bị tiêu biểu |
| :--- | :--- | :--- | :--- |
| **Canon phun màu USB qua Router** | Canon G1010 IJ Raster (Đen trắng / Màu CMYK) | `RAW:9100` / `LPR:515` | Canon PIXMA G1010 qua router ASUS / Padavan (`p910nd`) |
| **HP LaserJet / Máy in mạng IP** | HP PDF Direct / PJL | `RAW:9100` / `LPR:515` | HP LaserJet Pro M402dw và các máy hỗ trợ PDF Direct |
| **AirPrint / ESP32-S3 Print Server** | IPP Print Client | `IPP:631` (`/ipp/print`) | ESP32-S3 AirPrint, máy in Wi-Fi hỗ trợ IPP/AirPrint |
| **Máy in hóa đơn nhiệt (Bill)** | ESC/POS Raster (`GS v 0`) | `RAW:9100` | Máy in nhiệt khổ **80mm** (576px) & **58mm** (384px) |
| **Máy in tem vận đơn nhiệt** | TSPL / TSPL2 (`BITMAP` 203 DPI) | `RAW:9100` | Xprinter XP-420B / 470B / 350B, Gprinter, HPRT, TSC (100×150mm) |
| **Chế độ dữ liệu thô** | Raw Pass-through | `RAW:9100` / `LPR:515` | Gửi trực tiếp file `.prn` hoặc luồng lệnh máy in có sẵn |

---

## Tính năng nổi bật

### 1. In PDF, Ảnh & Thẻ CCCD/CMND chuyên nghiệp
- **Ghép 2 mặt thẻ CCCD/CMND chuẩn kích thước thật (`85.6 × 54 mm`)**: Chọn ảnh mặt trước & mặt sau, tự động căn xoay ngang và xuất ghép chuẩn tỉ lệ trên 1 trang A4.
- **14 khổ giấy hỗ trợ đầy đủ**: `A4`, `A5`, `A6`, `B5`, `Letter`, `Legal`, `Executive`, `16K`, phong bì (`DL`, `C5`, `#10`, `Monarch`), thẻ `3×5"` và ảnh `4×6"`.
- **4 chế độ tỉ lệ & lề giấy**:
  - Vừa khít khổ giấy (có lề an toàn).
  - Sát mép tràn viền (0 lề, không cắt hụt nội dung).
  - Phủ đầy khổ giấy (cắt lấp đầy).
  - **Lề rộng +8 mm** chuyên dụng để đóng gáy tài liệu.
- **Ghép nhiều trang trên 1 tờ (N-up)**: Hỗ trợ ghép 1 / 2 / 4 trang trên 1 tờ kèm tùy chọn **kẻ khung viền** phân tách trang.
- **In 2 mặt thủ công (Manual Duplex)**: Lọc chỉ in **Trang lẻ** / **Trang chẵn** kết hợp **Đảo ngược thứ tự trang**.

### 2. Kiến trúc tăng tốc Kotlin + Rust NDK (Android) & Tinh chỉnh chất lượng bản in
- **Kiến trúc Kotlin + Rust Android NDK (`libprinterone_core.so`, `arm64-v8a` & `armeabi-v7a`)**:
  - **Kotlin (`src-kt/`)**: Điều phối luồng chính, giao diện trạng thái engine và cầu nối JNI an toàn (tự động dự phòng JVM nếu thiết bị dùng ABI không hỗ trợ).
  - **Thuật toán in ảnh màu đẹp bằng Rust (`color_photo.rs`)**: Kết hợp **Perceptual Vibrance + Shadow Lift** (bảo vệ tông màu da), **Smooth GCR/UCR** (loại bỏ hạt đen ở vùng sáng/màu pastel, giữ đen sâu mà không ướt giấy), **Serpentine Jarvis-Judice-Ninke 12 lân cận (JJN)** và nén **PackBits RLE** trực tiếp trên bộ nhớ native (nhanh gấp 10×–30×, không gây khựng GC).
  - **Truyền file tốc độ cao bằng Rust (`fast_transport.rs`)**: Truyền thẳng qua socket TCP RAW bộ đệm **256 KiB** với `TCP_NODELAY` và xả luồng phản hồi non-blocking tránh nghẽn router `p910nd`.
  - **Đọc file nặng không tràn RAM (`heavy_file.rs`)**: Quét Magic Bytes và đếm trang PDF lớn theo luồng cố định 256 KiB hoàn toàn ngoài JVM heap.
- **Xử lý hình ảnh & mực in**:
  - 4 thuật toán Dithering: **In ảnh màu mịn (Rust JJN + GCR)**, **Floyd-Steinberg**, **Ordered Bayer**, **Threshold**.
  - Điều chỉnh **Độ sáng**, **Độ đậm mực (Darkness)** và **Độ tương phản (Contrast)** qua bảng tra cứu **Tone LUT** giúp in hóa đơn hoặc bản scan mờ rõ nét.
  - Chế độ nhanh **150 DPI** tiết kiệm RAM và tăng tốc độ in cho tài liệu PDF lớn.
- **Trang In Thử Hiệu Chuẩn (Calibration Test Page)**: In kiểm tra kết nối kèm **dải xám 8 bậc (Grayscale Ramp)** và **mẫu chữ tiếng Việt từ 7pt đến 18pt**.

### 3. Kết nối ổn định & In từ xa qua Internet
- **Chống lỗi `downloadfile.bin` & Tối ưu PDF lớn**: Tự động nhận diện định dạng tệp thực tế bằng **Magic Bytes** (`%PDF`, JPEG, PNG, WebP), xử lý PDF dung lượng lớn theo lô (**Streaming Batch**) tiết kiệm bộ nhớ, tự động thử lại có giãn cách (**Retry Backoff**) và chuyển dự phòng `LPR:515 ↔ RAW:9100`.
- **In từ xa qua Internet (cấu hình độc lập cho từng máy in)**:
  - **Ngrok TCP trên router Padavan**: In trực tiếp qua 4G/5G mà không cần bật VPN trên điện thoại.
  - **OpenVPN Server trên router Padavan**: Kết nối an toàn về mạng LAN gia đình/văn phòng, kèm nút kiểm tra kết nối từ xa và hướng dẫn thiết lập ngay trong ứng dụng.

### 4. Tiện ích hệ thống & Trải nghiệm người dùng
- **Quét máy in mạng LAN & Đo sóng Wi-Fi**: Tự động phát hiện máy in trong mạng nội bộ, hiển thị cường độ sóng Wi-Fi theo **dBm + 4 vạch tín hiệu**.
- **Tiện ích 1 chạm**:
  - Chép nhanh địa chỉ **IPP** (`http://<IP>:631/ipp/print`) hoặc **RAW** (`<IP>:<Port>`).
  - Mở nhanh giao diện **Web UI quản trị** của Router / ESP32 AirPrint (`http://<IP>/`).
  - Kiểm tra phiên bản mới trực tiếp từ **GitHub Releases (OTA Checker)**.
- **In trực tiếp từ mọi ứng dụng**:
  - **Android**: Tích hợp sẵn **Android System Print Service** (hỗ trợ menu *Tùy chọn khác* từ Chrome, Zalo, Gmail, Drive...) và **Share Intent**.
  - **iOS**: Tích hợp **Share Extension** (*Chia sẻ → PrinterOne* từ Tệp, Ảnh, Safari, Zalo...).
- **Cá nhân hóa**: Hỗ trợ chế độ giao diện **Sáng / Tối / Theo hệ thống** và chuyển đổi song ngữ **Tiếng Việt / English**.

---

## Cấu trúc dự án

```text
PrinterOne/
├── src/com/sureshkumar/PrintDemo/
│   ├── services/
│   │   ├── CanonG1010RasterEncoder.java    # Mã hóa Canon G1010 IJ Raster + Tone LUT + Calibration
│   │   ├── HpPdfDirectEncoder.java         # Mã hóa HP LaserJet PDF Direct / PJL
│   │   ├── ThermalEscPosEncoder.java       # Mã hóa máy in hóa đơn nhiệt ESC/POS (80mm / 58mm)
│   │   ├── ThermalTsplEncoder.java         # Mã hóa máy in tem vận đơn TSPL / TSPL2 (100x150mm)
│   │   ├── IppPrintClient.java             # Giao thức IPP 631 (AirPrint / ESP32)
│   │   ├── LprPrintClient.java             # Giao thức LPR 515 (RFC 1179)
│   │   ├── RawTcpPrintClient.java          # Giao thức RAW TCP 9100 (p910nd)
│   │   ├── PrintJobManager.java            # Hàng đợi in nền, Streaming Batch, Retry & Magic Bytes
│   │   ├── LanPrinterScanner.java          # Quét máy in mạng LAN
│   │   ├── PrinterProfile.java             # Hồ sơ máy in, cấu hình Remote & nhận diện Driver
│   │   ├── PrinterConfig.java              # Quản lý cấu hình & chuyển đổi máy in
│   │   ├── PrintOptions.java               # Tùy chọn khổ giấy, lề, N-up, Dither, Darkness/Contrast
│   │   ├── CccdCardComposer.java           # Ghép 2 mặt thẻ CCCD 85.6x54mm
│   │   └── CanonG1010PrintService.java     # Android System Print Service
│   └── ui/activities/
│       ├── MyActivity.java                 # Giao diện chính Android (Home / Add-Switch / Settings)
│       ├── AdvancedPrintOptionsActivity.java # Menu "Tùy chọn khác" trong Android Print UI
│       └── PrintShareActivity.java         # Nhận file qua Share Intent từ ứng dụng khác
├── res/                                    # Layout XML, Drawables, Themes (Light/Dark)
├── libs/                                   # Thư viện Android (support-v4, gson, itextpdf)
├── AndroidManifest.xml                     # Manifest Android
├── build.xml                               # Cấu hình Apache Ant cho Android
├── ios-app/                                # Ứng dụng iOS (SwiftUI + ShareExtension)
│   ├── PrinterOne/
│   │   ├── Models/                         # PrinterModels.swift, AppSettings.swift
│   │   ├── Services/                       # Canon/HP/ESC-POS/TSPL Encoders, IPP/LPR/RAW Clients, CCCD
│   │   └── Views/                          # ContentView, PrintOptionsSheet, PrintQueueSheet, CccdComposerSheet
│   ├── ShareExtension/                     # Target nhận file từ Share Sheet iOS
│   ├── project.yml                         # Cấu hình XcodeGen (iOS 16.0+, Swift 5.9)
│   └── README.md                           # Hướng dẫn chi tiết riêng cho iOS
├── windows/
│   └── Printer.exe                         # Ứng dụng PrinterOne cho Windows
└── .github/workflows/
    └── release.yml                         # CI/CD tự động build .apk, .ipa và đính kèm .exe
```

---

## Hướng dẫn sử dụng nhanh

1. **Thêm máy in trong mạng LAN**:
   - Mở tab **Add/Switch** → bấm **Quét máy in LAN** hoặc nhập thủ công địa chỉ IP (ví dụ `192.168.11.10`), chọn giao thức (`RAW 9100`, `LPR 515` hoặc `IPP 631`) và chọn đúng **Chế độ in (Driver)** tương ứng.
2. **In từ xa qua Internet (Router ASUS / Padavan)**:
   - Mở cấu hình của máy in trong danh sách → bật **In từ xa (Ngrok TCP / OpenVPN)** → dán địa chỉ `tcp://host:port` (từ Ngrok trên Padavan) hoặc IP OpenVPN (ví dụ `10.8.0.1`) → bấm **Kiểm tra từ xa** rồi lưu lại.
3. **In từ ứng dụng khác**:
   - **Android**: Chọn *In (Print)* trong Chrome/PDF/Ảnh và chọn máy in **PrinterOne**, hoặc bấm *Chia sẻ (Share) → PrinterOne* (khuyên dùng cho ảnh dài để tránh bị cắt khung xem trước).
   - **iOS**: Mở tệp/ảnh bất kỳ → bấm *Chia sẻ (Share)* → chọn **PrinterOne**.

---

## Tự động hóa Build & Phát hành (GitHub Actions)

Workflow [`.github/workflows/release.yml`](.github/workflows/release.yml) tự động đồng bộ số phiên bản từ Git tag (ví dụ `v3.1.0` → `versionName=3.1.0` trên Android và `CFBundleShortVersionString=3.1.0` trên iOS), biên dịch **`PrinterOne.apk`**, **`PrinterOne-iOS.ipa`** và đóng gói kèm **`windows/Printer.exe`** vào trang **GitHub Releases**:

```bash
git tag v3.1.0
git push origin v3.1.0
```

Ngoài ra, có thể chạy thủ công trong tab **Actions** → **Build & Release PrinterOne (Android, iOS & Windows)** → **Run workflow**.

---

## Hướng dẫn Build thủ công

### Android (Windows / Linux / macOS)
1. Cài đặt **JDK 17+** và **Android SDK** (`build-tools`, `platforms`).
2. Tạo file `local.properties` ở thư mục gốc (không commit lên Git):
   ```properties
   sdk.dir=C:\\Users\\<TenNguoiDung>\\AppData\\Local\\Android\\Sdk
   ```
3. Biên dịch nhanh bằng `aapt2` + `javac` + `d8` (tương tự pipeline trong `.github/workflows/release.yml`) hoặc dùng Apache Ant (`build.xml`).

### iOS (macOS + Xcode hoặc GitHub Actions)
Xem hướng dẫn chi tiết tại [ios-app/README.md](ios-app/README.md):
```bash
cd ios-app
brew install xcodegen
xcodegen generate
open PrinterOne.xcodeproj
```

---

## Lịch sử phiên bản tiêu biểu

- **`v3.2.0`**: Kiến trúc **Android Kotlin + Rust NDK Core** (`libprinterone_core.so` cho `arm64-v8a` & `armeabi-v7a`) — thuật toán in ảnh màu đẹp **Rust JJN + Smooth GCR + Vibrance**, truyền file RAW TCP native **256 KiB**, và đọc/quét file PDF nặng không tràn RAM.
- **`v3.1.0`**: Thêm driver tem vận đơn **TSPL/TSPL2 (100×150mm)**, tùy chọn **lề rộng +8 mm đóng gáy**, nâng cấp trang in thử **Grayscale 8 bậc + cỡ chữ 7–18pt**, chép nhanh IPP/RAW 1 chạm, mở Web UI và kiểm tra cập nhật GitHub OTA.
- **`v3.0.0`**: Ghép 2 mặt **CCCD/CMND 85.6×54mm**, giao thức **IPP 631 (AirPrint/ESP32)**, máy in bill **ESC/POS 80mm/58mm**, bộ lọc **Độ đậm mực & Tương phản (Tone LUT)**, **14 khổ giấy**, khung viền N-up và đo sóng Wi-Fi dBm.
- **`v2.8.0`**: Nhận diện Driver thông minh theo tên máy, ẩn/hiện tùy chọn in màu theo phần cứng, nâng cấp in sát mép tràn viền 0 lề.
- **`v2.7.x`**: Đồng bộ phiên bản tự động từ Git tag, xử lý lỗi `downloadfile.bin` bằng Magic Bytes, tối ưu hàng đợi & Streaming Batch cho PDF lớn.
- **`v2.6.0`**: Giao diện Sáng/Tối/Hệ thống và chuyển đổi song ngữ Việt/Anh.
- **`v2.3.0 – v2.5.x`**: Hỗ trợ HP LaserJet M402dw (PDF Direct/PJL), in từ xa qua **OpenVPN** & **Ngrok TCP** trên Padavan gắn riêng cho từng máy in.
