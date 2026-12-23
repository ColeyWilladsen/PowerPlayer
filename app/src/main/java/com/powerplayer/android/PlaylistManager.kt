package com.powerplayer.android

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

class PlaylistManager(private val folderScanner: FolderScanner) {
    fun libraryRoot(): MediaItem = browseableItem(
        mediaId = ROOT_ID,
        title = "PowerPlayer",
    )

    fun allSongsItem(): MediaItem = browseableItem(
        mediaId = ALL_SONGS_ID,
        title = "All songs",
    )

    fun foldersItem(): MediaItem = browseableItem(
        mediaId = FOLDERS_ID,
        title = "Folders",
    )

    fun folderItem(path: String): MediaItem = browseableItem(
        mediaId = folderId(path),
        title = path.substringAfterLast('/').ifEmpty { path },
    )

    fun trackItem(track: AudioTrack): MediaItem = MediaItem.Builder()
        .setMediaId(track.mediaId)
        .setUri(Uri.parse(track.contentUri))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .setDurationMs(track.durationMs)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build(),
        )
        .build()

    fun browseItem(mediaId: String): MediaItem? = when (mediaId) {
        ROOT_ID -> libraryRoot()
        ALL_SONGS_ID -> allSongsItem()
        FOLDERS_ID -> foldersItem()
        else -> when {
            mediaId.startsWith(AudioTrack.TRACK_ID_PREFIX) -> {
                val trackId = mediaId.removePrefix(AudioTrack.TRACK_ID_PREFIX)
                folderScanner.findTrack(trackId)?.let(::trackItem)
            }
            mediaId.startsWith(FOLDER_ID_PREFIX) -> {
                folderItem(Uri.decode(mediaId.removePrefix(FOLDER_ID_PREFIX)))
            }
            else -> null
        }
    }

    fun resolvePlayableItem(item: MediaItem): MediaItem? {
        if (item.localConfiguration != null) return item
        val trackId = item.mediaId.removePrefix(AudioTrack.TRACK_ID_PREFIX)
        if (!item.mediaId.startsWith(AudioTrack.TRACK_ID_PREFIX)) return null
        return folderScanner.findTrack(trackId)?.let(::trackItem)
    }

    fun queueForTrack(track: AudioTrack, folderTracks: List<AudioTrack>): PlaybackQueue {
        val queue = folderTracks.ifEmpty { listOf(track) }
        val selectedIndex = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        return PlaybackQueue(queue.map(::trackItem), selectedIndex)
    }

    fun folderId(path: String): String = FOLDER_ID_PREFIX + Uri.encode(path)

    companion object {
        const val ROOT_ID = "library_root"
        const val ALL_SONGS_ID = "all_songs"
        const val FOLDERS_ID = "folders"
        private const val FOLDER_ID_PREFIX = "folder:"
    }

    data class PlaybackQueue(
        val items: List<MediaItem>,
        val startIndex: Int,
    )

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
