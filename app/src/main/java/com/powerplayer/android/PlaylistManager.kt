package com.powerplayer.android

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.powerplayer.android.library.AudioFileEntity
import com.powerplayer.android.library.FolderEntity

class PlaylistManager {
    fun libraryRoot(): MediaItem = browseableItem(
        mediaId = ROOT_ID,
        title = "PowerPlayer",
    )

    fun folderItem(folder: FolderEntity): MediaItem = browseableItem(
        mediaId = folderMediaId(folder.folderId),
        title = folder.folderName,
    )

    fun trackItem(file: AudioFileEntity): MediaItem = MediaItem.Builder()
        .setMediaId(trackMediaId(file.fileId))
        .setUri(Uri.parse(file.documentUri))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(file.title)
                .setArtist(file.artist)
                .setAlbumTitle(file.album)
                .setDurationMs(file.duration)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build(),
        )
        .build()

    fun folderIdFromMediaId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(FOLDER_ID_PREFIX) }
            ?.removePrefix(FOLDER_ID_PREFIX)

    fun trackIdFromMediaId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(TRACK_ID_PREFIX) }
            ?.removePrefix(TRACK_ID_PREFIX)

    companion object {
        const val ROOT_ID = "library_root"
        private const val FOLDER_ID_PREFIX = "folder:"
        private const val TRACK_ID_PREFIX = "track:"

        fun folderMediaId(folderId: String): String = "$FOLDER_ID_PREFIX$folderId"

        fun trackMediaId(fileId: String): String = "$TRACK_ID_PREFIX$fileId"
    }

    private fun browseableItem(mediaId: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()
}
