import XCTest
@testable import Vault_Stickies

final class NoteFormatTests: XCTestCase {
    func testRoundTripsFrontMatter() {
        let src = "---\ncolor: pink\npinned: true\n---\n\nGroceries\n- [ ] milk\n"
        let p = NoteFormat.parse(src)
        XCTAssertEqual(NoteFormat.colorOf(p.fm), "pink")
        XCTAssertTrue(NoteFormat.isPinned(p.fm))
        XCTAssertEqual(NoteFormat.compose(p), src)
    }

    func testTitleAndTasks() {
        XCTAssertEqual(NoteFormat.titleOf("# Hello\nworld", fallback: "x"), "Hello")
        XCTAssertEqual(NoteFormat.titleOf("", fallback: "x"), "x")
        let body = "List\n- [ ] milk\n- [x] eggs"
        XCTAssertTrue(NoteFormat.isTask("- [ ] milk"))
        XCTAssertTrue(NoteFormat.isDone("- [x] eggs"))
        XCTAssertEqual(NoteFormat.toggleTask(body, line: 1), "List\n- [x] milk\n- [x] eggs")
    }

    func testNamesAreSafeAndUnique() {
        XCTAssertFalse(NoteFormat.safeName("a/b:c").contains("/"))
        XCTAssertEqual(NoteFormat.uniqueName(["Note.md"], "Note"), "Note 2.md")
    }
}

@MainActor
final class NoteStoreTests: XCTestCase {
    private var dir: URL!
    private var store: NoteStore!

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: dir)
    }

    func testCreateEditRenameDeleteRestore() {
        var id = store.create(color: "green", body: "")
        XCTAssertTrue(id.hasPrefix(NoteFormat.placeholder))
        id = store.save(id, body: "Shopping\n- [ ] bread", color: nil, finalize: true)
        XCTAssertEqual(id, "Shopping.md")
        XCTAssertEqual(store.notes.map(\.id), ["Shopping.md"])
        XCTAssertEqual(store.notes.first?.color, "green")

        store.setPinned(id, true)
        XCTAssertEqual(store.note(id)?.pinned, true)

        let t = store.delete(id)
        XCTAssertNotNil(t)
        XCTAssertTrue(store.notes.isEmpty)
        XCTAssertEqual(store.trash.count, 1)
        XCTAssertEqual(store.restore(t!), "Shopping.md")
        XCTAssertEqual(store.notes.count, 1)
    }

    func testEmptyNoteIsDiscarded() {
        let id = store.create(color: "yellow", body: "")
        XCTAssertNil(store.delete(id, discardIfEmpty: true))
        XCTAssertTrue(store.trash.isEmpty)
    }

    func testFolderForTheSyncEngine() throws {
        let f = FileFolder(dir)
        let w = try f.write(name: "From sync.md", data: Data("Hi".utf8))
        XCTAssertEqual(w.size, 2)
        XCTAssertEqual(try f.list().map(\.name), ["From sync.md"])
        store.reload()
        XCTAssertEqual(store.notes.first?.title, "Hi")
        try f.trash(name: "From sync.md")
        XCTAssertNil(f.stat(name: "From sync.md"))
    }
}

/// The Rust engine is linked and answers.
final class EngineTests: XCTestCase {
    func testBadPairLinkIsRefused() {
        XCTAssertThrowsError(try parsePairLink(link: "vaultstickies://pair?nope"))
    }

    func testUnreachableServerIsAnError() throws {
        // An S3 server that doesn't exist: the engine reports Offline or Failed, not a crash.
        let s = SyncSettings(enabled: true, backend: "s3", s3Endpoint: "http://127.0.0.1:9", s3Region: "us-east-1", s3Bucket: "b", s3KeyId: "k")
        let remote = RemoteSettings(backend: s.backend, webdavUrl: "", webdavUser: "", webdavPassword: "", webdavDir: "Vault Stickies",
                                    s3Endpoint: s.s3Endpoint, s3Region: s.s3Region, s3Bucket: s.s3Bucket, s3KeyId: s.s3KeyId, s3Secret: "x",
                                    s3PathStyle: true, peerAddrs: "", peerFingerprint: "", peerToken: "")
        let opts = SyncOptions(vaultPath: "Sticky", e2ePassword: "", device: "test", localId: "t", siblingStatePath: "", e2eMethod: "")
        XCTAssertThrowsError(try testConnection(remote: remote, opts: opts))
    }
}

