import Foundation

struct Note: Identifiable, Equatable {
    /// The file name, e.g. `Groceries.md` (the same id the other apps use).
    let id: String
    let title: String
    let body: String
    let color: String
    let updated: String
    let modified: Date
    let pinned: Bool
}

/// One lock for the notes folder: the app's edits and a sync never write at the same time.
let folderLock = NSRecursiveLock()

/// Sticky notes as Markdown files in the app's Documents folder
/// (`Documents/Sticky`, visible in the Files app). Deleted notes go to
/// `Sticky/.trash`, as in the other apps.
@MainActor
final class NoteStore: ObservableObject {
    @Published private(set) var notes: [Note] = []
    @Published private(set) var trash: [Note] = []

    let dir: URL
    private var trashDir: URL { dir.appendingPathComponent(".trash", isDirectory: true) }
    private let fm = FileManager.default
    private let defaults: UserDefaults

    /// Called after the app changed a note (sync schedules itself here).
    var onLocalChange: (() -> Void)?

    init(dir: URL? = nil, defaults: UserDefaults = .standard) {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        self.dir = dir ?? docs.appendingPathComponent("Sticky", isDirectory: true)
        self.defaults = defaults
        try? fm.createDirectory(at: self.dir, withIntermediateDirectories: true)
        reload()
    }

    // MARK: board order

    /// The board's manual card order (file names), kept on this device.
    private var order: [String] {
        get { defaults.stringArray(forKey: "order") ?? [] }
        set { defaults.set(newValue, forKey: "order") }
    }

    func saveOrder(_ ids: [String]) { order = ids; reload() }

    private func forget(_ id: String) { if order.contains(id) { order.removeAll { $0 == id } } }

    private func renamed(_ id: String, _ nid: String) { order = order.map { $0 == id ? nid : $0 } }

    // MARK: reading

    private func noteFiles(in d: URL) -> [URL] {
        let urls = (try? fm.contentsOfDirectory(at: d, includingPropertiesForKeys: [.contentModificationDateKey, .isRegularFileKey])) ?? []
        return urls.filter { $0.pathExtension == "md" && !$0.lastPathComponent.hasPrefix(".") }
    }

    private func load(_ url: URL) -> Note? {
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        let p = NoteFormat.parse(text)
        let mod = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date.distantPast
        return Note(id: url.lastPathComponent, title: NoteFormat.titleOf(p.body, fallback: url.lastPathComponent), body: p.body,
                    color: NoteFormat.colorOf(p.fm), updated: NoteFormat.fmGet(p.fm, "updated") ?? "", modified: mod,
                    pinned: NoteFormat.isPinned(p.fm))
    }

    /// Notes in board order: pinned first; notes placed by hand keep their
    /// place; the rest (new or just edited) come first, newest first.
    func reload() {
        let pos = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
        let all = noteFiles(in: dir).compactMap(load)
        notes = all.sorted { a, b in
            if a.pinned != b.pinned { return a.pinned }
            switch (pos[a.id], pos[b.id]) {
            case let (x?, y?): return x < y
            case (nil, _?): return true
            case (_?, nil): return false
            default: return a.modified > b.modified
            }
        }
        trash = noteFiles(in: trashDir).compactMap(load).sorted { $0.modified > $1.modified }
    }

    func note(_ id: String) -> Note? { load(dir.appendingPathComponent(id)) }

    private func names(_ d: URL) -> Set<String> {
        Set(((try? fm.contentsOfDirectory(atPath: d.path)) ?? []))
    }

    private func write(_ url: URL, _ text: String) throws {
        try Data(text.utf8).write(to: url, options: .atomic)
    }

    private func locked<T>(_ f: () throws -> T) rethrows -> T {
        folderLock.lock()
        defer { folderLock.unlock() }
        return try f()
    }

    private func changed() {
        reload()
        onLocalChange?()
    }

    // MARK: editing

    /// Creates a note named after its first line. Returns its id.
    @discardableResult
    func create(color: String, body: String) -> String {
        let id: String = locked {
            let title = NoteFormat.safeName(NoteFormat.titleOf(body, fallback: ""))
            let id = NoteFormat.uniqueName(names(dir), title.isEmpty ? NoteFormat.fallbackBaseName() : title)
            try? write(dir.appendingPathComponent(id), NoteFormat.compose(NoteFormat.newNote(color: color, body: body)))
            return id
        }
        changed()
        return id
    }

