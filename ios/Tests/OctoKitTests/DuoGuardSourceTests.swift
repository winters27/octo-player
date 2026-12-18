import Foundation
import Testing

/// Permanent source guards enforcing iPhone Duo, iPad and native iOS 26 navigation invariants.
@Suite struct DuoGuardSourceTests {
    private static var iosRoot: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
    }

    /// Strips `//` line comments and `/* ... */` block comments so doc notes never false-positive.
    private static func stripComments(_ code: String) -> String {
        var out = ""
        out.reserveCapacity(code.count)
        let chars = Array(code)
        var i = 0
        while i < chars.count {
            if i + 1 < chars.count && chars[i] == "/" && chars[i + 1] == "/" {
                while i < chars.count && chars[i] != "\n" { i += 1 }
            } else if i + 1 < chars.count && chars[i] == "/" && chars[i + 1] == "*" {
                i += 2
                while i + 1 < chars.count && !(chars[i] == "*" && chars[i + 1] == "/") { i += 1 }
                i = min(chars.count, i + 2)
            } else {
                out.append(chars[i])
                i += 1
            }
        }
        return out
    }

    private static func allSwiftSources() throws -> [(path: String, code: String)] {
        let sourcesRoot = iosRoot.appendingPathComponent("Sources")
        guard let enumerator = FileManager.default.enumerator(
            at: sourcesRoot,
            includingPropertiesForKeys: nil,
            options: [.skipsHiddenFiles]
        ) else {
            return []
        }
        var results: [(String, String)] = []
        for case let url as URL in enumerator where url.pathExtension == "swift" {
            let relative = url.path.replacingOccurrences(of: sourcesRoot.path + "/", with: "")
            let code = try String(contentsOf: url, encoding: .utf8)
            results.append((relative, code))
        }
        return results
    }

    @Test func zeroUIScreenMainOrDeviceIdiomLayoutChecksAcrossAllSources() throws {
        let sources = try Self.allSwiftSources()
        #expect(!sources.isEmpty)
        for file in sources {
            let stripped = Self.stripComments(file.code)
            #expect(!stripped.contains("UIScreen.main"), "\(file.path) reads UIScreen.main")
            if file.path.hasPrefix("Octo/") {
                #expect(!stripped.contains("userInterfaceIdiom"), "\(file.path) branches on userInterfaceIdiom instead of measured geometry")
                #expect(!stripped.contains("isPad"), "\(file.path) checks isPad instead of measured geometry")
            }
        }
    }

    @Test func nowPlayingAndRemotePlayerUseSingleStableAnyLayoutTree() throws {
        let nowPlaying = try MemorySourceTests.code("Octo/Player/NowPlayingView.swift")
        #expect(nowPlaying.contains("AnyLayout(HStackLayout("))
        #expect(nowPlaying.contains("AnyLayout(VStackLayout("))
        #expect(nowPlaying.contains("PlayerSplitLayout.resolve("))
        #expect(!nowPlaying.contains("sidewaysLayout("))
        #expect(!nowPlaying.contains("uprightLayout("))
        #expect(nowPlaying.contains("entrance.closing = false"))

        let connect = try MemorySourceTests.code("Octo/Player/ConnectViews.swift")
        #expect(connect.contains("AnyLayout(HStackLayout("))
        #expect(connect.contains("AnyLayout(VStackLayout("))
        #expect(connect.contains("PlayerSplitLayout.resolve("))
    }

    @Test func ios27ApisAreGatedWithAvailabilityChecks() throws {
        let adaptive = try MemorySourceTests.code("Octo/Design/AdaptiveChrome.swift")
        #expect(adaptive.contains("#available(iOS 27.1, *)"))
        #expect(adaptive.contains("reservedRegions(kind: .division, options: .includeInactive)"))

        let pageFrame = try MemorySourceTests.code("Octo/Shell/PageFrame.swift")
        #expect(pageFrame.contains("#available(iOS 27.1, *)"))
        #expect(pageFrame.contains("systemTraitsAffectingVerticalBarEdge"))
        #expect(pageFrame.contains("verticalBarEdge != .unspecified"))
        #expect(pageFrame.contains("struct NavigationBackdrop: UIViewRepresentable"))
        #expect(!pageFrame.contains(".navigationBarBackButtonHidden(true)"))

        let pageMotionURL = Self.iosRoot.appendingPathComponent("Sources/Octo/Shell/PageMotion.swift")
        #expect(!FileManager.default.fileExists(atPath: pageMotionURL.path))
    }

    @Test func popoversAnchorSafelyAndHorizontalsClipToBounds() throws {
        let shares = try MemorySourceTests.code("Octo/Settings/Server/SharesScreen.swift")
        #expect(shares.contains("SafePopoverAnchor.configure("))
        #expect(!shares.contains(".popoverPresentationController?.sourceView ="))

        let drive = try MemorySourceTests.code("Octo/App/Drive.swift")
        #expect(drive.contains("SafePopoverAnchor.configure("))
        #expect(!drive.contains(".popoverPresentationController?.sourceView ="))

        let discovery = try MemorySourceTests.code("Octo/Discovery/DiscoveryParts.swift")
        #expect(discovery.contains(".clipped()"))

        let components = try MemorySourceTests.code("Octo/Screens/Components.swift")
        #expect(components.contains(".clipped()"))

        let queue = try MemorySourceTests.code("Octo/Player/QueueSheet.swift")
        #expect(queue.contains("queueRowStride"))

        let theme = try MemorySourceTests.code("Octo/Design/ThemeState.swift")
        #expect(theme.contains("scenes[key]?.traitRegistration == nil"))

        let rowSwipe = try MemorySourceTests.code("Octo/Library/RowSwipe.swift")
        #expect(rowSwipe.contains("UIScreenEdgePanGestureRecognizer"))

        let qr = try MemorySourceTests.code("Octo/Family/QrScanner.swift")
        #expect(qr.contains("AVCaptureSession.didStartRunningNotification"))

        let pageFrame = try MemorySourceTests.code("Octo/Shell/PageFrame.swift")
        #expect(pageFrame.contains("view.lastReselect = reselect?.count ?? 0"))
        #expect(pageFrame.contains("needsBack && !backRetryPending && backRetries < 6"))

        let toasts = try MemorySourceTests.code("Octo/Shell/Toasts.swift")
        #expect(!toasts.contains(".padding(.leading, box.safeAreaInsets.leading)"))
    }

    @Test func manifestsAndReleaseScriptsTargetIphoneAndIpadMultitasking() throws {
        let plistURL = Self.iosRoot.appendingPathComponent("Info.plist")
        let plistData = try Data(contentsOf: plistURL)
        let plist = try #require(
            try PropertyListSerialization.propertyList(from: plistData, format: nil) as? [String: Any]
        )
        #expect(plist["UIRequiresFullScreen"] as? Bool == false)
        let iphoneOrients = Set(plist["UISupportedInterfaceOrientations"] as? [String] ?? [])
        #expect(iphoneOrients.isSuperset(of: [
            "UIInterfaceOrientationPortrait",
            "UIInterfaceOrientationLandscapeLeft",
            "UIInterfaceOrientationLandscapeRight",
        ]))
        let ipadOrients = Set(plist["UISupportedInterfaceOrientations~ipad"] as? [String] ?? [])
        #expect(ipadOrients == [
            "UIInterfaceOrientationPortrait",
            "UIInterfaceOrientationPortraitUpsideDown",
            "UIInterfaceOrientationLandscapeLeft",
            "UIInterfaceOrientationLandscapeRight",
        ])

        let projectYml = try String(contentsOf: Self.iosRoot.appendingPathComponent("project.yml"), encoding: .utf8)
        #expect(projectYml.contains("TARGETED_DEVICE_FAMILY: \"1,2\""))
        #expect(projectYml.contains("iOS: \"26.0\""))

        let octoAsc = try String(contentsOf: Self.iosRoot.appendingPathComponent("scripts/release/octo_asc.py"), encoding: .utf8)
        #expect(octoAsc.contains("info[\"UIDeviceFamily\"] = [1, 2]"))
        #expect(octoAsc.contains("if info.get(\"UIDeviceFamily\") != [1, 2]:"))
        #expect(octoAsc.contains("ITMS-90474"))
    }
}
