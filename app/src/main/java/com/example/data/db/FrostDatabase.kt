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
        DesktopItemEntity::class,
        FreedRamDailyEntity::class,
        DisabledBootReceiverEntity::class,
        AppLaunchEventEntity::class,
        SmartDesktopExcludedEntity::class,
        HiddenAppEntity::class
    ],
    version = 9,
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

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `freed_ram_daily` (
                        `dateKey` TEXT NOT NULL,
                        `freedKb` INTEGER NOT NULL DEFAULT 0,
                        `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`dateKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `disabled_boot_receivers` (
                        `componentFlattened` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `receiverClass` TEXT NOT NULL,
                        `appLabel` TEXT NOT NULL,
                        `disabledAtMs` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`componentFlattened`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_launch_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `hourOfDay` INTEGER NOT NULL,
                        `isWeekend` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_app_launch_events_timestampMs` ON `app_launch_events` (`timestampMs`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_app_launch_events_packageName` ON `app_launch_events` (`packageName`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `smart_desktop_excluded` (
                        `packageName` TEXT NOT NULL,
                        `addedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `folders` ADD COLUMN `isLocked` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `hidden_apps` (
                        `packageName` TEXT NOT NULL,
                        `hiddenAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`)
                    )
                    """.trimIndent()
                )
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9
        )

        fun getInstance(context: Context): FrostDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    FrostDatabase::class.java,
                    "frost_launcher.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .fallbackToDestructiveMigrationFrom(true, 1)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
