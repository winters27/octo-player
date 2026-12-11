package app.winters.octo.backup

import app.winters.octo.player.MemoryPrefs
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.player.StreamPrefs
import app.winters.octo.player.keys
import app.winters.octo.player.phoneThatRanAnOlderApp
import app.winters.octo.player.storedPrefs
import app.winters.octo.radio.DEFAULT_RADIO_DISCOVERY_PERCENT
import app.winters.octo.radio.RadioDiscovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RadioDiscoveryBackupTest {
    @get:Rule val folder = TemporaryFolder()

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    @After
    fun close() = runBlocking { job.cancelAndJoin() }

    private fun backupOf(player: String) = """{"kind": "octo-settings", "version": 1, "player": $player}"""

    @Test
    fun dataStoreRoundTripWritesBothKeysAndClamps() = runBlocking {
        val store = MemoryPrefs()
        val settings = PlayerSettings(store)

        settings.setRadioDiscoveryPercent(75)
        assertEquals(75, store.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.MostlyNew.name, store.keys()["radio_discovery"])
        assertEquals(75, settings.prefs.first().radioDiscoveryPercent)
        assertEquals(75, settings.prefs.first().radioTuning.discoveryPercent)

        settings.setRadioDiscoveryPercent(120)
        assertEquals(100, store.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.MostlyNew.name, store.keys()["radio_discovery"])

        settings.setRadioDiscoveryPercent(-10)
        assertEquals(0, store.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.LibraryOnly.name, store.keys()["radio_discovery"])

        settings.setRadioDiscoveryPercent(37)
        assertEquals(37, store.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.Balanced.name, store.keys()["radio_discovery"])
        assertEquals(37, settings.prefs.first().radioDiscoveryPercent)

        settings.restore(PlayerPrefs(radioDiscoveryPercent = 80), StreamPrefs())
        assertEquals(80, store.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.MostlyNew.name, store.keys()["radio_discovery"])
        assertEquals(80, settings.prefs.first().radioDiscoveryPercent)
    }

    @Test
    fun rawKeyReadUpgradesAbsentAndBalancedAndPreservesExplicitPresets() = runBlocking {
        suspend fun read(keys: Map<String, Any>): PlayerPrefs =
            PlayerSettings(MemoryPrefs(storedPrefs(keys))).prefs.first()

        assertEquals(DEFAULT_RADIO_DISCOVERY_PERCENT, read(emptyMap()).radioDiscoveryPercent)
        assertEquals(50, read(mapOf("radio_discovery" to RadioDiscovery.Balanced.name)).radioDiscoveryPercent)
        assertEquals(0, read(mapOf("radio_discovery" to RadioDiscovery.LibraryOnly.name)).radioDiscoveryPercent)
        assertEquals(15, read(mapOf("radio_discovery" to RadioDiscovery.ALittle.name)).radioDiscoveryPercent)
        assertEquals(60, read(mapOf("radio_discovery" to RadioDiscovery.Lots.name)).radioDiscoveryPercent)
        assertEquals(85, read(mapOf("radio_discovery" to RadioDiscovery.MostlyNew.name)).radioDiscoveryPercent)

        assertEquals(80, read(mapOf("radio_discovery_percent" to 80)).radioDiscoveryPercent)
    }

    @Test
    fun downgradeMismatchReconcilesOnceOnFirstDataStoreRead() = runBlocking {
        val downgraded = phoneThatRanAnOlderApp(
            folder.newFolder(),
            scope,
            mapOf("radio_discovery_percent" to 80, "radio_discovery" to RadioDiscovery.ALittle.name),
        )
        val reconciled = PlayerSettings(downgraded).prefs.first()
        assertEquals(15, reconciled.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.ALittle, reconciled.radioDiscovery)
        assertEquals(15, downgraded.keys()["radio_discovery_percent"])
        assertEquals(RadioDiscovery.ALittle.name, downgraded.keys()["radio_discovery"])

        val percentOnly = phoneThatRanAnOlderApp(
            folder.newFolder(),
            scope,
            mapOf("radio_discovery_percent" to 80),
        )
        val preserved = PlayerSettings(percentOnly).prefs.first()
        assertEquals(80, preserved.radioDiscoveryPercent)
        assertEquals(80, percentOnly.keys()["radio_discovery_percent"])
    }

    @Test
    fun backupSerializerWritesBothKeysAndRestoresOldAndNewBackups() {
        val encoded = encodeBackup(Backup(player = PlayerBackup(PlayerPrefs(radioDiscoveryPercent = 80))))
        val playerObj = Json.parseToJsonElement(encoded).jsonObject.getValue("player").jsonObject
        assertEquals(80, playerObj["radioDiscoveryPercent"]?.jsonPrimitive?.int)
        assertEquals(RadioDiscovery.MostlyNew.name, playerObj["radioDiscovery"]?.jsonPrimitive?.content)

        fun decodePrefs(playerJson: String): PlayerPrefs =
            (decodeBackup(backupOf(playerJson)) as BackupRead.Read).backup.player!!.prefs

        assertEquals(80, decodePrefs("""{"radioDiscoveryPercent": 80}""").radioDiscoveryPercent)
        assertEquals(RadioDiscovery.MostlyNew, decodePrefs("""{"radioDiscoveryPercent": 80}""").radioDiscovery)

        assertEquals(50, decodePrefs("""{}""").radioDiscoveryPercent)
        assertEquals(50, decodePrefs("""{"radioDiscovery": "Balanced"}""").radioDiscoveryPercent)
        assertEquals(0, decodePrefs("""{"radioDiscovery": "LibraryOnly"}""").radioDiscoveryPercent)
        assertEquals(15, decodePrefs("""{"radioDiscovery": "ALittle"}""").radioDiscoveryPercent)
        assertEquals(60, decodePrefs("""{"radioDiscovery": "Lots"}""").radioDiscoveryPercent)
        assertEquals(85, decodePrefs("""{"radioDiscovery": "MostlyNew"}""").radioDiscoveryPercent)

        val downgraded = decodePrefs("""{"radioDiscoveryPercent": 80, "radioDiscovery": "ALittle"}""")
        assertEquals(15, downgraded.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.ALittle, downgraded.radioDiscovery)

        assertEquals(37, decodePrefs("""{"radioDiscoveryPercent": 37, "radioDiscovery": "Balanced"}""").radioDiscoveryPercent)
    }
}
