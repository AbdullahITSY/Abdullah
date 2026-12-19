package com.misterdownloadmanager.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadEntity::class, HlsSegmentEntity::class, QueueEntity::class, PlaylistEntity::class],
    version = 7,
    exportSchema = false,
)
@TypeConverters(VdmTypeConverters::class)
abstract class VdmDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: VdmDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN sourceApp TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN ytDlpFormatId TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN ytDlpAudioOnlyExt TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN ytDlpSubtitleLang TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN ytDlpEmbedSubtitles INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN partialFilePath TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN lastAppendedSegmentIndex INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE downloads ADD COLUMN activeThreads INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN lastPlaybackPositionMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN totalDurationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN downloadedDurationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN waitingForRefresh INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN refreshRequestedAtMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN torrentSequential INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN torrentSelectedFilesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN seedCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN peerCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN uploadSpeedBytesPerSec INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN conversionStage TEXT")
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN playlistId TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN playlistIndex INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN mediaPayloadJson TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN secondaryAudioJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN subtitlesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN subtitleMode TEXT NOT NULL DEFAULT 'external'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN diagnosticLogPath TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN preserveTsOnFail INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlists` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `sourceApp` TEXT,
                        `totalItems` INTEGER NOT NULL DEFAULT 0,
                        `completedItems` INTEGER NOT NULL DEFAULT 0,
                        `failedItems` INTEGER NOT NULL DEFAULT 0,
                        `isPaused` INTEGER NOT NULL DEFAULT 0,
                        `createdAtMs` INTEGER NOT NULL DEFAULT 0,
                        `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): VdmDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VdmDatabase::class.java,
                    "vdm.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
