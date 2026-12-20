import SwiftUI

/// Deleted notes, kept for 30 days (in `Sticky/.trash`, like the other apps).
struct TrashView: View {
    @EnvironmentObject var store: NoteStore
    @Environment(\.dismiss) private var dismiss
    @State private var confirmEmpty = false

    var body: some View {
        NavigationStack {
            List {
                if store.trash.isEmpty {
                    Text("The trash is empty.").foregroundStyle(.secondary)
                }
                ForEach(store.trash) { n in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(n.title).font(.headline)
                        Text(n.body.components(separatedBy: "\n").dropFirst().joined(separator: " "))
                            .font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
                    }
                    .listRowBackground(Paper.of(n.color).paper)
                    .swipeActions(edge: .leading) {
                        Button("Restore") { store.restore(n.id) }.tint(.green)
                    }
                    .swipeActions(edge: .trailing) {
                        Button("Delete", role: .destructive) { store.deleteForever(n.id) }
                    }
                    .contextMenu {
                        Button("Restore") { store.restore(n.id) }
                        Button("Delete forever", role: .destructive) { store.deleteForever(n.id) }
                    }
                }
            }
            .navigationTitle("Trash")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Done") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Empty", role: .destructive) { confirmEmpty = true }.disabled(store.trash.isEmpty)
                }
            }
            .confirmationDialog("Delete every note in the trash for good?", isPresented: $confirmEmpty, titleVisibility: .visible) {
                Button("Empty trash", role: .destructive) { store.emptyTrash() }
            }
            .safeAreaInset(edge: .bottom) {
                Text("Swipe right to restore. Notes are removed after 30 days.")
                    .font(.footnote).foregroundStyle(.secondary).padding(8)
            }
        }
    }
}
