import Foundation
import SwiftData
import XCTest
@testable import BarkCloud

private actor CacheGate {
    private var open = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    func wait() async {
        if !open { await withCheckedContinuation { waiters.append($0) } }
    }
    func signal() {
        open = true
        for waiter in waiters { waiter.resume() }
        waiters.removeAll()
    }
}

private func response(_ url: URL) -> HTTPURLResponse {
    HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: [:])!
}

private struct CacheFixture {
    let dir: URL
    let container: ModelContainer
    let settings: FileCacheSettings
    var payloads: URL { dir.appendingPathComponent("payloads", isDirectory: true) }
    var previews: URL { dir.appendingPathComponent("previews", isDirectory: true) }

    init(disk: Bool = false) throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let config = disk ? ModelConfiguration(url: dir.appendingPathComponent("cache.sqlite"), cloudKitDatabase: .none)
                          : ModelConfiguration(isStoredInMemoryOnly: true)
        container = try ModelContainer(for: CachedFileEntry.self, configurations: config)
        settings = FileCacheSettings(defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    func cache(transport: FileCacheService.Transport, container alternate: ModelContainer? = nil) -> FileCacheService {
        FileCacheService(modelContainer: alternate ?? container, settings: settings, transport: transport,
                         rootURL: payloads, previewRoot: previews)
    }

    func rows() throws -> [CachedFileEntry] {
        try ModelContext(container).fetch(FetchDescriptor<CachedFileEntry>())
    }

    func seed(_ qty: Int) throws {
        let context = ModelContext(container)
        for i in 0..<qty {
            let date = Date(timeIntervalSince1970: Double(i + 1))
            let path = "\(i)/original.bin"
            context.insert(CachedFileEntry(key: "\(i)::original", fileId: String(i), variant: "original",
                                           sourceURL: nil, relativePath: path, sizeBytes: 1,
                                           lastAccessAt: date, createdAt: date))
        }
        try context.save()
    }

    func remove() { try? FileManager.default.removeItem(at: dir) }
}

final class FileCacheAccountingTests: XCTestCase {
    private let online = FileCacheService.Transport(
        download: { _ in throw URLError(.unsupportedURL) },
        data: { url in (Data([1, 2, 3]), response(url)) }
    )
    private let remote = URL(string: "https://cache-test.invalid/item.bin")!

    func testColdStartWithSkippedSweepThenWarmInsertsAndBoundedLRU() async throws {
        let f = try CacheFixture(disk: true)
        defer { f.remove() }
        try f.seed(160)
        f.settings.lastSweepAt = .now
        f.settings.maxCacheBytes = 300
        let cache = f.cache(transport: online)
        await cache.runStartupSweepIfNeeded()
        for i in 0..<20 {
            _ = try await cache.loadData(fileId: "new\(i)", variant: .avatar, sourceURL: remote)
        }
        let warmTotal = try await cache.totalSize()
        XCTAssertEqual(warmTotal, 220)
        #if DEBUG
        let scans = await cache.accountingScans, initialLRU = await cache.lruFetches
        XCTAssertEqual(scans, 1)
        XCTAssertEqual(initialLRU, 0, "no LRU fetch or repeated bootstrap under limit")
        #endif

        f.settings.maxCacheBytes = 63
        await cache.enforceSizeLimit()
        let limited = try await cache.totalSize()
        XCTAssertEqual(limited, 63)
        let rows = try f.rows()
        XCTAssertEqual(rows.reduce(Int64(0)) { $0 + $1.sizeBytes }, limited)
        XCTAssertEqual(Set(rows.filter { $0.variant == "original" }.map(\.fileId)), ["157", "158", "159"])
        #if DEBUG
        let pages = await cache.lruFetches
        XCTAssertEqual(pages, 3, "157 oldest victims in 64-entry pages")
        #endif

        let reopened = try ModelContainer(for: CachedFileEntry.self,
            configurations: ModelConfiguration(url: f.dir.appendingPathComponent("cache.sqlite"), cloudKitDatabase: .none))
        let restarted = f.cache(transport: online, container: reopened)
        let afterRestart = try await restarted.totalSize()
        XCTAssertEqual(afterRestart, limited)
        await restarted.evictStale(olderThan: 3600)
        let afterTTL = try await restarted.totalSize()
        XCTAssertEqual(afterTTL, 60)
    }