/// Where notes live: app storage or a picked folder (an Obsidian vault uses its Sticky folder).
@MainActor
final class StorageTests: XCTestCase {
    private var root: URL!
    private var defaults: UserDefaults!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defaults = UserDefaults(suiteName: UUID().uuidString)!
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    func testPickingAVaultUsesItsStickyFolderAndIsRemembered() throws {
        let vault = root.appendingPathComponent("My Vault")
        try FileManager.default.createDirectory(at: vault.appendingPathComponent(".obsidian"), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: vault.appendingPathComponent("Sticky"), withIntermediateDirectories: true)
        try Data("Hello from Obsidian".utf8).write(to: vault.appendingPathComponent("Sticky/Hi.md"))

        let store = NoteStore(dir: root, defaults: defaults)
        try store.useFolder(vault)
        XCTAssertEqual(store.mode, .folder)
        XCTAssertEqual(store.dir.lastPathComponent, "Sticky")
        XCTAssertEqual(store.notes.map(\.id), ["Hi.md"])
        XCTAssertTrue(store.sharedWithObsidian)
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.dir.appendingPathComponent(NoteStore.marker).path))

        // Next launch: the bookmark brings the same folder back.
        let again = NoteStore(defaults: defaults)
        XCTAssertEqual(again.mode, .folder)
        XCTAssertEqual(again.dir.standardizedFileURL.path, store.dir.standardizedFileURL.path)
        XCTAssertEqual(again.notes.map(\.id), ["Hi.md"])
    }

    func testAPlainFolderIsUsedAsIs() throws {
        let folder = root.appendingPathComponent("Notes")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let store = NoteStore(dir: root, defaults: defaults)
        try store.useFolder(folder)
        XCTAssertEqual(store.dir.lastPathComponent, "Notes")
        store.useAppStorage()
        XCTAssertEqual(store.mode, .app)
        XCTAssertFalse(store.sharedWithObsidian)
        XCTAssertEqual(store.folderLabel, "App storage")
    }

    func testFlagsOnlyInASharedFolder() throws {
        let store = NoteStore(dir: root, defaults: defaults)
        store.writeFlag(ObsidianTurns.appFlag, "{}")
        XCTAssertNil(store.readFlag(ObsidianTurns.appFlag), "app storage has no flags")
        try store.useFolder(root)
        store.writeFlag(ObsidianTurns.appFlag, "{\"x\":1}")
        XCTAssertEqual(store.readFlag(ObsidianTurns.appFlag), "{\"x\":1}")
        XCTAssertTrue(store.notes.isEmpty, "flag files are not notes")
    }

    func testLabels() {
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Library/Mobile Documents/com~apple~CloudDocs/Vault/Sticky")), "iCloud Drive › Vault › Sticky")
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Library/Mobile Documents/iCloud~md~obsidian/Documents/Vault/Sticky")), "Obsidian › Vault › Sticky")
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Containers/Shared/AppGroup/X/File Provider Storage/Vault/Sticky")), "On My iPhone › Vault › Sticky")
    }
}

/// The board: reorder, pin by dragging, undo a delete.
@MainActor
final class BoardTests: XCTestCase {
    private var dir: URL!
    private var store: NoteStore!

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: dir)
    }

    func testMoveReordersAndPins() {
        let a = store.create(color: "yellow", body: "A")
        let b = store.create(color: "yellow", body: "B")
        let c = store.create(color: "yellow", body: "C")
        store.saveOrder([a, b, c])
        XCTAssertEqual(store.notes.map(\.id), [a, b, c])
        store.move(c, before: a, pinned: false)
        XCTAssertEqual(store.notes.map(\.id), [c, a, b])
        // Dropped on the pinned section: pinned, and first.
        store.move(b, before: nil, pinned: true)
        XCTAssertEqual(store.notes.first?.id, b)
        XCTAssertEqual(store.note(b)?.pinned, true)
        XCTAssertEqual(store.notes.map(\.id), [b, c, a])
    }

    func testAnEmptyNewNoteDoesNotSync() {
        var synced = 0
        store.onLocalChange = { synced += 1 }
        let id = store.create(color: "yellow", body: "- [ ] ")
        XCTAssertEqual(synced, 0)
        store.save(id, body: "Milk", color: nil)
        XCTAssertEqual(synced, 1)
    }

    func testUndoDelete() {
        let id = store.save(store.create(color: "pink", body: ""), body: "Keep me", color: nil, finalize: true)
        store.delete(id)
        XCTAssertEqual(store.lastTrashed?.title, "Keep me")
        XCTAssertTrue(store.notes.isEmpty)
        store.undoDelete()
        XCTAssertEqual(store.notes.map(\.id), ["Keep me.md"])
        XCTAssertNil(store.lastTrashed)
    }
}

