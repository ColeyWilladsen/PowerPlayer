package com.powerplayer.android

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaLibraryService() {
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private lateinit var player: ExoPlayer
    private lateinit var librarySession: MediaLibrarySession
    private lateinit var folderScanner: FolderScanner
    private lateinit var playlistManager: PlaylistManager
    private lateinit var voiceSearchHandler: VoiceSearchHandler
    private lateinit var settingsRepository: SettingsRepository

    override fun onCreate() {
        super.onCreate()
        folderScanner = FolderScanner(this)
        playlistManager = PlaylistManager(folderScanner)
        voiceSearchHandler = VoiceSearchHandler()
        settingsRepository = SettingsRepository(this)

        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    savePlaybackState()
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    savePlaybackState()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) savePlaybackState()
                }
            })
        }

        val activityIntent = Intent(this, MainActivity::class.java)
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        librarySession = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession =
        librarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        savePlaybackState()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        savePlaybackState()
        librarySession.release()
        player.release()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun savePlaybackState() {
        if (!::player.isInitialized || !::settingsRepository.isInitialized) return
        settingsRepository.savePlaybackState(
            player.currentMediaItem?.mediaId,
            player.currentPosition,
        )
    }

    private fun resolvePlayableItem(item: MediaItem): MediaItem? {
        playlistManager.resolvePlayableItem(item)?.let { return it }

        val tracks = folderScanner.getAllTracks()
        val query = item.requestMetadata.searchQuery.orEmpty()
        if (query.isBlank()) {
            val savedTrackId = settingsRepository.lastPlayedTrackId
                ?.takeIf { it.startsWith(AudioTrack.TRACK_ID_PREFIX) }
                ?.removePrefix(AudioTrack.TRACK_ID_PREFIX)
            return tracks.firstOrNull { it.id == savedTrackId }
                ?.let(playlistManager::trackItem)
                ?: tracks.firstOrNull()?.let(playlistManager::trackItem)
        }

        return voiceSearchHandler.search(tracks, query)
            .firstOrNull()
            ?.let(playlistManager::trackItem)
    }

    private fun <T> submitOnIo(block: () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        ioExecutor.execute {
            try {
                future.set(block())
            } catch (exception: Exception) {
                future.setException(exception)
            }
        }
        return future
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (!controller.isTrusted) {
                result
                    .setAvailablePlayerCommands(
                        MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_PLAYER_COMMANDS,
                    )
                    .setAvailableSessionCommands(
                        MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_AND_LIBRARY_COMMANDS,
                    )
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(result.build())
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            com.google.common.util.concurrent.Futures.immediateFuture(
                LibraryResult.ofItem(playlistManager.libraryRoot(), params),
            )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = submitOnIo {
            LibraryResult.ofItemList(
                pageItems(getChildren(parentId), page, pageSize),
                params,
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = submitOnIo {
            val item = playlistManager.browseItem(mediaId)
            if (item == null) {
                LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, null)
            } else {
                LibraryResult.ofItem(item, null)
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = submitOnIo {
            val count = voiceSearchHandler.search(folderScanner.getAllTracks(), query).size
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = submitOnIo {
            val matches = voiceSearchHandler.search(folderScanner.getAllTracks(), query)
                .map(playlistManager::trackItem)
            LibraryResult.ofItemList(pageItems(matches, page, pageSize), params)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = submitOnIo {
            mediaItems.map { item ->
                resolvePlayableItem(item)
                    ?: throw IllegalArgumentException("Unknown playable media ID: ${item.mediaId}")
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = submitOnIo {
            val resolvedItems = mediaItems.map { item ->
                resolvePlayableItem(item)
                    ?: throw IllegalArgumentException("Unknown playable media ID: ${item.mediaId}")
            }
            val selectedItem = resolvedItems.singleOrNull()
            val selectedTrackId = selectedItem?.mediaId
                ?.takeIf { it.startsWith(AudioTrack.TRACK_ID_PREFIX) }
                ?.removePrefix(AudioTrack.TRACK_ID_PREFIX)
            val tracks = if (selectedTrackId == null) {
                emptyList()
            } else {
                folderScanner.getAllTracks()
            }
            val selectedTrack = tracks.firstOrNull { it.id == selectedTrackId }
            if (selectedTrack == null) {
                MediaSession.MediaItemsWithStartPosition(
                    resolvedItems,
                    startIndex,
                    startPositionMs,
                )
            } else {
                val queue = playlistManager.queueForTrack(
                    selectedTrack,
                    folderScanner.getTracksInFolder(selectedTrack.folderPath, tracks),
                )
                MediaSession.MediaItemsWithStartPosition(
                    queue.items,
                    queue.startIndex,
                    startPositionMs,
                )
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = submitOnIo {
            val lastMediaId = settingsRepository.lastPlayedTrackId
            val trackId = lastMediaId
                ?.takeIf { it.startsWith(AudioTrack.TRACK_ID_PREFIX) }
                ?.removePrefix(AudioTrack.TRACK_ID_PREFIX)
            val tracks = folderScanner.getAllTracks()
            val track = trackId?.let { id -> tracks.firstOrNull { it.id == id } }
            if (track == null) {
                MediaSession.MediaItemsWithStartPosition(
                    emptyList(),
                    C.INDEX_UNSET,
                    C.TIME_UNSET,
                )
            } else {
                val queue = playlistManager.queueForTrack(
                    track,
                    folderScanner.getTracksInFolder(track.folderPath, tracks),
                )
                MediaSession.MediaItemsWithStartPosition(
                    queue.items,
                    queue.startIndex,
                    settingsRepository.lastPlayedPositionMs,
                )
            }
        }
    }

    private fun getChildren(parentId: String): List<MediaItem> {
        val tracks = folderScanner.getAllTracks()
        return when {
            parentId == PlaylistManager.ROOT_ID -> listOf(
                playlistManager.allSongsItem(),
                playlistManager.foldersItem(),
            )
            parentId == PlaylistManager.ALL_SONGS_ID ->
                tracks.map(playlistManager::trackItem)
            parentId == PlaylistManager.FOLDERS_ID -> {
                folderScanner.getChildFolderPaths("", tracks)
                    .map(playlistManager::folderItem) +
                    folderScanner.getTracksInFolder("", tracks).map(playlistManager::trackItem)
            }
            parentId.startsWith(FOLDER_ID_PREFIX) -> {
                val folderPath = android.net.Uri.decode(parentId.removePrefix(FOLDER_ID_PREFIX))
                folderScanner.getChildFolderPaths(folderPath, tracks)
                    .map(playlistManager::folderItem) +
                    folderScanner.getTracksInFolder(folderPath, tracks)
                        .map(playlistManager::trackItem)
            }
            else -> emptyList()
        }
    }

    private fun pageItems(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        val start = (page.toLong() * pageSize).coerceAtMost(items.size.toLong()).toInt()
        val end = (start.toLong() + pageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(start, end)
    }

    private companion object {
        const val FOLDER_ID_PREFIX = "folder:"
    }
}
