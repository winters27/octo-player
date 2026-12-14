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
        #expect(ServerAddress.isTailscale(url("http://MY-SERVER.TS.NET:5274")))
        #expect(ServerAddress.isTailscale(url("http://[fd7a:115c:a1e0::1]:5274")))
        #expect(ServerAddress.isTailscale(url("https://[FD7A:115C:A1E0:ab12::42]")))

        #expect(!ServerAddress.isTailscale(url("http://100.63.255.254:5274")))
        #expect(!ServerAddress.isTailscale(url("http://100.128.0.1:5274")))
        #expect(!ServerAddress.isTailscale(url("http://192.168.1.20:5274")))
        #expect(!ServerAddress.isTailscale(url("http://10.0.0.5:4533")))
        #expect(!ServerAddress.isTailscale(url("https://music.example.com")))
        #expect(!ServerAddress.isTailscale(url("https://ts.net")))
        #expect(!ServerAddress.isTailscale(url("https://notts.net")))
        #expect(!ServerAddress.isTailscale(url("https://evil.ts.net.example.com")))
        #expect(!ServerAddress.isTailscale(url("http://[fd7a:115c:a1e1::1]:5274")))
        #expect(!ServerAddress.isTailscale(url("http://[fd00::1]:5274")))
        #expect(!ServerAddress.isTailscale(url("http://[::1]:5274")))
    }

    @Test func isPrivateCoversAllTailscaleAddresses() {
        #expect(ServerAddress.isPrivate(url("http://100.64.0.1:5274")))
        #expect(ServerAddress.isPrivate(url("https://octo.tailnet.ts.net")))
        #expect(ServerAddress.isPrivate(url("http://[fd7a:115c:a1e0::1]:5274")))
        #expect(!ServerAddress.isPrivate(url("https://music.example.com")))
    }

    @Test func tailscaleUnreachableCopyIsPlainAscii() {
        let copy = SignInWords.tailscaleUnreachable
        #expect(copy.contains("Tailscale"))
        #expect(copy.unicodeScalars.allSatisfy { (0x20...0x7E).contains($0.value) })
    }

    @Test func serverTrustKeepsSharedSessionFastFailAndBoundsOwnSessionTailscaleWait() throws {
        let trust = try MemorySourceTests.code("Octo/App/ServerTrust.swift")
        let shared = try SourceText.slice(trust, from: "lazy var session: URLSession = {", to: "\n    }()\n")
        #expect(shared.contains("configuration.waitsForConnectivity = false"))

        let own = try SourceText.slice(trust, from: "func ownSession(", to: "\n    }\n")
        #expect(own.contains("ServerAddress.isTailscale(main)"))
        #expect(own.contains("configuration.waitsForConnectivity = tailscale"))
        #expect(own.contains("configuration.timeoutIntervalForResource = 15"))
    }

    @Test func signInModelGatesLocalNetworkAndTailscaleCopy() throws {
        let model = try MemorySourceTests.code("Octo/SignIn/SignInModel.swift")
        let find = try SourceText.slice(model, from: "private func findAddress(_ session: Session) async -> Bool {", to: "\n    }\n")
        #expect(find.contains("waits: (search.home && session.onLocalNetwork) || isTailscale"))
        #expect(find.contains("isTailscale && looker.heldBack"))
        #expect(find.contains("SignInWords.tailscaleUnreachable"))
        #expect(find.contains("search.home && session.onLocalNetwork && !isTailscale && looker.heldBack"))
        #expect(find.contains("SignInWords.localNetworkOff"))
    }

    @Test func sessionDetectsVpnViaOtherInterfaceAndClearsStandInsOnGenerationBump() throws {
        let session = try MemorySourceTests.code("Octo/App/Session.swift")
        #expect(session.contains("path.usesInterfaceType(.other)"))
        #expect(!session.contains("utun"))
        #expect(session.contains("await Covers.shared.clearStandIns()"))
        #expect(session.contains("await ArtworkCache.shared.clearStandIns()"))
    }

    @Test func coversAndArtworkIncludeSessionGenerationAndFallbackEviction() throws {
        let covers = try MemorySourceTests.code("Octo/App/Covers.swift")
        let artwork = try MemorySourceTests.code("Octo/Data/Artwork.swift")
        let bridge = try MemorySourceTests.code("Octo/Discovery/CatalogBridge.swift")
        #expect(covers.contains(#".task(id: "\(id ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)")"#))
        #expect(artwork.contains(#".task(id: "\(artwork ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)")"#))
        #expect(covers.contains("expandedServerCoverIds(coverIds)"))
        #expect(artwork.contains("expandedServerCoverIds(coverIds)"))
        #expect(bridge.contains("func coverId(of artwork: String?) -> String?"))
        #expect(bridge.contains("func coverRef(of artwork: String?) -> String?"))
    }
}
