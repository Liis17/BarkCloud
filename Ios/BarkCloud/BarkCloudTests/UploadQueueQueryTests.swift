import Foundation
import SwiftData
import XCTest
@testable import BarkCloud

final class UploadQueueQueryTests: XCTestCase {
    func testStoreQueriesMatchSnapshotSemanticsAcrossSQLiteAndFallbackStore() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        for config in [ModelConfiguration(isStoredInMemoryOnly: true),
                       ModelConfiguration(url: dir.appendingPathComponent("queue.sqlite"), cloudKitDatabase: .none)] {
            let container = try ModelContainer(for: UploadJob.self, configurations: config)
            let store = UploadQueueStore(container: container)
            let writer = ModelContext(container)
            // Large terminal history plus legacy, future, retry and attach-only records.
            let states = ["completed", "failed", "cancelled"]
            let active = ["pending", "preparing", "running", "hashing", "creatingSession", "uploading",
                          "completing", "processing", "attaching", "uploadedNotAttached", "future"]
            let sources = ["manual", "share", "backup", "future-source"]
            var index = 0
            func add(state: String, source: String) {
                index += 1
                let date = Date(timeIntervalSince1970: Double(100_000 - index))
                writer.insert(UploadJob(id: "j\(index)", sourceKind: source, sourceFilePath: "/staged/\(index)",
                                        fileName: "photo.jpg", mimeType: "image/jpeg", directoryID: nil,
                                        stateRaw: state, bytesSent: 4, totalBytes: 10, sessionTaskIdentifier: index,
                                        createdAt: date, sessionID: "session-\(index)", fileID: "file-\(index)",
                                        intentRaw: "attachDirectory"))
            }
            for i in 0..<2_000 { add(state: states[i % states.count], source: sources[i % sources.count]) }
            for state in active { for source in sources { add(state: state, source: source) } }
            try writer.save()

            let all = try writer.fetch(FetchDescriptor<UploadJob>(sortBy: [SortDescriptor(\.createdAt)]))
            let expected = all.map(UploadJobSnapshot.init).filter { $0.state.isActive }
            let actual = await store.activeJobs()
            let count = try await store.activeBackupCount()
            XCTAssertEqual(actual, expected, "including order and coordinator restoration metadata")
            XCTAssertEqual(actual.count, 44)
            XCTAssertEqual(count, expected.filter { $0.source == .backup }.count)
            XCTAssertEqual(count, 11)
            XCTAssertTrue(actual.contains { $0.state == .pending && $0.sourceKind == "future-source" && $0.source == .manual })
            let attach = try XCTUnwrap(actual.first { $0.state == .uploadedNotAttached && $0.source == .backup })
            XCTAssertFalse(attach.sessionID.isEmpty)
            XCTAssertFalse(attach.fileID.isEmpty)
            XCTAssertEqual(attach.intent, .attachDirectory)
            let retry = await store.retryableJobs(maxRetries: 0)
            XCTAssertTrue(retry.contains(where: { $0.id == attach.id }))

            // Simulate a later writer (App Group producer); the result is not cached.
            add(state: "future", source: "backup")
            try writer.save()
            let recounted = try await store.activeBackupCount()
            XCTAssertEqual(recounted, count + 1)
        }
    }
}
