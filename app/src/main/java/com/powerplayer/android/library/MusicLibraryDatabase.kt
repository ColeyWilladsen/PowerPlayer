package com.powerplayer.android.library

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        FolderEntity::class,
        AudioFileEntity::class,
        ScanFolderIdEntity::class,
        ScanAudioIdEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(LibraryTypeConverters::class)
abstract class MusicLibraryDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao

    abstract fun audioFileDao(): AudioFileDao

    abstract fun libraryScanDao(): LibraryScanDao

    companion object {
        fun create(context: Context): MusicLibraryDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MusicLibraryDatabase::class.java,
                "powerplayer-library.db",
            ).build()
    }
}
