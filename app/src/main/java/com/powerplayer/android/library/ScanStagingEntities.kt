package com.powerplayer.android.library

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "scan_folder_ids")
data class ScanFolderIdEntity(@PrimaryKey val folderId: String)

@Entity(tableName = "scan_audio_ids")
data class ScanAudioIdEntity(@PrimaryKey val fileId: String)
