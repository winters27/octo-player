package app.winters.octo.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import app.winters.octo.R
import app.winters.octo.i18n.OctoStrings

// Four shortcuts on the home screen that start music without opening the
// app. Updated whenever placed or when the app language changes.
class QuickPlayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_quick_play).apply {
            tiles.forEach { (id, pick) ->
                setTextViewText(id, quickPlayTileLabel(pick))
                setOnClickPendingIntent(id, commandIntent(context, WidgetCommand.Quick(pick)))
            }
        }
        manager.updateAppWidget(appWidgetIds, views)
    }

    private val tiles = listOf(
        R.id.widget_quick_liked to QuickPick.Liked,
        R.id.widget_quick_recent to QuickPick.RecentlyAdded,
        R.id.widget_quick_mix to QuickPick.AlbumMix,
        R.id.widget_quick_resume to QuickPick.Resume,
    )
}

fun quickPlayTileLabel(pick: QuickPick): String {
    val key = when (pick) {
        QuickPick.Liked -> "shortcut.liked"
        QuickPick.RecentlyAdded -> "shortcut.recent"
        QuickPick.AlbumMix -> "shortcut.mix"
        QuickPick.Resume -> "shortcut.resume"
    }
    return OctoStrings.currentNonReactive()[key]
}
