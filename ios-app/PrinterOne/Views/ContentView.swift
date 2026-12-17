import SwiftUI
import UIKit
import PhotosUI
import UniformTypeIdentifiers

struct PendingPrintRequest: Identifiable {
    let id = UUID()
    let title: String
    let isPDF: Bool
    let isPRN: Bool
    let fileURL: URL?
    let images: [UIImage]
    let previewImage: UIImage?
    let pageCount: Int
}

struct ContentView: View {
    @EnvironmentObject var printerStore: PrinterStore
    @EnvironmentObject var jobManager: PrintJobManager
    @EnvironmentObject var appSettings: AppSettings
    @Binding var incomingURL: URL?

    @StateObject private var scanner = LanPrinterScanner()
    @State private var selectedTab = 0

    // Pickers & Sheets
    @State private var showDocPicker = false
    @State private var selectedPhotoItems: [PhotosPickerItem] = []
    @State private var pendingRequest: PendingPrintRequest?
    @State private var showQueueSheet = false
    @State private var showQuickNoteSheet = false
    @State private var showPadavanVpnGuide = false
    @State private var showPadavanNgrokGuide = false
    @State private var showAddHpSheet = false
    @State private var showCccdSheet = false
    @State private var cccdFrontItem: PhotosPickerItem?
    @State private var cccdBackItem: PhotosPickerItem?
    @State private var cccdFrontImage: UIImage?
    @State private var cccdBackImage: UIImage?
    @State private var cccdFrontRot = 0
    @State private var cccdBackRot = 0
    @State private var cccdAutoCrop = true
    @State private var cccdCutGuide = true
    @State private var editingRemotePrinter: PrinterProfile?
    @State private var editRemoteMode: RemotePrintMode = .auto
    @State private var editNgrokEndpoint = ""
    @State private var editVpnIp = ""
    @State private var editVpnPort = ""

    // Add HP Printer by IP Sheet
    @State private var hpName = "HP LaserJet Pro M402dw"
    @State private var hpIp = ""
    @State private var hpPort = "9100"
    @State private var hpRemoteEnabled = true
    @State private var hpRemoteIp = ""
    @State private var hpRemotePort = ""

    // Quick Note
    @State private var noteTitle = ""
    @State private var noteBody = ""

    // Manual Printer Form
    @State private var formName = ""
    @State private var formColorMode: PrintColorMode = .bw
    @State private var formIp = ""
    @State private var formVpnIp = "10.8.0.1"
    @State private var formVpnPort = ""
    @State private var formRemoteEnabled = true
    @State private var formProto: PrinterProtocol = .raw
    @State private var formPort = "9100"
    @State private var formQueue = "LPRServer"
    @State private var vpnStatusText = "Đang kiểm tra trạng thái OpenVPN..."
    @State private var alertMessage: String?

