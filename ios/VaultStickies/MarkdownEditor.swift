import SwiftUI
import UIKit

/// Line-level Markdown editing, shared by the editor's keyboard bar and its
/// key handling. Same rules as Android's `EditorState` and the desktop editor.
enum MdEdit {
    enum Kind { case text, bullet, task, numbered, heading }

    /// A line's Markdown prefix: indent, then `- `, `- [ ] `, `1. ` or `# `.
    struct Prefix {
        var indent: String
        var kind: Kind
        var marker: String // "-", "1", "##"…
        var checked: Bool
        /// Length (UTF-16) of the whole prefix, indent included.
        var length: Int
    }

    private static let re = try! NSRegularExpression(pattern: #"^([ \t]*)(?:([-*+]) \[( |x|X)\] ?|([-*+]) |(\d+)[.)] |(#{1,6}) )?"#)

    static func prefix(_ line: String) -> Prefix {
        let ns = line as NSString
        guard let m = re.firstMatch(in: line, range: NSRange(location: 0, length: ns.length)) else {
            return Prefix(indent: "", kind: .text, marker: "", checked: false, length: 0)
        }
        func g(_ i: Int) -> String? { m.range(at: i).location == NSNotFound ? nil : ns.substring(with: m.range(at: i)) }
        let indent = g(1) ?? ""
        if let mk = g(2) { return Prefix(indent: indent, kind: .task, marker: mk, checked: g(3) != " ", length: m.range.length) }
        if let mk = g(4) { return Prefix(indent: indent, kind: .bullet, marker: mk, checked: false, length: m.range.length) }
        if let n = g(5) { return Prefix(indent: indent, kind: .numbered, marker: n, checked: false, length: m.range.length) }
        if let h = g(6) { return Prefix(indent: "", kind: .heading, marker: h, checked: false, length: m.range.length) }
        return Prefix(indent: indent, kind: .text, marker: "", checked: false, length: indent.utf16.count)
    }

    /// The prefix that continues a list on the next line ("" when the line isn't a list item).
    static func continuation(_ p: Prefix) -> String {
        switch p.kind {
        case .bullet: return p.indent + p.marker + " "
        case .task: return p.indent + p.marker + " [ ] "
        case .numbered: return p.indent + String((Int(p.marker) ?? 0) + 1) + ". "
        default: return ""
        }
    }

    /// The line turned into `kind`, or back into text when it already is one (the bar's list buttons).
    static func toggle(_ line: String, to kind: Kind) -> String {
        let p = prefix(line)
        let content = (line as NSString).substring(from: p.length)
        if p.kind == kind { return content }
        switch kind {
        case .bullet: return p.indent + "- " + content
        case .task: return p.indent + "- [ ] " + content
        case .heading:
            // Cycles # → ## → ### → text.
            if p.kind == .heading { return p.marker.count >= 3 ? content : p.marker + "# " + content }
            return "# " + content
        default: return content
        }
    }

    /// Cycles the heading level of a line: text → # → ## → ### → text.
    static func cycleHeading(_ line: String) -> String {
        let p = prefix(line)
        let content = (line as NSString).substring(from: p.length)
        guard p.kind == .heading else { return "# " + content }
        return p.marker.count >= 3 ? content : p.marker + "# " + content
    }

    /// Indents or outdents a list item by two spaces.
    static func indent(_ line: String, by n: Int) -> String {
        let p = prefix(line)
        guard p.kind == .bullet || p.kind == .task || p.kind == .numbered else { return line }
        let rest = String(line.dropFirst(p.indent.count))
        return String(repeating: " ", count: max(0, p.indent.count + n)) + rest
    }
}

/// Talks to the text view from SwiftUI buttons (the keyboard bar).
@MainActor
final class EditorController: ObservableObject {
    weak var view: MarkdownTextView?

    func toggle(_ kind: MdEdit.Kind) { view?.editLine { MdEdit.toggle($0, to: kind) } }
    func heading() { view?.editLine(MdEdit.cycleHeading) }
    func indent(_ n: Int) { view?.editLine { MdEdit.indent($0, by: n) } }
    func mark(_ m: String) { view?.wrapSelection(m) }
    func divider() { view?.insertDivider() }
    func focus() { view?.becomeFirstResponder() }
}

/// A Markdown text view that styles as you type: headings large and bold,
/// list markers and inline marks faint, done tasks struck through.
final class MarkdownTextView: UITextView, UITextViewDelegate {
    var paper = Paper.of("yellow") { didSet { restyle() } }
    var onText: ((String) -> Void)?
    var onEndEditing: (() -> Void)?
    private static let size: CGFloat = 17

