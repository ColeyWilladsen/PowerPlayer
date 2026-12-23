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
import com.powerplayer.android.library.AudioFileEntity
import com.powerplayer.android.library.FolderEntity
import com.powerplayer.android.library.MusicLibraryRepository
import com.powerplayer.android.library.StableIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaLibraryService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var player: ExoPlayer
    private lateinit var librarySession: MediaLibrarySession
    private lateinit var musicLibrary: MusicLibraryRepository
    private lateinit var playlistManager: PlaylistManager
    private lateinit var voiceSearchHandler: VoiceSearchHandler
    private lateinit var settingsRepository: SettingsRepository

    override fun onCreate() {
        super.onCreate()
        val app = application as PowerPlayerApplication
        musicLibrary = app.musicLibraryRepository
        playlistManager = PlaylistManager()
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

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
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
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun savePlaybackState() {
        if (!::player.isInitialized || !::settingsRepository.isInitialized) return
        settingsRepository.savePlaybackState(
            player.currentMediaItem?.mediaId,
            player.currentPosition,
        )
    }

    private suspend fun resolvePlayableItem(item: MediaItem): MediaItem? {
        if (item.localConfiguration != null) return item
        val fileId = playlistManager.trackIdFromMediaId(item.mediaId)
        if (fileId != null) {
            return musicLibrary.findAudioFileById(fileId)?.let(playlistManager::trackItem)
        }

        val query = item.requestMetadata.searchQuery.orEmpty()
        if (query.isBlank()) return null
        val track = voiceSearchHandler.search(getVoiceSearchTracks(), query).firstOrNull()
            ?: return null
        return musicLibrary.findAudioFileById(track.id)?.let(playlistManager::trackItem)
    }

    private fun <T> submitOnIo(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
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
            LibraryResult.ofItemList(pageItems(getChildren(parentId), page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = submitOnIo {
            val item = when {
                mediaId == PlaylistManager.ROOT_ID -> playlistManager.libraryRoot()
                playlistManager.folderIdFromMediaId(mediaId) != null -> {
                    val folderId = playlistManager.folderIdFromMediaId(mediaId)
                    if (folderId == null) null else {
                        musicLibrary.findFolderById(folderId)?.let(playlistManager::folderItem)
                    }
                }
                playlistManager.trackIdFromMediaId(mediaId) != null -> {
                    val fileId = playlistManager.trackIdFromMediaId(mediaId)
                    if (fileId == null) null else {
                        musicLibrary.findAudioFileById(fileId)?.let(playlistManager::trackItem)
                    }
                }
                else -> null
            }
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
            val count = voiceSearchHandler.search(getVoiceSearchTracks(), query).size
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
            val matchingTracks = voiceSearchHandler.search(getVoiceSearchTracks(), query)
            val items = matchingTracks.mapNotNull { track ->
                musicLibrary.findAudioFileById(track.id)?.let(playlistManager::trackItem)
            }
            LibraryResult.ofItemList(pageItems(items, page, pageSize), params)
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
            val selectedFileId = resolvedItems.singleOrNull()
                ?.mediaId
                ?.let(playlistManager::trackIdFromMediaId)
            val selectedFile = if (selectedFileId == null) {
                null
            } else {
                musicLibrary.findAudioFileById(selectedFileId)
            }
            if (selectedFile == null) {
                MediaSession.MediaItemsWithStartPosition(
                    resolvedItems,
                    startIndex,
                    startPositionMs,
                )
            } else {
                val queue = directFolderQueue(selectedFile)
                MediaSession.MediaItemsWithStartPosition(
                    queue.first,
                    queue.second,
                    startPositionMs,
                )
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = submitOnIo {
            val savedMediaId = settingsRepository.lastPlayedTrackId
            val fileId = savedMediaId?.let(playlistManager::trackIdFromMediaId)
            val file = if (fileId == null) null else musicLibrary.findAudioFileById(fileId)
            if (file == null) {
                MediaSession.MediaItemsWithStartPosition(
                    emptyList(),
                    C.INDEX_UNSET,
                    C.TIME_UNSET,
                )
            } else {
                val queue = directFolderQueue(file)
                MediaSession.MediaItemsWithStartPosition(
                    queue.first,
                    queue.second,
                    settingsRepository.lastPlayedPositionMs,
                )
            }
        }
    }

    private suspend fun getChildren(parentId: String): List<MediaItem> {
        if (parentId == PlaylistManager.ROOT_ID) {
            val rootFolder = musicLibrary.getLibrarySummary().rootFolder
            return listOfNotNull(rootFolder?.let(playlistManager::folderItem))
        }

        val folderId = playlistManager.folderIdFromMediaId(parentId) ?: return emptyList()
        if (musicLibrary.findFolderById(folderId) == null) return emptyList()
        val childFolders = musicLibrary.getFolderChildren(folderId)
            .map(playlistManager::folderItem)
        val directTracks = musicLibrary.getDirectAudioFiles(folderId)
            .map(playlistManager::trackItem)
        return childFolders + directTracks
    }

    private suspend fun getVoiceSearchTracks(): List<AudioTrack> {
        val folderPaths = musicLibrary.getAllFolders().associate { it.folderId to it.relativePath }
        return musicLibrary.getAllAudioFiles().map { file ->
            file.toAudioTrack(folderPaths[file.folderId].orEmpty())
        }
    }

    private suspend fun directFolderQueue(file: AudioFileEntity): Pair<List<MediaItem>, Int> {
        val files = musicLibrary.getDirectAudioFiles(file.folderId).ifEmpty { listOf(file) }
        val startIndex = files.indexOfFirst { it.fileId == file.fileId }.coerceAtLeast(0)
        return files.map(playlistManager::trackItem) to startIndex
    }

    private fun pageItems(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        val start = (page.toLong() * pageSize).coerceAtMost(items.size.toLong()).toInt()
        val end = (start.toLong() + pageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(start, end)
    }
}

private fun AudioFileEntity.toAudioTrack(folderPath: String): AudioTrack = AudioTrack(
    id = fileId,
    title = title,
    artist = artist,
    album = album,
    folderPath = folderPath,
    contentUri = documentUri,
    durationMs = duration,
)
