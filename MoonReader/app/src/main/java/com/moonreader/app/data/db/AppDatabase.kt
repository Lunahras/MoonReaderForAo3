package com.moonreader.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        WorkEntity::class, ChapterEntity::class, ToReadEntity::class, QueueEntity::class,
        LocalHistoryEntity::class, SavedSearchEntity::class, BlockedTagEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): MoonDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "moonreader.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