    override init(frame: CGRect, textContainer: NSTextContainer?) {
        super.init(frame: frame, textContainer: textContainer)
        delegate = self
        backgroundColor = .clear
        font = .systemFont(ofSize: Self.size)
        textContainerInset = UIEdgeInsets(top: 12, left: 12, bottom: 40, right: 12)
        autocapitalizationType = .sentences
        smartDashesType = .no // keep "---" a divider
        alwaysBounceVertical = true
        let tap = UITapGestureRecognizer(target: self, action: #selector(tapped(_:)))
        tap.delegate = self
        addGestureRecognizer(tap)
    }

    required init?(coder: NSCoder) { fatalError() }

    // MARK: styling

    func setMarkdown(_ s: String) {
        guard s != text else { return }
        let sel = selectedRange
        text = s
        restyle()
        selectedRange = NSRange(location: min(sel.location, (s as NSString).length), length: 0)
    }

    func restyle() {
        let ink = UIColor(paper.ink), faint = UIColor(paper.faint)
        let base: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: Self.size), .foregroundColor: ink]
        let ns = text as NSString
        let storage = textStorage
        storage.beginEditing()
        storage.setAttributes(base, range: NSRange(location: 0, length: ns.length))
        var at = 0
        for line in text.components(separatedBy: "\n") {
            let len = (line as NSString).length
            let p = MdEdit.prefix(line)
            let markerRange = NSRange(location: at + p.indent.utf16.count, length: p.length - p.indent.utf16.count)
            switch p.kind {
            case .heading:
                let size: CGFloat = p.marker.count == 1 ? 24 : p.marker.count == 2 ? 21 : 19
                storage.addAttribute(.font, value: UIFont.systemFont(ofSize: size, weight: .bold), range: NSRange(location: at, length: len))
                storage.addAttribute(.foregroundColor, value: faint, range: markerRange)
            case .task, .bullet, .numbered:
                storage.addAttribute(.foregroundColor, value: faint, range: markerRange)
                if p.kind == .task && p.checked {
                    let r = NSRange(location: at + p.length, length: len - p.length)
                    storage.addAttributes([.strikethroughStyle: NSUnderlineStyle.single.rawValue, .foregroundColor: faint], range: r)
                }
            case .text:
                if line.range(of: #"^\s*(---|\*\*\*|___)\s*$"#, options: .regularExpression) != nil {
                    storage.addAttribute(.foregroundColor, value: faint, range: NSRange(location: at, length: len))
                }
            }
            for sp in InlineMd.spans(line) {
                let vis = NSRange(location: at + sp.visible.location, length: sp.visible.length)
                let whole = NSRange(location: at + sp.whole.location, length: sp.whole.length)
                storage.addAttribute(.foregroundColor, value: faint, range: whole)
                storage.addAttribute(.foregroundColor, value: ink, range: vis)
                let current = storage.attribute(.font, at: vis.location, effectiveRange: nil) as? UIFont ?? UIFont.systemFont(ofSize: Self.size)
                switch sp.mark {
                case .bold: storage.addAttribute(.font, value: current.with(.traitBold), range: vis)
                case .italic: storage.addAttribute(.font, value: current.with(.traitItalic), range: vis)
                case .strike: storage.addAttribute(.strikethroughStyle, value: NSUnderlineStyle.single.rawValue, range: vis)
                case .highlight: storage.addAttributes([.backgroundColor: UIColor(red: 1, green: 0.88, blue: 0.4, alpha: 1), .foregroundColor: UIColor(white: 0.13, alpha: 1)], range: vis)
                case .code: storage.addAttributes([.font: UIFont.monospacedSystemFont(ofSize: Self.size - 1, weight: .regular), .backgroundColor: ink.withAlphaComponent(0.08)], range: vis)
                case .wiki: storage.addAttributes([.foregroundColor: UIColor(red: 0.36, green: 0.25, blue: 0.69, alpha: 1), .underlineStyle: NSUnderlineStyle.single.rawValue], range: vis)
                case .link: storage.addAttributes([.foregroundColor: UIColor(red: 0.1, green: 0.37, blue: 0.71, alpha: 1), .underlineStyle: NSUnderlineStyle.single.rawValue], range: vis)
                }
            }
            at += len + 1
        }
        storage.endEditing()
        typingAttributes = base
    }

    // MARK: editing helpers

    private func lineRange(at loc: Int) -> NSRange {
        (text as NSString).lineRange(for: NSRange(location: min(loc, (text as NSString).length), length: 0))
    }

    /// The line's range without its newline.
    private func lineBody(_ r: NSRange) -> NSRange {
        let s = (text as NSString).substring(with: r)
        return s.hasSuffix("\n") ? NSRange(location: r.location, length: r.length - 1) : r
    }

