import LinkPresentation
import SwiftUI

/// One rendered line of a note body (Android's `MdLine`, the desktop's `render`).
enum MdLine: Equatable {
    case task(index: Int, indent: Int, done: Bool, text: String)
    case bullet(index: Int, indent: Int, text: String)
    case numbered(index: Int, number: String, text: String)
    case heading(index: Int, level: Int, text: String)
    case link(index: Int, title: String, url: String)
    case rule(index: Int)
    case blank(index: Int)
    case text(index: Int, text: String)

    var isBlank: Bool { if case .blank = self { return true } else { return false } }

    /// The line's number in the note body.
    var index: Int {
        switch self {
        case let .task(i, _, _, _), let .bullet(i, _, _), let .numbered(i, _, _), let .heading(i, _, _), let .link(i, _, _): return i
        case let .rule(i), let .blank(i), let .text(i, _): return i
        }
    }

    /// For showing a note: in each run of checklist items, ticked items go
    /// after the ones still to do, like Google Keep. An item keeps the lines
    /// nested under it. Only the display changes; the file keeps its order,
    /// and each line keeps its index, so ticking still finds the right line.
    static func doneLast(_ lines: [MdLine]) -> [MdLine] {
        var out: [MdLine] = []
        var i = 0
        while i < lines.count {
            guard case let .task(_, base, _, _) = lines[i] else { out.append(lines[i]); i += 1; continue }
            // A run: items at this indent, each with the deeper lines under it.
            var todo: [[MdLine]] = [], done: [[MdLine]] = []
            while i < lines.count, case let .task(_, indent, isDone, _) = lines[i], indent == base {
                var item = [lines[i]]
                i += 1
                while i < lines.count, let d = nestedIndent(lines[i]), d > base { item.append(lines[i]); i += 1 }
                if isDone { done.append(item) } else { todo.append(item) }
            }
            out += (todo + done).flatMap { $0 }
        }
        return out
    }

    private static func nestedIndent(_ l: MdLine) -> Int? {
        switch l {
        case let .task(_, indent, _, _), let .bullet(_, indent, _): return indent
        default: return nil
        }
    }

