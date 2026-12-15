# PrinterOne

Ứng dụng in trực tiếp qua mạng Wi-Fi LAN cho **Android** và **iOS**, hỗ trợ đầy đủ **Canon PIXMA G1010 IJ Raster** qua router ASUS / Padavan (giao thức **RAW 9100** và **LPR 515**).

## Tính năng nổi bật

- **Mã hóa Canon G1010 IJ Raster tốc độ cao**: Hỗ trợ chế độ nhanh 150 DPI, chọn khoảng trang, in 2 mặt thủ công (trang lẻ / trang chẵn), in ngược, nhiều chế độ Dithering, chỉnh độ sáng, ghép 1/2/4 ảnh trên 1 trang A4.
- **Kết nối RAW 9100 & LPR 515 ổn định**: Tự động chuyển đổi dự phòng `LPR:515 ↔ RAW:9100`, xử lý luồng phản hồi 2 chiều tránh ngắt kết nối giữa trang trên `p910nd`.
- **Hàng đợi in chạy nền**: Theo dõi tiến độ theo thời gian thực, hỗ trợ Hủy và Thử lại mà không khóa giao diện.
- **Quét máy in trong mạng LAN**: Tự động phát hiện máy in trong mạng Wi-Fi nội bộ và lưu danh sách cấu hình máy in.
- **In từ mọi ứng dụng**: Hỗ trợ Android System Print Service / Share Intent (Android) và Share Extension / Open With (iOS).

## Cấu trúc dự án

```text
PrinterOne/
├── src/                        # Mã nguồn ứng dụng Android (Java)
├── res/                        # Tài nguyên giao diện & cấu hình Android
├── libs/                       # Thư viện phụ thuộc Android (Ant build)
├── AndroidManifest.xml         # Manifest ứng dụng Android
├── build.xml                   # Cấu hình build Ant cho Android
├── ios-app/                    # Mã nguồn ứng dụng iOS (SwiftUI + ShareExtension)
│   ├── PrinterOne/             # Target ứng dụng chính
│   ├── ShareExtension/         # Target chia sẻ từ ứng dụng khác
│   ├── project.yml             # Cấu hình XcodeGen
│   └── README.md               # Hướng dẫn chi tiết cho iOS
├── windows/                    # Bản chạy cho Windows
│   └── Printer.exe             # Ứng dụng PrinterOne cho Windows
└── .github/workflows/
    └── release.yml             # GitHub Actions tự động build & phát hành .apk, .ipa và .exe
```

## Tự động hóa build & phát hành (GitHub Releases)

Mỗi khi bạn đẩy một tag phiên bản (bắt đầu bằng `v`, ví dụ `v2.2.0`), GitHub Actions sẽ tự động biên dịch **Android (`PrinterOne.apk`)**, **iOS (`PrinterOne-iOS.ipa`)** và đính kèm cùng **Windows (`Printer.exe`)** trực tiếp vào trang **Releases**:

```bash
git tag v2.2.0
git push origin v2.2.0
```

Bạn cũng có thể chạy thủ công trong tab **Actions** → **Build & Release PrinterOne (Android & iOS)** → **Run workflow** (nhập `release_tag` nếu muốn tự tạo Release).

## Hướng dẫn build thủ công

### iOS (`.ipa` qua GitHub Actions hoặc Xcode)
Xem hướng dẫn chi tiết tại [ios-app/README.md](ios-app/README.md).

- **Không cần máy Mac**: Sau khi đẩy repo lên GitHub, vào tab **Actions** → **Build PrinterOne iOS (.ipa)** → **Run workflow** để tải file `PrinterOne-iOS.ipa`.
- **Trên máy Mac**:
  ```bash
  cd ios-app
  brew install xcodegen
  xcodegen generate
  open PrinterOne.xcodeproj
  ```

### Android
Tạo file `local.properties` (không commit lên Git) trỏ tới Android SDK trên máy của bạn:
```properties
sdk.dir=C:\\path\\to\\android-sdk
```
Sau đó biên dịch bằng Apache Ant hoặc mở bằng IDE hỗ trợ cấu trúc Android Ant.
