package com.example.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        DownloadEntity::class,
        SegmentEntity::class,
        BookmarkEntity::class,
        HistoryEntity::class,
        TabEntity::class,
        PasswordEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class D1dmDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun browserDao(): BrowserDao
    abstract fun passwordDao(): PasswordDao

    companion object {
        fun create(context: Context): D1dmDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                D1dmDatabase::class.java,
                "d1dm.db"
            ).fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
