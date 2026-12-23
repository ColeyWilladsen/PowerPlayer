package com.powerplayer.android

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.powerplayer.android.library.AudioFileEntity
import com.powerplayer.android.library.FolderEntity
import com.powerplayer.android.library.MusicLibraryRepository
import java.util.ArrayDeque
import java.util.Locale

data class TemporaryPlaylist(
    val folderId: String,
    val mediaItems: List<MediaItem>,
)

class PlaylistManager {
    fun libraryRoot(): MediaItem = browseableItem(
        mediaId = ROOT_ID,
        title = "PowerPlayer",
    )

    fun foldersCategory(): MediaItem = browseableItem(
        mediaId = FOLDERS_ID,
        title = FOLDERS_TITLE,
    )

    fun folderItem(folder: FolderEntity): MediaItem = browseableItem(
        mediaId = folderMediaId(folder.folderId),
        title = folder.folderName,
        isPlayable = true,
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

    suspend fun createFolderPlaylist(
        folderId: String,
        musicLibrary: MusicLibraryRepository,
        shuffle: Boolean = false,
    ): TemporaryPlaylist {
        val root = requireNotNull(musicLibrary.findFolderById(folderId)) {
            "Unknown indexed folder: $folderId"
        }
        val folders = listOf(root) + musicLibrary.getDescendantFolders(folderId)
        val folderIds = folders.mapTo(HashSet(), FolderEntity::folderId)
        val childrenByParent = folders
            .asSequence()
            .filter { it.parentFolderId in folderIds }
            .groupBy(FolderEntity::parentFolderId)
        val filesByFolder = musicLibrary.getRecursiveAudioFiles(folderId)
            .asSequence()
            .filter { it.scanError == null }
            .distinctBy(AudioFileEntity::fileId)
            .groupBy(AudioFileEntity::folderId)
        val orderedFiles = ArrayList<AudioFileEntity>()
        val pendingFolders = ArrayDeque<FolderEntity>()
        pendingFolders.addLast(root)
        while (pendingFolders.isNotEmpty()) {
            val folder = pendingFolders.removeLast()
            orderedFiles += filesByFolder[folder.folderId]
                .orEmpty()
                .sortedWith(
                    compareBy<AudioFileEntity> { it.trackNumber ?: Int.MAX_VALUE }
                        .thenBy { it.filename.lowercase(Locale.ROOT) }
                        .thenBy(AudioFileEntity::fileId),
                )
            val children = childrenByParent[folder.folderId]
                .orEmpty()
                .sortedWith(
                    compareBy<FolderEntity> { it.folderName.lowercase(Locale.ROOT) }
                        .thenBy(FolderEntity::folderId),
                )
            children.asReversed().forEach(pendingFolders::addLast)
        }

        val playlistItems = orderedFiles.map(::trackItem)
        return TemporaryPlaylist(
            folderId = folderId,
            mediaItems = if (shuffle) playlistItems.shuffled() else playlistItems,
        )
    }

    suspend fun restoreFolderPlaylist(
        folderId: String,
        savedTrackIds: List<String>?,
        musicLibrary: MusicLibraryRepository,
    ): TemporaryPlaylist {
        val currentPlaylist = createFolderPlaylist(folderId, musicLibrary)
        if (savedTrackIds == null) return currentPlaylist

        val currentItemsByTrackId = currentPlaylist.mediaItems.associateBy { item ->
            trackIdFromMediaId(item.mediaId)
        }
        return currentPlaylist.copy(
            mediaItems = savedTrackIds.mapNotNull(currentItemsByTrackId::get),
        )
    }

    fun folderIdFromMediaId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(FOLDER_ID_PREFIX) }
            ?.removePrefix(FOLDER_ID_PREFIX)

    fun trackIdFromMediaId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(TRACK_ID_PREFIX) }
            ?.removePrefix(TRACK_ID_PREFIX)

    companion object {
        const val ROOT_ID = "library_root"
        const val FOLDERS_ID = "library_folders"
        const val FOLDERS_TITLE = "Folders"
        private const val FOLDER_ID_PREFIX = "folder:"
        private const val TRACK_ID_PREFIX = "track:"

        fun folderMediaId(folderId: String): String = "$FOLDER_ID_PREFIX$folderId"

        fun trackMediaId(fileId: String): String = "$TRACK_ID_PREFIX$fileId"
    }

    private fun browseableItem(
        mediaId: String,
        title: String,
        isPlayable: Boolean = false,
    ): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(isPlayable)
                    .build(),
            )
            .build()
}
