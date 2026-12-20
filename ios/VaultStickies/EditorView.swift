import SwiftUI

/// Editing one note. Saves as you type (after a short pause) and when you leave;
/// an empty new note is thrown away. Changes from a sync show up while you're not typing.
struct EditorView: View {
    @EnvironmentObject var store: NoteStore
    @Environment(\.dismiss) private var dismiss
    @State var id: String
    @State private var text = ""
    @State private var color = "yellow"
    @State private var pinned = false
    @State private var saved = ""
    @State private var pending: Task<Void, Never>?
    @State private var gone = false
    @FocusState private var focused: Bool

    var body: some View {
        let p = Paper.of(color)
        VStack(spacing: 0) {
            TextEditor(text: $text)
                .focused($focused)
                .scrollContentBackground(.hidden)
                .foregroundStyle(p.ink)
                .font(.body)
                .padding(.horizontal, 12)
            PaperPicker(selected: color) { c in color = c; store.setColor(id, c) }
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity)
                .background(p.bar)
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
                Button(role: .destructive) { pending?.cancel(); flush(); gone = true; store.delete(id); dismiss() } label: {
                    Image(systemName: "trash")
                }
                .accessibilityLabel("Delete")
            }
        }
        .onAppear {
            guard let n = store.note(id) else { return }
            text = n.body; saved = n.body; color = n.color; pinned = n.pinned
            if NoteFormat.isEffectivelyEmpty(n.body) { focused = true }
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
            guard text == saved, let n = store.note(id), n.body != saved else { return }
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

    private func flush() {
        guard text != saved else { return }
        saved = text
        id = store.save(id, body: text, color: color)
    }
}
