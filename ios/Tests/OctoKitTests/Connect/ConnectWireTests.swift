// Octo Connect's wire contract against a pretend server, as ConnectApiTest has it for the other
// apps: the event stream's framing (split chunks and CR LF too), a refused sign-in on the stream,
// each call's signed JSON body and answer, this device's headers, and actions read back as sent.
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

@MainActor
@Suite struct ConnectWireTests {
    static let streamText = ": keepalive\r\n\r\n"
        + "event: snapshot\r\n"
        + "data: {\"serverNowMs\":10,\"selfDeviceId\":\"me\",\"activeDeviceId\":\"pc\",\"activeRevision\":3,\n"
        + "data: \"devices\":[{\"deviceId\":\"pc\",\"name\":\"PC\",\"playing\":true,\"positionMs\":5000,\"brandNew\":1}]}\n\n"
        + "event: command\n"
        + "data: {\"commandId\":\"c1\",\"fromDeviceId\":\"pc\",\"fromDeviceName\":\"PC\",\"serverNowMs\":11,\"action\":{\"type\":\"seek\",\"positionMs\":42000}}\n\n"
        + "event: command\n"
        + "data: {\"commandId\":\"c2\",\"action\":{\"type\":\"pauseSystem\",\"reason\":\"transferred\",\"byDeviceName\":\"Phone\"}}\n\n"
        + "event: commandAck\n"
        + "data: {\"commandId\":\"c9\",\"targetDeviceId\":\"pc\",\"ok\":false,\"errorCode\":\"timeout\"}\n\n"
        + "event: mystery\ndata: {}\n\n"
        + "event: revoked\ndata: {\"reason\":\"session_revoked\"}\n\n"

    private func parsed(_ chunks: [Data]) -> [ConnectEvent] {
        var parser = SseLineParser()
        return chunks.flatMap { parser.feed($0) }.compactMap { ConnectEvent.parse(name: $0.name, data: $0.data) }
    }

