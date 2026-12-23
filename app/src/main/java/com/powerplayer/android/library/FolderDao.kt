package com.powerplayer.android.library

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders WHERE folderId = :folderId LIMIT 1")
    suspend fun findById(folderId: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE parentFolderId IS NULL LIMIT 1")
    suspend fun findRoot(): FolderEntity?

    @Query("SELECT * FROM folders ORDER BY relativePath COLLATE NOCASE ASC, folderId ASC")
    suspend fun getAll(): List<FolderEntity>

    @Query(
        """
        SELECT * FROM folders
        WHERE parentFolderId = :parentFolderId
        ORDER BY folderName COLLATE NOCASE ASC, folderId ASC
        """,
    )
    suspend fun getChildren(parentFolderId: String): List<FolderEntity>

    @Query("SELECT COUNT(*) FROM folders")
    suspend fun count(): Int

    @Query(
        """
        SELECT * FROM folders
        WHERE folderName = :name
        ORDER BY relativePath COLLATE NOCASE ASC, folderId ASC
        """,
    )
    suspend fun findByExactName(name: String): List<FolderEntity>

    @Query(
        """
        SELECT * FROM folders
        WHERE folderName COLLATE NOCASE = :name COLLATE NOCASE
        ORDER BY relativePath COLLATE NOCASE ASC, folderId ASC
        """,
    )
    suspend fun findByCaseInsensitiveName(name: String): List<FolderEntity>

    @Query(
        """
        SELECT * FROM folders
        WHERE normalizedName = :normalizedName
        ORDER BY relativePath COLLATE NOCASE ASC, folderId ASC
        """,
    )
    suspend fun findByNormalizedName(normalizedName: String): List<FolderEntity>

    @Query(
        """
        SELECT * FROM folders
        WHERE instr(normalizedName, :normalizedPart) > 0
        ORDER BY relativePath COLLATE NOCASE ASC, folderId ASC
        """,
    )
    suspend fun findByNormalizedPart(normalizedPart: String): List<FolderEntity>

    @Query("SELECT normalizedName FROM folders GROUP BY normalizedName HAVING COUNT(*) > 1")
    suspend fun getDuplicateNormalizedNames(): List<String>

    @RawQuery
    suspend fun getDescendants(query: SupportSQLiteQuery): List<FolderEntity>

    @Upsert
    suspend fun upsertAll(folders: List<FolderEntity>)
}
