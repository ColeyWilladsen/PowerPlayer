package com.powerplayer.android.library

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery

@Dao
interface AudioFileDao {
    @Query("SELECT * FROM audio_files WHERE fileId = :fileId LIMIT 1")
    suspend fun findById(fileId: String): AudioFileEntity?

    @Query("SELECT * FROM audio_files ORDER BY title COLLATE NOCASE ASC, fileId ASC")
    suspend fun getAll(): List<AudioFileEntity>

    @Query("SELECT COUNT(*) FROM audio_files")
    suspend fun count(): Int

    @Query(
        """
        SELECT * FROM audio_files
        WHERE folderId = :folderId
        ORDER BY title COLLATE NOCASE ASC, artist COLLATE NOCASE ASC,
                 album COLLATE NOCASE ASC, filename COLLATE NOCASE ASC, fileId ASC
        """,
    )
    suspend fun getDirectFiles(folderId: String): List<AudioFileEntity>

    @RawQuery
    suspend fun getRecursiveFiles(query: SupportSQLiteQuery): List<AudioFileEntity>

    @Query(
        """
        SELECT * FROM audio_files
        WHERE title LIKE '%' || :query || '%' COLLATE NOCASE
           OR artist LIKE '%' || :query || '%' COLLATE NOCASE
           OR album LIKE '%' || :query || '%' COLLATE NOCASE
        ORDER BY title COLLATE NOCASE ASC, fileId ASC
        """,
    )
    suspend fun search(query: String): List<AudioFileEntity>

    @Upsert
    suspend fun upsertAll(files: List<AudioFileEntity>)
}