    static let taskLine = try! NSRegularExpression(pattern: #"^(\s*)([-*+]) \[( |x|X)\] ?(.*)$"#)
    static let bulletLine = try! NSRegularExpression(pattern: #"^(\s*)([-*+]) (.*)$"#)
    static let numberedLine = try! NSRegularExpression(pattern: #"^\s*(\d+)[.)] (.*)$"#)
    static let headingLine = try! NSRegularExpression(pattern: #"^(#{1,6}) (.*)$"#)
    static let ruleLine = try! NSRegularExpression(pattern: #"^\s*(---|\*\*\*|___)\s*$"#)
    static let linkLine = try! NSRegularExpression(pattern: #"^\s*(?:\[([^\]]+)]\((https?://[^)\s]+)\)|<?(https?://[^\s>]+)>?)\s*$"#)

    /// Splits a body into lines, the way the desktop and Android render it.
    static func parse(_ body: String) -> [MdLine] {
        body.components(separatedBy: "\n").enumerated().map { i, ln in
            if let g = groups(taskLine, ln) { return .task(index: i, indent: g[1].count, done: g[3] != " ", text: g[4]) }
            if let g = groups(bulletLine, ln) { return .bullet(index: i, indent: g[1].count, text: g[3]) }
            if let g = groups(numberedLine, ln) { return .numbered(index: i, number: g[1], text: g[2]) }
            if let g = groups(linkLine, ln) { return .link(index: i, title: g[1], url: g[2].isEmpty ? g[3] : g[2]) }
            if let g = groups(headingLine, ln) { return .heading(index: i, level: g[1].count, text: g[2]) }
            if groups(ruleLine, ln) != nil { return .rule(index: i) }
            if ln.trimmingCharacters(in: .whitespaces).isEmpty { return .blank(index: i) }
            return .text(index: i, text: ln)
        }
    }

    /// The capture groups of a whole-line match ("" for a group that didn't take part).
    static func groups(_ re: NSRegularExpression, _ s: String) -> [String]? {
        let ns = s as NSString
        guard let m = re.firstMatch(in: s, range: NSRange(location: 0, length: ns.length)), m.range.length == ns.length else { return nil }
        return (0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : ns.substring(with: m.range(at: $0)) }
    }
}

func hostOf(_ url: String) -> String {
    var s = url
    if let r = s.range(of: "://") { s = String(s[r.upperBound...]) }
    s = String(s.prefix { $0 != "/" && $0 != "?" })
    return s.hasPrefix("www.") ? String(s.dropFirst(4)) : s
}

/// Inline marks, as the desktop renders them: `**b**`, `__b__`, `==hl==`,
/// `~~s~~`, `` `code` ``, `[[target|alias]]`, `[text](url)`, `*italic*`.
enum InlineMd {
    static let pattern = try! NSRegularExpression(
        pattern: #"\*\*(.+?)\*\*|__(.+?)__|==(.+?)==|~~(.+?)~~|`([^`]+)`|\[\[([^\]|]+)(?:\|([^\]]+))?]]|\[([^\]]+)]\((https?:[^)\s]+)\)|(?<![*\w])\*([^*\s](?:[^*]*?[^*\s])?)\*(?![*\w])"#)

    enum Mark { case bold, highlight, strike, code, wiki, link(String), italic }

    struct Span {
        let whole: NSRange
        let visible: NSRange
        let mark: Mark
    }

    static func spans(_ s: String) -> [Span] {
        let ns = s as NSString
        return pattern.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { m in
            func r(_ i: Int) -> NSRange? { m.range(at: i).location == NSNotFound ? nil : m.range(at: i) }
            let mark: Mark
            let vis: NSRange
            if let v = r(1) ?? r(2) { mark = .bold; vis = v }
            else if let v = r(3) { mark = .highlight; vis = v }
            else if let v = r(4) { mark = .strike; vis = v }
            else if let v = r(5) { mark = .code; vis = v }
            else if let t = r(6) { mark = .wiki; vis = r(7) ?? t }
            else if let v = r(8) { mark = .link(r(9).map { ns.substring(with: $0) } ?? ""); vis = v }
            else { mark = .italic; vis = r(10) ?? m.range }
            return Span(whole: m.range, visible: vis, mark: mark)
        }
    }

    /// Inline Markdown with the markers hidden, for cards and the preview.
    static func attributed(_ text: String, ink: Color) -> AttributedString {
        let ns = text as NSString
        var out = AttributedString()
        var at = 0
        for sp in spans(text) {
            out += AttributedString(ns.substring(with: NSRange(location: at, length: sp.whole.location - at)))
            var piece = AttributedString(ns.substring(with: sp.visible))
            switch sp.mark {
            case .bold: piece.font = .body.bold()
            case .italic: piece.font = .body.italic()
            case .strike: piece.strikethroughStyle = .single
            case .highlight: piece.backgroundColor = Color(hex: 0xFFE066); piece.foregroundColor = Color(hex: 0x202124)
            case .code: piece.font = .system(.body, design: .monospaced); piece.backgroundColor = ink.opacity(0.08)
            case .wiki: piece.foregroundColor = Color(hex: 0x5B3FB0); piece.underlineStyle = .single
            case .link(let url): piece.foregroundColor = Color(hex: 0x1A5FB4); piece.underlineStyle = .single; piece.link = URL(string: url)
            }
            out += piece
            at = sp.whole.location + sp.whole.length
        }
        out += AttributedString(ns.substring(from: at))
        return out
    }
}

/// One Markdown line, for cards (`compact`) and the editor's preview.
struct MdLineView: View {
    let line: MdLine
    let paper: Paper
    let compact: Bool
    var onToggle: ((Int) -> Void)?

    private var size: CGFloat { compact ? 14 : 17 }

    var body: some View {
        switch line {
        case let .task(i, indent, done, text):
            // Only the box ticks the item; a tap on the words opens the note
            // (on the board) or edits it (in the preview), as on Android.
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Button { onToggle?(i) } label: {
                    Image(systemName: done ? "checkmark.square.fill" : "square")
                        .foregroundStyle(paper.faint)
                        .padding(.vertical, 2).padding(.trailing, 2)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(onToggle == nil)
                .accessibilityLabel(done ? "Mark not done" : "Mark done")
                Text(InlineMd.attributed(text, ink: paper.ink))
                    .strikethrough(done)
                    .foregroundStyle(done ? paper.faint : paper.ink)
                    .multilineTextAlignment(.leading)
                    .accessibilityLabel((done ? "Done: " : "Not done: ") + text)
                Spacer(minLength: 0)
            }
            .font(.system(size: size))
            .padding(.leading, CGFloat(indent) * 6)
        case let .bullet(_, indent, text):
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("•")
                Text(InlineMd.attributed(text, ink: paper.ink))
            }
            .font(.system(size: size)).foregroundStyle(paper.ink)
            .padding(.leading, CGFloat(indent) * 6)
        case let .numbered(_, number, text):
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("\(number).")
                Text(InlineMd.attributed(text, ink: paper.ink))
            }
            .font(.system(size: size)).foregroundStyle(paper.ink)
        case let .heading(_, level, text):
            Text(InlineMd.attributed(text, ink: paper.ink))
                .font(.system(size: level == 1 ? (compact ? 17 : 22) : level == 2 ? (compact ? 16 : 19) : size, weight: .bold))
                .foregroundStyle(paper.ink)
                .padding(.top, 2)
        case let .link(_, title, url):
            LinkCard(url: url, title: title, paper: paper, compact: compact)
        case .rule:
            Divider().overlay(paper.faint.opacity(0.3)).padding(.vertical, 4)
        case .blank:
            Spacer().frame(height: 6)
        case let .text(_, text):
            Text(InlineMd.attributed(text, ink: paper.ink))
                .font(.system(size: size)).foregroundStyle(paper.ink)
        }
    }
}

/// A link on its own line, shown as a preview card like on Android and the
/// desktop. Cards use a small row; the preview uses Apple's rich link view.
struct LinkCard: View {
    let url: String
    let title: String
    let paper: Paper
    let compact: Bool
    @StateObject private var meta = LinkMeta()

    var body: some View {
        Group {
            if !compact, let m = meta.metadata {
                RichLinkView(metadata: m).frame(minHeight: 60)
            } else {
                Link(destination: URL(string: url) ?? URL(string: "https://example.com")!) {
                    HStack(spacing: 8) {
                        Image(systemName: "link").foregroundStyle(paper.faint)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(title.isEmpty ? (meta.metadata?.title ?? hostOf(url)) : title)
                                .font(.system(size: compact ? 13 : 15, weight: .medium)).lineLimit(2)
                            Text(hostOf(url)).font(.system(size: 11)).foregroundStyle(paper.faint).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                    }
                    .foregroundStyle(paper.ink)
                    .padding(8)
                    .background(paper.bar.opacity(0.6), in: RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
            }
        }
        .task(id: url) { await meta.load(url) }
    }
}

/// Fetches and caches a page's title and image for link cards.
@MainActor
final class LinkMeta: ObservableObject {
    @Published var metadata: LPLinkMetadata?
    private static var cache: [String: LPLinkMetadata] = [:]

    func load(_ url: String) async {
        if let m = Self.cache[url] { metadata = m; return }
        guard let u = URL(string: url) else { return }
        let p = LPMetadataProvider()
        p.timeout = 10
        if let m = try? await p.startFetchingMetadata(for: u) {
            Self.cache[url] = m
            metadata = m
        }
    }
}

struct RichLinkView: UIViewRepresentable {
    let metadata: LPLinkMetadata
    func makeUIView(context: Context) -> LPLinkView { LPLinkView(metadata: metadata) }
    func updateUIView(_ v: LPLinkView, context: Context) { v.metadata = metadata }
}
