import Foundation
import Testing
@testable import OctoKit

// Getting started, removing a member, leaving the family, the invite's two ways and the family's
// words in Russian (PLAN §4.3-§4.6, §4.14f).

private func member(_ edit: (inout FamilyMe) -> Void = { _ in }) -> FamilyMe {
    var me = FamilyMe()
    me.username = "alex"
    me.displayName = "Alex"
    me.roleName = "Member"
    me.managed = true
    me.ownerName = "sam"
    me.abilities.importPlaylists = true
    edit(&me)
    return me
}

private func devices(_ count: Int) -> [FamilyDevice] {
    (0..<count).map { FamilyDevice(id: "d\($0)", name: "Device \($0)") }
}

@Suite struct GettingStartedTests {
    @Test func theOwnerAndAccountsOutsideTheFamilySeeNone() {
        #expect(gettingStarted(me: member { $0.roleName = "Owner" }, devices: [], hidden: false) == nil)
        #expect(gettingStarted(me: member { $0.managed = false }, devices: [], hidden: false) == nil)
    }

    @Test func aClosedChecklistStaysClosed() {
        #expect(gettingStarted(me: member(), devices: [], hidden: true) == nil)
        #expect(gettingStarted(me: member(), devices: [], hidden: false) != nil)
    }

    @Test func everythingDoneShowsNone() {
        let done = member {
            $0.listsImported = 2
            $0.songsWaiting = 0
        }
        #expect(gettingStarted(me: done, devices: devices(2), hidden: false) == nil)
    }

    @Test func musicShowsOnlyWhenTheAccountMayBringIt() throws {
        let start = try #require(gettingStarted(me: member { $0.abilities.importPlaylists = false }, devices: [], hidden: false))
        #expect(start.steps.map(\.item) == [.joined, .devices])
        #expect(start.current == .devices)
        #expect(start.collapsed)
    }

    @Test func anOlderServerCountsNoListsYet() throws {
        let start = try #require(gettingStarted(me: member { $0.listsImported = nil }, devices: devices(3), hidden: false))
        #expect(start.steps.map(\.item) == [.joined, .music, .devices])
        #expect(start.current == .music)
        #expect(!start.collapsed)
        let music = try #require(start.steps.first { $0.item == .music })
        #expect(music.title == "Bring your music")
        #expect(music.line == "Playlists and liked songs from Apple Music, Spotify and more.")
        #expect(music.action == "Bring my music")
    }

