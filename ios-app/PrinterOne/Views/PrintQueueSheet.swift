import SwiftUI

struct PrintQueueSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var printerStore: PrinterStore
    @EnvironmentObject var jobManager: PrintJobManager

    var body: some View {
        NavigationView {
            List {
                if jobManager.jobs.isEmpty {
                    Text("Chưa có lệnh in nào trong hàng đợi.")
                        .foregroundColor(.secondary)
                        .padding(.vertical, 20)
                } else {
                    ForEach(jobManager.jobs) { job in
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
