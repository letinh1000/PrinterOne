import SwiftUI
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
    @Binding var incomingURL: URL?

    @StateObject private var scanner = LanPrinterScanner()
    @State private var selectedTab = 0

    // Pickers & Sheets
    @State private var showDocPicker = false
    @State private var selectedPhotoItems: [PhotosPickerItem] = []
    @State private var pendingRequest: PendingPrintRequest?
    @State private var showQueueSheet = false
    @State private var showQuickNoteSheet = false

    // Quick Note
    @State private var noteTitle = ""
    @State private var noteBody = ""

    // Manual Printer Form
    @State private var formName = ""
    @State private var formIp = ""
    @State private var formProto: PrinterProtocol = .raw
    @State private var formPort = "9100"
    @State private var formQueue = "LPRServer"
    @State private var alertMessage: String?

    var body: some View {
        VStack(spacing: 0) {
            headerBanner
            Divider()
            TabView(selection: $selectedTab) {
                homeTab
                    .tabItem { Label("Home", systemImage: "house.fill") }
                    .tag(0)
                printersTab
                    .tabItem { Label("Add/Switch", systemImage: "printer.fill") }
                    .tag(1)
                settingsTab
                    .tabItem { Label("Settings", systemImage: "gearshape.fill") }
                    .tag(2)
            }
            .accentColor(Color(red: 0.10, green: 0.45, blue: 0.91))
        }
        .onAppear {
            syncFormWithActivePrinter()
            printerStore.checkActivePrinterOnline()
        }
        .onChange(of: incomingURL) { _, newURL in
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
        .onChange(of: selectedPhotoItems) { _, items in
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
                .background(Color.white.opacity(0.75))
                .cornerRadius(14)

            VStack(alignment: .leading, spacing: 3) {
                Text(printerStore.activePrinter.name)
                    .font(.headline)
                    .foregroundColor(Color(red: 0.12, green: 0.16, blue: 0.23))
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
            LinearGradient(
                colors: [Color(red: 0.86, green: 0.93, blue: 1.0), Color(red: 0.91, green: 0.98, blue: 0.94)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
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

                liveSpoolerCard
            }
            .padding(14)
        }
        .background(Color(red: 0.96, green: 0.97, blue: 0.98))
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
                .foregroundColor(Color(red: 0.12, green: 0.16, blue: 0.23))
            Text(subtitle)
                .font(.caption2)
                .foregroundColor(.secondary)
        }
        .frame(maxWidth: .infinity)
        .frame(height: 126)
        .background(Color.white)
        .cornerRadius(16)
        .shadow(color: Color.black.opacity(0.05), radius: 4, y: 2)
    }

    private var liveSpoolerCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(spoolerSummaryText)
                    .font(.caption)
                    .foregroundColor(Color(red: 0.20, green: 0.25, blue: 0.33))
                    .lineLimit(2)
                Spacer()
                if let active = jobManager.activeJob, active.status.isActive {
                    Button("Hủy") {
                        jobManager.cancelJob(active)
                    }
                    .font(.caption.bold())
                    .foregroundColor(.red)
                }
                Button("Hàng đợi (\(jobManager.pendingCount))") {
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
        .background(Color.white)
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
                // LAN Scanner Card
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
                        .background(Color(red: 0.94, green: 0.97, blue: 1.0))
                        .cornerRadius(8)
                    }
                }
                .padding(14)
                .background(Color.white)
                .cornerRadius(14)

                // Manual IP Form
                VStack(alignment: .leading, spacing: 10) {
                    Text("Thêm / Cấu hình máy in IP thủ công").font(.subheadline.bold())
                    TextField("Tên máy in (VD: Canon G1010)", text: $formName).textFieldStyle(.roundedBorder)
                    TextField("Địa chỉ IP (VD: 192.168.11.10)", text: $formIp)
                        .keyboardType(.numbersAndPunctuation)
                        .textFieldStyle(.roundedBorder)

                    Picker("Giao thức", selection: $formProto) {
                        ForEach(PrinterProtocol.allCases) { p in
                            Text(p.displayName).tag(p)
                        }
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: formProto) { _, newProto in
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
                            let ip = formIp.trimmingCharacters(in: .whitespacesAndNewlines)
                            let port = Int(formPort) ?? formProto.defaultPort
                            Task {
                                let ok = await NetworkPrintClient.testConnection(host: ip, port: port)
                                alertMessage = ok
                                    ? "Kết nối thành công tới \(ip):\(port) (\(formProto.rawValue))!"
                                    : "Không kết nối được tới \(ip):\(port). Hãy thử chuyển sang \(formProto == .lpr ? "RAW (9100)" : "LPR (515)")."
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.blue))

                        Button("Lưu & Chọn") {
                            let ip = formIp.trimmingCharacters(in: .whitespacesAndNewlines)
                            let name = formName.trimmingCharacters(in: .whitespacesAndNewlines)
                            let profile = PrinterProfile(
                                name: name.isEmpty ? "Canon G1010 (\(ip))" : name,
                                ip: ip.isEmpty ? "192.168.11.10" : ip,
                                protocol: formProto,
                                port: Int(formPort) ?? formProto.defaultPort,
                                queueName: formQueue.isEmpty ? "LPRServer" : formQueue,
                                colorMode: printerStore.activePrinter.colorMode,
                                copies: printerStore.activePrinter.copies
                            )
                            printerStore.upsertAndSelect(profile)
                            syncFormWithActivePrinter()
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(Color(red: 0.10, green: 0.45, blue: 0.91))
                        .foregroundColor(.white)
                        .cornerRadius(10)
                    }
                }
                .padding(14)
                .background(Color.white)
                .cornerRadius(14)

                // Saved Printers List
                VStack(alignment: .leading, spacing: 8) {
                    Text("Danh sách máy in đã lưu").font(.subheadline.bold())
                    ForEach(printerStore.printers) { p in
                        let isActive = p.id == printerStore.activePrinter.id
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(p.name + (isActive ? " [Đang chọn]" : ""))
                                    .font(.subheadline.bold())
                                    .foregroundColor(isActive ? .blue : .primary)
                                Text(p.subtitle).font(.caption).foregroundColor(.secondary)
                            }
                            Spacer()
                            if printerStore.printers.count > 1 {
                                Button("Xóa") { printerStore.delete(p) }
                                    .font(.caption)
                                    .foregroundColor(.red)
                            }
                        }
                        .padding(10)
                        .background(isActive ? Color(red: 0.93, green: 0.96, blue: 1.0) : Color(red: 0.97, green: 0.98, blue: 0.99))
                        .cornerRadius(8)
                        .onTapGesture {
                            printerStore.select(p)
                            syncFormWithActivePrinter()
                        }
                    }
                }
                .padding(14)
                .background(Color.white)
                .cornerRadius(14)
            }
            .padding(14)
        }
        .background(Color(red: 0.96, green: 0.97, blue: 0.98))
    }

    // MARK: - Tab 3: Settings

    private var settingsTab: some View {
        Form {
            Section("Chế độ in mặc định (Canon G1010)") {
                Picker("Chế độ màu", selection: Binding(
                    get: { printerStore.activePrinter.colorMode },
                    set: { newMode in
                        var p = printerStore.activePrinter
                        p.colorMode = newMode
                        printerStore.upsertAndSelect(p)
                    }
                )) {
                    ForEach(PrintColorMode.allCases) { m in
                        Text(m.displayName).tag(m)
                    }
                }

                Stepper("Số bản in mặc định: \(printerStore.activePrinter.copies)", value: Binding(
                    get: { printerStore.activePrinter.copies },
                    set: { val in
                        var p = printerStore.activePrinter
                        p.copies = val
                        printerStore.upsertAndSelect(p)
                    }
                ), in: 1...20)
            }

            Section("In trực tiếp từ ứng dụng khác trên iOS") {
                Text("Mở bất kỳ tập tin PDF, Ảnh hoặc văn bản nào trong Tệp (Files), Ảnh (Photos), Safari, Zalo → bấm nút Chia sẻ (Share) → chọn PrinterOne để in ngay.")
                    .font(.caption)
                    .foregroundColor(.secondary)
            }

            Section("Giới thiệu") {
                VStack(alignment: .leading, spacing: 4) {
                    Text("PrinterOne for iOS v2.2").font(.headline)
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

    // MARK: - Helpers

    private func syncFormWithActivePrinter() {
        let p = printerStore.activePrinter
        formName = p.name
        formIp = p.ip
        formProto = p.protocol
        formPort = String(p.port)
        formQueue = p.queueName
    }

    private func handlePickedDocument(url: URL) {
        do {
            let spooled = try jobManager.copyToSpool(from: url)
            let name = url.lastPathComponent
            let ext = url.pathExtension.lowercased()
            let isPDF = ext == "pdf"
            let isPRN = ext == "prn"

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
