package app.winters.octo.family

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FamilyChannelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @After
    fun english() = OctoStrings.setLocale(OctoLocale.En)

    @Test
    fun theChannelTakesTheNewLanguagesWordsWhenTheLanguageChanges() {
        OctoStrings.setLocale(OctoLocale.En)
        manager.createNotificationChannel(FamilyNotifier.channel())
        assertEquals("Family", manager.getNotificationChannel("family").name.toString())
        OctoStrings.setLocale(OctoLocale.Ru)
        FamilyNotifier.refreshChannel(context)
        val channel = manager.getNotificationChannel("family")
        assertEquals(OctoStrings.t("family.title"), channel.name.toString())
        assertEquals(OctoStrings.t("family.notice.channel_line"), channel.description)
        assertEquals("Семья", channel.name.toString())
    }

    @Test
    fun noChannelIsMadeBeforeTheFirstNotice() {
        manager.deleteNotificationChannel("family")
        FamilyNotifier.refreshChannel(context)
        assertNull(manager.getNotificationChannel("family"))
    }
}
