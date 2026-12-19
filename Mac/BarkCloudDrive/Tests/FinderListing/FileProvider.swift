// Test doubles for daemon/SDK boundaries, NOT compiled into the extension.
import Foundation
public struct NSFileProviderItemIdentifier: Hashable, Sendable {
    public let rawValue: String
    public init(_ value: String) { rawValue = value }
    public static let rootContainer = Self("root")
}
public struct NSFileProviderError: Error {
    public enum Code { case pageExpired, providerNotFound, syncAnchorExpired }
    public let code: Code
    public init(_ value: Code) { code = value }
}
public struct NSFileProviderPage { public init(_ data: Data) {} }
public struct NSFileProviderSyncAnchor {
    public let rawValue: Data
    public init(_ data: Data) { rawValue = data }
}
public protocol NSFileProviderItem: AnyObject {}
public protocol NSFileProviderEnumerator: AnyObject {
    func enumerateItems(for observer: NSFileProviderEnumerationObserver, startingAt page: NSFileProviderPage)
}
public protocol NSFileProviderEnumerationObserver: AnyObject {
    func didEnumerate(_ items: [NSFileProviderItem])
    func finishEnumerating(upTo page: NSFileProviderPage?)
    func finishEnumeratingWithError(_ error: Error)
}
public protocol NSFileProviderChangeObserver: AnyObject {
    func finishEnumeratingChanges(upTo syncAnchor: NSFileProviderSyncAnchor, moreComing: Bool)
    func finishEnumeratingWithError(_ error: Error)
}
public struct NSFileProviderItemVersion {
    public let contentVersion: Data
    public let metadataVersion: Data
    public init(contentVersion: Data, metadataVersion: Data) {
        self.contentVersion = contentVersion; self.metadataVersion = metadataVersion
    }
}
public struct NSFileProviderItemCapabilities: OptionSet {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }
    public static let allowsContentEnumerating = Self(rawValue: 1), allowsAddingSubItems = Self(rawValue: 2),
        allowsRenaming = Self(rawValue: 4), allowsDeleting = Self(rawValue: 8), allowsReparenting = Self(rawValue: 16),
        allowsReading = Self(rawValue: 32), allowsWriting = Self(rawValue: 64)
}
