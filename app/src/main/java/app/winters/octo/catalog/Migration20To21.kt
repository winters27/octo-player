package app.winters.octo.catalog

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Version 21: one playlist column for read-only server playlists (smart
// playlists, file-backed playlists, and other users' public playlists).
// Column only: nothing is copied or seeded here, so the upgrade asks for
// little room (UpgradeGuard).
val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `playlist` ADD COLUMN `serverReadOnly` INTEGER NOT NULL DEFAULT 0")
    }
}