    /// Saves a note's body and color. With `finalize`, a note that still has a
    /// placeholder name (`Sticky 20…`) is renamed after its first line.
    /// Returns the (possibly new) id.
    @discardableResult
    func save(_ id: String, body: String, color: String?, finalize: Bool = false) -> String {
        var touched = false
        let nid: String = locked {
            let url = dir.appendingPathComponent(id)
            let existing = try? String(contentsOf: url, encoding: .utf8)
            var p = existing.map(NoteFormat.parse) ?? NoteFormat.Parsed(fm: [], body: "", tail: "")
            let unchanged = NoteFormat.trimEnd(p.body) == NoteFormat.trimEnd(body) && (color == nil || color == NoteFormat.colorOf(p.fm))
            if !unchanged || existing == nil {
                // An edited note jumps back to the top of the board.
                if NoteFormat.trimEnd(p.body) != NoteFormat.trimEnd(body) { forget(id) }
                NoteFormat.applySave(&p, body: body, color: color)
                try? write(url, NoteFormat.compose(p))
                touched = true
            }
            if finalize && id.hasPrefix(NoteFormat.placeholder) {
                let title = NoteFormat.safeName(NoteFormat.titleOf(p.body, fallback: ""))
                if !title.isEmpty {
                    let n = NoteFormat.uniqueName(names(dir), title)
                    if (try? fm.moveItem(at: url, to: dir.appendingPathComponent(n))) != nil {
                        renamed(id, n)
                        touched = true
                        return n
                    }
                }
            }
            return id
        }
        if touched { changed() }
        return nid
    }

    func setPinned(_ id: String, _ pinned: Bool) {
        locked {
            let url = dir.appendingPathComponent(id)
            guard let text = try? String(contentsOf: url, encoding: .utf8) else { return }
            var p = NoteFormat.parse(text)
            NoteFormat.setPinned(&p, pinned)
            try? write(url, NoteFormat.compose(p))
        }
        changed()
    }

    func setColor(_ id: String, _ color: String) {
        guard let n = note(id) else { return }
        save(id, body: n.body, color: color)
    }

    /// Ticks or unticks the task on body line `line`.
    func toggleTask(_ id: String, line: Int) {
        guard let n = note(id) else { return }
        save(id, body: NoteFormat.toggleTask(n.body, line: line), color: nil)
    }

    /// Moves a note to `.trash` and returns its name there; an empty note is
    /// removed outright when `discardIfEmpty` (and nil is returned).
    @discardableResult
    func delete(_ id: String, discardIfEmpty: Bool = false) -> String? {
        let out: String? = locked {
            let url = dir.appendingPathComponent(id)
            guard fm.fileExists(atPath: url.path) else { return nil }
            forget(id)
            if discardIfEmpty, let n = load(url), NoteFormat.isEffectivelyEmpty(n.body) {
                try? fm.removeItem(at: url)
                return nil
            }
            try? fm.createDirectory(at: trashDir, withIntermediateDirectories: true)
            let to = NoteFormat.uniqueName(names(trashDir), NoteFormat.stem(id))
            try? fm.moveItem(at: url, to: trashDir.appendingPathComponent(to))
            return to
        }
        changed()
        return out
    }

    // MARK: trash

    @discardableResult
    func restore(_ id: String) -> String {
        let nid: String = locked {
            let n = NoteFormat.uniqueName(names(dir), NoteFormat.stem(id))
            try? fm.moveItem(at: trashDir.appendingPathComponent(id), to: dir.appendingPathComponent(n))
            return n
        }
        changed()
        return nid
    }

    func deleteForever(_ id: String) {
        locked { try? fm.removeItem(at: trashDir.appendingPathComponent(id)) }
        reload()
    }

    func emptyTrash() {
        locked { for u in noteFiles(in: trashDir) { try? fm.removeItem(at: u) } }
        reload()
    }

    /// Removes notes that have been in the trash for over 30 days.
    func purgeOldTrash() {
        let cutoff = Date().addingTimeInterval(-30 * 86_400)
        locked {
            for u in noteFiles(in: trashDir) {
                let mod = (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()
                if mod < cutoff { try? fm.removeItem(at: u) }
            }
        }
        reload()
    }
}
