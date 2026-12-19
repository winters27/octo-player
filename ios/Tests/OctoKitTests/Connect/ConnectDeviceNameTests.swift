// The phone's Connect name lives in a file of its own that backups leave out: a name kept in the
// backed-up player defaults moves there once and leaves them, a new name never goes back there,
// and Octo's own backup carries the two Remote control switches but never the name.
import Foundation
import Testing
@testable import OctoKit

@Suite struct ConnectDeviceNameTests {
    private func place() -> (URL, UserDefaults, String) {
        let suite = "connect-name-\(UUID().uuidString)"
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(suite, isDirectory: true)
        return (folder, UserDefaults(suiteName: suite)!, suite)
    }

    @Test func aNameKeptInTheBackedUpDefaultsMovesToItsOwnFileOnce() throws {
        let (folder, defaults, suite) = place()
        defer {
            try? FileManager.default.removeItem(at: folder)
            defaults.removePersistentDomain(forName: suite)
        }
        defaults.set("Kitchen", forKey: "connect_device_name")
        let store = ConnectDeviceName(folder: folder, legacy: defaults, legacyKey: "connect_device_name")
        #expect(store.read() == "Kitchen")
        #expect(defaults.string(forKey: "connect_device_name") == nil)
        #expect(String(decoding: try Data(contentsOf: store.file), as: UTF8.self) == "Kitchen")

        store.write("Bedroom")
        #expect(defaults.string(forKey: "connect_device_name") == nil)
        #expect(ConnectDeviceName(folder: folder, legacy: defaults, legacyKey: "connect_device_name").read() == "Bedroom")
        store.write("")
        #expect(store.read() == "")
    }

    @Test func noNameAnywhereIsEmpty() {
        let (folder, defaults, suite) = place()
        defer { defaults.removePersistentDomain(forName: suite) }
        #expect(ConnectDeviceName(folder: folder, legacy: defaults, legacyKey: "connect_device_name").read() == "")
        #expect(!FileManager.default.fileExists(atPath: folder.path))
    }

    #if canImport(Darwin)
    @Test func theFileAndItsFolderAreLeftOutOfBackups() throws {
        let (folder, defaults, suite) = place()
        defer {
            try? FileManager.default.removeItem(at: folder)
            defaults.removePersistentDomain(forName: suite)
        }
        let store = ConnectDeviceName(folder: folder, legacy: defaults, legacyKey: "connect_device_name")
        store.write("Phone")
        #expect(try store.file.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
        #expect(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    }
    #endif

    @Test func theAppKeepsTheNameInTheFileAndOctosBackupOnlyTheSwitches() throws {
        let settings = try SourceText.read("Octo/Settings/AppSettings.swift")
        #expect(settings.contains("ConnectDeviceName(folder: ConnectDeviceName.defaultFolder()"))
        #expect(!settings.contains("playerStore.set(kept, forKey: Keys.connectDeviceName)"))
        #expect(!settings.contains("string(forKey: Keys.connectDeviceName)"))
        let code = try SourceText.read("OctoKit/Connect/ConnectDeviceName.swift")
        #expect(code.contains("values.isExcludedFromBackup = true"))
        let shape = try SourceText.read("OctoKit/Settings/BackupShape.swift")
        #expect(shape.contains("BackupField(\"remoteControl\", .flag)"))
        #expect(shape.contains("BackupField(\"remotePauseElsewhere\", .flag)"))
        #expect(!shape.contains("connectDeviceName"))
        #expect(!shape.contains("connect_device_name"))
    }
}
