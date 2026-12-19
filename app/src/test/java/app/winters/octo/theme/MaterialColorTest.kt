package app.winters.octo.theme

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.design.material.materialSchemeForSeed
import app.winters.octo.design.material.materialSurfaceArgb
import app.winters.octo.ui.settings.AccentSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MaterialColorTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun startEmpty() {
        context.getSharedPreferences("octo_theme", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun defaultMaterialColorIsOctoWithNoFakeCustomSaved() {
        assertEquals(MaterialColorChoice.Octo, MaterialColorChoice.Default)
        assertNotEquals(MaterialColorChoice.Wallpaper, MaterialColorChoice.Default)
        val store = ThemeStore(context)
        assertEquals(MaterialColorChoice.Octo, store.materialColor.value.choice)
        assertEquals(MaterialColorChoice.DefaultCustomArgb, store.materialColor.value.customArgb)
        assertFalse(store.materialColor.value.hasCustom)
    }

    @Test
    fun themeStorePersistsMaterialColorAndCustomArgbAcrossRuns() {
        val store = ThemeStore(context)
        store.pickMaterialColor(MaterialColorChoice.Coral)
        val afterCoral = ThemeStore(context).materialColor.value
        assertEquals(MaterialColorChoice.Coral, afterCoral.choice)
        assertFalse(afterCoral.hasCustom)

        store.pickMaterialColor(MaterialColorChoice.FromArt)
        assertEquals(MaterialColorChoice.FromArt, ThemeStore(context).materialColor.value.choice)

        store.pickMaterialCustom(0x00E05A47)
        val reloaded = ThemeStore(context).materialColor.value
        assertEquals(MaterialColorChoice.Custom, reloaded.choice)
        assertEquals(0xFFE05A47.toInt(), reloaded.customArgb)
        assertTrue(reloaded.hasCustom)

        // Switching to a preset keeps the user's saved custom color remembered.
        store.pickMaterialColor(MaterialColorChoice.Emerald)
        val afterPreset = ThemeStore(context).materialColor.value
        assertEquals(MaterialColorChoice.Emerald, afterPreset.choice)
        assertEquals(0xFFE05A47.toInt(), afterPreset.customArgb)
        assertTrue(afterPreset.hasCustom)
    }

    @Test
    fun wallpaperClampsToDefaultWhenNotOffered() {
        val store = ThemeStore(context)
        store.pickMaterialColor(MaterialColorChoice.Wallpaper, wallpaperOffered = false)
        assertEquals(MaterialColorChoice.Octo, store.materialColor.value.choice)

        store.pickMaterialColor(MaterialColorChoice.Wallpaper, wallpaperOffered = true)
        assertEquals(MaterialColorChoice.Wallpaper, store.materialColor.value.choice)

        // Writing accent cache must not clobber materialColor.
        store.see(AccentSeen(AccentChoice.Coral, null, glass = false))
        assertEquals(MaterialColorChoice.Wallpaper, store.materialColor.value.choice)
    }

    @Test
    @Config(sdk = [29])
    fun preApi31OffersMaterialYouButFallsBackWallpaperToDefaultSeed() {
        assertEquals(true, AppLook.materialOffered)
        assertEquals(false, AppLook.wallpaperOffered)
        val defaultSeed = MaterialColorChoice.Default.seedArgb!!
        val fallback = MaterialColorSettings(MaterialColorChoice.Wallpaper)
        val scheme = materialScheme(context, fallback, artSeed = null, dark = true)
        val expected = materialSchemeForSeed(defaultSeed, dark = true)
        assertEquals(expected.primary, scheme.primary)
        assertEquals(expected.surface.toArgb(), materialPageColor(context, fallback, artSeed = null, dark = true))
        assertEquals(materialSurfaceArgb(defaultSeed, dark = true), materialPageColor(context, fallback, artSeed = null, dark = true))
    }

    @Test
    fun fromArtUsesLiveCoverAndFallsBackWhenIdleOrGray() {
        val defaultSeed = MaterialColorChoice.Default.seedArgb!!
        val fromArt = MaterialColorSettings(MaterialColorChoice.FromArt)
        val redCover = 0xFFD93829.toInt()
        val blueCover = 0xFF2B6FD9.toInt()
        val grayCover = 0xFF808080.toInt()

        assertEquals(redCover, resolveMaterialSeedArgb(fromArt, artSeed = redCover))
        assertEquals(blueCover, resolveMaterialSeedArgb(fromArt, artSeed = blueCover))
        assertNotEquals(
            materialSchemeForSeed(resolveMaterialSeedArgb(fromArt, redCover), dark = true).primary,
            materialSchemeForSeed(resolveMaterialSeedArgb(fromArt, blueCover), dark = true).primary,
        )
        assertEquals(defaultSeed, resolveMaterialSeedArgb(fromArt, artSeed = null))
        assertEquals(defaultSeed, resolveMaterialSeedArgb(fromArt, artSeed = grayCover))
    }

    @Test
    fun firstFrameMaterialArtUsesSeenCacheUntilLiveSeedKnown() {
        val seen = 0xFFCC4422.toInt()
        val live = 0xFF2288CC.toInt()
        assertEquals(seen, firstFrameMaterialArt(MaterialColorChoice.FromArt, AccentSeed(null, seedKnown = false), seen))
        assertEquals(live, firstFrameMaterialArt(MaterialColorChoice.FromArt, AccentSeed(live, seedKnown = true), seen))
        assertNull(firstFrameMaterialArt(MaterialColorChoice.FromArt, AccentSeed(null, seedKnown = true), seen))
        assertNull(firstFrameMaterialArt(MaterialColorChoice.Octo, AccentSeed(live, seedKnown = true), seen))
    }

    @Test
    fun hexFormattingAndParsingHandleThreeSixEightDigitAndRejectSigned() {
        assertEquals("#5B76C9", formatHexColor(0xFF5B76C9.toInt()))
        assertEquals("#000A0F", formatHexColor(0x00000A0F))
        assertEquals(0xFF5B76C9.toInt(), parseHexColor("#5B76C9"))
        assertEquals(0xFF5B76C9.toInt(), parseHexColor("  5b76c9 \n"))
        assertEquals(0xFF0099FF.toInt(), parseHexColor("#09F"))
        assertEquals(0xFF5B76C9.toInt(), parseHexColor("#805B76C9"))
        assertEquals(0xFF5B76C9.toInt(), parseHexColor("0xFF5B76C9"))
        assertNull(parseHexColor(""))
        assertNull(parseHexColor("#-12345"))
        assertNull(parseHexColor("+000FF"))
        assertNull(parseHexColor("#12345"))
        assertNull(parseHexColor("#1234567"))
        assertNull(parseHexColor("#GGGGGG"))
    }
}
