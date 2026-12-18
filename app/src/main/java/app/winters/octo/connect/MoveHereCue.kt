// The Move here cue: when earbuds or headphones connect while this phone is idle and another of
// the person's devices plays, one notification on the Octo Connect channel offers to move that
// music here. A tap takes it (through the playback service), and the cue goes away once that
// listening ends or changes. Nothing is posted without the notifications permission, and nothing
// at all while the playback service is stopped (there is no listener then).
package app.winters.octo.connect

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.winters.octo.design.OctoIcons
import app.winters.octo.i18n.OctoStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Earbuds or headphones just connected; [playingHere] says whether this phone plays now. */
fun interface HeadsetCue {
    fun earbudsIn(playingHere: Boolean)
}

/** When the cue shows and when it is taken back, apart from how it is shown. */
class MoveHereCues(
    private val offer: StateFlow<ConnectOffer>,
    scope: CoroutineScope,
    private val post: (ConnectOffer.Playing) -> Unit,
    private val cancel: () -> Unit,
    private val pauseWhenElsewhere: () -> Boolean = { true },
) : HeadsetCue {
    @Volatile private var shown: String? = null

    init {
        scope.launch {
            offer.collect { now ->
                val key = (now as? ConnectOffer.Playing)?.place?.let(::placeKey)
                if (shown != null && key != shown) {
                    shown = null
                    cancel()
                }
            }
        }
    }

    override fun earbudsIn(playingHere: Boolean) {
        if (playingHere || !pauseWhenElsewhere()) return
        val now = offer.value as? ConnectOffer.Playing ?: return
        shown = placeKey(now.place)
        post(now)
    }

    /** The cue's tap: whether the music it offered still plays where it said. */
    fun stillOffered(): Boolean = shown != null && (offer.value as? ConnectOffer.Playing)?.place?.let(::placeKey) == shown
}

/** The cue as a notification that starts [service] with [TAKE_HERE] when tapped. */
class MoveHereNotice(private val context: Context, private val service: Class<*>) {
    fun post(offer: ConnectOffer.Playing) {
        if (!canPost()) return
        val strings = OctoStrings.current
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, strings["connect.channel_name"], NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = strings["connect.channel_note"]
                },
            )
        }
        val take = PendingIntent.getService(
            context,
            REQUEST,
            Intent(context, service).setAction(TAKE_HERE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val place = offer.place
        val song = place.current?.let { ConnectWords.songLine(it.title, it.artist) }.orEmpty()
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(OctoIcons.SpeakerGroup)
            .setContentTitle(strings["connect.playing_on", "device" to place.name.ifBlank { strings["connect.devices"] }])
            .setContentText(song)
            .setContentIntent(take)
            .addAction(0, strings["connect.move_here"], take)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(ID, notification)
        } catch (e: SecurityException) {
            return
        }
    }

    fun cancel() {
        NotificationManagerCompat.from(context).cancel(ID)
    }

    private fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val TAKE_HERE = "app.winters.octo.connect.TAKE_HERE"
        private const val CHANNEL = "octo_connect"
        private const val ID = 20_941
        private const val REQUEST = 41
    }
}
