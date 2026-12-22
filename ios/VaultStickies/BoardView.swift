import SwiftUI
import UniformTypeIdentifiers

/// The board: "Take a note…", then pinned notes and the others as cards.
/// Tap a card to edit it, tick tasks right on it, long-press it for pin,
/// color and delete, or drag it to reorder (into the other section to pin or
/// unpin), like the Android and desktop boards.
struct BoardView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var sync: SyncService
    @EnvironmentObject var router: AppRouter
    @Environment(\.openURL) private var openURL
    @State private var query = ""
    @State private var dragging: String?
    @State private var now = Date()

    private var shown: [Note] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return store.notes }
        return store.notes.filter { $0.body.lowercased().contains(q) || $0.id.lowercased().contains(q) }
    }

    var body: some View {
        let pinned = shown.filter(\.pinned)
        let others = shown.filter { !$0.pinned }
        let canDrag = query.isEmpty
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    if query.isEmpty { composer }
                    if let m = sync.status.message, sync.settings.enabled, sync.status.lastError != nil || m == ObsidianTurns.waitingMessage {
                        Label(m, systemImage: sync.status.lastError != nil ? "exclamationmark.triangle" : "hourglass")
                            .font(.footnote).foregroundStyle(sync.status.lastError != nil ? .red : .secondary)
                    }
                    if !pinned.isEmpty || (dragging != nil && canDrag) {
                        sectionLabel("PINNED", pinned: true, empty: pinned.isEmpty)
                        cards(pinned, canDrag: canDrag)
                        if !others.isEmpty || dragging != nil { sectionLabel("OTHERS", pinned: false, empty: false) }
                    }
                    cards(others, canDrag: canDrag)
                    if shown.isEmpty {
                        Text(query.isEmpty ? "Notes you add appear here" : "No matching notes")
                            .foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.top, 40)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.bottom, 80)
            }
            .refreshable {
                store.reload()
                if sync.settings.enabled { await sync.sync(retryComputer: true) } else { askObsidian() }
            }
            .background(Theme.background)
            .searchable(text: $query, prompt: "Search your stickies")
            .navigationTitle("Stickies")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    syncButton
                    menu
                }
            }
            .navigationDestination(isPresented: Binding(get: { router.editing != nil }, set: { if !$0 { router.editing = nil } })) {
                if let id = router.editing { EditorView(id: id, color: store.note(id)?.color ?? "yellow").id(id) }
            }
            .sheet(item: $router.sheet) { s in
                switch s {
                case .settings: SettingsView()
                case .trash: TrashView()
                }
            }
            .safeAreaInset(edge: .bottom) { undoBar }
            .overlay(alignment: .bottomTrailing) {
                if router.editing == nil && store.lastTrashed == nil {
                    Button { router.newNote(store) } label: {
                        Image(systemName: "plus").font(.title2.weight(.semibold))
                            .frame(width: 58, height: 58)
                            .background(Paper.of("yellow").swatch, in: RoundedRectangle(cornerRadius: 16))
                            .foregroundStyle(Color(hex: 0x202124))
                            .shadow(color: .black.opacity(0.18), radius: 6, y: 3)
                    }
                    .accessibilityLabel("New note")
                    .padding(20)
                }
            }
        }
        // Keep "Synced N min ago" current; re-read Obsidian's report while it may be syncing.
        .task(id: sync.busy) {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: (sync.busy ? 4 : 30) * 1_000_000_000)
                sync.refreshObsidian()
                now = Date()
            }
        }
    }

    // MARK: pieces

    /// The "Take a note…" bar, with a shortcut for a new checklist.
    private var composer: some View {
        HStack {
            Button { router.newNote(store) } label: {
                Text("Take a note…").foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 14).padding(.leading, 16).contentShape(Rectangle())
            }
            Button { router.newNote(store, checklist: true) } label: {
                Image(systemName: "checklist").font(.title3).padding(.horizontal, 14).padding(.vertical, 10)
            }
            .accessibilityLabel("New checklist")
        }
        .buttonStyle(.plain)
        .background(Color(.systemBackground), in: RoundedRectangle(cornerRadius: 12))
        .shadow(color: .black.opacity(0.08), radius: 2, y: 1)
        .padding(.vertical, 4)
    }

    /// A section label, which is also a drop target: drop a card on it to move it to the start of that section.
    private func sectionLabel(_ text: String, pinned: Bool, empty: Bool) -> some View {
        Group {
            if empty {
                Text("Drop here to pin").foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 64)
                    .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 12))
                    .padding(.top, 8)
            } else {
                Text(text).font(.system(size: 11, weight: .medium)).kerning(1).foregroundStyle(.secondary)
                    .padding(.leading, 6).padding(.top, 12).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .dropDestination(for: String.self) { ids, _ in
            guard let id = ids.first else { return false }
            let first = store.notes.first { $0.pinned == pinned && $0.id != id }?.id
            store.move(id, before: first, pinned: pinned)
            dragging = nil
            return true
        }
    }

    private func cards(_ list: [Note], canDrag: Bool) -> some View {
        Masonry(minColumn: 160, spacing: 8) {
            ForEach(list) { n in
                NoteCard(note: n, toggle: { store.toggleTask(n.id, line: $0) })
                    .onTapGesture { router.editing = n.id }
                    .contextMenu { cardMenu(n) }
                    .opacity(dragging == n.id ? 0.4 : 1)
                    .modifier(DraggableCard(enabled: canDrag, id: n.id, dragging: $dragging) { dropped in
                        store.move(dropped, before: n.id, pinned: n.pinned)
                    })
            }
        }
    }

    @ViewBuilder private func cardMenu(_ n: Note) -> some View {
        Button { router.editing = n.id } label: { Label("Open", systemImage: "square.and.pencil") }
        Button { store.setPinned(n.id, !n.pinned) } label: { Label(n.pinned ? "Unpin" : "Pin", systemImage: n.pinned ? "pin.slash" : "pin") }
        Menu {
            ForEach(NoteFormat.colors, id: \.self) { c in
                Button { store.setColor(n.id, c) } label: {
                    Label(c.capitalized, systemImage: c == n.color ? "checkmark.circle.fill" : "circle.fill")
                }
            }
        } label: { Label("Color", systemImage: "paintpalette") }
        Button(role: .destructive) { store.delete(n.id) } label: { Label("Delete note", systemImage: "trash") }
    }

    /// "Synced 2 min ago": a tap syncs now, or asks Obsidian to sync when the notes are in a vault it syncs.
    @ViewBuilder private var syncButton: some View {
        if let text = sync.statusText(now: now) {
            Button {
                if sync.settings.enabled { Task { await sync.sync(retryComputer: true) } } else { askObsidian() }
            } label: {
                HStack(spacing: 4) {
                    if sync.busy { ProgressView().controlSize(.mini) } else {
                        Image(systemName: sync.failed ? "exclamationmark.arrow.triangle.2.circlepath" : "arrow.triangle.2.circlepath")
                    }
                    Text(text).font(.caption).lineLimit(1)
                }
                .foregroundStyle(sync.failed ? .red : .secondary)
            }
            .accessibilityLabel(sync.settings.enabled ? "Sync now. \(text)" : "Sync with Obsidian. \(text)")
        }
    }

    private var menu: some View {
        Menu {
            Button { store.reload(); if sync.settings.enabled { Task { await sync.sync(retryComputer: true) } } } label: {
                Label("Refresh", systemImage: "arrow.clockwise")
            }
            Button { router.sheet = .trash } label: { Label("Trash", systemImage: "trash") }
            Button { router.sheet = .settings } label: { Label("Settings", systemImage: "gear") }
            Divider()
            Button { router.pickFolder() } label: { Label("Pick a folder", systemImage: "folder") }
            if !store.usesAppStorage {
                Button { store.useAppStorage() } label: { Label("Use app storage", systemImage: "iphone") }
            }
            Button("Notes in: \(store.folderLabel)") {}.disabled(true)
        } label: { Image(systemName: "ellipsis.circle") }
        .accessibilityLabel("Menu")
    }

    /// "Note moved to Trash · Undo", for a few seconds after a delete.
    @ViewBuilder private var undoBar: some View {
        if let t = store.lastTrashed {
            HStack {
                Text("\"\(t.title)\" moved to Trash").lineLimit(1)
                Spacer()
                Button("Undo") { store.undoDelete() }.fontWeight(.semibold)
            }
            .font(.subheadline)
            .foregroundStyle(.white)
            .padding(.horizontal, 16).padding(.vertical, 12)
            .background(Color(hex: 0x323232), in: RoundedRectangle(cornerRadius: 10))
            .padding(.horizontal, 12).padding(.bottom, 8)
            .transition(.move(edge: .bottom).combined(with: .opacity))
            .task(id: t) {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                if store.lastTrashed == t { withAnimation { store.lastTrashed = nil } }
            }
        }
    }

    /// Runs Obsidian's Remotely Save through the bridge plugin, which comes back here afterwards.
    private func askObsidian() {
        guard let link = sync.obsidianSyncLink() else { return }
        sync.obsidianAsked = nowMs()
        openURL(link) { ok in
            if !ok { sync.obsidianAsked = 0; router.alert = .error("Obsidian isn't installed, or the Vault Stickies Bridge plugin is missing.") }
        }
    }
}