    var body: some View {
        VStack(spacing: 0) {
            headerBanner
            Divider()
            TabView(selection: $selectedTab) {
                homeTab
                    .tabItem { Label(appSettings.t("Trang chủ", "Home"), systemImage: "house.fill") }
                    .tag(0)
                printersTab
                    .tabItem { Label(appSettings.t("Máy in", "Add/Switch"), systemImage: "printer.fill") }
                    .tag(1)
                settingsTab
                    .tabItem { Label(appSettings.t("Cài đặt", "Settings"), systemImage: "gearshape.fill") }
                    .tag(2)
            }
            .accentColor(Color(red: 0.10, green: 0.45, blue: 0.91))
        }
        .onAppear {
            syncFormWithActivePrinter()
            refreshVpnStatus()
            printerStore.checkActivePrinterOnline()
        }
        .onChange(of: incomingURL) { newURL in
            if let url = newURL {
                handlePickedDocument(url: url)
                incomingURL = nil
            }
        }
        .fileImporter(
            isPresented: $showDocPicker,
            allowedContentTypes: [.pdf, .data, .image],
            allowsMultipleSelection: false
        ) { result in
            if case .success(let urls) = result, let url = urls.first {
                handlePickedDocument(url: url)
            }
        }
        .onChange(of: selectedPhotoItems) { items in
            guard !items.isEmpty else { return }
            Task {
                var loaded: [UIImage] = []
                for item in items {
                    if let data = try? await item.loadTransferable(type: Data.self),
                       let img = UIImage(data: data) {
                        loaded.append(img)
                    }
                }
                selectedPhotoItems = []
                if !loaded.isEmpty {
                    let title = loaded.count == 1 ? "Ảnh từ Thư viện" : "Album \(loaded.count) ảnh"
                    pendingRequest = PendingPrintRequest(
                        title: title, isPDF: false, isPRN: false,
                        fileURL: nil, images: loaded,
                        previewImage: loaded.first, pageCount: loaded.count
                    )
                }
            }
        }
        .sheet(item: $pendingRequest) { req in
            PrintOptionsSheet(request: req)
                .environmentObject(printerStore)
                .environmentObject(jobManager)
        }
        .sheet(isPresented: $showQueueSheet) {
            PrintQueueSheet()
                .environmentObject(printerStore)
                .environmentObject(jobManager)
        }
        .sheet(isPresented: $showQuickNoteSheet) {
            quickNoteSheet
        }
        .sheet(isPresented: $showPadavanVpnGuide) {
            padavanVpnGuideSheet
        }
        .sheet(isPresented: $showPadavanNgrokGuide) {
            padavanNgrokGuideSheet
        }
        .sheet(isPresented: $showAddHpSheet) {
            addHpPrinterSheet
        }
        .sheet(isPresented: $showCccdSheet) {
            cccdComposerSheet
        }
        .sheet(item: $editingRemotePrinter) { printer in
            perPrinterRemoteSheet(printer: printer)
        }
        .alert("Thông báo", isPresented: Binding(
            get: { alertMessage != nil },
            set: { if !$0 { alertMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(alertMessage ?? "")
        }
    }

    // MARK: - Header Banner

    private var headerBanner: some View {
        HStack(spacing: 14) {
            Image(systemName: "printer.filled.and.paper")
                .font(.system(size: 38))
                .foregroundColor(Color(red: 0.10, green: 0.45, blue: 0.91))
                .frame(width: 64, height: 56)
                .background(Color(UIColor.secondarySystemGroupedBackground).opacity(0.85))
                .cornerRadius(14)

            VStack(alignment: .leading, spacing: 3) {
                Text(printerStore.activePrinter.name)
                    .font(.headline)
                    .foregroundColor(.primary)
                    .lineLimit(1)

                HStack(spacing: 6) {
                    Circle()
                        .fill(printerStore.isOnline ? Color.green : Color.red)
                        .frame(width: 9, height: 9)
                    Text(printerStore.onlineStatusText)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .lineLimit(1)
                }

                Text(printerStore.activePrinter.subtitle)
                    .font(.caption2)
                    .foregroundColor(.secondary)
                    .lineLimit(1)
            }
            Spacer()
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .background(
            Color(UIColor.secondarySystemGroupedBackground)
        )
        .onTapGesture {
            printerStore.checkActivePrinterOnline()
        }
    }

    // MARK: - Tab 1: Home

    private var homeTab: some View {
        ScrollView {
            VStack(spacing: 14) {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 12) {
                    homeCard(icon: "doc.fill", color: .purple, title: "Document Print", subtitle: "In file PDF / PRN") {
                        showDocPicker = true
                    }

                    PhotosPicker(selection: $selectedPhotoItems, maxSelectionCount: 20, matching: .images) {
                        homeCardLabel(icon: "photo.fill", color: .orange, title: "Photo Print", subtitle: "In 1 hoặc nhiều ảnh")
                    }

                    homeCard(icon: "note.text", color: .green, title: "Quick Text Print", subtitle: "In ghi chú nhanh") {
                        showQuickNoteSheet = true
                    }

                    homeCard(icon: "doc.text.magnifyingglass", color: .indigo, title: "Test Page", subtitle: "In trang kiểm tra") {
                        jobManager.enqueue(title: "Trang in thử (Test Page)", type: .testPage, profile: printerStore.activePrinter)
                    }

                    homeCard(icon: "wifi", color: .blue, title: "LAN Discovery", subtitle: "Quét máy in mạng LAN") {
                        selectedTab = 1
                        scanner.startScan()
                    }

                    homeCard(icon: "gearshape.fill", color: .pink, title: "Print Settings", subtitle: "Màu, số bản, giao thức") {
                        selectedTab = 2
                    }
                }

                Button(action: { showCccdSheet = true }) {
                    HStack {
                        Image(systemName: "person.text.rectangle")
                        Text(appSettings.t("Ghép & In 2 mặt CCCD / CMND (85.6 × 54 mm)", "Compose & Print ID Card (85.6 × 54 mm)"))
                            .font(.subheadline.bold())
                    }
                    .foregroundColor(Color(red: 0.10, green: 0.45, blue: 0.91))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 12)
                    .background(Color(UIColor.secondarySystemGroupedBackground))
                    .cornerRadius(14)
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color(red: 0.10, green: 0.45, blue: 0.91).opacity(0.6)))
                }

                liveSpoolerCard
            }
            .padding(14)
        }
        .background(Color(UIColor.systemGroupedBackground))
    }

