import SwiftUI

/// The board: every note as a card, pinned first. Tap a card to edit it.
struct BoardView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var sync: SyncService
    @State private var query = ""
    @State private var open: String?
    @State private var showSettings = false
    @State private var showTrash = false

    private var shown: [Note] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return store.notes }
        return store.notes.filter { $0.body.lowercased().contains(q) || $0.id.lowercased().contains(q) }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                if let m = sync.status.message, sync.status.lastError != nil {
                    Text(m).font(.footnote).foregroundStyle(.red).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal)
                }
                if shown.isEmpty {
                    Text(query.isEmpty ? "No notes yet. Tap + to write one." : "Nothing matches.")
                        .foregroundStyle(.secondary).padding(.top, 80)
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 160), spacing: 12)], spacing: 12) {
                    ForEach(shown) { n in
                        NoteCard(note: n, toggle: { store.toggleTask(n.id, line: $0) })
                            .onTapGesture { open = n.id }
                            .contextMenu {
                                Button(n.pinned ? "Unpin" : "Pin") { store.setPinned(n.id, !n.pinned) }
                                Menu("Color") {
                                    ForEach(NoteFormat.colors, id: \.self) { c in
                                        Button(c.capitalized) { store.setColor(n.id, c) }
                                    }
                                }
                                Button("Delete", role: .destructive) { store.delete(n.id) }
                            }
                    }
                }
                .padding(12)
            }
            .refreshable { if sync.settings.enabled { await sync.sync(retryComputer: true) } else { store.reload() } }
            .background(Theme.background)
            .searchable(text: $query, prompt: "Search notes")
            .navigationTitle("Stickies")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if sync.settings.enabled {
                        Button { Task { await sync.sync(retryComputer: true) } } label: {
                            if sync.status.syncing { ProgressView() } else { Image(systemName: "arrow.triangle.2.circlepath") }
                        }
                        .accessibilityLabel("Sync now")
                    }
                    Menu {
                        Button { showTrash = true } label: { Label("Trash", systemImage: "trash") }
                        Button { showSettings = true } label: { Label("Settings", systemImage: "gear") }
                    } label: { Image(systemName: "ellipsis.circle") }
                }
                ToolbarItem(placement: .bottomBar) {
                    HStack {
                        Spacer()
                        Button { open = store.create(color: "yellow", body: "") } label: {
                            Label("New note", systemImage: "plus").font(.headline)
                                .padding(.horizontal, 20).padding(.vertical, 12)
                                .background(Paper.of("yellow").swatch, in: Capsule())
                                .foregroundStyle(Color(hex: 0x202124))
                        }
                    }
                }
            }
            .navigationDestination(isPresented: Binding(get: { open != nil }, set: { if !$0 { open = nil } })) {
                if let id = open { EditorView(id: id) }
            }
            .sheet(isPresented: $showSettings) { SettingsView() }
            .sheet(isPresented: $showTrash) { TrashView() }
        }
        .tint(Theme.accent)
    }
}

/// One note on the board: its title and the start of its text, with tickable tasks.
struct NoteCard: View {
    let note: Note
    var toggle: ((Int) -> Void)?

    var body: some View {
        let p = Paper.of(note.color)
        let lines = Array(note.body.components(separatedBy: "\n").enumerated().filter {
            !$0.element.trimmingCharacters(in: .whitespaces).isEmpty
        }.prefix(9))
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .top) {
                Text(note.title).font(.headline).foregroundStyle(p.ink).lineLimit(2)
                Spacer(minLength: 0)
                if note.pinned { Image(systemName: "pin.fill").font(.caption).foregroundStyle(p.faint) }
            }
            ForEach(lines.dropFirst(), id: \.offset) { i, line in
                if NoteFormat.isTask(line), let t = NoteFormat.taskText(line) {
                    Button { toggle?(i) } label: {
                        HStack(alignment: .top, spacing: 6) {
                            Image(systemName: NoteFormat.isDone(line) ? "checkmark.square" : "square")
                            Text(t).strikethrough(NoteFormat.isDone(line)).lineLimit(2).multilineTextAlignment(.leading)
                        }
                    }
                    .buttonStyle(.plain)
                    .font(.subheadline).foregroundStyle(NoteFormat.isDone(line) ? p.faint : p.ink)
                } else {
                    Text(Self.plain(line)).font(.subheadline).foregroundStyle(p.ink).lineLimit(3)
                }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, minHeight: 90, alignment: .topLeading)
        .background(p.paper, in: RoundedRectangle(cornerRadius: 10))
        .shadow(color: .black.opacity(0.08), radius: 2, y: 1)
    }

    /// A line without its Markdown marks, for the card.
    static func plain(_ line: String) -> String {
        var s = line.trimmingCharacters(in: .whitespaces)
        while s.hasPrefix("#") { s.removeFirst() }
        if s.hasPrefix("- ") || s.hasPrefix("* ") { s = "• " + s.dropFirst(2) }
        return s.replacingOccurrences(of: "**", with: "").replacingOccurrences(of: "==", with: "").trimmingCharacters(in: .whitespaces)
    }
}
