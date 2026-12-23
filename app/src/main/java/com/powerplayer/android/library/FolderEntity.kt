package com.powerplayer.android.library

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "folders",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["folderId"],
            childColumns = ["parentFolderId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("parentFolderId"),
        Index("normalizedName"),
        Index("folderName"),
        Index(value = ["documentUri"], unique = true),
    ],
)
data class FolderEntity(
    @PrimaryKey val folderId: String,
    val folderName: String,
    val parentFolderId: String?,
    val documentUri: String,
    val relativePath: String,
    val directTrackCount: Int,
    val recursiveTrackCount: Int,
    val lastIndexed: Long,
    val normalizedName: String,
    val artworkReferences: List<String>,
)