/// Obsidian's report, the sync link, and taking turns.
final class ObsidianTests: XCTestCase {
    func testParsesTheBridgeReport() {
        let s = ObsidianStatus.parse(#"{"vault":"My Vault","syncing":false,"last_ok":1000,"last_error":null,"updated":1000}"#)
        XCTAssertEqual(s?.vault, "My Vault")
        XCTAssertEqual(s?.lastOk, 1000)
        XCTAssertNil(s?.lastError)
        XCTAssertNil(ObsidianStatus.parse("not json"))
        XCTAssertEqual(s?.text(now: 1000 + 5 * 60_000), "Synced 5 min ago")
    }

    func testSyncLink() {
        XCTAssertEqual(ObsidianStatus.syncLink(vault: "My Vault")?.absoluteString, "obsidian://vault-stickies?vault=My%20Vault&run=sync&back=1")
    }

    func testObsidianSyncingIgnoresStaleFlags() {
        let now: Int64 = 10_000_000
        XCTAssertTrue(ObsidianTurns.obsidianSyncing(#"{"syncing":true,"updated":\#(now - 1000)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(#"{"syncing":true,"updated":\#(now - 4 * 60_000)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(#"{"syncing":false,"updated":\#(now)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(nil, now: now))
    }

    func testAppFlagIsJSON() throws {
        let f = ObsidianTurns.Flag(backend: "peer", device: "iPhone \"X\"", syncing: true, updated: 5, lastOk: 3, lastError: nil)
        let obj = try JSONSerialization.jsonObject(with: Data(f.json().utf8)) as? [String: Any]
        XCTAssertEqual(obj?["device"] as? String, "iPhone \"X\"")
        XCTAssertEqual(obj?["syncing"] as? Bool, true)
        XCTAssertTrue(obj?["last_error"] is NSNull)
    }
}

/// Links from the computer's QR code and the bridge plugin.
@MainActor
final class LinkTests: XCTestCase {
    func testLinksOpenTheRightScreen() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
        let id = store.save(store.create(color: "yellow", body: ""), body: "My Note", color: nil, finalize: true)
        let r = AppRouter()
        r.open(URL(string: "vaultstickies://open?note=My%20Note")!, store: store)
        XCTAssertEqual(r.editing, id)
        r.open(URL(string: "vaultstickies://board")!, store: store)
        XCTAssertNil(r.editing)
        r.open(URL(string: "vaultstickies://new")!, store: store)
        XCTAssertNotNil(r.editing)
        r.open(URL(string: "vaultstickies://pair?nope")!, store: store)
        if case .error = r.alert {} else { XCTFail("a bad pair link shows an error") }
    }
}

/// Markdown on cards and the editor's list rules.
final class MarkdownTests: XCTestCase {
    func testParsesLines() {
        let l = MdLine.parse("# Title\n- [x] done\n  - item\n1. one\n---\nhttps://example.com\n\ntext")
        XCTAssertEqual(l[0], .heading(index: 0, level: 1, text: "Title"))
        XCTAssertEqual(l[1], .task(index: 1, indent: 0, done: true, text: "done"))
        XCTAssertEqual(l[2], .bullet(index: 2, indent: 2, text: "item"))
        XCTAssertEqual(l[3], .numbered(index: 3, number: "1", text: "one"))
        XCTAssertEqual(l[4], .rule(index: 4))
        XCTAssertEqual(l[5], .link(index: 5, title: "", url: "https://example.com"))
        XCTAssertEqual(l[6], .blank(index: 6))
        XCTAssertEqual(l[7], .text(index: 7, text: "text"))
    }

    func testInlineMarkersAreHidden() {
        let a = InlineMd.attributed("a **b** ==c== [d](https://x.y)", ink: .black)
        XCTAssertEqual(String(a.characters), "a b c d")
    }

    func testListEditing() {
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("  - [x] milk")), "  - [ ] ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("- bread")), "- ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("3. three")), "4. ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("plain")), "")
        XCTAssertEqual(MdEdit.toggle("milk", to: .task), "- [ ] milk")
        XCTAssertEqual(MdEdit.toggle("- [ ] milk", to: .task), "milk")
        XCTAssertEqual(MdEdit.toggle("- [ ] milk", to: .bullet), "- milk")
        XCTAssertEqual(MdEdit.indent("- milk", by: 2), "  - milk")
        XCTAssertEqual(MdEdit.indent("  - milk", by: -2), "- milk")
        XCTAssertEqual(MdEdit.indent("text", by: 2), "text")
        XCTAssertEqual(MdEdit.cycleHeading("Title"), "# Title")
        XCTAssertEqual(MdEdit.cycleHeading("### Title"), "Title")
    }
}

final class DoneLastTests: XCTestCase {
    func testTickedItemsGoLastAndKeepTheirLines() {
        let body = "Shopping\n- [x] Milk\n  - [ ] skimmed\n- [ ] Bread\n- [x] Eggs\n- [ ] Tea\n\nAfter"
        let order = MdLine.doneLast(MdLine.parse(body)).map(\.index)
        XCTAssertEqual(order, [0, 3, 5, 1, 2, 4, 6, 7])
    }

    func testSeparateListsStaySeparate() {
        let body = "- [x] a\n- [ ] b\nText\n- [x] c\n- [ ] d"
        XCTAssertEqual(MdLine.doneLast(MdLine.parse(body)).map(\.index), [1, 0, 2, 4, 3])
    }
}

