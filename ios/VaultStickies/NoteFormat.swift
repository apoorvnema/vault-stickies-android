import Foundation

/// The sticky-note file format, byte-compatible with the desktop app and the
/// Android app (`NoteFormat.kt`): YAML frontmatter, a Markdown body, and an
/// optional trailing `%% auto-links:start %% … %% auto-links:end %%` block.
/// Frontmatter keys this app does not own, and the auto-links block, are kept.
enum NoteFormat {
    static let alStart = "%% auto-links:start %%"
    static let placeholder = "Sticky 20"
    static let colors = ["yellow", "green", "pink", "purple", "blue", "gray", "charcoal"]

    struct Parsed {
        var fm: [String]
        var body: String
        var tail: String
    }

    static func parse(_ src: String) -> Parsed {
        let text = src.replacingOccurrences(of: "\r\n", with: "\n")
        var fm: [String] = []
        var rest = text
        if text.hasPrefix("---\n") {
            let after = String(text.dropFirst(4))
            if let end = after.range(of: "\n---") {
                let block = String(after[..<end.lowerBound])
                let closeEnd: String.Index
                if let nl = after[end.upperBound...].firstIndex(of: "\n") {
                    closeEnd = after.index(after: nl)
                } else {
                    closeEnd = after.endIndex
                }
                fm = block.isEmpty ? [] : block.components(separatedBy: "\n")
                rest = String(after[closeEnd...])
            }
        }
        var body = rest
        var tail = ""
        if let r = rest.range(of: alStart) {
            body = String(rest[..<r.lowerBound])
            tail = String(rest[r.lowerBound...])
        }
        return Parsed(fm: fm, body: trimEnd(trimChars(body, "\n")), tail: tail.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    static func compose(_ p: Parsed) -> String {
        var s = ""
        if !p.fm.isEmpty {
            s += "---\n" + p.fm.joined(separator: "\n") + "\n---\n\n"
        }
        s += trimEnd(p.body) + "\n"
        if !p.tail.isEmpty { s += "\n" + p.tail + "\n" }
        return s
    }

    static func fmGet(_ fm: [String], _ key: String) -> String? {
        let k = key + ":"
        guard let line = fm.first(where: { $0.hasPrefix(k) }) else { return nil }
        return String(line.dropFirst(k.count)).trimmingCharacters(in: .whitespaces)
    }

    static func fmSet(_ fm: inout [String], _ key: String, _ value: String) {
        let k = key + ":"
        let line = "\(key): \(value)"
        if let i = fm.firstIndex(where: { $0.hasPrefix(k) }) {
            fm[i] = line
            // Drop a YAML block list that belonged to the old value.
            while i + 1 < fm.count && (fm[i + 1].hasPrefix("  ") || fm[i + 1].hasPrefix("- ")) {
                fm.remove(at: i + 1)
            }
        } else {
            fm.append(line)
        }
    }

    static func fmRemove(_ fm: inout [String], _ key: String) {
        let k = key + ":"
        if let i = fm.firstIndex(where: { $0.hasPrefix(k) }) {
            fm.remove(at: i)
            while i < fm.count && (fm[i].hasPrefix("  ") || fm[i].hasPrefix("- ")) { fm.remove(at: i) }
        }
    }

    static func isPinned(_ fm: [String]) -> Bool { fmGet(fm, "pinned") == "true" }

    static func colorOf(_ fm: [String]) -> String {
        if let c = fmGet(fm, "color"), colors.contains(c) { return c }
        return "yellow"
    }

    static func titleOf(_ body: String, fallback: String) -> String {
        for line in body.components(separatedBy: "\n") {
            var t = String(line.trimmingCharacters(in: .whitespaces).drop(while: { "#->* ".contains($0) }))
            for p in ["[ ] ", "[x] ", "[X] "] where t.hasPrefix(p) { t = String(t.dropFirst(p.count)) }
            t = t.replacingOccurrences(of: "**", with: "").replacingOccurrences(of: "~~", with: "")
                .replacingOccurrences(of: "==", with: "").trimmingCharacters(in: .whitespaces)
            if !t.isEmpty { return t }
        }
        var f = fallback
        while f.hasSuffix(".md") { f = String(f.dropLast(3)) }
        return f
    }

    /// A file-name-safe version of a title (same rules as the desktop app).
    static func safeName(_ s: String) -> String {
        let bad = Set("\\/:*?\"<>|#^[]")
        let n = trimChars(String(s.filter { !bad.contains($0) && !$0.unicodeScalars.allSatisfy { CharacterSet.controlCharacters.contains($0) } })
            .trimmingCharacters(in: .whitespaces), ".")
        // At most 60 code points.
        let cut = String(String.UnicodeScalarView(n.unicodeScalars.prefix(60)))
        return trimEndChars(cut.trimmingCharacters(in: .whitespaces), ".")
    }

    private static func stamp(_ format: String, _ date: Date = Date()) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = format
        return f.string(from: date)
    }

    static func now() -> String { stamp("yyyy-MM-dd HH:mm") }

    static func fallbackBaseName() -> String { "Sticky " + stamp("yyyy-MM-dd HHmmss") }

    static func stem(_ id: String) -> String { id.hasSuffix(".md") ? String(id.dropLast(3)) : id }

    /// `base.md`, or `base 2.md`, `base 3.md` … if the name is taken.
    static func uniqueName(_ existing: Set<String>, _ base: String) -> String {
        var name = base + ".md"
        var i = 2
        while existing.contains(name) {
            name = "\(base) \(i).md"
            i += 1
        }
        return name
    }

    /// Frontmatter and body for a brand-new note, like the desktop's `new_note_file`.
    static func newNote(color: String, body: String, ts: String = now()) -> Parsed {
        let c = colors.contains(color) ? color : "yellow"
        return Parsed(fm: ["color: \(c)", "cssclasses: [sticky, sticky-\(c)]", "created: \(ts)", "updated: \(ts)", "tags: [sticky]"],
                      body: body, tail: "")
    }

    /// Applies an edit like the desktop's `save_note`: new body, color, and timestamps.
    static func applySave(_ p: inout Parsed, body: String, color: String?, ts: String = now()) {
        p.body = body
        var c = "yellow"
        if let color, colors.contains(color) { c = color } else if let old = fmGet(p.fm, "color"), colors.contains(old) { c = old }
        fmSet(&p.fm, "color", c)
        fmSet(&p.fm, "cssclasses", "[sticky, sticky-\(c)]")
        if fmGet(p.fm, "created") == nil { fmSet(&p.fm, "created", ts) }
        fmSet(&p.fm, "updated", ts)
        if fmGet(p.fm, "tags") == nil { fmSet(&p.fm, "tags", "[sticky]") }
    }

    static func setPinned(_ p: inout Parsed, _ pinned: Bool) {
        if pinned { fmSet(&p.fm, "pinned", "true") } else { fmRemove(&p.fm, "pinned") }
    }

    /// True when a body has no text besides empty list or checkbox markers.
    static func isEffectivelyEmpty(_ body: String) -> Bool {
        let stripped = body.replacingOccurrences(of: #"(?m)^\s*[-*+] (\[[ xX]\] ?)?"#, with: "", options: .regularExpression)
        return stripped.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private static let taskPattern = #"^(\s*)([-*+]) \[( |x|X)\] ?(.*)$"#

    static func isTask(_ line: String) -> Bool { line.range(of: taskPattern, options: .regularExpression) != nil }

    static func isDone(_ line: String) -> Bool { isTask(line) && !line.contains("[ ]") }

    static func taskText(_ line: String) -> String? {
        guard isTask(line), let r = line.range(of: #"\] ?"#, options: .regularExpression) else { return nil }
        return String(line[r.upperBound...])
    }

    /// Ticks or unticks the task on `line` (0-based body line).
    static func toggleTask(_ body: String, line: Int) -> String {
        var lines = body.components(separatedBy: "\n")
        guard line >= 0, line < lines.count, isTask(lines[line]) else { return body }
        let l = lines[line]
        if let r = l.range(of: "[ ]") {
            lines[line] = l.replacingCharacters(in: r, with: "[x]")
        } else if let r = l.range(of: #"\[[xX]\]"#, options: .regularExpression) {
            lines[line] = l.replacingCharacters(in: r, with: "[ ]")
        }
        return lines.joined(separator: "\n")
    }

    // Kotlin's trim helpers.
    static func trimChars(_ s: String, _ chars: String) -> String {
        let set = Set(chars)
        guard let a = s.firstIndex(where: { !set.contains($0) }) else { return "" }
        let b = s.lastIndex(where: { !set.contains($0) })!
        return String(s[a...b])
    }

    static func trimEnd(_ s: String) -> String {
        guard let b = s.lastIndex(where: { !$0.isWhitespace }) else { return "" }
        return String(s[...b])
    }

    static func trimEndChars(_ s: String, _ chars: String) -> String {
        let set = Set(chars)
        guard let b = s.lastIndex(where: { !set.contains($0) }) else { return "" }
        return String(s[...b])
    }
}