/// Lets a card be dragged onto another card (or a section label) to move it there.
private struct DraggableCard: ViewModifier {
    let enabled: Bool
    let id: String
    @Binding var dragging: String?
    let onDrop: (String) -> Void

    func body(content: Content) -> some View {
        if enabled {
            content
                .draggable(id) {
                    Text("Moving note").padding(8).background(.thinMaterial, in: RoundedRectangle(cornerRadius: 8))
                        .onAppear { dragging = id }
                }
                .dropDestination(for: String.self) { ids, _ in
                    defer { dragging = nil }
                    guard let from = ids.first, from != id else { return false }
                    onDrop(from)
                    return true
                }
        } else {
            content
        }
    }
}

/// Cards in columns of even width, each placed in the shortest column, like
/// Keep's and Android's staggered grid.
struct Masonry: Layout {
    var minColumn: CGFloat
    var spacing: CGFloat

    private func columns(_ width: CGFloat) -> Int { max(1, Int((width + spacing) / (minColumn + spacing))) }

    private func place(_ width: CGFloat, _ subviews: Subviews) -> (frames: [CGRect], height: CGFloat) {
        let n = columns(width)
        let w = (width - spacing * CGFloat(n - 1)) / CGFloat(n)
        var heights = Array(repeating: CGFloat(0), count: n)
        var frames: [CGRect] = []
        for v in subviews {
            let c = heights.firstIndex(of: heights.min()!)!
            let h = v.sizeThatFits(ProposedViewSize(width: w, height: nil)).height
            frames.append(CGRect(x: CGFloat(c) * (w + spacing), y: heights[c], width: w, height: h))
            heights[c] += h + spacing
        }
        return (frames, max(0, (heights.max() ?? 0) - spacing))
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 360
        return CGSize(width: width, height: subviews.isEmpty ? 0 : place(width, subviews).height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let frames = place(bounds.width, subviews).frames
        for (v, f) in zip(subviews, frames) {
            v.place(at: CGPoint(x: bounds.minX + f.minX, y: bounds.minY + f.minY), proposal: ProposedViewSize(width: f.width, height: f.height))
        }
    }
}

/// One note on the board: its Markdown in its color, cut off with a fade when long.
/// Tasks can be ticked right here.
struct NoteCard: View {
    let note: Note
    var toggle: ((Int) -> Void)?