    private func replace(_ r: NSRange, with s: String, cursor: Int) {
        textStorage.replaceCharacters(in: r, with: s)
        restyle()
        selectedRange = NSRange(location: max(0, min(cursor, (text as NSString).length)), length: 0)
        onText?(text)
    }

    /// Rewrites the line under the cursor, keeping the cursor at the same place in its text.
    func editLine(_ f: (String) -> String) {
        let r = lineBody(lineRange(at: selectedRange.location))
        let old = (text as NSString).substring(with: r)
        let new = f(old)
        let offset = selectedRange.location - r.location
        let oldP = MdEdit.prefix(old).length, newP = MdEdit.prefix(new).length
        let cursor = r.location + max(newP, min((new as NSString).length, offset - oldP + newP))
        replace(r, with: new, cursor: cursor)
        if !isFirstResponder { becomeFirstResponder() }
    }

    /// Bold and the like: wraps the selection, or unwraps it when already marked.
    func wrapSelection(_ m: String) {
        let ns = text as NSString
        let r = selectedRange
        let n = (m as NSString).length
        if r.location >= n, r.location + r.length + n <= ns.length,
           ns.substring(with: NSRange(location: r.location - n, length: n)) == m,
           ns.substring(with: NSRange(location: r.location + r.length, length: n)) == m {
            let inner = ns.substring(with: r)
            replace(NSRange(location: r.location - n, length: r.length + 2 * n), with: inner, cursor: r.location - n + r.length)
            selectedRange = NSRange(location: r.location - n, length: r.length)
            return
        }
        replace(r, with: m + ns.substring(with: r) + m, cursor: r.location + n + r.length)
        if r.length > 0 { selectedRange = NSRange(location: r.location + n, length: r.length) }
    }

    func insertDivider() {
        let r = lineBody(lineRange(at: selectedRange.location))
        let line = (text as NSString).substring(with: r)
        if line.trimmingCharacters(in: .whitespaces).isEmpty {
            replace(r, with: "---\n", cursor: r.location + 4)
        } else {
            let end = r.location + r.length
            replace(NSRange(location: end, length: 0), with: "\n---\n", cursor: end + 5)
        }
    }

    // MARK: keys

    func textView(_ tv: UITextView, shouldChangeTextIn range: NSRange, replacementText s: String) -> Bool {
        let ns = text as NSString
        let lr = lineBody(lineRange(at: range.location))
        let line = ns.substring(with: lr)
        let p = MdEdit.prefix(line)
        let before = range.location - lr.location

        if s == "\n" && range.length == 0 && p.kind != .text && p.kind != .heading {
            let content = line.utf16.count - p.length
            if content == 0 || line.trimmingCharacters(in: .whitespaces) == MdEdit.continuation(p).trimmingCharacters(in: .whitespaces) {
                // Return on an empty item ends the list.
                replace(lr, with: "", cursor: lr.location)
                return false
            }
            if before >= p.length {
                let cont = MdEdit.continuation(p)
                replace(range, with: "\n" + cont, cursor: range.location + 1 + (cont as NSString).length)
                return false
            }
        }
        // The first Backspace after a checkbox, bullet or heading marker removes the marker, like Keep.
        if s.isEmpty && range.length == 1 && selectedRange.length == 0 && p.kind != .text && before + 1 == p.length {
            replace(NSRange(location: lr.location, length: p.length), with: "", cursor: lr.location)
            return false
        }
        // "[] " or "[ ] " at the start of a line makes a checkbox.
        if s == " " && range.length == 0 {
            let head = ns.substring(with: NSRange(location: lr.location, length: before)).trimmingCharacters(in: .whitespaces)
            if head == "[]" || head == "[ ]" || head == "- []" {
                let indent = String(line.prefix { $0 == " " })
                replace(NSRange(location: lr.location, length: before), with: indent + "- [ ] ", cursor: lr.location + indent.count + 6)
                return false
            }
        }
        return true
    }

    func textViewDidEndEditing(_ tv: UITextView) { onEndEditing?() }

    func textViewDidChange(_ tv: UITextView) {
        restyle()
        onText?(text)
    }

    // MARK: tapping a checkbox

