package com.meera.edits.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [ProjectEntity::class, SourceEntity::class, OutputEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun sourceDao(): SourceDao
    abstract fun outputDao(): OutputDao
}