    private func homeCard(icon: String, color: Color, title: String, subtitle: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            homeCardLabel(icon: icon, color: color, title: title, subtitle: subtitle)
        }
        .buttonStyle(.plain)
    }

    private func homeCardLabel(icon: String, color: Color, title: String, subtitle: String) -> some View {
        VStack(spacing: 8) {
            Image(systemName: icon)
                .font(.system(size: 32))
                .foregroundColor(color)
            Text(title)
                .font(.subheadline).bold()
                .foregroundColor(.primary)
            Text(subtitle)
                .font(.caption2)
                .foregroundColor(.secondary)
        }
        .frame(maxWidth: .infinity)
        .frame(height: 126)
        .background(Color(UIColor.secondarySystemGroupedBackground))
        .cornerRadius(16)
        .shadow(color: Color.black.opacity(0.05), radius: 4, y: 2)
    }

    private var liveSpoolerCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(spoolerSummaryText)
                    .font(.caption)
                    .foregroundColor(.primary)
                    .lineLimit(2)
                Spacer()
                if let active = jobManager.activeJob, active.status.isActive {
                    Button(appSettings.t("Hủy", "Cancel")) {
                        jobManager.cancelJob(active)
                    }
                    .font(.caption.bold())
                    .foregroundColor(.red)
                }
                Button(appSettings.t("Hàng đợi (\(jobManager.pendingCount))", "Queue (\(jobManager.pendingCount))")) {
                    showQueueSheet = true
                }
                .font(.caption.bold())
                .foregroundColor(Color(red: 0.10, green: 0.45, blue: 0.91))
            }

            if let active = jobManager.activeJob, active.status.isActive {
                ProgressView(value: Double(active.progress), total: 100.0)
                    .tint(Color(red: 0.10, green: 0.45, blue: 0.91))
            }
        }
        .padding(14)
        .background(Color(UIColor.secondarySystemGroupedBackground))
        .cornerRadius(14)
        .shadow(color: Color.black.opacity(0.05), radius: 4, y: 2)
        .onTapGesture { showQueueSheet = true }
    }

    private var spoolerSummaryText: String {
        if let active = jobManager.activeJob, active.status.isActive {
            let prefix = jobManager.pendingCount > 1 ? "[1/\(jobManager.pendingCount)] " : ""
            return "\(prefix)\(active.statusMessage) (\(active.progress)%)"
        }
        if let latest = jobManager.jobs.first {
            return latest.statusMessage
        }
        return "Sẵn sàng in tới \(printerStore.activePrinter.name) (Hỗ trợ bộ đệm nền)"
    }

    // MARK: - Tab 2: Add / Switch Printers

    private var printersTab: some View {
        ScrollView {
            VStack(spacing: 14) {
                lanScannerCard
                manualPrinterFormCard
                savedPrintersCard
            }
            .padding(14)
        }
        .background(Color(UIColor.systemGroupedBackground))
    }

    private var lanScannerCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Tìm kiếm máy in tự động (LAN & Bonjour)")
                .font(.subheadline.bold())
            Text(scanner.statusText)
                .font(.caption)
                .foregroundColor(.secondary)

            Button(action: {
                if scanner.isScanning { scanner.stopScan() } else { scanner.startScan() }
            }) {
                Text(scanner.isScanning ? "Dừng quét..." : "Quét máy in trong mạng LAN")
                    .font(.subheadline.bold())
                    .foregroundColor(.white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .background(Color(red: 0.10, green: 0.45, blue: 0.91))
                    .cornerRadius(10)
            }

            Button(action: {
                hpName = "HP LaserJet Pro M402dw"
                hpIp = ""
                hpPort = "9100"
                hpRemoteEnabled = true
                hpRemoteIp = ""
                hpRemotePort = ""
                showAddHpSheet = true
            }) {
                Text("+ Thêm máy in HP theo địa chỉ IP (VD: HP M402dw)")
                    .font(.subheadline.bold())
                    .foregroundColor(Color(red: 0.10, green: 0.45, blue: 0.91))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color(red: 0.10, green: 0.45, blue: 0.91)))
            }

            if scanner.isScanning {
                ProgressView(value: scanner.progress)
            }

            ForEach(scanner.discovered) { dp in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(dp.ip) (\(dp.portsSummary))").font(.subheadline.bold())
                        Text(dp.suggestedName).font(.caption).foregroundColor(.secondary)
                    }
                    Spacer()
                    Button("Chọn") {
                        printerStore.upsertAndSelect(dp.toProfile())
                        syncFormWithActivePrinter()
                    }
                    .font(.caption.bold())
                }
                .padding(10)
                .background(Color(UIColor.tertiarySystemGroupedBackground))
                .cornerRadius(8)
            }
        }
        .padding(14)
        .background(Color(UIColor.secondarySystemGroupedBackground))
        .cornerRadius(14)
    }

    private var manualPrinterFormCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Thêm / Cấu hình máy in IP thủ công").font(.subheadline.bold())
            TextField("Tên máy in (VD: Canon G1010 / HP M402dw)", text: $formName)
                .textFieldStyle(.roundedBorder)
                .onChange(of: formName) { newName in
                    let suggested = PrintColorMode.suggestDriver(for: newName)
                    if !newName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        formColorMode = suggested
                    }
                }

            HStack {
                Text("Kiểu máy in:")
                    .font(.caption)
                    .foregroundColor(.secondary)
                Spacer()
                Picker("Kiểu máy in", selection: $formColorMode) {
                    ForEach(PrintColorMode.allCases) { m in
                        Text(m.displayName).tag(m)
                    }
                }
                .pickerStyle(.menu)
            }

            TextField("Địa chỉ IP (VD: 192.168.11.10)", text: $formIp)
                .keyboardType(.numbersAndPunctuation)
                .textFieldStyle(.roundedBorder)

            Toggle("Bật in từ xa (Ngrok TCP / OpenVPN) cho máy này", isOn: $formRemoteEnabled)
                .font(.caption)

            if formRemoteEnabled {
                HStack {
                    TextField("Ngrok tcp://host:port hoặc 10.8.0.1", text: $formVpnIp)
                        .keyboardType(.numbersAndPunctuation)
                        .textFieldStyle(.roundedBorder)
                    TextField("Port", text: $formVpnPort)
                        .keyboardType(.numberPad)
                        .textFieldStyle(.roundedBorder)
                        .frame(width: 78)
                }
            }

            Picker("Giao thức", selection: $formProto) {
                ForEach(PrinterProtocol.allCases) { p in
                    Text(p.displayName).tag(p)
                }
            }
            .pickerStyle(.segmented)
            .onChange(of: formProto) { newProto in
                formPort = String(newProto.defaultPort)
            }

            HStack {
                TextField("Port", text: $formPort)
                    .keyboardType(.numberPad)
                    .textFieldStyle(.roundedBorder)
                    .frame(width: 90)
                TextField("LPR Queue (LPRServer)", text: $formQueue)
                    .textFieldStyle(.roundedBorder)
                    .disabled(formProto == .raw)
            }

            HStack(spacing: 10) {
                Button("Kiểm tra") {
                    testManualPrinterConnection()
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.blue))

                Button("Lưu & Chọn") {
                    saveManualPrinterProfile()
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
                .background(Color(red: 0.10, green: 0.45, blue: 0.91))
                .foregroundColor(.white)
                .cornerRadius(10)
            }
        }
        .padding(14)
        .background(Color(UIColor.secondarySystemGroupedBackground))
        .cornerRadius(14)
    }

    private var savedPrintersCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(appSettings.t("Danh sách máy in đã lưu", "Saved Printers")).font(.subheadline.bold())
            ForEach(printerStore.printers) { p in
                let isActive = p.id == printerStore.activePrinter.id
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(p.name + (isActive ? appSettings.t(" [Đang chọn]", " [Active]") : ""))
                            .font(.subheadline.bold())
                            .foregroundColor(isActive ? .blue : .primary)
                        Text(p.subtitle).font(.caption).foregroundColor(.secondary)
                    }
                    Spacer()
                    Button(appSettings.t("Từ xa", "Remote")) {
                        editRemoteMode = p.remoteMode
                        editNgrokEndpoint = p.ngrokEndpoint
                        editVpnIp = p.remoteVpnIp
                        editVpnPort = p.remotePort > 0 ? String(p.remotePort) : ""
                        editingRemotePrinter = p
                    }
                    .font(.caption.bold())
                    .foregroundColor(.blue)
                    if printerStore.printers.count > 1 {
                        Button(appSettings.t("Xóa", "Delete")) { printerStore.delete(p) }
                            .font(.caption)
                            .foregroundColor(.red)
                    }
                }
                .padding(10)
                .background(isActive ? Color.blue.opacity(0.12) : Color(UIColor.tertiarySystemGroupedBackground))
                .cornerRadius(8)
                .onTapGesture {
                    printerStore.select(p)
                    syncFormWithActivePrinter()
                }
            }
        }
        .padding(14)
        .background(Color(UIColor.secondarySystemGroupedBackground))
        .cornerRadius(14)
    }

    private func testManualPrinterConnection() {
        let ip = formIp.trimmingCharacters(in: .whitespacesAndNewlines)
        let port = Int(formPort) ?? formProto.defaultPort
        let proto = formProto
        Task {
            let ok = await NetworkPrintClient.testConnection(host: ip, port: port)
            alertMessage = ok
                ? "Kết nối thành công tới \(ip):\(port) (\(proto.rawValue))!"
                : "Không kết nối được tới \(ip):\(port). Hãy thử chuyển sang \(proto == .lpr ? "RAW (9100)" : "LPR (515)")."
        }
    }

    private func saveManualPrinterProfile() {
        let ip = formIp.trimmingCharacters(in: .whitespacesAndNewlines)
        let vpnIp = formVpnIp.trimmingCharacters(in: .whitespacesAndNewlines)
        let vpnPort = Int(formVpnPort.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0
        let name = formName.trimmingCharacters(in: .whitespacesAndNewlines)
        let existing = printerStore.activePrinter
        let mode: RemotePrintMode = formRemoteEnabled ? (existing.remoteMode == .off ? .auto : existing.remoteMode) : .off
        let profile = PrinterProfile(
            name: name.isEmpty ? "Canon G1010 (\(ip))" : name,
            ip: ip.isEmpty ? "192.168.11.10" : ip,
            remoteVpnIp: vpnIp,
            remotePort: vpnPort,
            remoteEnabled: formRemoteEnabled,
            ngrokEndpoint: existing.ngrokEndpoint,
            remoteMode: mode,
            protocol: formProto,
            port: Int(formPort) ?? formProto.defaultPort,
            queueName: formQueue.isEmpty ? "LPRServer" : formQueue,
            colorMode: formColorMode,
            copies: existing.copies
        )
        printerStore.upsertAndSelect(profile)
        syncFormWithActivePrinter()
    }

    // MARK: - Tab 3: Settings

    private var settingsTab: some View {
        Form {
            Section(appSettings.t("Giao diện & Ngôn ngữ", "Appearance & Language")) {
                Picker(appSettings.t("Giao diện", "Theme"), selection: $appSettings.themeMode) {
                    ForEach(AppThemeMode.allCases) { mode in
                        Text(mode.title(isEnglish: appSettings.isEnglish)).tag(mode)
                    }
                }
                .pickerStyle(.segmented)

                Picker(appSettings.t("Ngôn ngữ", "Language"), selection: $appSettings.language) {
                    ForEach(AppLanguage.allCases) { lang in
                        Text(lang.displayName).tag(lang)
                    }
                }
                .pickerStyle(.segmented)
            }

            Section(appSettings.t("In từ xa qua Internet (Ngrok TCP & OpenVPN Padavan)", "Remote Print (Ngrok TCP & Padavan OpenVPN)")) {
                Text(vpnStatusText)
                    .font(.caption)
                    .foregroundColor(NetworkPrintClient.activeVpnInterfaceSummary() != nil ? .green : .secondary)

                Button("Kiểm tra kết nối từ xa (Ngrok / OpenVPN)") {
                    testVpnPrinterConnection()
                }

                Button("Hướng dẫn Ngrok TCP trên Padavan (Không cần VPN)") {
                    showPadavanNgrokGuide = true
                }

                Button("Mở ứng dụng OpenVPN Connect") {
                    openOpenVpnApp()
                }

                Button("Hướng dẫn bật OpenVPN Server trên Padavan") {
                    showPadavanVpnGuide = true
                }
            }
            .onAppear { refreshVpnStatus() }

            Section(appSettings.t("Tiện ích mở rộng & Cập nhật", "Utilities & Updates")) {
                Button(appSettings.t("Chép nhanh địa chỉ IPP / RAW", "Copy IPP / RAW Address")) {
                    let p = printerStore.activePrinter
                    let addr = (p.protocol == .ipp) ? "http://\(p.ip):\(p.port)/ipp/print" : "\(p.ip):\(p.port)"
                    UIPasteboard.general.string = addr
                    alertMessage = appSettings.t("Đã chép: \(addr)", "Copied: \(addr)")
                }

                Button(appSettings.t("Mở trang quản trị Web UI (Router / ESP32 AirPrint)", "Open Web UI (Router / ESP32 AirPrint)")) {
                    if let url = URL(string: "http://\(printerStore.activePrinter.ip)/") {
                        UIApplication.shared.open(url)
                    }
                }

                Button(role: .destructive) {
                    rebootEsp32Server(ip: printerStore.activePrinter.ip)
                } label: {
                    Text(appSettings.t("Khởi động lại ESP32 AirPrint (POST /api/reboot)", "Reboot ESP32 AirPrint (POST /api/reboot)"))
                }

                Button(appSettings.t("Kiểm tra cập nhật trên GitHub (OTA)", "Check GitHub Updates")) {
                    checkGithubLatestRelease()
                }
            }

            Section("In trực tiếp từ ứng dụng khác trên iOS") {
                Text("Mở bất kỳ tập tin PDF, Ảnh hoặc văn bản nào trong Tệp (Files), Ảnh (Photos), Safari, Zalo → bấm nút Chia sẻ (Share) → chọn PrinterOne để in ngay.")
                    .font(.caption)
                    .foregroundColor(.secondary)
            }

            Section("Giới thiệu") {
                VStack(alignment: .leading, spacing: 4) {
                    Text("PrinterOne for iOS v\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "2.7.1")").font(.headline)
                    Text("Hỗ trợ in trực tiếp qua mạng LAN (RAW 9100 / LPR 515), bộ đệm hàng đợi chạy nền, mã hóa tốc độ cao Canon PIXMA G1010 IJ Raster, xem trước PDF/Ảnh, in 2 mặt thủ công, Bonjour/mDNS.")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
            }
        }
    }

    private var quickNoteSheet: some View {
        NavigationView {
            Form {
                TextField("Tiêu đề (tùy chọn)", text: $noteTitle)
                TextEditor(text: $noteBody)
                    .frame(minHeight: 180)
            }
            .navigationTitle("Quick Text Print")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Hủy") { showQuickNoteSheet = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("In ngay") {
                        let body = noteBody.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !body.isEmpty else { return }
                        var opts = PrintOptions()
                        opts.copies = printerStore.activePrinter.copies
                        jobManager.enqueue(
                            title: noteTitle.isEmpty ? "Ghi chú nhanh" : noteTitle,
                            type: .text(title: noteTitle, body: body),
                            profile: printerStore.activePrinter,
                            options: opts
                        )
                        noteTitle = ""
                        noteBody = ""
                        showQuickNoteSheet = false
                    }
                }
            }
        }
    }

    private func perPrinterRemoteSheet(printer: PrinterProfile) -> some View {
        NavigationView {
            Form {
                Section("Máy in: \(printer.name) (\(printer.ip):\(printer.port))") {
                    Picker("Chế độ từ xa", selection: $editRemoteMode) {
                        ForEach(RemotePrintMode.allCases) { m in
                            Text(m.displayName).tag(m)
                        }
                    }
                }

                if editRemoteMode == .ngrok || editRemoteMode == .auto {
                    Section("Ngrok TCP riêng cho máy này (Padavan)") {
                        TextField("tcp://0.tcp.ap.ngrok.io:14523 hoặc server.ngrok.cc:12345", text: $editNgrokEndpoint)
                            .keyboardType(.URL)
                            .autocapitalization(.none)
                    }
                }

                if editRemoteMode == .openVpn || editRemoteMode == .auto {
                    Section("OpenVPN riêng cho máy này (Padavan)") {
                        TextField("IP OpenVPN (VD: 10.8.0.1 hoặc IP LAN)", text: $editVpnIp)
                            .keyboardType(.numbersAndPunctuation)
                        TextField("Port OpenVPN (để trống = \(printer.port))", text: $editVpnPort)
                            .keyboardType(.numberPad)
                    }
                }
            }
            .navigationTitle("In từ xa riêng")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Hủy") { editingRemotePrinter = nil }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Lưu") {
                        var updated = printer
                        updated.remoteMode = editRemoteMode
                        updated.remoteEnabled = (editRemoteMode != .off)
                        updated.ngrokEndpoint = editNgrokEndpoint.trimmingCharacters(in: .whitespacesAndNewlines)
                        updated.remoteVpnIp = editVpnIp.trimmingCharacters(in: .whitespacesAndNewlines)
                        updated.remotePort = Int(editVpnPort.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0
                        printerStore.upsertAndSelect(updated)
                        syncFormWithActivePrinter()
                        editingRemotePrinter = nil
                    }
                    .bold()
                }
            }
        }
    }

    private var cccdComposerSheet: some View {
        NavigationView {
            Form {
                Section(appSettings.t("Ảnh 2 mặt thẻ CCCD / CMND (chuẩn 85.6 × 54 mm)", "ID Card Front & Back (ISO 85.6 × 54 mm)")) {
                    PhotosPicker(selection: $cccdFrontItem, matching: .images) {
                        Text(cccdFrontImage != nil ? "✓ Đã chọn Mặt trước (Chạm để đổi)" : "1. Chọn ảnh Mặt trước CCCD")
                    }
                    .onChange(of: cccdFrontItem) { item in
                        Task {
                            if let data = try? await item?.loadTransferable(type: Data.self),
                               let img = UIImage(data: data) {
                                cccdFrontImage = img
                            }
                        }
                    }

                    PhotosPicker(selection: $cccdBackItem, matching: .images) {
                        Text(cccdBackImage != nil ? "✓ Đã chọn Mặt sau (Chạm để đổi)" : "2. Chọn ảnh Mặt sau CCCD (tùy chọn)")
                    }
                    .onChange(of: cccdBackItem) { item in
                        Task {
                            if let data = try? await item?.loadTransferable(type: Data.self),
                               let img = UIImage(data: data) {
                                cccdBackImage = img
                            }
                        }
                    }
                }

                Section("Tùy chỉnh") {
                    HStack {
                        Button("Xoay trước (\(cccdFrontRot)°)") { cccdFrontRot = (cccdFrontRot + 90) % 360 }
                        Spacer()
                        Button("Xoay sau (\(cccdBackRot)°)") { cccdBackRot = (cccdBackRot + 90) % 360 }
                    }
                    Toggle("Tự nhận khung cắt thẻ (Auto-crop)", isOn: $cccdAutoCrop)
                    Toggle("Kẻ viền nét đứt hỗ trợ cắt", isOn: $cccdCutGuide)
                }
            }
            .navigationTitle("CCCD / CMND (85.6×54mm)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Đóng") { showCccdSheet = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("In ngay") {
                        guard let front = cccdFrontImage else { return }
                        let outURL = jobManager.spoolDirectory.appendingPathComponent("CCCD_85.6x54mm_\(UUID().uuidString).pdf")
                        do {
                            try IdCardComposer.composeToA4PDF(
                                front: front, back: cccdBackImage,
                                autoCrop: cccdAutoCrop,
                                frontRotDeg: cccdFrontRot, backRotDeg: cccdBackRot,
                                drawCutGuide: cccdCutGuide, outURL: outURL
                            )
                            var opts = PrintOptions()
                            opts.copies = printerStore.activePrinter.copies
                            opts.scaleMode = .fitMargin
                            jobManager.enqueue(title: "CCCD_85.6x54mm.pdf", type: .pdf(outURL),
                                               profile: printerStore.activePrinter, options: opts)
                            cccdFrontImage = nil; cccdBackImage = nil
                            showCccdSheet = false
                        } catch {
                            alertMessage = "Lỗi ghép CCCD: \(error.localizedDescription)"
                        }
                    }
                    .bold()
                    .disabled(cccdFrontImage == nil)
                }
            }
        }
    }

    private var addHpPrinterSheet: some View {
        NavigationView {
            Form {
                Section("Thông tin máy in HP (JetDirect RAW 9100 / PDF Direct)") {
                    TextField("Tên máy in (VD: HP LaserJet Pro M402dw)", text: $hpName)
                    TextField("Địa chỉ IP máy in HP (VD: 192.168.1.50)", text: $hpIp)
                        .keyboardType(.numbersAndPunctuation)
                    TextField("Cổng JetDirect (mặc định 9100)", text: $hpPort)
                        .keyboardType(.numberPad)
                }

                Section("Cấu hình in từ xa riêng cho máy HP này") {
                    Toggle("Bật in từ xa (OpenVPN / DDNS)", isOn: $hpRemoteEnabled)
                    if hpRemoteEnabled {
                        TextField("IP / Tên miền từ xa (VD: 192.168.1.50 / 10.8.0.x)", text: $hpRemoteIp)
                            .keyboardType(.numbersAndPunctuation)
                        TextField("Port từ xa (để trống = 9100)", text: $hpRemotePort)
                            .keyboardType(.numberPad)
                    }
                }
            }
            .navigationTitle("Thêm máy in HP theo IP")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Hủy") { showAddHpSheet = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Lưu & Chọn") {
                        let ip = hpIp.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !ip.isEmpty else { return }
                        let name = hpName.trimmingCharacters(in: .whitespacesAndNewlines)
                        let port = Int(hpPort.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 9100
                        let rPort = Int(hpRemotePort.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0
                        let profile = PrinterProfile(
                            name: name.isEmpty ? "HP Printer (\(ip))" : name,
                            ip: ip,
                            remoteVpnIp: hpRemoteIp.trimmingCharacters(in: .whitespacesAndNewlines),
                            remotePort: rPort,
                            remoteEnabled: hpRemoteEnabled,
                            protocol: .raw,
                            port: port,
                            queueName: "LPRServer",
                            colorMode: .hpPdfDirect,
                            copies: 1
                        )
                        printerStore.upsertAndSelect(profile)
                        syncFormWithActivePrinter()
                        showAddHpSheet = false
                    }
                    .bold()
                }
            }
        }
    }

    private var padavanNgrokGuideSheet: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("In qua Internet bằng Ngrok TCP trên Padavan (Không cần IP tĩnh, không cần VPN)")
                        .font(.headline)
                    Text("1. Mở trang cấu hình Ngrok trên router Padavan:\nhttp://192.168.11.10/Advanced_Extensions_ngrok.asp\n(Extended functionality → Intranet Penetration → Ngrok)\n\n2. Bật 'Enable Ngrok NAT traversal', nhập Server address (VD: server.ngrok.cc), Server port (4443) và Server Token.\n\n3. Bật 'TCP port forwarding mapping':\n• Canon G1010 gắn USB router: trỏ 127.0.0.1:9100 (RAW) hoặc 515 (LPR).\n• HP M402dw trong mạng LAN: tạo đường hầm TCP trỏ <IP máy HP>:9100.\n• Bấm Apply.\n\n4. Vào PrinterOne → Tab Add/Switch → bật 'In từ xa' cho từng máy → dán thẳng địa chỉ Ngrok TCP (VD: tcp://0.tcp.ap.ngrok.io:14523 hoặc server.ngrok.cc:12345). PrinterOne sẽ tự tách Host & Port và tự chuyển sang Ngrok khi bạn ở ngoài mạng Wi-Fi nhà!")
                        .font(.subheadline)
                        .foregroundColor(.primary)
                }
                .padding(18)
            }
            .navigationTitle("Hướng dẫn Ngrok TCP Padavan")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Đóng") { showPadavanNgrokGuide = false }
                }
            }
        }
    }

    private var padavanVpnGuideSheet: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("In từ xa qua 4G/5G bằng OpenVPN tích hợp sẵn trên Padavan")
                        .font(.headline)
                    Text("1. Mở trang quản trị router Padavan (VD: http://192.168.11.10) → vào mục VPN Server → bật Enable VPN Server.\n\n2. Chọn OpenVPN (ổn định & bảo mật hơn PPTP/L2TP):\n• Mode: TUN (Router) • Protocol: UDP • Port: 1194\n• Bật 'Allow Clients to Access LAN' để truy cập máy in.\n• Bấm Apply và Generate Certificates.\n\n3. Bật DDNS (DuckDNS / No-IP / Asuscomm) nếu mạng nhà là IP động → Export file .ovpn → sửa dòng 'remote <ten-mien-DDNS> 1194'.\n\n4. Cài OpenVPN Connect trên iPhone/iPad và nhập file .ovpn. Khi ra ngoài (4G/5G), gạt bật OpenVPN Connect.\n\n5. Trong PrinterOne, điền IP OpenVPN là 10.8.0.1 (mặc định của Padavan) hoặc IP LAN. PrinterOne sẽ tự chuyển sang OpenVPN khi không ở nhà!\n\nMẹo MT7620/MT7621: File in chỉ vài trăm KB – vài MB nên chạy rất mượt qua OpenVPN; bật 'Chế độ nhanh 150 DPI' cho PDF nhiều trang.")
                        .font(.subheadline)
                        .foregroundColor(.primary)
                }
                .padding(18)
            }
            .navigationTitle("Hướng dẫn OpenVPN Padavan")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Mở OpenVPN") { openOpenVpnApp() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Đóng") { showPadavanVpnGuide = false }
                }
            }
        }
    }

    // MARK: - Helpers

    private func refreshVpnStatus() {
        if let iface = NetworkPrintClient.activeVpnInterfaceSummary() {
            vpnStatusText = "Đang kết nối OpenVPN (\(iface)) • Sẵn sàng in từ xa"
        } else {
            vpnStatusText = "Chưa bật OpenVPN (Bật OpenVPN Connect khi in qua 4G/5G từ xa)"
        }
    }

    private func rebootEsp32Server(ip: String) {
        Task {
            guard let url = URL(string: "http://\(ip)/api/reboot") else { return }
            var req = URLRequest(url: url, timeoutInterval: 5)
            req.httpMethod = "POST"
            do {
                let (_, resp) = try await URLSession.shared.data(for: req)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                if (200..<300).contains(code) {
                    alertMessage = "Đã gửi lệnh khởi động lại ESP32 (\(ip)) thành công!"
                } else {
                    alertMessage = "ESP32 phản hồi HTTP \(code) (chỉ hỗ trợ trên ESP32-S3 AirPrint)."
                }
            } catch {
                alertMessage = "Không gửi được /api/reboot tới \(ip): \(error.localizedDescription)"
            }
        }
    }

    private func checkGithubLatestRelease() {
        Task {
            guard let url = URL(string: "https://api.github.com/repos/letinh1000/PrinterOne/releases/latest") else { return }
            var req = URLRequest(url: url, timeoutInterval: 8)
            req.setValue("PrinterOne-iOS", forHTTPHeaderField: "User-Agent")
            do {
                let (data, _) = try await URLSession.shared.data(for: req)
                if let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                   let latestTag = json["tag_name"] as? String {
                    let curVer = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
                    let cleanLatest = latestTag.hasPrefix("v") ? String(latestTag.dropFirst()) : latestTag
                    if !cleanLatest.isEmpty && cleanLatest != curVer {
                        alertMessage = "Có phiên bản mới \(latestTag) trên GitHub (hiện tại v\(curVer)). Mở github.com/letinh1000/PrinterOne/releases để tải bản mới!"
                    } else {
                        alertMessage = "Bạn đang dùng phiên bản mới nhất (v\(curVer))!"
                    }
                }
            } catch {
                alertMessage = "Không kiểm tra được cập nhật: \(error.localizedDescription)"
            }
        }
    }

    private func openOpenVpnApp() {
        if let url = URL(string: "openvpn://"), UIApplication.shared.canOpenURL(url) {
            UIApplication.shared.open(url)
        } else if let storeURL = URL(string: "https://apps.apple.com/app/openvpn-connect/id590379981") {
            UIApplication.shared.open(storeURL)
        }
    }

    private func testVpnPrinterConnection() {
        refreshVpnStatus()
        let active = printerStore.activePrinter
        let targetIp: String
        let targetPort: Int
        let label: String
        if active.hasNgrokEndpoint {
            targetIp = active.resolvedNgrokHost
            targetPort = active.resolvedNgrokPort
            label = "Ngrok TCP"
        } else {
            let resolvedHost = active.resolvedRemoteHost
            targetIp = resolvedHost.isEmpty ? "10.8.0.1" : resolvedHost
            targetPort = active.effectiveRemotePort
            label = "OpenVPN"
        }
        Task {
            let okPrimary = await NetworkPrintClient.testConnection(host: targetIp, port: targetPort, timeout: 5.0)
            if okPrimary {
                alertMessage = "\(label) sẵn sàng cho \(active.name)! (\(targetIp):\(targetPort))"
                printerStore.checkActivePrinterOnline()
                return
            }
            alertMessage = "Chưa kết nối được \(label) (\(targetIp):\(targetPort)). Kiểm tra cấu hình từ xa của máy \(active.name)!"
        }
    }

    private func syncFormWithActivePrinter() {
        let p = printerStore.activePrinter
        formName = p.name
        formColorMode = p.colorMode
        formIp = p.ip
        formVpnIp = p.remoteVpnIp
        formVpnPort = p.remotePort > 0 ? String(p.remotePort) : ""
        formRemoteEnabled = p.remoteEnabled
        formProto = p.protocol
        formPort = String(p.port)
        formQueue = p.queueName
    }

    private func handlePickedDocument(url: URL) {
        do {
            let spooled = try jobManager.copyToSpool(from: url)
            let name = url.lastPathComponent
            let ext = url.pathExtension.lowercased()
            // Magic-byte sniffing for misnamed files like "downloadfile.bin"
            var isPDF = ext == "pdf"
            var isPRN = ext == "prn"
            if !isPDF && !isPRN, let fh = try? FileHandle(forReadingFrom: spooled) {
                let hdr = fh.readData(ofLength: 64)
                try? fh.close()
                if let ascii = String(data: hdr, encoding: .isoLatin1) {
                    if ascii.contains("%PDF-") { isPDF = true }
                    else if ascii.contains("%-12345X") || ascii.contains("@PJL") || ascii.contains("ivec:operation") { isPRN = true }
                }
            }

            if isPDF {
                let count = CanonG1010RasterEncoder.pdfPageCount(url: spooled)
                let thumb = CanonG1010RasterEncoder.renderPDFPreview(url: spooled)
                pendingRequest = PendingPrintRequest(
                    title: name, isPDF: true, isPRN: false,
                    fileURL: spooled, images: [], previewImage: thumb, pageCount: max(1, count)
                )
            } else if isPRN {
                pendingRequest = PendingPrintRequest(
                    title: name, isPDF: false, isPRN: true,
                    fileURL: spooled, images: [], previewImage: nil, pageCount: 1
                )
            } else if let img = UIImage(contentsOfFile: spooled.path) {
                pendingRequest = PendingPrintRequest(
                    title: name, isPDF: false, isPRN: false,
                    fileURL: nil, images: [img], previewImage: img, pageCount: 1
                )
            } else {
                alertMessage = "Định dạng tập tin không được hỗ trợ: \(name)"
            }
        } catch {
            alertMessage = "Không thể đọc tập tin: \(error.localizedDescription)"
        }
    }
}
