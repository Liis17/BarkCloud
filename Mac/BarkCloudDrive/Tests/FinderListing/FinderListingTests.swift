import Foundation
import FileProvider
import BarkCloudKit

// Deterministic network boundary. A held request is released only after the test's
// rename/delete/reset has completed, rather than relying on sleeps.
actor Source {
    let result: CloudListing
    let requestedDir: String
    var shouldWait: Bool
    var resumed: CheckedContinuation<Void, Never>?
    var entered: CheckedContinuation<Void, Never>?
    init(_ result: CloudListing, paused: Bool = false, requestedDir: String = "parent") {
        self.result = result; shouldWait = paused; self.requestedDir = requestedDir
    }
    func listDirectory(_ id: String) async throws -> CloudListing {
        precondition(id == requestedDir)
        if shouldWait {
            await withCheckedContinuation { c in resumed = c; entered?.resume(); entered = nil }
        }
        return result
    }
    func waitForRequest() async {
        if resumed == nil { await withCheckedContinuation { entered = $0 } }
    }
    func release() { shouldWait = false; resumed?.resume(); resumed = nil }
}

struct Services { let cloud: Source }
final class BarkCloudFileProvider {
    let cache: BarkCloudItemCache
    let cloud: Source
    init(_ cache: BarkCloudItemCache, _ source: Source) { self.cache = cache; cloud = source }
    @MainActor func loadServices() throws -> Services { Services(cloud: cloud) }
}

final class Writer: @unchecked Sendable {
    var calls = 0, bytes = 0
    var fails = false
    // Only touched by the cache actor; read after its operation completes.
    func write(_ data: Data, _ url: URL) throws {
        calls += 1; bytes += data.count
        if fails { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: .atomic)
    }
}

struct Output {
    var items: [BarkCloudFileProviderItem] = []
    var events: [String] = []
    var error: NSFileProviderError.Code?
}
final class Observer: NSObject, NSFileProviderEnumerationObserver {
    let suggestedPageSize = 200
    var output = Output()
    let did: () -> Void
    let done: (Output) -> Void
    init(_ did: @escaping () -> Void, _ done: @escaping (Output) -> Void) { self.did = did; self.done = done }
    func didEnumerate(_ items: [NSFileProviderItem]) {
        did(); output.events.append("did"); output.items = items.map { $0 as! BarkCloudFileProviderItem }
    }
    func finishEnumerating(upTo page: NSFileProviderPage?) {
        precondition(page == nil); output.events.append("finish"); done(output)
    }
    func finishEnumeratingWithError(_ error: Error) {
        output.error = (error as? NSFileProviderError)?.code; output.events.append("error"); done(output)
    }
}

@main enum FinderListingTests {
    static let parent = NSFileProviderItemIdentifier("d:parent")
    static func enumerate(_ provider: BarkCloudFileProvider, dir: String = "parent", legacy: Bool = false,
                          did: @escaping () -> Void = {}) async -> Output {
        let e: NSFileProviderEnumerator
        let id = NSFileProviderItemIdentifier("d:" + dir)
        #if FINDER_BENCH
        if legacy { e = BeforeEnumerator(containerIdentifier: id, dirID: dir, provider: provider) }
        else { e = BarkCloudEnumerator(containerIdentifier: id, dirID: dir, provider: provider) }
        #else
        e = BarkCloudEnumerator(containerIdentifier: id, dirID: dir, provider: provider)
        #endif
        return await withCheckedContinuation { c in
            e.enumerateItems(for: Observer(did, { c.resume(returning: $0) }), startingAt: NSFileProviderPage(Data()))
        }
    }
    static func cache(_ url: URL, _ w: Writer) -> BarkCloudItemCache {
        BarkCloudItemCache(storeURL: url, writeSnapshot: { try w.write($0, $1) })
    }
    static func seed(_ n: Int, _ url: URL) throws {
        var files: [String: Any] = [:]
        for i in 0..<n { // schema written before localName/previewURL existed
            files["f:seed-\(i)"] = ["entryID": "seed-\(i)", "fileID": "old-\(i)",
                "parentDirID": "other", "parentIdentifierRaw": "d:other", "name": "legacy-\(i)",
                "size": 41, "modified": 3] as [String: Any]
        }
        let data = try JSONSerialization.data(withJSONObject: ["dirs": [:], "files": files, "anchor": 37])
        try data.write(to: url)
    }
    static func check(_ ok: Bool, _ reason: String) { precondition(ok, reason) }