    @objc private func tapped(_ g: UITapGestureRecognizer) {
        let pt = g.location(in: self)
        guard let pos = closestPosition(to: pt) else { return }
        let i = offset(from: beginningOfDocument, to: pos)
        let lr = lineBody(lineRange(at: i))
        let line = (text as NSString).substring(with: lr)
        let p = MdEdit.prefix(line)
        guard p.kind == .task else { return }
        let box = (line as NSString).range(of: p.checked ? "[x]" : "[ ]", options: .caseInsensitive)
        guard box.location != NSNotFound,
              let from = position(from: beginningOfDocument, offset: lr.location),
              let to = position(from: beginningOfDocument, offset: lr.location + box.location + box.length),
              let range = textRange(from: from, to: to) else { return }
        // Only a tap on the "- [ ]" marker itself ticks; a tap on the words
        // just puts the cursor there.
        let r = firstRect(for: range).insetBy(dx: -4, dy: -4)
        guard r.contains(pt) else { return }
        let cursor = selectedRange.location
        replace(NSRange(location: lr.location + box.location, length: 3), with: p.checked ? "[ ]" : "[x]", cursor: cursor)
    }
}

extension MarkdownTextView: UIGestureRecognizerDelegate {
    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
}

private extension UIFont {
    func with(_ trait: UIFontDescriptor.SymbolicTraits) -> UIFont {
        guard let d = fontDescriptor.withSymbolicTraits(fontDescriptor.symbolicTraits.union(trait)) else { return self }
        return UIFont(descriptor: d, size: pointSize)
    }
}

/// The text view in SwiftUI, with a formatting bar above the keyboard.
struct MarkdownEditor: UIViewRepresentable {
    @Binding var text: String
    let paper: Paper
    let controller: EditorController
    var focus = false
    /// The line to put the cursor at the end of when it opens (nil: the end).
    var startLine: Int?
    /// Called when the keyboard goes away.
    var onEndEditing: (() -> Void)?

    func makeUIView(context: Context) -> MarkdownTextView {
        let v = MarkdownTextView()
        v.paper = paper
        v.setMarkdown(text)
        v.onText = { t in if t != text { text = t } }
        v.onEndEditing = onEndEditing
        v.inputAccessoryView = formatBar(context.coordinator)
        controller.view = v
        if focus {
            let lines = text.components(separatedBy: "\n")
            let end = startLine.map { n in lines.prefix(min(n + 1, lines.count)).reduce(0) { $0 + ($1 as NSString).length + 1 } - 1 }
            let at = max(0, min(end ?? (text as NSString).length, (text as NSString).length))
            DispatchQueue.main.async {
                v.becomeFirstResponder()
                v.selectedRange = NSRange(location: at, length: 0)
                v.scrollRangeToVisible(v.selectedRange)
            }
        }
        return v
    }

    func updateUIView(_ v: MarkdownTextView, context: Context) {
        v.onText = { t in if t != text { text = t } }
        v.onEndEditing = onEndEditing
        if v.paper.paper != paper.paper { v.paper = paper }
        if v.text != text { v.setMarkdown(text) }
        controller.view = v
    }

    func makeCoordinator() -> Coordinator { Coordinator(controller) }

    final class Coordinator: NSObject {
        let c: EditorController
        init(_ c: EditorController) { self.c = c }
        @MainActor @objc func bullet() { c.toggle(.bullet) }
        @MainActor @objc func task() { c.toggle(.task) }
        @MainActor @objc func heading() { c.heading() }
        @MainActor @objc func outdent() { c.indent(-2) }
        @MainActor @objc func indent() { c.indent(2) }
        @MainActor @objc func bold() { c.mark("**") }
        @MainActor @objc func divider() { c.divider() }
        @MainActor @objc func done() { c.view?.resignFirstResponder() }
    }

    private func formatBar(_ co: Coordinator) -> UIToolbar {
        let bar = UIToolbar(frame: CGRect(x: 0, y: 0, width: 320, height: 44))
        func item(_ symbol: String, _ label: String, _ sel: Selector) -> UIBarButtonItem {
            let b = UIBarButtonItem(image: UIImage(systemName: symbol), style: .plain, target: co, action: sel)
            b.accessibilityLabel = label
            return b
        }
        let gap = UIBarButtonItem(barButtonSystemItem: .flexibleSpace, target: nil, action: nil)
        bar.items = [
            item("list.bullet", "Bulleted list", #selector(Coordinator.bullet)), gap,
            item("checklist", "Checklist", #selector(Coordinator.task)), gap,
            item("textformat.size", "Heading", #selector(Coordinator.heading)), gap,
            item("decrease.indent", "Outdent", #selector(Coordinator.outdent)), gap,
            item("increase.indent", "Indent", #selector(Coordinator.indent)), gap,
            item("bold", "Bold", #selector(Coordinator.bold)), gap,
            item("minus", "Divider", #selector(Coordinator.divider)), gap,
            item("keyboard.chevron.compact.down", "Hide keyboard", #selector(Coordinator.done)),
        ]
        bar.tintColor = UIColor(Theme.accent)
        bar.sizeToFit()
        return bar
    }
}