    private static let maxBody: CGFloat = 260
    private static let maxLines = 40

    var body: some View {
        let p = Paper.of(note.color)
        let lines = Array(MdLine.doneLast(MdLine.parse(note.body)).drop(while: \.isBlank).prefix(Self.maxLines))
        VStack(alignment: .leading, spacing: 4) {
            if lines.isEmpty {
                Text("Empty note").font(.system(size: 14)).foregroundStyle(p.faint)
            }
            ViewThatFits(in: .vertical) {
                content(lines, p)
                content(lines, p)
                    .frame(maxHeight: Self.maxBody, alignment: .top)
                    .clipped()
                    .overlay(alignment: .bottom) {
                        LinearGradient(colors: [p.paper.opacity(0), p.paper], startPoint: .top, endPoint: .bottom).frame(height: 40)
                    }
            }
            .frame(maxHeight: Self.maxBody)
            if !note.updated.isEmpty {
                Text(note.updated).font(.system(size: 10)).foregroundStyle(p.faint).padding(.top, 2)
            }
        }
        .padding(.horizontal, 12).padding(.top, 10).padding(.bottom, 8)
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .background(p.paper, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(p.bar, lineWidth: 1))
        .overlay(alignment: .topTrailing) {
            if note.pinned {
                Image(systemName: "pin.fill").font(.caption).foregroundStyle(p.ink).padding(8).accessibilityLabel("Pinned")
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: 12))
    }

    private func content(_ lines: [MdLine], _ p: Paper) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            ForEach(Array(lines.enumerated()), id: \.offset) { i, l in
                MdLineView(line: l, paper: p, compact: true, onToggle: toggle)
                    .padding(.trailing, i == 0 && note.pinned ? 18 : 0)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