    static func correctness(_ url: URL) async throws {
        try seed(1, url)
        let w = Writer(), c = cache(url, w), old = try Data(contentsOf: url)
        let anchor = await c.currentAnchorData()
        let empty = await enumerate(.init(c, Source(.init([], []))))
        check(empty.events == ["did", "finish"] && empty.items.isEmpty && w.calls == 0, "empty listing")
        check(try Data(contentsOf: url) == old, "empty listing touched disk")
        let fixture = CloudListing([.init("dir", "é.txt"), .init("slash", "a/b", Date(timeIntervalSinceReferenceDate: 4))],
                                   [.init("one", "E\u{301}.txt", uploaded: true, preview: true),
                                    .init("two", "é.txt"), .init("blank", "\n")])
        let r = await enumerate(.init(c, Source(fixture)), did: {
            check(w.calls == 1 && (try? Data(contentsOf: url)) != old, "published before persist")
        })
        let ids = ["d:dir", "d:slash", "f:one", "f:two", "f:blank"]
        check(r.events == ["did", "finish"] && r.items.map { $0.itemIdentifier.rawValue } == ids, "order/keys")
        check(r.items.map(\.filename) == ["é.txt", "a:b", "E\u{301} (2).txt", "é (3).txt", "Без имени"], "allocator")
        let cold = BarkCloudItemCache(storeURL: url)
        check(await cold.currentAnchorData() == anchor, "read changed Finder anchor")
        check(await cold.file(for: .init("f:seed-0"))?.displayName == "legacy-0", "other container/legacy lost")
        for item in r.items {
            if let d = await cold.directory(for: item.itemIdentifier) {
                check(d.displayName == item.filename && d.modified == item.contentModificationDate &&
                      d.parentIdentifier == parent, "dir metadata did not survive restart")
            } else if let f = await cold.file(for: item.itemIdentifier) {
                check(f.displayName == item.filename && f.parentIdentifier == parent && f.parentDirID == "parent"
                      && f.modified == item.contentModificationDate && f.size == item.documentSize?.int64Value
                      && Data(f.fileID.utf8) == item.itemVersion.contentVersion, "file metadata not persisted")
            } else { preconditionFailure("cold item missing") }
        }
        let first = await cold.file(for: .init("f:one")), second = await cold.file(for: .init("f:two"))
        check(first?.previewURL == "https://example.invalid/p/512" && second?.previewURL == nil
              && first?.modified.timeIntervalSinceReferenceDate == 8 && second?.modified.timeIntervalSinceReferenceDate == 7,
              "preview or fallback timestamps changed")
        check(await cold.file(for: .init("f:blob-one")) == nil, "indexed by blob ID")
        let disk = try Data(contentsOf: url); w.fails = true
        let failed = await enumerate(.init(c, Source(.init([], [.init("fresh", "late")]))))
        check(failed.events == ["did", "finish"] && w.calls == 2, "write failure changed callbacks")
        check(await c.file(for: .init("f:fresh")) != nil, "failed persist reverted memory")
        check(try Data(contentsOf: url) == disk, "failed write destroyed previous snapshot")
        try Data("bad".utf8).write(to: url)
        let corrupt = BarkCloudItemCache(storeURL: url)
        check(await corrupt.file(for: .init("f:seed-0")) == nil, "corrupt snapshot didn't fall back")
        _ = await enumerate(.init(corrupt, Source(fixture)))
        check(await BarkCloudItemCache(storeURL: url).file(for: .init("f:one")) != nil, "cold recovery")
        // Two overlapping reads of different parents both survive. The older
        // response adds only its own keys; it must not restore an old cache copy.
        let slow = Source(fixture, paused: true), pendingRead = Task {
            await enumerate(BarkCloudFileProvider(corrupt, slow))
        }
        await slow.waitForRequest()
        let other = Source(.init([], [.init("other", "separate")]), requestedDir: "other")
        _ = await enumerate(.init(corrupt, other), dir: "other")
        await slow.release()
        check(await pendingRead.value.events == ["did", "finish"], "unrelated listing rejected")
        check(await BarkCloudItemCache(storeURL: url).file(for: .init("f:other"))?.parentDirID == "other",
              "concurrent listing overwritten")
        for mode in ["rename", "delete", "reset", "invalidate"] {
            let ww = Writer(), cc = cache(url, ww), stale = Source(fixture, paused: true)
            // Starting and ending at Finder anchor 1 must not allow a delayed pre-reset response.
            if mode == "reset" { await cc.reset() }
            let provider = BarkCloudFileProvider(cc, stale)
            let pending = Task { await enumerate(provider) }
            await stale.waitForRequest()
            let was = await cc.currentAnchorData()
            switch mode {
            case "rename":
                await cc.putFile(entryID: "one", fileID: "blob-one", parentDirID: "parent",
                                 parent: parent, name: "new", localName: "new", size: 42,
                                 modified: Date(), previewURL: nil)
            case "delete": await cc.forget(.init("f:one"))
            case "reset": await cc.reset()
            default: cc.invalidateListings(); try FileManager.default.removeItem(at: url)
            }
            let count = ww.calls
            await stale.release()
            let rejected = await pending.value
            check(rejected.events == ["error"] && rejected.error == (mode == "invalidate" ? .providerNotFound : .pageExpired)
                  && count == ww.calls, "stale page leaked to observer or disk: \(mode)")
            let info = await cc.file(for: .init("f:one"))
            if mode == "reset" { check(await cc.currentAnchorData() == was, "reset fixture: unequal anchors") }
            if mode == "rename" { check(info?.name == "new", "rename lost") }
            if mode == "delete" || mode == "reset" { check(info == nil, "deleted item resurrected") }
            if mode == "invalidate" { check(!FileManager.default.fileExists(atPath: url.path), "unlinked cache recreated") }
            if mode == "rename" || mode == "delete" {
                check(await cc.currentAnchorData() == was, "put/forget unexpectedly bumped anchor")
                await cc.bumpAnchorAndPersist()
                check(await cc.currentAnchorData() != was, "successful mutation didn't bump anchor")
            }
            if mode != "invalidate" { _ = await enumerate(.init(cc, Source(fixture))) }
        }
        print("PASS: real enumerator/cache/item projection; ordering, cold reload, failure, delayed network vs mutations/invalidation")
    }
    // Both sides use the same clock, request and observer. The "before"
    // implementation is compiled verbatim from the git base by run.sh.
    static func bench(_ root: URL, _ repeats: Int, _ sizes: [Int]) async throws {
        precondition(repeats > 0)
        let seedURL = root.appendingPathComponent("seed.json"); try seed(10_000, seedURL)
        for n in sizes {
            let l = CloudListing([], (0..<n).map { CloudFileEntry("e\($0)", "x\($0).jpg") })
            var values: [[Double]] = [[], []], counts = [0, 0], bytes = [0, 0]
            for r in 0..<repeats {
                for i in (r % 2 == 0 ? [0, 1] : [1, 0]) {
                    let u = root.appendingPathComponent("active.json")
                    try Data(contentsOf: seedURL).write(to: u)
                    let w = Writer(), c = cache(u, w), p = BarkCloudFileProvider(c, Source(l))
                    let t = DispatchTime.now().uptimeNanoseconds
                    let items = await enumerate(p, legacy: i == 0).items
                    let ms = Double(DispatchTime.now().uptimeNanoseconds - t) / 1e6
                    check(items.count == n && w.calls == (i == 0 ? n : min(n,1)), "bench count")
                    values[i].append(ms); counts[i] = w.calls; bytes[i] = w.bytes
                }
            }
            for i in 0..<2 {
                print("n=\(n) \(i == 0 ? "before" : "after") writes=\(counts[i]) bytes=\(bytes[i]) ms=\(values[i]) median=\(values[i].sorted()[repeats / 2])")
            }
        }
    }
    static func main() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("finder-batch-\(UUID())")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        try await correctness(dir.appendingPathComponent("items-cache.json"))
        if let i = CommandLine.arguments.firstIndex(of: "--bench") {
            let args = Array(CommandLine.arguments.dropFirst(i + 1))
            try await bench(dir, Int(args.first ?? "") ?? 3, args.count > 1 ? args.dropFirst().compactMap { Int($0) } : [0,1,100,1000])
        }
    }
}
