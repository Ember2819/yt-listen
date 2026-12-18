import UIKit
import UniformTypeIdentifiers

/// Only exchange the user's chosen links. Metadata and playback stay in the main application.
final class ShareViewController: UIViewController {
    private let details = UILabel()
    private let send = UIButton(type: .system)
    private var sharedText = ""

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        let title = UILabel()
        title.text = "Send to Listen"
        title.font = .preferredFont(forTextStyle: .title2)
        details.font = .preferredFont(forTextStyle: .body)
        details.textColor = .secondaryLabel
        details.numberOfLines = 5
        details.text = "Reading link…"
        send.configuration = .filled()
        send.setTitle("Send to Listen", for: .normal)
        send.isEnabled = false
        send.addTarget(self, action: #selector(queueLink), for: .touchUpInside)
        let cancel = UIButton(type: .system)
        cancel.setTitle("Cancel", for: .normal)
        cancel.addTarget(self, action: #selector(close), for: .touchUpInside)
        let stack = UIStackView(arrangedSubviews: [title, details, send, cancel])
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor, constant: 12),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor, constant: -12),
            stack.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor),
            send.heightAnchor.constraint(greaterThanOrEqualToConstant: 46),
        ])
        preferredContentSize = CGSize(width: 360, height: 340)
        Task { await readLinks() }
    }

    private func readLinks() async {
        let items = extensionContext?.inputItems as? [NSExtensionItem] ?? []
        var links: [String] = []
        for item in items {
            for provider in item.attachments ?? [] {
                for type in [UTType.url, .plainText] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
                    let value = try? await provider.loadItem(forTypeIdentifier: type.identifier, options: nil)
                    let text = (value as? URL)?.absoluteString ?? (value as? String)
                    if let text = text, !text.isEmpty {
                        if !links.contains(text) { links.append(text) }
                        break
                    }
                }
            }
        }
        sharedText = links.joined(separator: "\n")
        guard !sharedText.isEmpty, sharedText.utf8.count <= 128 * 1024 else {
            details.text = "Share a YouTube, SoundCloud, Spotify or Pandora link."
            return
        }
        send.isEnabled = true
        details.text = "Open Listen after sending to play or save this music.\n\n" + sharedText
    }

    @objc private func queueLink() {
        guard let inbox = ShareInbox.shared else {
            details.text = "This installation can’t share data with Listen. Paste the link into Search instead."
            send.isEnabled = false
            return
        }
        do {
            try inbox.send(sharedText)
            close()
        } catch {
            details.text = "Couldn’t save this link. Try again or paste it into Search."
        }
    }

    @objc private func close() { extensionContext?.completeRequest(returningItems: nil) }
}
