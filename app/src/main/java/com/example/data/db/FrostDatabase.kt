package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AppEntryEntity::class,
        FrozenAppEntity::class,
        FolderEntity::class,
        ClassifierOverrideEntity::class,
        PendingSuspendEntity::class,
        DesktopItemEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class FrostDatabase : RoomDatabase() {
    abstract fun frostDao(): FrostDao

    companion object {
        @Volatile
        private var INSTANCE: FrostDatabase? = null

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `desktop_items` (
                        `id` TEXT NOT NULL,
                        `itemType` TEXT NOT NULL,
                        `packageName` TEXT,
                        `folderId` TEXT,
                        `page` INTEGER NOT NULL,
                        `column` INTEGER NOT NULL,
                        `row` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_desktop_items_cell` ON `desktop_items` (`page`, `column`, `row`)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `app_entries` ADD COLUMN `launchCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `frozen_apps` ADD COLUMN `launchCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `windowWidthDp` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `windowHeightDp` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `sizePreset` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `sortMode` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `minimizedSpanX` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `minimizedSpanY` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `titleScaleOverride` REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `desktop_items` ADD COLUMN `spanX` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `desktop_items` ADD COLUMN `spanY` INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `desktop_items` ADD COLUMN `widgetType` TEXT")
                db.execSQL("ALTER TABLE `desktop_items` ADD COLUMN `widgetConfigJson` TEXT")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `desktop_items` ADD COLUMN `zOrder` INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): FrostDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    FrostDatabase::class.java,
                    "frost_launcher.db"
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .fallbackToDestructiveMigrationFrom(true, 1)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
