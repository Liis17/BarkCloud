import Foundation
import Darwin
import SwiftData
import UniformTypeIdentifiers

enum FileCacheError: Error {
    case downloadFailed
    case inconsistentMetadata
}

/// The app's single owner of CachedFileEntry writes. Unlike the upload queue,
/// this store is not shared with the Share Extension.
actor FileCacheService {
    struct Transport: Sendable {
        var download: @Sendable (URL) async throws -> (URL, URLResponse)
        var data: @Sendable (URL) async throws -> (Data, URLResponse)
    }

    private let modelContainer: ModelContainer
    private let settings: FileCacheSettings
    private let transport: Transport
    private let rootURL: URL
    private let previewRoot: URL
    private static let batchSize = 64

    /// Sum of committed metadata, not a directory-size estimate. nil means
    /// "unknown": bootstrap once per actor (or again after a storage error).
    private var knownBytes: Int64?
    private var generation: UInt64 = 0

    #if DEBUG
    private(set) var accountingScans = 0
    private(set) var lruFetches = 0
    #endif

    init(modelContainer: ModelContainer, settings: FileCacheSettings, http: URLSession) {
        self.init(
            modelContainer: modelContainer, settings: settings,
            transport: Transport(download: { try await http.download(from: $0) },
                                 data: { try await http.data(from: $0) }),
            rootURL: URL.cachesDirectory.appendingPathComponent("BarkCloudFiles", isDirectory: true),
            previewRoot: FileManager.default.temporaryDirectory
                .appendingPathComponent("BarkCloudFilePreviews", isDirectory: true)
        )
    }

    init(modelContainer: ModelContainer, settings: FileCacheSettings, transport: Transport,
         rootURL: URL, previewRoot: URL) {
        self.modelContainer = modelContainer
        self.settings = settings
        self.transport = transport
        self.rootURL = rootURL
        self.previewRoot = previewRoot
    }

    func loadFile(
        fileId: String,
        variant: CacheVariant,
        urlResolver: () async throws -> URL
    ) async throws -> URL {
        let key = CachedFileEntry.key(fileId: fileId, variant: variant)
        let request = generation
        if let hit: URL = try cached(key, read: { FileManager.default.fileExists(atPath: $0.path) ? $0 : nil }) {
            return hit
        }

        let remote = try await urlResolver()
        guard request == generation else { throw CancellationError() }
        let (temp, response) = try await transport.download(remote)
        defer { try? FileManager.default.removeItem(at: temp) }
        guard request == generation else { throw CancellationError() }
        guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode) else {
            throw FileCacheError.downloadFailed
        }
        guard let size = try temp.resourceValues(forKeys: [.fileSizeKey]).fileSize else {
            throw FileCacheError.inconsistentMetadata
        }
        let dest = try store(fileId: fileId, variant: variant, remote: remote, response: response, size: Int64(size)) { url in
            try installDownload(temp, at: url)
        }
        // A file bigger than the configured limit is still viewable. Only if
        // this key actually gets evicted, give QuickLook a separate tmp URL.
        do { return try trimToLimit(retaining: key) ?? dest }
        catch {
            // Cache maintenance must not break a readable preview, nor return a
            // path whose payload was already evicted in an earlier batch.
            guard FileManager.default.fileExists(atPath: dest.path) else { throw error }
            return dest
        }
    }

    func loadData(fileId: String, variant: CacheVariant, sourceURL: URL) async throws -> Data {
        let key = CachedFileEntry.key(fileId: fileId, variant: variant)
        let request = generation
        if let data: Data = try cached(key, read: { try? Data(contentsOf: $0) }) { return data }
        let (data, response) = try await transport.data(sourceURL)
        guard request == generation else { throw CancellationError() }
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
            throw FileCacheError.downloadFailed
        }
        _ = try store(fileId: fileId, variant: variant, remote: sourceURL, response: response, size: Int64(data.count)) {
            try data.write(to: $0, options: .atomic)
        }
        enforceSizeLimit() // Valid image bytes are usable even if maintenance failed.
        return data
    }

    func totalSize() throws -> Int64 {
        if let knownBytes { return knownBytes }
        var descriptor = FetchDescriptor<CachedFileEntry>()
        descriptor.propertiesToFetch = [\.sizeBytes]
        var sum: Int64 = 0
        try ModelContext(modelContainer).enumerate(descriptor, batchSize: Self.batchSize) { sum += $0.sizeBytes }
        knownBytes = sum
        #if DEBUG
        accountingScans += 1
        #endif
        return sum
    }

    func entryCount() -> Int {
        (try? ModelContext(modelContainer).fetchCount(FetchDescriptor<CachedFileEntry>())) ?? 0
    }

    func evictStale(olderThan age: TimeInterval = 7 * 24 * 3600) {
        do { try purgeStale(olderThan: age) } catch { knownBytes = nil }
    }

    func enforceSizeLimit() {
        do { _ = try trimToLimit() } catch { knownBytes = nil }
    }

    func clearAll() {
        generation &+= 1 // Fence in-flight network requests even when a delete fails.
        knownBytes = nil
        let context = ModelContext(modelContainer)
        var cleared = false
        do {
            try context.delete(model: CachedFileEntry.self)
            try context.save()
            cleared = true
        } catch { /* still erase private payloads at logout */ }
        for dir in [rootURL, previewRoot] {
            do { try removeIfPresent(dir) } catch { cleared = false }
        }
        // The next write creates its directory. Failed cleanup is never cached as zero.
        if cleared { knownBytes = 0 }
    }

    func runStartupSweepIfNeeded() {
        let interval: TimeInterval = 24 * 3600
        if let last = settings.lastSweepAt, Date.now.timeIntervalSince(last) < interval { return }
        do {
            if let age = settings.staleMaxAge { try purgeStale(olderThan: age) }
            _ = try trimToLimit()
            settings.lastSweepAt = .now
        } catch { knownBytes = nil }
    }

    // MARK: - Store operations (no await while touching metadata or payloads)

    private func entry(_ key: String, in context: ModelContext) throws -> CachedFileEntry? {
        var descriptor = FetchDescriptor<CachedFileEntry>(predicate: #Predicate { $0.key == key })
        descriptor.fetchLimit = 1
        do { return try context.fetch(descriptor).first }
        catch { knownBytes = nil; throw error }
    }

    private func save(_ context: ModelContext, delta: Int64) throws {
        do {
            try context.save()
            if let bytes = knownBytes { knownBytes = bytes + delta }
        } catch {
            knownBytes = nil
            throw error
        }
    }

    private func cached<T>(_ key: String, read: (URL) -> T?) throws -> T? {
        let context = ModelContext(modelContainer)
        guard let row = try entry(key, in: context) else { return nil }
        guard let value = read(rootURL.appendingPathComponent(row.relativePath)) else {
            try remove([row], in: context)
            return nil
        }
        row.lastAccessAt = .now
        try? save(context, delta: 0) // A failed timestamp update does not invalidate readable data.
        return value
    }

    private func store(fileId: String, variant: CacheVariant, remote: URL, response: URLResponse,
                       size: Int64, write: (URL) throws -> Void) throws -> URL {
        // Another request for this key may have completed during our await.
        // Re-fetch in a new context. Never remove the destination of our own replacement.
        let context = ModelContext(modelContainer)
        let key = CachedFileEntry.key(fileId: fileId, variant: variant)
        let old = try entry(key, in: context)
        let oldSize = old?.sizeBytes ?? 0
        let oldPath = old?.relativePath
        let ext = fileExtension(from: response, fallbackURL: remote)
        let name = ext.isEmpty ? variant.storageKey : "\(variant.storageKey).\(ext)"
        let path = "\(fileId)/\(name)"
        let dest = rootURL.appendingPathComponent(path)
        try FileManager.default.createDirectory(at: dest.deletingLastPathComponent(), withIntermediateDirectories: true)
        try write(dest)
        if let old {
            old.sourceURL = remote.absoluteString
            old.relativePath = path
            old.sizeBytes = size
            old.lastAccessAt = .now
        } else {
            context.insert(CachedFileEntry(key: key, fileId: fileId, variant: variant.storageKey,
                                           sourceURL: remote.absoluteString, relativePath: path,
                                           sizeBytes: size, lastAccessAt: .now, createdAt: .now))
        }
        do { try save(context, delta: size - oldSize) }
        catch {
            // Do not serve new bytes with metadata that failed to commit.
            try? removeIfPresent(dest)
            throw error
        }
        if let oldPath, oldPath != path { try removeIfPresent(rootURL.appendingPathComponent(oldPath)) }
        return dest
    }

    private func removeIfPresent(_ url: URL) throws {
        do { try FileManager.default.removeItem(at: url) }
        catch let error as CocoaError where error.code == .fileNoSuchFile { }
    }

    private func remove(_ rows: [CachedFileEntry], in context: ModelContext) throws {
        var bytes: Int64 = 0
        for row in rows {
            try removeIfPresent(rootURL.appendingPathComponent(row.relativePath))
            bytes += row.sizeBytes
            context.delete(row)
        }
        try save(context, delta: -bytes)
    }

    private func purgeStale(olderThan age: TimeInterval) throws {
        let threshold = Date.now.addingTimeInterval(-age)
        var descriptor = FetchDescriptor<CachedFileEntry>(predicate: #Predicate { $0.lastAccessAt < threshold })
        descriptor.fetchLimit = Self.batchSize
        while true {
            let context = ModelContext(modelContainer)
            let rows = try context.fetch(descriptor)
            if rows.isEmpty { return }
            try remove(rows, in: context)
            if rows.count < Self.batchSize { return }
        }
    }

    /// No LRU query at all below the limit. Above it, fetch the oldest bounded
    /// page, commit its victims, then restart at offset zero if still required.
    private func trimToLimit(retaining key: String? = nil) throws -> URL? {
        let limit = max(0, settings.maxCacheBytes)
        var total = try totalSize()
        guard total > limit else { return nil }
        var descriptor = FetchDescriptor<CachedFileEntry>(sortBy: [SortDescriptor(\.lastAccessAt), SortDescriptor(\.key)])
        descriptor.fetchLimit = Self.batchSize
        var preview: URL?
        do {
            while total > limit {
                let context = ModelContext(modelContainer)
                let rows = try context.fetch(descriptor)
                #if DEBUG
                lruFetches += 1
                #endif
                guard !rows.isEmpty else { throw FileCacheError.inconsistentMetadata }
                var victims: [CachedFileEntry] = []
                for row in rows {
                    if total <= limit { break }
                    if row.key == key {
                        preview = try temporaryPreview(of: rootURL.appendingPathComponent(row.relativePath))
                    }
                    total -= row.sizeBytes
                    victims.append(row)
                }
                try remove(victims, in: context)
            }
            return preview
        } catch {
            knownBytes = nil
            if let preview { try? removeIfPresent(preview) }
            throw error
        }
    }

    /// Atomic on the cache volume: two completions for the same stable name
    /// must never unlink one another's just-installed file. Do not copy large
    /// downloads in the usual case; stage a copy only across filesystems.
    private func installDownload(_ source: URL, at dest: URL) throws {
        if rename(source.path, dest.path) == 0 { return }
        let code = errno
        guard code == EXDEV else { throw POSIXError(POSIXErrorCode(rawValue: code) ?? .EIO) }
        let stage = dest.deletingLastPathComponent().appendingPathComponent(".incoming-" + UUID().uuidString)
        defer { try? removeIfPresent(stage) }
        try FileManager.default.copyItem(at: source, to: stage)
        guard rename(stage.path, dest.path) == 0 else {
            throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
        }
    }

    private func temporaryPreview(of source: URL) throws -> URL {
        let dir = previewRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let target = dir.appendingPathComponent(source.lastPathComponent)
        do { try FileManager.default.linkItem(at: source, to: target) }
        catch {
            do { try FileManager.default.copyItem(at: source, to: target) }
            catch { try? removeIfPresent(dir); throw error }
        }
        return target
    }

    private func fileExtension(from response: URLResponse, fallbackURL: URL) -> String {
        if let name = response.suggestedFilename {
            let ext = (name as NSString).pathExtension
            if !ext.isEmpty { return ext }
        }
        if let mime = response.mimeType, let ext = UTType(mimeType: mime)?.preferredFilenameExtension {
            return ext
        }
        return fallbackURL.pathExtension
    }
}
