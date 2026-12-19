import Foundation
// Only network inputs and App Group lookup are substituted.
public enum BarkCloudAppGroup { public static var containerURL: URL? { nil } }
public struct CloudDirectory: Sendable {
    public let id, name: String
    public let updatedAt: Date?
    public init(_ id: String, _ name: String, _ updatedAt: Date? = nil) {
        self.id = id; self.name = name; self.updatedAt = updatedAt
    }
}
public struct MediaAsset: Sendable {
    public let fileSize: Int64, uploadedAt: Date?, createdAt: Date
    public let preview: Bool
    public func previewURL(preferredWidth: Int) -> URL? {
        preview ? URL(string: "https://example.invalid/p/\(preferredWidth)") : nil
    }
}
public struct CloudFileEntry: Sendable {
    public let id, fileID, name: String
    public let asset: MediaAsset
    public init(_ id: String, _ name: String, uploaded: Bool = false, preview: Bool = false) {
        self.id = id; fileID = "blob-" + id; self.name = name
        asset = MediaAsset(fileSize: 42, uploadedAt: uploaded ? Date(timeIntervalSinceReferenceDate: 8) : nil,
                           createdAt: Date(timeIntervalSinceReferenceDate: 7), preview: preview)
    }
}
public struct CloudListing: Sendable {
    public let subdirs: [CloudDirectory], files: [CloudFileEntry]
    public init(_ dirs: [CloudDirectory], _ files: [CloudFileEntry]) { subdirs = dirs; self.files = files }
}