    func testSameKeyConcurrentMissesAdjustByDeltaAndKeepCurrentPayload() async throws {
        // First request finishes last. Both same-path and changed-extension
        // replacement must leave exactly one usable file and one metadata row.
        for ext in ["bin", "png"] {
            let f = try CacheFixture()
            defer { f.remove() }
            let started = CacheGate(), release = CacheGate()
            let transport = FileCacheService.Transport(download: online.download, data: { url in
                if url.lastPathComponent.hasPrefix("late") {
                    await started.signal(); await release.wait()
                    return (Data([8, 9]), response(url))
                }
                return (Data([1, 2, 3, 4]), response(url))
            })
            let cache = f.cache(transport: transport)
            let late = URL(string: "https://cache-test.invalid/late.\(ext)")!
            let early = URL(string: "https://cache-test.invalid/early.bin")!
            let first = Task { try await cache.loadData(fileId: "id", variant: .avatar, sourceURL: late) }
            await started.wait()
            _ = try await cache.loadData(fileId: "id", variant: .avatar, sourceURL: early)
            let mid = try await cache.totalSize()
            await release.signal()
            _ = try await first.value
            let final = try await cache.totalSize()
            XCTAssertEqual(mid, 4); XCTAssertEqual(final, 2)
            let rows = try f.rows()
            XCTAssertEqual(rows.count, 1)
            let row = try XCTUnwrap(rows.first)
            XCTAssertEqual(row.key, "id::avatar")
            XCTAssertEqual(row.sizeBytes, 2)
            XCTAssertEqual(row.sourceURL, late.absoluteString)
            let target = f.payloads.appendingPathComponent(row.relativePath)
            XCTAssertEqual(try Data(contentsOf: target), Data([8, 9]))
            XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: target.deletingLastPathComponent().path).count, 1)

