package com.misterdownloadmanager.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [DownloadEntity::class, HlsSegmentEntity::class, QueueEntity::class],
    version = 1,
    exportSchema = false,
)
@TypeConverters(VdmTypeConverters::class)
abstract class VdmDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: VdmDatabase? = null

        fun getInstance(context: Context): VdmDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VdmDatabase::class.java,
                    "vdm.db",
                )
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
