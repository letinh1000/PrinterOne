# PrinterOne for iOS (SwiftUI — iOS 16+)

Ứng dụng in trực tiếp qua mạng Wi-Fi LAN cho iPhone / iPad, hỗ trợ đầy đủ **Canon PIXMA G1010 IJ Raster** qua router ASUS / Padavan (RAW 9100 & LPR 515).

## Tính năng chính
- **Mã hóa Canon G1010 tốc độ cao (`CanonG1010RasterEncoder.swift`)**: Dùng `PDFKit` + `CoreGraphics` gốc của iOS, tái sử dụng 1 bộ đệm ảnh duy nhất cho PDF dung lượng lớn, hỗ trợ chế độ nhanh 150 DPI, chọn khoảng trang, in 2 mặt thủ công (trang lẻ / trang chẵn), in ngược, 3 chế độ Dithering, chỉnh độ sáng (-40%..+40%), ghép 1/2/4 ảnh trên 1 trang A4.
- **Kết nối RAW 9100 & LPR 515 ổn định (`NetworkPrintClient.swift`)**: Dùng `Network.framework` (`NWConnection`), tự động xả luồng phản hồi 2 chiều tránh lỗi `TCP RST` ngắt giữa trang trên router `p910nd`, tự động dự phòng `LPR:515 ↔ RAW:9100`.
- **Bộ đệm hàng đợi chạy nền (`PrintJobManager.swift`)**: Không khóa giao diện khi in, hỗ trợ `beginBackgroundTask`, xem tiến độ, Hủy, Thử lại.
- **Quét máy in LAN & Bonjour (`LanPrinterScanner.swift`)**: Quét song song `NWBrowser` (Bonjour/mDNS) và dải IP Wi-Fi `en0`.
- **Chia sẻ trực tiếp từ mọi ứng dụng iOS**: Hỗ trợ mở bằng (Open With) và `ShareExtension` từ Safari, Tệp (Files), Ảnh (Photos), Zalo, Mail.

## Hướng dẫn biên dịch ra file `.ipa`

> **Lưu ý:** Biên dịch ứng dụng iOS cần môi trường **macOS + Xcode** (không thể biên dịch trực tiếp mã máy ARM64 iOS trên Windows).

### Cách 1: Tự động build `.ipa` trên Cloud bằng GitHub Actions (không cần máy Mac!)
1. Đẩy thư mục dự án lên một repo GitHub của bạn.
2. Vào tab **Actions** → chọn workflow **Build PrinterOne iOS (.ipa)** → bấm **Run workflow**.
3. Sau ~3 phút, tải file **`PrinterOne-iOS.ipa`** ở mục **Artifacts**.
4. Cài lên iPhone/iPad bằng **Sideloadly** (trên Windows), **AltStore**, **SideStore**, hoặc ký bằng tài khoản Apple Developer / TestFlight.

### Cách 2: Mở và chạy trực tiếp trên máy Mac có Xcode
```bash
cd ios-app
brew install xcodegen
xcodegen generate
open PrinterOne.xcodeproj
```
Trong Xcode:
1. Chọn target **PrinterOne** và **ShareExtension** → tab **Signing & Capabilities** → chọn **Team** (Apple ID của bạn) và bật **App Groups** (`group.com.printerone.ios`).
2. Cắm iPhone/iPad và bấm **Run (⌘R)**.
