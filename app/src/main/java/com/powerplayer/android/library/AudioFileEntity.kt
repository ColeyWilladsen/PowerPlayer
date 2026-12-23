package com.powerplayer.android.library

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "audio_files",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["folderId"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("folderId"),
        Index("title"),
        Index(value = ["documentUri"], unique = true),
    ],
)
data class AudioFileEntity(
    @PrimaryKey val fileId: String,
    val folderId: String,
    val documentUri: String,
    val filename: String,
    val title: String,
    val artist: String,
    val album: String,
    val trackNumber: Int?,
    val duration: Long,
    val format: String,
    val mimeType: String,
    val fileSize: Long,
    val lastModified: Long,
    val artworkReference: String?,
    val scanError: String?,
)
