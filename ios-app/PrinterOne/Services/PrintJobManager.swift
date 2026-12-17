import Foundation
import UIKit
import Combine

enum PrintJobType {
    case pdf(URL)
    case images([UIImage])
    case rawPRN(URL)
    case text(title: String, body: String)
    case testPage
}

enum PrintJobStatus: Equatable {
    case queued
    case encoding
    case sending
    case completed
    case failed(String)
    case cancelled

    var isActive: Bool {
        switch self {
        case .queued, .encoding, .sending: return true
        default: return false
        }
    }

    var isRunning: Bool {
        switch self {
        case .encoding, .sending: return true
        default: return false
        }
    }

    var label: String {
        switch self {
        case .queued: return "Đang chờ"
        case .encoding: return "Đang xử lý"
        case .sending: return "Đang gửi"
        case .completed: return "Hoàn tất"
        case .failed: return "Lỗi"
        case .cancelled: return "Đã hủy"
        }
    }
}

final class PrintJobItem: Identifiable, ObservableObject {
    let id = UUID().uuidString
    let title: String
    let type: PrintJobType
    var profile: PrinterProfile
    let options: PrintOptions
    let createdAt = Date()

    @Published var status: PrintJobStatus = .queued
    @Published var progress: Int = 0
    @Published var statusMessage: String = "Đang chờ trong hàng đợi..."

    private let cancelLock = NSLock()
    private var _isCancelled = false

    var isCancelled: Bool {
        cancelLock.lock(); defer { cancelLock.unlock() }
        return _isCancelled
    }

    func markCancelled() {
        cancelLock.lock(); _isCancelled = true; cancelLock.unlock()
    }

    func resetForRetry(updatedProfile: PrinterProfile) {
        cancelLock.lock(); _isCancelled = false; cancelLock.unlock()
        var merged = updatedProfile
        merged.colorMode = profile.colorMode
        profile = merged
        status = .queued
        progress = 0
        statusMessage = "Đang chờ in lại..."
    }

    init(title: String, type: PrintJobType, profile: PrinterProfile, options: PrintOptions) {
        self.title = title
        self.type = type
        self.profile = profile
        self.options = options
    }
}

/// Non-blocking iOS background print spooler & sequential job queue.
@MainActor
final class PrintJobManager: ObservableObject {
    static let shared = PrintJobManager()

    @Published var jobs: [PrintJobItem] = []

    private var workerTask: Task<Void, Never>?
    private var bgTaskId: UIBackgroundTaskIdentifier = .invalid

    var activeJob: PrintJobItem? {
        jobs.first(where: { $0.status.isRunning }) ?? jobs.first(where: { $0.status == .queued })
    }

    var pendingCount: Int {
        jobs.filter { $0.status.isActive }.count
    }

