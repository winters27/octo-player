import OctoKit
import SafariServices
import SwiftUI
import UIKit

struct CrashReportsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var records: [CrashRecord] = []
    @State private var opened: CrashRecord?

    private let host = CrashCollectorHost.shared

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    if records.isEmpty {
                        NoteRow(CrashWords.empty)
                    } else {
                        SettingsGroup(title: nil) {
                            ForEach(records, id: \.report.id) { record in
                                ActionRow(nil, title: record.report.title, helper: Self.stateLine(record), chevron: true) { opened = record }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
            }
            .navigationTitle(CrashWords.listTitle)
            .navigationBarTitleDisplayMode(.large)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .navigationDestination(item: $opened) { record in
                CrashReportDetail(record: record) {
                    reload()
                    opened = nil
                }
            }
            .onAppear(perform: reload)
        }
    }

    private func reload() { records = host.store.list() }

    static func stateLine(_ record: CrashRecord) -> String {
        CrashWords.state(record, label: record.serverId.flatMap { CrashServers.facts(forId: $0)?.label } ?? "")
    }
}

extension CrashRecord: Hashable {
    public func hash(into hasher: inout Hasher) { hasher.combine(report.id) }
}

struct CrashReportDetail: View {
    let record: CrashRecord
    let done: () -> Void
    @State private var confirmRemove = false
    @State private var safari: URL?
    @State private var shared: URL?
    @State private var note: String?
    @State private var sending = false
    @State private var existing: ExistingIssue?
    @State private var lookingUp = false

    private var draft: Draft { IssueDraft.build(CrashReports.draftInput(record.report, log: record.report.details)) }

    private var sendLabel: String? {
        guard CrashSwitch.isOn, let id = record.serverId, let facts = CrashServers.facts(forId: id), !CrashRules.kept(facts, switchOn: true),
              record.state != .sent else { return nil }
        return CrashWords.send(to: facts.label)
    }

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 4) {
                Text(record.report.title).font(.headline)
                Text(note ?? CrashReportsView.stateLine(record)).font(.subheadline).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.bottom, 8)
            DetailsTextView(text: record.report.details, inset: 12).padding(.horizontal, 16)
        }
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) { footer }
        .sheet(item: $safari) { SafariView(url: $0) }
        .sheet(item: $shared) { ShareSheet(url: $0) }
        .alert(CrashWords.reportOnGitHub, isPresented: Binding(get: { existing != nil }, set: { if !$0 { existing = nil } }), presenting: existing) { issue in
            Button(CrashWords.openIssue(issue.number)) { safari = issue.url }
            Button("Cancel", role: .cancel) {}
        } message: { issue in
            Text(CrashWords.already(issue.number))
        }
        .confirmationDialog(CrashWords.removeConfirm, isPresented: $confirmRemove, titleVisibility: .visible) {
            Button(CrashWords.remove, role: .destructive) {
                CrashCollectorHost.shared.store.remove(record.report.id)
                done()
            }
        }
    }

    private var footer: some View {
        VStack(spacing: 10) {
            Button { reportOnGitHub() } label: { Text(CrashWords.reportOnGitHub).frame(maxWidth: .infinity) }
                .disabled(lookingUp)
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
            HStack(spacing: 8) {
                Button(CrashWords.copyDetails) { _ = copy(draft.clipboard) }
                Button(CrashWords.shareLog) { shareLog() }
                if let label = sendLabel {
                    Button(label) { sendNow() }.disabled(sending)
                }
                Button(CrashWords.remove, role: .destructive) { confirmRemove = true }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .font(.footnote)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    /// Puts `text` on the clipboard; false when the clipboard holds nothing afterward.
    private func copy(_ text: String) -> Bool {
        UIPasteboard.general.string = text
        note = CrashWords.copied
        return UIPasteboard.general.hasStrings
    }

    private func open(_ address: String) { safari = URL(string: address) }

    /// The link flow only, no token: copy first, one unauthenticated lookup with a 3 s limit, then Safari. An existing issue first shows its
    /// instruction and Open #n; a failed lookup is the same as none.
    private func reportOnGitHub() {
        let copied = copy(draft.clipboard)
        lookingUp = true
        Task {
            let found = await GitHubIssues.lookup(signature: record.report.signature, repo: draft.repo)
            lookingUp = false
            switch found {
            case .open(let n, let url), .comment(let n, let url):
                if let link = URL(string: url) { existing = ExistingIssue(number: n, url: link) } else { open(copied ? draft.url : draft.urlNoCopy) }
            case .looksLike(let n):
                open(IssueDraft.looksLikeUrl(draft, number: String(n), copyFailed: !copied))
            case .none:
                open(copied ? draft.url : draft.urlNoCopy)
            }
        }
    }

    private func shareLog() {
        let name = DiagnosticsFiles.crashPrefix + String(record.report.id.prefix(8)) + ".txt"
        let url = FileManager.default.temporaryDirectory.appending(path: name)
        if (try? Data(record.report.details.utf8).write(to: url, options: .atomic)) != nil { shared = url }
    }

    private func sendNow() {
        sending = true
        Task {
            _ = await CrashCollectorHost.shared.send.sendNow(record.report.id)
            sending = false
            done()
        }
    }
}

private struct ExistingIssue: Identifiable {
    let number: Int64
    let url: URL
    var id: Int64 { number }
}

private struct SafariView: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> SFSafariViewController { SFSafariViewController(url: url) }
    func updateUIViewController(_ controller: SFSafariViewController, context: Context) {}
}

private struct ShareSheet: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: [url], applicationActivities: nil) }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

extension URL: @retroactive Identifiable {
    public var id: String { absoluteString }
}
