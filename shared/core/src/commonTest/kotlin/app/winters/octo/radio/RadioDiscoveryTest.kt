package app.winters.octo.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioDiscoveryTest {
    @Test
    fun legacyMappingAndDefaultUpgrade() {
        assertEquals(50, DEFAULT_RADIO_DISCOVERY_PERCENT)
        assertEquals(50, resolveRadioDiscoveryPercent(null, null))
        assertEquals(50, resolveRadioDiscoveryPercent(null, RadioDiscovery.Balanced.name))
        assertEquals(0, resolveRadioDiscoveryPercent(null, RadioDiscovery.LibraryOnly.name))
        assertEquals(15, resolveRadioDiscoveryPercent(null, RadioDiscovery.ALittle.name))
        assertEquals(60, resolveRadioDiscoveryPercent(null, RadioDiscovery.Lots.name))
        assertEquals(85, resolveRadioDiscoveryPercent(null, RadioDiscovery.MostlyNew.name))
    }

    @Test
    fun legacyMirrorRoundTripsAllPresets() {
        for (preset in RadioDiscovery.entries) {
            val percent = legacyRadioDiscoveryPercent(preset.name)
            assertEquals(preset, legacyRadioDiscoveryMirror(percent))
            assertFalse(needsDiscoveryReconcile(percent, preset.name))
        }
        assertEquals(RadioDiscovery.LibraryOnly, legacyRadioDiscoveryMirror(0))
        assertEquals(RadioDiscovery.ALittle, legacyRadioDiscoveryMirror(1))
        assertEquals(RadioDiscovery.ALittle, legacyRadioDiscoveryMirror(25))
        assertEquals(RadioDiscovery.Balanced, legacyRadioDiscoveryMirror(26))
        assertEquals(RadioDiscovery.Balanced, legacyRadioDiscoveryMirror(50))
        assertEquals(RadioDiscovery.Balanced, legacyRadioDiscoveryMirror(54))
        assertEquals(RadioDiscovery.Lots, legacyRadioDiscoveryMirror(55))
        assertEquals(RadioDiscovery.Lots, legacyRadioDiscoveryMirror(74))
        assertEquals(RadioDiscovery.MostlyNew, legacyRadioDiscoveryMirror(75))
        assertEquals(RadioDiscovery.MostlyNew, legacyRadioDiscoveryMirror(100))
    }

    @Test
    fun rawPresenceAndDowngradeReconciliation() {
        assertFalse(needsDiscoveryReconcile(80, null))
        assertEquals(80, resolveRadioDiscoveryPercent(80, null))
        assertEquals(0, resolveRadioDiscoveryPercent(0, null))

        assertFalse(needsDiscoveryReconcile(75, RadioDiscovery.MostlyNew.name))
        assertEquals(75, resolveRadioDiscoveryPercent(75, RadioDiscovery.MostlyNew.name))
        assertFalse(needsDiscoveryReconcile(37, RadioDiscovery.Balanced.name))
        assertEquals(37, resolveRadioDiscoveryPercent(37, RadioDiscovery.Balanced.name))

        assertTrue(needsDiscoveryReconcile(80, RadioDiscovery.ALittle.name))
        assertEquals(15, resolveRadioDiscoveryPercent(80, RadioDiscovery.ALittle.name))

        assertEquals(100, resolveRadioDiscoveryPercent(140, null))
        assertEquals(0, resolveRadioDiscoveryPercent(-10, null))
    }

    @Test
    fun quickStartAndSummariesAndRatioCopy() {
        assertEquals(75, discoveryQuickStartPercent(0))
        assertEquals(75, discoveryQuickStartPercent(50))
        assertEquals(75, discoveryQuickStartPercent(70))
        assertEquals(100, discoveryQuickStartPercent(75))
        assertEquals(100, discoveryQuickStartPercent(100))

        assertEquals("Song radio from your library", radioDiscoverySummary(0, libraryOnly = false))
        assertEquals("Song radio from your library", radioDiscoverySummary(75, libraryOnly = true))
        assertEquals("Song radio balanced (50%)", radioDiscoverySummary(50, libraryOnly = false))
        assertEquals("Song radio discovery (75%)", radioDiscoverySummary(75, libraryOnly = false))
        assertEquals("Song radio all new (100%)", radioDiscoverySummary(100, libraryOnly = false))
        assertEquals("Song radio 37% new", radioDiscoverySummary(37, libraryOnly = false))

        assertEquals("Only songs already in your library", discoveryRatioCopy(0))
        assertEquals("About 1 of every 2 songs will be new to you", discoveryRatioCopy(50))
        assertEquals("About 3 of every 4 songs will be new to you", discoveryRatioCopy(75))
        assertEquals("Only songs you do not own yet", discoveryRatioCopy(100))
        assertEquals("Only familiar songs", discoveryRatioCopy(0, adminCopy = true))
        assertEquals("Only songs new to the listener", discoveryRatioCopy(100, adminCopy = true))
    }
}
