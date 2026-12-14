import Foundation
import Testing
@testable import OctoKit

@Suite struct TailscaleAndCoverFixesTests {
    private func url(_ text: String) -> URL { URL(string: text)! }

    @Test func isTailscaleMatchesCgnatMagicDnsAndTailscaleIpv6Ula() {
        #expect(ServerAddress.isTailscale(url("http://100.64.0.1:5274")))
        #expect(ServerAddress.isTailscale(url("http://100.100.1.2:4533")))
        #expect(ServerAddress.isTailscale(url("https://100.127.255.254")))
        #expect(ServerAddress.isTailscale(url("https://octo.tailnet-abc.ts.net")))
        #expect(ServerAddress.isTailscale(url("https://octo.tailnet-abc.ts.net.")))
        #expect(ServerAddress.isTailscale(url("http://MY-SERVER.TS.NET:5274")))
        #expect(ServerAddress.isTailscale(url("http://[fd7a:115c:a1e0::1]:5274")))
        #expect(ServerAddress.isTailscale(url("https://[FD7A:115C:A1E0:ab12::42]")))

        #expect(!ServerAddress.isTailscale(url("http://100.63.255.254:5274")))
        #expect(!ServerAddress.isTailscale(url("http://100.128.0.1:5274")))
        #expect(!ServerAddress.isTailscale(url("http://192.168.1.20:5274")))
        #expect(!ServerAddress.isTailscale(url("http://10.0.0.5:4533")))
        #expect(!ServerAddress.isTailscale(url("https://music.example.com")))
        #expect(!ServerAddress.isTailscale(url("https://ts.net")))
        #expect(!ServerAddress.isTailscale(url("https://ts.net.")))
        #expect(!ServerAddress.isTailscale(url("https://notts.net")))
        #expect(!ServerAddress.isTailscale(url("https://evil.ts.net.example.com")))
        #expect(!ServerAddress.isTailscale(url("http://[fd7a:115c:a1e1::1]:5274")))
        #expect(!ServerAddress.isTailscale(url("http://[fd00::1]:5274")))
        #expect(!ServerAddress.isTailscale(url("http://[::1]:5274")))
    }

    @Test func isPrivateCoversAllTailscaleAddresses() {
        #expect(ServerAddress.isPrivate(url("http://100.64.0.1:5274")))
        #expect(ServerAddress.isPrivate(url("https://octo.tailnet.ts.net")))
        #expect(ServerAddress.isPrivate(url("https://octo.tailnet.ts.net.")))
        #expect(ServerAddress.isPrivate(url("http://[fd7a:115c:a1e0::1]:5274")))
        #expect(!ServerAddress.isPrivate(url("https://music.example.com")))
    }

    @Test func tailscaleUnreachableCopyIsPlainAscii() {
        let copy = SignInWords.tailscaleUnreachable
        #expect(copy.contains("Tailscale"))
        #expect(copy.unicodeScalars.allSatisfy { (0x20...0x7E).contains($0.value) })
    }

    @Test func serverTrustKeepsSharedSessionFastFailAndCapsOwnSessionTailscaleWait() throws {
        let trust = try MemorySourceTests.code("Octo/App/ServerTrust.swift")
        let shared = try SourceText.slice(trust, from: "lazy var session: URLSession = {", to: "\n    }()\n")
        #expect(shared.contains("configuration.waitsForConnectivity = false"))

        let own = try SourceText.slice(trust, from: "func ownSession(", to: "\n    }\n")
        #expect(own.contains("ServerAddress.isTailscale(main)"))
        #expect(own.contains("configuration.waitsForConnectivity = tailscale"))
        #expect(own.contains("configuration.timeoutIntervalForResource = min(seconds ?? 15, 15)"))
    }

