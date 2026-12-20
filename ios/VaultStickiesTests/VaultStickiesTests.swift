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