    @Test func songsThatCannotPlayKeepMusicOpen() throws {
        let three = try #require(gettingStarted(me: member {
            $0.listsImported = 2
            $0.songsWaiting = 3
        }, devices: devices(2), hidden: false))
        let music = try #require(three.steps.first { $0.item == .music })
        #expect(!music.done)
        #expect(three.current == .music)
        #expect(music.title == "3 songs can’t play yet")
        #expect(music.line == "Turn on Play from the web, or keep copies.")
        let one = try #require(gettingStarted(me: member {
            $0.listsImported = 1
            $0.songsWaiting = 1
        }, devices: devices(2), hidden: false))
        #expect(one.steps.first { $0.item == .music }?.title == "1 song can’t play yet")
    }

    @Test func theJoinedLineNamesTheOwnerWhenItCan() throws {
        let named = try #require(gettingStarted(me: member(), devices: [], hidden: false))
        #expect(named.steps[0].title == "You're in sam's family")
        let unnamed = try #require(gettingStarted(me: member { $0.ownerName = nil }, devices: [], hidden: false))
        #expect(unnamed.steps[0].title == "You're in the family")
        #expect(unnamed.steps[0].done)
    }

    @Test func onlyDevicesLeftFoldsToOneLine() throws {
        let start = try #require(gettingStarted(me: member { $0.listsImported = 1 }, devices: devices(1), hidden: false))
        #expect(start.collapsed)
        #expect(start.current == .devices)
        #expect(start.collapsedLine == "Using Octo on another device?")
        #expect(start.collapsedAction == "Show a sign-in code")
    }

    @Test func aKidIsToldToKeepCopiesOrAsk() throws {
        let kid = member {
            $0.abilities.cleanOnly = true
            $0.listsImported = 1
            $0.songsWaiting = 2
        }
        let named = try #require(gettingStarted(me: kid, devices: devices(2), hidden: false))
        #expect(named.steps.first { $0.item == .music }?.line == "Keep copies, or ask sam.")
        var unnamed = kid
        unnamed.ownerName = nil
        let plain = try #require(gettingStarted(me: unnamed, devices: devices(2), hidden: false))
        #expect(plain.steps.first { $0.item == .music }?.line == "Keep copies, or ask the owner.")
    }

    @Test func theWebCountsOneDeviceAsDone() throws {
        let done = member { $0.listsImported = 1 }
        #expect(gettingStarted(me: done, devices: devices(1), hidden: false, surface: .web) == nil)
        let start = try #require(gettingStarted(me: done, devices: [], hidden: false, surface: .web))
        #expect(start.steps.last?.title == "Get the Octo app")
        #expect(start.steps.last?.action == "Get Octo")
    }

    @Test func russianReadsInWholeSentences() throws {
        try OctoStrings.$taskLocale.withValue(.ru) {
            let start = try #require(gettingStarted(me: member {
                $0.listsImported = 1
                $0.songsWaiting = 3
            }, devices: [], hidden: false))
            #expect(start.steps[0].title == "Вы в семье. Владелец: sam")
            #expect(start.steps[1].title == "3 трека пока не могут играть")
            #expect(start.steps[1].action == "Перенести музыку")
            for (count, words) in [(5, "5 треков пока не могут играть"), (21, "21 трек пока не может играть")] {
                let many = try #require(gettingStarted(me: member {
                    $0.listsImported = 1
                    $0.songsWaiting = count
                }, devices: [], hidden: false))
                #expect(many.steps[1].title == words)
            }
        }
    }

    @Test func theServerSaysWhatTheChecklistNeeds() throws {
        let full = #"{"username":"alex","managed":true,"ownerName":"sam","mayLeave":true,"listsImported":4,"songsWaiting":12}"#
        let me = try JSONDecoder().decode(FamilyMe.self, from: Data(full.utf8))
        #expect(me.ownerName == "sam" && me.mayLeave && me.listsImported == 4 && me.songsWaiting == 12)
        let old = try JSONDecoder().decode(FamilyMe.self, from: Data(#"{"username":"alex","ownerName":" "}"#.utf8))
        #expect(old.ownerName == nil && !old.mayLeave && old.listsImported == nil && old.songsWaiting == 0)
    }
}

@Suite struct FamilyRemoveAndLeaveWebTests {
    let server = FakeServer()
    var web: FamilyWeb { server.client(username: "alex", password: "secret").familyWeb() }

    @Test func removingSendsWhatBecomesOfTheirSongs() async throws {
        server.enqueue(status: 204, "")
        #expect(try await web.removeMember(username: "sam lee", confirm: " Sam Lee ", files: .promote, keepAccount: true) == .removed)
        let call = try #require(server.requests.first)
        #expect(call.method == "DELETE")
        #expect(call.url.absoluteString.contains("/api/family/members/sam%20lee"))
        let body = try #require(JSONSerialization.jsonObject(with: call.body) as? [String: Any])
        #expect(body["confirm"] as? String == "Sam Lee")
        #expect(body["files"] as? String == "promote")
        #expect(body["keepAccount"] as? Bool == true)
        #expect(MemberFiles.allCases.map(\.rawValue) == ["keep", "promote", "delete"])
    }

    @Test func aRemovalIsDoneStillRunningOrAlreadyGone() async throws {
        server.enqueue(status: 202, #"{"working":true}"#)
        #expect(try await web.removeMember(username: "sam", confirm: "sam", files: .keep, keepAccount: false) == .working)
        server.enqueue(status: 404, #"{"message":"No such member."}"#)
        #expect(try await web.removeMember(username: "sam", confirm: "sam", files: .keep, keepAccount: false) == .gone)
    }

    @Test func aRefusalCarriesTheServersWordsInTheirLanguage() async {
        let words = "Только владелец может удалить соадминистратора."
        server.route { _ in
            FakeServer.Reply(status: 403, body: Data(#"{"message":"\#(words)"}"#.utf8),
                             headers: ["Content-Type": "application/json", "Content-Language": "ru-RU"])
        }
        do {
            _ = try await web.removeMember(username: "cora", confirm: "cora", files: .keep, keepAccount: false)
            Issue.record("the refusal did not throw")
        } catch let said as ServerSaid {
            #expect(said.words == ServerWords(words, language: "ru"))
            #expect(said.failure == .wrongCredentials(words))
            #expect(SubsonicError(said) == .wrongCredentials(words))
        } catch {
            Issue.record("unexpected \(error)")
        }
    }

    @Test func aBusyServerWithoutWordsIsAPlainError() async {
        server.enqueue(status: 503, "")
        await #expect(throws: SubsonicError.server(code: 503, message: "The server said no (HTTP 503).")) {
            _ = try await web.removeMember(username: "sam", confirm: "sam", files: .keep, keepAccount: false)
        }
    }

    @Test func leavingPostsTheTypedName() async throws {
        server.enqueue(status: 204, "")
        #expect(try await web.leave(confirm: " alex ") == .left)
        let call = try #require(server.requests.first)
        #expect(call.method == "POST")
        #expect(call.path == "/api/family/me/leave")
        #expect(try JSONSerialization.jsonObject(with: call.body) as? [String: String] == ["confirm": "alex"])
    }

    @Test func leavingThatTheServerAlreadyDidCountsAsLeft() async throws {
        server.enqueue(status: 202, #"{"working":true}"#)
        #expect(try await web.leave(confirm: "alex") == .working)
        server.enqueue(status: 401, "")
        #expect(try await web.leave(confirm: "alex") == .alreadyLeft)
        server.enqueue(status: 403, #"{"code":"not_member","message":"You are not in this family."}"#)
        #expect(try await web.leave(confirm: "alex") == .alreadyLeft)
        server.enqueue(status: 403, #"{"message":"Ask sam to remove your account."}"#)
        await #expect(throws: ServerSaid(failure: .wrongCredentials("Ask sam to remove your account."),
                                         words: ServerWords("Ask sam to remove your account."))) {
            _ = try await web.leave(confirm: "alex")
        }
    }

    @Test func thePagesAnswersAreReadInTheirLanguage() async throws {
        server.route { request in
            let body = request.method == "POST"
                ? #"{"member":{"username":"sam","removeProblem":"Диск занят"},"inviteLink":"https://music.example.com/family/join#invite=t9"}"#
                : #"{"username":"sam"}"#
            return FakeServer.Reply(status: 200, body: Data(body.utf8), headers: ["Content-Type": "application/json", "Content-Language": "ru"])
        }
        let added = try await web.addMember(username: "sam", displayName: "Sam", preset: .member)
        #expect(added.member.removeProblem == ServerWords("Диск занят", language: "ru"))
    }
}

@MainActor
@Suite struct FamilyLeavingModelTests {
    final class Account: @unchecked Sendable {
        var id: String? = "server-1"
    }

    nonisolated static let memberMe = #""family":{"me":{"username":"alex","displayName":"Alex","role":"Member","managed":true,"ownerName":"sam","mayLeave":true,"listsImported":0,"songsWaiting":0,"abilities":{"importPlaylists":true}}}"#
    nonisolated static let ownerFamily = #""family":{"me":{"username":"alex","displayName":"Alex","role":"Owner","managed":false,"abilities":{"manageFamily":true}},"manager":{"members":[{"username":"sam","displayName":"Sam","role":"Member"},{"username":"cora","displayName":"Cora","role":"CoAdmin","removing":true}],"pendingRequests":0,"liveStreams":0}}"#

    func model(_ fake: FamilyFake, _ account: Account = Account()) -> FamilyModel {
        let client = fake.client()
        return FamilyModel(client: { client }, supported: { true }, account: { account.id }, pollMs: 60_000)
    }

    @Test func leavingRemembersTheServerItStartedOn() async throws {
        let fake = FamilyFake()
        fake.answer("getFamily") { _ in Self.memberMe }
        fake.status("leave", 204)
        let account = Account()
        let model = model(fake, account)
        await model.refresh()
        #expect(model.mayLeave)
        #expect(model.sections().last == .leave)
        model.openLeave()
        model.setLeaveTyped("ALEX ")
        #expect(model.leaveConfirmed)
        model.confirmLeave()
        account.id = "server-2"
        #expect(await until("left") { model.left != nil })
        #expect(model.left?.serverId == "server-1")
        #expect(model.left?.host == fake.url.host)
        #expect(model.leaving == nil)
        #expect(fake.called("leave").first?.method == "POST")
        model.leftHandled()
        #expect(model.left == nil)
    }

    @Test func aMemberTheServerNoLongerKnowsHasLeft() async {
        let fake = FamilyFake()
        fake.answer("getFamily") { _ in Self.memberMe }
        fake.status("leave", 403, #"{"code":"not_member"}"#)
        let model = model(fake)
        await model.refresh()
        model.openLeave()
        model.setLeaveTyped("alex")
        model.confirmLeave()
        #expect(await until("left") { model.left?.serverId == "server-1" })
    }

    @Test func aRefusedLeaveStaysInItsSheet() async {
        let fake = FamilyFake()
        fake.answer("getFamily") { _ in Self.memberMe }
        fake.status("leave", 403, #"{"message":"Ask sam to remove your account."}"#)
        let model = model(fake)
        await model.refresh()
        model.openLeave()
        model.setLeaveTyped("someone")
        model.confirmLeave()
        await settle()
        #expect(fake.called("leave").isEmpty)
        model.setLeaveTyped("alex")
        model.confirmLeave()
        #expect(await until("refused") { model.leaving?.error != nil })
        #expect(model.leaving?.error?.text() == "Ask sam to remove your account.")
        #expect(model.leaving?.retry == false)
        #expect(model.leaving?.working == false)
        #expect(model.left == nil)
        #expect(model.said == nil)
        fake.status("leave", 503)
        model.confirmLeave()
        #expect(await until("busy") { model.leaving?.retry == true })
        #expect(model.leaving?.error?.text() == "Octo couldn't finish that. Nothing is lost; try again.")
    }

    @Test func aRemovalKeepsItsProblemsInItsSheet() async throws {
        let fake = FamilyFake()
        fake.answer("getFamily") { _ in Self.ownerFamily }
        let model = model(fake)
        await model.refresh()
        let sam = try #require(model.info?.manager?.members.first { $0.username == "sam" })
        let cora = try #require(model.info?.manager?.members.first { $0.username == "cora" })
        #expect(cora.removing)
        #expect(removalLine(cora) == "Being removed")
        #expect(!model.mayRemove(cora))
        model.openRemove(sam)
        #expect(model.removal?.files == .keep)
        #expect(model.removal?.keepAccount == false)
        model.setRemoveTyped("sa")
        model.confirmRemove()
        await settle()
        #expect(fake.called("sam").isEmpty)

        fake.status("sam", 403, #"{"message":"Sam has requests waiting."}"#)
        model.setRemoveTyped(" SAM ")
        model.confirmRemove()
        #expect(await until("refused") { model.removal?.error != nil })
        #expect(model.removal?.error?.text() == "Sam has requests waiting.")
        #expect(model.removal?.retry == false)
        #expect(model.said == nil)
        let call = try #require(fake.called("sam").first)
        let body = try #require(JSONSerialization.jsonObject(with: call.body) as? [String: Any])
        #expect(body["files"] as? String == "keep")
        #expect(body["keepAccount"] as? Bool == false)

        fake.status("sam", 503)
        model.confirmRemove()
        #expect(await until("busy") { model.removal?.retry == true })
        #expect(model.removal?.error?.text() == "Octo couldn't finish that. Nothing is lost; try again.")

        fake.status("sam", 202, #"{"working":true}"#)
        model.confirmRemove()
        #expect(await until("working") { model.removal == nil })
        #expect(model.said == "Still moving Sam's songs. They'll be off the list when it's done.")
    }

    @Test func aRemovalTheServerFinishesSaysSo() async throws {
        let fake = FamilyFake()
        fake.answer("getFamily") { _ in Self.ownerFamily }
        fake.status("sam", 204)
        let model = model(fake)
        await model.refresh()
        model.openRemove(try #require(model.info?.manager?.members.first))
        model.setRemoveTyped("sam")
        model.confirmRemove()
        #expect(await until("removed") { model.removal == nil })
        #expect(model.said == "Sam is no longer in the family.")
    }
}

@Suite struct FamilyRemovalRulesTests {
    let anywhere = "https://example.com/octo/family/join#invite=t9"
    let home = "http://192.168.1.20:4533/family/join#invite=t9"

    @Test func onlyTheOwnerRemovesACoAdminAndNobodyThemselves() {
        var owner = FamilyMe()
        owner.username = "alex"
        owner.roleName = "Owner"
        var coAdmin = FamilyMe()
        coAdmin.username = "cora"
        coAdmin.roleName = "CoAdmin"
        let sam = FamilyMember(username: "sam", roleName: "Member")
        let dee = FamilyMember(username: "dee", roleName: "CoAdmin")
        #expect(mayRemove(me: owner, member: sam))
        #expect(mayRemove(me: owner, member: dee))
        #expect(mayRemove(me: coAdmin, member: sam))
        #expect(!mayRemove(me: coAdmin, member: dee))
        #expect(!mayRemove(me: coAdmin, member: FamilyMember(username: "Cora", roleName: "CoAdmin")))
        #expect(!mayRemove(me: owner, member: FamilyMember(username: "ALEX")))
        var leaving = sam
        leaving.removing = true
        #expect(!mayRemove(me: owner, member: leaving))
        #expect(!mayRemove(me: nil, member: sam))
    }

    @Test func theTypedNameMustMatch() {
        #expect(confirmsName(" SAM ", "sam"))
        #expect(!confirmsName("sa", "sam"))
        #expect(!confirmsName("", ""))
    }

    @Test func theInviteAsksAboutThePerson() {
        let both = LinkOptions(anywhere: anywhere, home: home)
        #expect(inviteReachQuestion("Sam") == "Will Sam listen away from home too?")
        #expect(inviteReachLabel(.anywhere) == "Yes, anywhere")
        #expect(inviteReachLabel(.home) == "Only at home")
        #expect(inviteReachLine("Sam", .home, both) == "Sam's link and app use your home address, so they work only on your home Wi-Fi.")
        #expect(inviteReachLine("Sam", .anywhere, both) == "Uses https://example.com")
        #expect(LinkReach.home.label == "At home")
        #expect(reachQuestion(own: true) == "Where will you use it?")
    }

    @Test func theInvitesTwoWaysSayWhereTheLinkWorks() {
        let both = LinkOptions(anywhere: anywhere, home: home)
        let away = inviteWays(name: "Sam", reach: .anywhere, options: both)
        #expect(away.nearTitle == "Sam is here with you")
        #expect(away.nearLine == "Sam scans this with their phone camera.")
        #expect(away.farTitle == "Sam is somewhere else")
        #expect(away.farLine == "Send this link in a message.")
        #expect(!away.farNeedsOutside)

        let picked = inviteWays(name: "Sam", reach: .home, options: both)
        #expect(picked.farTitle == "Send Sam a link")
        #expect(picked.farLine == #"It opens only on your home Wi-Fi. Pick "Yes, anywhere" to send one that works from anywhere."#)
        #expect(!picked.farNeedsOutside)

        let noOutside = LinkOptions(anywhere: nil, home: home, anywhereAvailable: false)
        #expect(noOutside.choosable)
        let unset = inviteWays(name: "Sam", reach: noOutside.defaultReach, options: noOutside)
        #expect(unset.farTitle == "Send Sam a link")
        #expect(unset.farLine == "It opens only on your home Wi-Fi.")
        #expect(unset.farNeedsOutside)

        let homeOnly = LinkOptions(anywhere: anywhere, home: home, awayAllowed: false)
        #expect(!homeOnly.choosable)
        let kept = inviteWays(name: "Sam", reach: homeOnly.defaultReach, options: homeOnly)
        #expect(kept.farTitle == "Send Sam a link")
        #expect(kept.farLine == "Sam can listen only on your home Wi-Fi, so this link works there.")
        #expect(!kept.farNeedsOutside)
    }

    @Test func leavingSaysWhatGoesAndWhatStays() {
        let named = leaveLines(ownerName: "sam", downloadsGo: true)
        #expect(named == [
            "Your login stops working on every app and device.",
            "Your playlists, likes and imported lists are deleted. Requests still waiting are canceled.",
            "Songs only you added stay with sam.",
            "Octo stops keeping copies for you.",
            "Downloads of this server on this device are deleted too.",
            "The owner can invite you again, but what is deleted does not come back.",
        ])
        let plain = leaveLines(ownerName: nil, downloadsGo: false)
        #expect(plain.count == 5)
        #expect(plain[2] == "Songs only you added stay with the owner.")
        #expect(!plain.contains { $0.hasPrefix("Downloads") })
    }

    @Test func everyAppShowsTheSectionsInOneOrder() {
        #expect(FamilySection.allCases == [.inbox, .members, .start, .plan, .requests, .saved, .devices, .login, .leave])
        #expect(FamilySection.login.title == "Use Octo in another app")
        #expect(FamilySection.start.title == "Getting started")
        #expect(FamilySection.leave.title == "Leave the family")
    }

    @Test func aStoppedRemovalSaysWhy() {
        var member = FamilyMember(username: "sam", displayName: "Sam")
        #expect(removalLine(member) == nil)
        member.removeProblem = ServerWords("The disk is full.")
        #expect(removalLine(member) == "Removing stopped: The disk is full.")
        member.removeProblem = ServerWords("Диск заполнен.", language: "ru")
        #expect(removalLine(member) == "Removing stopped: The server did not take that. Try again.")
        member.removing = true
        #expect(removalLine(member) == "Being removed")
    }

    @Test func myPlanLeadsWithTheSpaceAndWhatIsAllowed() {
        var me = member()
        me.storageUsedBytes = 5_400_000_000
        me.abilities.storageLimitGb = 10
        me.abilities.share = false
        #expect(planSpaceLine(me) == "Your space: 5.4 of 10\u{00A0}GB")
        me.abilities.storageLimitGb = 0
        #expect(planSpaceLine(me) == "Your space: 5.4\u{00A0}GB used")
        let allowed = planAllowedLines(me.abilities, mode: .streamAndSave)
        #expect(allowed.allSatisfy { $0.on })
        #expect(!allowed.contains { $0.text == "Cannot share links to songs" })
        #expect(planHasHeldBack(me.abilities, mode: .streamAndSave))
        #expect(abilityLines(me.abilities).contains(AbilityLine("Can bring their music")))
    }
}

@Suite struct FamilyLanguageTests {
    @Test func aRussianPhoneReadsTheFamilyInRussian() {
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(FamilySection.leave.title == "Выйти из семьи")
            #expect(inviteReachQuestion("Sam") == "Sam будет слушать и вне дома?")
            #expect(storageLine(usedBytes: 5_400_000_000, limitGb: 10) == "Занято: 5,4 из 10\u{00A0}ГБ")
            #expect(weeklyLine(used: 3, limit: 10) == "Использовано за неделю: 3 из 10 запросов")
            var alex = FamilyMember(username: "alex", displayName: "Alex", roleName: "Listener")
            alex.devices = 2
            alex.playingNow = true
            alex.pendingRequests = 5
            #expect(memberLine(alex) == "Слушатель · 2 устройства · Сейчас слушает · 5 запросов ждут")
            #expect(leaveLines(ownerName: "sam", downloadsGo: false)[2] == "Треки, которые добавили только вы, останутся в медиатеке владельца: sam.")
        }
    }

    @Test func serverWordsInAnotherLanguageGiveWayToTheApps() throws {
        let english = try JSONDecoder().decode(FamilyRequest.self, from: Data(#"{"id":"r1","title":"Song","artist":"Artist","state":"Failed","failure":"No real FLAC copy found","titleWords":"Keep copies of every list"}"#.utf8))
        #expect(english.failureLanguage == "en")
        #expect(requestStateLine(english) == "Failed: No real FLAC copy found")
        #expect(requestTitle(english) == "Keep copies of every list")
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(requestStateLine(english) == "Не получилось")
            #expect(requestTitle(english) == "Song · Artist")
        }
        let decoder = JSONDecoder()
        decoder.userInfo[.serverLanguage] = "ru"
        let russian = try decoder.decode(FamilyRequest.self, from: Data(#"{"id":"r2","state":"Failed","failure":"Копия FLAC не найдена"}"#.utf8))
        #expect(requestStateLine(russian) == "Failed")
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(requestStateLine(russian) == "Не получилось: Копия FLAC не найдена")
        }
        let member = try decoder.decode(FamilyMember.self, from: Data(#"{"username":"sam","removing":false,"removeProblem":"Диск занят"}"#.utf8))
        #expect(member.removeProblem == ServerWords("Диск занят", language: "ru"))
    }

    @Test func aKeptSentenceRendersInTheLanguageItIsShownIn() {
        let said = Said.key("family.remove.gone", ["name": "Sam"])
        #expect(said.text() == "Sam is no longer in the family.")
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(said.text() == "Sam больше не в семье.")
        }
    }
}
