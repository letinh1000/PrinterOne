import SwiftUI

struct PrintOptionsSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var printerStore: PrinterStore
    @EnvironmentObject var jobManager: PrintJobManager

    let request: PendingPrintRequest

    @State private var selectedPrinterId: String = ""
    @State private var printInColor: Bool = false
    @State private var options = PrintOptions()
    @State private var fromPageText = "1"
    @State private var toPageText = ""

    private var selectedPrinter: PrinterProfile {
        printerStore.printers.first(where: { $0.id == selectedPrinterId }) ?? printerStore.activePrinter
    }

    var body: some View {
        NavigationView {
            Form {
                if let preview = request.previewImage {
                    Section {
                        HStack {
                            Spacer()
                            Image(uiImage: preview)
                                .resizable()
                                .scaledToFit()
                                .frame(maxHeight: 220)
                                .cornerRadius(8)
                                .shadow(radius: 2)
                            Spacer()
                        }
                        Text("\(request.title)" + (request.isPDF ? " (\(request.pageCount) trang)" : ""))
                            .font(.subheadline.bold())
                            .frame(maxWidth: .infinity, alignment: .center)
                    }
                }

                Section("Máy in & Cơ bản") {
                    Picker("Máy in", selection: $selectedPrinterId) {
                        ForEach(printerStore.printers) { p in
                            Text("\(p.name) (\(p.ip):\(p.port))").tag(p.id)
                        }
                    }

                    if !request.isPRN && selectedPrinter.colorMode.supportsColor {
                        Picker("Chế độ màu", selection: $printInColor) {
                            Text("Đen trắng (Tốc độ cao)").tag(false)
                            Text("In màu (Color)").tag(true)
                        }
                    }

                    Stepper("Bản sao: \(options.copies)", value: $options.copies, in: 1...20)

                    Picker("Bố trí", selection: $options.orientation) {
                        ForEach(PrintOrientation.allCases) { o in
                            Text(o.displayName).tag(o)
                        }
                    }
                }

                if request.isPDF {
                    Section("Khoảng trang & Hai mặt") {
                        HStack {
                            Text("Từ trang")
                            TextField("1", text: $fromPageText)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                            Text("Đến")
                            TextField("\(request.pageCount)", text: $toPageText)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                        }

                        Picker("In 2 mặt thủ công", selection: $options.pageFilter) {
                            ForEach(PageFilterMode.allCases) { f in
                                Text(f.displayName).tag(f)
                            }
                        }

                        Toggle("In ngược thứ tự (trang cuối trước)", isOn: $options.reverseOrder)
                    }
                }

                if request.images.count > 1 {
                    Section("Ghép nhiều ảnh (N-up)") {
                        Picker("Bố cục", selection: $options.photosPerPage) {
                            Text("1 ảnh / trang A4").tag(1)
                            Text("2 ảnh / trang A4").tag(2)
                            Text("4 ảnh / trang A4").tag(4)
                        }
                        if options.photosPerPage > 1 {
                            Toggle("Kẻ khung viền mỏng quanh từng ảnh", isOn: $options.nupBorder)
                        }
                    }
                }

                Section("Tùy chọn nâng cao") {
                    Picker("Tỉ lệ & Lề", selection: $options.scaleMode) {
                        ForEach(ScaleMode.allCases) { s in
                            Text(s.displayName).tag(s)
                        }
                    }

                    Picker("Dithering", selection: $options.ditherMode) {
                        ForEach(DitherMode.allCases) { d in
                            Text(d.displayName).tag(d)
                        }
                    }

                    VStack(alignment: .leading) {
                        Text("Độ sáng: \(options.brightness >= 0 ? "+" : "")\(options.brightness)%")
                            .font(.subheadline)
                        Slider(value: Binding(
                            get: { Double(options.brightness) },
                            set: { options.brightness = Int($0) }
                        ), in: -40...40, step: 5)
                    }

                    VStack(alignment: .leading) {
                        Text("Độ đậm mực (Darkness): \(options.darkness > 0 ? "+" : "")\(options.darkness)")
                            .font(.subheadline)
                        Slider(value: Binding(
                            get: { Double(options.darkness) },
                            set: { options.darkness = Int($0) }
                        ), in: -30...30, step: 5)
                    }

                    VStack(alignment: .leading) {
                        Text("Độ tương phản (Contrast): \(options.contrast > 0 ? "+" : "")\(options.contrast)")
                            .font(.subheadline)
                        Slider(value: Binding(
                            get: { Double(options.contrast) },
                            set: { options.contrast = Int($0) }
                        ), in: -30...30, step: 5)
                    }

                    Toggle("Chế độ nhanh 150 DPI (Tối ưu PDF lớn)", isOn: $options.fastLowMemMode)
                }
            }
            .navigationTitle("Tùy chọn in ấn")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Hủy") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("In ngay (Nền)") {
                        enqueueAndDismiss()
                    }
                    .bold()
                }
            }
            .onAppear {
                selectedPrinterId = printerStore.activePrinter.id
                printInColor = (printerStore.activePrinter.colorMode == .color || printerStore.activePrinter.colorMode == .hpPdfColor)
                options.copies = printerStore.activePrinter.copies
                if request.isPDF {
                    toPageText = "\(request.pageCount)"
                }
            }
            .onChange(of: selectedPrinterId) { _ in
                printInColor = (selectedPrinter.colorMode == .color || selectedPrinter.colorMode == .hpPdfColor)
            }
        }
    }

    private func enqueueAndDismiss() {
        var chosen = selectedPrinter
        if request.isPRN {
            chosen.colorMode = .rawPassthrough
        } else if chosen.colorMode.supportsColor {
            if chosen.colorMode.isHpPdfDirect {
                chosen.colorMode = printInColor ? .hpPdfColor : .hpPdfDirect
            } else {
                chosen.colorMode = printInColor ? .color : .bw
            }
        }

        var opts = options
        if request.isPDF {
            opts.fromPage = max(1, Int(fromPageText) ?? 1)
            opts.toPage = Int(toPageText) ?? Int.max
        }

        if request.isPDF, let url = request.fileURL {
            jobManager.enqueue(title: request.title, type: .pdf(url), profile: chosen, options: opts)
        } else if request.isPRN, let url = request.fileURL {
            jobManager.enqueue(title: request.title, type: .rawPRN(url), profile: chosen, options: opts)
        } else if !request.images.isEmpty {
            jobManager.enqueue(title: request.title, type: .images(request.images), profile: chosen, options: opts)
        }
        dismiss()
    }
}
