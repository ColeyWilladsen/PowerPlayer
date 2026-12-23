package com.powerplayer.android

import android.app.PendingIntent
import android.app.SearchManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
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
import com.powerplayer.android.library.LibraryScanState
import com.powerplayer.android.library.MusicLibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaLibraryService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var player: ExoPlayer
    private lateinit var librarySession: MediaLibrarySession
    private lateinit var musicLibrary: MusicLibraryRepository
    private lateinit var playlistManager: PlaylistManager
    private lateinit var voiceSearchHandler: VoiceSearchHandler
    private lateinit var settingsRepository: SettingsRepository
    private var playbackRestoreJob: Job? = null
    private val failedMediaIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingExpandedFolderByTrackId = ConcurrentHashMap<String, String>()
    private val checkpointHandler = Handler(Looper.getMainLooper())
    @Volatile private var pendingResumeAfterSearch = false
    @Volatile private var activePlaylistFolderId: String? = null
    private val playbackCheckpoint = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.isPlaying) {
                savePlaybackState()
                checkpointHandler.postDelayed(this, PLAYBACK_CHECKPOINT_INTERVAL_MS)
            }
        }
    }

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
            shuffleModeEnabled = settingsRepository.shuffleModeEnabled
            repeatMode = settingsRepository.repeatMode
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
                    if (isPlaying) {
                        Log.i(
                            TAG,
                            "Playback started folderId=${activePlaylistFolderId ?: "unknown"} " +
                                "mediaId=${player.currentMediaItem?.mediaId}",
                        )
                        checkpointHandler.removeCallbacks(playbackCheckpoint)
                        checkpointHandler.postDelayed(
                            playbackCheckpoint,
                            PLAYBACK_CHECKPOINT_INTERVAL_MS,
                        )
                    } else {
                        checkpointHandler.removeCallbacks(playbackCheckpoint)
                        savePlaybackState()
                    }
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    savePlaybackState()
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    savePlaybackState()
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    Log.e(
                        TAG,
                        "Playback failed folderId=${activePlaylistFolderId ?: "unknown"}",
                        error,
                    )
                    skipFailedMediaItem()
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
        restorePlaybackState()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession =
        librarySession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val startResult = super.onStartCommand(intent, flags, startId)
        val searchIntent = intent?.takeIf {
            it.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
        }
        if (searchIntent != null) {
            val query = searchIntent.getStringExtra(SearchManager.QUERY).orEmpty()
            serviceScope.launch {
                try {
                    playbackRestoreJob?.join()
                    playLegacySearchRequest(query)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    Log.e(TAG, "Legacy media-play-from-search failed", exception)
                }
            }
        }
        return startResult
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        savePlaybackState()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        checkpointHandler.removeCallbacks(playbackCheckpoint)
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
            player.shuffleModeEnabled,
            player.repeatMode,
        )
    }

    private suspend fun resolvePlayableItems(item: MediaItem): List<MediaItem>? {
        if (item.localConfiguration != null) return listOf(item)

        val folderId = playlistManager.folderIdFromMediaId(item.mediaId)
        if (folderId != null) {
            val playlist = playlistManager.createFolderPlaylist(folderId, musicLibrary)
            recordPlaylistGenerated(folderId, playlist.mediaItems, "Folder")
            return playlist.mediaItems
        }

        val fileId = playlistManager.trackIdFromMediaId(item.mediaId)
        if (fileId != null) {
            return musicLibrary.findAudioFileById(fileId)
                ?.let { listOf(playlistManager.trackItem(it)) }
        }

        val searchQuery = item.requestMetadata.searchQuery
        if (searchQuery != null) Log.i(TAG, "Voice request received via media search")
        val query = searchQuery.orEmpty()
        if (query.isBlank()) {
            if (searchQuery != null) {
                Log.i(TAG, "Empty media search query; resuming saved content")
                pendingResumeAfterSearch = true
                return savedPlaybackItems().mediaItems
            }
            return null
        }
        val matchedFolder = findVoiceSearchFolder(query)
        if (matchedFolder != null) {
            val playlist = playlistManager.createFolderPlaylist(matchedFolder.folderId, musicLibrary)
            recordPlaylistGenerated(matchedFolder.folderId, playlist.mediaItems, "Voice")
            if (playlist.mediaItems.size == 1) {
                pendingExpandedFolderByTrackId[playlist.mediaItems.single().mediaId] =
                    matchedFolder.folderId
            }
            return playlist.mediaItems
        }
        val track = voiceSearchHandler.search(getVoiceSearchTracks(), query).firstOrNull()
        if (track == null) {
            Log.e(TAG, "Playback failed: voice search found no playable folder or track")
            return null
        }
        return musicLibrary.findAudioFileById(track.id)
            ?.let { listOf(playlistManager.trackItem(it)) }
    }

    private fun <T> submitOnIo(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                future.set(block())
            } catch (exception: Exception) {
                Log.e(TAG, "Media-session operation failed", exception)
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
                mediaId == PlaylistManager.FOLDERS_ID -> playlistManager.foldersCategory()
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
            Log.i(TAG, "Media-library search request received")
            val folderCount = if (findVoiceSearchFolder(query) == null) 0 else 1
            val count = folderCount + voiceSearchHandler.search(getVoiceSearchTracks(), query).size
            session.notifySearchResultChanged(browser, query, count, params)
            if (count == 0) Log.i(TAG, "Media-library search returned no matches")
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
            Log.i(TAG, "Media-library search results requested")
            val matchingTracks = voiceSearchHandler.search(getVoiceSearchTracks(), query)
            val folderItem = findVoiceSearchFolder(query)?.let(playlistManager::folderItem)
            val trackItems = matchingTracks.mapNotNull { track ->
                musicLibrary.findAudioFileById(track.id)?.let(playlistManager::trackItem)
            }
            val items = listOfNotNull(folderItem) + trackItems
            if (items.isEmpty()) Log.i(TAG, "Media-library search returned no matches")
            LibraryResult.ofItemList(pageItems(items, page, pageSize), params)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = submitOnIo {
            playbackRestoreJob?.join()
            pendingResumeAfterSearch = false
            mediaItems.flatMap { item ->
                if (item.requestMetadata.searchQuery != null) {
                    Log.i(TAG, "Voice request received via media search")
                }
                val folderId = playlistManager.folderIdFromMediaId(item.mediaId)
                if (folderId != null) {
                    val playlist = playlistManager.createFolderPlaylist(folderId, musicLibrary)
                    recordPlaylistGenerated(folderId, playlist.mediaItems, "Folder")
                    if (playlist.mediaItems.size == 1) {
                        pendingExpandedFolderByTrackId[playlist.mediaItems.single().mediaId] = folderId
                    }
                    playlist.mediaItems
                } else resolvePlayableItems(item) ?: run {
                    throw IllegalArgumentException("Unknown playable media ID: ${item.mediaId}")
                }
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = submitOnIo {
            playbackRestoreJob?.join()
            failedMediaIds.clear()
            val selectedItem = mediaItems.singleOrNull()
            val shouldResume = pendingResumeAfterSearch ||
                selectedItem?.requestMetadata?.searchQuery?.isBlank() == true
            pendingResumeAfterSearch = false
            if (shouldResume) return@submitOnIo savedPlaybackItems()

            val selectedTrackId = selectedItem
                ?.mediaId
                ?.let(playlistManager::trackIdFromMediaId)
            val expandedFolderId = selectedTrackId?.let { trackId ->
                pendingExpandedFolderByTrackId.remove(PlaylistManager.trackMediaId(trackId))
            }
            pendingExpandedFolderByTrackId.clear()
            val selectedFolderId = selectedItem
                ?.mediaId
                ?.let(playlistManager::folderIdFromMediaId)
            if (selectedFolderId != null) {
                val playlist = playlistManager.createFolderPlaylist(selectedFolderId, musicLibrary)
                recordPlaylistGenerated(selectedFolderId, playlist.mediaItems, "Folder")
                return@submitOnIo MediaSession.MediaItemsWithStartPosition(
                    playlist.mediaItems,
                    if (playlist.mediaItems.isEmpty()) C.INDEX_UNSET else 0,
                    startPositionMs,
                )
            }

            val selectedFile = if (selectedTrackId == null) {
                null
            } else {
                musicLibrary.findAudioFileById(selectedTrackId)
            }
            if (selectedFile != null) {
                val playlist = playlistManager.createFolderPlaylist(
                    expandedFolderId ?: selectedFile.folderId,
                    musicLibrary,
                )
                recordPlaylistGenerated(
                    expandedFolderId ?: selectedFile.folderId,
                    playlist.mediaItems,
                    if (selectedItem?.requestMetadata?.searchQuery != null) "Voice" else "Folder",
                )
                val selectedIndex = playlist.mediaItems.indexOfFirst {
                    playlistManager.trackIdFromMediaId(it.mediaId) == selectedFile.fileId
                }
                return@submitOnIo MediaSession.MediaItemsWithStartPosition(
                    playlist.mediaItems,
                    if (playlist.mediaItems.isEmpty()) C.INDEX_UNSET else selectedIndex.coerceAtLeast(0),
                    startPositionMs,
                )
            }

            val resolvedItems = mediaItems.flatMap { item ->
                resolvePlayableItems(item) ?: run {
                    throw IllegalArgumentException("Unknown playable media ID: ${item.mediaId}")
                }
            }
            val resolvedFileId = resolvedItems.singleOrNull()
                ?.mediaId
                ?.let(playlistManager::trackIdFromMediaId)
            val resolvedFile = if (resolvedFileId == null) {
                null
            } else {
                musicLibrary.findAudioFileById(resolvedFileId)
            }
            if (resolvedFile == null) {
                MediaSession.MediaItemsWithStartPosition(
                    resolvedItems,
                    if (resolvedItems.isEmpty()) C.INDEX_UNSET else startIndex,
                    startPositionMs,
                )
            } else {
                val resolvedFolderId = resolvedFileId?.let { fileId ->
                    pendingExpandedFolderByTrackId.remove(PlaylistManager.trackMediaId(fileId))
                }
                val queue = folderQueue(
                    resolvedFile,
                    folderId = resolvedFolderId ?: resolvedFile.folderId,
                )
                recordPlaylistGenerated(
                    resolvedFolderId ?: resolvedFile.folderId,
                    queue.first,
                    if (mediaItems.any { it.requestMetadata.searchQuery != null }) "Voice" else "Folder",
                )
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
            playbackRestoreJob?.join()
            savedPlaybackItems()
        }
    }

    private suspend fun getChildren(parentId: String): List<MediaItem> {
        if (parentId == PlaylistManager.ROOT_ID) {
            return listOf(playlistManager.foldersCategory())
        }

        if (parentId == PlaylistManager.FOLDERS_ID) {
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

    private suspend fun findVoiceSearchFolder(query: String): FolderEntity? {
        val match = voiceSearchHandler.findFolder(query, musicLibrary) ?: return null
        if (match.matchingFolderCount > 1) {
            Log.w(
                TAG,
                "Duplicate folder-name match resolved deterministically; " +
                    "candidateCount=${match.matchingFolderCount}",
            )
        }
        Log.i(TAG, "Folder matched search folderId=${match.folder.folderId}")
        return match.folder
    }

    private suspend fun savedPlaybackItems(): MediaSession.MediaItemsWithStartPosition {
        val savedMediaId = settingsRepository.lastPlayedTrackId
        val fileId = savedMediaId?.let(playlistManager::trackIdFromMediaId)
        val file = if (fileId == null) null else musicLibrary.findAudioFileById(fileId)
        val savedFolderId = settingsRepository.lastSelectedFolderId
        val savedFolder = if (savedFolderId == null) {
            null
        } else {
            musicLibrary.findFolderById(savedFolderId)
        }
        val folder = savedFolder ?: file?.let { musicLibrary.findFolderById(it.folderId) }
        if (savedFolderId != null && savedFolder == null) {
            Log.w(TAG, "Saved playlist folder is unavailable; trying the saved track's folder")
        }
        if (folder == null) {
            Log.w(TAG, "Playback recovery unavailable: saved folder and track are missing")
            return MediaSession.MediaItemsWithStartPosition(
                emptyList(),
                C.INDEX_UNSET,
                C.TIME_UNSET,
            )
        }

        val hasMatchingSavedDefinition =
            folder.folderId == savedFolderId && settingsRepository.hasSavedPlaylistDefinition
        val savedTrackIds = settingsRepository.lastPlaylistTrackIds
            .takeIf { hasMatchingSavedDefinition }
        val restoredItems = playlistManager.restoreFolderPlaylist(
            folder.folderId,
            savedTrackIds,
            musicLibrary,
        ).mediaItems
        val missingTrackCount = savedTrackIds?.size?.minus(restoredItems.size) ?: 0
        if (!hasMatchingSavedDefinition) {
            Log.i(TAG, "Rebuilding the saved playlist definition from the available folder")
        }
        if (missingTrackCount > 0 || !hasMatchingSavedDefinition) {
            if (missingTrackCount > 0) {
                Log.w(TAG, "Saved playlist contains $missingTrackCount unavailable tracks")
            }
            if (!settingsRepository.savePlaylistDefinition(
                    folder.folderId,
                    restoredItems.mapNotNull { playlistManager.trackIdFromMediaId(it.mediaId) },
                )
            ) {
                Log.e(TAG, "Could not persist the recovered playlist definition")
            }
        }
        if (restoredItems.isEmpty()) {
            Log.w(TAG, "Playback recovery unavailable: saved playlist has no playable tracks")
            return MediaSession.MediaItemsWithStartPosition(
                emptyList(),
                C.INDEX_UNSET,
                C.TIME_UNSET,
            )
        }

        activePlaylistFolderId = folder.folderId
        val startIndex = restoredItems.indexOfFirst { it.mediaId == savedMediaId }
        if (startIndex == -1) {
            Log.w(TAG, "Saved current track is unavailable; restoring at the first playable track")
        }
        val restoredPosition = if (startIndex == -1) {
            0L
        } else {
            val position = settingsRepository.lastPlayedPositionMs
            if (file?.duration?.takeIf { it > 0L } == null) {
                position
            } else {
                position.coerceAtMost(file.duration)
            }
        }
        Log.i(
            TAG,
            "Resume playlist restored folderId=${folder.folderId} trackCount=${restoredItems.size}",
        )
        return MediaSession.MediaItemsWithStartPosition(
            restoredItems,
            startIndex.coerceAtLeast(0),
            restoredPosition,
        )
    }

    private fun restorePlaybackState() {
        playbackRestoreJob = serviceScope.launch {
            try {
                if (settingsRepository.lastSelectedFolderId == null &&
                    settingsRepository.lastPlayedTrackId == null
                ) {
                    return@launch
                }
                val restored = savedPlaybackItems()
                if (restored.mediaItems.isEmpty()) return@launch
                withContext(Dispatchers.Main.immediate) {
                    if (player.mediaItemCount == 0) {
                        player.setMediaItems(
                            restored.mediaItems,
                            restored.startIndex,
                            restored.startPositionMs,
                        )
                        player.prepare()
                        Log.i(TAG, "Restored saved queue in paused state; automatic playback skipped")
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Could not restore saved playback state", exception)
            }
        }
        serviceScope.launch {
            try {
                if (musicLibrary.selectedMusicFolderUri == null) return@launch
                musicLibrary.startScan().join()
                when (val state = musicLibrary.scanState.value) {
                    is LibraryScanState.Failed ->
                        Log.e(TAG, "Library restore scan failed: ${state.message}")
                    is LibraryScanState.Complete -> {
                        if (state.issues.isNotEmpty()) {
                            Log.w(
                                TAG,
                                "Library scan found ${state.issues.size} issue(s); " +
                                    "first issue: ${state.issues.first()}",
                            )
                            state.issues.drop(1).take(MAX_SCAN_ISSUES_TO_LOG - 1)
                                .forEach { Log.w(TAG, "Library scan issue: $it") }
                        }
                    }
                    else -> Unit
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Could not refresh the persisted music library", exception)
            }
        }
    }

    private fun recordPlaylistGenerated(
        folderId: String,
        items: List<MediaItem>,
        source: String,
    ) {
        activePlaylistFolderId = folderId
        val trackIds = items.mapNotNull { item ->
            playlistManager.trackIdFromMediaId(item.mediaId)
        }
        if (!settingsRepository.savePlaylistDefinition(folderId, trackIds)) {
            Log.e(TAG, "Could not persist the $source playlist definition folderId=$folderId")
        }
        if (items.isEmpty()) {
            Log.e(TAG, "Playback failed: $source playlist is empty folderId=$folderId")
        } else {
            Log.i(TAG, "$source playlist generated folderId=$folderId trackCount=${items.size}")
        }
    }

    private suspend fun playLegacySearchRequest(query: String) {
        Log.i(TAG, "Legacy media-play-from-search request received")
        val playback = if (query.isBlank()) {
            Log.i(TAG, "Empty legacy search query; resuming saved content")
            savedPlaybackItems()
        } else {
            val matchedFolder = findVoiceSearchFolder(query)
            if (matchedFolder != null) {
                val playlist = playlistManager.createFolderPlaylist(matchedFolder.folderId, musicLibrary)
                recordPlaylistGenerated(matchedFolder.folderId, playlist.mediaItems, "Voice")
                MediaSession.MediaItemsWithStartPosition(
                    playlist.mediaItems,
                    if (playlist.mediaItems.isEmpty()) C.INDEX_UNSET else 0,
                    0L,
                )
            } else {
                val track = voiceSearchHandler.search(getVoiceSearchTracks(), query).firstOrNull()
                val file = track?.let { musicLibrary.findAudioFileById(it.id) }
                if (file == null) {
                    Log.e(TAG, "Playback failed: legacy voice search found no playable match")
                    return
                }
                val queue = folderQueue(file)
                recordPlaylistGenerated(file.folderId, queue.first, "Voice")
                MediaSession.MediaItemsWithStartPosition(queue.first, queue.second, 0L)
            }
        }

        if (playback.mediaItems.isEmpty()) {
            Log.e(TAG, "Playback failed: requested playlist is empty")
            return
        }
        withContext(Dispatchers.Main.immediate) {
            failedMediaIds.clear()
            player.setMediaItems(
                playback.mediaItems,
                playback.startIndex,
                playback.startPositionMs,
            )
            player.prepare()
            player.play()
        }
    }

    private suspend fun getVoiceSearchTracks(): List<AudioTrack> {
        val folderPaths = musicLibrary.getAllFolders().associate { it.folderId to it.relativePath }
        return musicLibrary.getAllAudioFiles().map { file ->
            file.toAudioTrack(folderPaths[file.folderId].orEmpty())
        }
    }

    private suspend fun folderQueue(
        file: AudioFileEntity,
        preferredMediaId: String? = PlaylistManager.trackMediaId(file.fileId),
        folderId: String = file.folderId,
    ): Pair<List<MediaItem>, Int> {
        val playlist = playlistManager.createFolderPlaylist(folderId, musicLibrary)
        val selectedIndex = playlist.mediaItems.indexOfFirst { it.mediaId == preferredMediaId }
        return playlist.mediaItems to selectedIndex.coerceAtLeast(0)
    }

    private fun skipFailedMediaItem() {
        val mediaCount = player.mediaItemCount
        if (mediaCount == 0) {
            player.stop()
            return
        }

        val shouldResumePlayback = player.playWhenReady
        player.currentMediaItem?.mediaId?.let(failedMediaIds::add)
        val repeatMode = player.repeatMode
        if (repeatMode == Player.REPEAT_MODE_ONE) player.repeatMode = Player.REPEAT_MODE_OFF

        var foundPlayableItem = false
        for (attempt in 0 until mediaCount) {
            if (player.nextMediaItemIndex == C.INDEX_UNSET) break
            player.seekToNextMediaItem()
            val nextMediaId = player.currentMediaItem?.mediaId
            if (nextMediaId != null && nextMediaId !in failedMediaIds) {
                foundPlayableItem = true
                break
            }
        }

        if (!foundPlayableItem && repeatMode == Player.REPEAT_MODE_ONE) {
            for (index in 0 until mediaCount) {
                if (player.getMediaItemAt(index).mediaId !in failedMediaIds) {
                    player.seekTo(index, 0L)
                    foundPlayableItem = true
                    break
                }
            }
        }

        player.repeatMode = repeatMode
        if (foundPlayableItem) {
            player.prepare()
            if (shouldResumePlayback) player.play() else player.pause()
        } else {
            player.stop()
        }
    }

    private fun pageItems(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        val start = (page.toLong() * pageSize).coerceAtMost(items.size.toLong()).toInt()
        val end = (start.toLong() + pageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(start, end)
    }

    private companion object {
        const val TAG = "PowerPlayerPlayback"
        const val PLAYBACK_CHECKPOINT_INTERVAL_MS = 30_000L
        const val MAX_SCAN_ISSUES_TO_LOG = 10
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