            // The OS may reclaim a caches-directory payload without deleting its row.
            try FileManager.default.removeItem(at: target)
            _ = try await cache.loadData(fileId: "id", variant: .avatar, sourceURL: early)
            let repaired = try await cache.totalSize()
            XCTAssertEqual(repaired, 4)
            XCTAssertEqual(try f.rows().count, 1)
        }
    }

    func testTwoFileDownloadsToSameKeyDoNotDeleteTheWinningFile() async throws {
        let f = try CacheFixture()
        defer { f.remove() }
        let started = CacheGate(), release = CacheGate()
        let tempDir = f.dir
        let transport = FileCacheService.Transport(download: { url in
            let late = url.lastPathComponent == "late.bin"
            if late { await started.signal(); await release.wait() }
            let temp = tempDir.appendingPathComponent(UUID().uuidString)
            try Data(repeating: late ? 8 : 6, count: late ? 2 : 4).write(to: temp)
            return (temp, response(url))
        }, data: online.data)
        let cache = f.cache(transport: transport)
        let late = URL(string: "https://cache-test.invalid/late.bin")!
        let early = URL(string: "https://cache-test.invalid/early.bin")!
        let first = Task { try await cache.loadFile(fileId: "item", variant: .original) { late } }
        await started.wait()
        let earlyPath = try await cache.loadFile(fileId: "item", variant: .original) { early }
        await release.signal()
        let latePath = try await first.value
        XCTAssertEqual(latePath, earlyPath)
        XCTAssertEqual(try Data(contentsOf: latePath), Data([8, 8]))
        let size = try await cache.totalSize()
        XCTAssertEqual(size, 2)
        XCTAssertEqual(try f.rows().count, 1)
    }

    func testClearWhileDownloadAndDataSuspendedRejectsBothCompletions() async throws {
        let f = try CacheFixture()
        defer { f.remove() }
        let fileStarted = CacheGate(), dataStarted = CacheGate(), release = CacheGate()
        let temp = f.dir.appendingPathComponent("network-temp")
        let transport = FileCacheService.Transport(download: { url in
            await fileStarted.signal(); await release.wait()
            try Data([1]).write(to: temp)
            return (temp, response(url))
        }, data: { url in
            await dataStarted.signal(); await release.wait()
            return (Data([2]), response(url))
        })
        let cache = f.cache(transport: transport)
        let url = remote
        let file = Task { try await cache.loadFile(fileId: "old-file", variant: .original) { url } }
        let data = Task { try await cache.loadData(fileId: "old-data", variant: .avatar, sourceURL: url) }
        await fileStarted.wait(); await dataStarted.wait()
        await cache.clearAll()
        await release.signal()
        do { _ = try await file.value; XCTFail("old download resurrected") } catch is CancellationError {}
        do { _ = try await data.value; XCTFail("old image resurrected") } catch is CancellationError {}
        let size = try await cache.totalSize()
        XCTAssertEqual(size, 0)
        XCTAssertTrue(try f.rows().isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: temp.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: f.payloads.path))
    }

    func testOversizedDownloadReturnsUsablePreviewWithoutBreakingLRUOrSurvivingClear() async throws {
        let f = try CacheFixture()
        defer { f.remove() }
        try f.seed(1)
        f.settings.maxCacheBytes = 2
        let temp = f.dir.appendingPathComponent("network-temp")
        let bytes = Data([1, 2, 3])
        let transport = FileCacheService.Transport(download: { url in
            try bytes.write(to: temp)
            return (temp, response(url))
        }, data: online.data)
        let cache = f.cache(transport: transport)
        let url = remote
        let preview = try await cache.loadFile(fileId: "big", variant: .original) { url }
        XCTAssertTrue(preview.path.hasPrefix(f.previews.path + "/"))
        XCTAssertEqual(try Data(contentsOf: preview), bytes)
        let size = try await cache.totalSize()
        XCTAssertEqual(size, 0)
        XCTAssertTrue(try f.rows().isEmpty)
        await cache.clearAll()
        XCTAssertFalse(FileManager.default.fileExists(atPath: preview.path))
    }

    func testReadOnlyStoreFailureInvalidatesAccountingAndStillFencesPendingRequest() async throws {
        let f = try CacheFixture(disk: true)
        defer { f.remove() }
        try f.seed(1)
        let readonly = try ModelContainer(for: CachedFileEntry.self, configurations:
            ModelConfiguration(url: f.dir.appendingPathComponent("cache.sqlite"), allowsSave: false,
                               cloudKitDatabase: .none))
        let start = CacheGate(), release = CacheGate()
        let transport = FileCacheService.Transport(download: online.download, data: { url in
            if url.lastPathComponent == "wait" { await start.signal(); await release.wait() }
            return (Data([1, 2]), response(url))
        })
        let cache = f.cache(transport: transport, container: readonly)
        let before = try await cache.totalSize()
        XCTAssertEqual(before, 1)
        do {
            _ = try await cache.loadData(fileId: "not-saved", variant: .avatar, sourceURL: remote)
            XCTFail("read-only metadata save should have failed")
        } catch {}
        let afterSaveError = try await cache.totalSize()
        XCTAssertEqual(afterSaveError, before)
        #if DEBUG
        let scans = await cache.accountingScans
        XCTAssertEqual(scans, 2, "a save error must invalidate the warm ledger")
        #endif

        let waitURL = URL(string: "https://cache-test.invalid/wait")!
        let waiting = Task { try await cache.loadData(fileId: "old-user", variant: .original, sourceURL: waitURL) }
        await start.wait()
        await cache.clearAll() // Metadata cannot be wiped, but fencing must still occur.
        await release.signal()
        do { _ = try await waiting.value; XCTFail("request crossed failed clear") }
        catch is CancellationError {}
        let afterClear = try await cache.totalSize()
        XCTAssertEqual(afterClear, before, "failed metadata removal is not an authoritative zero")
    }

    func testFailedWriteDoesNotAdvanceLedger() async throws {
        let f = try CacheFixture()
        defer { f.remove() }
        try f.seed(1)
        try Data([0]).write(to: f.payloads) // File where a directory would be needed.
        let cache = f.cache(transport: online)
        let before = try await cache.totalSize()
        XCTAssertEqual(before, 1)
        do {
            _ = try await cache.loadData(fileId: "bad", variant: .avatar, sourceURL: remote)
            XCTFail("payload could not have been written")
        } catch {}
        let after = try await cache.totalSize()
        XCTAssertEqual(after, before)
        XCTAssertEqual(try f.rows().count, 1)
    }
}
