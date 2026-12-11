import Foundation
import Testing
@testable import OctoKit

@Suite struct FindGateTests {
    private func track(_ id: String) -> LibraryTrack {
        LibraryTrack(id: id, sourceId: "s", nativeId: id, title: id, searchKey: id, sortKey: id, artist: "", artistId: "", album: "",
                     albumId: "", durationMs: 0, addedAt: 0, relinkKey: "")
    }

    @Test func aFindGoesInAPlaylistOnlyOnAServerThatKeepsIt() {
        #expect(!songActions(find: true, radio: true, lastPlaylist: true).contains(.addToPlaylist))
        #expect(!songActions(find: true, radio: true, lastPlaylist: true).contains(.addToLastPlaylist))
        let opened = songActions(find: true, radio: true, lastPlaylist: true, findsToPlaylists: true)
        #expect(opened.contains(.addToPlaylist))
        #expect(opened.contains(.addToLastPlaylist))
        #expect(!opened.contains(.like), "a find still has no library choices")
        #expect(findsGoInPlaylists(["\(playlistSongsExtension):1", "formPost:1"]))
        #expect(!findsGoInPlaylists(["\(playlistFoldersExtension):1"]))
    }

    @Test func picksAlbumsAndAlbumsFoundOnlineTakeFindsOnlyWithTheExtension() {
        let library = track("s:1")
        let find = track("find:ext-1")
        #expect(playlistAddable([library, find], isFind: { isFind($0.id) }, findsGoIn: false).map(\.id) == ["s:1"])
        #expect(playlistAddable([library, find], isFind: { isFind($0.id) }, findsGoIn: true).map(\.id) == ["s:1", "find:ext-1"])
        #expect(albumSongsToAdd([library], server: [library, find], findsGoIn: true).map(\.id) == ["s:1", "find:ext-1"])
        #expect(albumSongsToAdd([library], server: [library, find], findsGoIn: false).map(\.id) == ["s:1"])
        #expect(albumSongsToAdd([library], server: nil, findsGoIn: true).map(\.id) == ["s:1"])
        #expect(albumSongsToAdd([], server: [find], findsGoIn: true).map(\.id) == ["find:ext-1"], "an album found online")
    }

    @Test func anImportedCopyOffersNoRenameOrDeleteAndAPlaylistFilesWithFolders() {
        let imported = playlistActions(empty: false, imported: true, folders: true)
        #expect(!imported.contains(.rename))
        #expect(!imported.contains(.delete))
        #expect(imported.contains(.duplicate))
        #expect(imported.contains(.moveToFolder))
        #expect(!playlistActions(empty: false).contains(.moveToFolder))
        #expect(collectionMenuGroups(imported)[1] == [.pinToHome, .moveToFolder])
    }

    @Test func onlyActionAndNoticeListsRefuseFinds() {
        #expect(refusesFinds(UpkeepKind.action))
        #expect(refusesFinds(UpkeepKind.notice))
        #expect(!refusesFinds(UpkeepKind.request))
        #expect(!refusesFinds(nil))
        #expect(upkeepMark(true, kind: nil) == UpkeepKind.action, "an older server's upkeep list counts as an action list")
        #expect(upkeepMark(false, kind: UpkeepKind.notice) == nil)
    }

    @Test func aFindsMenuFollowsTheServersOutsideMusic() {
        var me = FamilyMe()
        me.abilities.addToLibrary = .request
        let saving = songActions(find: true, radio: false, findSongs: true, requestCopy: true,
                                 outsideAdd: outsideActions(nil, mode: .streamAndSave).add, savesOutside: true)
        #expect(saving == [.playNext, .addToQueue, .download, .requestCopy, .info, .findSongs])
        let streamOnly = outsideActions(nil, mode: .streamOnly)
        let plain = songActions(find: true, radio: false, findSongs: true, requestCopy: streamOnly.offersRequest,
                                outsideAdd: streamOnly.add, savesOutside: false)
        #expect(plain == [.playNext, .addToQueue, .outsideNote, .info])
        #expect(songMenuGroups(plain)[1] == [.outsideNote])
        let family = outsideActions(me, mode: .streamOnly)
        #expect(songActions(find: true, radio: false, findSongs: true, requestCopy: family.offersRequest,
                            outsideAdd: family.add, savesOutside: false) == [.playNext, .addToQueue, .download, .info])
        let off = outsideActions(me, mode: .off)
        #expect(songActions(find: true, radio: false, outsideAdd: off.add, savesOutside: false) == [.playNext, .addToQueue, .outsideNote, .info])
        let library = songActions(find: false, radio: false, upgrade: true, findSongs: true, savesOutside: false)
        #expect(!library.contains(.findFlac))
        #expect(!library.contains(.findSongs))
    }

    @Test func fixThisSongKeepsOnlyWhatSavesNothing() {
        let fixOnly = ["octoSongFix:1"]
        let versionsOnly = ["octoStreamVersions:1"]
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: true, isFind: false, isStation: false, savesOutside: false))
        #expect(!offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: false))
        #expect(offersSongFix(extensions: fixOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: true))
        #expect(offersSongFix(extensions: versionsOnly, signedIn: true, hasServerCopy: false, isFind: true, isStation: false, savesOutside: false))
    }
}
