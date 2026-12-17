import SwiftUI

struct PrintQueueSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var printerStore: PrinterStore
    @EnvironmentObject var jobManager: PrintJobManager
    @State private var filterMode: Int = 0 // 0=All, 1=Active, 2=Completed, 3=Failed

    private var activeCount: Int {
        jobManager.jobs.filter { $0.status.isActive }.count
    }

    private var completedCount: Int {
        jobManager.jobs.filter {
            if case .completed = $0.status { return true }
            return false
        }.count
    }

    private var failedCount: Int {
        jobManager.jobs.filter {
            if case .failed = $0.status { return true }
            return false
        }.count
    }

    private var filteredJobs: [PrintJobItem] {
        jobManager.jobs.filter { job in
            switch filterMode {
            case 1: return job.status.isActive
            case 2:
                if case .completed = job.status { return true }
                return false
            case 3:
                if case .failed = job.status { return true }
                return false
            default:
                return true
            }
        }
    }

    var body: some View {
        NavigationView {
            List {
                Section {
                    HStack {
                        Text("Tổng: \(jobManager.jobs.count)")
                        Spacer()
                        Text("Đang in: \(activeCount)").foregroundColor(.blue)
                        Spacer()
                        Text("Xong: \(completedCount)").foregroundColor(.green)
                        Spacer()
                        Text("Lỗi: \(failedCount)").foregroundColor(.red)
                    }
                    .font(.caption.bold())

                    Picker("Lọc lịch sử", selection: $filterMode) {
                        Text("Tất cả").tag(0)
                        Text("Đang in").tag(1)
                        Text("Thành công").tag(2)
                        Text("Lỗi").tag(3)
                    }
                    .pickerStyle(.segmented)
                }

                if filteredJobs.isEmpty {
                    Text(jobManager.jobs.isEmpty ? "Chưa có lệnh in nào trong hàng đợi." : "Không có lệnh in nào thuộc bộ lọc này.")
                        .foregroundColor(.secondary)
                        .padding(.vertical, 20)
                } else {
                    ForEach(filteredJobs) { job in
                        VStack(alignment: .leading, spacing: 6) {
                            HStack {
                                Text("\(job.title) [\(job.status.label)]")
                                    .font(.subheadline.bold())
                                    .lineLimit(1)
                                Spacer()
                                if job.status.isActive {
                                    Button("Hủy") { jobManager.cancelJob(job) }
                                        .font(.caption.bold())
                                        .foregroundColor(.red)
                                } else if case .failed = job.status {
                                    Button("Thử lại") {
                                        jobManager.retryJob(job, currentProfile: printerStore.activePrinter)
                                    }
                                    .font(.caption.bold())
                                    .foregroundColor(.blue)
                                }
                            }

                            Text(job.statusMessage)
                                .font(.caption)
                                .foregroundColor({
                                    if case .failed = job.status { return .red }
                                    return .secondary
                                }())

                            if job.status.isRunning {
                                ProgressView(value: Double(job.progress), total: 100.0)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }
            }
            .navigationTitle("Hàng đợi & Lịch sử in")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Xóa đã xong") { jobManager.clearFinished() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Đóng") { dismiss() }
                }
            }
        }
    }
}
