import Foundation

/// The notes folder as the Rust sync engine sees it. Each write takes the
/// folder lock, so a sync never writes a note at the same moment as the app.
final class FileFolder: NoteFolder, @unchecked Sendable {
    let dir: URL
    private let fm = FileManager.default

    init(_ dir: URL) { self.dir = dir }

    private func info(_ url: URL) -> LocalFile? {
        guard let a = try? fm.attributesOfItem(atPath: url.path), (a[.type] as? FileAttributeType) == .typeRegular else { return nil }
        let size = (a[.size] as? NSNumber)?.uint64Value ?? 0
        let mod = (a[.modificationDate] as? Date) ?? Date()
        return LocalFile(name: url.lastPathComponent, size: size, mtime: Int64(mod.timeIntervalSince1970 * 1000))
    }

    private func fail(_ e: Error) -> SyncException { .Failed(msg: e.localizedDescription) }

    func list() throws -> [LocalFile] {
        do {
            return try fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)
                .filter { $0.pathExtension == "md" && !$0.lastPathComponent.hasPrefix(".") }
                .compactMap(info)
        } catch { throw fail(error) }
    }

    func read(name: String) throws -> Data {
        do { return try Data(contentsOf: dir.appendingPathComponent(name)) } catch { throw fail(error) }
    }

    func write(name: String, data: Data) throws -> LocalFile {
        folderLock.lock()
        defer { folderLock.unlock() }
        let url = dir.appendingPathComponent(name)
        do { try data.write(to: url, options: .atomic) } catch { throw fail(error) }
        guard let f = info(url) else { throw SyncException.Failed(msg: "Could not write \(name)") }
        return f
    }

    /// A note deleted on another device goes to `.trash`, as deleting it here does.
    func trash(name: String) throws {
        folderLock.lock()
        defer { folderLock.unlock() }
        let trash = dir.appendingPathComponent(".trash", isDirectory: true)
        let url = dir.appendingPathComponent(name)
        guard fm.fileExists(atPath: url.path) else { return }
        do {
            try fm.createDirectory(at: trash, withIntermediateDirectories: true)
            let existing = Set((try? fm.contentsOfDirectory(atPath: trash.path)) ?? [])
            try fm.moveItem(at: url, to: trash.appendingPathComponent(NoteFormat.uniqueName(existing, NoteFormat.stem(name))))
        } catch { throw fail(error) }
    }

    func stat(name: String) -> LocalFile? { info(dir.appendingPathComponent(name)) }
}
