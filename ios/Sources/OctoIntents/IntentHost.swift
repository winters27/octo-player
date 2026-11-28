import Foundation
import OctoSystem

/// What the app does for the intents. The app hands one to `OctoIntentHost` as it starts; an
/// intent run where there is none (a widget's own process) does nothing.
@MainActor
public protocol OctoIntentHandling: AnyObject {
    /// Carries out a widget button or a quick play start. Answers the words to say when there
    /// was nothing to play.
    func run(_ command: WidgetCommand) async -> String?
    /// Plays what the words name by the voice rules; nil or empty words shuffle everything.
    func playMusic(_ text: String?) async -> String?
    /// Plays one library item.
    func play(_ item: MusicItemRef) async -> String?
    /// Starts radio from one library item.
    func startRadio(_ item: MusicItemRef) async -> String?
    /// Library items whose names hold the words.
    func find(_ text: String) async -> [MusicItemRef]
    /// The items Siri should know by name.
    func suggestions() async -> [MusicItemRef]
    /// The items with these ids, those still in the library.
    func items(_ ids: [String]) async -> [MusicItemRef]
}

/// Where the intents reach the app.
@MainActor
public enum OctoIntentHost {
    public static weak var handler: (any OctoIntentHandling)?
    /// The app's own wait, set as it starts: a few seconds at most for its parts, answering how
    /// ready it is then. The widgets' process, which runs no app, sets none.
    public static var waitForApp: (@MainActor () async -> AppReadiness)?

    /// The handler: through the app's own wait when it set one, else waiting up to three seconds
    /// for an app started for the intent to be ready.
    static func ready() async -> (any OctoIntentHandling)? {
        if let waitForApp = Self.waitForApp {
            _ = await waitForApp()
            return handler
        }
        var waits = 0
        while handler == nil && waits < 30 {
            try? await Task.sleep(for: .milliseconds(100))
            waits += 1
        }
        return handler
    }

    /// What a play intent reaches: the handler; once the app's own wait ended with none, the
    /// words for why; with no app at all, nothing.
    private enum Reach {
        case handler(any OctoIntentHandling)
        case words(String)
        case noApp
    }

    private static func reach() async -> Reach {
        guard let waitForApp = Self.waitForApp else {
            guard let handler = await ready() else { return .noApp }
            return .handler(handler)
        }
        let readiness = await waitForApp()
        if let handler = Self.handler { return .handler(handler) }
        return .words(words(for: readiness))
    }

    /// The words a play intent says when the app's wait ended with no handler.
    static func words(for readiness: AppReadiness) -> String { readiness.words }

    static func run(_ command: WidgetCommand) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.run(command)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func playMusic(_ text: String?) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.playMusic(text)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func play(_ item: MusicItemRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.play(item)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func startRadio(_ item: MusicItemRef) async -> String? {
        switch await reach() {
        case .handler(let handler): return await handler.startRadio(item)
        case .words(let words): return words
        case .noApp: return nil
        }
    }

    static func find(_ text: String) async -> [MusicItemRef] { await ready()?.find(text) ?? [] }
    static func suggestions() async -> [MusicItemRef] { await ready()?.suggestions() ?? [] }
    static func items(_ ids: [String]) async -> [MusicItemRef] { await ready()?.items(ids) ?? [] }
}

/// Nothing to play: the words Siri says instead.
struct NothingToPlay: Error, CustomLocalizedStringResourceConvertible {
    let words: String

    var localizedStringResource: LocalizedStringResource { LocalizedStringResource(stringLiteral: words) }
}