    var spoolDirectory: URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("print_spool", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    func copyToSpool(from sourceURL: URL) throws -> URL {
        let accessed = sourceURL.startAccessingSecurityScopedResource()
        defer { if accessed { sourceURL.stopAccessingSecurityScopedResource() } }
        let ext = sourceURL.pathExtension.isEmpty ? "bin" : sourceURL.pathExtension
        let dest = spoolDirectory.appendingPathComponent("spool_\(UUID().uuidString).\(ext)")
        try FileManager.default.copyItem(at: sourceURL, to: dest)
        return dest
    }

    func enqueue(title: String, type: PrintJobType, profile: PrinterProfile, options: PrintOptions = PrintOptions()) {
        let item = PrintJobItem(title: title, type: type, profile: profile, options: options)
        jobs.insert(item, at: 0)
        trimHistory()
        startWorkerIfNeeded()
    }

    func cancelJob(_ job: PrintJobItem) {
        job.markCancelled()
        if job.status == .queued {
            job.status = .cancelled
            job.statusMessage = "Đã hủy trong hàng đợi"
        } else {
            job.statusMessage = "Đang hủy..."
        }
        objectWillChange.send()
    }

    func retryJob(_ job: PrintJobItem, currentProfile: PrinterProfile) {
        job.resetForRetry(updatedProfile: currentProfile)
        objectWillChange.send()
        startWorkerIfNeeded()
    }

    func clearFinished() {
        jobs.removeAll { !$0.status.isActive }
    }

    private func trimHistory() {
        var finished = 0
        jobs.removeAll { item in
            if !item.status.isActive {
                finished += 1
                return finished > 20
            }
            return false
        }
    }

    private func startWorkerIfNeeded() {
        guard workerTask == nil else { return }
        beginBackgroundTaskIfNeeded()
        workerTask = Task {
            while let next = self.jobs.reversed().first(where: { $0.status == .queued }) {
                await self.execute(job: next)
            }
            self.workerTask = nil
            self.endBackgroundTaskIfNeeded()
        }
    }

    private func execute(job: PrintJobItem) async {
        if job.isCancelled {
            job.status = .cancelled
            job.statusMessage = "Đã hủy: \(job.title)"
            return
        }

        let tempPrn = spoolDirectory.appendingPathComponent("out_\(job.id).prn")
        defer { try? FileManager.default.removeItem(at: tempPrn) }

        do {
            job.status = .encoding
            job.progress = 2
            job.statusMessage = "Bắt đầu xử lý \(job.title)..."
            objectWillChange.send()

            let payloadURL: URL
            let isColor = job.profile.colorMode == .color
            let isHpDirect = job.profile.colorMode.isHpPdfDirect || job.profile.protocol == .ipp
            let isThermal = job.profile.colorMode.isThermalEscPos
            let isTspl = job.profile.colorMode.isThermalTspl
            let isUniversal = job.profile.colorMode.isUniversalDriver
            let thermalW = job.profile.colorMode.thermalWidthPx

            switch job.type {
            case .rawPRN(let url):
                payloadURL = url
            case .pdf(let url):
                if job.profile.colorMode == .rawPassthrough {
                    payloadURL = url
                } else if isUniversal {
                    try await Task.detached(priority: .userInitiated) {
                        try UniversalPrinterEncoder.encodePDF(
                            mode: job.profile.colorMode,
                            pdfURL: url, outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }.value
                    payloadURL = tempPrn
                } else if isTspl {
                    try await Task.detached(priority: .userInitiated) {
                        try ThermalTsplEncoder.encodePDF(
                            pdfURL: url, outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }.value
                    payloadURL = tempPrn
                } else if isThermal {
                    try await Task.detached(priority: .userInitiated) {
                        try ThermalEscPosEncoder.encodePDF(
                            pdfURL: url, outURL: tempPrn, paperWidthPx: thermalW, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }.value
                    payloadURL = tempPrn
                } else if isHpDirect {
                    try await Task.detached(priority: .userInitiated) {
                        try HpPdfDirectEncoder.encodePDF(
                            pdfURL: url, outURL: tempPrn, options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }.value
                    payloadURL = tempPrn
                } else {
                    var effOpts = job.options
                    let totalPdfPages = CanonG1010RasterEncoder.pdfPageCount(url: url)
                    let fileSize = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int64) ?? 0
                    if totalPdfPages > 10 || fileSize > (12 * 1024 * 1024) {
                        effOpts.fastLowMemMode = true
                    }
                    let startP = max(1, effOpts.fromPage)
                    let endP = totalPdfPages > 0 ? min(totalPdfPages, effOpts.toPage) : totalPdfPages
                    let spanPages = (endP >= startP) ? (endP - startP + 1) : totalPdfPages

                    if spanPages > 6 && effOpts.pageFilter == .all && !effOpts.reverseOrder {
                        let batchSize = 4
                        let copies = max(1, effOpts.copies)
                        var batches: [(Int, Int, Int)] = []
                        for c in 1...copies {
                            var p = startP
                            while p <= endP {
                                batches.append((p, min(endP, p + batchSize - 1), c))
                                p += batchSize
                            }
                        }
                        let totalBatches = batches.count
                        for (bIdx, range) in batches.enumerated() {
                            if job.isCancelled { throw NetworkPrintClient.PrintError.cancelled }
                            let batchPrn = spoolDirectory.appendingPathComponent("batch_\(job.id)_\(bIdx).prn")
                            defer { try? FileManager.default.removeItem(at: batchPrn) }
                            var bOpts = effOpts
                            bOpts.copies = 1
                            bOpts.fromPage = range.0
                            bOpts.toPage = range.1
                            let label = "trang \(range.0)-\(range.1)/\(endP)" + (copies > 1 ? " (Bản \(range.2)/\(copies))" : "")
                            job.status = .encoding
                            job.statusMessage = "Đang xử lý cuốn chiếu \(label) (150 DPI)..."
                            objectWillChange.send()

                            try await Task.detached(priority: .userInitiated) {
                                try CanonG1010RasterEncoder.encodePDF(
                                    pdfURL: url, outPrnURL: batchPrn, colorMode: isColor,
                                    options: bOpts, jobName: "\(job.title)_p\(range.0)-\(range.1)",
                                    isCancelled: { job.isCancelled },
                                    onProgress: { _, _ in }
                                )
                            }.value

                            job.status = .sending
                            try await NetworkPrintClient.sendFile(
                                profile: job.profile,
                                dataURL: batchPrn,
                                jobName: "\(job.title)_p\(range.0)-\(range.1)",
                                isCancelled: { job.isCancelled },
                                onProgress: { pct, _ in
                                    Task { @MainActor in
                                        let overall = ((bIdx * 100) + pct) / max(1, totalBatches)
                                        job.progress = max(5, min(99, overall))
                                        job.statusMessage = "In cuốn chiếu \(label) (\(pct)%)"
                                        self.objectWillChange.send()
                                    }
                                }
                            )
                        }
                        job.status = .completed
                        job.progress = 100
                        job.statusMessage = "Đã in xong '\(job.title)' (\(spanPages) trang • \(job.profile.ip))"
                        objectWillChange.send()
                        return
                    }

                    let finalOpts = effOpts
                    try await Task.detached(priority: .userInitiated) {
                        try CanonG1010RasterEncoder.encodePDF(
                            pdfURL: url, outPrnURL: tempPrn, colorMode: isColor,
                            options: finalOpts, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }.value
                    payloadURL = tempPrn
                }
            case .images(let imgs):
                try await Task.detached(priority: .userInitiated) {
                    if isUniversal {
                        try UniversalPrinterEncoder.encodeImages(
                            mode: job.profile.colorMode,
                            images: imgs, outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isTspl {
                        try ThermalTsplEncoder.encodeImages(
                            images: imgs, outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isThermal {
                        try ThermalEscPosEncoder.encodeImages(
                            images: imgs, outURL: tempPrn, paperWidthPx: thermalW, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isHpDirect {
                        try HpPdfDirectEncoder.encodeImages(
                            images: imgs, outURL: tempPrn, options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else {
                        try CanonG1010RasterEncoder.encodeImages(
                            images: imgs, outPrnURL: tempPrn, colorMode: isColor,
                            options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }
                }.value
                payloadURL = tempPrn
            case .text(let tTitle, let tBody):
                let img = CanonG1010RasterEncoder.createTextDocumentImage(title: tTitle, body: tBody)
                try await Task.detached(priority: .userInitiated) {
                    if isUniversal {
                        try UniversalPrinterEncoder.encodeImages(
                            mode: job.profile.colorMode, images: [img], outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isTspl {
                        try ThermalTsplEncoder.encodeImages(
                            images: [img], outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isThermal {
                        try ThermalEscPosEncoder.encodeImages(
                            images: [img], outURL: tempPrn, paperWidthPx: thermalW, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isHpDirect {
                        try HpPdfDirectEncoder.encodeImages(
                            images: [img], outURL: tempPrn, options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else {
                        try CanonG1010RasterEncoder.encodeImages(
                            images: [img], outPrnURL: tempPrn, colorMode: isColor,
                            options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }
                }.value
                payloadURL = tempPrn
            case .testPage:
                let img = CanonG1010RasterEncoder.createTestPageImage(profile: job.profile)
                try await Task.detached(priority: .userInitiated) {
                    if isUniversal {
                        try UniversalPrinterEncoder.encodeImages(
                            mode: job.profile.colorMode, images: [img], outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isTspl {
                        try ThermalTsplEncoder.encodeImages(
                            images: [img], outURL: tempPrn, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isThermal {
                        try ThermalEscPosEncoder.encodeImages(
                            images: [img], outURL: tempPrn, paperWidthPx: thermalW, options: job.options,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else if isHpDirect {
                        try HpPdfDirectEncoder.encodeImages(
                            images: [img], outURL: tempPrn, options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    } else {
                        try CanonG1010RasterEncoder.encodeImages(
                            images: [img], outPrnURL: tempPrn, colorMode: isColor,
                            options: job.options, jobName: job.title,
                            isCancelled: { job.isCancelled },
                            onProgress: { pct, msg in
                                Task { @MainActor in
                                    job.progress = max(2, pct / 2)
                                    job.statusMessage = msg
                                    self.objectWillChange.send()
                                }
                            }
                        )
                    }
                }.value
                payloadURL = tempPrn
            }

            if job.isCancelled { throw NetworkPrintClient.PrintError.cancelled }

            job.status = .sending
            job.progress = 52
            job.statusMessage = "Đang đẩy dữ liệu tới \(job.profile.ip)..."
            objectWillChange.send()

            try await NetworkPrintClient.sendFile(
                profile: job.profile,
                dataURL: payloadURL,
                jobName: job.title,
                isCancelled: { job.isCancelled },
                onProgress: { pct, msg in
                    Task { @MainActor in
                        job.progress = 50 + (pct / 2)
                        job.statusMessage = msg
                        self.objectWillChange.send()
                    }
                }
            )

            job.status = .completed
            job.progress = 100
            job.statusMessage = "Đã in xong '\(job.title)' (\(job.profile.ip))"
            objectWillChange.send()

        } catch is CancellationError, CanonG1010RasterEncoder.EncoderError.cancelled, NetworkPrintClient.PrintError.cancelled {
            job.status = .cancelled
            job.statusMessage = "Đã hủy: \(job.title)"
            objectWillChange.send()
        } catch {
            job.status = .failed(error.localizedDescription)
            job.statusMessage = "Lỗi in '\(job.title)': \(error.localizedDescription)"
            objectWillChange.send()
        }
    }

    private func beginBackgroundTaskIfNeeded() {
        guard bgTaskId == .invalid else { return }
        bgTaskId = UIApplication.shared.beginBackgroundTask(withName: "PrinterOneSpooler") { [weak self] in
            self?.endBackgroundTaskIfNeeded()
        }
    }

    private func endBackgroundTaskIfNeeded() {
        if bgTaskId != .invalid {
            UIApplication.shared.endBackgroundTask(bgTaskId)
            bgTaskId = .invalid
        }
    }
}
