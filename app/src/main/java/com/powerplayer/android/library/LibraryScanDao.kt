package com.powerplayer.android.library

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface LibraryScanDao {
    @Query("DELETE FROM scan_folder_ids")
    suspend fun clearFolderIds()

    @Query("DELETE FROM scan_audio_ids")
    suspend fun clearAudioIds()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderIds(ids: List<ScanFolderIdEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudioIds(ids: List<ScanAudioIdEntity>)

    @Query("DELETE FROM audio_files WHERE fileId NOT IN (SELECT fileId FROM scan_audio_ids)")
    suspend fun deleteUnseenAudioFiles()

    @Query("DELETE FROM folders WHERE folderId NOT IN (SELECT folderId FROM scan_folder_ids)")
    suspend fun deleteUnseenFolders()
}