    @Test func signInModelStopsEarlyWhenTailscaleHeldBackAndShowsCopyWhenVpnOff() throws {
        let model = try MemorySourceTests.code("Octo/SignIn/SignInModel.swift")
        let find = try SourceText.slice(model, from: "private func findAddress(_ session: Session) async -> Bool {", to: "\n    }\n")
        #expect(find.contains("waits: (search.home && session.onLocalNetwork) || isTailscale"))
        #expect(find.contains("if isTailscale && looker.heldBack"))
        #expect(find.contains("error = SignInWords.tailscaleUnreachable"))
        #expect(find.contains("return false"))
        #expect(find.contains("isTailscale && !search.usedHttps && !session.onVpn"))
        #expect(find.contains("missed = SignInWords.tailscaleUnreachable"))
        #expect(find.contains("search.home && session.onLocalNetwork && !isTailscale && looker.heldBack"))
        #expect(find.contains("SignInWords.localNetworkOff"))

        let scrobble = try MemorySourceTests.code("Octo/Settings/ListenBrainzSync.swift")
        let scrobbleFind = try SourceText.slice(scrobble, from: "func find(_ server: OwnListenServer, session: Session) async -> ListenServerFound {", to: "\n    }\n")
        #expect(scrobbleFind.contains("ServerAddress.isTailscale"))
        #expect(scrobbleFind.contains("SignInWords.tailscaleUnreachable"))
    }

    @Test func sessionClearsStandInsSynchronouslyBeforeGenerationBumpAndHandlesBreakBeforeMake() throws {
        let session = try MemorySourceTests.code("Octo/App/Session.swift")
        #expect(session.contains("path.usesInterfaceType(.other)"))
        #expect(!session.contains("utun"))
        #expect(session.contains("private(set) var onVpn = false"))

        let bump = try SourceText.slice(session, from: "private func bumpGeneration() {", to: "\n    }\n")
        #expect(!bump.contains("Task {"))
        #expect(try SourceText.at("Covers.shared.clearStandIns()", in: bump) < SourceText.at("generation += 1", in: bump))
        #expect(try SourceText.at("ArtworkCache.shared.clearStandIns()", in: bump) < SourceText.at("generation += 1", in: bump))

        let changed = try SourceText.slice(session, from: "private func networkChanged(_ now: SeenNetwork?) {", to: "\n    }\n")
        #expect(changed.contains("let switched = seenNetwork != nil || reconnected"))

        let look = try SourceText.slice(session, from: "private func lookAtHome(networkSwitched: Bool) async {", to: "\n    }\n")
        #expect(look.contains("let canProbeHome = !wasDisconnected && (local || vpn || tailscaleHome)"))
        #expect(look.contains("guard let now = self.client, activeId == server.id, !checkAgain else { return }"))
    }

    @Test func coversArtworkAliasesAndAlbumViewPreserveFallbackRefs() throws {
        let covers = try MemorySourceTests.code("Octo/App/Covers.swift")
        let artwork = try MemorySourceTests.code("Octo/Data/Artwork.swift")
        let bridge = try MemorySourceTests.code("Octo/Discovery/CatalogBridge.swift")
        let player = try MemorySourceTests.code("Octo/Player/Player.swift")
        let fix = try MemorySourceTests.code("Octo/Player/SongFixSheet.swift")
        let albumView = try MemorySourceTests.code("Octo/Screens/AlbumView.swift")

        #expect(covers.contains("nonisolated func clearStandIns()"))
        #expect(artwork.contains("nonisolated func clearStandIns()"))
        #expect(covers.contains(#".task(id: "\(id ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)")"#))
        #expect(artwork.contains(#".task(id: "\(artwork ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)")"#))
        #expect(covers.contains("expandedServerCoverIds(coverIds)"))
        #expect(artwork.contains("expandedServerCoverIds(coverIds)"))
        #expect(bridge.contains("func coverId(of artwork: String?) -> String?"))
        #expect(bridge.contains("func coverRef(of artwork: String?) -> String?"))
        #expect(albumView.contains(".pageArtwork(.album(album), shown.flatMap { coverRef(of: $0.artwork) } ?? album.coverArt)"))
        #expect(!fix.contains("coverId(of: request.track?.artwork)"))
        #expect(fix.contains("request.track?.artwork,"))
        #expect(!player.contains("aliases.append(coverId(of: artwork)"))
        #expect(!player.contains("coverId(of: copy.artwork)"))
    }
}
