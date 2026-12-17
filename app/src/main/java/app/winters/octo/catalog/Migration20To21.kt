package app.winters.octo.catalog

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Keep the stage in step with the source, including a save in progress.
val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (table in listOf("source_track", "stage_track", "online_song", "playlist_entry", "server_entry")) {
            db.execSQL("ALTER TABLE `$table` ADD COLUMN `artistCredits` TEXT NOT NULL DEFAULT ''")
        }
    }
}
