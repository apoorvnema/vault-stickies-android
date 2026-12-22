import SwiftUI

/// Editing one note. Saves as you type (after a short pause) and when you leave;
/// an empty new note is thrown away. Changes from a sync show up while you're
/// not typing. Preview shows the note as on the board, with link cards and
/// tasks to tick.
struct EditorView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var router: AppRouter
    @Environment(\.dismiss) private var dismiss
    @State var id: String
    @State private var text = ""
    // Known from the start, so the top bar has the note's color at once.
    @State var color = "yellow"
    @State private var pinned = false
    @State private var updated = ""
    @State private var saved = ""
    @State private var pending: Task<Void, Never>?
    @State private var gone = false
    @State private var preview = false
    @State private var loaded = false
    @State private var focusOnOpen = false
    @State private var startLine: Int?
    @StateObject private var controller = EditorController()

    var body: some View {
        let p = Paper.of(color)
        VStack(spacing: 0) {
            if loaded {
                if preview {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(MdLine.doneLast(MdLine.parse(text)).enumerated()), id: \.offset) { _, l in
                                // Tapping a line edits it; the checkbox and link cards keep their own taps.
                                MdLineView(line: l, paper: p, compact: false) { i in text = NoteFormat.toggleTask(text, line: i) }
                                    .contentShape(Rectangle())
                                    .onTapGesture { edit(at: l.index) }
                            }
                            // The empty paper below the note edits it too, with the cursor at the end.
                            Color.clear.frame(height: 200).contentShape(Rectangle())
                                .onTapGesture { edit(at: nil) }
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                    MarkdownEditor(text: $text, paper: p, controller: controller, focus: focusOnOpen, startLine: startLine) {
                        // Hiding the keyboard goes back to the preview, as on Android.
                        if !NoteFormat.isEffectivelyEmpty(text) { preview = true }
                    }
                }
            }
            HStack {
                Text(updated.isEmpty ? "" : "Edited \(updated)").font(.caption).foregroundStyle(p.faint)
                Spacer()
            }
            .padding(.horizontal, 16).padding(.vertical, 8)
            .background(p.bar.opacity(0.5))
        }
        .background(p.paper.ignoresSafeArea())
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(p.bar, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { pinned.toggle(); flush(); store.setPinned(id, pinned) } label: {
                    Image(systemName: pinned ? "pin.fill" : "pin")
                }
                .accessibilityLabel(pinned ? "Unpin" : "Pin")
                Menu {
                    Picker("Color", selection: Binding(get: { color }, set: { c in color = c; flush(); store.setColor(id, c) })) {
                        ForEach(NoteFormat.colors, id: \.self) { c in
                            Label(c.capitalized, systemImage: "circle.fill").tag(c)
                        }
                    }
                } label: { Image(systemName: "paintpalette") }
                .accessibilityLabel("Color")
                Menu {
                    Button { if preview { edit(at: nil) } else { preview = true } } label: {
                        preview ? Label("Edit", systemImage: "pencil") : Label("Preview", systemImage: "eye")
                    }
                    Button { router.editing = nil } label: { Label("Notes list", systemImage: "square.grid.2x2") }
                    Button(role: .destructive) {
                        pending?.cancel(); flush(); gone = true; store.delete(id); dismiss()
                    } label: { Label("Delete note", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More")
            }
        }
        .tint(p.ink)
        .onAppear {
            guard !loaded, let n = store.note(id) else { return }
            text = n.body; saved = n.body; color = n.color; pinned = n.pinned; updated = n.updated
            // Notes open as a preview, as on Android; an empty one opens for typing.
            focusOnOpen = NoteFormat.isEffectivelyEmpty(n.body)
            preview = !focusOnOpen
            loaded = true
        }
        .onChange(of: text) { _ in
            pending?.cancel()
            pending = Task {
                try? await Task.sleep(nanoseconds: 800_000_000)
                if !Task.isCancelled { flush() }
            }
        }
        .onReceive(store.$notes) { _ in
            // A sync changed this note: show it, unless there's typing not saved yet.
            guard text == saved, let n = store.note(id) else { return }
            updated = n.updated
            guard n.body != saved else { return }
            text = n.body; saved = n.body; color = n.color; pinned = n.pinned
        }
        .onDisappear {
            pending?.cancel()
            guard !gone else { return }
            if NoteFormat.isEffectivelyEmpty(text) {
                store.delete(id, discardIfEmpty: true)
            } else {
                id = store.save(id, body: text, color: color, finalize: true)
            }
        }
    }

    /// Leaves the preview for the editor, with the cursor at the end of a line
    /// (nil: the end of the note).
    private func edit(at line: Int?) {
        startLine = line
        focusOnOpen = true
        preview = false
    }

    private func flush() {
        guard text != saved else { return }
        saved = text
        id = store.save(id, body: text, color: color)
        updated = store.note(id)?.updated ?? updated
    }
}