    private func checkEvents(_ seen: [ConnectEvent]) {
        #expect(seen.count == 5)
        guard seen.count == 5 else { return }
        if case .snapshot(let devices) = seen[0] {
            #expect(devices.selfDeviceId == "me")
            #expect(devices.devices.first?.positionMs == 5_000)
        } else {
            Issue.record("no snapshot")
        }
        if case .command(let command) = seen[1] {
            #expect(command.action == .seek(positionMs: 42_000))
            #expect(command.fromDeviceName == "PC")
        } else {
            Issue.record("no seek")
        }
        if case .command(let command) = seen[2] {
            #expect(command.action == .pauseSystem(reason: "transferred", byDeviceName: "Phone"))
        } else {
            Issue.record("no pause")
        }
        if case .commandAck(let ack) = seen[3] { #expect(ack.errorCode == "timeout") } else { Issue.record("no ack") }
        #expect(seen[4] == .revoked("session_revoked"))
    }

    @Test func theStreamJoinsDataLinesSkipsKeepalivesAndReadsEveryEventWhereverTheChunksSplit() {
        let bytes = Data(Self.streamText.utf8)
        checkEvents(parsed([bytes]))
        checkEvents(parsed(bytes.map { Data([$0]) }))
        let cut = bytes.firstIndex(of: 0x0D)! + 1
        checkEvents(parsed([bytes[..<cut], bytes[cut...]].map { Data($0) }))
    }

    @Test func theParserHandlesSplitFramesAndDefaultNames() {
        var parser = SseLineParser()
        let frames = ["data: one", "data:two", "", "event: x", "", "data", ""].compactMap { parser.line($0) }
        #expect(frames == [SseFrame("message", "one\ntwo"), SseFrame("message", "")])
        var bare = SseLineParser()
        #expect(bare.feed(Data("data: a\rdata: b\r\r".utf8)) == [SseFrame("message", "a\nb")])
    }

    private func stream(_ server: FakeServer, _ text: String) {
        server.route { _ in FakeServer.Reply(status: 200, body: Data(text.utf8), headers: ["Content-Type": "text/event-stream"]) }
    }

    @Test func theClientReadsTheStreamSignedWithThisDevicesHeaders() async throws {
        let server = FakeServer()
        stream(server, Self.streamText)
        let client = ConnectClient(server.client(username: "winters", password: "secret"), deviceName: { "Brandon’s iPhone 17 Pro" })
        var seen: [ConnectEvent] = []
        for try await event in client.events() { seen.append(event) }
        checkEvents(seen)
        let request = try #require(server.requests.first)
        #expect(request.endpoint == "octoConnectEvents")
        #expect(request.headers["Accept"] == "text/event-stream")
        #expect(request.query["f"] == "json")
        #expect(request.query["u"] == "winters")
        #expect(request.headers["X-Octo-Device-Id"] == "test-device")
        #expect(request.headers["X-Octo-Device-Name"] == "Brandon%E2%80%99s%20iPhone%2017%20Pro")
        #expect(request.headers["X-Octo-Connect-Session"] == nil)
        #expect(client.streamRequest().timeoutInterval == 45)
        #expect(client.streamConfiguration().timeoutIntervalForRequest == 45)
    }

    @Test func aLongNameIsCutTo64AndASessionIdTravelsWhenGiven() {
        let server = FakeServer()
        let client = ConnectClient(server.client(), deviceName: { String(repeating: "a", count: 90) }, connectSession: "tab-1")
        let headers = client.headers()
        #expect(headers["X-Octo-Device-Name"] == String(repeating: "a", count: 64))
        #expect(headers["X-Octo-Connect-Session"] == "tab-1")
        let unnamed = ConnectClient(server.client(), deviceName: { "  " })
        #expect(unnamed.headers()["X-Octo-Device-Name"] == "Test%20phone")
    }

    @Test func aRefusedSignInOnTheStreamIsTheServersOwnErrorAndStopsReconnecting() async {
        for (code, stops) in [(40, true), (41, true), (43, true), (44, true), (50, true), (0, false), (70, false)] {
            let server = FakeServer()
            server.error(code)
            let client = ConnectClient(server.client())
            do {
                for try await _ in client.events() { Issue.record("no events for \(code)") }
                Issue.record("the stream should refuse \(code)")
            } catch {
                #expect(connectStops(error) == stops, "code \(code)")
            }
        }
        #expect(!connectStops(URLError(.timedOut)))
        #expect(!connectStops(OctoError.http(502)))
    }

    @Test func aGatewayRefusingTheStreamsSignInStopsReconnectingAndOtherStatusesRetry() async {
        for (status, stops) in [(401, true), (403, true), (502, false), (404, false)] {
            let server = FakeServer()
            server.route { _ in FakeServer.Reply(status: status, body: Data("no".utf8), headers: ["Content-Type": "text/plain"]) }
            do {
                for try await _ in ConnectClient(server.client()).events() { Issue.record("no events for \(status)") }
                Issue.record("the stream should refuse \(status)")
            } catch {
                #expect(connectStops(error) == stops, "status \(status)")
            }
        }
    }

    @MainActor
    final class ClientBox {
        var client: SubsonicClient
        init(_ client: SubsonicClient) { self.client = client }
    }

    @Test func theNextStreamAndCallGoThroughTheClientTheSessionHasNow() async throws {
        let home = FakeServer()
        let away = FakeServer()
        stream(home, "event: devices\ndata: {\"devices\":[]}\n\n")
        stream(away, "event: devices\ndata: {\"devices\":[]}\n\n")
        let now = ClientBox(home.client(password: "old"))
        let connect = ConnectClient(client: { now.client })
        for try await _ in connect.events() {}
        #expect(home.requests.count == 1)

        now.client = away.client(password: "new")
        for try await _ in connect.events() {}
        let request = try #require(away.requests.first)
        #expect(request.url.host == away.host)
        #expect(request.endpoint == "octoConnectEvents")
        #expect(home.requests.count == 1)
        #expect(connect.streamRequest().url?.host == away.host)
        #expect(connect.client === now.client)
    }

    @Test func aStreamThatEndsReturnsSoTheCallerReconnects() async throws {
        let server = FakeServer()
        stream(server, "event: devices\ndata: {\"devices\":[]}\n\n")
        var count = 0
        for try await _ in ConnectClient(server.client()).events() { count += 1 }
        #expect(count == 1)
    }

    @Test func aStreamThatAnswersJsonWithoutAnErrorIsRetried() async {
        let server = FakeServer()
        server.ok()
        do {
            for try await _ in ConnectClient(server.client()).events() {}
            Issue.record("the stream should end in an error")
        } catch {
            #expect(!connectStops(error))
        }
    }

    @Test func aSignInPageAnsweringForTheStreamIsTheGatewaysErrorAndIsRetried() async {
        let server = FakeServer()
        server.route { _ in FakeServer.Reply(status: 200, body: Data("<html><body>Sign in</body></html>".utf8),
                                            headers: ["Content-Type": "text/html; charset=utf-8"]) }
        do {
            for try await _ in ConnectClient(server.client()).events() {}
            Issue.record("the stream should end in an error")
        } catch {
            guard case OctoError.http(200, let gateway?, _) = error else {
                Issue.record("expected the sign-in page's error, got \(error)")
                return
            }
            #expect(gateway == .signInPage)
            #expect(!connectStops(error))
        }
    }

    @Test func callsPostSignedJsonAndReadTheirAnswers() async throws {
        let server = FakeServer()
        func ok(_ payload: String) { server.ok("\"octoConnect\":\(payload)") }
        ok(#"{"accepted":true,"commandId":"c1"}"#)
        ok(#"{"ok":true}"#)
        ok(#"{"ok":true,"skippedLocalCount":2,"sleepTimerDropped":true}"#)
        ok(#"{"ok":true,"revision":7}"#)
        server.ok()
        ok(#"{"serverNowMs":5,"devices":[{"deviceId":"pc"}]}"#)
        let api = ConnectClient(server.client(username: "winters", password: "secret"))
        #expect(try await api.command(target: "pc", commandId: "c1",
                                      action: .playTracks(trackIds: ["a", "b"], startIndex: 1, positionMs: nil, shuffle: nil, radioSeedId: nil)).accepted)
        _ = try await api.ack(commandId: "c7", fromDeviceId: "phone", ok: false, errorCode: "autoplay_blocked", message: nil)
        let moved = try await api.transfer(to: "pc", from: nil, play: true)
        #expect(moved.skippedLocalCount == 2)
        #expect(moved.sleepTimerDropped)
        #expect(try await api.report(ConnectReport(name: "Phone", playing: true, queueRevision: 3)).revision == 7)
        try await api.leave()
        #expect(try await api.devices().devices.first?.deviceId == "pc")

        let bodies = server.requests
        #expect(bodies.allSatisfy { $0.method == "POST" && $0.query["u"] == "winters" && $0.query["f"] == "json" })
        #expect(bodies.map(\.endpoint) == ["octoConnectCommand", "octoConnectAck", "octoConnectTransfer", "octoConnectState", "octoConnectLeave",
                                           "octoConnectDevices"])
        #expect(bodies.allSatisfy { ($0.headers["Content-Type"] ?? "").hasPrefix("application/json") && $0.headers["X-Octo-Device-Id"] == "test-device" })
        let command = try JSONSerialization.jsonObject(with: bodies[0].body) as? [String: Any]
        let action = command?["action"] as? [String: Any]
        #expect(command?["targetDeviceId"] as? String == "pc")
        #expect(action?["type"] as? String == "playTracks")
        #expect((action?["startIndex"] as? NSNumber)?.intValue == 1)
        let ack = try JSONSerialization.jsonObject(with: bodies[1].body) as? [String: Any]
        #expect(ack?["fromDeviceId"] as? String == "phone")
        #expect(ack?["message"] == nil)
        let report = try JSONSerialization.jsonObject(with: bodies[3].body) as? [String: Any]
        #expect((report?["queueRevision"] as? NSNumber)?.intValue == 3)
        #expect(report?["queueTrackIds"] == nil)
    }

    @Test func aProgressAckCarriesNoOkAndMovesWait40s() async throws {
        let server = FakeServer()
        server.ok(#""octoConnect":{"ok":false,"errorCode":"transfer_expired"}"#)
        let reply = try await ConnectClient(server.client()).progress(commandId: "m1", fromDeviceId: "pc")
        #expect(reply.errorCode == ConnectErrorCode.transferExpired)
        let sent = try #require(server.requests.first)
        #expect(sent.endpoint == "octoConnectAck")
        let body = try JSONSerialization.jsonObject(with: sent.body) as? [String: Any]
        #expect(body?["commandId"] as? String == "m1")
        #expect(body?["fromDeviceId"] as? String == "pc")
        #expect(body?["progress"] as? Bool == true)
        #expect(body?["ok"] == nil)
        #expect(ConnectClient.callTimeout("octoConnectTransfer") == 40)
        #expect(ConnectClient.callTimeout("octoConnectResume") == 40)
        #expect(ConnectClient.callTimeout("octoConnectAck") == 30)
        #expect(ConnectClient.callTimeout("octoConnectCommand") == 30)
        let load = try JSONDecoder().decode(ConnectLoadTransfer.self, from: Data(#"{"queueTrackIds":["a"],"giveUpAtServerMs":80000}"#.utf8))
        #expect(load.giveUpAtServerMs == 80_000)
        #expect(try JSONDecoder().decode(ConnectLoadTransfer.self, from: Data(#"{"queueTrackIds":["a"]}"#.utf8)).giveUpAtServerMs == nil)
    }

    @Test func aRefusedCommandSaysWhyWithoutThrowing() async throws {
        let server = FakeServer()
        server.ok(#""octoConnect":{"ok":false,"errorCode":"rate_limited","message":"Too many"}"#)
        let reply = try await ConnectClient(server.client()).command(target: "pc", commandId: "c1", action: .next)
        #expect(!reply.accepted)
        #expect(reply.errorCode == "rate_limited")
    }

    @Test func everyActionReadsBackAsItWasSent() throws {
        let actions: [ConnectAction] = [
            .play, .pause, .togglePlay, .stop, .next, .previous, .seek(positionMs: 1_200),
            .setVolume(volume: 0.5, muted: true), .stepVolume(delta: -0.05), .setShuffle(true), .setRepeat(ConnectRepeat.one),
            .jumpTo(index: 3, trackId: "t3"), .playTracks(trackIds: ["a"], startIndex: 0, positionMs: 900, shuffle: true, radioSeedId: "seed"),
            .playNext(["b"]), .addToQueue(["c", "d"]), .moveQueueItem(fromIndex: 4, toIndex: 2, expectedQueueRevision: 9),
            .removeQueueItem(index: 1, trackId: "x", expectedQueueRevision: 9), .clearUpcoming, .playRadio(stationId: "st1", stationUuid: nil),
            .cancelSleepTimer, .pauseSystem(reason: "transfer_expired", byDeviceName: "PC"),
            .loadTransfer(ConnectLoadTransfer(queueTrackIds: ["a", "b"], startIndex: 1, positionMs: 3_000, expiresAtServerMs: 99, giveUpAtServerMs: 120)),
        ]
        for action in actions {
            let back = try JSONDecoder().decode(ConnectAction.self, from: try JSONEncoder().encode(action))
            #expect(back == action)
        }
        #expect(try JSONDecoder().decode(ConnectAction.self, from: Data(#"{"type":"teleport"}"#.utf8)) == .unknown("teleport"))
    }

    @Test func theServersOwnActionsAreNeverSent() async {
        let server = FakeServer()
        do {
            _ = try await ConnectClient(server.client()).command(target: "pc", commandId: "c1", action: .pauseSystem(reason: "transferred", byDeviceName: nil))
            Issue.record("pauseSystem is the server's")
        } catch {
            #expect(error as? ConnectFailure == .serverOnly("pauseSystem"))
            #expect(server.requestCount == 0)
        }
    }
}
